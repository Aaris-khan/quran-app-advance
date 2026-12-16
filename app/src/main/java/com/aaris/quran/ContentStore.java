package com.aaris.quran;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.aaris.quran.core.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** APK-bundled content, verified before opening read-only. No network or learning writes. */
final class ContentStore implements AutoCloseable {
    private static final String PINNED_QURAN_SHA256="4b91f9e6e8ac645d039e4ed85b3be492e795232a31cd22d668ac58238722e26f";
    static final class Surah {
        final int id,count;final String arabic,name,meaning,revelation,filterText;
        Surah(Cursor c){
            id=c.getInt(0);arabic=c.getString(1);name=c.getString(2);meaning=c.getString(3);count=c.getInt(4);revelation=c.getString(5);
            filterText=Arabic.tolerant(name+" "+arabic+" "+meaning+" "+id);
        }
    }
    static final class Word {
        final String id,ayahId,arabic,surface,en,hi,ur,transliteration,source,state;
        final int position,start,end;
        final ReadingAlignment.WordMeaning authoredHindi;
        Word(Cursor c){this(c,null);}
        Word(Cursor c,EasyHindiStore meanings){id=c.getString(0);ayahId=c.getString(1);position=c.getInt(2);start=c.getInt(3);end=c.getInt(4);
            arabic=c.getString(5);surface=c.getString(6);en=c.getString(7);hi=c.getString(8);ur=c.getString(9);
            transliteration=c.getString(10);source=c.getString(11);state=c.getString(12);
            authoredHindi=meanings==null?null:meanings.wordMeaning(id,ayahId,position);}
        private static boolean usable(String value){return value!=null&&!value.trim().isEmpty()&&!value.trim().matches("\\[\\[[A-Z_ ]+\\]\\]");}
        boolean usesAuthoredHindi(String lang){return "hi".equals(lang)&&authoredHindi!=null&&usable(authoredHindi.contextMeaning);}
        String sourceGloss(String lang){
            String result="hi".equals(lang)?hi:"ur".equals(lang)?ur:en;
            boolean textAligned="SOURCE_ALIGNED".equals(state)||"SOURCE_ALIGNED_TEXT_ONLY".equals(state);
            return textAligned&&usable(result)?result:null;
        }
        String gloss(String lang){
            if(usesAuthoredHindi(lang))return authoredHindi.contextMeaning;
            String result=sourceGloss(lang);
            return result!=null?result:"hi".equals(lang)?"इस शब्द का अलग हिंदी अर्थ अभी उपलब्ध नहीं है।":"ur".equals(lang)?"اس لفظ کا الگ معنی ابھی دستیاب نہیں ہے۔":"An individual meaning is not available for this word yet.";
        }
        boolean hasGloss(String lang){return usesAuthoredHindi(lang)||sourceGloss(lang)!=null;}
        String glossAttribution(String lang){return usesAuthoredHindi(lang)?"आसान हिंदी · Aaris":"hi".equals(lang)?"मूल स्रोत · Data Quran / Quran.com":"Source · Data Quran / Quran.com";}
    }
    static final class SourceGlossSpan {
        final int firstWord,lastWord;
        final String arabic,gloss,source;
        SourceGlossSpan(Cursor c){firstWord=c.getInt(0);lastWord=c.getInt(1);arabic=c.getString(2);gloss=c.getString(3);source=c.getString(4);}
    }
    private final SQLiteDatabase db;
    private final EasyHindiStore authoredHindi;
    final List<Surah> surahs=new ArrayList<>();
    private final int[] surahStarts=new int[115];
    private static final int PAGE_CACHE_LIMIT=24,AYAH_CACHE_LIMIT=128,WORD_CACHE_LIMIT=192;
    private final Map<String,List<Ayah>> pageCache=lru(PAGE_CACHE_LIMIT);
    private final Map<String,Ayah> ayahCache=lru(AYAH_CACHE_LIMIT);
    private final Map<String,List<Word>> wordCache=lru(WORD_CACHE_LIMIT);
    final String packHash,audioAlignmentHash;
    final int unmappedAyahCount,audioDeferredTextAlignedWords;
    ContentStore(Context context) throws Exception {
        JSONObject manifest=new JSONObject(asset(context,"content-manifest.json"));
        if(manifest.optInt("schema_version",-1)!=2||manifest.optInt("surahs",-1)!=114||manifest.optInt("ayahs",-1)!=6236)
            throw new IOException("Invalid Quran content manifest");
        if(!PINNED_QURAN_SHA256.equals(manifest.optString("quran_source_sha256")))
            throw new IOException("Quran source identity mismatch");
        packHash=manifest.getString("sqlite_sha256");
        audioAlignmentHash=manifest.getString("audio_alignment_sha256");
        unmappedAyahCount=manifest.optInt("unmapped_ayah_count",-1);
        audioDeferredTextAlignedWords=manifest.optInt("audio_deferred_text_aligned_words",0);
        if(!packHash.matches("[a-f0-9]{64}")||!audioAlignmentHash.matches("[a-f0-9]{64}")||manifest.optInt("audio_alignment_words",-1)!=77326||
            unmappedAyahCount<0||audioDeferredTextAlignedWords<0)
            throw new IOException("Invalid Quran content identity");
        File folder=new File(context.getFilesDir(),"evidence");if(!folder.exists()&&!folder.mkdirs())throw new IOException("Cannot create evidence storage");
        File target=new File(folder,"quran-"+packHash.substring(0,16)+".sqlite");
        if(!target.exists()||!packHash.equals(hash(target))) {
            File staging=new File(folder,"install.tmp");
            try(InputStream in=context.getAssets().open("quran.sqlite");FileOutputStream out=new FileOutputStream(staging)) {
                byte[] bytes=new byte[65536];int n;while((n=in.read(bytes))!=-1)out.write(bytes,0,n);out.getFD().sync();
            }
            if(!packHash.equals(hash(staging))){staging.delete();throw new IOException("Content checksum mismatch");}
            if(target.exists()&&!target.delete())throw new IOException("Cannot replace corrupt content");
            if(!staging.renameTo(target))throw new IOException("Content install failed");
        }
        SQLiteDatabase opened=SQLiteDatabase.openDatabase(target.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
        try{
            try(Cursor c=opened.rawQuery("PRAGMA quick_check",null)){if(!c.moveToFirst()||!"ok".equals(c.getString(0)))throw new IOException("Content integrity check failed");}
            try(Cursor c=opened.rawQuery("PRAGMA user_version",null)){if(!c.moveToFirst()||c.getInt(0)!=2)throw new IOException("Quran schema mismatch");}
            try(Cursor c=opened.rawQuery("SELECT count(*) FROM ayah",null)){if(!c.moveToFirst()||c.getInt(0)!=6236)throw new IOException("Incomplete Quran ayah content");}
            int expectedWords=manifest.optInt("words",-1);
            try(Cursor c=opened.rawQuery("SELECT count(*) FROM word",null)){if(!c.moveToFirst()||expectedWords<1||c.getInt(0)!=expectedWords)throw new IOException("Incomplete Quran word content");}
            int ayahSum=0,expectedSurahId=1;
            try(Cursor c=opened.rawQuery("SELECT * FROM surah ORDER BY id",null)){while(c.moveToNext()){
                Surah s=new Surah(c);
                if(s.id!=expectedSurahId||s.id<1||s.id>114||s.count<1)
                    throw new IOException("Invalid Quran surah coordinates");
                surahStarts[s.id]=ayahSum;surahs.add(s);ayahSum+=s.count;expectedSurahId++;
            }}
            if(surahs.size()!=114||expectedSurahId!=115||ayahSum!=6236)throw new IOException("Incomplete Quran surah metadata");
        }catch(Exception invalid){opened.close();throw invalid;}
        db=opened;
        authoredHindi=new EasyHindiStore(context);
        cleanupOldPacks(folder,target);
    }
    private static void cleanupOldPacks(File folder,File keep){
        File[] files=folder.listFiles();if(files==null)return;
        for(File file:files){
            if(file.equals(keep)||!file.isFile())continue;
            String name=file.getName();
            if((name.startsWith("quran-")&&name.endsWith(".sqlite"))||"install.tmp".equals(name))
                file.delete(); // Best-effort cleanup only after the current immutable pack verified.
        }
    }
    static String asset(Context c,String name) throws IOException {
        try(InputStream in=c.getAssets().open(name);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);return out.toString("UTF-8");
        }
    }
    static String hash(File file) throws Exception {
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)sha.update(b,0,n);}
        StringBuilder out=new StringBuilder();for(byte b:sha.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    Surah surah(int id){return surahs.get(Math.max(1,Math.min(114,id))-1);}
    private static <K,V> Map<K,V> lru(final int limit){
        return Collections.synchronizedMap(new LinkedHashMap<K,V>(limit,.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<K,V> eldest){return size()>limit;}
        });
    }
    private Ayah ayah(Cursor c){return new Ayah(c.getInt(1),c.getInt(2),c.getString(3),c.getString(4),c.getInt(5));}
    private void cacheAyah(Ayah value){if(value!=null)ayahCache.put(value.id,value);}
    Ayah ayah(String id){
        if(id==null)return null;Ayah cached=ayahCache.get(id);if(cached!=null)return cached;
        try(Cursor c=db.rawQuery("SELECT * FROM ayah WHERE id=?",new String[]{id})){
            if(!c.moveToFirst())return null;Ayah value=ayah(c);cacheAyah(value);return value;
        }
    }
    ReadingPosition readingPosition(String encoded) {
        ReadingPosition p=ReadingPosition.parse(encoded);if(p==null||ayah(p.pageId)==null)return null;
        Ayah anchor=ayah(p.anchorId);
        return anchor!=null&&p.codePoint<=anchor.arabic.codePointCount(0,anchor.arabic.length())?p:null;
    }
    List<Ayah> page(int surah,int start,int limit) {
        int count=Math.max(1,Math.min(limit,30));String key=surah+":"+start+":"+count;
        List<Ayah> cached=pageCache.get(key);if(cached!=null)return cached;
        List<Ayah> list=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT * FROM ayah WHERE surah=? AND number>=? ORDER BY number LIMIT ?",new String[]{""+surah,""+start,""+count})){
            while(c.moveToNext()){Ayah value=ayah(c);list.add(value);cacheAyah(value);}
        }
        List<Ayah> result=Collections.unmodifiableList(list);pageCache.put(key,result);return result;
    }
    /** One indexed read per block, shared by overlapping reader windows across Surah boundaries. */
    List<Ayah> followWindow(Ayah current) {
        final int block = 8, back = VoiceFollowTracker.REVISIT_RADIUS, ahead = 10;
        int first = current.ordinal / block * block;
        String key = "follow:" + first;
        List<Ayah> rows = pageCache.get(key);
        if (rows == null) {
            List<Ayah> loaded = new ArrayList<>(back + block + ahead);
            try (Cursor cursor = db.rawQuery("SELECT id,surah,number,arabic,sha256,ordinal FROM ayah "
                    + "WHERE ordinal BETWEEN ? AND ? ORDER BY ordinal",
                    new String[]{String.valueOf(first - back), String.valueOf(first + block - 1 + ahead)})) {
                while (cursor.moveToNext()) {
                    Ayah row = ayah(cursor);
                    loaded.add(row);
                    cacheAyah(row);
                }
            }
            rows = Collections.unmodifiableList(loaded);
            if (rows.isEmpty()) return rows;
            pageCache.put(key, rows);
        }
        int at = current.ordinal - rows.get(0).ordinal;
        return rows.subList(Math.max(0, at - back), Math.min(rows.size(), at + ahead + 1));
    }
    List<Word> words(String ayahId) {
        if(ayahId==null)return Collections.emptyList();List<Word> cached=wordCache.get(ayahId);if(cached!=null)return cached;
        List<Word> list=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT * FROM word WHERE ayah_id=? ORDER BY start_cp",new String[]{ayahId})){while(c.moveToNext())list.add(new Word(c,authoredHindi));}
        List<Word> result=Collections.unmodifiableList(list);wordCache.put(ayahId,result);return result;
    }
    Map<String,List<Word>> words(List<Ayah> ayahs) {
        LinkedHashMap<String,List<Word>> out=new LinkedHashMap<>();
        if(ayahs==null||ayahs.isEmpty())return out;
        List<String> missing=new ArrayList<>();
        for(Ayah ayah:ayahs)if(ayah!=null&&!out.containsKey(ayah.id)){
            List<Word> cached=wordCache.get(ayah.id);
            if(cached!=null)out.put(ayah.id,cached);
            else{out.put(ayah.id,new ArrayList<>());missing.add(ayah.id);}
        }
        if(missing.isEmpty())return out;
        String marks=String.join(",",Collections.nCopies(missing.size(),"?"));
        try(Cursor c=db.rawQuery("SELECT * FROM word WHERE ayah_id IN ("+marks+") ORDER BY ayah_id,start_cp",missing.toArray(new String[0]))){
            while(c.moveToNext()){
                Word word=new Word(c,authoredHindi);List<Word> list=out.get(word.ayahId);if(list!=null)list.add(word);
            }
        }
        for(String id:missing){
            List<Word> result=Collections.unmodifiableList(new ArrayList<>(out.get(id)));wordCache.put(id,result);out.put(id,result);
        }
        return out;
    }
    Word word(String id){try(Cursor c=db.rawQuery("SELECT * FROM word WHERE id=?",new String[]{id})){return c.moveToFirst()?new Word(c,authoredHindi):null;}}
    List<SourceGlossSpan> sourceGlossSpans(Word word,String language){
        if(word==null||word.position<1)return Collections.emptyList();
        List<SourceGlossSpan> spans=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT first_word,last_word,arabic,gloss,source FROM source_gloss_span WHERE ayah_id=? AND language=? AND first_word<=? AND last_word>=? ORDER BY first_word,last_word",
                new String[]{word.ayahId,language,Integer.toString(word.position),Integer.toString(word.position)})){
            while(c.moveToNext())spans.add(new SourceGlossSpan(c));
        }
        return Collections.unmodifiableList(spans);
    }
    Ayah contextFor(String id) {
        RecallTarget target=RecallTarget.parse(id);return target==null?null:ayah(target.ayahId);
    }
    AyahTransition transition(String id) {
        RecallTarget target=RecallTarget.parse(id);if(target==null||target.kind!=RecallTarget.Kind.TRANSITION)return null;
        Ayah from=ayah(target.ayahId),to=ayah(target.nextAyahId);
        if(from==null||to==null)return null;
        try{return new AyahTransition(from,to);}catch(IllegalArgumentException invalid){return null;}
    }
    boolean hasRecallTarget(String id) {
        RecallTarget target=RecallTarget.parse(id);
        return target!=null&&(target.kind==RecallTarget.Kind.TRANSITION?transition(id)!=null:recallText(id)!=null);
    }
    /** A phrase is an exact substring, including its source marks, never reconstructed text. */
    String recallText(String id) {
        RecallTarget target=RecallTarget.parse(id);if(target==null)return null;
        Ayah a=ayah(target.ayahId);if(a==null)return null;
        if(target.kind==RecallTarget.Kind.AYAH)return a.arabic;
        // Edges have two separately cited excerpts, never a fabricated combined verse.
        if(target.kind==RecallTarget.Kind.TRANSITION)return null;
        if(target.kind==RecallTarget.Kind.WORD||target.kind==RecallTarget.Kind.PREFATORY_WORD){Word w=word(id);return w==null?null:w.arabic;}
        Word first=word(target.ayahId+":W:"+target.first),last=word(target.ayahId+":W:"+target.last);
        if(first==null||last==null)return null;
        return a.arabic.substring(a.arabic.offsetByCodePoints(0,first.start),a.arabic.offsetByCodePoints(0,last.end));
    }
    private int ordinal(int surah,int ayah){
        if(surah<1||surah>surahs.size())return -1;
        Surah info=surahs.get(surah-1);if(ayah<1||ayah>info.count)return -1;
        return surahStarts[surah]+ayah-1;
    }
    List<Recall.Opportunity> upcoming(Collection<Recall.State> states,String fromId) {
        RecallTarget from=RecallTarget.parse(fromId);
        int fromOrdinal=from==null?-1:ordinal(from.surah,from.ayah);if(fromOrdinal<0)return Collections.emptyList();
        List<Recall.Opportunity> opportunities=new ArrayList<>();
        for(Recall.State state:states) {
            if(!state.active)continue;RecallTarget target=RecallTarget.parse(state.target);
            // Only the SAME saved word occurrence is proven here. Surface similarity is not sense identity.
            if(target==null||target.kind!=RecallTarget.Kind.WORD)continue;
            int nextOrdinal=ordinal(target.surah,target.ayah);if(nextOrdinal<0)continue;
            int distance=nextOrdinal-fromOrdinal;
            if(distance>=0&&distance<=10)opportunities.add(new Recall.Opportunity(state.target,distance,true));
        }
        return opportunities;
    }
    int occurrences(String surface) {try(Cursor c=db.rawQuery("SELECT count(*) FROM word WHERE surface_key=? AND position>0",new String[]{surface})){return c.moveToFirst()?c.getInt(0):0;}}
    List<Word> related(Word w) {
        List<Word> result=new ArrayList<>();
        if(w==null||w.en==null||w.en.trim().isEmpty())return result;
        // Same gloss/surface helps choose another context, never transfers a mastery score.
        try(Cursor c=db.rawQuery("SELECT * FROM word WHERE surface_key=? AND gloss_en=? AND ayah_id<>? ORDER BY id LIMIT 4",new String[]{w.surface,w.en,w.ayahId})){while(c.moveToNext())result.add(new Word(c,authoredHindi));}
        return result;
    }
    /** Arabic reading positions need only the immutable source table, never translation packs. */
    SearchEngine buildRecitationSearch(){
        List<Ayah> rows=new ArrayList<>(6236);
        try(Cursor c=db.rawQuery("SELECT id,surah,number,arabic,sha256,ordinal FROM ayah ORDER BY ordinal",null)){
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                rows.add(ayah(c));
            }
        }
        return SearchEngine.forRecitation(rows);
    }
    SearchEngine buildSearch(TranslationStore translations) {
        Map<String,List<SearchEngine.HintField>> meanings=translations==null?Collections.emptyMap():translations.searchFields();
        List<SearchEngine.Document> rows=new ArrayList<>();
        // Keep source word order explicit. SQLite does not guarantee the input order of
        // group_concat(), and continuity/phonetic ranking must never depend on query-plan luck.
        try(Cursor c=db.rawQuery("SELECT a.id,a.surah,a.number,a.arabic,a.sha256,a.ordinal,"+
                "w.gloss_en,w.gloss_hi,w.gloss_ur,w.transliteration "+
                "FROM ayah a LEFT JOIN word w ON w.ayah_id=a.id "+
                "ORDER BY a.ordinal,w.position,w.start_cp",null)) {
            String currentId=null;Ayah current=null;
            List<SearchEngine.HintField> hints=new ArrayList<>();StringBuilder sounds=new StringBuilder();
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                String id=c.getString(0);
                if(currentId!=null&&!currentId.equals(id)){
                    hints.addAll(meanings.getOrDefault(currentId,Collections.emptyList()));
                    rows.add(SearchEngine.Document.withHintFields(current,hints,sounds.toString()));
                    hints.clear();sounds.setLength(0);
                }
                if(!id.equals(currentId)){currentId=id;current=ayah(c);}
                appendHintField(hints,c.getString(6));
                appendHintField(hints,c.getString(7));
                appendHintField(hints,c.getString(8));
                appendHintField(hints,c.getString(9));
                appendSearchText(sounds,c.getString(9));
            }
            if(currentId!=null){
                hints.addAll(meanings.getOrDefault(currentId,Collections.emptyList()));
                rows.add(SearchEngine.Document.withHintFields(current,hints,sounds.toString()));
            }
        }
        return new SearchEngine(rows);
    }
    private static void appendHintField(List<SearchEngine.HintField> fields,String value){
        if(value!=null&&!value.trim().isEmpty())fields.add(SearchEngine.HintField.source(value));
    }
    private static void appendSearchText(StringBuilder out,String value){
        if(value==null||value.trim().isEmpty())return;
        if(out.length()>0)out.append(' ');
        out.append(value);
    }
    String sources(){try(Cursor c=db.rawQuery("SELECT value FROM provenance WHERE key='attribution'",null)){return c.moveToFirst()?c.getString(0):"";}}
    @Override public void close(){db.close();}
}
