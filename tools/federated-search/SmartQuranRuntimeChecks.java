package com.aaris.quran;

import android.content.Context;
import com.aaris.quran.core.*;
import java.io.File;
import java.util.*;

/** Actual bundled-corpus search checks and diagnostic host timings, never a phone benchmark. */
public final class SmartQuranRuntimeChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static Set<String> ids(SearchEngine.Response response){
        Set<String> ids=new HashSet<>();for(SearchEngine.Result result:response.results)ids.add(result.ayah.id);return ids;
    }
    private static int rank(SearchEngine.Response response,String id){
        for(int i=0;i<response.results.size();i++)if(response.results.get(i).ayah.id.equals(id))return i+1;
        return -1;
    }
    private static void passagePreviews(SearchEngine engine) {
        String[][] cases = {
                {"qul huwallahu ahad allahus samad", "112:1–2"},
                {"qul huwallahu ahadallahus samad", "112:1–2"},
                {"qulhuwallah uahadallahussamad", "112:1–2"},
                {"qulhuwallahuahadallahussamad", "112:1–2"},
                {"alhamdulillahi rabbil alameenarrahmanir raheem", "1:2–3"},
                {"कुल हुवल्लाहु अहद अल्लाहुस समद लम यलिद वलम यूलद", "112:1–3"},
                {"قل هو الله احد allahus samad", "112:1–2"},
                {"qul huwa allahu ahad allahus samad lam yalid wa lam yulad", "112:1–3"},
                {"alhamdulillahi rabbil alameen arrahmanir raheem", "1:2–3"},
                {"qul auzu birabbin nas malikin nas ilahin nas", "114:1–3"}
        };
        for (String[] example : cases) {
            String text = example[0];
            long start = System.nanoTime();
            FederatedSearch.Plan plan = new FederatedSearch.Plan(List.of(text),UnifiedQuery.QURAN,null);
            FederatedSearch.QuranLane early = FederatedSearch.previewPassage(engine,plan,null);
            long ready = System.nanoTime();
            check(early != null && early.provisional && early.orderedResponse.passage.pronunciation
                    && early.orderedResponse.passage.reference().equals(example[1]),"Wrong early passage for " + text);
            FederatedSearch.QuranLane full = FederatedSearch.quran(engine,List.of(text),UnifiedQuery.QURAN,true,null);
            check(full.orderedResponse != null && full.orderedResponse.passage.reference().equals(example[1])
                    && full.orderedResponse.query.equals(text),"Passage changed after ranking " + text);
            List<FederatedSearch.Entry> merged = FederatedSearch.merge(full,null);
            int index = 0;
            for (String id : early.entries.keySet()) {
                FederatedSearch.Entry entry = merged.get(index++);
                check(entry.id.equals(id) && !entry.reference() && entry.match().exact == 0
                        && entry.match().pronunciation && entry.quran.evidenceQuery.isEmpty(),"Unverified highlight in " + text);
            }
            System.out.printf(Locale.ROOT,"Passage %s preview %.1f ms, full ranking %.1f ms%n",
                    example[1], (ready-start)/1e6, (System.nanoTime()-ready)/1e6);
        }
        for (String input : List.of("allahus samad yalid walam yulad", "allahus samad qul huwallahu ahad",
                "qul huwallahu ahad allahus samad lam yalid", "112:1", "सूरह बकरा आयत दो सौ पचपन"))
            check(engine.previewPassage(input)==null,"Unexpected passage for " + input);
        FederatedSearch.Plan alternate = new FederatedSearch.Plan(List.of("light",cases[0][0]),UnifiedQuery.QURAN,null);
        check(FederatedSearch.previewPassage(engine,alternate,null)==null,"No sound-only preview from a secondary hypothesis");
    }

    private static void spokenInitials(SearchEngine engine) {
        String[][] groups = {
                {"ألف لاميم","2:1","3:1","29:1","30:1","31:1","32:1"},
                {"ألف لام ميم","2:1","3:1","29:1","30:1","31:1","32:1"},
                {"حا ميم","40:1","41:1","42:1","43:1","44:1","45:1","46:1"},
                {"ألف لام را","10:1","11:1","12:1","14:1","15:1"},
                {"ألف لام ميم صاد","7:1"},{"ألف لام ميم راء","13:1"},
                {"كاف ها يا عين صاد","19:1"},{"طا ها","20:1"},{"طا سين ميم","26:1","28:1"},
                {"طا سين","27:1"},{"يا سين","36:1"},{"عين سين قاف","42:2"}
        };
        for (String[] group : groups) {
            String query = group[0];
            List<FederatedSearch.Entry> ranked = FederatedSearch.merge(
                    FederatedSearch.quran(engine,List.of(query),UnifiedQuery.QURAN,true,null),null);
            check(ranked.size() == group.length-1, "Unexpected number of spoken openings for " + query);
            // Ties can prefer shorter verses. Check every attested occurrence.
            Set<String> expected=new HashSet<>();
            for(int i=1;i<group.length;i++)expected.add("Q:"+group[i]);
            for(int i=1;i<group.length;i++) {
                FederatedSearch.Entry hit=ranked.get(i-1);
                check(expected.remove(hit.id) && hit.match().pronunciation && hit.match().exact==0
                        && !hit.reference() && hit.query.equals(query) && hit.quran.evidenceQuery.isEmpty(),
                        "Wrong spoken initial or evidence for "+query+" at "+i+" got "+hit.id);
            }
        }
        for(String input : List.of("ألف لا ميم","ألف لام","ألف لام ميم لا")){
            for(SearchEngine.Result result:engine.searchArabicPreview(input,15).results)
                check(!result.reasons.contains("Opening letters by pronunciation"),"Unverified opening "+input);
        }
    }

    public static int run(Context context)throws Exception{
        checks=0;long started=System.nanoTime();
        try(ContentStore content=new ContentStore(context);TranslationStore translations=new TranslationStore(context)){
            boolean cancelled=false;Thread.currentThread().interrupt();
            try{translations.searchFields();}catch(java.util.concurrent.CancellationException expected){cancelled=true;}
            finally{Thread.interrupted();}
            check(cancelled,"A cancelled cold search must stop before normalizing the complete translation corpus");
            SearchEngine engine=content.buildSearch(translations);
            System.out.printf(Locale.ROOT,"Smart Quran actual-factory cold build: %.1f ms%n",(System.nanoTime()-started)/1e6);
            spokenInitials(engine);
            passagePreviews(engine);
            // The real source+translation factory, including both the typed
            // and the bounded speech entry points. No test vocabulary is indexed.
            String[][] difficult={
                {"الحمد لله رب العالمين","1:2"},{"الحمد للہ رب العالمین","1:2"},
                {"العالمين الحمد لله","1:2"},{"اياك نعبد نستعين","1:5"},
                {"يغم الدين","1:4"},{"قل هو الله احمد","112:1"},
                {"الحمد العال","1:2"},{"اهدنا المست","1:6"},{"اياك نستع","1:5"},
                {"نور السماو","24:35"},{"مالك يوم الد","1:4"},
                {"الحمد لله rabbil alameen","1:2"},{"الحمد لله रब्बिल आलमीन","1:2"},
                {"अल्हम्दुलिल्लाह रब्बिल आलमीन","1:2"},{"कुल हुवल्लाह अहद","112:1"},
                {"qul huwallahu ahad","112:1"},{"qul hu Allah ahad","112:1"},
                {"कुल هو अल्लाह अहद","112:1"},{"कुल huwa allah احد","112:1"},
                {"alhamdulillahi rabbil alamin","1:2"},{"alhamdu rabbil alameen","1:2"},
                {"alhamdulilah rab lil almin","1:2"},{"alhamdu lillahi rabbil ala","1:2"},
                {"ذکر dil sukoon","13:28"},{"अल्लाह zikr दिल sukoon","13:28"},
                {"اللہ کے ذکر سے دلوں کو اطمینان","13:28"},
                {"الله لا اله الا هو الحي القيوم لا تاخذه سنة","2:255"},
                {"كل نفس ذائقة الموت وانما توفون","3:185"},
                {"انا اعطيناك الكو","108:1"},{"inna atainakal kausar","108:1"},
                {"इन्ना आतैनाकल कौसर","108:1"},{"قل اعوذ birabbil falaq","113:1"},
                {"qul auzu bi rabbil falaq","113:1"},{"برب الفلق قل","113:1"},
                {"اقرأ बिस्मि rabbika","96:1"},{"اقرا باسم الذي خلق","96:1"},
                {"सबर और नमाज","2:45"},{"صبْر اور نماز","2:45"},
                {"सब्र नमाज","2:45"},{"sabrr aur namaz","2:45"},
                {"لکم دینکم ولی دین","109:6"},{"lakum deenukum waliya deen","109:6"},
                {"تبت يدا لهب وتب","111:1"},{"ان الانسان خسر","103:2"},
                {"इन्न मअल उसरि युसरा","94:6"},{"lakumdeenukumwaliyadeen","109:6"},
                {"فباي الاء rabbikuma tukazziban","55:13"},{"الله نر السماو","24:35"},
                {"دلوں کو سکون ملتا ہے اللہ کے ذکر سے","13:28"},{"رب زدنی علما والی آیت بتائیں","20:114"},
                {"قل اعوذ बि रब्बिल फलक","113:1"},{"ina anzalnahu fi laylatil qadr","97:1"},
                {"फबिअय्यि आलाइ रब्बिकुमा तुकज्जिबान","55:13"},{"سبحانك اني كنت","21:87"}
            };
            for(int i=0;i<difficult.length;i++){
                String text=difficult[i][0],id="Q:"+difficult[i][1];
                boolean voice=(i&1)==1;
                List<String> input=Collections.singletonList(text);
                if(voice)input=new VoiceTranscript().accept(1,input,false,0).searchHypotheses;
                List<FederatedSearch.Entry> matches=FederatedSearch.merge(
                        FederatedSearch.quran(content,()->engine,input,UnifiedQuery.QURAN,voice,null),null);
                check(!matches.isEmpty()&&matches.get(0).id.equals(id),"First result for "+text+" should be "+id);
                FederatedSearch.Entry hit=matches.get(0);
                check(hit.query.equals(text)&&hit.quran.ayah.arabic.equals(content.ayah(id).arabic),
                        "Search must retain the original query and source for "+text);
                if(hit.match().pronunciation)check(!hit.match().phrase&&hit.match().exact==0
                        &&!hit.reference(),"Inferred sounds cannot prove a quotation");
            }
            SearchEngine.Result remembered = engine.search("allah kisi jaan par bojh",5).results.get(0);
            check(remembered.ayah.id.equals("Q:2:286") && remembered.meaning && !remembered.match.phrase
                    && remembered.match.exact == 0 && !remembered.reference,
                    "A compact Hinglish paraphrase is a meaning result, never an exact quote");
            for (String request : List.of("surah baqara ayat do sau pachpan","सूरह बकरा आयत दो सौ पचपन",
                    "سورہ بقرہ آیت دو سو پچپن"))
                check(QuranReference.suggestNamedAyah(request).canonical.equals("2:255")
                        && !QuranReference.parse(request).isReference(),"Spoken title preview keeps a deliberate tap");
            List<String> late = Arrays.asList("قل اعوذ بحفظ الفلق","قل اعوذ بمثل الفلق",
                    "قل اعوذ بحال الفلق","قل اعوذ برب الفلق");
            List<FederatedSearch.Entry> rescued = FederatedSearch.merge(
                    FederatedSearch.quran(content,()->engine,late,UnifiedQuery.QURAN,true,null),null);
            check(!rescued.isEmpty() && rescued.get(0).id.equals("Q:113:1") && rescued.get(0).hypothesis==3
                    && rescued.get(0).query.equals(late.get(3)) && !rescued.get(0).reference(),
                    "A unique, one-word provider correction keeps its actual origin");
            for (String different : List.of("قل اعوذ برب الناس","قل اعوذ لا الفلق","اهدنا الصراط المستقيم")) {
                List<String> alternatives = new ArrayList<>(late);
                alternatives.set(3,different);
                FederatedSearch.QuranLane rejected = FederatedSearch.quran(content,()->engine,alternatives,
                        UnifiedQuery.QURAN,true,null);
                check(rejected.entries.values().stream().noneMatch(hit->hit.hypothesis==3),
                        "A reserve cannot change polarity or substitute an unrelated passage");
            }
            check(engine.exactSpeechAyah("فباي الاء ربكما تكذبان") == null,
                    "A repeated refrain does not uniquely identify a coordinate");
            for(String noise:Arrays.asList("الرحمن الرحيم xyzabc qzxw","الله في blahzz qqq","قل هو الله qwerty asdfgh"))
                check(engine.search(noise,10).results.isEmpty(),"Incidental overlap surfaced for "+noise);
            System.out.println("Full-corpus difficult queries at rank one: "+difficult.length+"/"+difficult.length);
            for(String coordinate:new String[]{"1:1","1:7","2:1","2:2","2:277","2:286","3:1","106:3","114:6"}){
                Ayah row=content.ayah("Q:"+coordinate);
                List<Ayah> window=content.followWindow(row);
                check(window.size()<=14&&window.get(0).ordinal==Math.max(0,row.ordinal-3)
                        &&window.get(window.size()-1).ordinal==Math.min(6235,row.ordinal+10),"Bounded canonical reader window");
                for(int i=1;i<window.size();i++)check(window.get(i).ordinal==window.get(i-1).ordinal+1,
                        "No gap at Surah or cache boundaries");
            }
            String ikhlas="قل هو الله احد الله الصمد لم يلد ولم يولد";
            for(String[] sample:new String[][]{
                    {"هل لم يجعل كيدهم في تضليل","Q:105:2"},
                    {"هَلْ لَمْ يَجْعَلْ كَيْدَهُمْ فِي تَضْلِيلٍ","Q:105:2"},
                    {"هل لم ترى كيف فعل ربك بأصحاب الفيل","Q:105:1"},
                    {"أ لم نشرح لك صدرك","Q:94:1"}}) {
                List<String> request=Collections.singletonList(sample[0]);
                FederatedSearch.QuranLane voice=FederatedSearch.quran(engine,request,UnifiedQuery.QURAN,true,null);
                FederatedSearch.Entry top=FederatedSearch.merge(voice,null).get(0);
                check(top.id.equals(sample[1]) && top.response.trace.containsKey("spoken_question")
                        && !top.match().phrase && top.match().exact==0 && top.query.equals(sample[0]),
                        "Qualified voice suggestion for "+sample[0]+" got "+top.id);
                check(FederatedSearch.quran(engine,request,UnifiedQuery.QURAN,false,null).responses.stream()
                        .noneMatch(r->r.trace.containsKey("spoken_question")), "Speech suggestion leaked into typed retrieval");
            }
            for(String invalid:Arrays.asList("هل يجعل كيدهم في تضليل","هل لن يجعل كيدهم في تضليل",
                    "هل لم يجعل كيدهم لا تضليل","هل لم يجعل كيدهم في","هل لم يجعل كيدهم في تضليل 4",
                    "أ لم نشرح صدرك لك","هل لم نشرح لك صدرك شيئا"))
                check(engine.spokenQuestion(invalid)==null,"No dropped or reordered words in "+invalid);
            for(String[] heard:new String[][]{
                    {"فاليعبد رب هذا البيت","106:3"},{"وإلى ربك فرغم","94:8"},
                    {"فذلك الذي يدعوا اليتي","107:2"},{"فإن مع العسي يسترى","94:5"}}){
                List<String> request=Collections.singletonList(heard[0]);
                FederatedSearch.QuranLane spoken=FederatedSearch.quran(engine,request,UnifiedQuery.QURAN,true,null);
                FederatedSearch.Entry top=FederatedSearch.merge(spoken,null).get(0);
                check(top.id.equals("Q:"+heard[1]),"Ordered whole voice result for "+heard[0]+" got "+top.id);
                check(!top.match().phrase&&top.query.equals(heard[0])&&top.quran.passage==null,
                        "Partial voice evidence remains partial");
                check(FederatedSearch.quran(engine,request,UnifiedQuery.QURAN,false,null).closeVoiceAyah==null,
                        "Do not use speech ordering for typed searches");
            }
            String misheard=ikhlas.replace("احد","احمد");
            for (String[] sample : new String[][]{
                    {ikhlas,"112","1","3"}, {misheard,"112","1","3"},
                    {"الحمد لله رب العالمين الرحمن الرحيم مالك يوم الدين","1","2","4"},
                    {"انا اعطيناك الكوثر فصل لربك وانحر ان شانئك هو الابتر","108","1","3"},
                    {"فان مع العسر يسرا ان مع العسر يسرا","94","5","6"},
                    {"والعصر ان الانسان لفي خسر","103","1","2"}}) {
                int first=Integer.parseInt(sample[2]),last=Integer.parseInt(sample[3]);
                for(boolean preview:new boolean[]{true,false}){
                    FederatedSearch.Plan plan=new FederatedSearch.Plan(Collections.singletonList(sample[0]), UnifiedQuery.ALL, null);
                    FederatedSearch.QuranLane lane=FederatedSearch.quran(content,()->engine,plan,true,null,preview);
                    List<FederatedSearch.Entry> ranked=FederatedSearch.merge(lane,null);
                    for(int verse=first;verse<=last;verse++){
                        FederatedSearch.Entry hit=ranked.get(verse-first);
                        check(hit.id.equals("Q:"+sample[1]+":"+verse),"Ordered passage rank for "+sample[0]);
                        check(hit.quran.passage!=null&&hit.quran.passage.approximate==sample[0].equals(misheard),
                            "Approximate match is distinguished in cold and full results");
                        check(hit.quran.ayah.arabic.equals(content.ayah(hit.id).arabic),"Display only original source Arabic");
                    }
                }
            }
            for(String joined:Arrays.asList(ikhlas.replace("احد الله","احدالله"),
                    ikhlas.replace("قل هو","قلهو").replace("احد الله","احدالله"),
                    ikhlas.replace("الله احد","اللها حد").replace("الصمد","الص مد"),
                    ikhlas.replace("احد الله","احدال له"),ikhlas.replace("الصمد","الص مد"))){
                for(boolean preview:new boolean[]{true,false}){
                    VoiceTranscript.Update words=new VoiceTranscript().accept(1,Collections.singletonList(joined),true,50);
                    FederatedSearch.Plan plan=new FederatedSearch.Plan(words.searchHypotheses,UnifiedQuery.ALL,null);
                    FederatedSearch.QuranLane lane=FederatedSearch.quran(content,()->engine,plan,true,null,preview);
                    List<FederatedSearch.Entry> hits=FederatedSearch.merge(lane,null);
                    check(lane.orderedResponse!=null&&lane.orderedResponse.passage.spacingRepaired
                            &&lane.orderedResponse.query.equals(joined),"Preserve the heard spacing in both search paths");
                    for(int i=0;i<3;i++)check(hits.get(i).id.equals("Q:112:"+(i+1))
                            &&hits.get(i).quran.ayah.arabic.equals(content.ayah(hits.get(i).id).arabic),
                            "Keep consecutive originals across a misplaced space");
                }
            }
            for(String uncertain:Arrays.asList("الله الرحمن الرحيم الحاقةما الحاقة",
                    "الله الرحمن الرحيم القارعةما القارعة","انما انت من المسحرينو ما انت الا بشر")){
                check(engine.searchArabicPreview(uncertain,10).passage==null&&engine.search(uncertain,10).passage==null,
                        "A split involving a protected particle must not boost a different passage");
            }
            FederatedSearch.QuranLane resolved=FederatedSearch.quran(engine,Arrays.asList(misheard,ikhlas),UnifiedQuery.ALL,true,null);
            List<FederatedSearch.Entry> ordered=FederatedSearch.merge(resolved,null);
            for(int i=0;i<3;i++)check(ordered.get(i).hypothesis==1&&ordered.get(i).id.equals("Q:112:"+(i+1)),
                    "A complete speech alternative resolves a one-word error without mixing hypotheses");
            FederatedSearch.QuranLane changed=FederatedSearch.quran(engine,Arrays.asList(ikhlas.replace("لم ",""),ikhlas),UnifiedQuery.ALL,true,null);
            check(changed.orderedResponse==null&&changed.entries.values().stream().noneMatch(e->e.quran.passage!=null),"Alternative omitting a protected particle cannot take over the passage");
            List<String> hypotheses=Arrays.asList(misheard,misheard+" كلمة",misheard+" كلام",misheard+" صوت",ikhlas);
            FederatedSearch.QuranLane rescue=FederatedSearch.quran(engine,hypotheses,UnifiedQuery.QURAN,true,null);
            check(FederatedSearch.merge(rescue,null).get(0).hypothesis==4&&rescue.responses.size()==4,
                    "A fifth provider hypothesis can prove a complete passage without five full scans");
            check(rank(engine.search("sood",10),"Q:2:275")==1,"Known topic must beat unrelated fuzzy spelling");
            check(rank(engine.search("मुझे इंसाफ की आयत दिखाओ",10),"Q:2:17")==-1,
                    "A spelling neighbor must not displace the requested topic");
            check(rank(engine.search("zikr dil sukoon",10),"Q:13:28")==1,"Three linked concepts retain a source witness");
            StringBuilder fatiha=new StringBuilder();
            for(int i=1;i<=7;i++)fatiha.append(content.ayah("Q:1:"+i).arabic).append(' ');
            VoiceTranscript.Update spoken=new VoiceTranscript().accept(1,Collections.singletonList(fatiha.toString()),true,1);
            check(spoken.searchHypotheses.get(0).equals(fatiha.toString().trim()),"Full spoken Fatiha fits the search window");
            List<SearchEngine.Result> all=engine.searchText(spoken.searchHypotheses.get(0),7).results;
            for(int i=0;i<7;i++)check(all.get(i).ayah.id.equals("Q:1:"+(i+1)),"Complete Fatiha preserves all seven ayahs");
            System.out.println("Ordered passages, provider alternatives and seven-ayah voice window: PASS");
            String[][] examples={
                {"मुझे नमाज और सब्र वाली आयत दिखाओ","Q:2:45"},
                {"सब्र नमाज के बारे में आयत दिखाओ","Q:2:45"},
                {"सब्र के बारे में आयत दिखाओ","Q:2:153"},
                {"find verses about parents kindness","Q:17:23"},
                {"माता पिता अच्छा व्यवहार","Q:17:23"},
                {"आयत जिसमें अल्लाह की रहमत से निराश मत हो","Q:39:53"},
                {"अल्लाह पक्षी आकाश","Q:16:79"},
                {"आकाश पक्षी अल्लाह","Q:16:79"},
                {"आसानी कठिनाई","Q:94:6"},
                {"mushkil asani","Q:94:6"}
            };
            for(String[] example:examples){
                SearchEngine.Response response=engine.search(example[0],10);int position=rank(response,example[1]);
                check(position>0,"A supported remembered request lost its source: "+example[0]+" -> "+ids(response));
                check(response.query.equals(example[0]),"Actual corpus retrieval replaced the query text");
                if(response.trace.containsKey("search_request"))
                    check(response.results.stream().allMatch(result->result.meaning&&!result.match.phrase),
                        "A cleaned search request was presented as an original exact quotation");
                System.out.printf(Locale.ROOT,"Smart Quran recall: %s -> %s rank %d; %.1f ms; %d candidates%n",
                    example[0],example[1],position,response.elapsedNanos/1e6,response.candidates);
            }
            for(String[] reordered:new String[][]{
                    {"सब्र नमाज","नमाज सब्र"},{"अल्लाह पक्षी आकाश","आकाश पक्षी अल्लाह"},
                    {"patience prayer","prayer patience"}}){
                check(ids(engine.search(reordered[0],6236)).equals(ids(engine.search(reordered[1],6236))),
                    "Reordering the same remembered words changed full-corpus recall: "+Arrays.toString(reordered));
            }
            for (String[] sample : new String[][] {
                    {"ألهاكم التكاثر", "Q:102:1"}, {"إيلافهم رحلة الشتاء والصيف", "Q:106:2"},
                    {"كما هداكم وإن كنتم", "Q:2:198"}}) {
                check(rank(engine.searchText(sample[0], 10), sample[1]) == 1,
                        "Ordinary spelling of a printed long vowel lost its source " + sample[0]);
            }
            String shifted = "قُلْهُ وَاللَّهُ أَحْدَ";
            for (SearchEngine.Response response : Arrays.asList(engine.searchText(shifted, 10),
                    engine.searchArabicPreview(shifted, 10))) {
                check(rank(response,"Q:112:1")==1, "Contiguous letters should outrank scattered spelling repairs");
                SearchEngine.Result top=response.results.get(0);
                check(top.match.verifiedSpacing && top.match.exact==0 && !top.match.phrase
                                && top.evidenceQuery.equals("قل هو الله احد") && response.query.equals(shifted),
                        "Shifted spaces retain the heard wording and separate source highlights");
            }
            for(String[] sample:new String[][]{
                    {"المستقيم اهدناالصراط","Q:1:6"},{"اهدناالصراطالمستقيم","Q:1:6"},
                    {"الحمدللهربالعالمين","Q:1:2"},{"احد قلهو الله","Q:112:1"},
                    {"كل هو الله اهد","Q:112:1"},{"الكوثر انااعطيناك","Q:108:1"},
                    {"ذلكالكتابلا ريبفيه","Q:2:2"}}){
                SearchEngine.Response response=engine.search(sample[0],10);
                check(rank(response,sample[1])==1,"Joined or spoken passage lost its actual source: "+sample[0]);
                SearchEngine.Result first=response.results.get(0);
                check(first.ayah.arabic.equals(content.ayah(sample[1]).arabic)&&response.query.equals(sample[0]),
                    "An Arabic search variation changed the original input or displayed source");
                check(first.match.coverage==1&&!first.reference&&!first.match.phrase&&!first.match.verifiedSpacing
                        &&first.evidenceQuery.isEmpty()&&(first.match.spacingRepaired||first.match.pronunciation),
                    "A full approximate window cannot become an exact quotation");
            }
            for(String negative:Arrays.asList("لا اهدناالصراط المستقيم","لا اهدنا السراط المستكيم","ولااهدناالصرطالمستقيم"))
                check(rank(engine.search(negative,6236),"Q:1:6")==-1,"A negative was dropped from "+negative);
            Ayah longAyah=content.ayah("Q:2:282");List<String> words=Arabic.tokens(Arabic.tolerant(longAyah.arabic));
            check(words.indexOf("عليم")-words.indexOf("تداينتم")>80,"Distant-word fixture no longer spans the long source");
            for(String[] sample:new String[][]{
                    {"يغم الدين","Q:1:4"},{"الحمددددد لله","Q:1:2"},{"اهسفا الصرط","Q:1:6"},
                    {"असीम दझा","Q:1:3"},{"مہربان نہغفت","Q:1:3"},{"alx praise","Q:1:2"}}){
                SearchEngine.Response result=engine.search(sample[0],10);
                check(rank(result,sample[1])==1,"Anchored typo lost its actual source: "+sample[0]);
                SearchEngine.Result first=result.results.get(0);
                check(result.query.equals(sample[0])&&!first.match.phrase&&!first.reference&&first.match.exact<first.match.total,
                    "Typed repairs cannot be called exact quotations or references");
                check(first.ayah.arabic.equals(content.ayah(sample[1]).arabic),"Repair changed the displayed source");
            }
            for(String query:Arrays.asList("تداينتم عليم","عليم تداينتم")){
                SearchEngine.Response response=engine.search(query,10);int position=rank(response,longAyah.id);
                check(position>0,"Source words separated by over80 positions were truncated: "+query);
                SearchEngine.Result result=response.results.get(position-1);
                check(result.ayah.arabic.equals(longAyah.arabic)&&result.match.matched==2,
                    "Distant retrieval must return the one unchanged canonical source");
            }
            for(String absent:Arrays.asList("हदीस खोजो जिसमें क्वांटम कंप्यूटर है",
                    "मुझे स्मार्टफोन ब्लूटूथ वाली आयत दिखाओ","find verses about quantum flux capacitor"))
                check(engine.search(absent,10).results.isEmpty(),"Scaffold-only overlap fabricated a result: "+absent);
            for(String query:Arrays.asList("ولا تقتلوا أنفسكم","أنفسكم ولا تقتلوا","ولاتقتلواانفسكم")){
                Set<String> hits=ids(engine.search(query,6236));
                check(hits.contains("Q:4:29")&&!hits.contains("Q:2:54")&&!hits.contains("Q:4:66"),
                    "New recall lanes weakened existing negative-source protection");
            }
            check(ids(engine.search("kill yourselves",6236)).contains("Q:2:54"),
                "Positive wording is retained as a control for the negative-source exclusion");
            for(String query:Arrays.asList("don't kill yourselves","yourselves don’t kill",
                    "न अपने आपको क़त्ल करो","ना अपने आपको क़त्ल करो")){
                SearchEngine.Response response=engine.search(query,6236);Set<String> hits=ids(response);
                check(hits.contains("Q:4:29")&&!hits.contains("Q:2:54"),
                    "An explicit contraction/Hindi negative was discarded or matched positive source wording: "+query);
                check(response.results.get(0).ayah.id.equals("Q:4:29"),"A supported negative request lost its best original source");
            }
            for(String[] sourceWords:new String[][]{
                    {"show mercy","Q:23:118"},{"tell them that the water","Q:54:28"},
                    {"أرني كيف تحيي الموتى","Q:2:260"},{"أعرض عن الجاهلين","Q:7:199"}}){
                SearchEngine.Response response=engine.search(sourceWords[0],10);
                check(!response.results.isEmpty()&&response.results.get(0).ayah.id.equals(sourceWords[1]),
                    "A boundary verb was mistaken for a request: "+sourceWords[0]);
                SearchEngine.Result first=response.results.get(0);
                check(!first.meaning&&first.match.total==TextMatch.tokens(sourceWords[0]).size(),
                    "Original source words were discarded as request metadata: "+sourceWords[0]);
                if(!Arabic.hasArabic(sourceWords[0]))check(first.match.phrase,
                    "An attested exact translation phrase lost its evidence label: "+sourceWords[0]);
            }
            for(String word:Arrays.asList("show","find","tell","أرني","أعرض"))
                check(!engine.search(word,10).results.isEmpty(),"A real source word was erased as an empty request: "+word);
            check(ids(engine.search("أعرض عن الجاهلين",6236)).equals(ids(engine.search("الجاهلين أعرض عن",6236))),
                "Moving a real Arabic source verb changed it into search metadata");
            Ayah target=content.ayah("Q:25:32");
            for(String query:Arrays.asList("25, 32","२५, ३२","سورة ٢٥ آية ٣٢","verse thirty-two of chapter twenty-five",
                    "कुरान में सूरह पच्चीस की आयत बत्तीस दिखाओ","mujhe surah 25 ki ayat 32 dikhao")){
                SearchEngine.Response response=engine.search(query,10);
                check(response.results.size()==1&&response.results.get(0).ayah.id.equals(target.id),
                    "The indexed parser disagrees with a direct Quran reference");
                SearchEngine.Response direct=SearchEngine.reference(query,target);
                check(direct.results.size()==1&&direct.results.get(0).ayah.arabic.equals(target.arabic),
                    "Index-free routing altered its canonical source");
            }
            int named=0;
            for(int surah=1;surah<=114;surah++){
                ContentStore.Surah meta=content.surah(surah);String id="Q:"+surah+":"+meta.count;
                check(QuranReference.ayahCount(surah)==meta.count,"Named parser disagrees with bundled Surah bounds");
                for(String name:Arrays.asList(meta.name,meta.arabic)){
                    for(String query:Arrays.asList("surah "+name+" ayah "+meta.count,"ayah "+meta.count+" surah "+name)){
                        QuranReference reference=QuranReference.parse(query);
                        check(reference.isValid()&&reference.ayahId().equals(id),"Bundled source name did not resolve: "+query);
                        SearchEngine.Response response=engine.search(query,10);
                        check(response.results.size()==1&&response.results.get(0).ayah.id.equals(id)&&response.results.get(0).reference,
                            "A source-named reference entered text retrieval instead of the exact source: "+query);
                        named++;
                    }
                    QuranReference invalid=QuranReference.parse("surah "+name+" ayah "+(meta.count+1));
                    check(invalid.state==QuranReference.State.INVALID,"Named reference silently accepted an out-of-range ayah");
                }
            }
            System.out.println("Bundled named Quran references: "+named+" Arabic/roman normal/reversed forms, all114 boundaries passed");
            List<Long> timings=new ArrayList<>();
            for(int round=0;round<3;round++)for(String[] example:examples)
                timings.add(engine.search(example[0],50).elapsedNanos);
            Collections.sort(timings);
            System.out.printf(Locale.ROOT,"Smart Quran warm host diagnostics: %d samples; median %.1f ms; p95 %.1f ms; max %.1f ms%n",
                timings.size(),timings.get(timings.size()/2)/1e6,timings.get((int)Math.ceil(timings.size()*.95)-1)/1e6,
                timings.get(timings.size()-1)/1e6);
        }
        return checks;
    }
    public static void main(String[] args)throws Exception{
        Context context=new Context(new File(args[0]),new File(args[1]));
        System.out.println("Smart Quran real-corpus checks: "+run(context)+" passed");
    }
}
