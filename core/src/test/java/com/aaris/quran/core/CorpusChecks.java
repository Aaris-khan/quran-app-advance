package com.aaris.quran.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Small engineering regression set, not a scholarly relevance benchmark or phone benchmark. */
public final class CorpusChecks {
    private static String decode(String s){return new String(Base64.getDecoder().decode(s),StandardCharsets.UTF_8);}
    /** Independently enumerate four-word positions, including those that cross an ayah.
     * The reader returns the ending ayah and must abstain on every repeated position.
     */
    private static void checkRecitationWindows(List<SearchEngine.Document> documents,SearchEngine engine){
        Map<List<String>,String> positions=new HashMap<>();
        List<String> words=new ArrayList<>(4),expanded=new ArrayList<>(4);
        List<Ayah> origins=new ArrayList<>(4);
        for(SearchEngine.Document document:documents){
            Ayah ayah=document.ayah;
            if(ayah.number==1){words.clear();expanded.clear();origins.clear();}
            List<String> plain=Arabic.tokens(Arabic.tolerant(ayah.arabic));
            // Generate the reference spelling independently of the production loop.
            // A final maqsura already spells the vowel. Only a medial one
            // before a suffix is replaced by an alif in ordinary spelling.
            String ordinary=ayah.arabic.replace("وٰة","اة").replace("إِۦ","إِي").replaceAll("ىٰ(?=\\p{L})","ا")
                    .replace("ىٰ","ى").replace('\u0670','ا');
            List<String> full=Arabic.tokens(Arabic.tolerant(ordinary));
            for(int i=0;i<plain.size();i++){
                words.add(plain.get(i));origins.add(ayah);
                expanded.add(full.size()==plain.size()?full.get(i):plain.get(i));
                if(words.size()!=4)continue;
                positions.merge(List.copyOf(words),ayah.id,(first,again)->"");
                // The small alif may also be spoken as a full alif once per
                // ayah and at most twice per phrase. Include those ties too.
                for(int j=0;j<4;j++){
                    String original=words.get(j),alternate=expanded.get(j);
                    if(original.equals(alternate)||TextMatch.negative(original)||TextMatch.negative(alternate))continue;
                    words.set(j,alternate);
                    positions.merge(List.copyOf(words),ayah.id,(first,again)->"");
                    for(int k=j+1;k<4;k++){
                        String other=words.get(k),variant=expanded.get(k);
                        if(origins.get(j)==origins.get(k)||other.equals(variant)
                                ||TextMatch.negative(other)||TextMatch.negative(variant))continue;
                        words.set(k,variant);
                        positions.merge(List.copyOf(words),ayah.id,(first,again)->"");
                        words.set(k,other);
                    }
                    words.set(j,original);
                }
                words.remove(0);expanded.remove(0);origins.remove(0);
            }
        }
        int unique=0;
        for(Map.Entry<List<String>,String> entry:positions.entrySet()){
            Ayah hit=engine.uniqueRecitation(entry.getKey());
            if(!entry.getValue().equals(hit==null?"":hit.id))
                throw new AssertionError("Wrong recitation destination for "+entry.getKey());
            if(hit!=null)unique++;
        }
        if(unique==0||unique==positions.size())throw new AssertionError("Missing unique or repeated source spans");
        Ayah correct=engine.uniqueRecitation(Arabic.tokens(Arabic.tolerant("إذا يتلى عليهم يخرون")));
        if(correct==null||!"Q:17:107".equals(correct.id)
                ||engine.uniqueRecitation(Arabic.tokens("اذا يتليا عليهم يخرون"))!=null)
            throw new AssertionError("An extra alif after a final maqsura cannot establish a unique reading position");
        System.out.println("Four-word Arabic phrases verified: "+unique+" unique, "+(positions.size()-unique)+" repeated");
    }

