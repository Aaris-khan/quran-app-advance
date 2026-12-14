package com.aaris.quran;

import android.os.CancellationSignal;
import com.aaris.quran.core.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/** Fuses independent corpus results and speech hypotheses without inventing source text. */
final class FederatedSearch {
    static final int MAX_HYPOTHESES = 3;
    static final int HADITH_PAGE_SIZE = 100;

    static final class Entry {
        final SearchEngine.Result quran;
        final SearchEngine.Response response;
        final HadithStore.Hit hadith;
        final String query, id;
        final int hypothesis;
        Entry(SearchEngine.Response response, SearchEngine.Result result, int hypothesis) {
            this.response=response; quran=result; hadith=null;
            query=response.query; id=result.ayah.id; this.hypothesis=hypothesis;
        }
        Entry(String query, HadithStore.Hit hit, int hypothesis) {
            response=null; quran=null; hadith=hit; this.query=query;
            id=hit.record.id; this.hypothesis=hypothesis;
        }
        TextMatch match() { return quran!=null?quran.match:hadith.match; }
        boolean reference() { return quran!=null?quran.reference:hadith.reference; }
    }
    static final Comparator<Entry> ORDER = (a,b) -> {
        int tier=Integer.compare(evidenceTier(a),evidenceTier(b));
        if(tier!=0)return tier;
        return FederatedRank.compare(
        a.reference(),a.match(),a.quran!=null,a.hypothesis,a.id,a.quran==null||a.match().total<2?0:a.quran.sourceWordCount,
        b.reference(),b.match(),b.quran!=null,b.hypothesis,b.id,b.quran==null||b.match().total<2?0:b.quran.sourceWordCount);
    };
    /** A global key keeps cross-corpus ordering transitive; topic labels do not imply weak evidence. */
    private static int evidenceTier(Entry entry){
        if(entry.reference())return 0;
        TextMatch match=entry.match();
        boolean semantic=entry.hadith!=null&&entry.hadith.topic||entry.quran!=null&&entry.quran.meaning;
        boolean complete=match.total>0&&match.matched==match.total&&match.exact==match.total;
        if(!semantic&&!match.pronunciation&&(complete||match.verifiedSpacing))return 1;
        // Source-grounded Hadith topics compete with Quran meaning/partial/pronunciation
        // evidence, while a complete original quotation retains priority in either corpus.
        return 2;
    }

