package com.aaris.quran;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.lang.reflect.Field;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CancellationException;
import org.json.JSONObject;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteLimits;

/** Actual immutable translations, including SQLite's older 999-bind connection limit. */
public final class TranslationBatchRuntimeChecks {
    private static int checks,sourceRows;
    private static final AtomicInteger statements=new AtomicInteger(),maximumBinds=new AtomicInteger();
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static void legacyLimit(TranslationStore store)throws Exception{
        // This changes only the pinned host adapter's private read-only connection. Neither
        // the app implementation nor the bundled SQLite file is rewritten for this fixture.
        Field storeDb=TranslationStore.class.getDeclaredField("db");storeDb.setAccessible(true);
        Field connection=SQLiteDatabase.class.getDeclaredField("connection");connection.setAccessible(true);
        ((SQLiteConnection)connection.get(storeDb.get(store))).setLimit(SQLiteLimits.SQLITE_LIMIT_VARIABLE_NUMBER,999);
    }
    private static Map<String,String[]> original(File assets,String edition)throws Exception{
        Map<String,String[]> rows=new LinkedHashMap<>();
        try(Connection source=DriverManager.getConnection("jdbc:sqlite:file:"+new File(assets,"translations.sqlite").getAbsolutePath()+"?mode=ro");
            PreparedStatement query=source.prepareStatement("SELECT ayah_id,text,footnotes FROM translation WHERE edition_id=? ORDER BY ayah_id")){
            query.setString(1,edition);
            try(ResultSet result=query.executeQuery()){
                while(result.next())rows.put(result.getString(1),new String[]{result.getString(2),result.getString(3)});
            }
        }
        return rows;
    }
    private static void exactSource(Map<String,TranslationStore.Entry> found,Collection<String> requested,
                                    Map<String,String[]> original,String edition){
        Set<String> expected=new HashSet<>();
        for(String id:requested)if(id!=null&&!id.isEmpty()&&original.containsKey(id))expected.add(id);
        check(found.keySet().equals(expected),"Batched translation IDs were duplicated, omitted, or invented");
        for(String id:expected){
            TranslationStore.Entry entry=found.get(id);String[] row=original.get(id);
            if(entry==null||!entry.edition.id.equals(edition)||!Objects.equals(entry.text,row[0])||!Objects.equals(entry.footnotes,row[1]))
                throw new AssertionError("Translation edition/text/footnotes differ from the immutable source: "+id);
        }
        sourceRows+=expected.size();check(true,"Every returned translation retains exact source wording, footnotes and edition identity");
    }
    public static void main(String[] args)throws Exception{
        File assets=new File(args[0]);Context context=new Context(assets,new File(args[1]));
        Map<String,String[]> english=original(assets,"english_rwwad"),hindi=original(assets,"hindi_omari");
        check(english.size()==6236&&hindi.size()==6236,"Both actual source editions must cover the bundled Quran");
        List<String> ids=new ArrayList<>(english.keySet());Collections.shuffle(ids,new Random(255032));
        SQLiteDatabase.queryObserver=(sql,signal)->{
            if(sql.startsWith("SELECT ayah_id,text,footnotes FROM translation WHERE edition_id=? AND ayah_id IN (")){
                int binds=(int)sql.chars().filter(cp->cp=='?').count();
                statements.incrementAndGet();maximumBinds.accumulateAndGet(binds,Math::max);
            }
        };
        try{
            try(TranslationStore store=new TranslationStore(context)){
                String manifestVersion=new JSONObject(ContentStore.asset(context,"easy-hindi/manifest.json")).getString("version");
                TranslationStore.Edition easy=store.edition(EasyHindiStore.ID);
                check(easy!=null&&easy.version.equals(manifestVersion)
                                &&easy.attribution().equals("आसान हिंदी · Aaris · v"+manifestVersion),
                    "The reading UI must attribute the actual installed Hindi edition version");
                boolean interrupted=false;
                Thread.currentThread().interrupt();
                try{store.easyHindi.searchText();}
                catch(CancellationException expected){interrupted=true;}
                finally{Thread.interrupted();}
                check(interrupted,"An interrupted Quran index build continued loading every authored Hindi surah");
                legacyLimit(store);statements.set(0);
                Map<String,TranslationStore.Entry> all=store.get("english_rwwad",ids);
                exactSource(all,ids,english,"english_rwwad");
                check(statements.get()==16,"Cold full-corpus translations must use bounded batches, not one query per row");
                List<String> tail=ids.subList(ids.size()-20,ids.size());statements.set(0);
                Map<String,TranslationStore.Entry> cached=store.get("english_rwwad",tail);
                exactSource(cached,tail,english,"english_rwwad");
                check(statements.get()==0,"Recently loaded translations were unnecessarily queried again");
                check(tail.stream().allMatch(id->cached.get(id)==all.get(id)),"A cache hit lost its existing source entry");
            }
            // The old implementation failed at 999 requested IDs: their edition is bind 1000.
            try(TranslationStore store=new TranslationStore(context)){
                legacyLimit(store);List<String> boundary=ids.subList(0,999);statements.set(0);
                exactSource(store.get("english_rwwad",boundary),boundary,english,"english_rwwad");
                check(statements.get()==3,"The historical 999-ID boundary is not split into bounded source reads");
            }
            try(TranslationStore store=new TranslationStore(context)){
                legacyLimit(store);List<String> warmIds=ids.subList(0,100);
                Map<String,TranslationStore.Entry> warm=store.get("english_rwwad",warmIds);
                List<String> request=new ArrayList<>(warmIds);request.addAll(ids.subList(400,1801));
                request.add(ids.get(0));request.add(ids.get(500));request.add(null);request.add("");request.add("Q:115:1");
                statements.set(0);Map<String,TranslationStore.Entry> mixed=store.get("english_rwwad",request);
                exactSource(mixed,request,english,"english_rwwad");
                check(statements.get()==4,"Mixed cache hits or duplicate IDs inflated database reads");
                check(warmIds.stream().allMatch(id->mixed.get(id)==warm.get(id)),
                    "Large missing batches displaced cache-hit values from the returned result");
            }
            try(TranslationStore store=new TranslationStore(context)){
                legacyLimit(store);List<String> small=ids.subList(0,50);
                Map<String,TranslationStore.Entry> first=store.get("english_rwwad",small);
                List<String> repeat=new ArrayList<>(small);repeat.addAll(small);repeat.add(null);repeat.add("");statements.set(0);
                exactSource(store.get("english_rwwad",repeat),repeat,english,"english_rwwad");
                check(statements.get()==0,"Duplicate/null cached IDs triggered additional SQL");
                statements.set(0);Map<String,TranslationStore.Entry> other=store.get("hindi_omari",small);
                exactSource(other,small,hindi,"hindi_omari");
                check(statements.get()==1&&small.stream().allMatch(id->other.get(id)!=first.get(id)),
                    "An edition switch reused another edition's cached source text");
                statements.set(0);
                check(store.get("english_rwwad",Collections.emptyList()).isEmpty(),"Empty IDs produced translations");
                check(store.get("english_rwwad",(Collection<String>)null).isEmpty(),"Null ID collection produced translations");
                check(store.get("english_rwwad",Arrays.asList(null,"",null)).isEmpty(),"Null/empty IDs became source keys");
                check(store.get("missing-edition",small).isEmpty(),"An unknown edition silently chose a different source");
                check(statements.get()==0,"Empty inputs or an unavailable edition queried the source table");
            }
            // Exercise the actual growing-prefix shape that failed at 1,550 with a 512-entry cache.
            try(TranslationStore store=new TranslationStore(context)){
                legacyLimit(store);
                for(int count=50;count<=1600;count+=50){
                    List<String> prefix=ids.subList(0,count);
                    exactSource(store.get("english_rwwad",prefix),prefix,english,"english_rwwad");
                }
            }
            check(maximumBinds.get()==401,"The source read budget was not exercised at its full bound");
        }finally{SQLiteDatabase.queryObserver=null;}
        System.out.println("Translation batch runtime: "+checks+" checks; "+sourceRows+
            " original source rows verified; maximum "+maximumBinds.get()+" binds under a 999-bind limit: PASS");
    }
}