    /** Use the first four-plus-four boundary in each Surah, including repeats
     * and protected particles. Never choose examples by successful retrieval. */
    private static void checkOpeningPreviews(List<SearchEngine.Document> documents, SearchEngine engine) {
        int previous=0, cases=0, exact=0, repaired=0, firstHit=0;
        for(int i=1;i<documents.size();i++){
            Ayah a=documents.get(i-1).ayah,b=documents.get(i).ayah;
            if(a.surah==previous||a.surah!=b.surah)continue;
            List<String> left=Arabic.tokens(Arabic.tolerant(a.arabic)),right=Arabic.tokens(Arabic.tolerant(b.arabic));
            if(left.size()<4||right.size()<4)continue;
            previous=a.surah;
            cases++;
            List<String> words=new ArrayList<>(left.subList(left.size()-4,left.size()));
            words.addAll(right.subList(0,4));
            SearchEngine.Response original=engine.searchArabicPreview(String.join(" ",words),8);
            if(original.passage!=null){
                if(!original.trace.containsKey("direct_passage")||original.passage.approximate
                        ||!original.passage.contains(a)||!original.passage.contains(b))
                    throw new AssertionError("Wrong original preview at "+a.id);
                exact++;
            }
            boolean guarded=false;
            for(int j:new int[]{1,2,4,5})guarded|=ArabicPassage.protectedWord(words.get(j));
            for(int j:new int[]{4,1})words.set(j,words.get(j)+words.remove(j+1));
            SearchEngine.Response result=engine.searchArabicPreview(String.join(" ",words),8);
            if(!result.results.isEmpty()&&result.results.get(0).ayah==a)firstHit++;
            QuranPassage span=result.passage;
            if(span==null)continue;
            if(guarded||span.spacingChanges!=2||span.surah!=a.surah||span.first!=a.number||span.last!=b.number
                    ||result.trace.containsKey("direct_passage")||result.results.get(0).match.exact!=0)
                throw new AssertionError("Unsafe double spacing preview at "+a.id);
            repaired++;
        }
        String report=cases+" boundaries, "+exact+" direct, "+repaired+" repaired, "+firstHit+" first ayahs ranked first after two joins";
        if(cases!=113||exact!=108||repaired<77||firstHit<93)throw new AssertionError(report);
        System.out.println("Arabic previews checked across "+report);
    }

    /** Take the first eligible five-plus-five boundary of each Surah.
     * Change a letter on the left and remove a space on the right. */
    private static void checkMixedPreviews(List<SearchEngine.Document> documents,SearchEngine engine){
        int previous=0,cases=0,recovered=0;
        for(int i=1;i<documents.size();i++){
            Ayah a=documents.get(i-1).ayah,b=documents.get(i).ayah;
            if(a.surah==previous||a.surah!=b.surah)continue;
            List<String> left=Arabic.tokens(Arabic.tolerant(a.arabic)),right=Arabic.tokens(Arabic.tolerant(b.arabic));
            if(left.size()<5||right.size()<5)continue;
            List<String> words=new ArrayList<>(left.subList(left.size()-5,left.size()));
            words.addAll(right.subList(0,5));
            int change=1;
            while(change<=3&&words.get(change).length()<4)change++;
            if(change>3)continue;
            previous=a.surah;
            cases++;
            String word=words.get(change);
            words.set(change,word.charAt(0)+(word.charAt(1)=='ج'?"ع":"ج")+word.substring(2));
            words.set(6,words.get(6)+words.remove(7));
            SearchEngine.Response response=engine.searchArabicPreview(String.join(" ",words),8);
            QuranPassage span=response.passage;
            if(span==null)continue;
            if(!span.approximate||span.first!=a.number||span.last!=b.number||span.surah!=a.surah
                    ||span.spacingChanges!=1||span.wordChanges!=1||response.results.get(0).match.exact!=0)
                throw new AssertionError("Wrong or unmarked mixed preview at "+a.id);
            recovered++;
        }
        if(cases!=97||recovered<80)throw new AssertionError("Mixed previews "+recovered+"/"+cases);
        System.out.println("Spacing and spelling together across ayahs: "+recovered+"/"+cases+" labelled spans");
    }

