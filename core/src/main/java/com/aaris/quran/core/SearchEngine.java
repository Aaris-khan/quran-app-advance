package com.aaris.quran.core;

import java.util.*;

/** Rebuildable deterministic indexes. Matching text is not a religious conclusion. */
public final class SearchEngine {
    public static final String VERSION = "ranked-30-connected-speech";
    private enum Mode { FULL, ARABIC_PREVIEW, READER }
    public enum Strength { STRONG_TEXT, RELATED }
    public enum Origin { USER, AI }
    public static final class Query {
        public final String text;
        public final Origin origin;
        private final boolean referenceEligible;
        public Query(String text, Origin origin) {
            this(text,origin,true);
        }
        private Query(String text, Origin origin, boolean referenceEligible) {
            this.text=Objects.requireNonNull(text); this.origin=Objects.requireNonNull(origin);
            this.referenceEligible=referenceEligible;
        }
    }
    /** Non-destructive query lattice. Original wording is never replaced by a repair. */
    public static final class Variant {
        public final String original, safe, tolerant,retrievalText;
        public final boolean spacingRepaired;
        private final boolean referenceEligible;
        public final Origin origin;
        public final double normalizationCost;
        Variant(Query q) {
            this(q,q.text.trim());
        }
        Variant(Query q,String retrievalText) {
            original=q.text.trim();origin=q.origin;this.retrievalText=retrievalText;
            spacingRepaired=!original.equals(retrievalText);
            referenceEligible=q.referenceEligible&&!spacingRepaired;
            safe=Arabic.safe(retrievalText);tolerant=Arabic.tolerant(retrievalText);
            normalizationCost=(safe.equals(tolerant)?0:0.2)+(spacingRepaired?.15:0);
        }
    }
    /** One original source field or a separately identified, generated retrieval shadow. */
    public static final class HintField {
        public final String text;
        public final boolean generated;
        private HintField(String text,boolean generated){this.text=text==null?"":text;this.generated=generated;}
        public static HintField source(String text){return new HintField(text,false);}
        public static HintField generated(String text){return new HintField(text,true);}
    }
    public static final class Document {
        public final Ayah ayah;
        public final String hints,transliteration;
        private final List<HintField> hintFields;
        public Document(Ayah ayah,String hints) { this(ayah,hints,hints); }
        public Document(Ayah ayah,String hints,String transliteration) {
            this.ayah=Objects.requireNonNull(ayah);this.hints=hints==null?"":hints;
            this.transliteration=transliteration==null?"":transliteration;hintFields=null;
        }
        private Document(Ayah ayah,List<HintField> fields,String transliteration){
            this.ayah=Objects.requireNonNull(ayah);hints="";
            this.transliteration=transliteration==null?"":transliteration;
            hintFields=Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(fields)));
        }
        /** Field text is never joined into a synthetic quotation or retained after indexing. */
        public static Document withHintFields(Ayah ayah,List<HintField> fields,String transliteration){
            return new Document(ayah,fields,transliteration);
        }
    }
    public static final class Result {
        public final Ayah ayah;
        public final Strength strength;
        public final List<String> reasons;
        public final double score;
        public final List<Integer> matchedVariants;
        public final double transformationCost;
        public final TextMatch match;
        public final boolean reference,meaning,pronunciation;
        /** Verified source-word spacing for highlights only; the user's query remains unchanged. */
        public final String evidenceQuery;
        public final int sourceWordCount;
        public final QuranPassage passage;
        Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost) {
            this(ayah,strength,reasons,score,variants,cost,TextMatch.exactReference(),true,false);
        }
        Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost,TextMatch match) {
            this(ayah,strength,reasons,score,variants,cost,match,false,false);
        }
        private Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost,TextMatch match,boolean reference,boolean meaning) {
            this(ayah,strength,reasons,score,variants,cost,match,reference,meaning,"");
        }
        private Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost,TextMatch match,boolean reference,boolean meaning,String evidenceQuery) {
            this(ayah,strength,reasons,score,variants,cost,match,reference,meaning,evidenceQuery,Arabic.tokens(ayah.arabic).size());
        }
        private Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost,TextMatch match,boolean reference,boolean meaning,String evidenceQuery,int sourceWordCount) {
            this(ayah,strength,reasons,score,variants,cost,match,reference,meaning,evidenceQuery,sourceWordCount,null);
        }
        private Result(Ayah ayah,Strength strength,List<String> reasons,double score,List<Integer> variants,double cost,
                       TextMatch match,boolean reference,boolean meaning,String evidenceQuery,int sourceWordCount,QuranPassage passage) {
            this.passage=passage;
            this.match=match;this.reference=reference;this.meaning=meaning;
            this.evidenceQuery=evidenceQuery==null?"":evidenceQuery;
            pronunciation=match.pronunciation;this.sourceWordCount=sourceWordCount;
            this.ayah=ayah;this.strength=strength;this.reasons=Collections.unmodifiableList(new ArrayList<>(reasons));
            this.score=score;this.matchedVariants=Collections.unmodifiableList(new ArrayList<>(variants));transformationCost=cost;
        }
    }
    public static final class Response {
        public final List<Result> results;
        public final List<Variant> variants;
        public final Map<String,Integer> trace;
        public final String query,intent,gate;
        public final int candidates;
        public final long elapsedNanos;
        public final FragmentSearch.Report fragments;
        /** Non-null only for a unique, fully checked span of the original Arabic index. */
        public final QuranPassage passage;
        Response(String query,String intent,List<Result> results,List<Variant> variants,Map<String,Integer> trace,long started) {
            this(query,intent,results,variants,trace,started,null,null);
        }
        Response(String query,String intent,List<Result> results,List<Variant> variants,Map<String,Integer> trace,long started,FragmentSearch.Report fragments,QuranPassage passage) {
            this.query=query;this.intent=intent;this.results=Collections.unmodifiableList(new ArrayList<>(results));
            this.variants=Collections.unmodifiableList(new ArrayList<>(variants));
            this.trace=Collections.unmodifiableMap(new LinkedHashMap<>(trace));
            candidates=trace.getOrDefault("candidates",0);elapsedNanos=System.nanoTime()-started;
            this.fragments=fragments;this.passage=passage;
            gate=fragments!=null&&(results.isEmpty()||results.get(0).match.coverage<1)?"FRAGMENTS_ONLY":results.isEmpty()?(fragments==null?"NO_RELIABLE_MATCH":"FRAGMENTS_ONLY"):results.get(0).strength==Strength.STRONG_TEXT?"STRONG_TEXT":"RELATED";
        }
    }
    private static final class Posting {
        final int doc,tf;
        Posting(int doc,int tf){this.doc=doc;this.tf=tf;}
    }
    private static final class Index {
        private static final int FIELD_CACHE_LIMIT=4096,FIELD_CACHE_RAW_CHARS=96;
        private static final int FIELD_CACHE_NORMALIZED_CHARS=192,FIELD_CACHE_TOKENS=32;
        final Map<String,List<Posting>> terms=new HashMap<>();
        // Normalized text repeats across translations and word glosses. Share equal immutable
        // tokens only while building this index; no process-wide intern pool survives it.
        private Map<String,String> canonicalWords=new HashMap<>();
        // Exact raw fields recur across source word glosses. Both the entry count and
        // each key/value are bounded; this temporary LRU is released with the builder.
        private Map<String,List<String>> normalizedFieldTokens;
        final List<List<String>> tokens=new ArrayList<>();
        final List<BitSet> fieldStarts=new ArrayList<>(),generatedTokens=new ArrayList<>();
        double averageLength;
        void add(String value,int doc) {
            addWords(Arabic.tokens(value),doc,null,null);
        }
        void addFields(List<HintField> fields,int doc){
            List<String> words=new ArrayList<>();BitSet starts=new BitSet(),generated=new BitSet();
            for(HintField field:fields){
                cancelled();if(field==null)continue;
                List<String> next=tokensForField(field.text);if(next.isEmpty())continue;
                int start=words.size();starts.set(start);words.addAll(next);
                if(field.generated)generated.set(start,words.size());
            }
            addWords(words,doc,starts,generated);
        }
        private List<String> tokensForField(String text){
            boolean shortField=text.length()<=FIELD_CACHE_RAW_CHARS;
            if(shortField&&normalizedFieldTokens!=null){
                List<String> cached=normalizedFieldTokens.get(text);if(cached!=null)return cached;
            }
            List<String> words=TextMatch.tokens(text);
            if(shortField&&words.size()<=FIELD_CACHE_TOKENS){
                int characters=Math.max(0,words.size()-1);
                for(String word:words)characters+=word.length();
                if(characters<=FIELD_CACHE_NORMALIZED_CHARS){
                    if(normalizedFieldTokens==null)normalizedFieldTokens=new LinkedHashMap<>(256,.75f,true);
                    if(normalizedFieldTokens.size()==FIELD_CACHE_LIMIT)
                        normalizedFieldTokens.remove(normalizedFieldTokens.keySet().iterator().next());
                    // addFields copies references into its own list before addWords may
                    // canonicalize them. Cached lists and original fields are not modified.
                    normalizedFieldTokens.put(text,words);
                }
            }
            return words;
        }
        private void addWords(List<String> words,int doc,BitSet starts,BitSet generated){
            tokens.add(words);fieldStarts.add(starts);generatedTokens.add(generated);averageLength+=words.size();
            Map<String,Integer> counts=new HashMap<>();
            for(int i=0;i<words.size();i++){
                if((i&127)==0)cancelled();String word=words.get(i);
                String canonical=canonicalWords.putIfAbsent(word,word);
                if(canonical!=null){word=canonical;words.set(i,canonical);}
                counts.merge(word,1,Integer::sum);
            }
            int emitted=0;
            for(Map.Entry<String,Integer> e:counts.entrySet()){
                if((emitted++&127)==0)cancelled();
                terms.computeIfAbsent(e.getKey(),k->new ArrayList<>()).add(new Posting(doc,e.getValue()));
            }
        }
        TextMatch compare(int doc,List<String> query,Map<String,List<String>> alternatives,Map<String,Double> weights){
            return TextMatch.compare(query,tokens.get(doc),alternatives,weights,fieldStarts.get(doc),generatedTokens.get(doc));
        }
        void finish(){
            averageLength=Math.max(1,averageLength/Math.max(1,tokens.size()));
            canonicalWords=null;
            normalizedFieldTokens=null;
        }
        Map<Integer,Double> rank(List<String> query) {
            Map<Integer,Double> scores=new HashMap<>();
            for(String term:new LinkedHashSet<>(query)) {
                cancelled();List<Posting> found=terms.get(term);if(found==null)continue;
                double idf=Math.log(1+(tokens.size()-found.size()+0.5)/(found.size()+0.5));
                for(Posting p:found)scores.merge(p.doc,idf*(p.tf*2.2)/(p.tf+1.2*(.25+.75*tokens.get(p.doc).size()/averageLength)),Double::sum);
            }
            return scores;
        }
    }
    private final List<Document> docs;
    private final List<String> safe=new ArrayList<>();
    private final Map<String,Integer> coordinates=new HashMap<>();
    private final QuranPassage.Index passages;
    private final Index arabic=new Index(),gloss=new Index(),sound=new Index();
    // Only the source's actual dagger alif can supply an ordinary written alif.
    // Keep these postings separate from literal words and their frequency scores.
    private final Map<String,List<Integer>> alifDocs = new HashMap<>();
    private final List<String[]> alifSpellings = new ArrayList<>();
    private final SpokenPhrase.Index spokenIndex;
    private final List<String[]> spokenWords=new ArrayList<>();
    private final List<List<String>> pronunciationForms=new ArrayList<>();
    private final Map<String,List<String>> glossVocabulary=new HashMap<>(),soundVocabulary=new HashMap<>();
    private final Map<String,List<String>> trigramVocabulary=new HashMap<>();
    private final Map<Integer,List<String>> arabicByLength=new HashMap<>(),glossByLength=new HashMap<>(),soundByLength=new HashMap<>();
    private final Map<String,List<String>> arabicForms=new HashMap<>(),formTrigrams=new HashMap<>();
    private final Map<Integer,List<String>> formsByLength=new HashMap<>();
    private static final int REPAIR_CACHE_LIMIT=256;
    private final Map<String,List<String>> arabicRepairCache=repairCache(),glossRepairCache=repairCache(),soundRepairCache=repairCache();
    private final Map<String,List<String>> formRepairCache=repairCache(),wordFormCache=repairCache();
    private final FragmentSearch fragments;
    /** Lightweight reader index. It never loads or retains translation / pronunciation fields. */
    public static SearchEngine forRecitation(List<Ayah> sources){
        List<Document> documents=new ArrayList<>(sources.size());
        for(Ayah source:sources){cancelled();documents.add(new Document(source,"",""));}
        return new SearchEngine(documents,true);
    }
    public SearchEngine(List<Document> documents) {
        this(documents,false);
    }
    private SearchEngine(List<Document> documents,boolean readerOnly) {
        cancelled();
        List<Document> sorted=new ArrayList<>(documents);
        sorted.sort(Comparator.comparingInt((Document d)->d.ayah.surah).thenComparingInt(d->d.ayah.number));
        List<Document> compact=new ArrayList<>(sorted.size());
        Map<String,String> spokenPool=new HashMap<>();
        for(int d=0;d<sorted.size();d++) {
            cancelled();Document doc=sorted.get(d);
            if(coordinates.put(doc.ayah.surah+":"+doc.ayah.number,d)!=null)throw new IllegalArgumentException("Duplicate source coordinate");
            safe.add(Arabic.safe(doc.ayah.arabic));arabic.add(Arabic.tolerant(doc.ayah.arabic),d);
            indexAlif(doc.ayah.arabic, d);
            if(!readerOnly)spokenWords.add(SpokenPhrase.source(doc.transliteration,arabic.tokens.get(d).size(),spokenPool));
            if(doc.hintFields==null)gloss.add(TextMatch.normalize(doc.hints),d);else gloss.addFields(doc.hintFields,d);
            List<String> forms=Pronunciation.sourceForms(doc.transliteration);pronunciationForms.add(forms);
            sound.add(String.join(" ",Pronunciation.keys(forms)),d);
            // Hints/transliteration are fully indexed above; retaining the large combined strings
            // would duplicate translation memory on low-RAM devices. Result identity only needs Ayah.
            compact.add(new Document(doc.ayah,"",""));
        }
        spokenIndex = readerOnly ? null : new SpokenPhrase.Index(spokenWords);
        docs=Collections.unmodifiableList(compact);
        passages=new QuranPassage.Index(docs,arabic.tokens,alifSpellings);
        arabic.finish();gloss.finish();sound.finish();
        indexByLength(arabic.terms.keySet(),arabicByLength);indexByLength(gloss.terms.keySet(),glossByLength);indexByLength(sound.terms.keySet(),soundByLength);
        for(String word:sound.terms.keySet()){
            cancelled();for(String gram:Arabic.trigrams(word))soundVocabulary.computeIfAbsent(gram,k->new ArrayList<>()).add(word);
        }
        for(String word:gloss.terms.keySet()){
            cancelled();for(String gram:Arabic.trigrams(word))glossVocabulary.computeIfAbsent(gram,k->new ArrayList<>()).add(word);
        }
        cancelled();List<String> vocabulary=new ArrayList<>(arabic.terms.keySet());Collections.sort(vocabulary);
        for(String word:vocabulary){
            cancelled();
            for(String gram:Arabic.trigrams(word))trigramVocabulary.computeIfAbsent(gram,k->new ArrayList<>()).add(word);
            for(String form:Arabic.lightForms(word))arabicForms.computeIfAbsent(form,k->new ArrayList<>()).add(word);
        }
        indexByLength(arabicForms.keySet(),formsByLength);
        for(String form:arabicForms.keySet()){
            cancelled();for(String gram:Arabic.trigrams(form))formTrigrams.computeIfAbsent(gram,k->new ArrayList<>()).add(form);
        }
        // Reader alignment consumes Ayah.arabic directly; a second per-word fragment index
        // would duplicate offsets/vocabulary that only mixed-quotation search needs.
        if(readerOnly)fragments=null;
        else{List<Ayah> sources=new ArrayList<>();for(Document document:docs)sources.add(document.ayah);fragments=new FragmentSearch(sources);}
        cancelled();
    }
    public Response search(String input,int limit) {
        return search(input,limit,true);
    }
    /** The caller already classified the original input. A cleaned text query cannot supply a citation. */
    public Response searchText(String input,int limit) {
        return search(input,limit,false);
    }
    private Response search(String input,int limit,boolean allowReference) {
        String raw=input==null?"":input;
        LongQuery.Plan userPlan=LongQuery.plan(raw);
        List<Query> all=new ArrayList<>();
        boolean eligible=allowReference&&!userPlan.segmented&&raw.length()<=QuranReference.MAX_CHARS;
        for(String window:userPlan.windows)all.add(new Query(window,Origin.USER,eligible));
        return searchQueries(raw,all,limit,userPlan.segmented,userPlan.sourceWindows,Mode.FULL);
    }
    /**
     * Reader-follow candidates come from the original Arabic source only. Translation words,
     * generated hint fields and pronunciation shadows cannot identify an Arabic reading position.
     * The caller still has to align each candidate against its source and apply continuity gates.
     * Ordinary multilingual search retains its independent full retrieval lanes.
     */
    public Response searchRecitation(String input,int limit) {
        return searchArabic(input,limit,Mode.READER);
    }
    /** Display-only suggestions while the full translation index is starting. */
    public Response searchArabicPreview(String input,int limit) {
        return searchArabic(input,limit,Mode.ARABIC_PREVIEW);
    }
    private Response searchArabic(String input,int limit,Mode mode) {
        String raw=input==null?"":input;
        LongQuery.Plan plan=LongQuery.plan(raw);List<Query> queries=new ArrayList<>();
        for(String window:plan.windows)if(arabicOnly(window))queries.add(new Query(window,Origin.USER,mode==Mode.READER&&!plan.segmented));
        return searchQueries(raw,queries,limit,plan.segmented,plan.sourceWindows,mode);
    }
    private void indexAlif(String source, int doc) {
        String[] alternatives = null;
        if (source.indexOf('\u0670') >= 0) {
            List<String> keys = arabic.tokens.get(doc);
            List<String> expanded = Arabic.tokens(Arabic.expandedAlif(source));
            if (keys.size() == expanded.size()) for (int i = 0; i < keys.size(); i++) {
                String form = expanded.get(i);
                if (keys.get(i).equals(form) || TextMatch.negative(keys.get(i)) || TextMatch.negative(form)) continue;
                if (alternatives == null) alternatives = new String[keys.size()];
                alternatives[i] = form;
                alifDocs.computeIfAbsent(form, key -> new ArrayList<>()).add(doc);
            }
        }
        alifSpellings.add(alternatives);
    }

    private BitSet wordDocuments(Index index, String word) {
        BitSet found = new BitSet();
        addPostings(found, index, word);
        if (index == arabic) for (int doc : alifDocs.getOrDefault(word, Collections.emptyList())) found.set(doc);
        return found;
    }

    private boolean ordinaryAlif(int doc, int position, String word) {
        String[] forms = alifSpellings.get(doc);
        return forms != null && word.equals(forms[position]);
    }

    static final class RecitationLocation {
        final Ayah ayah;
        final int wordsInFirstAyah, wordsInLastAyah;
        RecitationLocation(Ayah ayah, int first, int last) {
            this.ayah = ayah;
            wordsInFirstAyah = first;
            wordsInLastAyah = last;
        }
    }

    Ayah uniqueRecitation(List<String> words) {
        RecitationLocation location = recitationLocation(words);
        return location == null ? null : location.ayah;
    }

    private boolean consecutive(int first) {
        if (first < 0 || first + 1 >= docs.size()) return false;
        Ayah a = docs.get(first).ayah, b = docs.get(first + 1).ayah;
        return a.surah == b.surah && a.number + 1 == b.number && a.ordinal + 1 == b.ordinal;
    }

    /**
     * A single partial can contain several short ayahs. For each occurrence
     * of the rarest spoken word there is only one possible starting position.
     * Walk back by its query offset, then check the whole run in source order.
     * A second location, including another position in the same ayah, is a tie.
     */
    RecitationLocation recitationLocation(List<String> words) {
        if (words.size() < 3 || words.size() > VoiceTranscript.SEARCH_TOKENS) return null;
        int fewest = Integer.MAX_VALUE, pivot = 0;
        for (int i = 0; i < words.size(); i++) {
            cancelled();
            String word = words.get(i);
            if (!Arabic.hasArabic(word)) return null;
            int count = arabic.terms.getOrDefault(word, Collections.emptyList()).size()
                    + alifDocs.getOrDefault(word, Collections.emptyList()).size();
            if (count == 0) return null;
            if (count < fewest) { fewest = count; pivot = i; }
        }
        String anchor = words.get(pivot);
        BitSet containing = wordDocuments(arabic, anchor);
        RecitationLocation found = null;
        for (int d = containing.nextSetBit(0); d >= 0; d = containing.nextSetBit(d + 1)) {
            cancelled();
            List<String> tokens = arabic.tokens.get(d);
            for (int at = 0; at < tokens.size(); at++) {
                if (!anchor.equals(tokens.get(at)) && !ordinaryAlif(d, at, anchor)) continue;
                RecitationLocation match = recitationRun(words, d, at - pivot);
                if (match == null) continue;
                if (found != null) return null;
                found = match;
            }
        }
        return found;
    }

    private RecitationLocation recitationRun(List<String> words, int doc, int start) {
        while (start < 0) {
            if (!consecutive(doc - 1)) return null;
            int previous = arabic.tokens.get(--doc).size();
            if (previous == 0) return null;
            start += previous;
        }
        List<String> tokens = arabic.tokens.get(doc);
        int first = Math.min(words.size(), tokens.size() - start);
        int position = start, last = 0, expanded = 0, expansionDoc = -1;
        for (String word : words) {
            if (position == tokens.size()) {
                if (!consecutive(doc)) return null;
                tokens = arabic.tokens.get(++doc);
                if (tokens.isEmpty()) return null;
                position = last = 0;
            }
            if (!word.equals(tokens.get(position))) {
                // At most one printed small alif per ayah, two in the whole
                // phrase. Never infer a letter from spelling similarity.
                if (expansionDoc == doc || ++expanded > 2 || !ordinaryAlif(doc, position, word)) return null;
                expansionDoc = doc;
            }
            position++;
            last++;
        }
        return new RecitationLocation(docs.get(doc).ayah, first, last);
    }

    /** Exact coordinate results can be prepared without building or waiting for a text index. */
    public static Response reference(String original,Ayah ayah){
        long started=System.nanoTime();String raw=original==null?"":original;
        QuranReference coordinate=QuranReference.parse(raw);
        List<Result> results=new ArrayList<>();
        if(ayah!=null&&coordinate.isValid()&&ayah.surah==coordinate.surah&&ayah.number==coordinate.ayah)
            results.add(new Result(ayah,Strength.STRONG_TEXT,Collections.singletonList("Ayah reference"),
                1,Collections.singletonList(0),0));
        List<Variant> variants=raw.trim().isEmpty()?Collections.emptyList():
            Collections.singletonList(new Variant(new Query(raw,Origin.USER)));
        Map<String,Integer> trace=new LinkedHashMap<>();trace.put("variants",variants.size());
        trace.put("candidates",results.size());trace.put("accepted",results.size());trace.put("rejected",0);
        trace.put("direct_reference",1);
        return new Response(raw,"COORDINATE",results,variants,trace,started);
    }
    /** AI variants are explicitly tagged; more matching variants never verify an answer. */
    public Response search(String original,List<Query> queries,int limit) {
        String raw=original==null?"":original;
        LongQuery.Plan userPlan=LongQuery.plan(raw);
        List<Query> all=new ArrayList<>();
        if(userPlan.segmented){
            for(String window:userPlan.windows)all.add(new Query(window,Origin.USER,false));
        }else{
            // Preserve the historical explicit multi-formulation API: callers using this
            // overload may intentionally place independent user formulations on separate lines.
            for(String line:raw.split("\\R"))if(!line.trim().isEmpty())
                all.add(new Query(line.trim(),Origin.USER));
            if(all.isEmpty())for(String window:userPlan.windows)all.add(new Query(window,Origin.USER));
        }

        // External variants are also bounded through the same planner. Never reject a useful
        // pasted query merely because one formulation is long.
        if(queries!=null)for(Query query:queries){
            if(query==null||query.text==null||query.text.trim().isEmpty())continue;
            // Compaction cannot restore citation eligibility rejected by the original input length.
            boolean eligible=query.referenceEligible&&query.text.length()<=QuranReference.MAX_CHARS;
            LongQuery.Plan planned=LongQuery.plan(query.text);
            for(String window:planned.windows){
                all.add(new Query(window,query.origin,eligible&&!planned.segmented));
                if(all.size()>=24)break;
            }
            if(all.size()>=24)break;
        }
        return searchQueries(raw,all,limit,userPlan.segmented,userPlan.sourceWindows,Mode.FULL);
    }
    private Response searchQueries(String original,List<Query> queries,int limit,boolean longUser,int sourceWindows,Mode mode) {
        long started=System.nanoTime();List<Variant> variants=new ArrayList<>();Map<String,Integer> trace=new LinkedHashMap<>();
        String raw=original==null?"":original;
        Map<String,Variant> distinct=new LinkedHashMap<>();
        for(Query q:queries) {
            cancelled();Variant v=new Variant(q);if(v.safe.isEmpty())continue;
            // LongQuery already keeps each retrieval window bounded. This is a defensive fallback
            // for callers constructing Query objects directly.
            if(v.original.length()>LongQuery.SHORT_CHARS||Arabic.tokens(v.tolerant).size()>LongQuery.SHORT_TOKENS){
                LongQuery.Plan nested=LongQuery.plan(v.original);
                for(String window:nested.windows){
                    Variant piece=new Variant(new Query(window,v.origin,v.referenceEligible&&!nested.segmented));
                    String key=variantKey(piece);Variant previous=distinct.get(key);
                    if(previous==null||(previous.origin==Origin.AI&&piece.origin==Origin.USER))distinct.put(key,piece);
                    if(distinct.size()>=24)break;
                }
                if(distinct.size()>=24)break;
                continue;
            }
            String key=variantKey(v);Variant previous=distinct.get(key);
            if(previous==null||(previous.origin==Origin.AI&&v.origin==Origin.USER))distinct.put(key,v);
            if(distinct.size()>=24)break;
        }
        variants.addAll(distinct.values());
        // Bounded corpus-attested spacing repairs per original formulation. Keep the
        // original wording and distinguish repairs from exact quotations in every result.
        List<Variant> originals=new ArrayList<>(variants);
        // The source preview is replaced by full search once the translation
        // index is ready. A unique literal run is already the entire first card.
        // Avoid scoring thousands of partial word matches before showing it.
        boolean ordered=mode!=Mode.READER&&!longUser&&originals.size()==1
                &&originals.get(0).origin==Origin.USER&&raw.length()<=LongQuery.SHORT_CHARS
                &&Arabic.hasArabic(raw)&&arabicOnly(raw);
        List<String> spoken=ordered?Arabic.tokens(Arabic.tolerant(raw)):Collections.emptyList();
        if(ordered&&spoken.size()<=5){
            String key=OpeningLetters.key(String.join(" ",spoken));
            if(key!=null){
                // A translation can spell out the names as an exact phrase
                // even at the start of a longer group (7:1 vs 2:1).
                // Only suggest whole groups verified in the original Arabic.
                List<Result> openings=new ArrayList<>();
                BitSet hits=wordDocuments(arabic,key);
                TextMatch sound=TextMatch.pronunciation(spoken.size(),spoken.size(),.95,1,1);
                for(int d=hits.nextSetBit(0);d>=0;d=hits.nextSetBit(d+1)){
                    cancelled();
                    Ayah row=docs.get(d).ayah;
                    if(OpeningLetters.position(row,key)<0)continue;
                    openings.add(new Result(row,Strength.RELATED,Collections.singletonList("Opening letters by pronunciation"),
                            sound.score,Collections.singletonList(0),.10,sound));
                }
                if(!openings.isEmpty()){
                    trace.put("opening_letters",openings.size());
                    if(mode==Mode.ARABIC_PREVIEW)trace.put("arabic_preview",1);
                    trace.put("variants",1);
                    trace.put("candidates",hits.cardinality());
                    trace.put("accepted",openings.size());
                    trace.put("rejected",hits.cardinality()-openings.size());
                    int count=Math.min(Math.max(1,limit),openings.size());
                    return new Response(raw,"TEXT",new ArrayList<>(openings.subList(0,count)),originals,trace,started,null,null);
                }
            }
        }
        QuranPassage passage=ordered?passages.find(spoken,word->wordDocuments(arabic,word),false):null;
        if(mode==Mode.ARABIC_PREVIEW&&passage!=null&&!passage.approximate){
            List<Result> parts=new ArrayList<>();
            prependPassage(passage,spoken,new HashSet<>(),parts,trace);
            trace.put("arabic_preview",1);
            trace.put("direct_passage",1);
            trace.put("variants",originals.size());
            trace.put("candidates",parts.size());
            trace.put("accepted",parts.size());
            trace.put("rejected",0);
            int count=Math.min(Math.max(1,limit),parts.size());
            return new Response(raw,"TEXT",new ArrayList<>(parts.subList(0,count)),originals,trace,started,null,passage);
        }
        for(Variant source:originals){
            if(variants.size()>=24)break;
            for(String repaired:spacingForms(source.retrievalText,mode==Mode.READER)){
                Variant candidate=new Variant(new Query(source.original,source.origin,false),repaired);
                if(distinct.putIfAbsent(variantKey(candidate),candidate)==null)variants.add(candidate);
                if(variants.size()>=24)break;
            }
        }
        Map<Integer,Result> best=new HashMap<>();Map<Integer,Double> fused=new HashMap<>();Map<Integer,List<Integer>> votes=new HashMap<>();
        Set<Integer> candidates=new HashSet<>();String intent=variants.isEmpty()?"EMPTY":longUser?"LONG_TEXT":originals.size()>1?"MULTI_QUERY":"TEXT";
        for(int v=0;v<variants.size();v++) {
            Variant variant=variants.get(v);
            // A sampled/compacted passage is a lexical probe, never a user's coordinate.
            // Planning may leave only "2 255" after dropping repetitions or prose. It must
            // not give those extracted numbers an actionable reference label.
            QuranReference coordinate=QuranReference.parse(variant.referenceEligible?variant.retrievalText:null);
            List<Result> lane;
            if(coordinate.isReference()) {
                if(variants.size()==1)intent="COORDINATE";
                Integer d=coordinate.isValid()?coordinates.get(coordinate.canonical):null;
                lane=new ArrayList<>();if(d!=null){candidates.add(d);lane.add(result(d,Strength.STRONG_TEXT,Collections.singletonList("Ayah reference"),1,0));}
            }else lane=retrieve(variant,candidates,trace,mode);
            for(int rank=0;rank<lane.size();rank++) {
                Result r=lane.get(rank);int d=coordinates.get(r.ayah.surah+":"+r.ayah.number);
                Result prev=best.get(d);
                if(prev==null||RESULT_ORDER.compare(r,prev)<0)best.put(d,r);
                fused.merge(d,1.0/(60+rank+1),Double::sum);votes.computeIfAbsent(d,k->new ArrayList<>()).add(v);
            }
        }
        List<Result> results=new ArrayList<>();
        for(Map.Entry<Integer,Result> e:best.entrySet()) {
            Result r=e.getValue();List<String> reasons=new ArrayList<>(r.reasons);
            boolean userMatch=false;for(int v:votes.get(e.getKey()))if(variants.get(v).origin==Origin.USER)userMatch=true;
            if(!userMatch)reasons.add("Matched an AI search formulation, not the original wording");
            if(longUser)reasons.add(votes.get(e.getKey()).size()+"/"+variants.size()+" remembered-text windows matched");
            else if(variants.size()>1)reasons.add(votes.get(e.getKey()).size()+"/"+variants.size()+" retrieval formulations matched; not independent evidence");
            results.add(new Result(r.ayah,r.strength,reasons,r.score+fused.get(e.getKey())*.0001,votes.get(e.getKey()),r.transformationCost,r.match,r.reference,r.meaning,r.evidenceQuery,r.sourceWordCount));
        }
        results.sort(RESULT_ORDER);
        if(mode==Mode.FULL&&!longUser&&intent.equals("TEXT")&&originals.size()==1&&!results.isEmpty())
            suppressIncidentalMatches(results,originals.get(0).original);
        if(!intent.equals("TEXT"))passage=null;
        else if(mode==Mode.FULL && !ordered && !longUser && originals.size()==1
                && originals.get(0).origin==Origin.USER && raw.length()<=LongQuery.SHORT_CHARS
                && !spokenWords.isEmpty() && (results.isEmpty()
                || results.get(0).match.exact < results.get(0).match.total)) {
            spoken=TextMatch.tokens(raw);
            passage=passages.findPronunciation(spoken,spokenWords);
        }
        if(passage!=null)prependPassage(passage,spoken,candidates,results,trace);
        trace.put("variants",variants.size());trace.put("candidates",candidates.size());trace.put("accepted",results.size());
        trace.put("rejected",Math.max(0,candidates.size()-results.size()));
        if(mode==Mode.READER)trace.put("recitation_source_only",1);
        if(mode==Mode.ARABIC_PREVIEW)trace.put("arabic_preview",1);
        if(longUser){trace.put("long_query",1);trace.put("source_windows",sourceWindows);}
        FragmentSearch.Report partial=null;
        if(passage==null&&mode==Mode.FULL&&fragments!=null&&!longUser&&originals.size()==1&&originals.get(0).origin==Origin.USER&&intent.equals("TEXT")&&
            (results.isEmpty()||results.get(0).strength!=Strength.STRONG_TEXT))partial=fragments.search(originals.get(0).original);
        if(partial!=null){trace.put("fragments",partial.fragments.size());trace.put("fragment_matched_words",partial.matchedTokens);trace.put("fragment_query_words",partial.totalTokens);}
        int count=Math.min(Math.max(1,Math.min(6236,limit)),results.size());
        return new Response(raw,intent,new ArrayList<>(results.subList(0,count)),variants,trace,started,partial,passage);
    }

    private static void suppressIncidentalMatches(List<Result> results,String original){
        // Two incidental hits should not surface a short query with
        // several unexplained terms. Complete short Arabic sources
        // remain visible when recited in a longer Arabic quotation.
        boolean arabicInput=arabicOnly(original);
        results.removeIf(r->!r.reference&&r.match.total<=5&&r.match.total-r.match.matched>=2
                &&r.match.weightedCoverage<.38&&!(arabicInput&&r.match.exact==r.sourceWordCount));
        if(results.isEmpty())return;
        TextMatch winner=results.get(0).match;
        if(winner.total>=3&&winner.total<=8&&winner.coverage==1&&winner.band==TextMatch.Band.HIGH){
            // With a complete, high-quality answer, suppress incidental
            // overlaps. Preserve full evidence, separate fragment results,
            // sparse long-memory queries and deliberately broad topic lists.
            results.removeIf(r->!r.reference&&r.match.coverage<1&&r.match.exact<r.sourceWordCount
                    &&(r.match.meaningfulCoverage<.65||r.match.weightedCoverage<.55
                    ||r.match.exact==0&&!r.match.pronunciation&&!r.meaning));
        }
    }

    /** A lower-ranked provider phrase can have a single unique source.
     * Require the whole literal run and keep its original hypothesis label. */
    public Response exactSpeechAyah(String input) {
        if (input == null || input.length() > LongQuery.SHORT_CHARS || !arabicOnly(input)) return null;
        long started = System.nanoTime();
        List<String> words = TextMatch.tokens(input);
        if (words.size() < 3 || String.join("", words).length() < 11) return null;
        RecitationLocation location = recitationLocation(words);
        if (location == null || location.wordsInFirstAyah != words.size()) return null;
        Ayah ayah = location.ayah;
        int doc = coordinates.get(ayah.surah + ":" + ayah.number);
        TextMatch match = TextMatch.compare(words, arabic.tokens.get(doc), Collections.emptyMap(), weights(words, arabic));
        if (!match.phrase || match.exact != words.size()) return null;
        Result hit = new Result(ayah, Strength.RELATED, Arrays.asList("Speech alternative in one source", match.explanation()),
                match.score, Collections.singletonList(0), 0, match);
        return new Response(input, "TEXT", Collections.singletonList(hit),
                Collections.singletonList(new Variant(new Query(input, Origin.USER, false))),
                Collections.singletonMap("speech_alternative", 1), started, null, null);
    }

    /**
     * Some Arabic dictation services render the interrogative hamza and
     * negation separately ("أ لم" or "هل لم"). A search suggestion requires
     * the printed hamza, the same negative and the entire rest of one ayah.
     * Never use this to drive the reader, an exact match or a quotation.
     */
    public Response spokenQuestion(String input) {
        if (input == null || input.length() > LongQuery.SHORT_CHARS || !arabicOnly(input)) return null;
        long started = System.nanoTime();
        List<String> words = Arabic.tokens(Arabic.tolerant(input));
        if (words.size() < 5 || words.size() > 24 || !"لم".equals(words.get(1))
                || !("هل".equals(words.get(0)) || "ا".equals(words.get(0)))) return null;
        BitSet candidates = wordDocuments(arabic, "الم");
        int found = -1;
        for (int d = candidates.nextSetBit(0); d >= 0; d = candidates.nextSetBit(d + 1)) {
            cancelled();
            Ayah row = docs.get(d).ayah;
            List<String> source = arabic.tokens.get(d);
            int start = source.size() - (words.size() - 1);
            if (start != 0 && !(start == 4 && row.number == 1 && row.surah != 1 && row.surah != 9
                    && String.join(" ", source.subList(0, 4)).equals("بسم الله الرحمن الرحيم"))) continue;
            // Tolerant alif alone would also match disconnected letters الٓمٓ.
            if (!source.get(start).equals("الم")) continue;
            List<String> printedWords = Arabic.tokens(row.arabic);
            if (printedWords.size() != source.size() || !printedWords.get(start).equals("ألم")) continue;
            int matched = 0, letters = 0;
            String[] expanded = alifSpellings.get(d);
            for (int i = 2; i < words.size(); i++) {
                int at = start + i - 1;
                String spoken = words.get(i), printed = source.get(at);
                if (spoken.equals(printed) || expanded != null && spoken.equals(expanded[at])) {
                    matched++;
                    letters += printed.length();
                } else if (!(i == 2 && spoken.equals("تري") && printed.equals("تر"))) {
                    matched = 0;
                    break;
                }
            }
            if (matched < 3 || letters < 9) continue;
            if (found >= 0) return null;
            found = d;
        }
        if (found < 0) return null;
        TextMatch match = TextMatch.pronunciation(words.size(), words.size(), .90, 1, 1);
        Result hit = new Result(docs.get(found).ayah, Strength.RELATED,
                Collections.singletonList("Possible spoken question · Check the Arabic wording"),
                match.score, Collections.singletonList(0), .10, match);
        return new Response(input, "TEXT", Collections.singletonList(hit),
                Collections.singletonList(new Variant(new Query(input, Origin.USER, false))),
                Collections.singletonMap("spoken_question", 1), started, null, null);
    }

    /** Cheap rescue for lower-ranked speech alternatives. No fuzzy or translation scans. */
    public Response exactSpeechPassage(String input) {
        if(input==null||input.length()>LongQuery.SHORT_CHARS||!arabicOnly(input))return null;
        return quickPassage(input, true);
    }

    /** A provisional search card while broader multilingual scoring continues.
     * Only the primary input may use a clearly labelled pronunciation match. */
    public Response previewPassage(String input) {
        if(input==null||input.length()<5||input.length()>LongQuery.SHORT_CHARS
                ||(input.indexOf(' ')<0&&input.length()<18)||input.codePoints().anyMatch(Character::isDigit))return null;
        return quickPassage(input, false);
    }

    private Response quickPassage(String input, boolean alternative) {
        long started=System.nanoTime();
        boolean arabicText=alternative||arabicOnly(input);
        List<String> words=arabicText?Arabic.tokens(Arabic.tolerant(input)):TextMatch.tokens(input);
        QuranPassage span=arabicText?passages.find(words,word->wordDocuments(arabic,word),true)
                :passages.findPronunciation(words,spokenWords);
        if(span==null||arabicText&&span.approximate)return null;
        List<Result> results=new ArrayList<>();
        Map<String,Integer> trace=new LinkedHashMap<>();
        prependPassage(span,words,new HashSet<>(),results,trace);
        trace.put("candidates",results.size());
        trace.put(alternative?"speech_alternative":"passage_preview",1);
        return new Response(input,"TEXT",results,Collections.singletonList(new Variant(new Query(input,Origin.USER,false))),
                trace,started,null,span);
    }

    private void prependPassage(QuranPassage span,List<String> spoken,Set<Integer> candidates,
                                List<Result> results,Map<String,Integer> trace){
        results.removeIf(result->span.contains(result.ayah));
        trace.put("passage_ayahs",span.last-span.first+1);
        int edits=span.spacingChanges+span.wordChanges;
        if(span.pronunciation)trace.put("passage_pronunciation",1);
        trace.put("passage_edits",edits);
        if(span.spacingRepaired)trace.put("passage_spacing",span.spacingChanges);
        List<String> reasons=Collections.singletonList((span.pronunciation?"Pronunciation across consecutive ayahs · ":
            span.spacingRepaired && span.wordChanges>0?"Possible passage, spacing and spelling differ · ":
            span.spacingRepaired?"Word spacing repaired · ":
            span.wordChanges==2?"Possible passage, two spellings differ · ":
            span.approximate?"Possible passage, one word differs · ":
            "Ordered Arabic passage · ")+span.reference());
        // Each result describes the same full alignment. Its highlight belongs only to that ayah.
        TextMatch match=span.match(passages,spoken);
        List<Result> ordered=new ArrayList<>();
        for(int d=span.firstDoc;d<=span.lastDoc;d++){
            candidates.add(d);
            ordered.add(new Result(docs.get(d).ayah,span.approximate?Strength.RELATED:Strength.STRONG_TEXT,
                reasons,match.score,Collections.singletonList(0),edits,match,false,false,
                span.evidence(passages,d),arabic.tokens.get(d).size(),span));
        }
        results.addAll(0,ordered);
    }
    private static String variantKey(Variant variant){
        // A complete explicit formulation and an extracted text window can normalize to
        // the same words while having different reference intent and provenance.
        return (variant.referenceEligible?"reference:":"text:")+variant.tolerant;
    }
    private List<Result> retrieve(Variant variant,Set<Integer> allCandidates,Map<String,Integer> trace,Mode mode) {
        boolean sourceOnly=mode!=Mode.FULL;
        if(variant.spacingRepaired&&arabicOnly(variant.original))return retrieveArabicSpacing(variant,allCandidates,trace,mode==Mode.READER);
        List<String> originalHints=TextMatch.tokens(variant.retrievalText);
        List<String> hints=sourceOnly?originalHints:MeaningSearch.requestTokens(originalHints);
        boolean searchRequest=!hints.equals(originalHints);
        boolean urdu = !sourceOnly && MeaningSearch.urduContext(hints);
        // Explicit instructions may also be quoted from a source. Preserve a complete literal
        // witness independently; only the additional request formulation omits scaffold words.
        // Intersecting literal postings avoids reviving thousands of filler-only candidates.
        List<Result> originalMatches=searchRequest?retrieveRequestLiteral(variant,originalHints,allCandidates,trace):Collections.emptyList();
        if(searchRequest)trace.merge("search_request",1,Integer::sum);
        if(hints.isEmpty())return originalMatches;
        String retrievalText=searchRequest?String.join(" ",hints):variant.retrievalText;
        List<String> terms=searchRequest?Arabic.tokens(Arabic.tolerant(retrievalText)):Arabic.tokens(variant.tolerant);
        List<String> focusedHints=sourceOnly?hints:MeaningSearch.focusTokens(hints);
        List<String> protectedJoined=new ArrayList<>();
        for(String term:new LinkedHashSet<>(TextMatch.tokens(variant.original)))
            if(WordSpacing.hasJoinedNegative(term,arabic.terms::containsKey,SearchEngine::cancelled))protectedJoined.add(term);
        Pronunciation.Matcher pronunciation=sourceOnly?null:new Pronunciation.Matcher(retrievalText);
        List<String> sounds=sourceOnly?Collections.emptyList():Pronunciation.keys(pronunciation.query);
        // For a recognized standalone topic, an unrelated near-spelling can
        // flood the first page (e.g. इंसाफ matching इंसान, or sood matching food).
        // Keep source literals and the closed vocabulary when it has actual postings.
        boolean knownTopic=!sourceOnly && (hints.size()==1||searchRequest) && hints.stream().allMatch(term->
                !Arabic.hasArabic(term) && !TextMatch.negative(term)
                && MeaningSearch.alternatives(term).stream().anyMatch(gloss.terms::containsKey));
        // Never award complete pronunciation coverage after silently dropping
        // the Arabic part of a mixed phrase. Match those words in place below.
        SpokenPhrase spoken=sourceOnly||spokenWords.isEmpty()||knownTopic||variant.spacingRepaired
                ||!protectedJoined.isEmpty()?null:SpokenPhrase.plan(hints);
        boolean pronunciationEligible=!sourceOnly&&!knownTopic&&!Arabic.hasArabic(retrievalText)&&!hints.stream().anyMatch(term->TextMatch.negative(term)&&!Pronunciation.isNegation(term))&&!sounds.isEmpty()
            &&sounds.size()>=Math.min(2,hints.size())&&sounds.size()>=hints.size()*.6;
        boolean mixedScript=!sourceOnly&&mixedScripts(hints);
        if(variant.safe.codePointCount(0,variant.safe.length())<2)return Collections.emptyList();
        Map<Integer,Double> lexical=arabic.rank(terms),meanings=sourceOnly?Collections.emptyMap():gloss.rank(hints),
            phonetic=pronunciationEligible?sound.rank(sounds):Collections.emptyMap();
        Map<String,List<String>> arRepairs=new HashMap<>(),glossRepairs=new HashMap<>(),soundRepairs=new HashMap<>();
        Set<Integer> pool=new TreeSet<>(lexical.keySet());pool.addAll(meanings.keySet());pool.addAll(phonetic.keySet());
        for(String term:new LinkedHashSet<>(terms))if(Arabic.hasArabic(term)){
            List<String> alternatives=mergeAlternatives(arabicWordForms(term,terms.size()>1),repairs(term,terms.size()>=2));
            if(!sourceOnly)alternatives=mergeAlternatives(alternatives,heldKeyRepairs(term,arabic));
            arRepairs.put(term,alternatives);for(String w:alternatives)for(Posting p:arabic.terms.get(w))pool.add(p.doc);
        }
        Map<String,List<String>> shortTranspositions=shortArabicTranspositions(terms);
        for(List<String> alternatives:shortTranspositions.values())for(String word:alternatives)
            for(Posting posting:arabic.terms.get(word))pool.add(posting.doc);
        if(!sourceOnly)for(String term:new LinkedHashSet<>(hints)){
            List<String> alternatives=knownTopic?MeaningSearch.alternatives(term):mergeAlternatives(
                // Arabic source tokens keep their own occurrence accounting. Translating an
                // Arabic token into another field would let one source occurrence satisfy a
                // repeated quotation via its own gloss (الصبر الصبر patience).
                Arabic.hasArabic(term) && !urdu ? Collections.emptyList() : MeaningSearch.alternatives(term),
                mergeAlternatives(wordFormAlternatives(term,glossVocabulary,hints.size()>1),glossRepairs(term)));
            if(!knownTopic)alternatives=mergeAlternatives(alternatives,heldKeyRepairs(term,gloss));
            glossRepairs.put(term,alternatives);for(String w:alternatives){List<Posting> postings=gloss.terms.get(w);if(postings!=null)for(Posting p:postings)pool.add(p.doc);}
        }
        if(pronunciationEligible&&sounds.size()>=3)for(String term:new LinkedHashSet<>(sounds)){List<String> alternatives=spellingAlternatives(term,soundVocabulary,soundByLength,3,soundRepairCache);soundRepairs.put(term,alternatives);for(String word:alternatives)for(Posting p:sound.terms.get(word))pool.add(p.doc);}
        if (spoken != null) {
            int previous = pool.size();
            spokenIndex.expand(spoken, pool);
            trace.merge("aligned_sound_candidates", pool.size() - previous, Integer::sum);
        }
        allCandidates.addAll(pool);trace.merge("arabic_bm25",lexical.size(),Integer::sum);trace.merge("gloss_bm25",meanings.size(),Integer::sum);trace.merge("phonetic",phonetic.size(),Integer::sum);
        Map<String,Double> weights=weights(terms,arabic),hintWeights=sourceOnly?Collections.emptyMap():weights(hints,gloss),mixedWeights=new HashMap<>();
        Map<String,List<String>> mixedRepairs=new HashMap<>();
        if(mixedScript)for(String term:hints){
            mixedWeights.put(term,Math.min(weights.getOrDefault(term,1.),hintWeights.getOrDefault(term,1.)));
            mixedRepairs.put(term,mergeAlternatives(arRepairs.getOrDefault(term,Collections.emptyList()),glossRepairs.getOrDefault(term,Collections.emptyList())));
        }
        Map<String,List<String>> retrievalRepairs=arRepairs;
        if(!shortTranspositions.isEmpty()){
            retrievalRepairs=new HashMap<>(arRepairs);
            for(Map.Entry<String,List<String>> entry:shortTranspositions.entrySet())
                retrievalRepairs.put(entry.getKey(),mergeAlternatives(arRepairs.getOrDefault(entry.getKey(),Collections.emptyList()),entry.getValue()));
        }
        BitSet arabicEvidence=candidateCoverage(arabic,terms,retrievalRepairs,mixedScript);
        BitSet meaningEvidence=sourceOnly?new BitSet():candidateCoverage(gloss,hints,glossRepairs,mixedScript);
        // A posting proves whether a field can supply any literal or repaired token. Avoid
        // rebuilding positions for an unrelated full field on every live-search candidate.
        // The literal anchor is already in the posting pool even when all other
        // words are missing from the dictionary. No vocabulary scan is required.
        boolean contextAllowed=!sourceOnly&&!knownTopic&&!mixedScript&&!variant.spacingRepaired&&protectedJoined.isEmpty();
        BitSet arabicContext=contextAllowed?contextCandidates(arabic,terms):new BitSet();
        BitSet glossContext=contextAllowed?contextCandidates(gloss,hints):new BitSet();
        boolean joinedAllowed=contextAllowed&&!searchRequest;
        Map<Integer,TextMatch> joinedArabic=joinedAllowed&&arabicOnly(retrievalText)
                ?joinedSpelling(arabic,terms):Collections.emptyMap();
        Map<Integer,TextMatch> joinedGloss=joinedAllowed?joinedSpelling(gloss,hints):Collections.emptyMap();
        boolean previewPassage=mode==Mode.ARABIC_PREVIEW&&!variant.spacingRepaired&&protectedJoined.isEmpty();
        ArabicPassage passage=joinedAllowed||previewPassage?ArabicPassage.plan(terms):null;
        BitSet anchors=passage==null?new BitSet():passageCandidates(passage,terms);
        for(int d=anchors.nextSetBit(0);d>=0;d=anchors.nextSetBit(d+1))
            if(pool.add(d))allCandidates.add(d);
        pool.addAll(joinedArabic.keySet()); pool.addAll(joinedGloss.keySet());
        allCandidates.addAll(joinedArabic.keySet()); allCandidates.addAll(joinedGloss.keySet());
        boolean completeWords=!sourceOnly&&!variant.spacingRepaired&&!knownTopic&&!searchRequest
                &&protectedJoined.isEmpty()&&hints.size()>=2&&hints.size()<=8;
        HindiRun hindiRun = completeWords && hints.size() >= 4 ? HindiRun.plan(hints) : null;
        boolean partialPair = completeWords && !mixedScript && hints.size() >= 3
                && new HashSet<>(hints).size() == hints.size()
                && hints.get(hints.size()-1).length() >= 3
                && hints.stream().noneMatch(t -> t.length() > 32 || VoiceTranscript.preserveBoundaryWord(t)
                        || WordSpacing.possibleJoinedNegative(t) || t.codePoints().anyMatch(Character::isDigit));
        boolean partialArabic = partialPair && terms.size() == hints.size() && arabicOnly(retrievalText);
        String arPrefix=completeWords&&arabicOnly(retrievalText)?incomplete(terms,arabic):null;
        String glossPrefix=completeWords?incomplete(hints,gloss):null;
        TextMatch noArabic=TextMatch.compare(terms,Collections.emptyList(),Collections.emptyMap(),weights);
        TextMatch noMeaning=TextMatch.compare(hints,Collections.emptyList(),Collections.emptyMap(),hintWeights);
        List<Result> out=new ArrayList<>();
        for(int d:pool){cancelled();
            if(!protectedJoined.isEmpty()&&!arabic.tokens.get(d).containsAll(protectedJoined)){
                // A joined negative is not an ordinary misspelling of a positive verb. Its
                // ORIGINAL formulation must have a complete contiguous source witness before
                // any Arabic, translation or pronunciation fallback may accept this candidate.
                WordSpacing.Evidence evidence=WordSpacing.find(variant.original,arabic.tokens.get(d),arabic.terms::containsKey,SearchEngine::cancelled);
                if(evidence!=null)out.add(spacingResult(d,evidence));
                continue;
            }
            Map<String,List<String>> attestedRepairs=adjacentArabicTranspositions(terms,arabic.tokens.get(d),arRepairs,shortTranspositions);
            TextMatch ar=arabicEvidence.get(d)?TextMatch.compare(terms,arabic.tokens.get(d),attestedRepairs,weights):noArabic;
            TextMatch hint=meaningEvidence.get(d)?gloss.compare(d,hints,glossRepairs,hintWeights):noMeaning;
            if(arabicContext.get(d)&&ar.coverage<1)ar=repairInContext(arabic,d,terms,weights,ar);
            if(glossContext.get(d)&&hint.coverage<1)hint=repairInContext(gloss,d,hints,hintWeights,hint);
            if(arPrefix!=null&&ar.coverage<1&&lexical.containsKey(d))
                ar=preferCompleteRepair(ar,completeWord(arabic,d,terms,weights,arPrefix));
            if(glossPrefix!=null&&hint.coverage<1&&meanings.containsKey(d))
                hint=preferCompleteRepair(hint,completeWord(gloss,d,hints,hintWeights,glossPrefix));
            if (partialArabic && ar.coverage < 1 && lexical.containsKey(d))
                ar = preferCompleteRepair(ar, editedPrefix(arabic, d, terms, weights));
            if (partialPair && hint.coverage < 1 && meanings.containsKey(d))
                hint = preferCompleteRepair(hint, editedPrefix(gloss, d, hints, hintWeights));
            ar=preferCompleteRepair(ar,joinedArabic.get(d));
            if(completeWords&&hint.accepted&&hint.coverage==1&&hint.exact<hint.total&&hint.proximity<.5)
                hint=preferCompleteRepair(hint,compactTranslation(d,hints,glossRepairs,hintWeights));
            hint=preferCompleteRepair(hint,joinedGloss.get(d));
            if (hindiRun != null && hint.accepted && !hint.phrase && hint.exact < hint.total)
                hint = preferCompleteRepair(hint, hindiRun.match(gloss, d));
            // A speech service can move a space into an adjacent word. The
            // fuzzy token pass may then cover every term but wrongly prefer
            // scattered spellings. Check the untouched letters against the
            // contiguous source before treating those as spelling edits.
            if (anchors.get(d) && terms.size() >= 2 && ar.accepted && ar.coverage == 1
                    && !ar.spacingRepaired && ar.exact < ar.total && !ar.phrase) {
                WordSpacing.Evidence proof = WordSpacing.find(variant.original, arabic.tokens.get(d),
                        arabic.terms::containsKey, SearchEngine::cancelled);
                if (proof != null && proof.tokens.size() >= 3) {
                    out.add(spacingResult(d, proof));
                    continue;
                }
            }
            if(anchors.get(d)&&(!ar.accepted||ar.coverage<1))
                ar=preferCompleteRepair(ar,passage.search(arabic.tokens.get(d),alifSpellings.get(d),SearchEngine::cancelled));
            TextMatch focused=focusedHints.equals(hints)||!meaningEvidence.get(d)?hint:gloss.compare(d,focusedHints,glossRepairs,hintWeights);
            TextMatch phone=pronunciationEligible?pronunciation.compare(pronunciationForms.get(d)):null;
            if(spoken!=null){
                TextMatch joined=spoken.match(arabic.tokens.get(d),alifSpellings.get(d),spokenWords.get(d));
                if(joined!=null&&(phone==null||!phone.accepted||TextMatch.compareRank(joined,phone)<0))phone=joined;
            }
            boolean exact=!variant.spacingRepaired&&Arabic.hasArabic(variant.original)&&phrase(safe.get(d),variant.safe);
            TextMatch chosen=ar;String reason="Arabic text overlap";double penalty=0;boolean meaning=false;
            if(!sourceOnly&&(!ar.accepted||hint.accepted&&TextMatch.compareRank(hint,ar)<0)){
                chosen=hint;reason="Translation / source word meaning";penalty=.005;
                meaning=hint.derived||MeaningSearch.usesConceptBridge(hints,gloss.tokens.get(d));
                if(hint.derived)reason="Generated Hindi transliteration / translation retrieval; check the original source";
            }
            if(focused!=hint&&focused.accepted&&(!chosen.accepted||focused.band.ordinal()<chosen.band.ordinal())){
                chosen=focused;reason="Remembered meaning / translation concepts";penalty=.02;meaning=true;
            }
            if(mixedScript&&ar.matched>0&&hint.matched>0){
                TextMatch mixed=TextMatch.compareFields(hints,arabic.tokens.get(d),gloss.tokens.get(d),mixedRepairs,mixedWeights,
                    gloss.fieldStarts.get(d),gloss.generatedTokens.get(d));
                if(mixed.accepted&&(!chosen.accepted||TextMatch.compareRank(mixed,chosen)<0)){
                    chosen=mixed;reason="Words matched across Arabic and translation fields";penalty=.025;meaning=true;
                }
            }
            if(phone!=null&&phone.accepted&&(!chosen.accepted||TextMatch.compareRank(phone,chosen)<0)){
                chosen=phone;reason="Pronunciation / transliteration similarity; check the Arabic source";penalty=.08;meaning=false;
            }
            if(!chosen.accepted)continue;
            if(chosen==ar&&ar.pronunciation){
                reason="Similar Arabic sounds in one source passage";
                penalty+=.08;
            }
            if(chosen.spacingRepaired){
                reason+=" · Word spacing repaired with a spelling variation";
                penalty+=.08;
            }
            // Splitting a compound must not turn an unrelated two-word query into a partial
            // result (for example "blockchain spaceship" -> "block chain spaceship").
            if(variant.spacingRepaired&&chosen.coverage<1)continue;
            if(variant.spacingRepaired&&chosen.pronunciation){
                // A dictionary split followed by a sound repair is weaker
                // than a continuous reading of the original unsplit words.
                chosen=TextMatch.pronunciation(chosen.matched,chosen.total,chosen.weightedCoverage*.92,
                        chosen.continuity,chosen.proximity);
            }
            if(variant.spacingRepaired){chosen=chosen.withSpacingRepair();reason+=" · Word spacing repaired; check the original wording";penalty+=.05;}
            if(searchRequest){
                chosen=chosen.withoutPhrase();meaning=true;exact=false;penalty+=.03;
                reason+=" · Search request words omitted; original query retained";
            }
            List<String> reasons=Arrays.asList(reason,chosen.explanation(), "Match level is text similarity, not authenticity");
            out.add(new Result(docs.get(d).ayah,exact?Strength.STRONG_TEXT:Strength.RELATED,reasons,chosen.score-penalty,Collections.emptyList(),penalty,chosen,false,meaning,"",arabic.tokens.get(d).size()));
        }
        if(!originalMatches.isEmpty()){
            Map<String,Result> complete=new LinkedHashMap<>();for(Result result:out)complete.put(result.ayah.id,result);
            // Complete original wording owns its source's evidence label even if dropping
            // words would make the shorter alternative look closer together.
            for(Result result:originalMatches)complete.put(result.ayah.id,result);
            out=new ArrayList<>(complete.values());
        }
        out.sort(RESULT_ORDER);return out;
    }

    /** Complete original source words stay a literal lane beside explicit request reduction. */
    private List<Result> retrieveRequestLiteral(Variant variant,List<String> hints,Set<Integer> allCandidates,Map<String,Integer> trace){
        List<String> terms=Arabic.tokens(variant.tolerant);
        BitSet sourceDocs=literalCandidates(arabic,terms),translationDocs=literalCandidates(gloss,hints);
        BitSet pool=(BitSet)sourceDocs.clone();pool.or(translationDocs);
        Map<String,Double> sourceWeights=weights(terms,arabic),translationWeights=weights(hints,gloss);
        List<Result> out=new ArrayList<>();
        for(int d=pool.nextSetBit(0);d>=0;d=pool.nextSetBit(d+1)){
            cancelled();allCandidates.add(d);
            TextMatch source=sourceDocs.get(d)?TextMatch.compare(terms,arabic.tokens.get(d),Collections.emptyMap(),sourceWeights):null;
            TextMatch translated=translationDocs.get(d)?gloss.compare(d,hints,Collections.emptyMap(),translationWeights):null;
            // A generated spelling can locate a source but cannot make the original request
            // into a complete literal quotation, even if all indexed spellings happen to match.
            if(translated!=null&&translated.exact<translated.total)translated=null;
            TextMatch chosen=source;String reason="Original Arabic source words";double penalty=0;
            if(source==null||translated!=null&&TextMatch.compareRank(translated,source)<0){chosen=translated;reason="Original translation source words";penalty=.005;}
            if(chosen==null||!chosen.accepted||chosen.coverage<1)continue;
            boolean exact=!variant.spacingRepaired&&Arabic.hasArabic(variant.original)&&phrase(safe.get(d),variant.safe);
            if(variant.spacingRepaired){chosen=chosen.withSpacingRepair();penalty+=.05;reason+=" · Word spacing repaired; check the original wording";}
            out.add(new Result(docs.get(d).ayah,exact?Strength.STRONG_TEXT:Strength.RELATED,
                Arrays.asList(reason,chosen.explanation(),"Match level is text similarity, not authenticity"),
                chosen.score-penalty,Collections.emptyList(),penalty,chosen,false,false,"",arabic.tokens.get(d).size()));
        }
        trace.merge("request_literal",out.size(),Integer::sum);out.sort(RESULT_ORDER);return out;
    }

    /** Exact token intersections, including repetition counts, are an inexpensive literal proof. */
    private static BitSet literalCandidates(Index index,List<String> query){
        if(query.isEmpty())return new BitSet();
        Map<String,Integer> counts=new HashMap<>();for(String token:query)counts.merge(token,1,Integer::sum);
        List<String> ordered=new ArrayList<>(counts.keySet());
        for(String token:ordered)if(!index.terms.containsKey(token))return new BitSet();
        ordered.sort(Comparator.comparingInt(token->index.terms.get(token).size()));
        BitSet result=null;
        for(String token:ordered){
            cancelled();BitSet next=new BitSet();int required=counts.get(token);
            for(Posting posting:index.terms.get(token))if(posting.tf>=required)next.set(posting.doc);
            if(result==null)result=next;else result.and(next);
            if(result.isEmpty())break;
        }
        return result==null?new BitSet():result;
    }

    /** Recall may use a segmented vocabulary path; acceptance requires the untouched compact input. */
    private BitSet passageCandidates(ArabicPassage passage,List<String> terms){
        BitSet candidates=new BitSet();
        boolean unknown=false;
        for(String term:terms){
            if(term.length()>=2)candidates.or(wordDocuments(arabic,term));
            if(!indexed(arabic,term))unknown=true;
        }
        // A recognizer may join every word, including the damaged one. Recover
        // intact internal words without scanning every ayah or translation.
        if(unknown)for(String word:passage.seeds(w->indexed(arabic,w),SearchEngine::cancelled)){
            BitSet postings=wordDocuments(arabic,word);
            if(postings.cardinality()<=256)candidates.or(postings);
        }
        return candidates;
    }

    private List<Result> retrieveArabicSpacing(Variant variant,Set<Integer> allCandidates,Map<String,Integer> trace,boolean reader){
        List<String> terms=TextMatch.tokens(variant.retrievalText);
        // A complete split requires every word. Intersect postings before inspecting
        // the original characters, especially for common words like الله.
        BitSet pool=wordDocuments(arabic,terms.get(0));
        for(int i=1;i<terms.size()&&!pool.isEmpty();i++)pool.and(wordDocuments(arabic,terms.get(i)));
        trace.merge("spacing_candidates",pool.cardinality(),Integer::sum);
        List<String> original=TextMatch.tokens(variant.original);
        ArabicPassage passage=reader?null:ArabicPassage.plan(original);
        if(passage!=null&&terms.stream().noneMatch(TextMatch::negative))
            for(String term:original)if(WordSpacing.hasJoinedNegative(term,arabic.terms::containsKey,SearchEngine::cancelled)){
                passage=null;break;
            }
        List<Result> out=new ArrayList<>();
        int verified=0;
        for(int d=pool.nextSetBit(0);d>=0;d=pool.nextSetBit(d+1)){cancelled();allCandidates.add(d);
            WordSpacing.Evidence evidence=WordSpacing.find(variant.original,arabic.tokens.get(d),arabic.terms::containsKey,SearchEngine::cancelled);
            if(evidence!=null){out.add(spacingResult(d,evidence));verified++;}
            else if(passage!=null){
                TextMatch hit=passage.reordered(terms,arabic.tokens.get(d),alifSpellings.get(d),SearchEngine::cancelled);
                if(hit!=null)out.add(new Result(docs.get(d).ayah,Strength.RELATED,
                    Arrays.asList("Word spacing repaired · Reordered source words",hit.explanation()),
                    hit.score-.08,Collections.emptyList(),.08,hit,false,false,"",arabic.tokens.get(d).size()));
            }
        }
        trace.merge("spacing_verified",verified,Integer::sum);out.sort(RESULT_ORDER);return out;
    }

    private Result spacingResult(int document,WordSpacing.Evidence evidence){
        List<String> source=arabic.tokens.get(document).subList(evidence.start,evidence.end);
        TextMatch match=TextMatch.compare(evidence.tokens,source,Collections.emptyMap(),weights(evidence.tokens,arabic)).withVerifiedSpacingRepair();
        List<String> reasons=Arrays.asList("Arabic source span · Word spacing repaired; characters match one contiguous passage",
            match.explanation(),"Match level is text similarity, not authenticity");
        return new Result(docs.get(document).ayah,Strength.RELATED,reasons,match.score-.05,
            Collections.emptyList(),.05,match,false,false,evidence.query,arabic.tokens.get(document).size());
    }

    private static boolean arabicOnly(String input){
        String normalized=TextMatch.normalize(input);
        return Arabic.hasArabic(normalized)&&normalized.codePoints().allMatch(cp->cp==' '
            ||Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC
            ||Character.getType(cp)==Character.NON_SPACING_MARK);
    }
    /**
     * Cheap upper bound from postings, not a relevance cutoff: an ordinary multiword TextMatch
     * needs at least two query occurrences. Repeats count as possible multiple occurrences here
     * (the source matcher enforces the real count). Mixed fields and protected negative families
     * keep the one-token path because their second witness can come from another field or from
     * TextMatch's closed conjunction family. No accepted distant/reordered match is truncated.
     */
    private BitSet candidateCoverage(Index index,List<String> terms,Map<String,List<String>> repairs,boolean mixed){
        BitSet any=new BitSet(docs.size()),multiple=new BitSet(docs.size()),termDocs=new BitSet(docs.size()),overlap=new BitSet(docs.size());
        Map<String,Integer> counts=new LinkedHashMap<>();for(String term:terms)counts.merge(term,1,Integer::sum);
        boolean single=mixed||terms.size()<2||terms.stream().anyMatch(TextMatch::negative);
        for(Map.Entry<String,Integer> entry:counts.entrySet()){
            cancelled();termDocs.clear();addPostings(termDocs,index,entry.getKey());
            for(String alternative:repairs.getOrDefault(entry.getKey(),Collections.emptyList()))addPostings(termDocs,index,alternative);
            if(!single){
                if(entry.getValue()>1)multiple.or(termDocs);
                else{overlap.clear();overlap.or(termDocs);overlap.and(any);multiple.or(overlap);}
            }
            any.or(termDocs);
        }
        return single?any:multiple;
    }
    private static void addPostings(BitSet documents,Index index,String term){
        List<Posting> postings=index.terms.get(term);
        if(postings!=null)for(Posting posting:postings)documents.set(posting.doc);
    }
    private Map<String,Double> weights(List<String> query,Index index){Map<String,Double> weights=new HashMap<>();for(String term:query){List<Posting> posting=index.terms.get(term);weights.put(term,Math.max(.25,Math.log(1.+docs.size()/(1.+(posting==null?0:posting.size())))));}return weights;}
    private static boolean mixedScripts(List<String> terms){
        boolean arabic=false,other=false;
        for(String term:terms)for(int cp:term.codePoints().toArray())if(Character.isLetter(cp)){
            if(Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC)arabic=true;else other=true;
        }
        return arabic&&other;
    }
    /**
     * Three-letter transpositions share no trigram (يمو / يوم). Only an unknown, unrepeated
     * Arabic token gets this tiny vocabulary lookup; known short words and negatives retain
     * their literal meanings. Candidate recall here is followed by per-source adjacency proof.
     */
    private Map<String,List<String>> shortArabicTranspositions(List<String> terms){
        if(terms.size()<2)return Collections.emptyMap();
        Map<String,Integer> counts=new HashMap<>();for(String term:terms)counts.merge(term,1,Integer::sum);
        Map<String,List<String>> found=new HashMap<>();
        for(int i=0;i<terms.size();i++){
            cancelled();String term=terms.get(i);
            if(term.length()!=3||counts.get(term)!=1||arabic.terms.containsKey(term)||TextMatch.negative(term)
                    ||!term.codePoints().allMatch(cp->Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC))continue;
            if(!(i>0&&strongArabicNeighbor(terms.get(i-1)))&&!(i+1<terms.size()&&strongArabicNeighbor(terms.get(i+1))))continue;
            List<String> alternatives=new ArrayList<>();
            for(int at=0;at<2;at++){
                char[] letters=term.toCharArray();char previous=letters[at];letters[at]=letters[at+1];letters[at+1]=previous;
                String swapped=new String(letters);
                if(!swapped.equals(term)&&!TextMatch.negative(swapped)&&arabic.terms.containsKey(swapped)&&!alternatives.contains(swapped))alternatives.add(swapped);
            }
            if(!alternatives.isEmpty())found.put(term,alternatives);
        }
        return found;
    }
    private boolean strongArabicNeighbor(String token){
        return token.length()>=4&&!TextMatch.negative(token)&&arabic.terms.containsKey(token)
            &&token.codePoints().allMatch(cp->Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC);
    }
    /** The exact neighboring word must touch the repaired source word in the spoken order. */
    private Map<String,List<String>> adjacentArabicTranspositions(List<String> query,List<String> source,
            Map<String,List<String>> ordinary,Map<String,List<String>> transpositions){
        if(transpositions.isEmpty())return ordinary;
        Map<String,List<String>> result=ordinary;
        for(int q=0;q<query.size();q++){
            String term=query.get(q);List<String> alternatives=transpositions.get(term);if(alternatives==null)continue;
            List<String> attested=new ArrayList<>();
            for(int at=0;at<source.size();at++){
                if((at&127)==0)cancelled();String candidate=source.get(at);if(!alternatives.contains(candidate))continue;
                boolean left=q>0&&at>0&&strongArabicNeighbor(query.get(q-1))&&query.get(q-1).equals(source.get(at-1));
                boolean right=q+1<query.size()&&at+1<source.size()&&strongArabicNeighbor(query.get(q+1))&&query.get(q+1).equals(source.get(at+1));
                if((left||right)&&!attested.contains(candidate))attested.add(candidate);
            }
            if(!attested.isEmpty()){
                if(result==ordinary)result=new HashMap<>(ordinary);
                result.put(term,mergeAlternatives(ordinary.getOrDefault(term,Collections.emptyList()),attested));
            }
        }
        return result;
    }
    private List<String> arabicWordForms(String term,boolean context){
        if(term.length()<3||term.length()>128||TextMatch.negative(term))return Collections.emptyList();
        String key=(context?"context:":"single:")+term;List<String> cached=wordFormCache.get(key);if(cached!=null)return cached;
        LinkedHashSet<String> found=new LinkedHashSet<>();
        for(String form:Arabic.lightForms(term)){
            found.addAll(arabicForms.getOrDefault(form,Collections.emptyList()));
            // The spelling lane is applied to attested light forms, never guessed roots.
            // Context is required for ordinary/Uthmani spelling gaps such as صلاة / صلوة.
            if(context&&form.length()>=4)for(String near:spellingAlternatives(form,formTrigrams,formsByLength,4,formRepairCache))
                found.addAll(arabicForms.getOrDefault(near,Collections.emptyList()));
        }
        found.remove(term);found.removeIf(TextMatch::negative);
        List<String> ordered=new ArrayList<>(found);ordered.sort(Comparator.comparingInt((String value)->Math.abs(value.length()-term.length())).thenComparing(value->value));
        List<String> result=Collections.unmodifiableList(new ArrayList<>(ordered.subList(0,Math.min(64,ordered.size()))));
        wordFormCache.put(key,result);return result;
    }
    private boolean knownWord(String word){return arabic.terms.containsKey(word)||gloss.terms.containsKey(word);}
    private List<String> spacingForms(String input,boolean reader){
        if(input.length()>512||QuranReference.parse(input).isReference())return Collections.emptyList();
        List<String> terms=TextMatch.tokens(input);
        if(terms.isEmpty()||terms.size()>16)return Collections.emptyList();
        LinkedHashSet<String> forms=new LinkedHashSet<>(WordSpacing.forms(input,
            word->arabic.terms.containsKey(word)||!reader&&alifDocs.containsKey(word),SearchEngine::cancelled));
        // Preserve existing non-Arabic compound/split recovery. Arabic forms require the
        // shared character-conserving planner and its explicit negative-boundary guards.
        if(arabicOnly(input))return new ArrayList<>(forms);
        for(int i=0;i<terms.size()&&forms.size()<2;i++){
            cancelled();String term=terms.get(i);
            if(Arabic.hasArabic(term))continue;
            if(TextMatch.negative(term)||term.codePoints().anyMatch(Character::isDigit))continue;
            if(i+1<terms.size()){
                String next=terms.get(i+1),joined=term+next;
                if(term.length()>=2&&next.length()>=2&&!TextMatch.negative(next)&&joined.length()>=6&&knownWord(joined)){
                    List<String> variant=new ArrayList<>(terms);variant.set(i,joined);variant.remove(i+1);forms.add(String.join(" ",variant));
                }
            }
            if(forms.size()>=2||term.length()<6||term.length()>32||knownWord(term))continue;
            for(int split=2;split<=term.length()-2&&forms.size()<2;split++){
                if(Character.isLowSurrogate(term.charAt(split)))continue;
                String left=term.substring(0,split),right=term.substring(split);
                if(!TextMatch.negative(left)&&!TextMatch.negative(right)&&knownWord(left)&&knownWord(right)){
                    List<String> variant=new ArrayList<>(terms);variant.set(i,left);variant.add(i+1,right);forms.add(String.join(" ",variant));
                }
            }
        }
        return new ArrayList<>(forms);
    }
    /**
     * Exact contiguous word-form lane for attached prefixes/suffixes (for example قال -> فقال
     * or رحمن -> والرحمن). It is deliberately not arbitrary substring search: short queries,
     * negation, large affix gaps and unbounded vocabulary scans are rejected.
     */
    private static List<String> wordFormAlternatives(String term,Map<String,List<String>> vocabulary,boolean hasContext){
        if(term==null||term.length()>128||TextMatch.negative(term))return Collections.emptyList();
        boolean arabicTerm=Arabic.hasArabic(term);int minimum=arabicTerm&&hasContext?3:4,maxExtra=arabicTerm?3:4;
        if(term.length()<minimum)return Collections.emptyList();
        Map<String,Integer> overlap=new HashMap<>();
        for(String gram:Arabic.trigrams(term))for(String word:vocabulary.getOrDefault(gram,Collections.emptyList())){
            cancelled();if(word.equals(term)||word.length()<term.length()||word.length()-term.length()>maxExtra||!word.contains(term))continue;
            overlap.merge(word,1,Integer::sum);
        }
        List<String> out=new ArrayList<>(overlap.keySet());
        out.sort(Comparator.comparingInt((String word)->word.length()-term.length())
            .thenComparing(Comparator.comparingInt((String word)->overlap.get(word)).reversed()).thenComparing(word->word));
        return Collections.unmodifiableList(new ArrayList<>(out.subList(0,Math.min(16,out.size()))));
    }
    private static List<String> mergeAlternatives(List<String> preferred,List<String> fallback){
        if(preferred.isEmpty())return fallback;if(fallback.isEmpty())return preferred;
        LinkedHashSet<String> merged=new LinkedHashSet<>(preferred);merged.addAll(fallback);
        return Collections.unmodifiableList(new ArrayList<>(merged));
    }
    private static boolean repeatable(char c){
        return Character.isLetter(c)||Character.UnicodeScript.of(c)==Character.UnicodeScript.DEVANAGARI
                &&Character.getType(c)==Character.COMBINING_SPACING_MARK;
    }

    private static TextMatch preferCompleteRepair(TextMatch base, TextMatch repaired) {
        return repaired != null && (!base.accepted || TextMatch.compareRank(repaired, base) < 0) ? repaired : base;
    }

    /**
     * Missing space plus one spelling error. Two indexed words locate
     * the span, then every query position must be accounted for in one
     * original field. This path never supplies exact evidence or reader offsets.
     */
    private Map<Integer,TextMatch> joinedSpelling(Index index, List<String> query) {
        if (query.size() < 2 || query.size() > 8 || index.terms.isEmpty()) return Collections.emptyMap();
        for (String word : query) {
            if (word.length() > 32 || TextMatch.negative(word) || word.codePoints().anyMatch(Character::isDigit))
                return Collections.emptyMap();
        }
        Map<Integer,TextMatch> results = new HashMap<>();
        for (int at = 0; at < query.size(); at++) {
            String term = query.get(at);
            if (term.length() < 6 || indexed(index, term)) continue;
            for (int split = 2; split <= term.length() - 2; split++) {
                cancelled();
                if (Character.isLowSurrogate(term.charAt(split))) continue;
                String left = term.substring(0, split), right = term.substring(split);
                if (TextMatch.negative(left) || TextMatch.negative(right)) continue;
                boolean knownLeft = indexed(index, left), knownRight = indexed(index, right);
                if (!knownLeft && !knownRight) continue;
                BitSet candidates;
                if (knownLeft && knownRight) {
                    candidates = wordDocuments(index, left);
                    candidates.and(wordDocuments(index, right));
                } else {
                    // An edit inside the compound requires a separate strong
                    // literal anchor and an intact other half.
                    String intact = knownLeft ? left : right;
                    if (intact.length() < 3 || Math.min(left.length(), right.length()) < 3) continue;
                    String anchor = null;
                    for (int j = 0; j < query.size(); j++) {
                        String other = query.get(j);
                        if (j != at && other.length() >= 4 && index.terms.containsKey(other)) {
                            anchor = other;
                            break;
                        }
                    }
                    if (anchor == null) continue;
                    candidates = wordDocuments(index, intact);
                    candidates.and(wordDocuments(index, anchor));
                }
                // Very common splits need more context. Avoid scanning large
                // translation fields for speculative boundaries while typing.
                if (candidates.isEmpty() || candidates.cardinality() > 192) continue;
                List<String> expanded = new ArrayList<>(query);
                expanded.set(at, left);
                expanded.add(at + 1, right);
                for (int d = candidates.nextSetBit(0); d >= 0; d = candidates.nextSetBit(d + 1)) {
                    cancelled();
                    TextMatch hit = joinedSpan(index, d, expanded);
                    if (hit != null) results.merge(d, hit, SearchEngine::preferCompleteRepair);
                }
            }
        }
        return results;
    }

    private boolean indexed(Index index, String word) {
        return index.terms.containsKey(word) || index == arabic && alifDocs.containsKey(word);
    }

    private TextMatch joinedSpan(Index index, int doc, List<String> query) {
        List<String> source = index.tokens.get(doc);
        BitSet starts = index.fieldStarts.get(doc), generated = index.generatedTokens.get(doc);
        for (int start = 0; start + query.size() <= source.size(); start++) {
            if ((start & 127) == 0) cancelled();
            int end = start + query.size();
            if (starts != null && starts.previousSetBit(end - 1) > start || generated != null && generated.get(start)) continue;
            int edits = 0, alifs = 0, i = 0;
            Map<String,List<String>> fixes = null;
            for (; i < query.size(); i++) {
                String typed = query.get(i), word = source.get(start + i);
                if (typed.equals(word)) continue;
                if (index == arabic && ordinaryAlif(doc, start + i, typed)) {
                    if (++alifs > 1) break;
                } else if (++edits > 1 || indexed(index, typed)
                        || !plausibleEdit(typed, word) || TextMatch.distance(typed, word, 1) > 1) break;
                if (fixes == null) fixes = new HashMap<>();
                fixes.put(typed, Collections.singletonList(word));
            }
            // Pure spacing has its own stronger character-preserving path.
            if (i != query.size() || fixes == null) continue;
            TextMatch hit = TextMatch.compare(query, source.subList(start, end), fixes, Collections.emptyMap());
            if (hit.accepted && hit.coverage == 1) return hit.withSpacingRepair();
        }
        return null;
    }
    /** A stuck key can add many identical letters or vowel signs but cannot insert new ones. */
    private static List<String> heldKeyRepairs(String term,Index index){
        if(term.length()<6||term.length()>48||index.terms.containsKey(term)||TextMatch.negative(term))
            return Collections.emptyList();
        int runs=0;
        for(int i=2;i<term.length();i++){
            char letter=term.charAt(i);
            if(letter==term.charAt(i-1)&&letter==term.charAt(i-2)&&repeatable(letter)
                    &&(i==2||letter!=term.charAt(i-3)))runs++;
        }
        if(runs==0||runs>2||term.codePoints().anyMatch(Character::isDigit))return Collections.emptyList();
        List<String> found=new ArrayList<>();
        for(int mask=0;mask<(1<<runs);mask++){
            StringBuilder compact=new StringBuilder();int run=0;
            for(int start=0;start<term.length();){
                int end=start+1;
                while(end<term.length()&&term.charAt(end)==term.charAt(start))end++;
                int keep=end-start;
                if(keep>=3&&repeatable(term.charAt(start)))keep=1+((mask>>run++)&1);
                compact.append(term,start,start+keep);start=end;
            }
            String value=compact.toString();
            if(value.length()>=4&&!TextMatch.negative(value)&&index.terms.containsKey(value))found.add(value);
        }
        return found;
    }

    /**
     * One or two unknown words in a short phrase may be recoverable even
     * without a shared trigram. Require a literal adjacent source anchor for
     * each and intersect the other known words before trying any edit.
     */
    private static BitSet contextCandidates(Index index,List<String> query){
        if(query.size()<2||query.size()>10)return new BitSet();
        List<String> anchors=new ArrayList<>();
        Set<String> missing=new HashSet<>();
        boolean[] strong=new boolean[query.size()];
        for(int i=0;i<query.size();i++){
            String word=query.get(i);
            if(word.length()>32||word.codePoints().anyMatch(Character::isDigit))return new BitSet();
            if(index.terms.containsKey(word)){
                anchors.add(word);strong[i]=word.length()>=4&&!TextMatch.negative(word);
            }else if(word.length()<3||TextMatch.negative(word)||!missing.add(word)||missing.size()>2)return new BitSet();
        }
        if(missing.isEmpty()||anchors.isEmpty())return new BitSet();
        for(int i=0;i<query.size();i++)if(missing.contains(query.get(i))
                &&!(i>0&&strong[i-1])&&!(i+1<query.size()&&strong[i+1])){
            // Two neighboring mistakes may share one strong anchor, but
            // only with two longer words and one edit per word below.
            boolean pair=i>=2&&strong[i-2]&&missing.contains(query.get(i-1))
                    ||i+2<query.size()&&strong[i+2]&&missing.contains(query.get(i+1));
            if(!pair)return new BitSet();
        }
        return literalCandidates(index,anchors);
    }

    private TextMatch repairInContext(Index index,int doc,List<String> query,
                                             Map<String,Double> weights,TextMatch fallback){
        List<String> source=index.tokens.get(doc);
        BitSet starts=index.fieldStarts.get(doc),generated=index.generatedTokens.get(doc);
        int anchor=0;
        while(!index.terms.containsKey(query.get(anchor)))anchor++;
        boolean adjacentErrors=false;
        for(int i=1;i<query.size();i++)if(!index.terms.containsKey(query.get(i-1))
                &&!index.terms.containsKey(query.get(i)))adjacentErrors=true;
        for(int start=0;start+query.size()<=source.size();start++){
            if((start&127)==0)cancelled();
            if(!source.get(start+anchor).equals(query.get(anchor)))continue;
            int end=start+query.size();
            if(starts!=null&&starts.previousSetBit(end-1)>start||generated!=null&&generated.get(start))continue;
            Map<String,List<String>> fixes=new HashMap<>();
            int at=0;
            for(;at<query.size();at++){
                String typed=query.get(at),word=source.get(start+at);
                if(typed.equals(word))continue;
                // No known-word substitution, generated text, script crossing,
                // negative replacement or reuse of one word for several positions.
                if(index.terms.containsKey(typed)||TextMatch.negative(word))break;
                if(adjacentErrors){
                    String[] ordinary=index==arabic?alifSpellings.get(doc):null;
                    String expanded=ordinary==null?null:ordinary[start+at];
                    if(!anchoredEdit(typed,word)&&(expanded==null||!anchoredEdit(typed,expanded)))break;
                }else if(!plausibleEdit(typed,word))break;
                fixes.put(typed,Collections.singletonList(word));
            }
            if(at!=query.size())continue;
            TextMatch candidate=TextMatch.compare(query,source.subList(start,end),fixes,weights);
            if(candidate.accepted&&candidate.coverage==1&&candidate.exact>0
                    &&(!fallback.accepted||TextMatch.compareRank(candidate,fallback)<0))return candidate;
        }
        return fallback;
    }

    // A repaired spelling can occur in several translations. Prefer a compact
    // original span to an assignment split between unrelated fields. Keep the
    // same lexical requirements and never count generated hints as originals.
    private TextMatch compactTranslation(int doc,List<String> query,Map<String,List<String>> repairs,
                                         Map<String,Double> weights){
        BitSet starts=gloss.fieldStarts.get(doc),generated=gloss.generatedTokens.get(doc);
        if(starts==null)return null;
        List<String> words=gloss.tokens.get(doc);
        String anchor=Collections.max(query,Comparator.comparingDouble(word->weights.getOrDefault(word,1.)));
        List<String> alternatives=repairs.getOrDefault(anchor,Collections.emptyList());
        TextMatch best=null;
        for(int i=0;i<words.size();i++){
            if(generated!=null&&generated.get(i))continue;
            if(!anchor.equals(words.get(i))&&!alternatives.contains(words.get(i)))continue;
            int from=Math.max(starts.previousSetBit(i),Math.max(0,i-query.size()-2));
            int next=starts.nextSetBit(i+1);
            int to=Math.min(next<0?words.size():next,i+query.size()+3);
            int synthetic=generated==null?-1:generated.nextSetBit(from);
            if(to-from<query.size()||synthetic>=0&&synthetic<to)continue;
            List<String> span=words.subList(from,to);
            if(MeaningSearch.usesConceptBridge(query,span))continue;
            TextMatch candidate=TextMatch.compare(query,span,repairs,weights);
            if(candidate.accepted&&candidate.coverage==1&&candidate.proximity>=.5)
                best=best==null?candidate:preferCompleteRepair(best,candidate);
        }
        return best;
    }

    /** A single incomplete word needs corroborating context. Numbers,
     * protected particles and standalone prefixes never qualify. */
    private String incomplete(List<String> query,Index index){
        String missing=null;
        for(String term:query){
            if(term.length()>32||term.codePoints().anyMatch(Character::isDigit))return null;
            if(index.terms.containsKey(term)||index==arabic&&alifDocs.containsKey(term))continue;
            if(missing!=null||term.length()<(query.size()==2?4:3)
                    ||VoiceTranscript.preserveBoundaryWord(term)||WordSpacing.possibleJoinedNegative(term))return null;
            missing=term;
        }
        // A trailing partial can itself be a dictionary word. Only allow
        // that ambiguity with two other anchors. Full literal matches win.
        String last=query.get(query.size()-1);
        if(index==arabic&&missing==null&&query.size()>=3&&last.length()>=3&&!VoiceTranscript.preserveBoundaryWord(last)
                &&!WordSpacing.possibleJoinedNegative(last)&&Collections.frequency(query,last)==1)return last;
        return missing;
    }

    /** Bound the proof to a compact source span. A reordered query or an
     * omitted word can still match, without stitching translation fields. */
    private TextMatch completeWord(Index index,int doc,List<String> query,Map<String,Double> weights,String prefix){
        List<String> words=index.tokens.get(doc);
        BitSet starts=index.fieldStarts.get(doc),generated=index.generatedTokens.get(doc);
        String[] expanded=index==arabic?alifSpellings.get(doc):null;
        TextMatch best=null;
        for(int i=0;i<words.size();i++){
            if((i&127)==0)cancelled();
            String literal=words.get(i);
            String form=expanded!=null&&expanded[i]!=null&&expanded[i].startsWith(prefix)?expanded[i]:literal;
            if(!form.startsWith(prefix)||form.length()<=prefix.length()||form.length()>prefix.length()+6
                    ||VoiceTranscript.preserveBoundaryWord(literal)||generated!=null&&generated.get(i))continue;
            int first=Math.max(0,i-query.size()-2),last=Math.min(words.size(),i+query.size()+3);
            if(starts!=null){
                first=Math.max(first,starts.previousSetBit(i));
                int next=starts.nextSetBit(i+1);if(next>=0)last=Math.min(last,next);
            }
            if(last-first<query.size())continue;
            Map<String,List<String>> choices=new HashMap<>();
            choices.put(prefix,Collections.singletonList(literal));
            if(expanded!=null)for(int j=first;j<last;j++)
                if(expanded[j]!=null&&query.contains(expanded[j]))
                    choices.put(expanded[j],Collections.singletonList(words.get(j)));
            TextMatch result=TextMatch.compare(query,words.subList(first,last),choices,weights);
            if(result.accepted&&result.coverage==1&&result.exact>=1&&result.proximity>=.5)
                best=best==null?result:preferCompleteRepair(best,result);
        }
        return best;
    }

    /**
     * Keep a remembered Hindi sentence in one translation. Source-aligned
     * roman spellings provide context for up to two remembered synonyms.
     * Matching scattered concepts across editions cannot pass this check.
     */
    private static final class HindiRun {
        final List<String> words = new ArrayList<>();
        final List<Set<String>> meanings = new ArrayList<>();

        static HindiRun plan(List<String> query) {
            HindiRun plan = new HindiRun();
            boolean hasMeaning = false, hasRoman = false;
            for (String word : query) {
                if (word.length() > 32 || VoiceTranscript.preserveBoundaryWord(word)
                        || !word.codePoints().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN
                            || Character.UnicodeScript.of(c) == Character.UnicodeScript.DEVANAGARI)) return null;
                String roman = MeaningSearch.romanizeHindi(word);
                if (roman.isEmpty() || plan.words.contains(roman)) return null;
                hasRoman |= roman.equals(word);
                plan.words.add(roman);
                Set<String> alternatives = new HashSet<>();
                for (String other : MeaningSearch.alternatives(word)) {
                    if (other.isEmpty() || Character.UnicodeScript.of(other.codePointAt(0))
                            != Character.UnicodeScript.DEVANAGARI || VoiceTranscript.preserveBoundaryWord(other)) continue;
                    String translated = MeaningSearch.romanizeHindi(other);
                    if (!translated.equals(roman)) alternatives.add(translated);
                }
                plan.meanings.add(alternatives);
                hasMeaning |= !alternatives.isEmpty();
            }
            return hasMeaning && hasRoman ? plan : null;
        }

        TextMatch match(Index index, int doc) {
            BitSet generated = index.generatedTokens.get(doc), starts = index.fieldStarts.get(doc);
            if (generated == null || starts == null) return null;
            List<String> text = index.tokens.get(doc);
            int best = 3, n = words.size();
            for (int pos = generated.nextSetBit(0); pos >= 0 && pos + n <= text.size();
                    pos = generated.nextSetBit(pos+1)) {
                if (starts.previousSetBit(pos+n-1) > pos) continue;
                int aliases = 0, j = 0;
                for (; j < n; j++) {
                    String actual = text.get(pos+j);
                    if (words.get(j).equals(actual)) continue;
                    if (!meanings.get(j).contains(actual) || ++aliases > 2) break;
                }
                if (j == n && aliases > 0 && n-aliases >= 3) best = Math.min(best, aliases);
            }
            return best > 2 ? null : TextMatch.translatedRun(n,best);
        }
    }

    /** An unfinished last word and a separate typo can arrive together.
     * Verify their order against a single original field. One substantial
     * literal anchor is mandatory, regardless of the retrieval seed. */
    private TextMatch editedPrefix(Index index, int doc, List<String> query, Map<String, Double> weights) {
        List<String> words = index.tokens.get(doc);
        String[] expanded = index == arabic ? alifSpellings.get(doc) : null;
        BitSet starts = index.fieldStarts.get(doc), generated = index.generatedTokens.get(doc);
        int tail = query.size() - 1;
        String prefix = query.get(tail);
        for (int end = tail; end < words.size(); end++) {
            if ((end & 127) == 0) cancelled();
            int start = end - tail;
            String word = words.get(end);
            String full = expanded != null && expanded[end] != null && expanded[end].startsWith(prefix)
                    ? expanded[end] : word;
            if (!full.startsWith(prefix) || full.length() <= prefix.length() || full.length() > prefix.length() + 6
                    || starts != null && starts.previousSetBit(end) > start
                    || generated != null && generated.get(end) || VoiceTranscript.preserveBoundaryWord(word)
                    || WordSpacing.possibleJoinedNegative(word)) continue;
            Map<String, List<String>> fixes = new HashMap<>();
            fixes.put(prefix, Collections.singletonList(word));
            boolean anchor = false, typo = false;
            int i = 0;
            for (; i < tail; i++) {
                String typed = query.get(i), actual = words.get(start+i);
                if (typed.equals(actual)) { anchor |= typed.length() >= 4; continue; }
                String ordinary = expanded == null ? null : expanded[start+i];
                if (VoiceTranscript.preserveBoundaryWord(actual) || WordSpacing.possibleJoinedNegative(actual)) break;
                if (!typed.equals(ordinary)) {
                    if (typo || !nearSpelling(typed, actual) && (ordinary == null || !nearSpelling(typed, ordinary))) break;
                    typo = true;
                }
                fixes.put(typed, Collections.singletonList(actual));
            }
            if (i != tail || !typo || !anchor) continue;
            TextMatch match = TextMatch.compare(query, words.subList(start, end+1), fixes, weights);
            if (match.accepted && match.coverage == 1 && match.continuity == 1 && match.exact > 0) return match;
        }
        return null;
    }

    private static boolean nearSpelling(String typed, String word) {
        // Inside a proved phrase a short Arabic word may lose a medial long vowel.
        if (typed.length() == 2 && word.length() == 3 && Arabic.hasArabic(word))
            return typed.charAt(0) == word.charAt(0) && typed.charAt(1) == word.charAt(2)
                    && "اوي".indexOf(word.charAt(1)) >= 0;
        return plausibleEdit(typed, word) && TextMatch.distance(typed, word, 1) <= 1;
    }

    private static boolean anchoredEdit(String typed,String word){
        return Math.min(typed.length(),word.length())>=4&&plausibleEdit(typed,word)
                &&TextMatch.distance(typed,word,1)<=1;
    }

    private static boolean plausibleEdit(String typed,String word){
        int length=Math.min(typed.length(),word.length());
        if(length<3||TextMatch.negative(typed)||TextMatch.negative(word))return false;
        Character.UnicodeScript script=Character.UnicodeScript.of(word.codePointAt(0));
        if(script!=Character.UnicodeScript.ARABIC&&script!=Character.UnicodeScript.DEVANAGARI
                &&script!=Character.UnicodeScript.LATIN)return false;
        if(!sameScript(typed,script)||!sameScript(word,script))return false;
        int budget=length>=5?2:1;
        if(budget==2&&typed.charAt(0)!=word.charAt(0)
                &&typed.charAt(typed.length()-1)!=word.charAt(word.length()-1))budget=1;
        return TextMatch.distance(typed,word,budget)<=budget;
    }

    private static boolean sameScript(String word,Character.UnicodeScript script){
        for(int i=0;i<word.length();){
            int cp=word.codePointAt(i);i+=Character.charCount(cp);
            int type=Character.getType(cp);
            if(type==Character.NON_SPACING_MARK||type==Character.COMBINING_SPACING_MARK)continue;
            if(!Character.isLetter(cp)||Character.UnicodeScript.of(cp)!=script)return false;
        }
        return true;
    }

    private List<String> glossRepairs(String term){return spellingAlternatives(term,glossVocabulary,glossByLength,4,glossRepairCache);}
    private static Map<String,List<String>> repairCache(){
        return Collections.synchronizedMap(new LinkedHashMap<String,List<String>>(64,.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,List<String>> eldest){return size()>REPAIR_CACHE_LIMIT;}
        });
    }
    private static void indexByLength(Set<String> words,Map<Integer,List<String>> index){
        cancelled();int count=0;
        for(String word:words){
            if((count++&127)==0)cancelled();
            index.computeIfAbsent(word.length(),k->new ArrayList<>()).add(word);
        }
        for(List<String> bucket:index.values()){cancelled();Collections.sort(bucket);}
        cancelled();
    }
    private static void addShortRepairs(String term,int max,Map<Integer,List<String>> byLength,Map<String,Integer> overlap,Map<String,Integer> distances){
        if(term.length()<4||term.length()>6)return;
        for(int length=Math.max(1,term.length()-max);length<=term.length()+max;length++)for(String word:byLength.getOrDefault(length,Collections.emptyList())){
            cancelled();if(word.equals(term)||distances.containsKey(word))continue;
            int distance=TextMatch.distance(term,word,max);if(distance<=max){distances.put(word,distance);overlap.putIfAbsent(word,0);}
        }
    }
    private List<String> spellingAlternatives(String term,Map<String,List<String>> vocabulary,Map<Integer,List<String>> byLength,int min,Map<String,List<String>> cache){
        if(term.length()<min||term.length()>128||TextMatch.negative(term))return Collections.emptyList();
        List<String> cached=cache.get(term);if(cached!=null)return cached;
        int max=term.length()>=8?2:1;Map<String,Integer> overlap=new HashMap<>();
        for(String gram:Arabic.trigrams(term))for(String w:vocabulary.getOrDefault(gram,Collections.emptyList()))if(!w.equals(term)&&Math.abs(w.length()-term.length())<=max)overlap.merge(w,1,Integer::sum);
        List<String> words=new ArrayList<>(overlap.keySet());words.sort(Comparator.comparingInt((String w)->overlap.get(w)).reversed().thenComparing(w->w));Map<String,Integer> distances=new HashMap<>();
        for(int i=0;i<Math.min(160,words.size());i++){String w=words.get(i);int distance=TextMatch.distance(term,w,max);if(distance<=max)distances.put(w,distance);}
        addShortRepairs(term,max,byLength,overlap,distances);
        List<String> out=new ArrayList<>(distances.keySet());out.sort(Comparator.comparingInt((String w)->distances.get(w)).thenComparing(Comparator.comparingInt((String w)->overlap.getOrDefault(w,0)).reversed()).thenComparing(w->w));
        List<String> result=Collections.unmodifiableList(new ArrayList<>(out.subList(0,Math.min(8,out.size()))));cache.put(term,result);return result;
    }
    private static final Comparator<Result> RESULT_ORDER=(a,b)->{
        int c=TextMatch.compareRank(a.match,b.match);if(c!=0)return c;
        c=Double.compare(a.transformationCost,b.transformationCost);if(c!=0)return c;
        // When the textual evidence is otherwise equal, a query covering a short whole ayah
        // is more specific than the same wording appearing only in another ayah's preface.
        c=Integer.compare(a.match.total>1?a.sourceWordCount:Integer.MAX_VALUE,
            b.match.total>1?b.sourceWordCount:Integer.MAX_VALUE);if(c!=0)return c;
        c=Double.compare(b.score,a.score);if(c!=0)return c;
        return Integer.compare(a.ayah.ordinal,b.ayah.ordinal);
    };
    private Result result(int d,Strength strength,List<String> reasons,double score,double cost){return new Result(docs.get(d).ayah,strength,reasons,score,Collections.emptyList(),cost);}
    private static boolean phrase(String text,String phrase){return (" "+text+" ").contains(" "+phrase+" ");}
    private List<String> repairs(String term,boolean hasContext) {
        if(term.length()<(hasContext?3:4)||TextMatch.negative(term))return Collections.emptyList();
        List<String> cached=arabicRepairCache.get(term);if(cached!=null)return cached;
        int max=term.length()>=8?2:1;Map<String,Integer> overlap=new HashMap<>();
        for(String gram:Arabic.trigrams(term))for(String w:trigramVocabulary.getOrDefault(gram,Collections.emptyList()))
            if(!w.equals(term)&&Math.abs(w.length()-term.length())<=max&&!TextMatch.negative(w))overlap.merge(w,1,Integer::sum);
        Map<String,Integer> distances=new HashMap<>();
        for(String w:overlap.keySet()){cancelled();int distance=TextMatch.distance(term,w,max);if(distance<=max)distances.put(w,distance);}
        addShortRepairs(term,max,arabicByLength,overlap,distances);
        List<String> ranked=new ArrayList<>(distances.keySet());ranked.sort(Comparator.comparingInt((String w)->distances.get(w))
            .thenComparing(Comparator.comparingInt((String w)->overlap.get(w)).reversed()).thenComparing(w->w));
        // Uthmani small-alif spellings can share only one trigram with ordinary typed words.
        // Keep enough bounded alternatives for context scoring to resolve them (مالك / ملك).
        List<String> result=Collections.unmodifiableList(new ArrayList<>(ranked.subList(0,Math.min(64,ranked.size()))));arabicRepairCache.put(term,result);return result;
    }
    private static void cancelled(){if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();}
}
