package com.aaris.quran;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import com.aaris.quran.core.SourceText;
import com.aaris.quran.core.TextMatch;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** Highlights only attested original characters, never guessed translation/root offsets. */
final class SearchHighlights {
    private static final int SNIPPET_WORDS=24,SNIPPET_CODE_POINTS=240;
    private static final int CONTEXT_BEFORE=2,CONTEXT_AFTER=6;
    private SearchHighlights() { }
    /** One immutable query plan can serve every card in a result page. */
    static final class Query {
        final String text;
        private final List<String> words;
        private final Set<String> keys;
        Query(String text){
            this.text=text==null?"":text;
            words=TextMatch.tokens(this.text);keys=new HashSet<>(words);
        }
    }
    static CharSequence marked(String original,String query,int color) {
        return marked(original,query,color,false);
    }
    static CharSequence marked(String original,String query,int color,boolean contiguous) {
        if(original==null||original.isEmpty())return "";
        List<String> words=TextMatch.tokens(query);
        Set<String> keys=new HashSet<>(words);
        if(keys.isEmpty())return original;
        SourceText source=new SourceText(original);
        int[] span=contiguous?contiguousSpan(source,words):null;
        if(contiguous&&span==null)return original;
        SpannableString marked=null;
        int previousCodePoint=0,previousUtf16=0,index=0;
        for(SourceText.Token token:source.tokens) {
            // Advance from the previous source token, not from offset zero for every word.
            // The latter is quadratic on long vocalized Hadith and splits surrogate offsets
            // if somebody replaces code-point arithmetic with a raw char-index shortcut.
            int start=original.offsetByCodePoints(previousUtf16,token.start-previousCodePoint);
            int end=original.offsetByCodePoints(start,token.end-token.start);
            previousCodePoint=token.end;previousUtf16=end;
            if((span==null||index>=span[0]&&index<=span[1])&&keys.contains(TextMatch.normalize(token.key))){
                if(marked==null)marked=new SpannableString(original);
                marked.setSpan(new BackgroundColorSpan(color),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            index++;
        }
        return marked==null?original:marked;
    }
    static String snippet(String original,String query) {
        return snippet(original,query,false);
    }
    static String snippet(String original,String query,boolean contiguous) {
        if(original==null||original.isEmpty())return "";
        return excerptRange(original,new Query(query),contiguous).text();
    }
    /**
     * Clip highlights from the witnessed full source, rather than searching the shortened
     * preview again. A long repaired phrase may extend beyond the preview's word budget.
     */
    static CharSequence preview(String original,String query,int color,boolean contiguous) {
        return preview(original,new Query(query),color,contiguous);
    }
    static CharSequence preview(String original,Query query,int color,boolean contiguous) {
        if(original==null||original.isEmpty())return "";
        Excerpt range=excerptRange(original,query,contiguous);String text=range.text();
        if(range.keys.isEmpty()||contiguous&&range.witness==null)return text;
        SpannableString marked=null;int previousCodePoint=0,previousUtf16=0,index=0;
        int omittedPrefix=range.start>0?2:0;
        for(SourceText.Token token:range.source.tokens){
            int start=original.offsetByCodePoints(previousUtf16,token.start-previousCodePoint);
            int end=original.offsetByCodePoints(start,token.end-token.start);
            previousCodePoint=token.end;previousUtf16=end;
            if(start>=range.end)break;
            if(start>=range.start&&end<=range.end
                    &&(range.witness==null||index>=range.witness[0]&&index<=range.witness[1])
                    &&range.keys.contains(TextMatch.normalize(token.key))){
                if(marked==null)marked=new SpannableString(text);
                marked.setSpan(new BackgroundColorSpan(color),omittedPrefix+start-range.start,
                    omittedPrefix+end-range.start,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            index++;
        }
        return marked==null?text:marked;
    }
    private static final class Excerpt {
        final SourceText source;final Set<String> keys;final int[] witness;final int start,end;
        Excerpt(SourceText source,Set<String> keys,int[] witness,int start,int end){
            this.source=source;this.keys=keys;this.witness=witness;this.start=start;this.end=end;
        }
        String text(){return (start>0?"… ":"")+source.original.substring(start,end)+(end<source.original.length()?" …":"");}
    }
    private static Excerpt excerptRange(String original,Query query,boolean contiguous){
        SourceText source=new SourceText(original);
        List<String> queryWords=query.words;
        Set<String> keys=query.keys;
        if(source.tokens.isEmpty())return new Excerpt(source,keys,null,0,original.length());
        // Query order does not affect the excerpt. Normalize every original token once,
        // then find the most distinct query words inside a bounded, compact source window.
        String[] hits=contiguous?null:new String[source.tokens.size()];
        for(int i=0;hits!=null&&i<hits.length;i++){
            String key=TextMatch.normalize(source.tokens.get(i).key);
            if(keys.contains(key))hits[i]=key;
        }
        Map<String,Integer> counts=new HashMap<>();
        ArrayDeque<Integer> positions=new ArrayDeque<>();
        int first=0,last=0,best=0,bestSpan=Integer.MAX_VALUE,bestCharacters=Integer.MAX_VALUE;
        int[] witnessed=contiguous?contiguousSpan(source,queryWords):null;
        if(witnessed!=null){
            // Even when the complete witnessed phrase is too long for a card, start at
            // that phrase. Falling back to the opening sanad hides the actual evidence.
            first=witnessed[0];last=first;best=keys.size();
            while(last<witnessed[1]&&fits(source,first,last+1))last++;
        }
        for(int i=0;!contiguous&&i<source.tokens.size();i++) {
            if(hits[i]==null)continue;
            counts.put(hits[i],counts.getOrDefault(hits[i],0)+1);positions.addLast(i);
            while(positions.size()>1&&!fits(source,positions.peekFirst(),i))removeFirst(positions,counts,hits);
            // Earlier repeated occurrences add no coverage and can hide the useful passage.
            while(positions.size()>1&&counts.get(hits[positions.peekFirst()])>1)removeFirst(positions,counts,hits);
            int span=positions.peekLast()-positions.peekFirst()+1;
            int characters=source.tokens.get(i).end-source.tokens.get(positions.peekFirst()).start;
            if(counts.size()>best||counts.size()==best&&(span<bestSpan||span==bestSpan&&characters<bestCharacters)){
                best=counts.size();bestSpan=span;bestCharacters=characters;
                first=positions.peekFirst();last=i;
            }
        }
        if(best==0){
            // A root, translation, or spelling match has no attested literal highlight.
            // Fall back to an honest opening excerpt instead of guessing source offsets.
            while(last+1<source.tokens.size()&&fits(source,0,last+1))last++;
        }else{
            int anchor=first;
            for(int n=0;n<CONTEXT_BEFORE&&first>0;n++){
                if(!fits(source,first-1,last)||source.tokens.get(anchor).start-source.tokens.get(first-1).start>48)break;
                first--;
            }
            for(int n=0;n<CONTEXT_AFTER&&last+1<source.tokens.size();n++){
                if(!fits(source,first,last+1))break;
                last++;
            }
            // A one-token soft-budget exception keeps a source's adjacent negation from
            // disappearing at either excerpt edge. The original token is copied verbatim.
            if(first>0&&negativeEdge(source.tokens.get(first-1).key))first--;
            if(last+1<source.tokens.size()&&negativeEdge(source.tokens.get(last+1).key))last++;
        }
        // Convert only the final code-point boundaries. Whole source tokens include their
        // combining marks; punctuation between them and source-edge punctuation stay intact.
        int start=first==0?0:original.offsetByCodePoints(0,source.tokens.get(first).start);
        int end=last==source.tokens.size()-1?original.length():original.offsetByCodePoints(0,source.tokens.get(last).end);
        return new Excerpt(source,keys,witnessed,start,end);
    }
    /** Repaired spacing evidence must point to the same ordered source phrase, not a nearby bag of words. */
    private static int[] contiguousSpan(SourceText source,List<String> query){
        if(query.isEmpty()||query.size()>source.tokens.size())return null;
        // KMP keeps pasted/repeated phrases linear in source + query tokens. Restarting
        // at each source word repeatedly compared a long shared prefix on the UI thread.
        int[] prefix=new int[query.size()];
        for(int i=1,j=0;i<query.size();i++){
            while(j>0&&!query.get(i).equals(query.get(j)))j=prefix[j-1];
            if(query.get(i).equals(query.get(j)))j++;
            prefix[i]=j;
        }
        for(int i=0,matched=0;i<source.tokens.size();i++){
            String word=TextMatch.normalize(source.tokens.get(i).key);
            while(matched>0&&!word.equals(query.get(matched)))matched=prefix[matched-1];
            if(word.equals(query.get(matched)))matched++;
            if(matched==query.size())return new int[]{i-query.size()+1,i};
        }
        return null;
    }
    private static boolean fits(SourceText source,int first,int last){
        return last-first+1<=SNIPPET_WORDS&&source.tokens.get(last).end-source.tokens.get(first).start<=SNIPPET_CODE_POINTS;
    }
    private static boolean negativeEdge(String token){
        String key=TextMatch.normalize(token);
        return TextMatch.negative(key)||key.length()>1&&(key.charAt(0)=='و'||key.charAt(0)=='ف')&&TextMatch.negative(key.substring(1));
    }
    private static void removeFirst(ArrayDeque<Integer> positions,Map<String,Integer> counts,String[] hits){
        String key=hits[positions.removeFirst()];int remaining=counts.get(key)-1;
        if(remaining==0)counts.remove(key);else counts.put(key,remaining);
    }
}