    public static void main(String[] args)throws Exception {
        List<SearchEngine.Document> documents=new ArrayList<>();
        for(String line:Files.readAllLines(Paths.get(args[0]),StandardCharsets.UTF_8)) {
            String[] p=line.split("\t",-1);String text=decode(p[3]);
            documents.add(new SearchEngine.Document(new Ayah(Integer.parseInt(p[0]),Integer.parseInt(p[1]),text,References.sha256(text),Integer.parseInt(p[2])),decode(p[4]),decode(p[5])));
        }
        long started=System.nanoTime();SearchEngine engine=new SearchEngine(documents);
        if(documents.size()!=6236)throw new AssertionError("Full corpus required");
        for(int i=0;i<documents.size();i++)if(RecitationAddress.globalNumber(documents.get(i).ayah)!=i+1)
            throw new AssertionError("Audio address drift at "+documents.get(i).ayah.id);
        System.out.println("Whole-ayah audio coordinates: all 6,236 one-based addresses verified");
        Ayah unique=documents.get(4).ayah;
        if(engine.uniqueRecitation(TextMatch.tokens(unique.arabic))!=unique
                ||engine.uniqueRecitation(TextMatch.tokens(documents.get(0).ayah.arabic))!=null)
            throw new AssertionError("Fast recitation lookup must distinguish 1:5 from the repeated Bismillah");
        VoiceTranscript.Update recited=new VoiceTranscript().accept(1,Collections.singletonList(unique.arabic),false,0);
        VoiceFollowTracker tracker=new VoiceFollowTracker();
        Ayah distant=documents.get(5100).ayah;
        VoiceFollowTracker.Candidate located=tracker.locateRecitation(engine,recited,distant.id,distant.ordinal);
        if(located==null||!located.id.equals(unique.id)||!located.isReposition())
            throw new AssertionError("Distinctive distant primary did not locate 1:5 across the complete Quran");
        System.out.println("Global recitation lookup: unique location and repeated preface verified");
        checkRecitationWindows(documents,engine);
        checkOpeningPreviews(documents,engine);
        checkMixedPreviews(documents,engine);
        multiAyahPartials(documents,engine,3,5078,5046);
        multiAyahPartials(documents,engine,4,2638,2627);
        multiAyahPartials(documents,engine,5,1570,1570);
        continuousReading(documents,false);
        continuousReading(documents,true);
        for(String[] test:new String[][]{
                {"قل هوالله احذ","Q:112:1"},{"اهدناالصراط المستقين","Q:1:6"},
                {"اهذناالصراط المستقيم","Q:1:6"},{"بسمالله الرحمن الرخيم","Q:1:1"},
                {"الحمدلله رب العالمين","Q:1:2"}}){
            SearchEngine.Result hit=engine.search(test[0],1).results.get(0);
            if(!hit.ayah.id.equals(test[1])||!hit.match.spacingRepaired||hit.match.verifiedSpacing
                    ||hit.match.phrase||hit.match.exact!=0||hit.reference||!hit.evidenceQuery.isEmpty())
                throw new AssertionError("Combined spelling/spacing rank or evidence drift: "+test[0]);
        }
        System.out.println("Joined words with a spelling variation: five first results and labels verified");
        String[][] cases={
            {"2:255","Q:2:255"},{"٢:٢٥٥","Q:2:255"},{"۲:۲۵۵","Q:2:255"},
            {"قل هو الله أحد","Q:112:1"},{"قل هو الله احد","Q:112:1"},
            {"قُلْ هُوَ ٱللَّهُ أَحَدٌ","Q:112:1"},{"قل هو الله احذ","Q:112:1"},
            {"مالك يوم الدين","Q:1:4"},{"يمو الدين","Q:1:4"},{"اهدنا الصراط المستقيم","Q:1:6"},
            {"بسم الله الرحمن الرحيم","Q:1:1"},{"الرحمن الرحيم","Q:1:3"},
            {"إن مع العسر يسرا","Q:94:6"},{"ان مع العسر يسرا","Q:94:6"},
            {"allazena yomenona bil gaib wa yuqimunas salat","Q:2:3"},
            {"अल्लज़ीना यूमिनून बिल गैब व यूकीमून अस्सलात","Q:2:3"},
            {"صبر صلاة","Q:2:45"},{"الصلاة صبر","Q:2:45"},
            {"المستقيم اهدنا","Q:1:6"},{"قل احذ","Q:112:1"},
            {"قل هوالله احد","Q:112:1"},
            {"قلهواللهاحد","Q:112:1"},
            {"ولاتقتلواانفسكم","Q:4:29"},{"ولاتقتلوا انفسكم","Q:4:29"},{"ولا تقتلواانفسكم","Q:4:29"},
            {"ولات حين مناص","Q:38:3"},
            {"الصبر नमाज़","Q:2:45"},
            {"rahman rahim","Q:1:3"},{"rahim rahman","Q:1:3"},{"rahmaan raheem","Q:1:3"},
            {"रहमान रहीम","Q:1:3"},
            {"alpha beta gamma delta epsilon zeta theta iota kappa lambda أعطيناك الكوثر mu nu xi omicron","Q:108:1"}
        };
        int hit=0;double reciprocal=0;List<Long> times=new ArrayList<>();
        for(String[] test:cases) {
            SearchEngine.Response response=engine.search(test[0],10);times.add(response.elapsedNanos);
            int rank=-1;for(int i=0;i<response.results.size();i++)if(response.results.get(i).ayah.id.equals(test[1])){rank=i+1;break;}
            if(rank<0)throw new AssertionError("Missing "+test[1]+" for "+test[0]+"; got "+response.results.stream().map(r->r.ayah.id).collect(java.util.stream.Collectors.toList()));
            if(test[1].equals("Q:2:3")&&rank!=1)throw new AssertionError("Pronunciation query should rank 2:3 first");
            if(test[0].equals("يمو الدين")&&rank!=1)throw new AssertionError("Adjacent literal context lost the short Arabic transposition repair");
            if(test[0].startsWith("rah")||test[0].equals("रहमान रहीम")){
                if(rank!=1)throw new AssertionError("Direct remembered passage lost to a preface or vowel collision");
                SearchEngine.Result first=response.results.get(0);
                if(!first.pronunciation||first.match.exact!=0||first.match.phrase)
                    throw new AssertionError("Roman pronunciation became an exact original quotation");
            }
            hit++;reciprocal+=1.0/rank;
        }
        for(String[] test:new String[][]{
                {"قل هو الله احد","Q:112:1"},{"الحمد لله رب العالمين","Q:1:2"},
                {"يمو الدين","Q:1:4"},{"اهدنا الصراط المستقيم","Q:1:6"},
                {"بسم الله الرحمن الرحيم","Q:1:1"},{"ولاتقتلواانفسكم","Q:4:29"}}){
            SearchEngine.Response response=engine.searchRecitation(test[0],16);
            if(response.results.isEmpty()||!response.results.get(0).ayah.id.equals(test[1]))
                throw new AssertionError("Source-only recitation candidate failed: "+test[0]);
            if(response.results.stream().anyMatch(result->result.meaning||result.pronunciation)
                    ||response.trace.getOrDefault("gloss_bm25",0)!=0||response.trace.getOrDefault("phonetic",0)!=0)
                throw new AssertionError("Non-Arabic fields entered the reader candidate lane");
            if(!response.query.equals(test[0]))throw new AssertionError("Reader lookup rewrote recognized speech");
        }
        System.out.println("Source-only Arabic recitation: six full-corpus spelling, spacing and negation cases passed");
        String[] absent={"quantum flux capacitor","blockchain spaceship","galactic teleportation","neutrino supercomputer",
            "unicorn telescope","cryptographic nanobot","स्मार्टफोन ब्लूटूथ","क्वांटम कम्प्यूटर","مصطلحغيرموجودتجريبيا",
            "999:999","2:999","0:1","115:1","1:8","teleporting llama","abcdefzzzzz","फ्लक्स कैपेसिटर",
            "ہولوگرافک کمپیوٹر","extraterrestrial skateboard","प्लूटोनियम स्मार्टवॉच"};
        for(String query:absent){SearchEngine.Response r=engine.search(query,10);
            if(!r.results.isEmpty()||r.fragments!=null)throw new AssertionError("False positive for engineered absent query: "+query);}
        Set<String> expectedPair=new HashSet<>();
        for(SearchEngine.Document document:documents){
            List<String> words=Arabic.tokens(Arabic.tolerant(document.ayah.arabic));
            if(words.contains("الله")&&words.contains("عليم"))expectedPair.add(document.ayah.id);
        }
        Set<String> actualPair=new HashSet<>();
        for(SearchEngine.Result result:engine.search("الله عليم",6236).results)actualPair.add(result.ayah.id);
        if(expectedPair.isEmpty()||!actualPair.containsAll(expectedPair))throw new AssertionError("Two literal Quran words lost known corpus occurrences");
        System.out.println("Two-word Quran coverage: all "+expectedPair.size()+" literal co-occurrences remain reachable");
        SearchEngine.Response repairedSpace=engine.search("قل هوالله احد",10);
        if(repairedSpace.variants.stream().noneMatch(v->v.spacingRepaired)||
            repairedSpace.variants.stream().anyMatch(v->!v.original.equals("قل هوالله احد")))
            throw new AssertionError("Real-corpus spacing repair lost original query provenance");
        for(String query:Arrays.asList("قلهواللهاحد","ولاتقتلواانفسكم","ولاتقتلوا انفسكم","ولا تقتلواانفسكم")){
            SearchEngine.Response response=engine.search(query,6236);
            String expected=query.startsWith("قل")?"Q:112:1":"Q:4:29";
            if(response.results.isEmpty()||!response.results.get(0).ayah.id.equals(expected))
                throw new AssertionError("Full-corpus joined Arabic ranking failed: "+query);
            SearchEngine.Result first=response.results.get(0);
            if(!first.match.spacingRepaired||!first.match.verifiedSpacing||first.match.exact!=0||first.match.phrase||first.evidenceQuery.isEmpty()
                    ||!response.query.equals(query))throw new AssertionError("Spacing evidence lost original query provenance");
            if(!query.startsWith("قل")&&response.results.stream().anyMatch(result->result.ayah.id.equals("Q:2:54")||result.ayah.id.equals("Q:4:66")))
                throw new AssertionError("Joined negative escaped through an original morphology or derived variant lane");
        }
        System.out.println("Joined Arabic source spans + protected negative boundaries: PASS");
        Map<String,Ayah> byId=new HashMap<>();for(SearchEngine.Document document:documents)byId.put(document.ayah.id,document.ayah);
        String mixed=byId.get("Q:94:6").arabic+" "+byId.get("Q:1:6").arabic;
        SearchEngine.Response split=engine.search(mixed,10);
        if(split.fragments==null||!split.gate.equals("FRAGMENTS_ONLY"))throw new AssertionError("Mixed Quran quotation was not separated");
        Set<String> cited=new HashSet<>();for(FragmentSearch.Fragment fragment:split.fragments.fragments)for(FragmentSearch.Hit match:fragment.alternatives)cited.add(match.ayah.id);
        if(!cited.containsAll(Arrays.asList("Q:94:6","Q:1:6")))throw new AssertionError("Mixed quotation lost a source");
        split=engine.search("لم "+mixed,10);
        if(split.fragments==null||split.fragments.unmatched.stream().noneMatch(range->range.text.equals("لم")))throw new AssertionError("Mixed quotation hid a negation");
        System.out.println("Full-corpus mixed quotation + unmatched negation: PASS");
        // Every coordinate resolves to the exact archived text, including prefatory basmala.
        for(SearchEngine.Document d:documents){SearchEngine.Response r=engine.search(d.ayah.id,1);
            if(r.results.size()!=1||!r.results.get(0).ayah.arabic.equals(d.ayah.arabic))throw new AssertionError("Coordinate identity drift");}
        int transitions=0;
        for(int i=0;i<documents.size();i++) {
            Ayah a=documents.get(i).ayah;SourceText source=new SourceText(a.arabic);
            List<String> keys=new ArrayList<>();for(SourceText.Token token:source.tokens)keys.add(token.key);
            if(!String.join(" ",keys).equals(Arabic.safe(a.arabic)))throw new AssertionError("Source token mapping drift: "+a.id);
            if(i+1<documents.size()&&documents.get(i+1).ayah.surah==a.surah){
                AyahTransition edge=new AyahTransition(a,documents.get(i+1).ayah);
                if(!edge.from.arabic.contains(edge.ending.text)||!edge.to.arabic.contains(edge.opening.text))throw new AssertionError("Transition excerpt drift");
                transitions++;
            }
        }
        if(transitions!=6122)throw new AssertionError("Missing within-surah transitions");
        System.out.println("Source-token mappings: 6,236 checked; consecutive ayah transitions: "+transitions);
        Collections.sort(times);
        System.out.printf(Locale.ROOT,"Corpus checks: 6,236 coordinates; %d/%d retrieval cases; %d absent queries; MRR@10 %.3f; JVM p95 %.1f ms; total %.1f s%n",
            hit,cases.length,absent.length,reciprocal/cases.length,times.get((int)Math.ceil(times.size()*.95)-1)/1e6,(System.nanoTime()-started)/1e9);
    }

