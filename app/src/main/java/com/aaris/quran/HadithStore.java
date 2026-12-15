package com.aaris.quran;

import android.content.Context;
import com.aaris.quran.core.Arabic;
import com.aaris.quran.core.ArabicPassage;
import com.aaris.quran.core.ArabicSoundProbes;
import com.aaris.quran.core.TextMatch;
import com.aaris.quran.core.HadithQuery;
import com.aaris.quran.core.HadithSearchPlan;
import com.aaris.quran.core.HadithRecallQuery;
import com.aaris.quran.core.HadithTopicQuery;
import com.aaris.quran.core.WordSpacing;
import android.os.Build;
import android.os.CancellationSignal;
import java.util.concurrent.CancellationException;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/** Verified APK-bundled Hadith content. Source records are read-only; user data lives elsewhere. */
final class HadithStore implements AutoCloseable {
    static final class CollectionInfo {
        final String id,group,nameEn,nameAr,edition; final int count;
        CollectionInfo(Cursor c){id=c.getString(0);group=c.getString(1);nameEn=c.getString(2);
            nameAr=c.getString(3);edition=c.getString(4);count=c.getInt(5);}
    }
    static final class BookInfo {
        final String id,collectionId,number,nameEn,nameAr; final int count;
        BookInfo(Cursor c){id=c.getString(0);collectionId=c.getString(1);number=c.getString(2);
            nameEn=c.getString(3);nameAr=c.getString(4);count=c.getInt(5);}
    }
    static final class ChapterInfo {
        final String id,collectionId,bookId,number,nameEn,nameAr; final int count;
        ChapterInfo(Cursor c){id=c.getString(0);collectionId=c.getString(1);bookId=c.getString(2);
            number=c.getString(3);nameEn=c.getString(4);nameAr=c.getString(5);count=c.getInt(6);}
    }
    static final class Record {
        final String id,collectionId,bookId,chapterId,number,arabic,sourceRef;
        Record(Cursor c){id=c.getString(0);collectionId=c.getString(1);bookId=c.getString(2);
            chapterId=c.getString(3);number=c.getString(4);arabic=c.getString(5);sourceRef=c.getString(6);}
    }

