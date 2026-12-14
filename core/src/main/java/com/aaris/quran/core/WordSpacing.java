package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/** Bounded, character-conserving Arabic spacing recall. Source text is never rewritten. */
public final class WordSpacing {
    public static final int MAX_CHARACTERS=96,MAX_WORDS=16,MAX_WORD_CHARACTERS=32,MAX_FORMS=4;
    private static final int BEAM=MAX_FORMS*2;
    private static final List<String> NEGATIVE_PREFIXES;
    static {
        List<String> prefixes=new ArrayList<>();
        for(String base:Arrays.asList("لا","لم","لن","ليس","ليست","غير","دون")){
            prefixes.add(base);prefixes.add("و"+base);prefixes.add("ف"+base);
        }
        prefixes.sort(Comparator.comparingInt(String::length).reversed().thenComparing(value->value));
        NEGATIVE_PREFIXES=Collections.unmodifiableList(prefixes);
    }
    private WordSpacing(){}

    public static final class Evidence {
        /** Normalized words from the proved source span; only for evidence/highlights. */
        public final String query;
        public final List<String> tokens;
        /** Half-open indices in the supplied normalized source-token list. */
        public final int start,end;
        private Evidence(List<String> words,int start,int end){
            tokens=Collections.unmodifiableList(new ArrayList<>(words));query=String.join(" ",tokens);
            this.start=start;this.end=end;
        }
    }
    private static final class Input {
        final List<String> words;final String compact;final boolean[] boundaries;
        Input(List<String> words){
            this.words=words;compact=String.join("",words);boundaries=new boolean[compact.length()+1];
            boundaries[0]=true;int position=0;
            for(String word:words){position+=word.length();boundaries[position]=true;}
        }
    }
    private static Input input(String value){
        if(value==null||value.length()>512)return null;
        List<String> words=TextMatch.tokens(value);
        if(words.isEmpty()||words.size()>MAX_WORDS)return null;
        int length=0;
        for(String word:words){
            length+=word.length();
            if(!word.codePoints().allMatch(cp->Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC))return null;
        }
        return length>=6&&length<=MAX_CHARACTERS?new Input(words):null;
    }
    private static void check(Runnable cancelled){
        if(Thread.currentThread().isInterrupted())throw new CancellationException("Spacing search interrupted");
        if(cancelled!=null)cancelled.run();
    }
    private static boolean boundary(String value,int offset){
        return offset==value.length()||offset==0||!Character.isLowSurrogate(value.charAt(offset));
    }