    /** Exact text probes, independent of any phone's acoustic recognizer. */
    private static void multiAyahPartials(List<SearchEngine.Document> documents, SearchEngine engine,
                                         int span, int expectedProbes, int expectedLocations) {
        int probes=0, located=0;
        VoiceFollowTracker tracker=new VoiceFollowTracker();
        for(int i=span-1;i<documents.size();i++) {
            int start=i-span+1;
            Ayah first=documents.get(start).ayah, last=documents.get(i).ayah;
            if(first.surah!=last.surah)continue;
            List<String> begin=TextMatch.tokens(first.arabic),end=TextMatch.tokens(last.arabic);
            if(begin.size()<2||end.size()<2)continue;
            List<String> words=new ArrayList<>(begin.subList(begin.size()-2,begin.size()));
            for(int j=start+1;j<i&&words.size()<=VoiceTranscript.SEARCH_TOKENS;j++)
                words.addAll(TextMatch.tokens(documents.get(j).ayah.arabic));
            words.addAll(end.subList(0,2));
            if(words.size()>VoiceTranscript.SEARCH_TOKENS||String.join("",words).length()<14)continue;
            probes++;
            VoiceTranscript.Update update=new VoiceTranscript().accept(1,
                    Collections.singletonList(String.join(" ",words)),false,0);
            Ayah distant=documents.get((i+documents.size()/2)%documents.size()).ayah;
            VoiceFollowTracker.Candidate candidate=tracker.locateRecitation(engine,update,distant.id,distant.ordinal);
            if(candidate==null)continue;
            if(!candidate.id.equals(last.id)||candidate.match.activeWordIndex!=1
                    ||candidate.match.matched!=2||candidate.match.exact!=2)
                throw new AssertionError("Three-ayah source location drift at "+last.id);
            located++;
        }
        // The pinned corpus contains repeated runs. Losing a previously
        // located endpoint or accepting every duplicate requires review.
        if(probes!=expectedProbes||located!=expectedLocations)
            throw new AssertionError("Unexpected "+span+"-ayah coverage "+located+"/"+probes);
        System.out.println(span+"-ayah source positions verified "+located+"/"+probes);
    }

