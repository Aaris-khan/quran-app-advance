package com.aaris.quran.core;

/** A common, deterministic evidence order. Scores are not probabilities of correctness. */
public final class FederatedRank {
    private FederatedRank() {}

    public static int compare(boolean referenceA, TextMatch a, boolean quranA, int hypothesisA,
                              String idA, boolean referenceB, TextMatch b, boolean quranB,
                              int hypothesisB, String idB) {
        return compare(referenceA,a,quranA,hypothesisA,idA,0,referenceB,b,quranB,hypothesisB,idB,0);
    }

    public static int compare(boolean referenceA, TextMatch a, boolean quranA, int hypothesisA,
                              String idA, int sourceWordsA, boolean referenceB, TextMatch b, boolean quranB,
                              int hypothesisB, String idB, int sourceWordsB) {
        int c = Boolean.compare(referenceB, referenceA);
        if (c != 0) return c;
        c = TextMatch.compareRank(a, b);
        if (c != 0) return c;
        // Alternatives are competing transcriptions, not independent votes. For otherwise
        // equivalent evidence, prefer the recognizer's earlier hypothesis before the corpus.
        // An unrelated exact Quran hit to hypothesis #3 must not displace the exact Hadith
        // wording actually shown in the query box from hypothesis #1.
        c = Integer.compare(hypothesisA, hypothesisB);
        if (c != 0) return c;
        // When the same query has literal or verified compact-character passage evidence
        // in both sources, keep the Quran coordinate first. Restored spacing remains
        // nonliteral evidence: it has no exact tokens and never sets the phrase flag.
        // This never promotes weaker Quran evidence over a stronger Hadith.
        // Explicit corpus tie keys keep the comparator transitive when the Quran-only
        // specificity tie below is applied. TextMatch.compareRank already compared both
        // proof bits, so equal evidence agrees on this bucket; generic spacing is excluded.
        c = a.phrase || a.verifiedSpacing ? Boolean.compare(quranB,quranA) : Boolean.compare(quranA,quranB);
        if(c!=0)return c;
        if(quranA){
            // A single topic word is not a uniquely remembered passage. Keep its existing
            // stable order rather than treating the shortest ayah as the intended quotation.
            c=Integer.compare(sourceWordsA>0?sourceWordsA:Integer.MAX_VALUE,
                sourceWordsB>0?sourceWordsB:Integer.MAX_VALUE);if(c!=0)return c;
            if(sourceWordsA>0){
                long coordinateA=coordinate(idA),coordinateB=coordinate(idB);
                c=Long.compare(coordinateA,coordinateB);if(c!=0)return c;
            }
        }else{
            // Keep the store's collection order for equally strong evidence from
            // the same hypothesis, even after merging with a Quran result page.
            c=Integer.compare(TextMatch.sourcePriority(idA),TextMatch.sourcePriority(idB));
            if(c!=0)return c;
        }
        return idA.compareTo(idB);
    }

    private static long coordinate(String id){
        if(id==null||!id.startsWith("Q:"))return Long.MAX_VALUE;
        String[] parts=id.split(":",-1);if(parts.length!=3)return Long.MAX_VALUE;
        try{
            int surah=Integer.parseInt(parts[1]),ayah=Integer.parseInt(parts[2]);
            return surah>=1&&surah<=114&&ayah>=1&&ayah<=286?surah*1000L+ayah:Long.MAX_VALUE;
        }catch(NumberFormatException ignored){return Long.MAX_VALUE;}
    }
}