    /** At most 2,496 distinct terms, queried through the existing vocabulary primary key. */
    public static List<String> vocabularyCandidates(String value){return vocabularyCandidates(value,null);}
    public static List<String> vocabularyCandidates(String value,Runnable cancelled){
        check(cancelled);Input input=input(value);if(input==null)return Collections.emptyList();
        LinkedHashSet<String> out=new LinkedHashSet<>(input.words);
        addSubstrings(input.compact,out,cancelled);
        return Collections.unmodifiableList(new ArrayList<>(out));
    }
    /**
     * Negative attestation has its own per-token bound: surrounding noise cannot turn protection
     * off by exceeding the whole-phrase spacing budget. Only explicit protected prefixes qualify.
     */
    public static List<String> negativeVocabularyCandidates(String value,Runnable cancelled){
        check(cancelled);List<String> words=TextMatch.tokens(value);
        if(words.size()>MAX_WORDS)return Collections.emptyList();
        LinkedHashSet<String> out=new LinkedHashSet<>();
        for(String word:words){
            check(cancelled);
            if(word.length()>MAX_CHARACTERS||!word.codePoints().allMatch(cp->Character.isLetter(cp)
                    &&Character.UnicodeScript.of(cp)==Character.UnicodeScript.ARABIC))continue;
            for(String prefix:NEGATIVE_PREFIXES)if(word.startsWith(prefix)&&word.length()>=prefix.length()+2){
                out.add(word);addSubstrings(word,out,cancelled);break;
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(out));
    }
    private static void addSubstrings(String value,Set<String> out,Runnable cancelled){
        for(int start=0;start<value.length();start++){
            check(cancelled);if(!boundary(value,start))continue;
            for(int end=start+2;end<=Math.min(value.length(),start+MAX_WORD_CHARACTERS);end++)
                if(boundary(value,end))out.add(value.substring(start,end));
        }
    }

    /** A known lexical word is never relabeled as a hidden negative particle. */
    public static boolean hasJoinedNegative(String token,Predicate<String> known,Runnable cancelled){
        check(cancelled);return negativePrefix(token,known,cancelled)!=null;
    }
    /** A reader has the source words in view, so only look for an intact neighbor. */
    static boolean joinedNegativeInSource(String token,Predicate<String> present){
        if(token.length()<5||token.length()>MAX_CHARACTERS)return false;
        for(String prefix:NEGATIVE_PREFIXES)if(token.length()>=prefix.length()+3&&token.startsWith(prefix)
                &&present.test(token.substring(prefix.length()))&&!present.test(token))return true;
        return false;
    }
    private static String negativePrefix(String token,Predicate<String> known,Runnable cancelled){
        if(token==null||token.length()>MAX_CHARACTERS||known.test(token)||TextMatch.negative(token))return null;
        for(String prefix:NEGATIVE_PREFIXES){
            check(cancelled);
            if(token.startsWith(prefix)&&token.length()>=prefix.length()+2
                    &&segmentable(token.substring(prefix.length()),known,cancelled))return prefix;
        }
        return null;
    }
    private static boolean segmentable(String value,Predicate<String> known,Runnable cancelled){
        int[] count=new int[value.length()+1];Arrays.fill(count,MAX_WORDS+1);count[0]=0;
        for(int start=0;start<value.length();start++){
            check(cancelled);if(count[start]>=MAX_WORDS||!boundary(value,start))continue;
            for(int end=start+2;end<=Math.min(value.length(),start+MAX_WORD_CHARACTERS);end++){
                if(!boundary(value,end))continue;String word=value.substring(start,end);
                if(word.codePointCount(0,word.length())>=2&&known.test(word))count[end]=Math.min(count[end],count[start]+1);
            }
        }
        return count[value.length()]<=MAX_WORDS;
    }
    private static final class Path {
        final List<String> words;final int cost;final String text;
        Path(List<String> words,int cost){this.words=words;this.cost=cost;text=String.join(" ",words);}
    }
    private static final Comparator<Path> ORDER=Comparator.comparingInt((Path path)->path.cost)
        .thenComparingInt(path->path.words.size()).thenComparing(path->path.text);

    /**
     * Retain existing lexical words, allow joins of fragments, and split unknown joined words.
     * Every output character comes from the input; dictionary membership only supplies boundaries.
     */
    public static List<String> forms(String value,Predicate<String> known,Runnable cancelled){
        check(cancelled);Input input=input(value);if(input==null)return Collections.emptyList();
        int length=input.compact.length();boolean[] required=new boolean[length+1],forbidden=new boolean[length+1];
        int position=0;
        for(String word:input.words){
            check(cancelled);int end=position+word.length();
            if(TextMatch.negative(word)){required[position]=true;required[end]=true;}
            else if(known.test(word))for(int inside=position+1;inside<end;inside++)forbidden[inside]=true;
            else {
                String prefix=negativePrefix(word,known,cancelled);
                if(prefix!=null){required[position]=true;required[position+prefix.length()]=true;}
            }
            position=end;
        }
        int[] boundaryCount=new int[length+1];
        for(int i=1;i<=length;i++)boundaryCount[i]=boundaryCount[i-1]+(input.boundaries[i]?1:0);
        List<List<Path>> paths=new ArrayList<>();for(int i=0;i<=length;i++)paths.add(new ArrayList<>());
        paths.get(0).add(new Path(Collections.emptyList(),0));
        for(int start=0;start<length;start++){
            check(cancelled);if(paths.get(start).isEmpty())continue;
            for(int end=start+1;end<=Math.min(length,start+MAX_WORD_CHARACTERS);end++){
                if(end>start+1&&required[end-1])break;
                if(forbidden[end]||!boundary(input.compact,end))continue;
                String word=input.compact.substring(start,end);
                if(word.codePointCount(0,word.length())<2&&!(input.boundaries[start]&&input.boundaries[end]))continue;
                if(!known.test(word))continue;
                int cost=boundaryCount[end-1]-boundaryCount[start]+(end<length&&!input.boundaries[end]?1:0);
                List<Path> destination=paths.get(end);
                for(Path path:paths.get(start)){
                    if(path.words.size()>=MAX_WORDS)continue;
                    List<String> words=new ArrayList<>(path.words);words.add(word);
                    Path next=new Path(words,path.cost+cost);
                    boolean duplicate=false;for(Path previous:destination)if(previous.text.equals(next.text)){duplicate=true;break;}
                    if(!duplicate)destination.add(next);
                }
                destination.sort(ORDER);
                if(destination.size()>BEAM)destination.subList(BEAM,destination.size()).clear();
            }
        }
        List<String> out=new ArrayList<>();String original=String.join(" ",input.words);
        for(Path path:paths.get(length))if(!path.text.equals(original)){
            out.add(path.text);if(out.size()==MAX_FORMS)break;
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Final proof is against complete contiguous source words, not the speculative dictionary
     * segmentation. Negative occurrences must have their own witnesses inside that same span.
     */
    public static Evidence find(String original,List<String> source,Predicate<String> known,Runnable cancelled){
        check(cancelled);Input input=input(original);if(input==null)return null;
        List<String> negatives=new ArrayList<>();
        for(String word:input.words){
            if(TextMatch.negative(word))negatives.add(word);
            else {String prefix=negativePrefix(word,known,cancelled);if(prefix!=null)negatives.add(prefix);}
        }
        for(int start=0;start<source.size();start++){
            check(cancelled);int used=0;
            for(int end=start;end<source.size()&&end-start<MAX_WORDS;end++){
                String word=source.get(end);
                if(word.isEmpty()||!input.compact.startsWith(word,used))break;
                used+=word.length();
                if(used==input.compact.length()){
                    List<String> span=source.subList(start,end+1);
                    if(!span.equals(input.words)){
                        TextMatch polarity=TextMatch.compare(negatives,span,Collections.emptyMap(),Collections.emptyMap());
                        if(negatives.isEmpty()||polarity.accepted&&polarity.matched==negatives.size())
                            return new Evidence(span,start,end+1);
                    }
                    break;
                }
            }
        }
        return null;
    }
}
