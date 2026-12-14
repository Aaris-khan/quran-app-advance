package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Pronunciation is a retrieval aid, never literal quotation evidence. Consonant keys recall
 * candidates; vowel-preserving forms decide their quality. All strings are search shadows.
 */
public final class Pronunciation {
    private Pronunciation() {}
    private static final Pattern COMBINING_MARKS=Pattern.compile("\\p{M}+");
    private static final Pattern APOSTROPHES=Pattern.compile("['’ʻʿʾ]");
    private static final Pattern LATIN_WORD=Pattern.compile("[a-z]+");
    private static final Pattern REPEATED_LETTERS=Pattern.compile("(.)\\1+");
    private static final Set<String> PARTICLES=new HashSet<>(Arrays.asList(
        "al","l","ar","as","ash","at","ath","ad","an","az","wa","wal","fa","fal","bi","li"));
    private static final Set<String> NEGATIVES=new HashSet<>(Arrays.asList("la","lam","lan","laysa","laysat"));
    public static boolean isNegation(String token){return NEGATIVES.contains(token);}

    public static List<String> forms(String input){
        return forms(input,false);
    }
    public static List<String> sourceForms(String input){
        return forms(input,true);
    }
    private static List<String> forms(String input,boolean source){
        if(input==null||input.isEmpty())return Collections.emptyList();
        String roman=input.codePoints().anyMatch(cp->Character.UnicodeScript.of(cp)==Character.UnicodeScript.DEVANAGARI)
            ?MeaningSearch.romanizeHindi(input):input;
        roman=APOSTROPHES.matcher(COMBINING_MARKS.matcher(Normalizer.normalize(roman,Normalizer.Form.NFD))
            .replaceAll("")).replaceAll("").toLowerCase(Locale.ROOT);
        List<String> out=new ArrayList<>();
        for(String raw:Arabic.tokens(roman)){
            if(raw.length()>128||!LATIN_WORD.matcher(raw).matches()||PARTICLES.contains(raw))continue;
            // Only attested negative particles admit a joined source conjunction. Never
            // remove a lexical "wa" from wahidan/walidun or arbitrary remembered words.
            if(source&&raw.length()>2&&(raw.startsWith("wa")||raw.startsWith("fa"))&&NEGATIVES.contains(raw.substring(2)))raw=raw.substring(2);
            if(NEGATIVES.contains(raw)){out.add(raw);continue;}
            String form=raw.replace("kh","k").replace("gh","g").replace("dh","z")
                .replace("th","s").replace("sh","s").replace('q','k').replace('j','z').replace('w','v')
                .replace("ee","i").replace("oo","u").replace("ay","ai");
            form=REPEATED_LETTERS.matcher(form).replaceAll("$1");
            // Final short case vowels in the archived word transliteration are optional in speech.
            // Keep all interior vowels: rahman / rahimin and rahim / arham must stay distinct.
            if(form.length()>3&&"aiu".indexOf(form.charAt(form.length()-1))>=0)form=form.substring(0,form.length()-1);
            if(TextMatch.phonetic(form).length()>=2)out.add(form);
        }
        return Collections.unmodifiableList(out);
    }

    public static List<String> keys(List<String> forms){
        List<String> out=new ArrayList<>(forms.size());for(String form:forms)out.add(TextMatch.phonetic(form));return out;
    }

    /** Joined pronunciation still has to account for the vowels of both adjacent
     * words. The indexed source drops short final case vowels and the article. */
    static TextMatch joinedPair(String typed,String left,String right){
        if(NEGATIVES.contains(left)||NEGATIVES.contains(right))return null;
        String combined=left+right;
        if(Math.abs(combined.length()-typed.length())>2)return null;
        double cost=distance(typed,combined);
        return cost<=1.1?TextMatch.pronunciation(1,1,1.-cost/typed.length(),1.,1.).withSpacingRepair():null;
    }

    /** One query, reused over candidates; recurring source words share their comparison work. */
    public static final class Matcher {
        public final List<String> query;
        private final List<String> keys;
        private final int[] order;
        private final Map<String,double[]> qualities=new HashMap<>();

        public Matcher(String original){
            query=forms(original);keys=keys(query);
            List<Integer> sorted=new ArrayList<>();for(int i=0;i<query.size();i++)sorted.add(i);
            sorted.sort(Comparator.comparing((Integer i)->query.get(i)).thenComparingInt(i->i));
            order=new int[sorted.size()];for(int i=0;i<order.length;i++)order[i]=sorted.get(i);
        }

