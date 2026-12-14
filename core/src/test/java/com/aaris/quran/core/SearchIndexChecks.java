package com.aaris.quran.core;

import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.*;

/** Repeated retrieval text must have bounded retained storage without merging evidence fields. */
public final class SearchIndexChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static Object field(Object owner,String name)throws ReflectiveOperationException{
        Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(owner);
    }
    @SuppressWarnings("unchecked")
    public static int run(){
        checks=0;int documents=64,repeats=24;
        String original="قُلْ هُوَ اللَّهُ أَحَدٌ";
        List<SearchEngine.Document> input=new ArrayList<>();
        List<SearchEngine.HintField> hints=new ArrayList<>();
        for(int repeat=0;repeat<repeats;repeat++){
            hints.add(SearchEngine.HintField.generated(new String("alpha beta")));
            hints.add(SearchEngine.HintField.source(new String("alpha beta")));
            hints.add(SearchEngine.HintField.source(new String("beta gamma")));
            hints.add(SearchEngine.HintField.generated(new String("delta epsilon")));
        }
        for(int number=1;number<=documents;number++)input.add(SearchEngine.Document.withHintFields(
            new Ayah(2,number,new String(original),References.sha256(original),number-1),hints,"qul huwa allahu ahad"));
        SearchEngine engine=new SearchEngine(input);input.clear();hints.clear();
        try{
            for(String name:Arrays.asList("arabic","gloss","sound")){
                Object index=field(engine,name);
                List<List<String>> rows=(List<List<String>>)field(index,"tokens");
                Set<String> values=new HashSet<>();Set<String> identities=Collections.newSetFromMap(new IdentityHashMap<>());
                int occurrences=0;
                for(List<String> row:rows)for(String token:row){occurrences++;values.add(token);identities.add(token);}
                check(rows.size()==documents&&occurrences>=values.size()*documents&&occurrences>values.size(),
                    "Repeated "+name+" fixture must exercise retained tokens across independent documents");
                check(identities.size()==values.size(),
                    "Retained "+name+" token objects must scale with distinct words, not source occurrences");
                check(field(index,"canonicalWords")==null,
                    "The "+name+" construction vocabulary is released after the index is complete");
                check(field(index,"normalizedFieldTokens")==null,
                    "The "+name+" temporary field-token cache is released before index publication");
                if(!name.equals("gloss"))continue;
                List<BitSet> starts=(List<BitSet>)field(index,"fieldStarts"),generated=(List<BitSet>)field(index,"generatedTokens");
                List<String> expected=new ArrayList<>();BitSet expectedStarts=new BitSet(),expectedGenerated=new BitSet();
                for(int repeat=0;repeat<repeats;repeat++){
                    int start=repeat*8;expected.addAll(Arrays.asList("alpha","beta","alpha","beta","beta","gamma","delta","epsilon"));
                    for(int offset=0;offset<8;offset+=2)expectedStarts.set(start+offset);
                    expectedGenerated.set(start,start+2);expectedGenerated.set(start+6,start+8);
                }
                check(values.size()==5&&occurrences==documents*repeats*8,
                    "Thousands of independent repeated hint tokens retain their full positional multiplicity");
                for(int row=0;row<documents;row++){
                    check(rows.get(row).equals(expected),"Token sharing preserves the original per-field token order");
                    check(starts.get(row).equals(expectedStarts)&&generated.get(row).equals(expectedGenerated),
                        "Equal token values retain independent field starts and original/generated provenance");
                }
            }
        }catch(ReflectiveOperationException failure){throw new AssertionError("Cannot inspect retained index storage",failure);}
        SearchEngine.Result literal=engine.search("alpha beta",3).results.get(0);
        check(literal.ayah.number==1&&literal.match.phrase&&literal.match.exact==2&&!literal.meaning,
            "Original phrase evidence wins even when the same shared words first occur in a generated field");
        SearchEngine.Result seam=engine.search("beta alpha",3).results.get(0);
        check(!seam.match.phrase&&seam.match.exact==2&&!seam.meaning,
            "Repeated equal words on neighboring fields cannot create a source phrase across the field seam");
        SearchEngine.Result generated=engine.search("delta epsilon",3).results.get(0);
        check(generated.meaning&&!generated.match.phrase&&generated.match.exact==0&&generated.match.matched==2,
            "Shared generated-only words remain retrieval aids without original quotation evidence");
        SearchEngine.Result mixed=engine.search("alpha delta",3).results.get(0);
        check(mixed.meaning&&!mixed.match.phrase&&mixed.match.exact==1&&mixed.match.matched==2,
            "Sharing token objects cannot transfer original-source evidence to generated positions");
        SearchEngine.Result source=engine.searchRecitation(original,3).results.get(0);
        check(source.ayah.number==1&&source.match.phrase&&source.ayah.arabic.equals(original)
                &&source.ayah.sha256.equals(References.sha256(original)),
            "Source text, identity, exact matches and hashes survive index compaction unchanged");
        boundedFieldCache();
        normalizationControls();
        sparseRecallIgnoresFieldStorageOrder();
        return checks;
    }

    /** Sparse recall must not depend on the storage order of unrelated source fields. */
    private static void sparseRecallIgnoresFieldStorageOrder(){
        String noise="xylophoney abacadabra nicoplace trilobyte floccine quantilop brixivate xyloplast "
            +"phonoline narratib vexility equispan trichome zoffinite intervox flumicate zigmotrop";
        List<String> noiseWords=TextMatch.tokens(noise);
        // Exercise each sparse lexical-admission rule: three matched words, two weighted
        // words, and a rare exact pair. None of these proves a sequence across fields.
        int[][] cases={{3,20},{2,12},{2,16}};
        double[] anchorWeights={1,1.4,3};
        for(int fixture=0;fixture<cases.length;fixture++){
            int matched=cases[fixture][0],total=cases[fixture][1];
            List<String> anchors=Arrays.asList("orchard","zeppelin","telescope").subList(0,matched);
            List<String> query=new ArrayList<>(anchors);query.addAll(noiseWords.subList(0,total-matched));
            Map<String,Double> weights=new HashMap<>();for(String token:anchors)weights.put(token,anchorWeights[fixture]);
            if(fixture==2)for(String token:query)weights.put(token,3.);
            List<String> distant=new ArrayList<>();BitSet separated=new BitSet();
            for(String anchor:anchors){
                separated.set(distant.size());distant.add(anchor);
                separated.set(distant.size());distant.addAll(Collections.nCopies(30,"unrelatedpadding"));
            }
            BitSet adjacent=new BitSet();for(int at=0;at<matched;at++)adjacent.set(at);
            TextMatch near=TextMatch.compare(query,anchors,Collections.emptyMap(),weights,adjacent,new BitSet());
            TextMatch far=TextMatch.compare(query,distant,Collections.emptyMap(),weights,separated,new BitSet());
            TextMatch literal=TextMatch.compare(query,anchors,Collections.emptyMap(),weights);
            check(near.accepted&&far.accepted&&near.coverage<.18&&far.matched==matched&&far.exact==matched,
                "Independent field storage gaps cannot lose weak pooled-word recall: "+fixture);
            check(far.proximity==0&&near.proximity==0&&far.continuity==0&&!far.phrase,
                "Sparse pooled words still cannot claim an original sequence or source distance: "+fixture);
            check(TextMatch.compareRank(near,far)==0&&near.score==far.score,
                "Only the same lexical evidence ranks a sparse independent-field match: "+fixture);
            check(literal.accepted&&literal.proximity==1&&literal.matched==matched,
                "A compact original-source passage retains its supported proximity: "+fixture);
            TextMatch realDistance=TextMatch.compare(query,distant,Collections.emptyMap(),weights);
            check(!realDistance.accepted,
                "A real long distance in one source field must still satisfy sparse proximity gates: "+fixture);
            List<String> backwards=new ArrayList<>(query);Collections.reverse(backwards);
            TextMatch reverse=TextMatch.compare(backwards,distant,Collections.emptyMap(),weights,separated,new BitSet());
            check(reverse.accepted&&reverse.matched==matched&&reverse.proximity==0&&TextMatch.compareRank(reverse,far)==0,
                "Reordering a sparse memory preserves its unordered independent-field evidence: "+fixture);
            List<String> negative=new ArrayList<>(query);negative.add("not");
            check(!TextMatch.compare(negative,distant,Collections.emptyMap(),weights,separated,new BitSet()).accepted,
                "Pooled sparse recall cannot omit a protected negative token: "+fixture);
        }
        List<String> dense=new ArrayList<>(Arrays.asList("orchard","zeppelin"));dense.addAll(noiseWords.subList(0,8));
        BitSet split=new BitSet();split.set(0);split.set(1);
        TextMatch pooled=TextMatch.compare(dense,Arrays.asList("orchard","zeppelin"),Collections.emptyMap(),
            Collections.emptyMap(),split,new BitSet());
        check(pooled.accepted&&pooled.coverage==.2&&!pooled.phrase&&pooled.proximity==0,
            "Sufficient lexical coverage remains searchable across independent source fields");

        List<SearchEngine.Document> adjacent=new ArrayList<>(),separated=new ArrayList<>(),together=new ArrayList<>();
        String original="حروف المصدر";
        SearchEngine.HintField padding=SearchEngine.HintField.source("unrelatedpadding ".repeat(120));
        for(int number=1;number<=64;number++){
            Ayah source=new Ayah(2,number,original,References.sha256(original),number-1);
            List<SearchEngine.HintField> ordinary=Collections.singletonList(SearchEngine.HintField.source("distinct vocabulary filler"));
            adjacent.add(SearchEngine.Document.withHintFields(source,number==1?Arrays.asList(
                SearchEngine.HintField.source("orchard"),SearchEngine.HintField.source("zeppelin"),padding):ordinary,""));
            separated.add(SearchEngine.Document.withHintFields(source,number==1?Arrays.asList(
                SearchEngine.HintField.source("zeppelin"),padding,SearchEngine.HintField.source("orchard")):ordinary,""));
            together.add(SearchEngine.Document.withHintFields(source,number==1?Arrays.asList(
                SearchEngine.HintField.source("orchard zeppelin"),padding):ordinary,""));
        }
        String query="orchard zeppelin "+String.join(" ",noiseWords.subList(0,14));
        SearchEngine.Response near=new SearchEngine(adjacent).search(query,64),far=new SearchEngine(separated).search(query,64);
        SearchEngine.Response single=new SearchEngine(together).search(query,64);
        check(near.results.size()==1&&far.results.size()==1&&near.results.get(0).ayah.id.equals(far.results.get(0).ayah.id),
            "Production retrieval cannot change sparse source reachability after independent fields are reordered");
        SearchEngine.Result reordered=far.results.get(0);
        check(reordered.match.coverage==.125&&reordered.match.proximity==0&&!reordered.match.phrase
                &&TextMatch.compareRank(reordered.match,near.results.get(0).match)==0,
            "Production sparse pooling retains the same weak lexical rank without positional evidence");
        check(single.results.size()==1&&single.results.get(0).match.proximity==1
                &&TextMatch.compareRank(single.results.get(0).match,reordered.match)<0,
            "An actual compact original-source passage outranks pooled sparse words");
        check(far.query.equals(query)&&reordered.ayah.arabic.equals(original)
                &&reordered.ayah.sha256.equals(References.sha256(original)),
            "Storage-order independence changes neither the user's query nor immutable source bytes");
    }

    private static void normalizationControls(){
        check(Arabic.safe("\u202eلَا\tإِلَٰهَ\u200f إِلَّا الله ").equals("لا إله إلا الله"),
            "Reusable whitespace normalization preserves Arabic negatives and safe-view hamza distinctions");
        check(Arabic.safe("\u0000a\u00a0\t\u2009b\nc").equals("a b c")&&Arabic.safe(null).isEmpty(),
            "Mixed controls/Unicode spaces and empty input keep the same exact search shadow");
        check(TextMatch.normalize("don＇t [١٢] café").equals("dont cafe"),
            "Compatibility apostrophes and source footnotes keep their established contraction/accent behavior");
        check(TextMatch.tokens("नहीं नमाज़").equals(Arrays.asList("नहीं","नमाज़"))
                &&TextMatch.normalize("نہیں").equals("نہيں"),
            "Pattern reuse does not strip meaningful Hindi or Urdu marks");
        check(TextMatch.phonetic("Qur’ān").equals("krn")&&TextMatch.phonetic("क़ुरआन").equals("krn")
                &&TextMatch.phonetic("Ráḥmāāan").equals("rhmn"),
            "Accent/repeated-letter phonetic folds retain their exact consonant keys across scripts");
        check(TextMatch.phonetic("don't").equals("dnt")&&TextMatch.phonetic("العربية").isEmpty(),
            "The phonetic alphabet gate retains punctuation handling and rejects non-roman source words");
        check(Pronunciation.forms("ar-raḥmāni ar-raḥīmi").equals(Arrays.asList("rahman","rahim")),
            "Pronunciation normalization keeps interior vowels and the original optional final-case behavior");
        check(Pronunciation.forms("wala walam walan").equals(Arrays.asList("val","valam","valan"))
                &&Pronunciation.sourceForms("wala walam walan").equals(Arrays.asList("la","lam","lan")),
            "Only source-attested attached negative particles receive the source pronunciation exception");
        check(Pronunciation.sourceForms("AL shāh 12 'ʼ'").equals(Collections.singletonList("sah")),
            "Pronunciation alphabet/particle filters remain unchanged for punctuation and numbers");
    }

    @SuppressWarnings("unchecked")
    private static void boundedFieldCache(){
        try{
            Class<?> type=Class.forName(SearchEngine.class.getName()+"$Index");
            Constructor<?> constructor=type.getDeclaredConstructor();constructor.setAccessible(true);
            Object index=constructor.newInstance();
            Method add=type.getDeclaredMethod("addFields",List.class,int.class);add.setAccessible(true);
            Method finish=type.getDeclaredMethod("finish");finish.setAccessible(true);
            List<SearchEngine.HintField> repeated=Arrays.asList(
                SearchEngine.HintField.source(new String("alpha beta")),SearchEngine.HintField.generated(new String("alpha beta")));
            add.invoke(index,repeated,0);
            Map<String,List<String>> cache=(Map<String,List<String>>)field(index,"normalizedFieldTokens");
            List<String> cached=cache.get("alpha beta");
            add.invoke(index,Collections.singletonList(SearchEngine.HintField.source(new String("alpha beta"))),1);
            check(cached!=null&&cached==cache.get("alpha beta"),
                "Equal short raw fields reuse one normalized token list while the index is built");
            List<List<String>> rows=(List<List<String>>)field(index,"tokens");
            List<BitSet> starts=(List<BitSet>)field(index,"fieldStarts"),generated=(List<BitSet>)field(index,"generatedTokens");
            BitSet boundaries=new BitSet(),shadows=new BitSet();boundaries.set(0);boundaries.set(2);shadows.set(2,4);
            check(rows.get(0).equals(Arrays.asList("alpha","beta","alpha","beta"))
                    &&starts.get(0).equals(boundaries)&&generated.get(0).equals(shadows),
                "Cached source/generated text still occupies distinct positions with its own evidence flags");
            check(cached.equals(Arrays.asList("alpha","beta"))&&repeated.get(0).text.equals("alpha beta"),
                "Counting/canonicalization never mutates the cached token sequence or original field");
            for(int id=2;id<5002;id++)add.invoke(index,
                Collections.singletonList(SearchEngine.HintField.source("field "+id)),id);
            check(cache.size()==4096&&!cache.containsKey("alpha beta")&&cache.containsKey("field 5001"),
                "Thousands of distinct fields retain at most4096 recently used normalization results");
            check(rows.size()==5002&&rows.get(0).equals(Arrays.asList("alpha","beta","alpha","beta"))
                    &&rows.get(5001).equals(Arrays.asList("field","5001")),
                "Evicting cached work neither drops earlier source fields nor changes later token order");
            boolean bounded=true;
            for(Map.Entry<String,List<String>> entry:cache.entrySet()){
                int characters=Math.max(0,entry.getValue().size()-1);
                for(String token:entry.getValue())characters+=token.length();
                bounded&=entry.getKey().length()<=96&&entry.getValue().size()<=32&&characters<=192;
            }
            check(bounded,"Every retained cache key and value obeys explicit character/token bounds");

            String longRaw="x".repeat(97),manyTokens=String.join(" ",Collections.nCopies(33,"ا"));
            String expanded="\ufdfb".repeat(30);
            check(expanded.length()<=96&&TextMatch.tokens(expanded).size()<=32&&TextMatch.normalize(expanded).length()>192,
                "Compatibility expansion exercises the normalized-value bound independently of raw length and token count");
            List<SearchEngine.HintField> larger=Arrays.asList(SearchEngine.HintField.source(longRaw),
                SearchEngine.HintField.generated(manyTokens),SearchEngine.HintField.source(expanded));
            add.invoke(index,larger,5002);
            List<String> expected=new ArrayList<>();BitSet expectedStarts=new BitSet(),expectedGenerated=new BitSet();
            for(SearchEngine.HintField hint:larger){
                int start=expected.size();expectedStarts.set(start);expected.addAll(TextMatch.tokens(hint.text));
                if(hint.generated)expectedGenerated.set(start,expected.size());
            }
            check(!cache.containsKey(longRaw)&&!cache.containsKey(manyTokens)&&!cache.containsKey(expanded)&&cache.size()==4096,
                "Oversized raw fields, token lists and compatibility expansions bypass the temporary cache");
            check(rows.get(5002).equals(expected)&&starts.get(5002).equals(expectedStarts)&&generated.get(5002).equals(expectedGenerated),
                "Bypassing the cache still indexes every oversized token, boundary and generated-source flag");
            finish.invoke(index);
            check(field(index,"normalizedFieldTokens")==null&&field(index,"canonicalWords")==null,
                "Both construction-only maps are released after successful completion");
        }catch(ReflectiveOperationException failure){throw new AssertionError("Cannot inspect bounded construction cache",failure);}
    }
    public static void main(String[] args){System.out.println("Search index storage checks: "+run()+" passed");}
}
