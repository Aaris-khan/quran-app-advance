package com.aaris.quran.core;

import java.util.*;

/** Cross-corpus ordering and routing contracts; synthetic fixtures are not religious evidence. */
public final class FederatedSearchChecks {
    private static int checks;
    private static void check(boolean value,String message) {
        checks++;
        if(!value)throw new AssertionError(message);
    }
    private static TextMatch match(String query,String text) {
        return TextMatch.compare(TextMatch.tokens(query),TextMatch.tokens(text),
            Collections.emptyMap(),Collections.emptyMap());
    }
    private static final class Hit {
        final boolean reference,quran;
        final TextMatch match;
        final int hypothesis;
        final String id;
        final int sourceWords;
        Hit(boolean reference,TextMatch match,boolean quran,int hypothesis,String id) {
            this(reference,match,quran,hypothesis,id,0);
        }
        Hit(boolean reference,TextMatch match,boolean quran,int hypothesis,String id,int sourceWords) {
            this.reference=reference;this.match=match;this.quran=quran;
            this.hypothesis=hypothesis;this.id=id;this.sourceWords=sourceWords;
        }
    }
    private static int compare(Hit a,Hit b) {
        return FederatedRank.compare(a.reference,a.match,a.quran,a.hypothesis,a.id,a.sourceWords,
            b.reference,b.match,b.quran,b.hypothesis,b.id,b.sourceWords);
    }
    public static int run() {
        checks=0;
        TextMatch phrase=match("anchor words","prefix anchor words suffix");
        TextMatch reordered=match("anchor words","words anchor");
        TextMatch gapped=match("anchor words","anchor other words");
        TextMatch partial=match("anchor words third","anchor words");
        Map<String,List<String>> repairs=new HashMap<>();
        repairs.put("ancher",Collections.singletonList("anchor"));
        repairs.put("wirds",Collections.singletonList("words"));
        TextMatch repaired=TextMatch.compare(Arrays.asList("ancher","wirds"),
            Arrays.asList("anchor","words"),repairs,Collections.emptyMap());
        TextMatch verifiedSpacing=phrase.withVerifiedSpacingRepair();
        TextMatch genericSpacing=phrase.withSpacingRepair();

        Hit exactQ=new Hit(false,phrase,true,0,"Q:1:1");
        Hit exactH=new Hit(false,phrase,false,0,"H:fixture:1");
        check(compare(exactQ,exactH)<0,"Equivalent exact wording from one query prefers its Quran coordinate");
        check(compare(new Hit(false,partial,true,0,"Q:1:2"),exactH)>0,
            "Corpus priority must not elevate a weaker Quran hit above stronger Hadith evidence");
        check(compare(new Hit(false,phrase,true,2,"Q:1:3"),exactH)>0,
            "Unrelated lower ASR alternatives cannot win merely because they returned Quran");
        check(compare(new Hit(false,phrase,false,2,"H:fixture:2"),
            new Hit(false,partial,true,0,"Q:1:4"))<0,
            "A stronger alternative remains usable when the primary transcript was incorrect");
        check(compare(new Hit(true,TextMatch.exactReference(),false,0,"H:fixture:3"),exactQ)<0,
            "An explicit source coordinate precedes lexical suggestions");
        check(compare(new Hit(false,gapped,false,0,"H:a"),
            new Hit(false,gapped,true,0,"Q:z"))<0,
            "Non-phrase ties are stable IDs, without an invented Quran source bonus");
        check(compare(exactH,new Hit(false,repaired,false,0,"H:fixture:4"))<0,
            "Literal wording outranks an all-repaired hypothesis");
        check(compare(exactH,new Hit(false,reordered,false,0,"H:fixture:5"))<0,
            "The exact phrase precedes reordered wording with otherwise complete coverage");
        check(compare(exactH,exactH)==0,"Identical result keys compare equal");
        Hit compactQ=new Hit(false,verifiedSpacing,true,0,"Q:112:1");
        Hit compactH=new Hit(false,verifiedSpacing,false,0,"H:quoted:1");
        check(compare(compactQ,compactH)<0,
            "An equally verified compact source quotation keeps its Quran coordinate before Hadith quotations");
        check(verifiedSpacing.exact==0&&!verifiedSpacing.phrase&&verifiedSpacing.spacingRepaired,
            "Compact source priority must not relabel restored spacing as literal input");
        check(compare(new Hit(false,genericSpacing,true,0,"Q:112:1"),
                new Hit(false,genericSpacing,false,0,"H:generic:1"))>0,
            "Generic spacing repairs do not receive an unproved source-quotation bonus");
        check(compare(new Hit(false,verifiedSpacing,true,2,"Q:112:1"),compactH)>0,
            "Verified spacing does not override the primary speech hypothesis with a later Quran alternative");
        check(compare(compactQ,exactH)>0,
            "A repaired source passage cannot outrank stronger literal Hadith evidence by corpus preference");
        Hit firstCollection=new Hit(false,genericSpacing,false,0,"H:bukhari:edition:1");
        Hit secondCollection=new Hit(false,genericSpacing,false,0,"H:muslim:edition:2");
        Hit parallel=new Hit(false,genericSpacing,false,0,"H:abudawud:edition:3");
        check(compare(firstCollection,secondCollection)<0&&compare(secondCollection,parallel)<0,
            "Merging equal Hadith matches scrambled the store's collection order");
        check(compare(new Hit(false,genericSpacing,false,1,firstCollection.id),parallel)>0
                &&compare(firstCollection,new Hit(false,phrase,false,0,parallel.id))>0,
            "Collection preference may not override a better hypothesis or a literal phrase");

        // A lexicographic order must be valid for TimSort under every source/hypothesis mix.
        // Pairwise near-equal score bonuses can create cycles; this checks that none exist.
        List<Hit> samples=new ArrayList<>(Arrays.asList(firstCollection,secondCollection,parallel));
        int id=0;
        for(TextMatch evidence:Arrays.asList(phrase,reordered,gapped,partial,repaired,verifiedSpacing,genericSpacing))
            for(boolean quran:new boolean[]{false,true})
                for(int hypothesis=0;hypothesis<3;hypothesis++)
                    samples.add(new Hit(false,evidence,quran,hypothesis,"fixture:"+(id++)));
        samples.add(new Hit(true,TextMatch.exactReference(),true,0,"Q:2:255"));
        samples.add(new Hit(true,TextMatch.exactReference(),false,1,"H:fixture:6"));
        TextMatch sound=new Pronunciation.Matcher("rahman rahim").compare(Pronunciation.sourceForms("al-rahmani l-rahimi"));
        samples.add(new Hit(false,sound,true,0,"Q:1:3",2));
        samples.add(new Hit(false,sound,true,0,"Q:100:1",7));
        samples.add(new Hit(false,sound,false,0,"H:pronunciation"));
        for(Hit a:samples)for(Hit b:samples) {
            if(Integer.signum(compare(a,b))!=-Integer.signum(compare(b,a)))
                throw new AssertionError("Federated ordering is not antisymmetric");
            for(Hit c:samples)
                if(compare(a,b)<=0&&compare(b,c)<=0&&compare(a,c)>0)
                    throw new AssertionError("Federated ordering contains a non-transitive cycle");
        }
        check(true,"Cross-corpus ordering is antisymmetric and transitive");
        List<Hit> expected=new ArrayList<>(samples);expected.sort(FederatedSearchChecks::compare);
        for(int seed=0;seed<12;seed++) {
            List<Hit> shuffled=new ArrayList<>(samples);
            Collections.shuffle(shuffled,new Random(seed));shuffled.sort(FederatedSearchChecks::compare);
            for(int i=0;i<expected.size();i++)
                if(shuffled.get(i)!=expected.get(i))throw new AssertionError("Order depended on insertion order");
        }
        check(true,"Sorting does not depend on corpus or alternative callback order");

        for(String query:Arrays.asList("2:255","٢:٢٥٥","२/२५५","Q 2 255","Quran 2:255")) {
            UnifiedQuery routed=UnifiedQuery.parse(query,UnifiedQuery.ALL);
            check(routed.quran&&!routed.hadith&&routed.quranText.equals("2:255"),
                "Quran coordinates route and canonicalize across scripts: "+query);
        }
        for(String query:Arrays.asList("Bukhari 556","सही बुखारी ५५६","صحيح البخاري ٥٥٦")) {
            UnifiedQuery routed=UnifiedQuery.parse(query,UnifiedQuery.ALL);
            check(!routed.quran&&routed.hadith,"Explicit Hadith references cannot spill into Quran: "+query);
        }
        UnifiedQuery words=UnifiedQuery.parse("إنما الأعمال بالنيات",UnifiedQuery.ALL);
        check(words.quran&&words.hadith,"Text searches both corpora before evidence decides the order");
        UnifiedQuery qScope=UnifiedQuery.parse("anchor words",UnifiedQuery.QURAN);
        UnifiedQuery hScope=UnifiedQuery.parse("anchor words",UnifiedQuery.HADITH);
        check(qScope.quran&&!qScope.hadith&&!hScope.quran&&hScope.hadith,
            "The user's explicit corpus scope remains authoritative");
        String longText="remembered text ".repeat(500);
        UnifiedQuery longAll=UnifiedQuery.parse(longText,UnifiedQuery.ALL);
        UnifiedQuery longHadith=UnifiedQuery.parse(longText,UnifiedQuery.HADITH);
        check(longAll.quran&&longAll.hadith&&!longHadith.quran&&longHadith.hadith,
            "Long memories keep both-corpus retrieval and respect an explicit scope");
        return checks;
    }
    public static void main(String[] args) {
        System.out.println("Federated order and routing checks passed: "+run());
    }
}
