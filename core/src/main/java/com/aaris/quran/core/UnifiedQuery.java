package com.aaris.quran.core;

import java.util.*;

/** One search box; explicit references and unambiguous requests select a corpus before retrieval. */
public final class UnifiedQuery {
    public static final int ALL=0,QURAN=1,HADITH=2;
    private static final Set<String> QURAN_REQUEST_WORDS=new HashSet<>(Arrays.asList(
        "आयत","आयतें","आयतों","कुरान","क़ुरआन","क़ुरान","ayat","ayaat","ayah","ayahs",
        "verse","verses","quran","اية","ايات","ايت","قران","القران"));
    private static final Set<String> HADITH_REQUEST_WORDS=new HashSet<>(Arrays.asList(
        "हदीस","हदीसें","हदीसों","hadith","hadiths","hadees","hadeeth","حديث","احاديث"));
    public final boolean quran,hadith;
    public final String quranText;
    public final HadithQuery hadithQuery;
    public final QuranReference quranReference;
    private UnifiedQuery(boolean quran,boolean hadith,String text,HadithQuery query,QuranReference reference){
        this.quran=quran;this.hadith=hadith;quranText=text;hadithQuery=query;quranReference=reference;
    }
    public static UnifiedQuery parse(String raw,int scope){
        String text=raw==null?"":raw.trim();
        // A long paste is free-text evidence, not a reference parser problem. Route it without
        // normalizing the entire paragraph on the UI thread; each corpus performs bounded
        // background LongQuery planning.
        if(text.length()>LongQuery.SHORT_CHARS){
            HadithQuery h=HadithQuery.parse("");
            QuranReference reference=QuranReference.parse(null);
            if(scope==QURAN)return new UnifiedQuery(true,false,text,h,reference);
            if(scope==HADITH)return new UnifiedQuery(false,true,text,h,reference);
            return new UnifiedQuery(true,true,text,h,reference);
        }
        QuranReference reference=QuranReference.parse(text);
        String q=Arabic.asciiDigits(text).replace('：',':')
            .replaceFirst("(?iu)^(?:quran|qur['’]an|कुरान|क़ुरआन|कुरआन|क़ुरान|قرآن|القرآن)(?=[\\s\\p{Z}:])[\\s\\p{Z}]*:?[\\s\\p{Z}]*","");
        // Keep incomplete/invalid syntax intact so the retrieval engine can also abstain. For
        // example stripping "Quran" from "Quran 25" would turn it into ordinary numeric text.
        String quranText=reference.isValid()?reference.canonical:reference.isReference()?text:q;

        HadithQuery h=HadithQuery.parse(text);
        if(scope==QURAN)return new UnifiedQuery(true,false,quranText,h,reference);
        if(scope==HADITH)return new UnifiedQuery(false,true,quranText,h,reference);
        if(reference.isReference())return new UnifiedQuery(true,false,quranText,h,reference);
        if(h.isHadithIntent())return new UnifiedQuery(false,true,quranText,h,reference);
        int requested=requestedCorpus(text);
        if(requested==QURAN)return new UnifiedQuery(true,false,quranText,h,reference);
        if(requested==HADITH)return new UnifiedQuery(false,true,quranText,h,reference);
        return new UnifiedQuery(true,true,quranText,h,reference);
    }

    /** A removed corpus noun plus an explicit instruction can narrow ALL; prose cannot. */
    private static int requestedCorpus(String text){
        if(quoted(text))return ALL;
        List<String> tokens=TextMatch.tokens(text);
        if(tokens.size()>LongQuery.SHORT_TOKENS)return ALL;
        boolean quran=false,hadith=false;
        for(String token:tokens){
            // Do not reinterpret a negative source filter or guess whether a negative belongs
            // to the instruction or the remembered wording. Both source lanes remain available.
            if(TextMatch.negative(token))return ALL;
            quran|=QURAN_REQUEST_WORDS.contains(token);hadith|=HADITH_REQUEST_WORDS.contains(token);
        }
        if(quran==hadith)return ALL;
        boolean instruction=false;
        for(int i=0;i<tokens.size();i++)if(MeaningSearch.requestAction(tokens.get(i))){
            String previous=i>0?tokens.get(i-1):"",next=i+1<tokens.size()?tokens.get(i+1):"";
            boolean start=i==0||i==1&&(polite(previous)||source(previous));
            boolean end=i==tokens.size()-1||i==tokens.size()-2&&polite(next);
            if(start||end){instruction=true;break;}
        }
        if(!instruction)return ALL;
        List<String> retained=MeaningSearch.requestTokens(tokens);
        if(retained.equals(tokens))return ALL;
        Set<String> family=quran?QURAN_REQUEST_WORDS:HADITH_REQUEST_WORDS;
        int before=0,after=0;
        for(String token:tokens)if(family.contains(token))before++;
        for(String token:retained)if(family.contains(token))after++;
        return before>after?(quran?QURAN:HADITH):ALL;
    }

    private static boolean source(String token){return QURAN_REQUEST_WORDS.contains(token)||HADITH_REQUEST_WORDS.contains(token);}
    private static boolean polite(String token){return "please".equals(token)||"कृपया".equals(token)||"मुझे".equals(token)||"mujhe".equals(token);}
    private static boolean quoted(String text){
        for(char[] pair:new char[][]{{'"','"'},{'“','”'},{'‘','’'},{'«','»'},{'„','“'}}){
            int open=text.indexOf(pair[0]);if(open>=0&&text.indexOf(pair[1],open+1)>open)return true;
        }
        // Apostrophes inside don't / Qur'an are words, while a quoted source phrase is literal.
        boolean open=false;
        for(int i=0;i<text.length();i++)if(text.charAt(i)=='\''){
            if(open&&(i+1==text.length()||!Character.isLetterOrDigit(text.charAt(i+1))))return true;
            if(i==0||!Character.isLetterOrDigit(text.charAt(i-1)))open=true;
        }
        return false;
    }
}
