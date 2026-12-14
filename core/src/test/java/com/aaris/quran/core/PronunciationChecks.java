package com.aaris.quran.core;

import java.util.*;

/** Behavioral regressions for live cross-script ranking failures; fixtures are not app content. */
final class PronunciationChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    static int run(){
        checks=0;
        List<String> direct=Pronunciation.sourceForms("al-raḥmāni l-raḥīmi");
        List<String> collision=Pronunciation.sourceForms("arḥamu l-rāḥimīna");
        for(String query:Arrays.asList("rahman rahim","rahim rahman","rahmaan raheem","रहमान रहीम")){
            Pronunciation.Matcher matcher=new Pronunciation.Matcher(query);
            TextMatch wanted=matcher.compare(direct),other=matcher.compare(collision);
            check(wanted.accepted&&wanted.matched==2,"Remembered pronunciation lost its direct source: "+query);
            check(wanted.pronunciation&&wanted.exact==0&&!wanted.phrase,"Lossy sound keys became literal quotation evidence");
            check(!wanted.explanation().contains("Exact phrase")&&!wanted.explanation().contains("2 exact"),"Pronunciation explanation claims exact wording");
            check(!other.accepted||TextMatch.compareRank(wanted,other)<0,"Vowel collision displaced the intended words");
        }
        check(!new Pronunciation.Matcher("rahman rahman").compare(Pronunciation.sourceForms("al-rahmani")).accepted,
            "One spoken/source word satisfied a repeated query twice");
        for(String query:Arrays.asList("rahman rakim","रहमान रहीन","rahnan raheem")){
            Pronunciation.Matcher matcher=new Pronunciation.Matcher(query);
            TextMatch repaired=matcher.compare(direct);
            check(repaired.accepted&&repaired.pronunciation&&!repaired.phrase&&repaired.exact==0,
                "One damaged consonant may be supported by the adjacent pronunciation");
            check(!matcher.compare(Pronunciation.sourceForms("rahman distinct rahim")).accepted,
                "A neighboring source word cannot be borrowed from another result or distant position");
        }
        check(!new Pronunciation.Matcher("rahnan rakim").compare(direct).accepted,
            "Two guesses cannot confirm each other");
        SearchEngine joined=new SearchEngine(Arrays.asList(
            new SearchEngine.Document(new Ayah(1,2,"الحمد لله","",1),"","al-ḥamdu lillahi"),
            new SearchEngine.Document(new Ayah(2,2,"مصدر","",8),"","al-ḥamdu distinct lillahi")));
        for(String query:Arrays.asList("alhamdulilah","अल्हम्दुलिल्लाह")){
            SearchEngine.Response result=joined.search(query,10);
            check(result.results.size()==1&&result.results.get(0).ayah.id.equals("Q:1:2"),
                "Only adjacent forms resolve a missing pronunciation space");
            TextMatch evidence=result.results.get(0).match;
            check(evidence.spacingRepaired&&!evidence.verifiedSpacing&&evidence.pronunciation&&!evidence.phrase&&evidence.exact==0,
                "Vowel-based joining does not certify contiguous Arabic source characters");
        }
        check(Pronunciation.forms("wahidan walidun").stream().allMatch(form->form.startsWith("va")),
            "A lexical wa prefix was mistaken for a conjunction");
        check(Pronunciation.sourceForms("wahidan walidun").equals(Pronunciation.forms("wahidan walidun")),
            "Source pronunciation stripped a lexical wa prefix");
        Pronunciation.Matcher negative=new Pronunciation.Matcher("la taqrabu zina");
        check(negative.query.contains("la"),"Short Roman negation vanished from pronunciation tokens");
        check(!negative.compare(Pronunciation.sourceForms("taqrabu zina")).accepted,"Pronunciation silently discarded a negation");
        check(negative.compare(Pronunciation.sourceForms("wala taqrabu zina")).accepted,"An attested joined negative lost its witness");
        Map<String,List<String>> objectRepair=Collections.singletonMap("zina",Collections.singletonList("zinda"));
        TextMatch weakerObject=TextMatch.compare(TextMatch.tokens("la taqrabu zina"),TextMatch.tokens("la taqrabu zinda"),objectRepair,Collections.emptyMap());
        TextMatch completeSound=negative.compare(Pronunciation.sourceForms("wala taqrabu zina"));
        check(TextMatch.compareRank(completeSound,weakerObject)<0,"One or two literal anchors overrode a fully supported pronunciation");
        TextMatch completeLiteral=TextMatch.compare(TextMatch.tokens("la taqrabu zina"),TextMatch.tokens("la taqrabu zina"),Collections.emptyMap(),Collections.emptyMap());
        check(TextMatch.compareRank(completeLiteral,completeSound)<0,"Derived pronunciation displaced genuinely exact original wording");
        check(!new Pronunciation.Matcher("la anchor distinct words remain").compare(Pronunciation.sourceForms("anchor distinct words remain")).accepted,
            "A long-query quorum bypassed its missing negative witness");
        check(new Pronunciation.Matcher("alif lam meem").compare(Pronunciation.sourceForms("alif-lam-meem")).accepted,
            "The letter name lam was blanket-disabled instead of requiring its source witness");
        check(!TextMatch.compare(TextMatch.tokens("la taqrabu zina"),TextMatch.tokens("taqrabu zina"),Collections.emptyMap(),Collections.emptyMap()).accepted,
            "The ordinary text lane dropped a Roman negative rejected by pronunciation");

        Map<String,List<String>> alternatives=new HashMap<>();alternatives.put("alpha",Arrays.asList("x","y"));alternatives.put("beta",Collections.singletonList("x"));
        for(List<String> query:Arrays.asList(Arrays.asList("alpha","beta"),Arrays.asList("beta","alpha"))){
            TextMatch match=TextMatch.compare(query,Arrays.asList("x","y"),alternatives,Collections.emptyMap());
            check(match.accepted&&match.matched==2&&match.exact==0,"Greedy repair assignment depended on query order");
        }
        TextMatch literal=TextMatch.compare(TextMatch.tokens("الرحمن الرحيم"),TextMatch.tokens("الرحمن الرحيم"),Collections.emptyMap(),Collections.emptyMap());
        check(literal.exact==2&&literal.phrase&&!literal.pronunciation,"Canonical literal evidence was downgraded with phonetic evidence");
        TextMatch phone=new Pronunciation.Matcher("rahman rahim").compare(direct);
        check(FederatedRank.compare(false,phone,true,0,"Q:1:3",2,false,phone,true,0,"Q:100:1",7)<0,
            "A short direct passage lost to a longer preface on a saturated evidence tie");
        check(FederatedRank.compare(false,phone,true,0,"Q:2:1",5,false,phone,true,0,"Q:100:1",5)<0,
            "Coordinate text sorting put Surah 100 before Surah 2 on equal evidence");
        return checks;
    }
}