    static final class QuranLane {
        final LinkedHashMap<String,Entry> entries=new LinkedHashMap<>();
        final Map<String,Integer> recitationRanks=new HashMap<>();
        final List<SearchEngine.Response> responses=new ArrayList<>();
        /** Live voice is intentionally bounded; ordinary typed search has no voice cap. */
        boolean limited;
        /** A cold preview covers original Arabic only; full multilingual search still follows. */
        boolean provisional;
    }
    static final class HadithLane {
        final LinkedHashMap<String,Entry> entries=new LinkedHashMap<>();
        final LinkedHashMap<String,HadithStore.SearchPage> pages=new LinkedHashMap<>();
        final LinkedHashMap<String,Integer> hypotheses=new LinkedHashMap<>();
        boolean limited;
        boolean hasMore() {
            for(HadithStore.SearchPage p:pages.values())if(canAdvance(p))return true;
            return false;
        }
        int totalForSingleQuery() {
            return pages.size()==1?pages.values().iterator().next().total:entries.size();
        }
    }
    static List<String> queries(String text,List<String> voiceHypotheses) {
        LinkedHashMap<String,String> distinct=new LinkedHashMap<>();
        addQuery(distinct,text);
        if(voiceHypotheses!=null)for(String value:voiceHypotheses) {
            addQuery(distinct,value);
            if(distinct.size()>=MAX_HYPOTHESES)break;
        }
        return new ArrayList<>(distinct.values());
    }
    private static void addQuery(Map<String,String> distinct,String value) {
        if(value==null)return;
        String original=value.trim();
        // This helper also runs on the UI thread. Large pasted memories go unchanged to
        // background LongQuery planning; voice alternatives already have bounded lengths.
        String key=original.length()>LongQuery.SHORT_CHARS?original:
            original.replaceAll("[\\s\\p{Z}]+"," ").trim();
        // Only spacing is deduplicated. Keep script, polarity, spelling and original input.
        if(!key.isEmpty())distinct.putIfAbsent(key,original);
    }
    static QuranLane quran(SearchEngine engine,List<String> queries,int scope,
                           boolean liveVoice,CancellationSignal signal) {
        return quran(null,()->engine,queries,scope,liveVoice,signal);
    }
    /** Exact coordinates use the source store without waiting for a full-text index build. */
    static QuranLane quran(ContentStore content,Supplier<SearchEngine> engine,List<String> queries,int scope,
                           boolean liveVoice,CancellationSignal signal) {
        return quran(content,engine,queries,scope,liveVoice,signal,false);
    }
    static QuranLane quranSourcePreview(ContentStore content,Supplier<SearchEngine> engine,List<String> queries,int scope,
                                        boolean liveVoice,CancellationSignal signal) {
        return quran(content,engine,queries,scope,liveVoice,signal,true);
    }
    private static QuranLane quran(ContentStore content,Supplier<SearchEngine> engine,List<String> queries,int scope,
                                   boolean liveVoice,CancellationSignal signal,boolean sourcePreview) {
        QuranLane lane=new QuranLane();
        lane.provisional=sourcePreview;
        List<String> inputs=queries(null,queries);
        for(int i=0;i<inputs.size();i++) {
            cancelled(signal); UnifiedQuery intent=UnifiedQuery.parse(inputs.get(i),scope);
            if(!intent.quran)continue;
            QuranReference reference=intent.quranReference;
            if(sourcePreview&&!reference.isReference()&&!Arabic.hasArabic(intent.quranText))continue;
            SearchEngine.Response response=content!=null&&reference.isReference()
                ?SearchEngine.reference(inputs.get(i),reference.isValid()?content.ayah(reference.ayahId()):null)
                :sourcePreview?engine.get().searchRecitation(intent.quranText,liveVoice?201:6236)
                :reference.isReference()?engine.get().search(inputs.get(i),liveVoice?201:6236)
                :engine.get().searchText(intent.quranText,liveVoice?201:6236);
            cancelled(signal);lane.responses.add(response);
            int count=liveVoice?Math.min(200,response.results.size()):response.results.size();
            lane.limited|=count<response.results.size();
            String spoken=liveVoice&&i==0&&!reference.isReference()&&Arabic.hasArabic(intent.quranText)
                ?Arabic.tolerant(intent.quranText):"";
            for(int r=0;r<count;r++) {
                if((r&31)==0)cancelled(signal);
                Entry entry=new Entry(response,response.results.get(r),i);
                putBest(lane.entries,entry);
                if(spoken.contains(" ")&&entry.match().matched==entry.match().total) {
                    int rank=recitationRank(spoken,entry.quran.ayah.arabic);
                    if(rank<2)lane.recitationRanks.put(entry.id,rank);
                }
            }
        }
        cancelled(signal);
        return lane;
    }
    // Speech services commonly spell a Quranic superscript alif as a full alif.
    // Compare whole words in search shadows only. Keep the displayed scripture intact.
    private static int recitationRank(String spoken,String original) {
        String plain=Arabic.tolerant(original);
        String expanded=original.indexOf('\u0670')<0?plain:Arabic.tolerant(original.replace('\u0670','ا'));
        if(spoken.equals(plain)||spoken.equals(expanded))return 0;
        String phrase=" "+spoken+" ";
        return (" "+plain+" ").contains(phrase)||(" "+expanded+" ").contains(phrase)?1:2;
    }
    static boolean needsQuran(List<String> queries,int scope){
        for(String query:queries)if(UnifiedQuery.parse(query,scope).quran)return true;
        return false;
    }
    static boolean needsHadith(List<String> queries,int scope){
        for(String query:queries)if(UnifiedQuery.parse(query,scope).hadith)return true;
        return false;
    }
    static boolean referencesOnly(List<String> queries,int scope){
        for(String query:queries){UnifiedQuery intent=UnifiedQuery.parse(query,scope);if(intent.quran&&!intent.quranReference.isReference())return false;}
        return true;
    }
    static boolean canPreviewQuranSources(List<String> queries,int scope){
        for(String query:queries){
            UnifiedQuery intent=UnifiedQuery.parse(query,scope);
            if(intent.quran&&(intent.quranReference.isValid()
                    ||!intent.quranReference.isReference()&&Arabic.hasArabic(intent.quranText)))return true;
        }
        return false;
    }
    static HadithLane hadith(HadithStore store,List<String> queries,int scope,CancellationSignal signal) {
        if(signal==null)signal=new CancellationSignal();
        cancelled(signal);HadithLane lane=new HadithLane();if(store==null)return lane;
        List<String> inputs=queries(null,queries);
        for(int i=0;i<inputs.size();i++) {
            cancelled(signal);String q=inputs.get(i);
            if(!UnifiedQuery.parse(q,scope).hadith)continue;
            HadithStore.SearchPage page=store.searchPage(q,HADITH_PAGE_SIZE,0,signal);
            cancelled(signal);addPage(lane,page,i);
        }
        cancelled(signal);
        return lane;
    }
    static HadithLane more(HadithStore store,HadithLane previous,CancellationSignal signal) {
        if(signal==null)signal=new CancellationSignal();
        cancelled(signal);
        HadithLane lane=new HadithLane();lane.entries.putAll(previous.entries);
        lane.pages.putAll(previous.pages);lane.hypotheses.putAll(previous.hypotheses);lane.limited=previous.limited;
        for(Map.Entry<String,HadithStore.SearchPage> e:previous.pages.entrySet()) {
            cancelled(signal);HadithStore.SearchPage p=e.getValue();
            if(canAdvance(p)) {
                HadithStore.SearchPage page=store.searchPage(e.getKey(),HADITH_PAGE_SIZE,p.nextOffset,signal);
                cancelled(signal);addPage(lane,page,previous.hypotheses.get(e.getKey()));
            }
        }
        cancelled(signal);
        return lane;
    }
    /** Loaded entries are re-ranked. Unloaded SQL pages are not a global relevance proof. */
    static List<Entry> merge(QuranLane quran,HadithLane hadith) {
        List<Entry> result=new ArrayList<>();
        if(quran!=null)result.addAll(quran.entries.values());
        if(hadith!=null)result.addAll(hadith.entries.values());
        Comparator<Entry> order=ORDER;
        if(quran!=null&&!quran.recitationRanks.isEmpty()){
            order=Comparator.comparingInt((Entry entry)->entry.reference()?-1:
                quran.recitationRanks.getOrDefault(entry.id,2)).thenComparing(ORDER);
        }
        result.sort(order);return result;
    }
    private static void addPage(HadithLane lane,HadithStore.SearchPage page,int hypothesis) {
        lane.pages.put(page.query,page);lane.hypotheses.put(page.query,hypothesis);lane.limited|=page.limited;
        // Retain an incomplete source total but stop a failed cursor from offering endless more.
        lane.limited|=page.nextOffset<=page.offset&&page.nextOffset<page.total;
        for(HadithStore.Hit hit:page.hits)putBest(lane.entries,new Entry(page.query,hit,hypothesis));
    }
    private static boolean canAdvance(HadithStore.SearchPage page) {
        return page.nextOffset>page.offset&&page.nextOffset<page.total;
    }
    private static void putBest(Map<String,Entry> entries,Entry candidate) {
        Entry existing=entries.get(candidate.id);
        // Repeated/duplicate hypotheses cannot multiply a result's evidence or score.
        if(existing==null||ORDER.compare(candidate,existing)<0)entries.put(candidate.id,candidate);
    }
    private static void cancelled(CancellationSignal signal) {
        if(Thread.currentThread().isInterrupted())throw new CancellationException();
        if(signal!=null)signal.throwIfCanceled();
    }
}