    /** Fresh start at each surah. Exercise both verbatim finals and growing, unvocalized Android callbacks. */
    private static void continuousReading(List<SearchEngine.Document> documents,boolean partials) {
        List<Ayah> corpus=new ArrayList<>();
        for(SearchEngine.Document doc:documents)corpus.add(doc.ayah);
        VoiceFollowTracker tracker=new VoiceFollowTracker();
        VoiceTranscript transcript=new VoiceTranscript();
        Ayah current=null;
        int early=0,eligible=0;
        for(int i=0;i<corpus.size();i++){
            Ayah expected=corpus.get(i);
            if(expected.number==1){
                tracker.reset();transcript.reset();current=expected;
            }
            List<String> words=partials?TextMatch.tokens(expected.arabic):Collections.emptyList();
            int prefixes=words.size()>3?3:0;
            if(prefixes>0)eligible++;
            for(int step=0;step<=prefixes;step++){
                long now=i*3000L+step*450L;
                boolean done=step==prefixes;
                String heard=partials?String.join(" ",words.subList(0,done?words.size():step+1)):expected.arabic;
                VoiceTranscript.Update update=transcript.accept(i+1,Collections.singletonList(heard),done,now);
                List<String> phrases=Collections.singletonList(VoiceTranscript.trailingQuery(update.primaryContextHypotheses.get(0),10));
                Map<String,VoiceFollowTracker.Candidate> candidates=new LinkedHashMap<>();
                List<Ayah> nearby=corpus.subList(Math.max(0,current.ordinal-VoiceFollowTracker.REVISIT_RADIUS),
                        Math.min(corpus.size(),current.ordinal+11));
                tracker.addLocalCandidates(candidates,nearby,phrases,update,current.id,current.ordinal);
                VoiceFollowTracker.Candidate target=tracker.update(new ArrayList<>(candidates.values()),update,
                        VoiceFollowTracker.evidenceKey(phrases),current.id,current.ordinal,now);
                if(target!=null)current=corpus.get(target.ordinal);
                if(!done&&step==2&&target!=null){
                    if(current!=expected)throw new AssertionError("Third word of "+expected.id+" selected "+target.id);
                    early++;
                }
                if(done&&(current!=expected||!partials&&target==null))
                    throw new AssertionError("Sequential final for "+expected.id+" selected "+(target==null?"nothing":target.id));
            }
        }
        if(partials)System.out.println("Incremental local reader simulation: "+corpus.size()+" final positions, "
                +early+"/"+eligible+" third-word matches");
        else System.out.println("Verbatim local reader simulation: "+corpus.size()+" ayahs in 114 consecutive sequences");
    }
}
