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
        String closeVoiceAyah;
        final List<SearchEngine.Response> responses=new ArrayList<>();
        SearchEngine.Response orderedResponse;
        int passageHypothesis;
        /** Live voice is intentionally bounded; ordinary typed search has no voice cap. */
        boolean limited;
        /** A preview will be replaced when the full multilingual search finishes. */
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
    /** One immutable interpretation per distinct phrase for this search generation only. */
    static final class Plan {
        final List<String> inputs;
        final List<String> reserve;
        final List<UnifiedQuery> intents;
        final boolean quran,hadith,referencesOnly,canPreview;

        Plan(List<String> phrases,int scope,UnifiedQuery first) {
            inputs=Collections.unmodifiableList(queries(null,phrases));
            // Keep the three full searches. Only the next two provider phrases can
            // try the exact passage index, without extra Hadith/translation searches.
            List<String> extra=new ArrayList<>();
            if(phrases!=null && inputs.size()==MAX_HYPOTHESES && scope!=UnifiedQuery.HADITH){
                for(int i=MAX_HYPOTHESES;i<Math.min(phrases.size(),VoiceTranscript.MAX_ALTERNATIVES);i++){
                    String value=phrases.get(i);
                    // Preserve provider order even if one reserved slot is not Arabic.
                    extra.add(value!=null&&value.length()<=LongQuery.SHORT_CHARS&&Arabic.hasArabic(value)
                            &&!inputs.contains(value)?value:"");
                }
            }
            reserve=Collections.unmodifiableList(extra);
            List<UnifiedQuery> parsed=new ArrayList<>(inputs.size());
            boolean needQuran=false,needHadith=false,onlyReferences=true,preview=false;
            for(String input:inputs){
                UnifiedQuery intent=parsed.isEmpty()&&first!=null?first:UnifiedQuery.parse(input,scope);
                parsed.add(intent);
                needQuran|=intent.quran;
                needHadith|=intent.hadith;
                if(!intent.quran)continue;
                QuranReference reference=intent.quranReference;
                onlyReferences&=reference.isReference();
                preview|=reference.isValid()||!reference.isReference()&&Arabic.hasArabic(intent.quranText);
            }
            intents=Collections.unmodifiableList(parsed);
            quran=needQuran;hadith=needHadith;referencesOnly=onlyReferences;canPreview=preview;
        }
    }

    static QuranLane previewPassage(SearchEngine engine, Plan plan, CancellationSignal signal) {
        cancelled(signal);
        if(engine==null||plan.intents.isEmpty()||plan.referencesOnly)return null;
        UnifiedQuery first=plan.intents.get(0);
        if(!first.quran||first.quranReference.isReference())return null;
        SearchEngine.Response preview=engine.previewPassage(first.quranText);
        if(preview==null)return null;
        cancelled(signal);
        QuranLane lane=new QuranLane();
        lane.provisional=true;
        lane.orderedResponse=preview;
        lane.responses.add(preview);
        for(SearchEngine.Result part:preview.results)lane.entries.put(part.ayah.id,new Entry(preview,part,0));
        return lane;
    }

    static QuranLane quran(SearchEngine engine,List<String> queries,int scope,
                           boolean liveVoice,CancellationSignal signal) {
        return quran(null,()->engine,queries,scope,liveVoice,signal);
    }
    /** Exact coordinates use the source store without waiting for a full-text index build. */
    static QuranLane quran(ContentStore content,Supplier<SearchEngine> engine,List<String> queries,int scope,
                           boolean liveVoice,CancellationSignal signal) {
        cancelled(signal);
        return quran(content,engine,new Plan(queries,scope,null),liveVoice,signal,false);
    }
    static QuranLane quran(ContentStore content,Supplier<SearchEngine> engine,Plan plan,
                           boolean liveVoice,CancellationSignal signal,boolean sourcePreview) {
        QuranLane lane=new QuranLane();
        lane.provisional=sourcePreview;
        boolean question=false;
        List<String> inputs=plan.inputs;
        for(int i=0;i<inputs.size();i++) {
            cancelled(signal); UnifiedQuery intent=plan.intents.get(i);
            if(!intent.quran)continue;
            QuranReference reference=intent.quranReference;
            if(sourcePreview&&!reference.isReference()&&!Arabic.hasArabic(intent.quranText))continue;
            SearchEngine.Response response=content!=null&&reference.isReference()
                ?SearchEngine.reference(inputs.get(i),reference.isValid()?content.ayah(reference.ayahId()):null)
                :sourcePreview?engine.get().searchArabicPreview(intent.quranText,liveVoice?201:6236)
                :reference.isReference()?engine.get().search(inputs.get(i),liveVoice?201:6236)
                :engine.get().searchText(intent.quranText,liveVoice?201:6236);
            cancelled(signal);lane.responses.add(response);
            // Promote a single coherent run, never a set assembled from conflicting hypotheses.
            // A complete alternative may resolve one uncertain primary word. It must preserve
            // the primary's negatives, and a complete primary source phrase keeps precedence.
            boolean eligible=response.passage!=null&&(i==0||!response.passage.pronunciation
                    && (response.passage.wordChanges==0 || response.passage.wordChanges==1 && !response.passage.spacingRepaired)
                    &&eligibleAlternative(plan,lane,response.query));
            if(eligible && (lane.orderedResponse==null ||
                    lane.orderedResponse.passage.approximate && !response.passage.approximate)){
                lane.orderedResponse=response;
                lane.passageHypothesis=i;
            }
            int count=liveVoice?Math.min(200,response.results.size()):response.results.size();
            lane.limited|=count<response.results.size();
            String spoken=liveVoice&&i==0&&!reference.isReference()&&Arabic.hasArabic(intent.quranText)
                ?Arabic.tolerant(intent.quranText):"";
            if(i==0&&!sourcePreview)question=spoken.startsWith("هل لم ")||spoken.startsWith("ا لم ");
            for(int r=0;r<count;r++) {
                if((r&31)==0)cancelled(signal);
                // Passage scores summarize the entire run. Never split an unchosen
                // alternative into individual high-scoring words in the ordinary list.
                if(response.results.get(r).passage!=null)continue;
                Entry entry=new Entry(response,response.results.get(r),i);
                putBest(lane.entries,entry);
                if(spoken.contains(" ")&&entry.match().matched==entry.match().total) {
                    int rank=recitationRank(spoken,entry.quran.ayah.arabic);
                    if(rank<2)lane.recitationRanks.put(entry.id,rank);
                }
            }
        }
        if(liveVoice && !plan.reserve.isEmpty() && !plan.referencesOnly
                && (lane.orderedResponse==null||lane.orderedResponse.passage.approximate)){
            for(int i=0;i<plan.reserve.size();i++){
                cancelled(signal);
                String candidate=plan.reserve.get(i);
                if(candidate.isEmpty()||!eligibleAlternative(plan,lane,candidate))continue;
                SearchEngine.Response verified=engine.get().exactSpeechPassage(candidate);
                if (verified == null) {
                    // One misheard word may hide a single ayah until the
                    // fourth or fifth alternative. Avoid broad extra searches.
                    if (!oneChangedWord(plan.intents.get(0).quranText, candidate)) continue;
                    SearchEngine.Response one = engine.get().exactSpeechAyah(candidate);
                    if (one != null) {
                        Entry entry = new Entry(one, one.results.get(0), MAX_HYPOTHESES+i);
                        putBest(lane.entries, entry);
                        lane.responses.add(one);
                    }
                    continue;
                }
                lane.orderedResponse=verified;
                lane.passageHypothesis=MAX_HYPOTHESES+i;
                lane.responses.add(verified);
                break;
            }
        }
        if(lane.orderedResponse!=null){
            for(SearchEngine.Result part:lane.orderedResponse.results){
                if(part.passage==null)break;
                Entry entry=new Entry(lane.orderedResponse,part,lane.passageHypothesis);
                Entry previous=lane.entries.get(entry.id);
                if(previous==null||!previous.reference())lane.entries.put(entry.id,entry);
            }
        }
        if(liveVoice&&lane.orderedResponse==null&&lane.recitationRanks.isEmpty()&&!lane.limited)
            lane.closeVoiceAyah=closeVoiceAyah(lane,signal);
        if(question&&lane.orderedResponse==null&&lane.recitationRanks.isEmpty()&&lane.closeVoiceAyah==null){
            SearchEngine.Response possible=engine.get().spokenQuestion(plan.intents.get(0).quranText);
            if(possible!=null){
                Entry suggestion=new Entry(possible,possible.results.get(0),0);
                putBest(lane.entries,suggestion);
                if(lane.entries.get(suggestion.id)==suggestion){
                    lane.responses.add(possible);
                    lane.closeVoiceAyah=suggestion.id;
                }
            }
        }
        cancelled(signal);
        return lane;
    }
    private static String closeVoiceAyah(QuranLane lane,CancellationSignal signal){
        String winner=null;
        List<String> spoken=null;
        for(Entry entry:lane.entries.values()){
            if(entry.hypothesis!=0||entry.reference()||entry.quran.meaning||entry.match().exact<2
                    ||entry.match().continuity<.8||entry.match().proximity<.6)continue;
            cancelled(signal);
            if(spoken==null)spoken=Arabic.tokens(Arabic.tolerant(entry.query));
            int extra=entry.quran.sourceWordCount-spoken.size();
            if(extra!=0&&extra!=4||!ArabicPassage.closeWholeAyah(spoken,entry.quran.ayah))continue;
            if(winner!=null)return null;
            winner=entry.id;
        }
        return winner;
    }
    private static boolean eligibleAlternative(Plan plan,QuranLane lane,String candidate){
        UnifiedQuery first=plan.intents.get(0);
        if(!first.quran||first.quranReference.isReference()||!Arabic.hasArabic(first.quranText)
                ||!lane.recitationRanks.isEmpty())return false;
        return protectedWords(first.quranText).equals(protectedWords(candidate));
    }
    private static boolean oneChangedWord(String primary, String alternative) {
        List<String> before = TextMatch.tokens(primary), after = TextMatch.tokens(alternative);
        if (before.size() != after.size()) return false;
        int changes = 0;
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).equals(after.get(i))) continue;
            if (++changes > 1 || VoiceTranscript.preserveBoundaryWord(before.get(i))
                    || VoiceTranscript.preserveBoundaryWord(after.get(i))) return false;
        }
        return changes == 1;
    }
    private static List<String> protectedWords(String text){
        List<String> words=new ArrayList<>();
        for(String word:TextMatch.tokens(text))if(VoiceTranscript.preserveBoundaryWord(word))words.add(word);
        return words;
    }
    // Speech services commonly spell a Quranic superscript alif as a full alif.
    // Compare whole words in search shadows only. Keep the displayed scripture intact.
    /** Identify repeated Arabic source text in this result snapshot. Do not
     * select a location from a secondary hypothesis or an approximate gloss. */
    static List<Ayah> repeatedAyahs(List<Entry> ranked, String query, CancellationSignal signal) {
        if (ranked.size() < 2 || query.length() > 320) return Collections.emptyList();
        Entry first = ranked.get(0);
        if (first.quran == null || first.hypothesis != 0 || first.reference() || first.quran.meaning
                || first.quran.pronunciation || first.quran.passage != null) return Collections.emptyList();
        List<String> words = TextMatch.tokens(query);
        if (words.size() < 3 || words.size() > 24) return Collections.emptyList();
        for (String word : words)
            if (!word.codePoints().allMatch(c -> Character.isLetter(c)
                    && Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC)) return Collections.emptyList();
        Ayah top = first.quran.ayah;
        String spoken = Arabic.tolerant(query);
        int rank = recitationRank(spoken, top.arabic);
        boolean phrase = rank == 1 && words.size() >= 4;
        if (!phrase && rank != 0 && !ArabicPassage.closeWholeAyah(words, top))
            return Collections.emptyList();
        // A phrase must appear as a contiguous sequence of whole words.
        // For a complete recitation require identical printed source words,
        // even if the recognizer misspelled one.
        String text = Arabic.safe(top.arabic);
        List<Ayah> locations = new ArrayList<>();
        int limit = phrase ? 8 : 32;
        for (int i = 0; i < ranked.size() && locations.size() < limit; i++) {
            if ((i & 31) == 0) cancelled(signal);
            Entry entry = ranked.get(i);
            if (entry.quran == null || entry.hypothesis != 0 || entry.reference() || entry.quran.meaning
                    || entry.quran.pronunciation || entry.quran.passage != null) continue;
            Ayah candidate = entry.quran.ayah;
            if (phrase) {
                if (entry.match().exact == words.size() && recitationRank(spoken, candidate.arabic) < 2)
                    locations.add(candidate);
            } else if (entry.quran.sourceWordCount == first.quran.sourceWordCount
                    && text.equals(Arabic.safe(candidate.arabic))) locations.add(candidate);
        }
        if (locations.size() < 2) return Collections.emptyList();
        locations.sort(Comparator.comparingInt(a -> a.ordinal));
        return locations;
    }

    private static int recitationRank(String spoken,String original) {
        String plain=Arabic.tolerant(original);
        String expanded=original.indexOf('\u0670')<0?plain:Arabic.expandedAlif(original);
        if(spoken.equals(plain)||spoken.equals(expanded))return 0;
        String phrase=" "+spoken+" ";
        return (" "+plain+" ").contains(phrase)||(" "+expanded+" ").contains(phrase)?1:2;
    }
    static HadithLane hadith(HadithStore store,List<String> queries,int scope,CancellationSignal signal) {
        cancelled(signal);
        return hadith(store,new Plan(queries,scope,null),signal);
    }
    static HadithLane hadith(HadithStore store,Plan plan,CancellationSignal signal) {
        if(signal==null)signal=new CancellationSignal();
        cancelled(signal);HadithLane lane=new HadithLane();if(store==null)return lane;
        for(int i=0;i<plan.inputs.size();i++) {
            cancelled(signal);String q=plan.inputs.get(i);
            if(!plan.intents.get(i).hadith)continue;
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
        // Within a band, prefer a single coherent short recitation to scattered
        // approximate hits. References and complete quotations retain priority.
        if(quran!=null&&quran.closeVoiceAyah!=null){
            order=Comparator.comparingInt(FederatedSearch::evidenceTier)
                    .thenComparing(entry->entry.match().band)
                    .thenComparingInt(entry->entry.id.equals(quran.closeVoiceAyah)?0:1).thenComparing(ORDER);
        }
        if(quran!=null&&!quran.recitationRanks.isEmpty()){
            order=Comparator.comparingInt((Entry entry)->entry.reference()?-1:
                quran.recitationRanks.getOrDefault(entry.id,2)).thenComparing(ORDER);
        }
        if(quran!=null&&quran.orderedResponse!=null){
            order=Comparator.comparingInt((Entry entry)->entry.reference()?-1:
                entry.response==quran.orderedResponse&&entry.quran.passage!=null
                    ?entry.quran.ayah.number:Integer.MAX_VALUE).thenComparing(order);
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
