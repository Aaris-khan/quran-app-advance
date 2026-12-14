package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Arabic reader candidates must be witnessed in source text, not translation retrieval hints. */
public final class RecitationSearchChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static SearchEngine.Document document(int number,String source,String hints){
        return new SearchEngine.Document(new Ayah(2,number,source,References.sha256(source),number-1),hints,"");
    }
    public static int run(){
        checks=0;
        translationCrowding();
        sourceEvidence();
        shortTranspositionsNeedLiteralAdjacentContext();
        contextualSpellingBoundaries();
        lightweightBuilder();
        cancellationAndIsolation();
        return checks;
    }
    private static void contextualSpellingBoundaries(){
        SearchEngine engine=new SearchEngine(Arrays.asList(
            document(1,"الرَّحْمَٰنِ الرَّحِيمِ","most merciful"),
            document(2,"الرحمن فاصل الرحيم","most deeply merciful"),
            document(3,"الرحيم الرحمن","merciful most"),
            SearchEngine.Document.withHintFields(document(4,"مصدر مستقل","").ayah,Arrays.asList(
                SearchEngine.HintField.source("most"),SearchEngine.HintField.source("merciful")),""),
            SearchEngine.Document.withHintFields(document(5,"مصدر مستقل","").ayah,Collections.singletonList(
                SearchEngine.HintField.generated("most merciful")),"")));
        for(String query:Arrays.asList("الرحمن الحرييم","most mecrful")){
            SearchEngine.Response response=engine.search(query,10);
            check(response.results.size()==1&&response.results.get(0).ayah.number==1,
                "A two-edit repair needs a contiguous original field in query order: "+query);
            TextMatch match=response.results.get(0).match;
            check(!match.phrase&&match.exact==1&&match.matched==2,"Recovery never receives literal credit");
        }
        for(String query:Arrays.asList("لا الرحمن الحرييم","الرحمن الحرييم الحرييم",
                "not most mecrful","most mec2ful","mecrful","الرحمن الـحرييm"))
            check(engine.search(query,10).results.isEmpty(),"No contextual spelling license: "+query);
        check(engine.searchRecitation("الرحمن الحرييم",10).results.isEmpty(),
            "General spelling discoveries cannot drive recitation following");
        check(MeaningSearch.topicRepairs("namza",Arrays.asList("namza","sabr")).contains("नमाज"),
            "A typo can recover an established query spelling in another script");
        for(String term:Arrays.asList("नहीं","nahi","nahin","nam2z","prayer"))
            check(MeaningSearch.topicRepairs(term,Arrays.asList(term,"sabr")).isEmpty(),
                "Known topics, numbers and negatives are never guessed: "+term);
        SearchEngine fields=new SearchEngine(Arrays.asList(
            SearchEngine.Document.withHintFields(document(1,"مصدر","").ayah,Arrays.asList(
                SearchEngine.HintField.source("नमाज़ पहले कुछ और फिर सब्र"),
                SearchEngine.HintField.generated("namaz pahle kuch aur phir sabr")),""),
            SearchEngine.Document.withHintFields(document(2,"مصدر مستقل","").ayah,Arrays.asList(
                SearchEngine.HintField.source("सब्र"),SearchEngine.HintField.source("नमाज़"),
                SearchEngine.HintField.source("सब्र और नमाज़"),
                SearchEngine.HintField.generated("sabr aur namaz")),""),
            SearchEngine.Document.withHintFields(document(3,"مصدر آخر","").ayah,Arrays.asList(
                SearchEngine.HintField.source("सब्र"),SearchEngine.HintField.source("नमाज़")),"")));
        for(String query:Arrays.asList("नमजा सब्र","sbar namaz")){
            List<SearchEngine.Result> results=fields.searchText(query,10).results;
            SearchEngine.Result first=results.get(0);
            check(first.ayah.number==2&&first.match.proximity==2./3&&!first.match.phrase,
                "A close pair in one translation beats an earlier distant pair or separate glosses: "+query);
            check(query.equals("sbar namaz")?first.meaning&&first.match.exact==0:first.match.exact==1,
                "A repaired pair retains its literal and generated provenance: "+query);
            check(results.stream().anyMatch(r->r.ayah.number==3&&r.match.proximity==0&&r.match.continuity==0),
                "A word split across original fields cannot supply sequence evidence: "+query);
        }
    }
    private static void shortTranspositionsNeedLiteralAdjacentContext(){
        SearchEngine engine=new SearchEngine(Arrays.asList(
            document(1,"ملك يوم الدين",""),document(2,"يوم فاصل الدين",""),document(3,"الدين يوم",""),
            document(4,"ولا تقولوا ثلاثة",""),document(5,"غير الطريق",""),document(6,"دون الجنة",""),
            document(7,"قلب الحق",""),document(8,"قبل الحق","")));
        for(boolean reader:Arrays.asList(false,true)){
            String query="يمو الدين";
            SearchEngine.Response response=reader?engine.searchRecitation(query,16):engine.search(query,16);
            check(response.results.size()==1&&response.results.get(0).ayah.number==1,
                "A short transposition requires an exact touching neighbor in spoken order");
            SearchEngine.Result repaired=response.results.get(0);
            check(repaired.match.matched==2&&repaired.match.exact==1&&!repaired.match.phrase
                    &&repaired.strength==SearchEngine.Strength.RELATED,
                "A short spelling repair must never become literal quotation evidence");
            check(response.query.equals(query)&&response.variants.get(0).original.equals(query),
                "Short-token recovery retains the exact typed or recognized input");
            SearchEngine.Response reverse=reader?engine.searchRecitation("الدين يمو",16):engine.search("الدين يمو",16);
            check(reverse.results.size()==1&&reverse.results.get(0).ayah.number==3,
                "The neighboring literal anchor cannot be borrowed from a reversed passage");
        }
        check(engine.search("يمو",16).results.isEmpty()&&engine.searchRecitation("يمو",16).results.isEmpty(),
            "A single unknown short word cannot guess an Arabic word without context");
        for(String query:Arrays.asList("وال تقولوا","غري الطريق","دنو الجنة"))
            check(engine.searchRecitation(query,16).results.isEmpty(),
                "A transposition cannot manufacture a negative particle: "+query);
        check(engine.searchRecitation("يمو فاصل الدين",16).results.stream().noneMatch(result->result.ayah.number==1),
            "Nonadjacent known context cannot authorize a short-word repair");
        check(engine.searchRecitation("يمو الدين يمو",16).results.stream().noneMatch(result->result.ayah.number==1),
            "A repeated short typo cannot reuse one attested neighbor or source occurrence");
        check(engine.searchRecitation("قلب الحق",16).results.stream().noneMatch(result->result.ayah.number==8),
            "An already known short word keeps its literal meaning rather than becoming its anagram");
        check(engine.searchRecitation("قبل الحق",16).results.get(0).ayah.number==8,
            "The other legitimate short word retains its own exact source match");
    }
    private static void lightweightBuilder(){
        Ayah first=document(1,"قل هو الله احد","").ayah,second=document(2,"الله الصمد","").ayah;
        List<Ayah> source=new ArrayList<>(Arrays.asList(second,first));
        SearchEngine reader=SearchEngine.forRecitation(source);source.clear();
        SearchEngine.Response response=reader.searchRecitation("قل هو الله احد",16);
        check(response.results.get(0).ayah==first&&response.results.get(0).match.phrase,
            "The lightweight builder retains original immutable source identity in canonical order");
        check(reader.searchRecitation("الله الصمد",16).results.get(0).ayah==second,
            "A caller changing its source list cannot change a constructed reader index");
        check(reader.search("gentle patience",16).results.isEmpty(),
            "The lightweight reader index has no generated translation or pronunciation payload");
        check(reader.search("قل هو الله احد الله الصمد",16).fragments==null,
            "The source-only builder safely omits the separate mixed-quotation fragment index");
    }
    private static void translationCrowding(){
        String spoken="الحمد لله رب العالمين",source="ٱلْحَمْدُ لِلَّهِ رَبِّ ٱلْعَٰلَمِينَ";
        List<SearchEngine.Document> documents=new ArrayList<>();
        documents.add(document(1,source,""));
        // A complete translation-field spelling legitimately wins general search over a
        // source's ordinary/Uthmani repair, but it has no Arabic reader position to follow.
        for(int number=2;number<=22;number++)documents.add(document(number,"مَرْجِعٌ مُسْتَقِلٌّ "+number,spoken));
        SearchEngine engine=new SearchEngine(documents);
        SearchEngine.Response general=engine.search(spoken,16);
        check(general.results.size()==16&&general.results.stream().noneMatch(result->result.ayah.number==1),
            "Fixture must expose source loss behind the finite generic search candidate limit");
        SearchEngine.Response recitation=engine.searchRecitation(spoken,16);
        check(recitation.results.size()==1&&recitation.results.get(0).ayah.number==1,
            "Translation-field matches cannot occupy Arabic reader candidate slots");
        SearchEngine.Result found=recitation.results.get(0);
        check(found.ayah.arabic.equals(source)&&found.ayah.sha256.equals(References.sha256(source)),
            "The reader candidate must retain the original source and its hash");
        check(found.match.matched==4&&found.match.exact==3&&!found.meaning&&!found.pronunciation,
            "Ordinary/Uthmani spelling aid remains identified as repaired source evidence");
        check(recitation.query.equals(spoken)&&recitation.variants.get(0).original.equals(spoken),
            "Source-only retrieval does not rewrite what the recognizer heard");
        check(recitation.trace.get("recitation_source_only")==1
                &&recitation.trace.getOrDefault("gloss_bm25",0)==0&&recitation.trace.getOrDefault("phonetic",0)==0,
            "Reader lookup must not scan translation or pronunciation postings");
        check(engine.search(spoken,16).results.get(0).ayah.id.equals(general.results.get(0).ayah.id),
            "Arabic reader lookup cannot change ordinary multilingual search results or shared caches");
    }
    private static void sourceEvidence(){
        String original="بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ";
        SearchEngine engine=new SearchEngine(Arrays.asList(
            document(1,original,""),document(2,"لا تقولوا ثلاثة",""),
            document(3,"تقولوا ثلاثة",""),document(4,"اعرض اية عن الصبر",""),
            document(5,"الصبر","بسم الله الرحمن الرحيم"),document(6,"مرحبا بالعالم","gentle patience नमाज")));
        SearchEngine.Result literal=engine.searchRecitation(original,10).results.get(0);
        check(literal.ayah.number==1&&literal.strength==SearchEngine.Strength.STRONG_TEXT&&literal.match.phrase,
            "Vocalized original Arabic retains exact source phrase evidence");
        check(literal.ayah.arabic.equals(original)&&literal.evidenceQuery.isEmpty(),
            "Literal source fields are not replaced by normalization shadows");
        SearchEngine.Result joined=engine.searchRecitation("بسمالله الرحمن الرحيم",10).results.get(0);
        check(joined.ayah.number==1&&joined.match.verifiedSpacing&&joined.match.exact==0
                &&joined.strength==SearchEngine.Strength.RELATED&&!joined.evidenceQuery.isEmpty(),
            "Joined microphone words retain the existing contiguous character proof and repaired label");
        SourceText originalSource=new SourceText(joined.ayah.arabic);
        SourceText.Range span=originalSource.range(0,originalSource.tokens.size());
        check(span.text.equals(original),"Source offsets remain available against the untouched Arabic text");
        for(String query:Arrays.asList("لا تقولوا ثلاثة","لاتقولوا ثلاثة","ولا تقولوا ثلاثة")){
            SearchEngine.Response response=engine.searchRecitation(query,10);
            check(response.results.stream().anyMatch(result->result.ayah.number==2),
                "Explicit or joined negative recitation must retain its own source witness: "+query);
            check(response.results.stream().noneMatch(result->result.ayah.number==3),
                "A positive-only source cannot match a spoken negative: "+query);
        }
        SearchEngine.Response requested=engine.searchRecitation("اعرض اية عن الصبر",10);
        check(requested.results.get(0).ayah.number==4&&requested.results.get(0).match.phrase
                &&requested.results.stream().noneMatch(result->result.ayah.number==5),
            "Reader speech is literal evidence; instruction-like words are never stripped as search scaffolding");
        SearchEngine.Response reordered=engine.searchRecitation("الرحيم الرحمن الله بسم",10);
        check(reordered.results.get(0).ayah.number==1&&!reordered.results.get(0).match.phrase,
            "Reordered source words remain candidates without being relabeled as an exact phrase");
        check(engine.search("gentle patience",10).results.stream().anyMatch(result->result.ayah.number==6)
                &&engine.searchRecitation("gentle patience",10).results.isEmpty(),
            "English meaning search remains usable but is not an Arabic reader locator");
        check(engine.searchRecitation("कृपालु दयालु",10).results.isEmpty()
                &&engine.searchRecitation("بسم mercy",10).results.isEmpty(),
            "Mixed or non-Arabic recognition cannot acquire an unrelated Arabic anchor through hints");
    }
    private static void cancellationAndIsolation(){
        SearchEngine engine=new SearchEngine(Collections.singletonList(document(1,"بسم الله الرحمن الرحيم","")));
        boolean cancelled=false;
        Thread.currentThread().interrupt();
        try{engine.searchRecitation("بسم الله الرحمن الرحيم",10);}
        catch(CancellationException expected){cancelled=true;}
        finally{Thread.interrupted();}
        check(cancelled,"Superseded reader lookup must honor interruption");
        check(engine.searchRecitation(null,10).results.isEmpty(),"An empty microphone result has no invented candidate");
        check(engine.searchRecitation("بسم الله الرحمن الرحيم",1).results.size()==1,
            "A cancelled lookup does not poison the shared search index");
    }
    public static void main(String[] args){System.out.println("Arabic recitation search checks: "+run()+" passed");}
}
