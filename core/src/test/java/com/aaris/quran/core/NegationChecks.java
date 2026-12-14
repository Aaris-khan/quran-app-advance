package com.aaris.quran.core;

import java.util.*;

/** Explicit lexical polarity guards; these fixtures do not claim sentence interpretation. */
public final class NegationChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static TextMatch compare(String query,String source,Map<String,List<String>> alternatives){
        return TextMatch.compare(TextMatch.tokens(query),TextMatch.tokens(source),alternatives,Collections.emptyMap());
    }
    private static Map<String,List<String>> aliases(String query){
        Map<String,List<String>> result=new HashMap<>();
        for(String token:TextMatch.tokens(query))result.put(token,MeaningSearch.alternatives(token));
        return result;
    }
    private static SearchEngine.Document fixture(int number,String hints){
        String source="مصدر اختباري "+number;
        return new SearchEngine.Document(new Ayah(2,number,source,References.sha256(source),number-1),hints,"");
    }
    public static int run(){
        checks=0;
        for(String raw:Arrays.asList("don't","DON'T","don’t","DONT","न","ना","نہیں","نہيں","نهيں")){
            List<String> tokens=TextMatch.tokens(raw);
            check(tokens.size()==1&&TextMatch.negative(tokens.get(0)),"A normalized explicit negative is unprotected: "+raw);
            String query=raw+" alpha beta";
            TextMatch original=compare(query,query,Collections.emptyMap());
            check(original.accepted&&original.phrase&&original.exact==3&&original.matched==3,
                "A protected negative damaged its exact original quotation: "+raw);
            check(!compare(query,"alpha beta",aliases(query)).accepted,
                "Dropping an explicit negative admitted a positive partial result: "+raw);
            check(MeaningSearch.requestTokens(TextMatch.tokens("find verses about "+query)).contains(tokens.get(0)),
                "An explicit request discarded its negative token: "+raw);
        }
        check(TextMatch.distance("dont","done",1)>1,"An English negative was repaired into a positive source word");
        check(TextMatch.distance("न","ना",1)>1,"Different explicit negatives require a curated witness, not spelling repair");

        for(String query:Arrays.asList("don't alpha beta","DONT alpha beta","don’t alpha beta","न alpha beta","ना alpha beta","نہیں alpha beta")){
            TextMatch bridged=compare(query,"not alpha beta",aliases(query));
            check(bridged.accepted&&bridged.matched==3&&bridged.exact==2&&!bridged.phrase,
                "A closed negative alias lost its source witness or claimed literal equivalence: "+query);
        }
        Map<String,List<String>> unsafe=new HashMap<>();unsafe.put("dont",Arrays.asList("done","not"));
        check(!compare("dont alpha beta","done alpha beta",unsafe).accepted,
            "Even a supplied alias cannot satisfy a negative with a positive word");
        String repeated="dont dont alpha beta";
        check(!compare(repeated,"not alpha beta",aliases(repeated)).accepted,
            "One negative occurrence cannot satisfy two original query occurrences");
        check(compare(repeated,"not not alpha beta",aliases(repeated)).accepted,
            "Two separate negative witnesses were incorrectly rejected");
        for(String query:Arrays.asList("न alpha beta","ना alpha beta"))
            check(compare(query,"नहीं alpha beta",aliases(query)).accepted,
                "A Hindi negative lost its explicit Hindi source witness: "+query);

        for(String particle:Arrays.asList("لا","ولا","فلا","لم","ولم","فلم","لن","ولن","فلن","ليس","فليس","وليست","غير","دون")){
            String query=particle+" تفعل هذا";
            check(compare(query,query,Collections.emptyMap()).phrase,"An existing Arabic negative lost its literal quotation: "+particle);
            check(!compare(query,"تفعل هذا",Collections.emptyMap()).accepted,
                "An existing Arabic negative was dropped from a positive source: "+particle);
        }
        check(compare("لا تقتلوا انفسكم","ولا تقتلوا انفسكم",Collections.emptyMap()).accepted,
            "The attested Arabic conjunction family lost its negative witness");
        check(!compare("لا تقتلوا انفسكم","لم تقتلوا انفسكم",Collections.emptyMap()).accepted,
            "Different Arabic negative particles were conflated");

        SearchEngine engine=new SearchEngine(Arrays.asList(
            fixture(1,"do not kill yourselves"),fixture(2,"kill yourselves done"),fixture(3,"don't kill yourselves"),
            fixture(4,"न अपने आपको मारो"),fixture(5,"अपने आपको मारो"),fixture(6,"ना अपने आपको मारो")));
        for(String query:Arrays.asList("don't kill yourselves","DON’T kill yourselves","DONT kill yourselves")){
            List<SearchEngine.Result> hits=engine.search(query,20).results;
            check(hits.stream().anyMatch(hit->hit.ayah.number==1),"A contraction lost explicit source not: "+query);
            check(hits.stream().noneMatch(hit->hit.ayah.number==2),"The engine repaired a contraction into done: "+query);
            check(!hits.isEmpty()&&hits.get(0).ayah.number==3&&hits.get(0).match.phrase&&!hits.get(0).meaning,
                "An original contraction quotation must outrank a semantic negative alias: "+query);
        }
        for(String query:Arrays.asList("न अपने आपको मारो","ना अपने आपको मारो")){
            List<SearchEngine.Result> hits=engine.search(query,20).results;
            check(hits.stream().noneMatch(hit->hit.ayah.number==5),"A Hindi negative query admitted the positive-only source: "+query);
            check(!hits.isEmpty()&&hits.get(0).match.phrase&&hits.get(0).match.exact==4,
                "A Hindi negative's exact original quotation disappeared: "+query);
        }
        SearchEngine urdu=new SearchEngine(Arrays.asList(fixture(1,"نہیں alpha beta"),
            fixture(2,"alpha beta"),fixture(3,"نهيں alpha beta")));
        for(String query:Arrays.asList("نہیں alpha beta","نہيں alpha beta","نهيں alpha beta")){
            List<SearchEngine.Result> hits=urdu.search(query,20).results;
            check(hits.stream().noneMatch(hit->hit.ayah.number==2),
                "Canonical Urdu negation admitted a positive-only source: "+query);
            check(!hits.isEmpty()&&hits.get(0).match.phrase&&hits.get(0).match.exact==3,
                "Canonical Urdu negation lost its original literal negative source witness: "+query);
        }
        for(String query:Arrays.asList("prayer dont","न नमाज","ना सब्र"))
            check(!HadithTopicQuery.plan(query).eligible,"A noun-topic lane cannot assert a negative query: "+query);
        return checks;
    }
    public static void main(String[] args){System.out.println("Explicit negation checks: "+run()+" passed");}
}