        public TextMatch compare(List<String> words){
            int n=query.size(),m=words.size();
            if(n==0||m==0)return TextMatch.pronunciation(0,n,0,0,0);
            double[][] quality=new double[n][m];boolean any=false;
            for(int j=0;j<m;j++){
                double[] values=qualities.computeIfAbsent(words.get(j),this::quality);
                for(int i=0;i<n;i++){quality[i][j]=values[order[i]];any|=quality[i][j]>0;}
            }
            if(!any)return TextMatch.pronunciation(0,n,0,0,0);
            if(n==2)allowAnchoredTypo(words,quality);
            // Maximum-cardinality, then maximum-quality assignment. A source word can satisfy
            // only one remembered token. Sorting rows makes recall independent of query order.
            int columns=m+n;double[] u=new double[n+1],v=new double[columns+1];
            int[] p=new int[columns+1],way=new int[columns+1];
            for(int i=1;i<=n;i++){
                p[0]=i;int j0=0;double[] minimum=new double[columns+1];Arrays.fill(minimum,Double.POSITIVE_INFINITY);
                boolean[] used=new boolean[columns+1];
                do{
                    used[j0]=true;int i0=p[j0],j1=0;double delta=Double.POSITIVE_INFINITY;
                    for(int j=1;j<=columns;j++)if(!used[j]){
                        double q=j<=m?quality[i0-1][j-1]:0;
                        double cost=(q>0?-(n+1+q):0)-u[i0]-v[j];
                        if(cost<minimum[j]){minimum[j]=cost;way[j]=j0;}
                        if(minimum[j]<delta){delta=minimum[j];j1=j;}
                    }
                    for(int j=0;j<=columns;j++)if(used[j]){u[p[j]]+=delta;v[j]-=delta;}else minimum[j]-=delta;
                    j0=j1;
                }while(p[j0]!=0);
                do{int j1=way[j0];p[j0]=p[j1];j0=j1;}while(j0!=0);
            }
            int[] positions=new int[n];Arrays.fill(positions,-1);int matched=0;double totalQuality=0;
            for(int j=1;j<=m;j++)if(p[j]>0&&quality[p[j]-1][j-1]>0){
                positions[order[p[j]-1]]=j-1;matched++;totalQuality+=quality[p[j]-1][j-1];
            }
            int first=Integer.MAX_VALUE,last=-1,previous=-1,ordered=0;
            for(int position:positions)if(position>=0){
                if(position>previous)ordered++;previous=position;first=Math.min(first,position);last=Math.max(last,position);
            }
            boolean negativesPresent=true;for(int i=0;i<n;i++)if(NEGATIVES.contains(query.get(i))&&positions[i]<0)negativesPresent=false;
            return TextMatch.pronunciation(matched,n,totalQuality/n,matched==0?0:(double)ordered/matched,
                matched==0?0:(double)matched/(last-first+1),negativesPresent);
        }

        /** A single mistyped consonant can change the retrieval key entirely.
         * Only a strong adjacent source form in this document can restore it.
         * Never put this context-dependent evidence in the per-word cache. */
        private void allowAnchoredTypo(List<String> words,double[][] quality){
            for(int row=0;row<2;row++){
                int q=order[row];
                String typed=query.get(q),anchor=query.get(1-q);
                if(typed.length()<4||anchor.length()<4||typed.equals(anchor)
                        ||NEGATIVES.contains(typed)||NEGATIVES.contains(anchor))continue;
                for(int start=0;start+1<words.size();start++){
                    int i=start+q;
                    if(quality[row][i]>0)continue;
                    String neighbor=words.get(start+1-q);
                    // Hindi romanization may supply an extra inherent vowel. Check
                    // the original cached quality so one repair cannot license another.
                    if(qualities.get(neighbor)[1-q]<.90||!keys.get(1-q).equals(TextMatch.phonetic(neighbor)))continue;
                    String source=words.get(i);
                    if(source.length()<4||NEGATIVES.contains(source)
                            ||TextMatch.distance(keys.get(q),TextMatch.phonetic(source),1)!=1)continue;
                    double difference=distance(typed,source);
                    if(difference<=1.55)quality[row][i]=1.-difference/Math.max(typed.length(),source.length());
                }
            }
        }

        private double[] quality(String word){
            double[] out=new double[query.size()];String key=TextMatch.phonetic(word);
            for(int i=0;i<query.size();i++){
                if(NEGATIVES.contains(query.get(i))||NEGATIVES.contains(word)){
                    if(query.get(i).equals(word))out[i]=1;
                    continue;
                }
                String queryKey=keys.get(i);
                boolean sameKey=queryKey.equals(key);
                if(!sameKey&&(query.size()<3||Math.min(queryKey.length(),key.length())<3||TextMatch.distance(queryKey,key,1)>1))continue;
                double similarity=1-distance(query.get(i),word)/Math.max(query.get(i).length(),word.length());
                if(similarity>=(query.size()==1?.85:.68))out[i]=similarity;
            }
            return out;
        }
    }

    private static boolean vowel(char c){return "aeiou".indexOf(c)>=0;}
    private static double distance(String a,String b){
        if(a.equals(b))return 0;
        double[] previous=new double[b.length()+1];
        for(int j=1;j<=b.length();j++)previous[j]=previous[j-1]+(vowel(b.charAt(j-1))?.55:1);
        for(int i=1;i<=a.length();i++){
            double[] next=new double[b.length()+1];char left=a.charAt(i-1);
            next[0]=previous[0]+(vowel(left)?.55:1);
            for(int j=1;j<=b.length();j++){
                char right=b.charAt(j-1);double change=left==right?0:vowel(left)&&vowel(right)?.5:1;
                next[j]=Math.min(previous[j]+(vowel(left)?.55:1),Math.min(next[j-1]+(vowel(right)?.55:1),previous[j-1]+change));
            }
            previous=next;
        }
        return previous[b.length()];
    }
}
