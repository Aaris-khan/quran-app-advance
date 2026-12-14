package com.aaris.quran;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.aaris.quran.core.HadithQuery;
import com.aaris.quran.core.TextMatch;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Production paging and long-paste work bounds on the actual immutable Hadith pack. */
public final class HadithPagingRuntimeChecks {
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static List<String> ids(HadithStore.SearchPage page){
        List<String> ids=new ArrayList<>();for(HadithStore.Hit hit:page.hits)ids.add(hit.record.id);return ids;
    }
    static void verify(HadithStore store)throws Exception{
        verifyReferenceSyntax(store);
        verifyPlannedReferences(store);
        verifyProbeCacheScope(store);
        verifyHypothesisPaging(store);
        verifyLongRecallBatches(store);
    }
    static void verifyReferenceSyntax(HadithStore store){
        AtomicInteger queries=new AtomicInteger();
        SQLiteDatabase.queryObserver=(sql,signal)->queries.incrementAndGet();
        try{
            for(String raw:Arrays.asList("Bukhari -1","Bukhari +556","Bukhari 1.2","Bukhari 1-2",
                    "Bukhari 1/2","Bukhari 1,2","Bukhari ½","Bukhari 5%","Bukhari [556]",
                    "Bukhari [4] 1","Bukhari −५५६","Bukhari ٥٫٦","Bukhari 1’a","2:3")){
                for(int offset:new int[]{0,50}){
                    HadithStore.SearchPage page=store.searchPage(raw,50,offset);
                    require(page.query.equals(raw)&&page.hits.isEmpty()&&page.total==0&&page.nextOffset==offset,
                        "Malformed number produced a wrong source reference, book browse, or advancing page: "+raw);
                }
            }
            require(queries.get()==0,"Malformed number searches unnecessarily queried the Hadith source database");
        }finally{SQLiteDatabase.queryObserver=null;}
        for(String raw:Arrays.asList("Bukhari:556","Bukhari 5 5 6","Bukhari ५५६.","(Bukhari 556)",
                "Sahih al-Bukhari hadith no. 556","\u200fصحيح البخاري ٥٥٦\u200e")){
            HadithStore.SearchPage page=store.searchPage(raw,50,0);
            require(page.total==1&&page.hits.size()==1&&page.hits.get(0).reference
                    &&page.hits.get(0).record.collectionId.equals("bukhari")&&page.hits.get(0).record.number.equals("556"),
                "Legitimate title, speech digits or copied punctuation lost its exact original source: "+raw);
        }
        System.out.println("Hadith reference syntax: malformed numbers abstain before SQL; original typed/spoken references remain exact: PASS");
    }
    static void verifyPlannedReferences(HadithStore store){
        AtomicInteger references=new AtomicInteger();
        SQLiteDatabase.queryObserver=(sql,signal)->{
            if(sql.contains("h.record_number IN ("))references.incrementAndGet();
        };
        try{
            for(String raw:Arrays.asList("Bukhari "+"1 2 3 ".repeat(10),"1 2 3 ".repeat(10),
                    "Sahih "+"١ ٢ ٣ ".repeat(10))){
                HadithStore.SearchPage page=store.searchPage(raw,100,0);
                require(page.hits.stream().noneMatch(hit->hit.reference),
                    "Extracted numeric memory anchors manufactured an exact Hadith number: "+raw);
            }
            require(references.get()==0,"Generated lexical probes issued numeric-reference SQL");
        }finally{SQLiteDatabase.queryObserver=null;}
        for(String raw:Arrays.asList("Bukhari 123","Bukhari 1 2 3","Sahih ١ ٢ ٣")){
            HadithStore.SearchPage page=store.searchPage(raw,100,0);
            require(!page.hits.isEmpty()&&page.hits.stream().allMatch(hit->hit.reference),
                "A lexical-probe cache replaced a later explicit number lookup: "+raw);
        }
        for(String[] fixture:new String[][]{
                {"Sahih Muslim","muslim","حدثنا قتيبة بن سعيد"},
                {"Muwatta Malik","malik","مالك عن نافع عن ابن عمر"},
                {"Musnad Ahmad","ahmad","حدثنا عبد الله حدثني ابي"}}){
            String raw=fixture[0]+" "+(fixture[2]+" ").repeat(6);
            HadithStore.SearchPage page=store.searchPage(raw,100,0);
            require(!page.hits.isEmpty(),"The scoped recall fixture lost all actual source evidence: "+fixture[0]);
            require(page.hits.stream().allMatch(hit->hit.record.collectionId.equals(fixture[1])),
                "Generated text windows lost the user's explicit collection scope: "+fixture[0]);
        }
        System.out.println("Hadith generated probes: numeric prose remains lexical; explicit references and Muslim/Malik/Ahmad collection scope remain intact: PASS");
    }
    static void verifyProbeCacheScope(HadithStore store)throws Exception{
        Method search=HadithStore.class.getDeclaredMethod("searchPage",String.class,int.class,int.class,
            CancellationSignal.class,int.class,HadithQuery.class);search.setAccessible(true);
        String words="حدثنا قتيبه بن سعيد حدثنا";
        for(String scope:Arrays.asList("Bukhari","Sahih")){
            HadithQuery scoped=HadithQuery.parse(scope+" 12").textProbe(words);
            HadithQuery global=HadithQuery.parse("remembered words").textProbe(scope.toLowerCase(Locale.ROOT)+" "+words);
            require(scoped.raw.equals(global.raw),"The probe collision fixture must have identical display text");
            List<HadithQuery> intents=Arrays.asList(global,scoped);List<HadithStore.SearchPage> originals=new ArrayList<>();
            for(HadithQuery intent:intents){
                HadithStore.SearchPage page=probePage(store,search,intent,200,0);
                require(page.total>100&&page.hits.size()>=100,"Probe scope fixture needs multiple fuzzy source pages");
                int lexicalWords=TextMatch.tokens(intent.text).size();
                for(HadithStore.Hit hit:page.hits){
                    require(hit.match.total==lexicalWords&&!hit.reference&&!hit.topic,
                        "A probe cache reused a different lexical assertion: "+scope);
                    if(intent.collectionId!=null)require(hit.record.collectionId.equals(intent.collectionId),
                        "A globally cached probe escaped the requested collection: "+scope);
                    if(intent.sahihCollections)require(Arrays.asList("bukhari","muslim").contains(hit.record.collectionId),
                        "A globally cached probe escaped the requested Sahih collection group");
                }
                originals.add(page);
            }
            SQLiteDatabase.fullRecordsRead.set(0);
            // Reverse the order and ask for later pages: both distinct semantic requests
            // must retain their own evidence/counts while reusing the completed results.
            for(int at=intents.size()-1;at>=0;at--){
                HadithStore.SearchPage expected=originals.get(at),more=probePage(store,search,intents.get(at),50,50);
                int lexicalWords=TextMatch.tokens(intents.get(at).text).size();
                require(more.total==expected.total&&more.limited==expected.limited&&more.nextOffset==100,
                    "Scope-sensitive probe paging changed its count, limit or cursor");
                require(ids(more).equals(ids(expected).subList(50,100)),
                    "Identical probe display text mixed distinct scoped pages");
                require(more.hits.stream().allMatch(hit->hit.match.total==lexicalWords),
                    "Cached pagination changed the probe's lexical evidence");
            }
            require(SQLiteDatabase.fullRecordsRead.get()==0,"Distinct scope probe caches reread original source bodies");
        }
        System.out.println("Hadith probe cache: same display text keeps distinct lexical evidence, collection/group scopes and stable cached pages: PASS");
    }
    private static HadithStore.SearchPage probePage(HadithStore store,Method search,HadithQuery intent,int cap,int offset)throws Exception{
        return (HadithStore.SearchPage)search.invoke(store,intent.raw,cap,offset,new CancellationSignal(),
            HadithStore.RECALL_CANDIDATE_LIMIT,intent);
    }
    static void verifyHypothesisPaging(HadithStore store){
        String[] queries={"Tirmidhi حدثنا قتيبه بن سعيد حدثنا", "Tirmidhi قتيبه بن سعيد حدثنا",
            "Tirmidhi سعيد حدثنا قتيبه بن"};
        Map<String,HadithStore.SearchPage> originals=new LinkedHashMap<>();
        for(String query:queries){
            HadithStore.SearchPage page=store.searchPage(query,200,0);
            require(page.total>100&&page.hits.size()>=100,"Hypothesis paging fixture needs multiple fuzzy pages: "+query);
            originals.put(query,page);
        }
        SQLiteDatabase.fullRecordsRead.set(0);
        for(String query:queries){
            HadithStore.SearchPage expected=originals.get(query),more=store.searchPage(query,50,50);
            require(more.total==expected.total&&more.nextOffset==100&&more.limited==expected.limited,
                "Interleaving a hypothesis changed its count, cursor or bounded-result disclosure");
            require(ids(more).equals(ids(expected).subList(50,100)),
                "Interleaved pagination duplicated, omitted or reordered a source record");
        }
        require(SQLiteDatabase.fullRecordsRead.get()==0,
            "Paging three hypotheses reread "+SQLiteDatabase.fullRecordsRead.get()+" full narrations instead of reusing their completed results");
        CancellationSignal canceled=new CancellationSignal();canceled.cancel();
        try{store.searchPage(queries[0],50,100,canceled);throw new AssertionError("A cached page ignored cancellation");}
        catch(OperationCanceledException expected){}
        System.out.println("Hadith paging: three interleaved hypotheses, zero source-body rereads, stable page IDs and cancellation: PASS");
    }
    static void verifyLongRecallBatches(HadithStore store)throws Exception{
        // The remembered anchors are deliberately outside one compact window and separated
        // by 1,001 distinct nonexistent words. Every token still gets an attestation lookup;
        // this exercises fewer SQLite round trips without truncating the user's memory.
        String alphabet="ابتثجحخدذرزسشصضطظعغفقكلمنهوي";
        StringBuilder input=new StringBuilder("Bukhari بالنيات ");
        for(int i=0;i<1001;i++){
            input.append("زززززززز").append(alphabet.charAt(i%alphabet.length()))
                .append(alphabet.charAt((i/alphabet.length())%alphabet.length()))
                .append(alphabet.charAt(i/(alphabet.length()*alphabet.length()))).append(' ');
            if(i==500)input.append("انما ");
        }
        input.append("الاعمال");
        HadithQuery intent=HadithQuery.parse(input.toString());
        Method global=HadithStore.class.getDeclaredMethod("globalRecallProbe",HadithQuery.class,CancellationSignal.class);
        global.setAccessible(true);
        AtomicInteger reads=new AtomicInteger();CancellationSignal signal=new CancellationSignal();
        SQLiteDatabase.queryObserver=(sql,received)->{
            if(sql.contains("FROM search_vocabulary")){
                require(received==signal,"Long-memory vocabulary lookup lost its cancellation signal");reads.incrementAndGet();
            }
        };
        String probe;
        try{probe=(String)global.invoke(store,intent,signal);}
        finally{SQLiteDatabase.queryObserver=null;}
        require(TextMatch.tokens(probe).equals(Arrays.asList("بالنيات","انما","الاعمال")),
            "Batched vocabulary lookup dropped an early, middle or trailing attested anchor: "+probe);
        require(reads.get()>1&&reads.get()<=10,
            "Long-paste recall used "+reads.get()+" vocabulary round trips for about 1,000 distinct words");

        AtomicInteger untilCanceled=new AtomicInteger();CancellationSignal stop=new CancellationSignal();
        SQLiteDatabase.queryObserver=(sql,received)->{
            if(sql.contains("FROM search_vocabulary")&&untilCanceled.incrementAndGet()==2)stop.cancel();
        };
        boolean stopped=false;
        try{global.invoke(store,intent,stop);}
        catch(InvocationTargetException error){
            if(error.getCause() instanceof OperationCanceledException)stopped=true;else throw error;
        }finally{SQLiteDatabase.queryObserver=null;}
        require(stopped&&untilCanceled.get()==2,"Cancellation did not stop a long-memory batch before later queries");
        require(!store.searchPage("Bukhari 1",1,0).hits.isEmpty(),"Canceled long-memory lookup blocked a subsequent source read");
        System.out.println("Long-paste vocabulary: "+reads.get()+" batches, complete distant anchors and cancellation: PASS");
    }
    public static void main(String[] args)throws Exception{
        Context context=new Context(new File(args[0]),new File(args[1]));
        try(HadithStore store=HadithStore.openIfBundled(context)){
            require(store!=null,"Missing bundled Hadith pack");verify(store);
        }
    }
}
