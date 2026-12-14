package com.aaris.quran;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.*;
import com.aaris.quran.core.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/** Actual app HadithStore + actual Arabic corpus; host timing is not a phone benchmark. */
public final class HadithRuntimeChecks {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    private static int phraseCount(SQLiteDatabase corpus,String phrase){
        String pattern="% "+phrase+" %";
        try(Cursor c=corpus.rawQuery(
            "SELECT count(*) FROM hadith_fts WHERE (' '||arabic||' ') LIKE ?",
            new String[]{pattern})){
            check(c.moveToFirst(),"Missing independent phrase count");
            return c.getInt(0);
        }
    }
    private static int pairCount(SQLiteDatabase corpus,String first,String second){
        try(Cursor c=corpus.rawQuery(
            "SELECT count(*) FROM hadith_fts WHERE (' '||arabic||' ') LIKE ? AND (' '||arabic||' ') LIKE ?",
            new String[]{"% "+first+" %","% "+second+" %"})){
            check(c.moveToFirst(),"Missing independent pair count");return c.getInt(0);
        }
    }

    private static void checkReaderNavigation(HadithStore store){
        List<HadithStore.Record> first=store.records("bukhari",null,null,51,0);
        check(first.size()==51,"The first reader page needs a following record");
        HadithStore.Record firstRecord=first.get(0),secondRecord=first.get(1);
        HadithStore.Record lastOnPage=first.get(49),firstOnNextPage=first.get(50);
        int count=store.collection("bukhari").count;
        List<HadithStore.Record> end=store.records("bukhari",null,null,2,count-2);
        HadithStore.Record finalRecord=end.get(1);
        SQLiteDatabase.fullRecordsRead.set(0);
        HadithStore.Neighbors beginning=store.neighbors(firstRecord,null,null);
        check(beginning.previousId==null&&secondRecord.id.equals(beginning.nextId),
            "The first record must only advance within its collection");
        HadithStore.Neighbors second=store.neighbors(secondRecord,null,null);
        check(firstRecord.id.equals(second.previousId)&&first.get(2).id.equals(second.nextId),
            "Previous and next must follow source order");
        check(firstOnNextPage.id.equals(store.neighbors(lastOnPage,null,null).nextId)
            &&lastOnPage.id.equals(store.neighbors(firstOnNextPage,null,null).previousId),
            "Reader navigation stopped at a list page boundary");
        HadithStore.Neighbors ending=store.neighbors(finalRecord,null,null);
        check(end.get(0).id.equals(ending.previousId)&&ending.nextId==null,
            "The final record must stop at the end of its collection");
        HadithStore.Neighbors outsideBook=store.neighbors(firstRecord,"different-book",null);
        HadithStore.Neighbors outsideChapter=store.neighbors(firstRecord,null,"different-chapter");
        check(outsideBook.previousId==null&&outsideBook.nextId==null
            &&outsideChapter.previousId==null&&outsideChapter.nextId==null,
            "Reader navigation must respect its book and chapter scope");
        check(SQLiteDatabase.fullRecordsRead.get()==0,"Neighbor lookup should only read record IDs");
    }
    public static void main(String[] args)throws Exception{
        check(HadithStore.spellingSeeds("wrod").contains("word"),"Short transposition repair seed missing");
        Context context=new Context(new File(args[0]),new File(args[1]));
        try(HadithStore store=HadithStore.openIfBundled(context);
            SQLiteDatabase corpus=SQLiteDatabase.openDatabase(
                new File(args[0],"hadith.sqlite").getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)){
            check(store!=null,"Arabic source pack must open");
            check(store.languageCoverage.equals(Collections.singleton("ar")),"Hadith language coverage must be Arabic-only");

            int allRecords=0,coreRecords=0;
            Set<String> coreCollections=new HashSet<>(Arrays.asList(
                "bukhari","muslim","nasai","abudawud","tirmidhi","ibnmajah","malik","ahmad","darimi"));
            for(HadithStore.CollectionInfo collection:store.collections()){
                allRecords+=collection.count;
                if(coreCollections.contains(collection.id))coreRecords+=collection.count;
            }
            check(allRecords==store.recordCount&&coreRecords==62169,
                "Collection totals must retain the full pinned Arabic core and Arabic evidence collection");
            checkReaderNavigation(store);

            try(Cursor c=corpus.rawQuery(
                "SELECT count(*) FROM sqlite_master WHERE type='table' AND name IN ('editorial_translation','search_context')",null)){
                check(c.moveToFirst()&&c.getInt(0)==0,"Translation tables survived in Arabic-only database");
            }
            try(Cursor c=corpus.rawQuery("PRAGMA table_info(hadith)",null)){
                Set<String> columns=new HashSet<>();
                while(c.moveToNext())columns.add(c.getString(1));
                for(String forbidden:new String[]{"english","urdu","bangla","narrator_en","isnad_en","matn_en"})
                    check(!columns.contains(forbidden),"Translation column survived: "+forbidden);
            }

            String[] references={
                "sahih bhukhari 556","bukahri556","सही भुखारी ५५६",
                "सहीह बुखारि ५५६","صحيح البخري ٥٥٦","صحیح بخری ۵۵۶"
            };
            for(String query:references){
                HadithStore.SearchPage page=store.searchPage(query,50,0);
                check(page.total==1&&page.hits.get(0).record.collectionId.equals("bukhari")
                    &&page.hits.get(0).record.number.equals("556"),"Typo reference: "+query);
            }
            check(store.searchPage("muslem 5556",50,0).total==0,"Missing reference must stay missing");
            check(store.searchPage("sahih 556",50,0).total==2,"Ambiguous Sahih number should search both books");
            check(store.searchPage("sahih",50,0).total==12370,"Sahih title browsing");

            // Bukhari 1 supplies the positive source words but no لا/ولا/فلا token. The
            // prefixed-negative inputs below are deliberately contradictory search tests,
            // not claimed quotations from the archived narration.
            HadithStore.Record intentions=store.searchPage("Bukhari 1",1,0).hits.get(0).record;
            for(String identifier:new String[]{intentions.id,"h:"+intentions.id.substring(2)}){
                HadithStore.SearchPage direct=store.searchPage(identifier,5,0);
                check(direct.total==1&&direct.hits.size()==1&&direct.hits.get(0).reference
                    &&direct.hits.get(0).record.id.equals(intentions.id),
                    "An exact source identity was incorrectly routed into fuzzy text retrieval: "+identifier);
                check(direct.hits.get(0).record.arabic.equals(intentions.arabic),"Source-ID lookup changed the narration text");
            }
            List<String> intentionWords=TextMatch.tokens(intentions.arabic);
            check(intentionWords.containsAll(Arrays.asList("الاعمال","بالنيات"))
                &&intentionWords.stream().noneMatch(TextMatch::negative),"The polarity fixture changed");
            for(String query:new String[]{"بالنيات انماالاعمال","انما بالنياتالاعمال","الاعمال انمابالنيات",
                    "انماالاعمال بالنياة","انماالاعمالبالنياث","انماالاعمالبلنيات","Bukhari بالنيات انماالاعمال"}){
                SQLiteDatabase.fullRecordsRead.set(0);
                HadithStore.SearchPage page=store.searchPage(query,2,0);
                check(!page.hits.isEmpty()&&page.hits.get(0).record.id.equals(intentions.id),
                    "Reordered or approximate compound lost Bukhari 1: "+query);
                HadithStore.Hit hit=page.hits.get(0);
                check(page.query.equals(query)&&page.limited&&hit.record.arabic.equals(intentions.arabic)
                    &&hit.match.spacingRepaired&&!hit.match.verifiedSpacing&&!hit.match.phrase&&!hit.reference
                    &&hit.evidenceQuery.isEmpty()&&hit.match.exact==0&&hit.match.coverage==1,
                    "A repaired compound must keep the original source and approximate evidence");
                check(hit.match.pronunciation==query.endsWith("بالنياث"),"Sound evidence not distinguished from spacing");
                check(SQLiteDatabase.fullRecordsRead.get()==page.total,"Only confirmed passage bodies should be read");
                if(query.startsWith("Bukhari"))check(page.hits.stream().allMatch(h->h.record.collectionId.equals("bukhari")),
                    "Compact passage search escaped collection scope");
                SQLiteDatabase.fullRecordsRead.set(0);
                HadithStore.SearchPage more=store.searchPage(query,2,page.nextOffset);
                check(more.total==page.total&&SQLiteDatabase.fullRecordsRead.get()==0,
                    "Paging a verified compound must reuse the bounded cache");
            }
            for(String[] parallel:new String[][]{
                    {"و سلمايمارج ل اعتق","hadeethenc","64703"},
                    {"الجنةقالوابليقال","ahmad","22050"},
                    {"ب منيركعتينواب و بكر","darimi","1467"}}){
                SQLiteDatabase.fullRecordsRead.set(0);
                HadithStore.SearchPage matches=store.searchPage(parallel[0],20,0);
                check(matches.hits.stream().anyMatch(hit->hit.record.collectionId.equals(parallel[1])
                        &&hit.record.number.equals(parallel[2])&&hit.match.verifiedSpacing),
                        "An early collection hid a parallel narration of the same verified phrase: "+parallel[0]);
                check(SQLiteDatabase.fullRecordsRead.get()==matches.total
                        &&matches.total<=HadithSearchPlan.CANDIDATE_LIMIT,"Parallel phrase lookup exceeded its payload budget");
            }
            HadithStore.SearchPage parallelSounds=store.searchPage("اهل العلم في تفصير",20,0);
            for(String number:Arrays.asList("182","1922","2463","3052"))
                check(parallelSounds.hits.stream().anyMatch(hit->hit.record.collectionId.equals("tirmidhi")
                        &&hit.record.number.equals(number)&&hit.match.pronunciation&&!hit.match.verifiedSpacing
                        &&!hit.match.phrase&&hit.evidenceQuery.isEmpty()),
                        "Parallel pronunciation evidence lost or relabeled Tirmidhi "+number);
            CancellationSignal cancelledPhrase=new CancellationSignal();
            SQLiteDatabase.fullRecordsRead.set(0);
            SQLiteDatabase.queryObserver=(sql,signal)->{
                if(sql.startsWith("SELECT h.id FROM hadith_fts f ")&&sql.contains("f.arabic MATCH")){
                    check(signal==cancelledPhrase,"Missing sound probe cancellation");cancelledPhrase.cancel();
                }
            };
            boolean aborted=false;
            try{store.searchPage("ابيتالب قال نحاني",10,0,cancelledPhrase);}
            catch(OperationCanceledException expected){aborted=true;}
            finally{SQLiteDatabase.queryObserver=null;}
            check(aborted&&SQLiteDatabase.fullRecordsRead.get()==0,"Cancelled sound lookup fetched a source record");
            for(String[] sound:new String[][]{
                    {"ابيتالب قال نحاني","muslim","3876"},
                    {"يدههسنات ومن احصن","ahmad","21132"},
                    {"بمنيرقعتين وابو بقر","darimi","1467"},
                    {"الله عليح وسلم سقيف","ahmad","18939"},
                    {"Sahih Muslim ابيتالب قال نحاني","muslim","3876"},
                    {"صحيح مسلم ابيتالب قال نحاني","muslim","3876"}}){
                SQLiteDatabase.fullRecordsRead.set(0);
                HadithStore.SearchPage page=store.searchPage(sound[0],10,0);
                check(page.hits.stream().anyMatch(hit->hit.record.collectionId.equals(sound[1])
                        &&hit.record.number.equals(sound[2])&&hit.match.pronunciation&&!hit.match.verifiedSpacing
                        &&!hit.reference&&!hit.match.phrase&&hit.match.coverage==1&&hit.evidenceQuery.isEmpty()),
                        "Two sound errors lost the source or its evidence label: "+sound[0]);
                check(SQLiteDatabase.fullRecordsRead.get()<=128&&page.limited,"Excessive sound probe payloads");
                if(sound[0].startsWith("Sahih Muslim")||sound[0].startsWith("صحيح مسلم"))
                    check(page.hits.stream().allMatch(hit->hit.record.collectionId.equals("muslim")),
                        "A sound suggestion escaped the requested book");
            }
            CancellationSignal cancelledProbe=new CancellationSignal();
            SQLiteDatabase.fullRecordsRead.set(0);
            SQLiteDatabase.queryObserver=(sql,signal)->{
                if(sql.contains("f.arabic MATCH")){check(signal==cancelledProbe,"Missing passage cancellation");cancelledProbe.cancel();}
            };
            boolean stopped=false;
            try{store.searchPage("Bukhari بالنياتالاعمال انما",10,0,cancelledProbe);}
            catch(OperationCanceledException expected){stopped=true;}
            finally{SQLiteDatabase.queryObserver=null;}
            check(stopped&&SQLiteDatabase.fullRecordsRead.get()==0,"A cancelled compact probe reached the source payloads");
            for(String query:new String[]{"انماالاعمالبالنيات","انماالاعمال بالنيات","انما الاعمالبالنيات",
                    "انما الاع مال بالنيات","إِنَّمَاالأَعْمَالُبِالنِّيَّاتِ","Bukhari انماالاعمالبالنيات"}){
                SQLiteDatabase.fullRecordsRead.set(0);
                HadithStore.SearchPage joined=store.searchPage(query,200,0);
                HadithStore.Hit intended=joined.hits.stream().filter(hit->hit.record.id.equals(intentions.id)).findFirst().orElse(null);
                check(intended!=null,"Joined/split source spacing lost Bukhari 1: "+query);
                check(intended.record.arabic.equals(intentions.arabic)&&joined.query.equals(query),
                    "Spacing retrieval changed original source/query text");
                check(intended.evidenceQuery.equals("انما الاعمال بالنيات")&&intended.match.spacingRepaired&&intended.match.verifiedSpacing
                    &&intended.match.exact==0&&!intended.match.phrase,
                    "Spacing evidence was missing or presented as an exact original quotation");
                check(SQLiteDatabase.fullRecordsRead.get()<=HadithSearchPlan.CANDIDATE_LIMIT+1&&joined.limited,
                    "Spacing recall exceeded its payload budget or claimed an exhaustive total");
            }
            for(String query:new String[]{"لاانماالاعمالبالنيات","ولاالاعمالبالنيات","Bukhari ولاالاعمال بالنيات",
                    "ولاالاعمالبالنيات "+"زز".repeat(48)+" الاعمال بالنيات"})
                check(store.searchPage(query,200,0).hits.stream().noneMatch(hit->hit.record.id.equals(intentions.id)),
                    "A joined negative was omitted by a spacing/fuzzy lane: "+query);
            for(String query:new String[]{"زز","ضظضظ","زززززز"})
                check(store.searchPage(query,200,0).hits.isEmpty(),"Short nonsense acquired a spacing match: "+query);
            HadithStore.SearchPage ordinaryPair=store.searchPage("الاعمال بالنيات",200,0);
            HadithStore.SearchPage reversedPair=store.searchPage("بالنيات الاعمال",200,0);
            check(ordinaryPair.total==reversedPair.total&&!ordinaryPair.limited&&!reversedPair.limited
                &&ordinaryPair.hits.stream().anyMatch(hit->hit.record.id.equals(intentions.id)&&!hit.match.spacingRepaired),
                "The spacing lane changed exhaustive literal-pair behavior");
            CancellationSignal spacingCancelled=new CancellationSignal();boolean[] observedSpacing={false};
            SQLiteDatabase.fullRecordsRead.set(0);
            SQLiteDatabase.queryObserver=(sql,signal)->{
                if(sql.startsWith("SELECT token,df FROM search_vocabulary")){
                    check(signal==spacingCancelled,"Vocabulary lookup lost its cancellation signal");
                    observedSpacing[0]=true;spacingCancelled.cancel();
                }
            };
            boolean cancelledSpacing=false;
            try{store.searchPage("انماالاعمال بالنيات",50,0,spacingCancelled);}
            catch(OperationCanceledException expected){cancelledSpacing=true;}
            finally{SQLiteDatabase.queryObserver=null;}
            check(cancelledSpacing&&observedSpacing[0]&&SQLiteDatabase.fullRecordsRead.get()==0,
                "Cancelled spacing recall continued into source payloads");
            check(store.searchPage("Bukhari 1",1,0).hits.get(0).record.arabic.equals(intentions.arabic),
                "A cancelled spacing query damaged later source reads");
            System.out.println("Arabic spacing: joined/split/vocalized source cases, negative controls, bounded payloads and cancellation passed");
            for(String query:new String[]{"Bukhari ولا الاعمال بالنيات","Bukhari بالنيات فلا الاعمال"}){
                HadithStore.SearchPage negative=store.searchPage(query,200,0);
                check(negative.hits.stream().noneMatch(hit->hit.record.id.equals(intentions.id)),
                    "An unmatched joined negative became a positive Hadith match: "+query);
            }
            String clippedNegative="Bukhari زززز زززز ولا الاعمال بالنيات "+"زززز ".repeat(8);
            check(store.searchPage(clippedNegative,200,0).hits.stream().noneMatch(hit->hit.record.id.equals(intentions.id)),
                "A remembered-text window clipped an adjacent negative before a real Hadith anchor");
            List<String> rareAnchors=TextMatch.tokens("بالنيات دنيا فهجرته ينكحها هجرته نوى يصيبها هاجر الحميدي الاعمال الليثي وقاص لكل");
            check(intentionWords.containsAll(rareAnchors),"The scattered-anchor source fixture changed");
            StringBuilder scatteredNegative=new StringBuilder("Bukhari ");
            for(String anchor:rareAnchors){
                scatteredNegative.append("زززز ".repeat(11));
                if(anchor.equals("ينكحها"))scatteredNegative.append("ولا ");
                scatteredNegative.append(anchor).append(' ');
            }
            check(store.searchPage(scatteredNegative.toString(),200,0).hits.stream().noneMatch(hit->hit.record.id.equals(intentions.id)),
                "The global rarity probe dropped a selected anchor's adjacent negative");
            check(store.searchPage(scatteredNegative.toString().replace("ولا ",""),200,0).hits.stream().anyMatch(hit->hit.record.id.equals(intentions.id)),
                "Protecting negative context disabled legitimate global-anchor recovery");
            String separate="Bukhari ولا الاعمال بالنيات "+"زززز ".repeat(25)+"انما الاعمال بالنيات";
            check(store.searchPage(separate,200,0).hits.stream().anyMatch(hit->hit.record.id.equals(intentions.id)),
                "An unrelated negative suppressed an independently supported positive quotation");

            String marked="حَدَّثَنَا قُتَيْبَةُ بْنُ سَعِيدٍ حَدَّثَنَا";
            String plain="حدثنا قتيبة بن سعيد حدثنا";
            int expectedPhrase=phraseCount(corpus,plain);
            check(expectedPhrase>=643,"Pinned Arabic phrase coverage regressed");
            Set<String> expectedLiteral=HadithAdvancedRuntimeChecks.literalIds(corpus,plain);
            check(expectedLiteral.size()>expectedPhrase,"Repeated-token fixture must include noncontiguous source occurrences");
            List<String> previous=null;
            for(String query:new String[]{marked,plain}){
                SQLiteDatabase.fullRecordsRead.set(0);long start=System.nanoTime();
                HadithStore.SearchPage page=store.searchPage(query,50,0);
                int reads=SQLiteDatabase.fullRecordsRead.get();
                check(page.total==expectedLiteral.size()&&page.hits.size()==50,
                    "Arabic phrase and full repeated-word occurrences must complete across installed collections");
                check(reads==50,"Phrase search materialized "+reads+" full records");
                List<String> ids=new ArrayList<>();
                for(HadithStore.Hit hit:page.hits){
                    ids.add(hit.record.id);
                    check(expectedLiteral.contains(hit.record.id)&&hit.match.exact==5,"Repeated-word page did not preserve actual source multiplicity");
                    check(TextMatch.normalize(hit.record.arabic).contains(plain),"Phrase result not exact Arabic");
                }
                if(previous!=null)check(previous.equals(ids),"Harakat changed results");
                previous=ids;
                System.out.printf(Locale.ROOT,
                    "Arabic phrase: %d matches, %d full records read, %.3fs host%n",
                    page.total,reads,(System.nanoTime()-start)/1e9);
            }

            HadithStore.SearchPage next=store.searchPage(plain,50,50);
            for(HadithStore.Hit hit:next.hits)check(!previous.contains(hit.record.id),"Pagination repeated a record");
            HadithStore.SearchPage boundary=store.searchPage(plain,50,expectedPhrase-25);
            for(int index=0;index<boundary.hits.size();index++)
                check(boundary.hits.get(index).match.phrase==(index<25),"Exact phrase records did not lead the noncontiguous source tail");
            HadithStore.SearchPage scoped=store.searchPage("Tirmidhi "+plain,50,0);
            check(scoped.hits.stream().anyMatch(h->h.record.number.equals("1")),"Tirmidhi 1 lost");

            SQLiteDatabase.fullRecordsRead.set(0);
            HadithStore.SearchPage common=store.searchPage("حدثنا",50,0);
            check(common.total==phraseCount(corpus,"حدثنا")&&common.total>=57358
                &&SQLiteDatabase.fullRecordsRead.get()==50,
                "Common Arabic word became a full scan or lost source records");

            int expectedPair=pairCount(corpus,"حدثنا","قال");
            SQLiteDatabase.fullRecordsRead.set(0);
            HadithStore.SearchPage pair=store.searchPage("حدثنا قال",50,0);
            check(pair.total==expectedPair&&!pair.limited&&pair.hits.size()==50&&SQLiteDatabase.fullRecordsRead.get()==50,
                "Two literal words must expose every co-occurrence without materializing the corpus");
            check(expectedPair>phraseCount(corpus,"حدثنا قال"),"Pair fixture did not exercise noncontiguous occurrences");
            check(pair.hits.stream().allMatch(hit->hit.match.matched==2),"Pair intersection returned a one-word overlap");
            Set<String> firstPairIds=new HashSet<>();for(HadithStore.Hit hit:pair.hits)firstPairIds.add(hit.record.id);
            HadithStore.SearchPage pairNext=store.searchPage("حدثنا قال",50,50);
            check(pairNext.hits.stream().noneMatch(hit->firstPairIds.contains(hit.record.id)),"Pair pagination repeated records");
            HadithStore.SearchPage pairEnd=store.searchPage("حدثنا قال",50,Math.max(0,expectedPair-50));
            check(pairEnd.nextOffset==expectedPair&&!pairEnd.hits.isEmpty(),"Noncontiguous pair tail is unreachable");
            check(store.searchPage("قال حدثنا",50,0).total==expectedPair,"Reversing literal pair lost occurrences");
            System.out.printf(Locale.ROOT,"Two-word exhaustive intersection: %d matches, stable paged tail%n",expectedPair);
            HadithPairRuntimeChecks.verify(store,corpus);
            HadithAdvancedRuntimeChecks.verifyLiteral(store,corpus);
            HadithAdvancedRuntimeChecks.verifyTopics(store);
            HadithAdvancedRuntimeChecks.verifyTopicIds(store,corpus);
            HadithAdvancedRuntimeChecks.verifyCandidateCache(store);
            HadithNaturalTopicRuntimeChecks.verify(store,corpus);

            SQLiteDatabase.fullRecordsRead.set(0);long start=System.nanoTime();
            HadithStore.SearchPage fuzzy=store.searchPage("Tirmidhi حدثنا قتيبه بن سعيد حدثنا",50,0);
            int scanned=SQLiteDatabase.fullRecordsRead.get();
            check(scanned<=HadithSearchPlan.CANDIDATE_LIMIT+1,"Fuzzy full-record budget exceeded");
            check(fuzzy.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Arabic spelling repair failed to find Tirmidhi 1");
            System.out.printf(Locale.ROOT,
                "Arabic typo: %d matches, %d full records read, %.3fs host%n",
                fuzzy.total,scanned,(System.nanoTime()-start)/1e9);

            SQLiteDatabase.fullRecordsRead.set(0);
            store.searchPage("Tirmidhi حدثنا قتيبه بن سعيد حدثنا",50,50);
            check(SQLiteDatabase.fullRecordsRead.get()==0,"Paging reran fuzzy scoring");

            HadithStore.SearchPage reordered=store.searchPage("Bukhari بالنيات انما الاعمال",50,0);
            check(reordered.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Out-of-order Arabic memory failed to recover Bukhari 1");

            HadithStore.SearchPage clitic=store.searchPage("Bukhari والاعمال بالنيات",50,0);
            check(clitic.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Arabic clitic shadow failed to recover Bukhari 1");

            HadithStore.SearchPage partial=store.searchPage("Bukhari الاعمال بالنيت",50,0);
            check(partial.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Partial/typo Arabic token failed to recover Bukhari 1");

            SQLiteDatabase.fullRecordsRead.set(0);
            String noisyMemory="Bukhari سماء طريق كتاب ماء رجل انما الاعمال بالنيات بحر شجر باب قلم جبل نور صوت بيت";
            HadithRecallQuery.Plan recallPlan=HadithRecallQuery.plan(
                HadithQuery.parse(noisyMemory).text);
            HadithStore.SearchPage recalled=store.searchPage(noisyMemory,50,0);
            int recallReads=SQLiteDatabase.fullRecordsRead.get();
            check(recallPlan.segmented&&recalled.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Noisy medium-length memory failed to recover Bukhari 1");
            check(recallReads<=(recallPlan.probes.size()+1)*(HadithStore.RECALL_CANDIDATE_LIMIT+1),
                "Memory fusion exceeded bounded full-record budget: "+recallReads);
            System.out.printf(Locale.ROOT,
                "Arabic memory fusion: %d probes, %d matches, %d full records read%n",
                recallPlan.probes.size(),recalled.total,recallReads);

            SQLiteDatabase.fullRecordsRead.set(0);
            store.searchPage(noisyMemory,50,50);
            check(SQLiteDatabase.fullRecordsRead.get()==0,"Paging reran memory-fusion scoring");

            StringBuilder scatteredMemory=new StringBuilder("Bukhari ");
            for(int i=0;i<70;i++){
                if(i==4)scatteredMemory.append("بالنيات ");
                else if(i==34)scatteredMemory.append("انما ");
                else if(i==64)scatteredMemory.append("الاعمال ");
                else scatteredMemory.append("زززز ");
            }
            HadithRecallQuery.Plan scatteredPlan=HadithRecallQuery.plan(
                HadithQuery.parse(scatteredMemory.toString()).text);
            SQLiteDatabase.fullRecordsRead.set(0);
            HadithStore.SearchPage scattered=store.searchPage(scatteredMemory.toString(),50,0);
            int scatteredReads=SQLiteDatabase.fullRecordsRead.get();
            check(scatteredPlan.segmented&&scattered.hits.stream().anyMatch(h->h.record.number.equals("1")),
                "Far-apart out-of-order Arabic memory failed global-anchor recovery");
            check(scatteredReads<=(scatteredPlan.probes.size()+1)*(HadithStore.RECALL_CANDIDATE_LIMIT+1),
                "Global-anchor recall exceeded bounded full-record budget: "+scatteredReads);
            check(store.searchPage("prophet ablution ritual",50,0).total==0,
                "English prose unexpectedly matched Arabic-only Hadith text");
            check(store.searchPage("zzzzunfindable999xyz",50,0).total==0,
                "Nonsense must not produce a false result");

            HadithStore.Record he=null;
            for(HadithStore.CollectionInfo collection:store.collections()){
                if("hadeethenc".equals(collection.id)){
                    List<HadithStore.Record> records=store.records("hadeethenc",null,null,20,0);
                    if(!records.isEmpty())he=records.get(0);
                }
            }
            check(he!=null&&he.arabic!=null&&!he.arabic.trim().isEmpty(),
                "HadeethEnc Arabic evidence collection was removed");
            check(!store.references(he.id).isEmpty(),"HadeethEnc Arabic record lost its reference");

            CancellationSignal canceled=new CancellationSignal();canceled.cancel();
            try{
                store.searchPage(marked,50,0,canceled);
                throw new AssertionError("Canceled request continued");
            }catch(OperationCanceledException expected){}
            ExecutorService worker=Executors.newSingleThreadExecutor();
            try{
                Future<?> old=worker.submit(()->{
                    Thread.currentThread().interrupt();
                    try{
                        store.searchPage(plain,50,0);
                        throw new AssertionError("Interrupted request continued");
                    }catch(CancellationException expected){}
                });
                old.get(5,TimeUnit.SECONDS);
                check(worker.submit(()->store.searchPage("bhukhari556",50,0).total)
                    .get(5,TimeUnit.SECONDS)==1,"Canceled search blocked next request");
            }finally{worker.shutdownNow();}
            check(SQLiteDatabase.cancellableQueries.get()>0,
                "Runtime searches did not pass SQLite cancellation signals");
            System.out.println(
                "Production HadithStore: Arabic-only content, references, reader navigation, Arabic search, pagination and cancellation: PASS");
        }
    }
}
