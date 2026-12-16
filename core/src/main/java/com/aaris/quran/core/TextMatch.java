package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Evidence of text overlap, not a probability of authenticity or a semantic verdict. */
public final class TextMatch {
    private static final Pattern FOOTNOTE=Pattern.compile("\\[\\p{Nd}+\\]");
    private static final Pattern PHONETIC_MARKS=Pattern.compile("\\p{M}+");
    private static final Pattern PHONETIC_LETTERS=Pattern.compile("[a-z'’ -]+");
    private static final Pattern PHONETIC_VOWELS=Pattern.compile("[aeiou'’ -]");
    private static final Pattern PHONETIC_REPEATS=Pattern.compile("(.)\\1+");
    public enum Band { HIGH, MEDIUM, LOW }
    public final int matched,total,exact,meaningfulMatched,meaningfulTotal;
    public final double coverage,meaningfulCoverage,weightedCoverage,continuity,proximity,score;
    public final Band band;
    public final boolean accepted,phrase,pronunciation,spacingRepaired,verifiedSpacing;
    /** Some matched positions are generated retrieval text, not original source words. */
    final boolean derived;
    // Tokens are already normalized: straight/curly apostrophes in don't become dont.
    // These explicit particles need their own negative source witness, including in a
    // partial remembered query; spelling repair must never turn dont into done.
    // Urdu yeh folds to Arabic yeh in normalize(), but Urdu heh remains distinct.
    // Retain both raw aliases and the actual normalized spelling of نہیں.
    private static final Set<String> NEGATION=new HashSet<>(Arrays.asList("لا","لم","لن","ليس","ليست","غير","دون","نہیں","نہيں","نهيں","نہ","مت","नहीं","नही","न","ना","मत","बिना","nahi","nahin","no","not","dont","never","without","la","lam","lan","laysa","laysat"));
    private static final Set<String> ARABIC_NEGATION=new HashSet<>(Arrays.asList("لا","لم","لن","ليس","ليست","غير","دون"));
    private static final Set<String> COMMON=new HashSet<>(Arrays.asList("wa","fi","min","the","a","of","to","and","in","is","من","في","على","قال","و","عن","ان","هو","كي","में","के","है","का","और","से"));
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,phrase,false);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,phrase,rareAnchorPair,false);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair,boolean pronunciation){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,phrase,rareAnchorPair,pronunciation,false);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair,boolean pronunciation,boolean spacingRepaired){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,phrase,rareAnchorPair,pronunciation,spacingRepaired,false);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair,boolean pronunciation,boolean spacingRepaired,boolean verifiedSpacing){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,
            phrase,rareAnchorPair,pronunciation,spacingRepaired,verifiedSpacing,false);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair,boolean pronunciation,boolean spacingRepaired,boolean verifiedSpacing,boolean derived){
        this(matched,total,exact,meaningfulMatched,meaningfulTotal,weighted,continuity,proximity,allowed,
            phrase,rareAnchorPair,pronunciation,spacingRepaired,verifiedSpacing,derived,true);
    }
    private TextMatch(int matched,int total,int exact,int meaningfulMatched,int meaningfulTotal,
                      double weighted,double continuity,double proximity,boolean allowed,boolean phrase,boolean rareAnchorPair,boolean pronunciation,boolean spacingRepaired,boolean verifiedSpacing,boolean derived,boolean sourceSequence){
        this.matched=matched;this.total=total;this.exact=exact;
        this.pronunciation=pronunciation;this.spacingRepaired=spacingRepaired;this.verifiedSpacing=verifiedSpacing;
        this.derived=derived;
        this.meaningfulMatched=meaningfulMatched;this.meaningfulTotal=meaningfulTotal;
        coverage=total==0?0:(double)matched/total;
        meaningfulCoverage=meaningfulTotal==0?coverage:(double)meaningfulMatched/meaningfulTotal;
        weightedCoverage=weighted;this.continuity=sourceSequence?continuity:0;this.proximity=sourceSequence?proximity:0;
        this.phrase=sourceSequence&&phrase;
        score=coverage*.65+weighted*.25+this.continuity*.06+(this.phrase?.04:0);
        // Pronunciation needs stronger vowel-preserving agreement to enter the HIGH band,
        // and still carries no exact tokens/phrase. A band is retrieval similarity only.
        band=coverage>=.85&&weighted>=(pronunciation?.9:.78)?Band.HIGH:coverage>=.5&&weighted>=.4?Band.MEDIUM:Band.LOW;
        // A remembered narration often contains extra/wrong words. Keep the normal coverage gate,
        // but allow a sparse LOW-confidence result when multiple meaningful, rarity-weighted terms
        // land close together in the source. Negation and repeated-token safeguards still apply.
        // Pooling original words across fields remains eligible as weak remembered-text
        // recall. Only a single source field may contribute positional ranking or claims.
        // Independent fields have no shared source distance. Retain weak pooled-word
        // recall using the same lexical/rarity gates, without letting their arbitrary
        // storage order admit or suppress a result. No positional claim is published.
        boolean sparseRecall=total>=6&&(
            meaningfulMatched>=3&&weighted>=.14&&(!sourceSequence||this.proximity>=.35) ||
            meaningfulMatched>=2&&weighted>=.20&&(!sourceSequence||this.proximity>=.60) ||
            rareAnchorPair&&meaningfulMatched>=2&&(!sourceSequence||this.proximity>=.65)
        );
        accepted=allowed&&matched>0&&(total==1||matched>=2&&coverage>=.18||sparseRecall);
    }
    /** A contiguous transliterated meaning has no literal quotation evidence. */
    static TextMatch translatedRun(int total, int aliases) {
        double weight = (.9 * (total - aliases) + .75 * aliases) / total;
        return new TextMatch(total,total,0,total,total,weight,1,1,true,false,false,false,false,false,true);
    }

    /** Measured across one passage. A single ayah is never labelled as the whole quotation. */
    static TextMatch orderedPassage(int matched,int total,int exact){
        double coverage=(double)matched/total;
        return new TextMatch(matched,total,exact,matched,total,(exact+.9*(matched-exact))/total,
                coverage,1,true,false);
    }
    public static TextMatch exactReference(){return new TextMatch(1,1,1,1,1,1,1,1,true,true);}
    /** Lossy pronunciation shadows never prove literal source tokens or an exact quotation. */
    static TextMatch pronunciation(int matched,int total,double quality,double continuity,double proximity){
        return pronunciation(matched,total,quality,continuity,proximity,true);
    }
    static TextMatch pronunciation(int matched,int total,double quality,double continuity,double proximity,boolean negativesPresent){
        boolean allowed=negativesPresent&&total>0&&matched>=Math.min(2,total)&&(double)matched/total>=.75;
        return new TextMatch(matched,total,0,matched,total,quality,continuity,proximity,allowed,false,false,true);
    }
    /** Complete source windows stay below literal wording and verified, character-only spacing. */
    static TextMatch arabicPassage(int count,int literal,int sounds,int ordinary,boolean spacing){
        double quality=1-(sounds*.24+ordinary*.10)/count;
        return new TextMatch(count,count,spacing||sounds>0?0:literal,count,count,quality,
            1,1,true,false,false,sounds>0,spacing);
    }
    static TextMatch reorderedSpacing(int count,int ordered,int ordinary){
        return new TextMatch(count,count,0,count,count,1-(.12+ordinary*.10)/count,
            (double)ordered/count,1,true,false,false,false,true);
    }
    /** Repaired query text can locate evidence, but cannot prove an exact original quotation. */
    public TextMatch withoutPhrase(){
        if(!phrase)return this;
        return new TextMatch(matched,total,exact,meaningfulMatched,meaningfulTotal,weightedCoverage,
            continuity,proximity,accepted,false,false,pronunciation,spacingRepaired,verifiedSpacing,derived);
    }
    /** Changed query boundaries cannot prove literal tokens or a phrase in the original input. */
    public TextMatch withSpacingRepair(){
        return new TextMatch(matched,total,0,meaningfulMatched,meaningfulTotal,weightedCoverage,
            continuity,proximity,accepted,false,false,pronunciation,true,false,derived);
    }
    /** Use only after WordSpacing.find proves the original characters against the source span. */
    public TextMatch withVerifiedSpacingRepair(){
        if(verifiedSpacing)return this;
        if(!accepted||!phrase||pronunciation||total==0||matched!=total||exact!=total)
            throw new IllegalStateException("Verified spacing requires complete exact source-phrase evidence");
        return new TextMatch(matched,total,0,meaningfulMatched,meaningfulTotal,weightedCoverage,
            continuity,proximity,true,false,false,false,true,true);
    }
    public static boolean negative(String term){return NEGATION.contains(term)||arabicNegativeBase(term)!=null;}
    /** Only an explicit conjunction plus an already protected Arabic particle, never a stem. */
    private static String arabicNegativeBase(String term){
        if(term==null||term.isEmpty())return null;
        if(ARABIC_NEGATION.contains(term))return term;
        if(term.length()>1&&(term.charAt(0)=='و'||term.charAt(0)=='ف')){
            String base=term.substring(1);if(ARABIC_NEGATION.contains(base))return base;
        }
        return null;
    }
    public static String normalize(String value){
        // Include compatibility apostrophes before Arabic.glossSearch's normalization:
        // don＇t must stay one negative token. Ordinary tokens need no copied buffer.
        String words=withoutApostrophes(value==null?"":value);
        if(words.indexOf('[')>=0||words.indexOf('\uFF3B')>=0||words.indexOf('\uFE47')>=0){
            // Only footnoted input needs an extra compatibility pass; this also handles
            // full-width brackets and decimal alphabets without a regex compile per token.
            words=FOOTNOTE.matcher(Normalizer.normalize(words,Normalizer.Form.NFKC)).replaceAll(" ");
        }
        return Arabic.glossSearch(words);
    }
    /** Search-only spelling punctuation; original source/query strings remain untouched. */
    static boolean apostrophe(int cp){return cp=='\''||cp==0x2018||cp==0x2019||cp==0x2BC||cp==0xFF07;}
    private static String withoutApostrophes(String value){
        int first=0;while(first<value.length()&&!apostrophe(value.charAt(first)))first++;
        if(first==value.length())return value;
        StringBuilder words=new StringBuilder(value.length());words.append(value,0,first);
        for(int at=first+1;at<value.length();at++)if(!apostrophe(value.charAt(at)))words.append(value.charAt(at));
        return words.toString();
    }
    public static List<String> tokens(String value){return Arabic.tokens(normalize(value));}

    /** Negative means a ranks first. Bands are a hard contract, never an additive bonus. */
    public static int compareRank(TextMatch a,TextMatch b){
        int c=Integer.compare(a.band.ordinal(),b.band.ordinal());if(c!=0)return c;
        c=Double.compare(b.meaningfulCoverage,a.meaningfulCoverage);if(c!=0)return c;
        c=Double.compare(b.weightedCoverage,a.weightedCoverage);if(c!=0)return c;
        // A single literal token must not override stronger agreement for the entire query.
        // At equal coverage/quality, genuine literal evidence still wins the tie.
        c=Boolean.compare(b.exact>0,a.exact>0);if(c!=0)return c;
        c=Boolean.compare(b.phrase,a.phrase);if(c!=0)return c;
        c=Boolean.compare(b.verifiedSpacing,a.verifiedSpacing);if(c!=0)return c;
        c=Double.compare(b.proximity,a.proximity);if(c!=0)return c;
        c=Double.compare(b.continuity,a.continuity);if(c!=0)return c;
        c=Double.compare(b.score,a.score);if(c!=0)return c;
        return Integer.compare(a.matched-a.exact,b.matched-b.exact);
    }
    /**
     * Near-equal Hadith relevance uses fixed score buckets, not pairwise epsilon comparisons
     * (which can be non-transitive). Source preference cannot cross a band or coverage level.
     */
    public static int compareHadith(TextMatch a,String sourceA,TextMatch b,String sourceB){
        int c=Integer.compare(a.band.ordinal(),b.band.ordinal());if(c!=0)return c;
        c=Double.compare(b.meaningfulCoverage,a.meaningfulCoverage);if(c!=0)return c;
        c=Integer.compare(relevanceBucket(b),relevanceBucket(a));if(c!=0)return c;
        c=Integer.compare(sourcePriority(sourceA),sourcePriority(sourceB));if(c!=0)return c;
        return compareRank(a,b);
    }
    private static int relevanceBucket(TextMatch match){return (int)Math.floor(match.score*40+1e-9);}
    // Unified ranking carries the stable H:<collection>:... key. The store has the collection itself.
    static int sourcePriority(String source){
        if(source==null)return 2;
        if(source.equals("bukhari")||source.startsWith("H:bukhari:"))return 0;
        return source.equals("muslim")||source.startsWith("H:muslim:")?1:2;
    }
    public String explanation(){
        if(verifiedSpacing)return matched+" / "+total+" source words · Word spacing repaired · Contiguous source characters verified; check the original wording";
        if(spacingRepaired&&!pronunciation&&continuity<1)return matched+" / "+total+
            " source words · Word spacing repaired · Reordered words · Check the original source";
        if(spacingRepaired)return matched+" / "+total+(pronunciation?" pronunciation tokens":" retrieval words")+
            " · Word spacing repaired · "+(pronunciation?"Approximate pronunciation · Check the Arabic source":"Approximate match, check spelling against the original");
        if(pronunciation)return matched+" / "+total+" pronunciation tokens · Approximate pronunciation · Check the Arabic source";
        int useful=meaningfulTotal==0?total:meaningfulTotal,found=meaningfulTotal==0?matched:meaningfulMatched;
        return found+" / "+useful+" meaningful words · "+exact+" exact · "+(matched-exact)+" spelling repairs / retrieval variants"+
            (phrase?" · Exact phrase":coverage<.18?" · Sparse memory match":continuity>=.99?" · Query order preserved":" · Partial/reordered phrase");
    }
    public static TextMatch compare(List<String> query,List<String> words,Map<String,List<String>> alternatives,Map<String,Double> weights){
        return compare(query,words,alternatives,weights,null,null);
    }
    /** Index-only metadata preserves source boundaries without a second vocabulary/token index. */
    static TextMatch compare(List<String> query,List<String> words,Map<String,List<String>> alternatives,Map<String,Double> weights,
                             BitSet fieldStarts,BitSet generated){
        int[] window=fieldStarts==null?null:originalFieldWindow(query,words,fieldStarts,generated);
        if(window==null)window=exactWindow(query,words);
        Map<String,ArrayDeque<Integer>> positions=new HashMap<>();
        // Add the compact window first, then outward by distance. This keeps the matching
        // linear and avoids sorting/copying every source-word occurrence for each candidate.
        if(window==null){
            for(int i=0;i<words.size();i++)addPosition(positions,words,i);
        }else{
            for(int i=window[0];i<=window[1];i++)addPosition(positions,words,i);
            for(int distance=1;window[0]-distance>=0||window[1]+distance<words.size();distance++){
                if(window[0]-distance>=0)addPosition(positions,words,window[0]-distance);
                if(window[1]+distance<words.size())addPosition(positions,words,window[1]+distance);
            }
        }
        int[] match=new int[query.size()];boolean[] original=new boolean[query.size()];Arrays.fill(match,-1);
        int exact=0,count=0,useful=0,foundUseful=0;double all=0,hit=0;boolean allowed=true;
        for(int q=0;q<query.size();q++){
            String term=query.get(q);all+=weight(term,weights);if(!COMMON.contains(term))useful++;
            ArrayDeque<Integer> queue=positions.get(term);
            if(queue!=null&&!queue.isEmpty()){
                match[q]=takeLiteralPosition(queue,generated);
                original[q]=generated==null||!generated.get(match[q]);if(original[q])exact++;
            }
        }
        // Literal allocations above remain fixed. Among repairs, use a maximum matching so an
        // ambiguous term cannot greedily consume the only source word available to another term.
        // Query order changes continuity, never the number of available lexical matches.
        List<int[]> choices=new ArrayList<>();List<Integer> repairOrder=new ArrayList<>();
        for(int q=0;q<query.size();q++){
            LinkedHashSet<Integer> available=new LinkedHashSet<>();
            if(match[q]<0){
                String term=query.get(q);boolean negative=negative(term);
                // A remembered conjunction may differ, but its negative particle needs an
                // explicit source witness. This tiny closed family is repaired evidence;
                // لا never bridges to لم/لن, and ولا never repairs to ولو or ولادة.
                String negativeBase=arabicNegativeBase(term);
                if(negativeBase!=null)for(String prefix:Arrays.asList("","و","ف")){
                    String candidate=prefix+negativeBase;
                    if(candidate.equals(term))continue;
                    ArrayDeque<Integer> queue=positions.get(candidate);if(queue!=null)available.addAll(queue);
                }
                for(String candidate:alternatives.getOrDefault(term,Collections.emptyList())){
                    // An explicit negative can bridge only to another negative token.
                    if(negative&&!negative(candidate))continue;
                    String candidateNegativeBase=arabicNegativeBase(candidate);
                    if(negativeBase!=null&&candidateNegativeBase!=null&&!negativeBase.equals(candidateNegativeBase))continue;
                    ArrayDeque<Integer> queue=positions.get(candidate);if(queue!=null)available.addAll(queue);
                }
                if(!available.isEmpty())repairOrder.add(q);
            }
            int[] indexes=new int[available.size()];int index=0;for(int position:available)indexes[index++]=position;choices.add(indexes);
        }
        repairOrder.sort(Comparator.comparingDouble((Integer q)->-weight(query.get(q),weights))
            .thenComparing(q->query.get(q)).thenComparingInt(q->q));
        int[] owners=new int[words.size()];Arrays.fill(owners,-1);
        for(int q:repairOrder)assignRepair(q,choices,owners,match,new boolean[words.size()]);
        int ordered=0,previous=-1,first=Integer.MAX_VALUE,last=-1,firstField=-2;boolean derived=false,sourceSequence=true;
        Set<String> rareExact=new HashSet<>(),rareMatched=new HashSet<>();
        for(int q=0;q<query.size();q++){
            String term=query.get(q);
            if(match[q]>=0){count++;if(!COMMON.contains(term))foundUseful++;
                if(generated!=null&&generated.get(match[q]))derived=true;
                if(fieldStarts!=null){
                    int field=fieldStarts.previousSetBit(match[q]);
                    if(firstField==-2)firstField=field;else if(firstField!=field)sourceSequence=false;
                }
                hit+=weight(term,weights)*(original[q]?1:.75);
                if(!COMMON.contains(term)&&weights.getOrDefault(term,0.)>=1.5){
                    rareMatched.add(term);if(original[q])rareExact.add(term);
                }
                if(match[q]>previous)ordered++;previous=match[q];
                first=Math.min(first,match[q]);last=Math.max(last,match[q]);
            }else if(negative(term))allowed=false;
        }
        if(query.size()>1&&new HashSet<>(query).size()==1&&count<query.size())allowed=false;
        boolean phrase=sourcePhrase(query,words,fieldStarts,generated);
        return new TextMatch(count,query.size(),exact,foundUseful,useful,all==0?0:hit/all,
            phrase?1:count==0?0:(double)ordered/count,phrase?1:count==0?0:(double)count/(last-first+1),
            allowed,phrase,rareMatched.size()>=2&&!rareExact.isEmpty(),false,false,false,derived,phrase||sourceSequence);
    }
    /** Prefer an attested original spelling over an identical generated shadow occurrence. */
    private static int takeLiteralPosition(ArrayDeque<Integer> positions,BitSet generated){
        if(generated!=null&&!generated.isEmpty())for(Iterator<Integer> it=positions.iterator();it.hasNext();){
            int position=it.next();if(!generated.get(position)){it.remove();return position;}
        }
        return positions.removeFirst();
    }
    /** Linear contiguous-span proof; neither a source seam nor generated text can quote a source. */
    private static boolean sourcePhrase(List<String> query,List<String> words,BitSet fieldStarts,BitSet generated){
        if(query.isEmpty())return false;
        int[] prefix=new int[query.size()];
        for(int i=1,matched=0;i<query.size();i++){
            while(matched>0&&!query.get(i).equals(query.get(matched)))matched=prefix[matched-1];
            if(query.get(i).equals(query.get(matched)))matched++;
            prefix[i]=matched;
        }
        int matched=0;
        for(int i=0;i<words.size();i++){
            if((i&127)==0)cancelled();
            if(fieldStarts!=null&&fieldStarts.get(i))matched=0;
            if(generated!=null&&generated.get(i)){matched=0;continue;}
            String word=words.get(i);
            while(matched>0&&!word.equals(query.get(matched)))matched=prefix[matched-1];
            if(word.equals(query.get(matched)))matched++;
            if(matched==query.size())return true;
        }
        return false;
    }
    private static boolean assignRepair(int query,List<int[]> choices,int[] owners,int[] matches,boolean[] visited){
        for(int position:choices.get(query)){
            if(visited[position])continue;visited[position]=true;
            int owner=owners[position];
            if(owner<0||assignRepair(owner,choices,owners,matches,visited)){
                owners[position]=query;matches[query]=position;return true;
            }
        }
        return false;
    }
    /** Source fields supply independent lexical evidence, never a synthetic quoted sentence. */
    public static TextMatch compareFields(List<String> query,List<String> first,List<String> second,
                                           Map<String,List<String>> alternatives,Map<String,Double> weights){
        return compareFields(query,first,second,alternatives,weights,null,null);
    }
    static TextMatch compareFields(List<String> query,List<String> first,List<String> second,
                                   Map<String,List<String>> alternatives,Map<String,Double> weights,
                                   BitSet secondStarts,BitSet secondGenerated){
        List<String> combined=new ArrayList<>(first.size()+second.size()+1);
        combined.addAll(first);combined.add("\u0000");combined.addAll(second);
        BitSet starts=null,generated=null;int offset=first.size()+1;
        if(secondStarts!=null){
            starts=new BitSet();starts.set(offset);
            for(int i=secondStarts.nextSetBit(0);i>=0;i=secondStarts.nextSetBit(i+1))starts.set(offset+i);
        }
        if(secondGenerated!=null&&!secondGenerated.isEmpty()){
            generated=new BitSet();
            for(int i=secondGenerated.nextSetBit(0);i>=0;i=secondGenerated.nextSetBit(i+1))generated.set(offset+i);
        }
        TextMatch found=compare(query,combined,alternatives,weights,starts,generated);
        return new TextMatch(found.matched,found.total,found.exact,found.meaningfulMatched,found.meaningfulTotal,
            found.weightedCoverage,0,0,found.accepted,false,false,false,false,false,found.derived);
    }
    private static void addPosition(Map<String,ArrayDeque<Integer>> positions,List<String> words,int at){
        if((at&127)==0)cancelled();
        positions.computeIfAbsent(words.get(at),k->new ArrayDeque<>()).add(at);
    }
    /** Prefer a complete literal allocation from one original field over an artificial seam. */
    private static int[] originalFieldWindow(List<String> query,List<String> words,BitSet fieldStarts,BitSet generated){
        if(query.size()<2)return null;
        Map<String,Integer> required=new HashMap<>(),inside=new HashMap<>();
        for(String term:query)required.merge(term,1,Integer::sum);
        int matched=0,left=0,bestStart=-1,bestEnd=words.size();
        for(int right=0;right<words.size();right++){
            if((right&127)==0)cancelled();
            if(fieldStarts.get(right)){inside.clear();matched=0;left=right;}
            if(generated!=null&&generated.get(right)){inside.clear();matched=0;left=right+1;continue;}
            String word=words.get(right);int needed=required.getOrDefault(word,0);
            if(needed>0){int count=inside.merge(word,1,Integer::sum);if(count<=needed)matched++;}
            while(matched==query.size()&&left<=right){
                if(bestStart<0||right-left<bestEnd-bestStart){bestStart=left;bestEnd=right;}
                String removed=words.get(left++);int requiredCount=required.getOrDefault(removed,0);
                if(requiredCount>0){int before=inside.get(removed);inside.put(removed,before-1);if(before<=requiredCount)matched--;}
            }
        }
        return bestStart<0?null:new int[]{bestStart,bestEnd};
    }
    /** Linear minimum-window search, with duplicate query occurrences retained. */
    private static int[] exactWindow(List<String> query,List<String> words){
        if(query.size()<2)return null;
        Map<String,Integer> required=new HashMap<>(),available=new HashMap<>();
        for(String term:query)required.merge(term,1,Integer::sum);
        for(String word:words)if(required.containsKey(word))available.merge(word,1,Integer::sum);
        int target=0;
        for(Map.Entry<String,Integer> entry:required.entrySet()){
            int needed=Math.min(entry.getValue(),available.getOrDefault(entry.getKey(),0));
            entry.setValue(needed);target+=needed;
        }
        if(target==0)return null;
        Map<String,Integer> inside=new HashMap<>();int matched=0,left=0,bestStart=0,bestEnd=words.size();
        for(int right=0;right<words.size();right++){
            if((right&127)==0)cancelled();
            String word=words.get(right);int need=required.getOrDefault(word,0);
            if(need>0){int count=inside.merge(word,1,Integer::sum);if(count<=need)matched++;}
            while(matched==target&&left<=right){
                if(right-left<bestEnd-bestStart){bestStart=left;bestEnd=right;}
                String removed=words.get(left++);int requiredCount=required.getOrDefault(removed,0);
                if(requiredCount>0){int before=inside.get(removed);inside.put(removed,before-1);if(before<=requiredCount)matched--;}
            }
        }
        return new int[]{bestStart,bestEnd};
    }
    private static void cancelled(){if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();}
    private static double weight(String term,Map<String,Double> weights){
        return weights.getOrDefault(term,1.)*(COMMON.contains(term)?.3:1.);
    }
    /**
     * Adjacent transpositions, insertion/deletion and replacement; never repairs negation.
     * Only distances within limit are meaningful. A narrow dynamic-programming band and
     * three reused rows avoid a new array for every character of every vocabulary candidate.
     */
    public static int distance(String a,String b,int limit){
        if(a.equals(b))return 0;if(negative(a)||negative(b)||Math.abs(a.length()-b.length())>limit)return limit+1;
        if(a.isEmpty())return b.length();if(b.isEmpty())return a.length();
        if(a.length()<b.length()){String swap=a;a=b;b=swap;}
        int budget=Math.min(limit,a.length()),outside=budget+1,width=b.length();
        int[] prev=new int[width+1],prev2=new int[width+1],next=new int[width+1];
        Arrays.fill(prev,outside);Arrays.fill(prev2,outside);Arrays.fill(next,outside);
        for(int j=0;j<=Math.min(width,budget);j++)prev[j]=j;
        for(int i=1;i<=a.length();i++){
            int from=Math.max(1,i-budget),to=Math.min(width,i+budget);
            next[0]=i<=budget?i:outside;int minimum=next[0];
            if(from>1)next[from-1]=outside;
            for(int j=from;j<=to;j++){
                next[j]=Math.min(Math.min(next[j-1]+1,prev[j]+1),prev[j-1]+(a.charAt(i-1)==b.charAt(j-1)?0:1));
                if(i>1&&j>1&&a.charAt(i-1)==b.charAt(j-2)&&a.charAt(i-2)==b.charAt(j-1))
                    next[j]=Math.min(next[j],prev2[j-2]+1);
                minimum=Math.min(minimum,next[j]);
            }
            if(to<width)next[to+1]=outside;
            if(minimum>budget)return limit+1;
            int[] swap=prev2;prev2=prev;prev=next;next=swap;
        }
        return prev[width]<=budget?prev[width]:limit+1;
    }
    /** A lossy retrieval shadow only; it is never displayed as translated scripture. */
    public static String phonetic(String value){
        String roman=devanagari(value);String s=PHONETIC_MARKS.matcher(Normalizer.normalize(roman,Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
        if(!PHONETIC_LETTERS.matcher(s).matches())return "";
        s=s.replace("kh","k").replace("gh","g").replace("dh","z").replace("th","s").replace("sh","s")
            .replace('q','k').replace('j','z').replace('w','v');
        return PHONETIC_REPEATS.matcher(PHONETIC_VOWELS.matcher(s).replaceAll("")).replaceAll("$1");
    }
    public static List<String> phoneticTokens(String value){
        List<String> out=new ArrayList<>();for(String token:tokens(value)){
            if(token.startsWith("wa")&&token.length()>5)token=token.substring(2);
            String key=phonetic(token);if(key.length()>=2)out.add(key);
        }return out;
    }
    private static String devanagari(String value){
        StringBuilder out=new StringBuilder();String chars="कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसहज़फ़क़ग़";
        String[] sounds={"k","kh","g","gh","n","ch","ch","j","j","n","t","t","d","d","n","t","th","d","dh","n","p","f","b","b","m","y","r","l","v","sh","sh","s","h"};
        for(int cp:value.codePoints().toArray()){int index=chars.indexOf(cp);if(index>=0&&index<sounds.length)out.append(sounds[index]);else if(cp>=0x900&&cp<=0x97f){if(cp==0x902||cp==0x903)out.append('n');}else out.appendCodePoint(cp);}
        return out.toString();
    }
}