    static final class Neighbors {
        final String previousId, nextId;
        Neighbors(String previousId, String nextId) {
            this.previousId=previousId;
            this.nextId=nextId;
        }
    }
    private static final String RECORD_COLUMNS =
        "h.id,h.collection_id,h.book_id,h.chapter_id,h.record_number,h.arabic,h.source_ref";
    private SQLiteDatabase db;
    private final HadithQuery.Titles collectionTitles;
    private static final int SPELLING_CACHE_LIMIT=256;
    private final Map<String,List<String>> spellingCache=Collections.synchronizedMap(new LinkedHashMap<String,List<String>>(64,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,List<String>> eldest){return size()>SPELLING_CACHE_LIMIT;}
    });
    private final List<CollectionInfo> collectionCache;
    final String packHash,packId,contentVersion,sourceName,sourceVersion,redistributionBasis;
    final long packBytes;
    final int recordCount,collectionCount;
    final Set<String> languageCoverage;

    static HadithStore openIfBundled(Context context) throws Exception {
        boolean manifest=false,database=false;
        String[] root=context.getAssets().list("");
        if(root!=null)for(String name:root){
            if("hadith-manifest.json".equals(name))manifest=true;
            if("hadith.sqlite".equals(name))database=true;
        }
        if(!manifest&&!database)return null;
        if(manifest!=database)throw new IOException("Incomplete bundled Hadith pack");
        return new HadithStore(context);
    }

    private static String verificationValue(String hash,long bytes,long modified){
        return hash+"\n"+bytes+"\n"+modified+"\n";
    }
    private static void verifyInstalledPack(File target,String packHash) throws Exception {
        // Newer SQLite versions ask FTS5 to run its integrity-check command during quick_check.
        // Verify the already checksummed private file with a writable connection for that check.
        int flags=SQLiteDatabase.OPEN_READWRITE|SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        SQLiteDatabase verification=Build.VERSION.SDK_INT>=28
                ? SQLiteDatabase.openDatabase(target,new SQLiteDatabase.OpenParams.Builder()
                        .setOpenFlags(flags).setJournalMode(SQLiteDatabase.JOURNAL_MODE_DELETE).build())
                : SQLiteDatabase.openDatabase(target.getAbsolutePath(),null,flags);
        try(SQLiteDatabase opened=verification;Cursor result=opened.rawQuery("PRAGMA quick_check",null)){
            if(!result.moveToFirst()||!"ok".equals(result.getString(0)))throw new IOException("Hadith integrity check failed");
        }
        if(!packHash.equals(ContentStore.hash(target)))throw new IOException("Hadith pack changed during verification");
    }
    private static boolean verificationMarkerMatches(File marker,File target,String hash,long bytes){
        if(!marker.isFile()||!target.isFile()||target.length()!=bytes)return false;
        try(InputStream in=new FileInputStream(marker);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buffer=new byte[256];int n,total=0;
            while((n=in.read(buffer))!=-1){
                total+=n;if(total>512)return false;out.write(buffer,0,n);
            }
            return verificationValue(hash,bytes,target.lastModified()).equals(out.toString("UTF-8"));
        }catch(IOException ignored){return false;}
    }
    private static void writeVerificationMarker(File marker,File target,String hash,long bytes)throws IOException{
        File temp=new File(marker.getParentFile(),marker.getName()+".tmp");
        if(temp.exists()&&!temp.delete())throw new IOException("Cannot clear Hadith verification staging file");
        byte[] value=verificationValue(hash,bytes,target.lastModified()).getBytes("UTF-8");
        try(FileOutputStream out=new FileOutputStream(temp)){out.write(value);out.getFD().sync();}
        if(marker.exists()&&!marker.delete()){temp.delete();throw new IOException("Cannot replace Hadith verification marker");}
        if(!temp.renameTo(marker)){temp.delete();throw new IOException("Cannot install Hadith verification marker");}
    }
    private static void cleanupOldPacks(File folder,File keepDatabase,File keepMarker){
        File[] files=folder.listFiles();if(files==null)return;
        for(File file:files){
            String name=file.getName();
            if(file.equals(keepDatabase)||file.equals(keepMarker))continue;
            if((name.startsWith("hadith-")&&(name.endsWith(".sqlite")||name.endsWith(".sqlite.verified")))||
               name.equals("hadith-install.tmp"))file.delete(); // Best-effort cleanup after current pack verified.
        }
    }

    private HadithStore(Context context) throws Exception {
        JSONObject manifest=new JSONObject(ContentStore.asset(context,"hadith-manifest.json"));
        if(manifest.getInt("schema_version")!=3||!manifest.optBoolean("arabic_only",false))
            throw new IOException("Unsupported/non-Arabic-only Hadith pack schema");
        packHash=manifest.getString("sqlite_sha256");
        packBytes=manifest.getLong("sqlite_bytes");
        packId=manifest.getString("pack_id");
        contentVersion=manifest.getString("content_version");
        sourceName=manifest.getString("source_name");
        sourceVersion=manifest.getString("source_version");
        redistributionBasis=manifest.optString("redistribution_basis","Source license recorded in pack manifest");
        languageCoverage=Collections.singleton("ar");
        if(manifest.optJSONArray("language_coverage")==null
            ||manifest.optJSONArray("language_coverage").length()!=1
            ||!"ar".equals(manifest.optJSONArray("language_coverage").optString(0)))
            throw new IOException("Hadith pack contains non-Arabic language coverage");
        recordCount=manifest.getInt("records");
        collectionCount=manifest.getInt("collections");
        if(!packHash.matches("[a-f0-9]{64}")||packId.trim().isEmpty()||contentVersion.trim().isEmpty()||
            sourceName.trim().isEmpty()||sourceVersion.trim().isEmpty()||packBytes<1||recordCount<1||collectionCount<1)
            throw new IOException("Invalid Hadith manifest");

        File folder=new File(context.getFilesDir(),"evidence");
        if(!folder.exists()&&!folder.mkdirs())throw new IOException("Cannot create evidence storage");
        File target=new File(folder,"hadith-"+packHash.substring(0,16)+".sqlite");
        File marker=new File(folder,target.getName()+".verified");
        // An older hash-named pack cannot satisfy this manifest and is never used as fallback.
        // Delete it before copying the bundled replacement so upgrades do not require ~2x DB space.
        cleanupOldPacks(folder,target,marker);
        boolean trustedInstalledFile=verificationMarkerMatches(marker,target,packHash,packBytes);
        boolean fullVerification=!trustedInstalledFile;
        if(fullVerification){
            boolean existingValid=target.isFile()&&target.length()==packBytes&&packHash.equals(ContentStore.hash(target));
            if(!existingValid){
                File staging=new File(folder,"hadith-install.tmp");
                if(staging.exists()&&!staging.delete())throw new IOException("Cannot clear Hadith staging file");
                try(InputStream in=context.getAssets().open("hadith.sqlite");FileOutputStream out=new FileOutputStream(staging)){
                    byte[] bytes=new byte[65536];int n;
                    while((n=in.read(bytes))!=-1)out.write(bytes,0,n);
                    out.getFD().sync();
                }
                if(staging.length()!=packBytes||!packHash.equals(ContentStore.hash(staging))){
                    staging.delete();throw new IOException("Hadith checksum mismatch");
                }
                if(target.exists()&&!target.delete()){staging.delete();throw new IOException("Cannot replace corrupt Hadith pack");}
                if(!staging.renameTo(target))throw new IOException("Hadith pack install failed");
            }
            verifyInstalledPack(target,packHash);
        }
        SQLiteDatabase opened=SQLiteDatabase.openDatabase(target.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
        try{
            try(Cursor c=opened.rawQuery("PRAGMA user_version",null)){
                if(!c.moveToFirst()||c.getInt(0)!=3)throw new IOException("Hadith schema mismatch");
            }
            try(Cursor c=opened.rawQuery("SELECT count(*) FROM hadith",null)){
                if(!c.moveToFirst()||c.getInt(0)!=recordCount)throw new IOException("Hadith record count mismatch");
            }
            try(Cursor c=opened.rawQuery("SELECT count(*) FROM collection",null)){
                if(!c.moveToFirst()||c.getInt(0)!=collectionCount)throw new IOException("Hadith collection count mismatch");
            }
            if(fullVerification){
                // The marker only avoids hashing this immutable private file on a later startup.
                // Evidence trust was already established above by SHA-256 + SQLite quick_check.
                // A transient low-storage/filesystem failure writing this tiny optimization must
                // never hide an otherwise valid Hadith pack from the user.
                try{writeVerificationMarker(marker,target,packHash,packBytes);}
                catch(IOException ignored){}
            }
            db=opened;
            collectionCache=Collections.unmodifiableList(loadCollections());
            Map<String,String> collectionAliases=new LinkedHashMap<>();
            for(CollectionInfo info:collectionCache){collectionAliases.put(info.id,info.id);collectionAliases.put(info.nameEn,info.id);collectionAliases.put(info.nameAr,info.id);}
            collectionTitles=new HadithQuery.Titles(collectionAliases);
            cleanupOldPacks(folder,target,marker);
        }catch(Exception invalid){
            db=null;opened.close();throw invalid;
        }
    }

    private List<CollectionInfo> loadCollections(){
        List<CollectionInfo> out=new ArrayList<>();
        if(db==null)return out;
        try(Cursor c=db.rawQuery("SELECT c.id,c.group_name,c.name_en,c.name_ar,c.edition,count(h.id) "+
            "FROM collection c LEFT JOIN hadith h ON h.collection_id=c.id GROUP BY c.id "+
            "ORDER BY c.group_name,c.name_en",null)){while(c.moveToNext())out.add(new CollectionInfo(c));}
        return out;
    }

    List<CollectionInfo> collections(){return new ArrayList<>(collectionCache);}

    CollectionInfo collection(String id){
        if(id==null)return null;
        for(CollectionInfo info:collectionCache)if(id.equals(info.id))return info;
        return null;
    }

    List<BookInfo> books(String collectionId){
        List<BookInfo> out=new ArrayList<>();if(db==null)return out;
        try(Cursor c=db.rawQuery("SELECT b.id,b.collection_id,b.number,b.name_en,b.name_ar,count(h.id) "+
            "FROM book b LEFT JOIN hadith h ON h.book_id=b.id WHERE b.collection_id=? "+
            "GROUP BY b.id ORDER BY CAST(b.number AS INTEGER),b.number",new String[]{collectionId})){
            while(c.moveToNext())out.add(new BookInfo(c));
        }
        return out;
    }

    List<ChapterInfo> chapters(String collectionId,String bookId){
        List<ChapterInfo> out=new ArrayList<>();if(db==null)return out;
        String sql="SELECT ch.id,ch.collection_id,ch.book_id,ch.number,ch.name_en,ch.name_ar,count(h.id) "+
            "FROM chapter ch LEFT JOIN hadith h ON h.chapter_id=ch.id WHERE ch.collection_id=? AND "+
            (bookId==null?"ch.book_id IS NULL":"ch.book_id=?")+
            " GROUP BY ch.id ORDER BY CAST(ch.number AS INTEGER),ch.number";
        String[] args=bookId==null?new String[]{collectionId}:new String[]{collectionId,bookId};
        try(Cursor c=db.rawQuery(sql,args)){while(c.moveToNext())out.add(new ChapterInfo(c));}
        return out;
    }

    private static String recordScope(String collectionId,String bookId,String chapterId,List<String> args){
        StringBuilder where=new StringBuilder("h.collection_id=?");
        args.add(collectionId);
        if(bookId!=null){where.append(" AND h.book_id=?");args.add(bookId);}
        if(chapterId!=null){where.append(" AND h.chapter_id=?");args.add(chapterId);}
        return where.toString();
    }
    List<Record> records(String collectionId,String bookId,String chapterId,int limit,int offset){
        List<Record> out=new ArrayList<>();if(db==null)return out;
        List<String> args=new ArrayList<>();
        String where=recordScope(collectionId,bookId,chapterId,args);
        args.add(""+Math.max(1,Math.min(200,limit)));args.add(""+Math.max(0,offset));
        try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE "+where+
            " ORDER BY h.rowid LIMIT ? OFFSET ?",args.toArray(new String[0]))){
            while(c.moveToNext())out.add(new Record(c));
        }
        return out;
    }

    /** Follow the same source order as the collection, book or chapter list. */
    Neighbors neighbors(Record record,String bookId,String chapterId){
        if(db==null||(bookId!=null&&!bookId.equals(record.bookId))
            ||(chapterId!=null&&!chapterId.equals(record.chapterId)))return new Neighbors(null,null);
        List<String> args=new ArrayList<>();
        String where=recordScope(record.collectionId,bookId,chapterId,args);
        args.add(record.id);
        String[] bind=args.toArray(new String[0]);
        return new Neighbors(neighborId(where,bind,false),neighborId(where,bind,true));
    }
    private String neighborId(String where,String[] args,boolean forward){
        String comparison=forward?">":"<";
        String order=forward?" ASC":" DESC";
        try(Cursor c=db.rawQuery("SELECT h.id FROM hadith h WHERE "+where+
            " AND h.rowid "+comparison+" (SELECT rowid FROM hadith WHERE id=?)"+
            " ORDER BY h.rowid"+order+" LIMIT 1",args)){
            return c.moveToFirst()?c.getString(0):null;
        }
    }
    Record record(String id){
        if(db==null)return null;
        try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE h.id=?",
            new String[]{id})){return c.moveToFirst()?new Record(c):null;}
    }
    /** Resolve a bounded saved selection without depending on which search page is currently loaded. */
    List<Record> records(Collection<String> ids){return records(ids,null);}
    private List<Record> records(Collection<String> ids,CancellationSignal signal){
        cancelSearch(signal);
        if(db==null||ids==null||ids.isEmpty())return Collections.emptyList();
        LinkedHashSet<String> wanted=new LinkedHashSet<>();
        for(String id:ids)if(id!=null&&!id.isEmpty())wanted.add(id);
        if(wanted.isEmpty())return Collections.emptyList();
        LinkedHashMap<String,Record> found=new LinkedHashMap<>();List<String> all=new ArrayList<>(wanted);
        for(int start=0;start<all.size();start+=400){
            cancelSearch(signal);
            List<String> part=all.subList(start,Math.min(all.size(),start+400));
            String marks=String.join(",",Collections.nCopies(part.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE h.id IN ("+marks+")",
                part.toArray(new String[0]),signal)){
                while(c.moveToNext()){cancelSearch(signal);Record record=new Record(c);found.put(record.id,record);}
            }
        }
        List<Record> ordered=new ArrayList<>();for(String id:wanted){Record record=found.get(id);if(record!=null)ordered.add(record);}
        return ordered;
    }

    static final class Hit {
        final Record record;final TextMatch match;final boolean reference,selectionOnly,topic;
        final String evidenceQuery;
        Hit(Record record,TextMatch match,boolean reference){this(record,match,reference,false,"");}
        private Hit(Record record,TextMatch match,boolean reference,boolean selectionOnly,String evidenceQuery){
            this(record,match,reference,selectionOnly,evidenceQuery,false);
        }
        private Hit(Record record,TextMatch match,boolean reference,boolean selectionOnly,String evidenceQuery,boolean topic){
            this.record=record;this.match=match;this.reference=reference;this.selectionOnly=selectionOnly;
            this.evidenceQuery=evidenceQuery;this.topic=topic;
        }
        static Hit selected(Record record){
            if(record==null)throw new IllegalArgumentException("Missing selected Hadith record");
            return new Hit(record,null,false,true,"");
        }
    }
    static final class SearchPage {
        final List<Hit> hits;final int total,offset,nextOffset;final String query;final boolean limited;
        SearchPage(String query,List<Hit> hits,int total,int offset){this(query,hits,total,offset,false,offset+hits.size());}
        SearchPage(String query,List<Hit> hits,int total,int offset,boolean limited){this(query,hits,total,offset,limited,offset+hits.size());}
        SearchPage(String query,List<Hit> hits,int total,int offset,boolean limited,int nextOffset){
            this.query=query;this.hits=hits;this.total=total;this.offset=offset;this.limited=limited;
            this.nextOffset=Math.max(offset,nextOffset);
        }
    }
    private static final Comparator<Hit> ORDER=(a,b)->{
        if(a.selectionOnly||b.selectionOnly){
            int selected=Boolean.compare(a.selectionOnly,b.selectionOnly);if(selected!=0)return selected;
            return a.record.id.compareTo(b.record.id);
        }
        int c=Boolean.compare(b.reference,a.reference);if(c!=0)return c;
        c=Boolean.compare(a.topic,b.topic);if(c!=0)return c;
        c=TextMatch.compareHadith(a.match,a.record.collectionId,b.match,b.record.collectionId);if(c!=0)return c;
         c=a.record.collectionId.compareTo(b.record.collectionId);if(c!=0)return c;
        return a.record.id.compareTo(b.record.id);
    };
    List<Record> search(String query,int limit){List<Record> out=new ArrayList<>();for(Hit hit:searchPage(query,limit,0).hits)out.add(hit.record);return out;}
    private static final class CachedSearch {
        final SearchPage page;final int candidateLimit;final long characters;
        CachedSearch(SearchPage page,int candidateLimit,long characters){this.page=page;this.candidateLimit=candidateLimit;this.characters=characters;}
    }
    // A federated voice search has up to three distinct hypotheses. A one-entry cache
    // thrashes between them and reruns every fuzzy scan whenever the user loads more.
    // Bound both result count and retained source text, rather than just the query count.
    private static final int SEARCH_CACHE_QUERIES=4,SEARCH_CACHE_HITS=4800;
    private static final long SEARCH_CACHE_CHARACTERS=4_000_000;
    private static final int VOCABULARY_BATCH_SIZE=400;
    private final LinkedHashMap<String,CachedSearch> cachedText=new LinkedHashMap<>(4,.75f,true);
    private int cachedHits;
    private long cachedCharacters;
    private synchronized SearchPage cachedPage(String key,int candidateLimit){
        CachedSearch cached=cachedText.get(key);
        return cached!=null&&cached.candidateLimit>=candidateLimit?cached.page:null;
    }
    private synchronized void cachePage(String key,SearchPage page,int candidateLimit){
        CachedSearch previous=cachedText.get(key);
        if(previous!=null&&previous.candidateLimit>candidateLimit)return;
        if(page.hits.size()>SEARCH_CACHE_HITS)return;
        long characters=page.query.length();
        for(Hit hit:page.hits){
            Record record=hit.record;
            characters+=length(record.id)+length(record.collectionId)+length(record.bookId)+length(record.chapterId)
                +length(record.number)+length(record.arabic)+length(record.sourceRef)+length(hit.evidenceQuery);
            if(characters>SEARCH_CACHE_CHARACTERS)return;
        }
        // Oversized input still searches normally; it just cannot pin a large cache in RAM.
        if(characters>SEARCH_CACHE_CHARACTERS)return;
        if(previous!=null){cachedHits-=previous.page.hits.size();cachedCharacters-=previous.characters;}
        cachedText.put(key,new CachedSearch(page,candidateLimit,characters));
        cachedHits+=page.hits.size();cachedCharacters+=characters;
        Iterator<CachedSearch> oldest=cachedText.values().iterator();
        while(cachedText.size()>SEARCH_CACHE_QUERIES||cachedHits>SEARCH_CACHE_HITS||cachedCharacters>SEARCH_CACHE_CHARACTERS){
            CachedSearch removed=oldest.next();oldest.remove();
            cachedHits-=removed.page.hits.size();cachedCharacters-=removed.characters;
        }
    }
    private static long length(String value){return value==null?0:value.length();}
    static final int RECALL_CANDIDATE_LIMIT=400;
    SearchPage searchPage(String query,int limit,int offset){return searchPage(query,limit,offset,new CancellationSignal());}
    SearchPage searchPage(String query,int limit,int offset,CancellationSignal signal){
        return searchPage(query,limit,offset,signal,HadithSearchPlan.CANDIDATE_LIMIT);
    }
    private SearchPage searchPage(String query,int limit,int offset,CancellationSignal signal,int candidateLimit){
        return searchPage(query,limit,offset,signal,candidateLimit,null);
    }
    private SearchPage searchPage(String query,int limit,int offset,CancellationSignal signal,int candidateLimit,HadithQuery probeIntent){
        cancelSearch(signal);
        candidateLimit=Math.max(50,Math.min(HadithSearchPlan.CANDIDATE_LIMIT,candidateLimit));
        String raw=query==null?"":query.trim();int start=Math.max(0,offset),cap=Math.max(1,Math.min(200,limit));
        if(raw.isEmpty()||db==null)return new SearchPage(raw,Collections.emptyList(),0,start);
        // A generated "1 2 3" is lexical evidence, while typed input can be a spoken
        // number. Probe display text also cannot identify scope: the global words
        // "bukhari intentions" and Bukhari-scoped "intentions" display identically.
        // Length-prefix the nullable collection so every semantic tuple stays distinct.
        String collection=probeIntent==null?null:probeIntent.collectionId;
        String cacheKey=probeIntent==null?"typed:"+raw:
            "probe:"+(collection==null?-1:collection.length())+":"+(collection==null?"":collection)
                +":"+(probeIntent.sahihCollections?"1:":"0:")+probeIntent.text;
        SearchPage cached=cachedPage(cacheKey,candidateLimit);
        // An interrupted/interleaved 400-candidate recall probe must not truncate a later
        // ordinary 1200-candidate request for the same words. A larger completed cache is safe.
        if(cached!=null)return slice(cached,cap,start);
        HadithQuery intent=probeIntent==null?collectionTitles.parse(raw):probeIntent;
        if(intent.invalidReference)return new SearchPage(raw,Collections.emptyList(),0,start);
        if(intent.isReference()||intent.raw.startsWith("H:")||intent.isCollectionBrowse())
            return referencePage(intent,cap,start,signal);
        List<String> terms=TextMatch.tokens(intent.text);
        if(terms.isEmpty())return new SearchPage(raw,Collections.emptyList(),0,start);
        HadithTopicQuery.Plan topics=HadithTopicQuery.plan(intent.text);
        if(topics.eligible)return topicPage(raw,intent,topics,cap,start,signal);
        if(terms.size()==2&&!terms.get(0).equals(terms.get(1))){
            SearchPage pair=exactPairPage(raw,intent,terms,cap,start,signal);
            if(pair!=null)return pair;
        }else if(terms.size()>=2&&terms.size()<=HadithSearchPlan.MAX_LITERAL_TERMS){
            SearchPage literal=exactLiteralPage(raw,intent,terms,cap,start,signal);
            if(literal!=null)return literal;
        }
        HadithRecallQuery.Plan recallPlan=HadithRecallQuery.plan(intent.text);
        if(recallPlan.segmented)return recallSearchPage(cacheKey,raw,intent,recallPlan,cap,start,signal);
        // A phrase lookup can return the first page immediately, even for very common words.
        // Count and pagination remain in SQLite; Java never materializes the entire match set.
        HadithSearchPlan phrase=HadithSearchPlan.phrase(intent);int exact;
        try(Cursor c=db.rawQuery("SELECT count(*) FROM hadith h WHERE "+phrase.where,phrase.args.toArray(new String[0]),signal)){
            c.moveToFirst();exact=c.getInt(0);
        }
        if(exact>0){
            List<String> args=new ArrayList<>(phrase.args);args.add(""+cap);args.add(""+start);
            List<Hit> hits=new ArrayList<>();
            try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE "+phrase.where+HadithSearchPlan.ORDER+" LIMIT ? OFFSET ?",args.toArray(new String[0]),signal)){
                while(c.moveToNext()){
                    cancelSearch(signal);Record record=new Record(c);
                    TextMatch match=bestMatch(record,terms,Collections.emptyMap(),Collections.emptyMap(),signal);
                    if(match.accepted)hits.add(new Hit(record,match,false));
                }
            }
            int consumed=Math.min(cap,Math.max(0,exact-start));
            return new SearchPage(raw,hits,exact,start,false,start+consumed);
        }
        SpacingPlan spacing=spacingPlan(intent.text,signal);
        SearchPage passage=passagePage(raw,intent,terms,spacing,candidateLimit,signal);
        if(passage!=null){
            cachePage(cacheKey,passage,candidateLimit);
            return slice(passage,cap,start);
        }
        List<String> anchorTerms=new ArrayList<>(terms);
        for(String form:spacing.forms)anchorTerms.addAll(TextMatch.tokens(form));
        Map<String,List<String>> repairs=new HashMap<>();Map<String,Double> weights=new HashMap<>();
        LinkedHashSet<String> uniqueTerms=new LinkedHashSet<>(anchorTerms);
        List<String> missingTerms=new ArrayList<>();
        for(String term:uniqueTerms)if(!spacing.vocabulary.containsKey(term))missingTerms.add(term);
        Map<String,Integer> frequencies=new HashMap<>(spacing.vocabulary);
        frequencies.putAll(vocabularyFrequencies(missingTerms,signal));
        for(String term:uniqueTerms){
            cancelSearch(signal);int df=frequencies.getOrDefault(term,0);
            weights.put(term,Math.max(.25,Math.log(1.+recordCount/(1.+df))));
        }
        List<String> ranked=new ArrayList<>(new LinkedHashSet<>(anchorTerms));
        ranked.sort(Comparator.comparingDouble((String t)->weights.getOrDefault(t,1.)).reversed().thenComparing(t->t));
        for(String term:ranked.subList(0,Math.min(HadithSearchPlan.MAX_ANCHORS,ranked.size())))
            repairs.put(term,spellingCandidates(term,anchorTerms.size()>1,signal));
        HadithSearchPlan plan=HadithSearchPlan.candidates(intent,anchorTerms,repairs,weights,candidateLimit);
        List<Hit> matches=new ArrayList<>();int scanned=0;
        try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE "+plan.where,plan.args.toArray(new String[0]),signal)){
            while(c.moveToNext()){
                cancelSearch(signal);scanned++;Record record=new Record(c);
                List<String> source=TextMatch.tokens(record.arabic);
                WordSpacing.Evidence evidence=spacingEvidence(intent.text,source,spacing,signal);
                // The only other allowed proof keeps the entire joined negative unit intact.
                if(spacing.guarded&&evidence==null){
                    TextMatch block=spacing.approximate(source,signal);
                    if(block!=null)matches.add(new Hit(record,block,false));
                    continue;
                }
                TextMatch match=TextMatch.compare(terms,source,repairs,weights);String evidenceQuery="";
                if(evidence!=null){
                    TextMatch spaced=TextMatch.compare(evidence.tokens,evidence.tokens,Collections.emptyMap(),weights).withVerifiedSpacingRepair();
                    if(spacing.guarded||!match.accepted||TextMatch.compareRank(spaced,match)<=0){match=spaced;evidenceQuery=evidence.query;}
                }else if(!match.accepted||match.coverage<1){
                    TextMatch approximate=spacing.approximate(source,signal);
                    if(approximate!=null)match=approximate;
                }
                if(match.accepted)matches.add(new Hit(record,match,false,false,evidenceQuery));
            }
        }
        cancelSearch(signal);matches.sort(ORDER);
        SearchPage complete=new SearchPage(raw,Collections.unmodifiableList(matches),matches.size(),0,scanned>candidateLimit||!spacing.forms.isEmpty());
        cachePage(cacheKey,complete,candidateLimit);return slice(complete,cap,start);
    }
    private static final class SpacingPlan {
        final List<String> forms;final Map<String,Integer> vocabulary;final boolean guarded;
        final List<List<String>> splits=new ArrayList<>();
        final ArabicPassage passage;
        SpacingPlan(List<String> forms,Map<String,Integer> vocabulary,boolean guarded,List<String> terms){
            this.forms=forms;this.vocabulary=vocabulary;this.guarded=guarded;
            passage=ArabicPassage.plan(terms);
            if(passage!=null)for(String form:forms){
                List<String> split=TextMatch.tokens(form);
                if(!guarded||split.stream().anyMatch(TextMatch::negative))splits.add(split);
            }
        }
        TextMatch approximate(List<String> source,CancellationSignal signal){
            if(passage==null)return null;
            for(List<String> split:splits){
                TextMatch hit=passage.reordered(split,source,null,()->cancelSearch(signal));
                if(hit!=null)return hit;
            }
            return guarded?null:passage.search(source,null,()->cancelSearch(signal));
        }
    }
    private SpacingPlan spacingPlan(String query,CancellationSignal signal){
        List<String> candidates=WordSpacing.vocabularyCandidates(query,()->cancelSearch(signal));
        if(candidates.isEmpty())candidates=WordSpacing.negativeVocabularyCandidates(query,()->cancelSearch(signal));
        Map<String,Integer> vocabulary=new HashMap<>();
        for(int start=0;start<candidates.size();start+=400){
            cancelSearch(signal);List<String> part=candidates.subList(start,Math.min(start+400,candidates.size()));
            String marks=String.join(",",Collections.nCopies(part.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT token,df FROM search_vocabulary WHERE token IN ("+marks+")",part.toArray(new String[0]),signal)){
                while(c.moveToNext()){cancelSearch(signal);vocabulary.put(c.getString(0),c.getInt(1));}
            }
        }
        List<String> forms=WordSpacing.forms(query,vocabulary::containsKey,()->cancelSearch(signal));
        boolean guarded=false;List<String> terms=TextMatch.tokens(query);
        for(String term:terms)
            if(WordSpacing.hasJoinedNegative(term,vocabulary::containsKey,()->cancelSearch(signal))){guarded=true;break;}
        return new SpacingPlan(forms,vocabulary,guarded,terms);
    }
    /**
     * A short recitation often has intact words even when an entire compound is unknown.
     * Probe the existing tokenized Arabic column before expanding spelling trigrams. All
     * probes are scoped, bounded and use quoted vocabulary keys. Only verified original
     * records may reach the UI. A failed probe falls through to ordinary fuzzy retrieval.
     */
    private SearchPage passagePage(String raw,HadithQuery intent,List<String> terms,SpacingPlan plan,
                                   int candidateLimit,CancellationSignal signal){
        if(plan.passage==null)return null;
        List<List<String>> probes=new ArrayList<>(plan.splits);
        List<String> intact=new ArrayList<>();
        for(String term:terms)if(term.length()>=3&&plan.vocabulary.containsKey(term))intact.add(term);
        intact.sort(Comparator.comparingInt(plan.vocabulary::get));
        if(intact.size()<2)for(String seed:plan.passage.seeds(plan.vocabulary::containsKey,()->cancelSearch(signal)))
            if(!intact.contains(seed))intact.add(seed);
        if(intact.size()>=2)probes.add(intact.subList(0,2));
        else if(!intact.isEmpty()&&plan.vocabulary.get(intact.get(0))<=candidateLimit)probes.add(intact);
        Set<String> ids=new LinkedHashSet<>(),seen=new HashSet<>();
        Set<String> verifiedPhrases=new LinkedHashSet<>();
        int reserve=Math.min(128,candidateLimit/4);
        int remaining=candidateLimit;
        for(List<String> probe:probes){
            cancelSearch(signal);
            if(remaining<=reserve)break;
            String expression="\""+String.join("\" \"",probe)+"\"";
            if(!seen.add(expression))continue;
            List<String> args=new ArrayList<>();args.add(expression);intent.addScopeArgs(args);
            args.add(Integer.toString(Math.min(remaining-reserve,128)));
            String sql="SELECT h.id,f.arabic FROM hadith_fts f JOIN hadith h ON h.id=f.hadith_id "+
                    "WHERE f.arabic MATCH ?"+intent.scopeSql()+" ORDER BY f.rowid LIMIT ?";
            try(Cursor c=db.rawQuery(sql,args.toArray(new String[0]),signal)){
                while(c.moveToNext()){
                    cancelSearch(signal);remaining--;
                    List<String> words=Arrays.asList(c.getString(1).split(" "));
                    WordSpacing.Evidence evidence=spacingEvidence(intent.text,words,plan,signal);
                    if(evidence!=null){
                        ids.add(c.getString(0));
                        if(verifiedPhrases.size()<WordSpacing.MAX_FORMS)verifiedPhrases.add(evidence.query);
                    }else{
                        TextMatch hit=plan.approximate(words,signal);
                        if(hit==null)continue;
                        ids.add(c.getString(0));
                        // A pronunciation hit can also occur in multiple records. Probe
                        // the source spelling, keeping the recognized text and label intact.
                        if(hit.pronunciation&&verifiedPhrases.size()<WordSpacing.MAX_FORMS){
                            ArabicPassage.Span span=plan.passage.ordered(words,null,()->cancelSearch(signal));
                            if(span!=null)verifiedPhrases.add(String.join(" ",words.subList(span.start,span.end)));
                        }
                    }
                }
            }
        }
        // A frequent anchor pair can fill a probe before reaching later collections.
        // Once a source has supplied the true boundaries, look up that whole phrase
        // directly. Keep its parallel narrations inside the same candidate budget.
        for(String phrase:verifiedPhrases){
            if(remaining<=0)break;
            remaining-=addPhraseIds(ids,intent,Collections.singletonList(phrase),remaining,signal);
        }
        // If the intact pair was too common or the damaged words supplied no
        // usable pair, one vocabulary batch can recover a specific phrase.
        if(ids.isEmpty()&&!plan.guarded&&remaining>0){
            List<String> alternatives=ArabicSoundProbes.phrases(plan.passage,terms,plan.vocabulary::containsKey,
                    keys->vocabularyFrequencies(keys,signal).keySet(),()->cancelSearch(signal));
            if(!alternatives.isEmpty())addPhraseIds(ids,intent,alternatives,remaining,signal);
        }
        if(ids.isEmpty())return null;
        List<Hit> hits=new ArrayList<>();
        for(Record record:records(ids,signal)){
            List<String> words=TextMatch.tokens(record.arabic);
            WordSpacing.Evidence evidence=spacingEvidence(intent.text,words,plan,signal);
            if(evidence!=null){
                TextMatch exact=TextMatch.compare(evidence.tokens,evidence.tokens,Collections.emptyMap(),Collections.emptyMap());
                hits.add(new Hit(record,exact.withVerifiedSpacingRepair(),false,false,evidence.query));
            }else{
                TextMatch approximate=plan.approximate(words,signal);
                if(approximate!=null)hits.add(new Hit(record,approximate,false));
            }
        }
        cancelSearch(signal);
        if(hits.isEmpty())return null;
        hits.sort(ORDER);
        return new SearchPage(raw,Collections.unmodifiableList(hits),hits.size(),0,true);
    }
    /** Count every scanned row against the budget, including duplicate IDs. */
    private int addPhraseIds(Set<String> ids,HadithQuery intent,Collection<String> phrases,
                             int remaining,CancellationSignal signal){
        cancelSearch(signal);
        List<String> quoted=new ArrayList<>();
        for(String phrase:phrases)quoted.add("\""+phrase.replace("\"","\"\"")+"\"");
        List<String> args=new ArrayList<>();args.add(String.join(" OR ",quoted));intent.addScopeArgs(args);
        args.add(Integer.toString(Math.min(remaining,128)));
        String sql="SELECT h.id FROM hadith_fts f JOIN hadith h ON h.id=f.hadith_id "+
                "WHERE f.arabic MATCH ?"+intent.scopeSql()+" ORDER BY f.rowid LIMIT ?";
        int scanned=0;
        try(Cursor c=db.rawQuery(sql,args.toArray(new String[0]),signal)){
            while(c.moveToNext()){cancelSearch(signal);scanned++;ids.add(c.getString(0));}
        }
        return scanned;
    }
    private static WordSpacing.Evidence spacingEvidence(String query,List<String> words,SpacingPlan plan,CancellationSignal signal){
        return plan.forms.isEmpty()&&!plan.guarded?null:
                WordSpacing.find(query,words,plan.vocabulary::containsKey,()->cancelSearch(signal));
    }
    private SearchPage exactPairPage(String raw,HadithQuery intent,List<String> terms,int cap,int offset,CancellationSignal signal){
        HadithSearchPlan pair=HadithSearchPlan.exactTerms(intent);
        int total;
        try(Cursor c=db.rawQuery("SELECT count(*) FROM hadith h WHERE "+pair.where,pair.args.toArray(new String[0]),signal)){
            c.moveToFirst();total=c.getInt(0);
        }
        if(total==0)return null;
        if(offset>=total){cancelSearch(signal);return new SearchPage(raw,Collections.emptyList(),total,offset,false,offset);}
        List<String> args=new ArrayList<>(pair.args);
        args.add(" "+terms.get(0)+" "+terms.get(1)+" ");args.add(" "+terms.get(1)+" "+terms.get(0)+" ");
        args.add(" "+terms.get(0)+" ");args.add(" "+terms.get(1)+" ");args.add(""+cap);args.add(""+offset);
        // Adjacent words in either order lead. Remaining pages use first whole-word occurrence
        // distance as a bounded SQL ordering hint, not a claim of global minimum span across
        // repeated occurrences. Loaded hits receive the full TextMatch window comparison.
        String padded="(' '||h.search_ar||' ')";
        String order=" ORDER BY CASE WHEN instr("+padded+",?)>0 THEN 0 WHEN instr("+padded+",?)>0 THEN 1 ELSE 2 END,"+
            "abs(instr("+padded+",?)-instr("+padded+",?)),"+
            HadithSearchPlan.ORDER.substring(" ORDER BY ".length());
        // Sort compact identities before loading source bodies. A late page of a common pair
        // must not spool tens of thousands of complete narrations just to return <=200 records.
        List<String> ids=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT h.id FROM hadith h WHERE "+pair.where+order+" LIMIT ? OFFSET ?",args.toArray(new String[0]),signal)){
            while(c.moveToNext()){cancelSearch(signal);ids.add(c.getString(0));}
        }
        List<Hit> hits=new ArrayList<>();
        for(Record record:records(ids,signal)){
            TextMatch match=bestMatch(record,terms,Collections.emptyMap(),Collections.emptyMap(),signal);
            if(match.accepted)hits.add(new Hit(record,match,false));
        }
        cancelSearch(signal);
        return new SearchPage(raw,hits,total,offset,false,offset+Math.min(cap,Math.max(0,total-offset)));
    }
    /**
     * Remembered words may be shuffled or separated by the whole narration.
     * Full literal coverage must not disappear behind the fuzzy candidate cap or an earlier
     * exact-phrase result. The index plan also preserves repeated query occurrences.
     */
    private SearchPage exactLiteralPage(String raw,HadithQuery intent,List<String> terms,int cap,int offset,CancellationSignal signal){
        HadithSearchPlan literal=HadithSearchPlan.exactTerms(intent);int total;
        try(Cursor c=db.rawQuery("SELECT count(*) FROM hadith h WHERE "+literal.where,literal.args.toArray(new String[0]),signal)){
            c.moveToFirst();total=c.getInt(0);
        }
        if(total==0)return null;
        if(offset>=total){cancelSearch(signal);return new SearchPage(raw,Collections.emptyList(),total,offset,false,offset);}
        List<String> args=new ArrayList<>(literal.args);args.add("\""+String.join(" ",terms).replace("\"","\"\"")+"\"");
        String padded="(' '||h.search_ar||' ')";
        List<String> positions=new ArrayList<>();
        for(String term:terms){positions.add("instr("+padded+",?)");args.add(" "+term+" ");}
        for(String term:terms)args.add(" "+term+" ");
        String positionSql=String.join(",",positions);
        String order=" ORDER BY CASE WHEN h.id IN (SELECT hadith_id FROM hadith_fts WHERE hadith_fts MATCH ?) THEN 0 ELSE 1 END,"+
            "max("+positionSql+")-min("+positionSql+"),"+HadithSearchPlan.ORDER.substring(" ORDER BY ".length());
        args.add(""+cap);args.add(""+offset);
        // Only compact identities and numeric sort keys enter the SQLite sort. The first
        // occurrence span is an ordering hint; TextMatch verifies loaded source evidence.
        List<String> ids=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT h.id FROM hadith h WHERE "+literal.where+order+" LIMIT ? OFFSET ?",args.toArray(new String[0]),signal)){
            while(c.moveToNext()){cancelSearch(signal);ids.add(c.getString(0));}
        }
        List<Hit> hits=new ArrayList<>();
        for(Record record:records(ids,signal)){
            TextMatch match=bestMatch(record,terms,Collections.emptyMap(),Collections.emptyMap(),signal);
            if(match.accepted&&match.exact==terms.size())hits.add(new Hit(record,match,false));
        }
        cancelSearch(signal);
        return new SearchPage(raw,hits,total,offset,false,offset+Math.min(cap,Math.max(0,total-offset)));
    }
    private static SearchPage slice(SearchPage page,int cap,int offset){
        int from=Math.min(offset,page.hits.size()),to=Math.min(from+cap,page.hits.size());
        return new SearchPage(page.query,new ArrayList<>(page.hits.subList(from,to)),page.total,offset,page.limited,to);
    }
    private SearchPage topicPage(String raw,HadithQuery intent,HadithTopicQuery.Plan plan,int cap,int offset,CancellationSignal signal){
        List<List<String>> groups=new ArrayList<>();List<String> terms=new ArrayList<>();
        Map<String,List<String>> alternatives=new LinkedHashMap<>();Set<String> sourceTerms=new HashSet<>();
        for(HadithTopicQuery.Group group:plan.groups){
            cancelSearch(signal);List<String> seeds=HadithTopicQuery.vocabularyCandidates(group);
            String marks=String.join(",",Collections.nCopies(seeds.size(),"?"));
            Map<String,Integer> attested=new HashMap<>();
            try(Cursor c=db.rawQuery("SELECT token,df FROM search_vocabulary WHERE token IN ("+marks+")",seeds.toArray(new String[0]),signal)){
                while(c.moveToNext()){cancelSearch(signal);attested.put(c.getString(0),c.getInt(1));}
            }
            List<String> witnessed=new ArrayList<>(attested.keySet());
            witnessed.sort(Comparator.comparingInt((String value)->group.arabic.contains(value)?0:1)
                .thenComparing(Comparator.comparingInt((String value)->attested.get(value)).reversed()).thenComparing(value->value));
            if(witnessed.size()>HadithTopicQuery.MAX_ARABIC_FORMS)witnessed=new ArrayList<>(witnessed.subList(0,HadithTopicQuery.MAX_ARABIC_FORMS));
            if(witnessed.isEmpty())return new SearchPage(raw,Collections.emptyList(),0,offset);
            // Overlapping concept families cannot count one source occurrence twice. Keep
            // the dictionary conservative instead of manufacturing independent evidence.
            if(!Collections.disjoint(sourceTerms,witnessed))return new SearchPage(raw,Collections.emptyList(),0,offset);
            groups.add(witnessed);terms.add(group.original);alternatives.put(group.original,witnessed);sourceTerms.addAll(witnessed);
        }
        HadithSearchPlan query=HadithSearchPlan.topics(intent,groups);int total;
        try(Cursor c=db.rawQuery("SELECT count(*) FROM hadith h WHERE "+query.where,query.args.toArray(new String[0]),signal)){
            c.moveToFirst();total=c.getInt(0);
        }
        if(offset>=total)return new SearchPage(raw,Collections.emptyList(),total,offset,false,offset);
        List<String> args=new ArrayList<>(query.args);args.add(""+cap);args.add(""+offset);List<String> ids=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT h.id FROM hadith h WHERE "+query.where+HadithSearchPlan.ORDER+" LIMIT ? OFFSET ?",args.toArray(new String[0]),signal)){
            while(c.moveToNext()){cancelSearch(signal);ids.add(c.getString(0));}
        }
        List<Hit> hits=new ArrayList<>();
        for(Record record:records(ids,signal)){
            List<String> source=TextMatch.tokens(record.arabic);
            TextMatch match=TextMatch.compare(terms,source,alternatives,Collections.emptyMap()).withoutPhrase();
            if(!match.accepted||match.matched!=terms.size())continue;
            LinkedHashSet<String> evidence=new LinkedHashSet<>();
            for(String word:source)if(sourceTerms.contains(word))evidence.add(word);
            // These are witnessed Arabic highlight terms, not a translated sentence or an
            // exact quotation of the original Hindi/roman/English question.
            hits.add(new Hit(record,match,false,false,String.join(" ",evidence),true));
        }
        cancelSearch(signal);
        return new SearchPage(raw,hits,total,offset,false,offset+Math.min(cap,Math.max(0,total-offset)));
    }
    private SearchPage recallSearchPage(String cacheKey,String raw,HadithQuery intent,HadithRecallQuery.Plan plan,int cap,int offset,CancellationSignal signal){
        LinkedHashMap<String,Hit> best=new LinkedHashMap<>();
        Map<String,Integer> support=new HashMap<>();Map<String,Double> fusion=new HashMap<>();
        boolean limited=plan.sourceWindows>plan.probes.size();
        List<String> probes=new ArrayList<>(plan.probes);
        String globalProbe=globalRecallProbe(intent,signal);
        if(!globalProbe.isEmpty()&&!probes.contains(globalProbe))probes.add(globalProbe);
        for(String probe:probes){
            cancelSearch(signal);
            // A selected window is text from the original query, not a fresh user command.
            // In particular, rare numeric anchors must not turn into Hadith number lookups.
            HadithQuery lexical=intent.textProbe(probe);
            SearchPage page=searchPage(lexical.raw,120,0,signal,RECALL_CANDIDATE_LIMIT,lexical);
            limited|=page.limited||page.total>page.hits.size();
            HashSet<String> counted=new HashSet<>();int rank=0;
            for(Hit hit:page.hits){
                cancelSearch(signal);rank++;
                String id=hit.record.id;
                fusion.merge(id,1.0/(60.0+rank),Double::sum);
                if(counted.add(id))support.merge(id,1,Integer::sum);
                Hit previous=best.get(id);
                if(previous==null||ORDER.compare(hit,previous)<0)best.put(id,hit);
            }
        }
        List<Hit> merged=new ArrayList<>(best.values());
        merged.sort((a,b)->{
            int c=Boolean.compare(b.reference,a.reference);if(c!=0)return c;
            // Text evidence quality is primary. Fusion/support may break close ties, but repeated
            // weak windows must never outrank a much stronger rare-anchor match.
            c=TextMatch.compareHadith(a.match,a.record.collectionId,b.match,b.record.collectionId);if(c!=0)return c;
            c=Double.compare(fusion.getOrDefault(b.record.id,0.),fusion.getOrDefault(a.record.id,0.));if(c!=0)return c;
            c=Integer.compare(support.getOrDefault(b.record.id,0),support.getOrDefault(a.record.id,0));if(c!=0)return c;
            return a.record.id.compareTo(b.record.id);
        });
        SearchPage complete=new SearchPage(raw,Collections.unmodifiableList(merged),merged.size(),0,limited);
        cachePage(cacheKey,complete,HadithSearchPlan.CANDIDATE_LIMIT);return slice(complete,cap,offset);
    }

    /**
     * One bounded corpus-aware probe rescues memories whose correct words are far apart or badly
     * reordered. Only tokens that actually occur in the Arabic Hadith vocabulary are eligible, so
     * invented/noisy words cannot crowd out useful anchors. This never consults translation data.
     */
    private String globalRecallProbe(HadithQuery intent,CancellationSignal signal){
        List<String> terms=TextMatch.tokens(intent.text);
        if(terms.size()<=HadithRecallQuery.DIRECT_TOKENS)return "";
        Map<String,Double> rarity=new HashMap<>();
        for(Map.Entry<String,Integer> entry:vocabularyFrequencies(terms,signal).entrySet()){
            cancelSearch(signal);
            if(entry.getValue()>0)rarity.put(entry.getKey(),Math.log(1.+recordCount/(double)entry.getValue()));
        }
        return HadithRecallQuery.globalProbe(terms,rarity);
    }
    /** Preserve every pasted anchor while avoiding one SQLite round trip per distinct word. */
    private Map<String,Integer> vocabularyFrequencies(Collection<String> terms,CancellationSignal signal){
        List<String> distinct=new ArrayList<>(new LinkedHashSet<>(terms));
        Map<String,Integer> frequencies=new HashMap<>();
        for(int start=0;start<distinct.size();start+=VOCABULARY_BATCH_SIZE){
            cancelSearch(signal);
            List<String> batch=distinct.subList(start,Math.min(start+VOCABULARY_BATCH_SIZE,distinct.size()));
            String marks=String.join(",",Collections.nCopies(batch.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT token,df FROM search_vocabulary WHERE token IN ("+marks+")",batch.toArray(new String[0]),signal)){
                while(c.moveToNext()){cancelSearch(signal);frequencies.put(c.getString(0),c.getInt(1));}
            }
        }
        cancelSearch(signal);return frequencies;
    }
    private TextMatch bestMatch(Record record,List<String> terms,Map<String,List<String>> repairs,Map<String,Double> weights,CancellationSignal signal){
        cancelSearch(signal);
        return TextMatch.compare(terms,TextMatch.tokens(record.arabic),repairs,weights);
    }
    private SearchPage referencePage(HadithQuery query,int cap,int offset,CancellationSignal signal){
        cancelSearch(signal);HadithQuery.Lookup lookup=query.lookup();
        List<String> args=new ArrayList<>(lookup.args);String predicate=lookup.where;
        int total;try(Cursor c=db.rawQuery("SELECT count(*) FROM hadith h WHERE "+predicate,args.toArray(new String[0]),signal)){c.moveToFirst();total=c.getInt(0);}
        args.add(""+cap);args.add(""+offset);List<Hit> hits=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT "+RECORD_COLUMNS+" FROM hadith h WHERE "+predicate+HadithSearchPlan.ORDER+" LIMIT ? OFFSET ?",args.toArray(new String[0]),signal)){
            while(c.moveToNext()){cancelSearch(signal);hits.add(new Hit(new Record(c),TextMatch.exactReference(),query.isReference()||query.raw.startsWith("H:")));}
        }
        return new SearchPage(query.raw,hits,total,offset);
    }
    private List<String> spellingCandidates(String term,boolean hasContext,CancellationSignal signal){
        cancelSearch(signal);
        boolean arabicTerm=Arabic.hasArabic(term);
        int termLength=term.codePointCount(0,term.length());
        if(termLength<(arabicTerm?3:4)||termLength>128||TextMatch.negative(term))return Collections.emptyList();
        List<String> cached=spellingCache.get(term);if(cached!=null)return cached;
        int max=termLength>=8?2:1,maxFormExtra=4;
        Map<String,Integer> distances=new HashMap<>(),overlap=new HashMap<>();Set<String> forms=new HashSet<>();
        List<String> grams=new ArrayList<>(Arabic.trigrams(term));
        if(!grams.isEmpty()){
            String marks=String.join(",",Collections.nCopies(grams.size(),"?"));
            try(Cursor c=db.rawQuery("SELECT token,count(*) AS hits FROM search_gram WHERE gram IN ("+marks+") GROUP BY token ORDER BY hits DESC,token LIMIT 120",grams.toArray(new String[0]),signal)){
                while(c.moveToNext()){
                    cancelSearch(signal);String word=c.getString(0);if(word.equals(term))continue;
                    boolean form=arabicTerm?Arabic.lightFormRelated(term,word):
                        word.length()>=term.length()&&word.length()-term.length()<=maxFormExtra&&word.contains(term);
                    int distance=form?1:TextMatch.distance(term,word,max);
                    if(form||distance<=max){
                        distances.put(word,distance);overlap.put(word,c.getInt(1));if(form)forms.add(word);
                    }
                }
            }
        }
        if(distances.size()<5){
            List<String> seeds=spellingSeeds(term);
            if(!seeds.isEmpty()){
                String marks=String.join(",",Collections.nCopies(seeds.size(),"?"));
                try(Cursor c=db.rawQuery("SELECT token FROM search_vocabulary WHERE token IN ("+marks+") ORDER BY token",seeds.toArray(new String[0]),signal)){
                    while(c.moveToNext()){cancelSearch(signal);String word=c.getString(0);int distance=TextMatch.distance(term,word,max);if(distance<=max){distances.put(word,distance);overlap.putIfAbsent(word,0);}}
                }
            }
        }
        List<String> out=new ArrayList<>(distances.keySet());
        out.sort(Comparator.comparingInt((String w)->forms.contains(w)?0:1)
            .thenComparingInt(w->distances.get(w))
            .thenComparing(Comparator.comparingInt((String w)->overlap.getOrDefault(w,0)).reversed()).thenComparing(w->w));
        List<String> result=Collections.unmodifiableList(new ArrayList<>(out.subList(0,Math.min(8,out.size()))));spellingCache.put(term,result);return result;
    }
    static List<String> spellingSeeds(String term){
        int[] codePoints=term.codePoints().toArray();
        if(codePoints.length<2||codePoints.length>12)return Collections.emptyList();
        LinkedHashSet<String> seeds=new LinkedHashSet<>();
        for(int i=0;i+1<codePoints.length;i++)if(codePoints[i]!=codePoints[i+1]){
            int swap=codePoints[i];codePoints[i]=codePoints[i+1];codePoints[i+1]=swap;
            seeds.add(new String(codePoints,0,codePoints.length));
            codePoints[i+1]=codePoints[i];codePoints[i]=swap;
        }
        if(codePoints.length>2)for(int skip=0;skip<codePoints.length;skip++){
            int[] shortened=new int[codePoints.length-1];int at=0;
            for(int i=0;i<codePoints.length;i++)if(i!=skip)shortened[at++]=codePoints[i];
            seeds.add(new String(shortened,0,shortened.length));
        }
        return new ArrayList<>(seeds);
    }
    private static void cancelSearch(CancellationSignal signal){if(Thread.currentThread().isInterrupted())throw new CancellationException();if(signal!=null)signal.throwIfCanceled();}

    List<String> grades(String id){
        List<String> out=new ArrayList<>();if(db==null)return out;
        try(Cursor c=db.rawQuery("SELECT grade,grader,source_version FROM grade_assertion "+
            "WHERE hadith_id=? ORDER BY id",new String[]{id})){
            while(c.moveToNext())out.add(c.getString(0)+" · "+c.getString(1)+" · "+c.getString(2));
        }
        return out;
    }

    List<String> references(String id){
        List<String> out=new ArrayList<>();if(db==null)return out;
        try(Cursor c=db.rawQuery("SELECT scheme,value FROM hadith_reference WHERE hadith_id=? ORDER BY id",
            new String[]{id})){while(c.moveToNext())out.add(c.getString(0)+": "+c.getString(1));}
        return out;
    }

    String searchHint(){
        return "Hadith words, a topic, or Bukhari 1";
    }

    @Override public synchronized void close(){cachedText.clear();cachedHits=0;cachedCharacters=0;if(db!=null){db.close();db=null;}}
}
