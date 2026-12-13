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
        verifyHypothesisPaging(store);
        verifyLongRecallBatches(store);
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
