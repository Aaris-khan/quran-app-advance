package com.aaris.quran;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.aaris.quran.core.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Executes the actual federator and HadithStore on the pinned host SQLite adapter. */
public final class FederatedRuntimeChecks {
    private static int checks;
    private static void check(boolean value,String message) {
        checks++;
        if(!value)throw new AssertionError(message);
    }
    private static SearchEngine engine(int documents,String wording) {
        List<SearchEngine.Document> docs=new ArrayList<>();
        for(int i=1;i<=documents;i++)docs.add(new SearchEngine.Document(
            new Ayah(2,i,wording,References.sha256(wording),i),""));
        return new SearchEngine(docs);
    }
    private static void ordered(List<FederatedSearch.Entry> entries) {
        Set<String> ids=new HashSet<>();
        for(int i=0;i<entries.size();i++) {
            if(!ids.add(entries.get(i).id))throw new AssertionError("Repeated source identity in unified list");
            if(i>0&&FederatedSearch.ORDER.compare(entries.get(i-1),entries.get(i))>0)
                throw new AssertionError("Loaded results are not ordered by descending evidence");
        }
        check(true,"Loaded source entries are unique and ordered");
    }
    private static int rank(List<FederatedSearch.Entry> entries,String id){
        for(int i=0;i<entries.size();i++)if(entries.get(i).id.equals(id))return i+1;
        return -1;
    }
    private static int firstHadith(List<FederatedSearch.Entry> entries){
        for(int i=0;i<entries.size();i++)if(entries.get(i).hadith!=null)return i+1;
        return -1;
    }
    private static void samples(List<FederatedSearch.Entry> target,List<FederatedSearch.Entry> entries){
        if(entries.isEmpty())return;
        for(int at:new int[]{0,entries.size()/2,entries.size()-1})target.add(entries.get(at));
    }
    private static void comparatorContract(List<FederatedSearch.Entry> entries){
        // Mixed actual references, literal/translated words, verified spacing, topics,
        // pronunciation and weak meanings must admit one global order, not pairwise exceptions.
        int size=entries.size();int[][] order=new int[size][size];
        for(int a=0;a<size;a++)for(int b=0;b<size;b++)
            order[a][b]=Integer.signum(FederatedSearch.ORDER.compare(entries.get(a),entries.get(b)));
        for(int a=0;a<size;a++)for(int b=0;b<size;b++){
            if(order[a][b]!=-order[b][a])throw new AssertionError("Federated comparator is not antisymmetric");
            for(int c=0;c<size;c++)if(order[a][b]<=0&&order[b][c]<=0&&order[a][c]>0)
                throw new AssertionError("Federated evidence tiers form an ordering cycle: "+
                    entries.get(a).id+" / "+entries.get(b).id+" / "+entries.get(c).id);
        }
        check(true,"Actual cross-corpus evidence ordering is antisymmetric and transitive");
        List<FederatedSearch.Entry> sorted=new ArrayList<>(entries);sorted.sort(FederatedSearch.ORDER);
        List<String> expected=new ArrayList<>();for(FederatedSearch.Entry entry:sorted)expected.add(entry.id);
        for(int seed=0;seed<8;seed++){
            List<FederatedSearch.Entry> shuffled=new ArrayList<>(entries);Collections.shuffle(shuffled,new Random(seed));
            shuffled.sort(FederatedSearch.ORDER);List<String> found=new ArrayList<>();
            for(FederatedSearch.Entry entry:shuffled)found.add(entry.id);
            check(found.equals(expected),"Input order changed ranked source identities");
        }
        System.out.println("Actual federated comparator: "+size+" mixed evidence entries; all triples and 8 input permutations: PASS");
    }
    private static void actualTopicRanking(SearchEngine search,ContentStore content,HadithStore hadith){
        List<FederatedSearch.Entry> evidence=new ArrayList<>();
        HadithStore.Record intentions=hadith.searchPage("Bukhari 1",1,0).hits.get(0).record;
        for(String query:Arrays.asList("बुखारी हदीस नं. १","Bukhari num. 1")){
            FederatedSearch.HadithLane lane=FederatedSearch.hadith(hadith,Collections.singletonList(query),UnifiedQuery.ALL,null);
            check(lane.entries.containsKey(intentions.id)&&lane.entries.get(intentions.id).reference(),
                "A numbered lookup must keep the exact collection and record: "+query);
        }
        for(String query:Arrays.asList("Quran-2:255","Quran"+" ".repeat(260)+"2:255","2"+" ".repeat(260)+"255")){
            check(!QuranReference.parse(query).isValid(),"The complete query is not a reference");
            FederatedSearch.QuranLane lane=FederatedSearch.quran(content,()->search,Collections.singletonList(query),UnifiedQuery.ALL,false,null);
            check(lane.entries.values().stream().noneMatch(FederatedSearch.Entry::reference),
                "Cleanup promoted an unverified input to a direct coordinate");
            check(search.search(query,10).results.stream().noneMatch(result->result.reference),
                "Whitespace compaction manufactured a reference");
        }
        for(String query:Arrays.asList("अमल नीयत","मुझे नीयत वाली हदीस दिखाओ","patience","parents kindness","सब्र","नमाज़")){
            List<String> inputs=Collections.singletonList(query);
            // A normal ALL request naming Hadith owns only that corpus. Force each scope
            // for this one comparator fixture so the old Quran collision still exercises
            // relative evidence ordering independently of the source-intent router.
            boolean forcedScopes=query.equals("मुझे नीयत वाली हदीस दिखाओ");
            FederatedSearch.QuranLane quran=FederatedSearch.quran(search,inputs,forcedScopes?UnifiedQuery.QURAN:UnifiedQuery.ALL,false,null);
            FederatedSearch.HadithLane topics=FederatedSearch.hadith(hadith,inputs,forcedScopes?UnifiedQuery.HADITH:UnifiedQuery.ALL,null);
            List<FederatedSearch.Entry> hits=FederatedSearch.merge(quran,topics);ordered(hits);
            int first=firstHadith(hits);
            check(first>0&&!quran.entries.isEmpty(),"The actual topic fixture must exercise both corpora: "+query);
            check(topics.entries.values().stream().allMatch(entry->entry.hadith.topic&&!entry.match().phrase),
                "Topic ordering must not relabel curated evidence as an original phrase");
            for(FederatedSearch.Entry entry:topics.entries.values()){
                check(entry.query.equals(query),"Reranking changed the user's original topic query");
                check(TextMatch.tokens(entry.hadith.record.arabic).containsAll(TextMatch.tokens(entry.hadith.evidenceQuery)),
                    "A ranked topic lost its original Arabic source witness");
            }
            if(query.equals("अमल नीयत")||query.equals("मुझे नीयत वाली हदीस दिखाओ")){
                check(first<=50,"Grounded Hadith topics are outside the first page: "+query+" rank "+first);
                FederatedSearch.Entry firstTopic=hits.get(first-1);
                for(FederatedSearch.Entry earlier:hits.subList(0,first-1))
                    check(earlier.quran!=null&&earlier.quran.meaning&&TextMatch.compareRank(earlier.match(),firstTopic.match())<0,
                        "A weaker Quran meaning precedes a grounded Hadith topic solely because of its corpus");
                int sourceRank=rank(hits,intentions.id);
                check(sourceRank>0&&sourceRank<=50,"The known intentions source is outside the first page: "+query);
                check(hits.get(sourceRank-1).hadith.record.arabic.equals(intentions.arabic),
                    "Federated topic ranking changed the archived Bukhari source");
                if(query.equals("मुझे नीयत वाली हदीस दिखाओ"))
                    check(rank(hits,"Q:10:87")>sourceRank,
                        "A weak नियत spelling/meaning collision buried the witnessed intentions Hadith");
            }else if(query.equals("patience")){
                check(first<=50,"Dozens of weak Quran meanings still hide the matching Hadith topics: rank "+first);
                check(rank(hits,"Q:103:3")>0&&rank(hits,"Q:103:3")<first,
                    "An attested original translation lost priority to a topic suggestion");
            }else if(query.equals("parents kindness")){
                check(hits.get(0).id.equals("Q:17:23")&&first>1&&first<=50,
                    "Complete original translation evidence must precede topics without hiding them");
            }else{
                // These actual single-word queries have more than50 complete Quran matches.
                // A corpus-discovery control owns discoverability; ranking retains source proof.
                check(first>50,"Single-topic fixture no longer exercises the corpus-discovery cutoff");
                check(hits.subList(0,50).stream().allMatch(entry->entry.quran!=null&&!entry.quran.meaning
                        &&entry.match().exact==entry.match().total),
                    "A generic topic displaced complete original wording from the first page");
            }
            samples(evidence,new ArrayList<>(quran.entries.values()));samples(evidence,new ArrayList<>(topics.entries.values()));
            System.out.println("Actual "+(forcedScopes?"forced-scope":"ALL")+" topic ranking: "+query+" -> first Hadith "+first+
                "; "+quran.entries.size()+" Quran / "+topics.totalForSingleQuery()+" Hadith source matches");
        }
        FederatedSearch.HadithLane topic=FederatedSearch.hadith(hadith,Collections.singletonList("अमल नीयत"),UnifiedQuery.ALL,null);
        FederatedSearch.QuranLane quotation=FederatedSearch.quran(search,Collections.singletonList("قل هو الله احد"),UnifiedQuery.ALL,false,null);
        List<FederatedSearch.Entry> quotedAndTopics=FederatedSearch.merge(quotation,topic);ordered(quotedAndTopics);
        check(quotedAndTopics.get(0).id.equals("Q:112:1")&&!quotedAndTopics.get(0).quran.meaning,
            "A complete Quran quotation must outrank Hadith topic suggestions");
        samples(evidence,new ArrayList<>(quotation.entries.values()));
        for(String query:Arrays.asList("قلهواللهاحد","rahman rahim")){
            FederatedSearch.QuranLane lane=FederatedSearch.quran(search,Collections.singletonList(query),UnifiedQuery.ALL,false,null);
            samples(evidence,new ArrayList<>(lane.entries.values()));
        }
        FederatedSearch.HadithLane literal=FederatedSearch.hadith(hadith,Collections.singletonList("إنما الأعمال بالنيات"),UnifiedQuery.ALL,null);
        FederatedSearch.QuranLane meanings=FederatedSearch.quran(search,Collections.singletonList("मुझे नीयत वाली आयत दिखाओ"),UnifiedQuery.ALL,false,null);
        List<FederatedSearch.Entry> literalAndMeanings=FederatedSearch.merge(meanings,literal);ordered(literalAndMeanings);
        check(!literalAndMeanings.isEmpty()&&literalAndMeanings.get(0).hadith!=null
                &&!literalAndMeanings.get(0).hadith.topic&&literalAndMeanings.get(0).match().phrase,
            "A complete Hadith quotation must outrank Quran meaning suggestions");
        samples(evidence,new ArrayList<>(literal.entries.values()));samples(evidence,new ArrayList<>(meanings.entries.values()));
        SearchEngine.Response reference=SearchEngine.reference("25,32",content.ayah("Q:25:32"));
        FederatedSearch.Entry quranReference=new FederatedSearch.Entry(reference,reference.results.get(0),0);
        HadithStore.SearchPage hadithReference=hadith.searchPage("Bukhari 1",1,0);
        FederatedSearch.Entry directHadith=new FederatedSearch.Entry(hadithReference.query,hadithReference.hits.get(0),0);
        evidence.add(quranReference);evidence.add(directHadith);
        check(evidence.stream().filter(entry->!entry.reference()).allMatch(entry->
                FederatedSearch.ORDER.compare(quranReference,entry)<0&&FederatedSearch.ORDER.compare(directHadith,entry)<0),
            "An exact coordinate/reference must outrank lexical and topic suggestions");
        SearchEngine.Response phone=search.search("rahman rahim",10);
        evidence.add(new FederatedSearch.Entry(phone,phone.results.get(0),0));
        evidence.add(new FederatedSearch.Entry(phone,phone.results.get(0),1));
        comparatorContract(evidence);
    }
    private static void actualRequestedCorpus(SearchEngine search,ContentStore content,HadithStore hadith){
        HadithStore.Record intentions=hadith.searchPage("Bukhari 1",1,0).hits.get(0).record;
        for(String query:Arrays.asList("मुझे नीयत वाली हदीस दिखाओ","find hadith about actions intentions")){
            List<String> inputs=Collections.singletonList(query);
            FederatedSearch.QuranLane quran=FederatedSearch.quran(content,
                ()->{throw new AssertionError("An explicit Hadith request started the Quran index");},
                inputs,UnifiedQuery.ALL,false,null);
            FederatedSearch.HadithLane source=FederatedSearch.hadith(hadith,inputs,UnifiedQuery.ALL,null);
            check(quran.entries.isEmpty()&&quran.responses.isEmpty(),"An explicit Hadith request admitted unrelated Quran results");
            FederatedSearch.Entry target=source.entries.get(intentions.id);
            check(target!=null&&target.hadith.topic&&target.hadith.record.arabic.equals(intentions.arabic),
                "Requested Hadith routing lost or rewrote its known Bukhari source");
            check(source.pages.containsKey(query)&&target.query.equals(query),"Corpus routing changed the original search question");
            List<FederatedSearch.Entry> hits=FederatedSearch.merge(quran,source);ordered(hits);
            check(firstHadith(hits)==1,"The explicitly requested corpus is not immediately visible");
            System.out.println("Actual requested corpus: "+query+" -> Hadith only; Bukhari 1 retained");
        }
        String query="मुझे नमाज और सब्र वाली आयत दिखाओ";List<String> inputs=Collections.singletonList(query);
        FederatedSearch.QuranLane quran=FederatedSearch.quran(search,inputs,UnifiedQuery.ALL,false,null);
        FederatedSearch.HadithLane hadithLane=FederatedSearch.hadith(hadith,inputs,UnifiedQuery.ALL,null);
        check(quran.entries.containsKey("Q:2:45"),"Requested Quran routing lost its actual prayer/patience ayah");
        check(hadithLane.entries.isEmpty()&&hadithLane.pages.isEmpty(),"An explicit ayah request searched the unrequested Hadith corpus");
        check(quran.responses.stream().allMatch(response->response.query.equals(query)),"Requested Quran routing replaced the question");
        System.out.println("Actual requested corpus: "+query+" -> Quran only; Q:2:45 retained");
    }
    private static void actualQuranFactory(Context context,HadithStore hadith)throws Exception {
        // Exercise the same factory as MainActivity, including authored Hindi and its Hinglish
        // shadows. A raw translations-only TSV misses those candidates and cannot guard the UI.
        try(ContentStore content=new ContentStore(context);TranslationStore translations=new TranslationStore(context)){
            SearchEngine early=content.buildRecitationSearch();
            for(String[] expected:new String[][]{{"الحق ولاتلبسوا بالبطل","Q:2:42"},{"المستقيم اهدناالصراط","Q:1:6"}}){
                FederatedSearch.Plan plan=new FederatedSearch.Plan(Collections.singletonList(expected[0]),UnifiedQuery.QURAN,null);
                FederatedSearch.QuranLane preview=FederatedSearch.quran(content,()->early,plan,true,null,true);
                List<FederatedSearch.Entry> hits=FederatedSearch.merge(preview,null);
                check(preview.provisional&&!hits.isEmpty()&&hits.get(0).id.equals(expected[1])
                        &&preview.responses.get(0).trace.containsKey("arabic_preview"),"Cold Arabic result lost "+expected[1]);
                check(hits.get(0).match().spacingRepaired&&!hits.get(0).match().verifiedSpacing
                        &&!hits.get(0).reference()&&!hits.get(0).match().phrase,"Provisional result claimed a literal source");
            }
            SearchEngine search=content.buildSearch(translations);Set<String> forward=null;
            for(String raw:Arrays.asList("2 255 ".repeat(40),"chapter 2 verse 255 ".repeat(150))){
                FederatedSearch.QuranLane planned=FederatedSearch.quran(content,()->search,
                    Collections.singletonList(raw),UnifiedQuery.ALL,false,null);
                check(planned.responses.size()==1&&planned.responses.get(0).intent.equals("LONG_TEXT"),
                    "Compacted numeric prose changed its original long-text intent in the production factory");
                check(planned.entries.values().stream().noneMatch(entry->entry.reference()),
                    "A planned numeric window manufactured an exact reference to a real Quran source");
            }
            for(String query:Arrays.asList("rahman rahim","rahim rahman","rahmaan raheem","रहमान रहीम")){
                FederatedSearch.QuranLane lane=FederatedSearch.quran(search,Collections.singletonList(query),UnifiedQuery.ALL,false,null);
                List<FederatedSearch.Entry> hits=FederatedSearch.merge(lane,null);ordered(hits);
                check(!hits.isEmpty()&&hits.get(0).id.equals("Q:1:3"),"Direct pronunciation must beat a prefatory basmala or vowel collision: "+query);
                check(hits.get(0).quran.pronunciation&&hits.get(0).match().exact==0&&!hits.get(0).match().phrase,
                    "A pronunciation result claimed an exact original quotation");
                if(query.equals("rahman rahim"))forward=new HashSet<>(lane.entries.keySet());
                if(query.equals("rahim rahman"))check(forward.equals(lane.entries.keySet()),"Reordered same words changed production-factory recall");
                for(FederatedSearch.Entry hit:hits)if(hit.quran.pronunciation&&(hit.match().exact!=0||hit.match().phrase))
                    throw new AssertionError("Lossy-key equality escaped as literal evidence");
                System.out.println("Actual Quran factory: "+query+" -> "+hits.get(0).id+"; "+hits.size()+" candidates");
            }
            for(String[] expected:new String[][]{{"sabr","Q:103:3"},{"allazena yomenona bil gaib wa yuqimunas salat","Q:2:3"},{"la taqrabu zina","Q:17:32"}}){
                List<FederatedSearch.Entry> hits=FederatedSearch.merge(FederatedSearch.quran(search,Collections.singletonList(expected[0]),UnifiedQuery.ALL,false,null),null);
                check(!hits.isEmpty()&&hits.get(0).id.equals(expected[1]),"Existing source/meaning or explicit-negative pronunciation regressed: "+expected[0]+" -> "+hits.stream().limit(3).map(hit->hit.id+" "+hit.quran.reasons).collect(java.util.stream.Collectors.toList()));
            }
            // Actual archived Q4:29 wording must not admit Q2:54/Q4:66 by silently dropping
            // ولا or by repairing it to ولو. These are lexical polarity safeguards, not an
            // interpretation of every sentence in those ayahs.
            for(String query:Arrays.asList("ولا تقتلوا أنفسكم","أنفسكم ولا تقتلوا")){
                List<SearchEngine.Result> hits=search.search(query,6236).results;
                check(hits.stream().anyMatch(hit->hit.ayah.id.equals("Q:4:29")),
                    "The witnessed negative source disappeared: "+query);
                check(hits.stream().noneMatch(hit->hit.ayah.id.equals("Q:2:54")||hit.ayah.id.equals("Q:4:66")),
                    "Joined Arabic negation was ignored or repaired into a nonnegative source: "+query);
            }
            String longNegative="زززز ".repeat(111)+" ولا تقتلوا أنفسكم "+"زززز ".repeat(35);
            List<SearchEngine.Result> longHits=search.search(longNegative,6236).results;
            check(longHits.stream().anyMatch(hit->hit.ayah.id.equals("Q:4:29")),
                "Protected long-query context lost its actual Quran source");
            check(longHits.stream().noneMatch(hit->hit.ayah.id.equals("Q:2:54")||hit.ayah.id.equals("Q:4:66")),
                "A character-window boundary bypassed the original Quran query's negative witness");
            String independent="ولا تقتلوا أنفسكم "+"زززز ".repeat(150)+"اهدنا الصراط المستقيم";
            check(search.search(independent,6236).results.stream().anyMatch(hit->hit.ayah.id.equals("Q:1:6")),
                "An unrelated negative contaminated a separate positive Quran quotation");
            for(String[] expected:new String[][]{{"قلهواللهاحد","Q:112:1"},
                    {"ولاتقتلواانفسكم","Q:4:29"},{"ولاتقتلوا انفسكم","Q:4:29"}}){
                List<String> inputs=Collections.singletonList(expected[0]);
                FederatedSearch.QuranLane quran=FederatedSearch.quran(search,inputs,UnifiedQuery.ALL,false,null);
                FederatedSearch.HadithLane quotations=FederatedSearch.hadith(hadith,inputs,UnifiedQuery.ALL,null);
                List<FederatedSearch.Entry> hits=FederatedSearch.merge(quran,quotations);ordered(hits);
                check(!hits.isEmpty()&&hits.get(0).id.equals(expected[1]),
                    "Hadith quotations buried an equally attested compact Quran source outside the visible first page: "+expected[0]);
                TextMatch match=hits.get(0).match();
                check(match.verifiedSpacing&&match.spacingRepaired&&match.exact==0&&!match.phrase,
                    "Verified spacing priority fabricated literal original-query evidence");
                check(hits.get(0).query.equals(expected[0])&&!hits.get(0).quran.evidenceQuery.isEmpty(),
                    "Federated source proof lost original query identity or highlight provenance");
                if(expected[1].equals("Q:112:1"))
                    check(quotations.entries.size()>50,"The actual quoted-source fixture no longer exercises the first-page cutoff");
                else check(hits.stream().noneMatch(hit->hit.id.equals("Q:2:54")||hit.id.equals("Q:4:66")),
                    "An unsupported negative Quran match escaped into federation");
                System.out.println("Actual joined Quran federation: "+expected[0]+" -> "+hits.get(0).id+
                    "; "+quotations.entries.size()+" Hadith quotations remain accessible");
            }
            actualTopicRanking(search,content,hadith);
            actualRequestedCorpus(search,content,hadith);
        }
    }
    public static void main(String[] args)throws Exception {
        List<String> queries=FederatedSearch.queries("  alpha  beta  ",
            Arrays.asList("alpha beta","alpha\tbeta","alpha\u00a0beta",null,"gamma","delta","ignored"));
        check(queries.size()==3&&queries.get(0).equals("alpha  beta")&&queries.get(1).equals("gamma"),
            "Duplicate spacing variants must not consume the N-best budget or alter the displayed wording");
        check(FederatedSearch.queries("not alpha",Arrays.asList("alpha","नहीं alpha")).size()==3,
            "Distinct polarity and scripts are not collapsed as duplicate alternatives");
        check(FederatedSearch.queries(null,Arrays.asList(null,"\u00a0\t")).isEmpty(),
            "Whitespace-only alternatives do not trigger retrieval");
        String pasted="remembered passage ".repeat(1000);
        check(FederatedSearch.queries(pasted,null).get(0).equals(pasted.trim()),
            "Long pasted input is preserved for bounded retrieval planning");

        SearchEngine many=engine(205,"كلمة مميزة");
        FederatedSearch.QuranLane typed=FederatedSearch.quran(many,
            Collections.singletonList("كلمة مميزة"),UnifiedQuery.ALL,false,null);
        FederatedSearch.QuranLane voice=FederatedSearch.quran(many,
            Collections.singletonList("كلمة مميزة"),UnifiedQuery.ALL,true,null);
        check(typed.entries.size()==205&&!typed.limited,"Typed search exposes all fixture occurrences");
        check(voice.entries.size()==200&&voice.limited,"Voice search has an explicit, accurately marked cap");
        FederatedSearch.QuranLane exactCap=FederatedSearch.quran(engine(200,"كلمة مميزة"),
            Collections.singletonList("كلمة مميزة"),UnifiedQuery.ALL,true,null);
        check(exactCap.entries.size()==200&&!exactCap.limited,"Exactly 200 results must not claim nonexistent additional hits");
        check(FederatedSearch.quran(many,Collections.singletonList("Bukhari 556"),UnifiedQuery.ALL,false,null).entries.isEmpty(),
            "Explicit Hadith references cannot retrieve Quran pronunciation guesses");
        FederatedSearch.QuranLane repeated=FederatedSearch.quran(many,
            Arrays.asList("كلمة مميزة","كلمة   مميزة","كلمة مميزة"),UnifiedQuery.ALL,false,null);
        check(repeated.responses.size()==1&&repeated.entries.size()==typed.entries.size(),
            "Direct callers also receive bounded, duplicate-free query processing");

        UnifiedQuery primary=UnifiedQuery.parse("2:255",UnifiedQuery.ALL);
        FederatedSearch.Plan routed=new FederatedSearch.Plan(Arrays.asList("2:255","2:255","Bukhari 556"),UnifiedQuery.ALL,primary);
        check(routed.intents.size()==2&&routed.intents.get(0)==primary&&routed.quran&&routed.hadith&&routed.referencesOnly
                &&routed.canPreview,"One shared interpretation per distinct voice alternative");
        FederatedSearch.Plan changedScope=new FederatedSearch.Plan(routed.inputs,UnifiedQuery.HADITH,null);
        check(!changedScope.quran&&changedScope.hadith&&!changedScope.canPreview,"A new scope owns a separate plan");

        CancellationSignal canceled=new CancellationSignal();canceled.cancel();
        boolean stopped=false;
        try { FederatedSearch.quran(many,Collections.emptyList(),UnifiedQuery.ALL,false,canceled); }
        catch(OperationCanceledException expected){stopped=true;}
        check(stopped,"Cancellation is checked even for an empty Quran request");
        stopped=false;
        try { FederatedSearch.hadith(null,Collections.emptyList(),UnifiedQuery.ALL,canceled); }
        catch(OperationCanceledException expected){stopped=true;}
        check(stopped,"Cancellation is checked before an absent corpus returns");
        stopped=false;Thread.currentThread().interrupt();
        try { FederatedSearch.quran(many,Collections.singletonList("كلمة"),UnifiedQuery.ALL,false,null); }
        catch(CancellationException expected){stopped=true;}
        finally { Thread.interrupted(); }
        check(stopped,"Worker interruption cancels a request before retrieval");

        Context context=new Context(new File(args[0]),new File(args[1]));
        try(HadithStore store=HadithStore.openIfBundled(context)) {
            check(store!=null,"The pinned Arabic Hadith corpus must be present for this test");
            actualQuranFactory(context,store);
            String phrase="حدثنا قتيبة بن سعيد حدثنا";
            List<String> one=Collections.singletonList(phrase);
            FederatedSearch.HadithLane first=FederatedSearch.hadith(store,one,UnifiedQuery.ALL,null);
            int total=first.totalForSingleQuery();
            check(total>200&&first.entries.size()==100&&first.hasMore(),
                "Common Hadith phrases return a first page and the total source occurrence count");
            FederatedSearch.HadithLane duplicates=FederatedSearch.hadith(store,
                Arrays.asList(phrase,phrase.replace(" ","   "),phrase),UnifiedQuery.ALL,null);
            check(duplicates.pages.size()==1&&duplicates.entries.keySet().equals(first.entries.keySet()),
                "Repeated N-best alternatives cannot duplicate pages or inflate evidence");
            for(String id:first.entries.keySet())
                if(first.entries.get(id).match().score!=duplicates.entries.get(id).match().score)
                    throw new AssertionError("Duplicate alternatives inflated a match score");
            check(true,"Duplicate alternatives leave match evidence unchanged");

            FederatedSearch.QuranLane sameWording=FederatedSearch.quran(engine(1,phrase),one,
                UnifiedQuery.ALL,false,null);
            List<FederatedSearch.Entry> mixed=FederatedSearch.merge(sameWording,first);
            ordered(mixed);
            check(mixed.get(0).quran!=null,"Equivalent exact wording in both corpora keeps the Quran coordinate first");
            check(FederatedSearch.hadith(store,Collections.singletonList("2:255"),UnifiedQuery.ALL,null).pages.isEmpty(),
                "Quran coordinates skip Hadith entirely");

            FederatedSearch.HadithLane next=FederatedSearch.more(store,first,null);
            check(first.entries.size()==100&&first.pages.get(phrase).offset==0,
                "Loading another page must not mutate the snapshot still on screen");
            check(next.entries.size()>first.entries.size()&&next.entries.keySet().containsAll(first.entries.keySet()),
                "Pagination retains previous hits and adds the next source page");
            int pages=1;
            while(next.hasMore()) {
                int previous=next.entries.size();next=FederatedSearch.more(store,next,null);pages++;
                check(next.entries.size()>previous,"Each available page must advance its source cursor");
                if(pages>100)throw new AssertionError("Pagination did not terminate");
            }
            check(next.entries.size()==total&&next.totalForSingleQuery()==total,
                "Every exact phrase occurrence remains reachable without duplicate IDs");
            ordered(FederatedSearch.merge(sameWording,next));
            stopped=false;
            try { FederatedSearch.more(store,first,canceled); }
            catch(OperationCanceledException expected){stopped=true;}
            check(stopped&&first.entries.size()==100,"Canceled pagination cannot change the displayed snapshot");

            FederatedSearch.HadithLane stalled=new FederatedSearch.HadithLane();
            stalled.pages.put("fixture",new HadithStore.SearchPage("fixture",Collections.emptyList(),50,10,false,10));
            check(!stalled.hasMore(),"A non-progressing source cursor cannot create an endless load-more action");
        }
        System.out.println("Federated runtime checks passed: "+checks+" (host adapter; not a phone benchmark)");
    }
}
