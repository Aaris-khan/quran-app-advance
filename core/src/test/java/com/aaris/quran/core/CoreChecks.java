package com.aaris.quran.core;

import java.time.ZonedDateTime;
import java.util.*;

/** Dependency-free behavioral regressions. Synthetic text is never shipped as evidence. */
public final class CoreChecks {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
    private static SearchEngine.Document doc(int n, String arabic, String hints) {
        return new SearchEngine.Document(new Ayah(1,n,arabic,References.sha256(arabic),n),hints);
    }
    private static Recall.Event event(String id,Recall.Kind kind,long at) {
        return new Recall.Event(id,"Q:1:1:W:1",kind,at,"session","Q:1:1");
    }
    public static void main(String[] args) {
        SearchEngine search=new SearchEngine(Arrays.asList(
            doc(1,"لا يعمل الرجل","work नहीं"),doc(2,"يعمل الرجل","work"),
            doc(3,"الكلمة الصحيحة","correct सही درست")));
        SearchEngine.Response coordinate=search.search("١:٢",10);
        check(coordinate.results.get(0).ayah.number==2,"Unicode coordinate");
        check(coordinate.results.get(0).reference,"Coordinate lookup must retain reference identity");
        check(search.search("1:9",10).results.isEmpty(),"Unknown coordinate must abstain");
        SearchEngine.Result exactText=search.search("الكلمة الصحيحة",10).results.get(0);
        check(exactText.strength==SearchEngine.Strength.STRONG_TEXT,"Exact text lane");
        check(!exactText.reference,"Exact source text is retrieval, not a coordinate reference");
        check(search.search("لا يعمل",10).results.stream().noneMatch(r->r.ayah.number==2),"Arabic negation preserved");
        check(search.search("work नहीं",10).results.stream().noneMatch(r->r.ayah.number==2),"Hindi negation preserved");
        check(!search.search("درست",10).results.isEmpty(),"Urdu must reach gloss lane");
        check(search.search("unicorn telescope",10).results.isEmpty(),"Unsupported query abstains");
        check(search.search("درست\nدرست",Collections.emptyList(),10).results.size()==search.search("درست",10).results.size(),"Explicit duplicate variants do not create evidence");
        SearchEngine repeated=new SearchEngine(Arrays.asList(doc(1,"كلمة واحدة","one"),doc(2,"كلمة كلمة واحدة","two")));
        check(repeated.search("كلمة كلمة",10).results.stream().noneMatch(r->r.ayah.number==1),"One token cannot satisfy repeated query words");
        check(search.search("درست",10).trace.get("gloss_bm25")>0,"Trace accounts for Urdu gloss candidates");
        String hugePrefix=("random filler words ".repeat(650));
        String hugeSuffix=(" more unrelated remembered wording".repeat(650));
        LongQuery.Plan hugePlan=LongQuery.plan(hugePrefix+" prayer wudu "+hugeSuffix);
        check(hugePlan.segmented&&hugePlan.windows.size()<=8&&hugePlan.sourceChars>16384,
            "Long pasted text is planned into bounded windows instead of rejected");
        check(hugePlan.windows.stream().anyMatch(w->w.contains("prayer")&&w.contains("wudu")),
            "Long-query planner keeps salient evidence even in the middle");
        SearchEngine hugeSearch=new SearchEngine(Arrays.asList(
            doc(1,"مصدر طويل","नमाज वुज़ू"),
            doc(2,"مصدر آخر","unrelated")));
        SearchEngine.Response hugeResponse=hugeSearch.search(hugePrefix+" prayer wudu "+hugeSuffix,10);
        check(!"QUERY_LIMIT".equals(hugeResponse.intent)&&!hugeResponse.results.isEmpty()&&hugeResponse.results.get(0).ayah.number==1,
            "Very long Quran query retrieves evidence without a query-limit failure");
        SearchEngine.Response expanded=search.search("1:2",Collections.singletonList(new SearchEngine.Query("1:3",SearchEngine.Origin.AI)),10);
        check(expanded.results.stream().anyMatch(r->r.ayah.number==2),"Original query retained alongside AI expansions");
        check(expanded.variants.stream().anyMatch(v->v.origin==SearchEngine.Origin.AI),"AI query provenance is retained");
        check(Arabic.glossSearch("raḥmān").equals("rahman"),"Latin accents searchable");
        check(!Arabic.glossSearch("की").equals(Arabic.glossSearch("क")),"Hindi signs must not be stripped");
        check(MeaningSearch.romanizeHindi("एक सहाबी ने नबी को वुज़ू करते देखा").contains("ek sahabi"),"Hindi gets a deterministic Hinglish search shadow");
        check(MeaningSearch.alternatives("prayer").contains("नमाज"),"Trusted concept aliases bridge English to Hindi");
        check(!MeaningSearch.alternatives("qibla").contains("kaaba")&&!MeaningSearch.alternatives("zakat").contains("charity"),"Related Islamic concepts are not collapsed into false synonyms");
        List<String> rememberedFocus=MeaningSearch.focusTokens(TextMatch.tokens("एक बार एक सहाबी ने नबी को वुज़ू करते देखा"));
        check(rememberedFocus.containsAll(Arrays.asList("एक","सहाबी","नबी","वुज़ू"))&&!rememberedFocus.contains("बार")&&!rememberedFocus.contains("करते")&&!rememberedFocus.contains("देखा"),"Meaning focus removes narrative scaffolding while preserving numeric/content evidence");
        check(MeaningSearch.focusTokens(TextMatch.tokens("एक रकात नमाज")).contains("एक"),"Numeric one is preserved outside the once/ek-baar phrase");
        check(MeaningSearch.focusTokens(TextMatch.tokens("नमाज के बाद नहीं")).containsAll(Arrays.asList("नमाज","बाद","नहीं")),"Meaning focus preserves order/negation terms");
        List<String> scaffold=MeaningSearch.focusTokens(TextMatch.tokens("ये कहाँ पर लिखा है कि दो रकात नमाज फर्ज के बाद ये करना है"));
        check(scaffold.containsAll(Arrays.asList("दो","रकात","नमाज","फर्ज","बाद"))&&
            !scaffold.contains("कहाँ")&&!scaffold.contains("लिखा")&&!scaffold.contains("ये")&&!scaffold.contains("करना"),
            "Remembered-question scaffolding cannot dominate concept retrieval");
        check(MeaningSearch.focusTokens(TextMatch.tokens("एक बार एक सहाबी ने नबी को देखा")).stream().filter("एक"::equals).count()==1,"Meaning lane deduplicates conversational repetition");
        check(MeaningSearch.focusTokens(TextMatch.tokens("नबी ने कहा नमाज")).contains("कहा")&&
            MeaningSearch.focusTokens(TextMatch.tokens("nabi ne kaha namaz")).contains("kaha"),"Said/kaha is content, not confused with where/kahan");
        check(!MeaningSearch.focusTokens(TextMatch.tokens("ye kaha likha hai ki do rakat namaz")).contains("kaha"),"Question-pattern kaha is treated as a kahan typo without weakening said/kaha");
        check(TextMatch.negative("nahi")&&TextMatch.negative("nahin")&&TextMatch.negative("नही"),"Common Hinglish/Hindi negation variants are protected");
        Map<String,List<String>> polarityRepairs=new HashMap<>();
        polarityRepairs.put("nahi",MeaningSearch.alternatives("nahi"));
        TextMatch negativeMatch=TextMatch.compare(
            Arrays.asList("namaz","nahi"),Arrays.asList("namaz","nahin"),polarityRepairs,Collections.emptyMap());
        TextMatch positiveMismatch=TextMatch.compare(
            Arrays.asList("namaz","nahi"),Arrays.asList("namaz"),polarityRepairs,Collections.emptyMap());
        check(negativeMatch.accepted&&!positiveMismatch.accepted,"Cross-language/roman negation may match only explicit negative evidence");
        String remembered="नमाज के लिए वुज़ू";
        SearchEngine recalled=new SearchEngine(Arrays.asList(
            doc(1,"مصدر اول",remembered+" "+MeaningSearch.romanizeHindi(remembered)),
            doc(2,"مصدر ثان","unrelated text")));
        SearchEngine.Result bridged=recalled.search("prayer wudu",10).results.get(0);
        check(bridged.ayah.number==1&&bridged.meaning,"Cross-language concept aliases retrieve and label meaning evidence");
        SearchEngine.Result romanDirect=recalled.search("namaz vuzu",10).results.get(0);
        check(romanDirect.ayah.number==1&&!romanDirect.meaning,"Literal Hinglish shadow remains a text match");
        check(MeaningSearch.usesConceptBridge(TextMatch.tokens("prayer wudu"),TextMatch.tokens("नमाज वुज़ू")),"Concept bridge detection is explicit");
        check(!MeaningSearch.usesConceptBridge(TextMatch.tokens("namaz vuzu"),TextMatch.tokens("namaz vuzu")),"Literal normalized words are not mislabeled as meaning");
        check(!MeaningSearch.usesConceptBridge(TextMatch.tokens("namaz vuzu"),TextMatch.tokens("नमाज वुज़ू")),"Cross-script transliteration stays text evidence");
        check(MeaningSearch.usesConceptBridge(TextMatch.tokens("prayer"),TextMatch.tokens("नमाज")),"True synonym translation is meaning evidence");
        check(!MeaningSearch.alternatives("nabi").contains("rasul")&&!MeaningSearch.alternatives("rasul").contains("nabi"),"Nabi and Rasul remain distinct concepts");
        check(!MeaningSearch.alternatives("roza").contains("fast"),"Ambiguous bare English fast is not a religious synonym");
        SearchEngine rememberedQuestion=new SearchEngine(Arrays.asList(
            doc(1,"مصدر ثالث","दो रकात नमाज फर्ज बाद करना"),
            doc(2,"مصدر رابع","कहाँ लिखा ये unrelated")));
        SearchEngine.Result conceptResult=rememberedQuestion.search("ये कहाँ पर लिखा है कि दो रकात नमाज फर्ज के बाद ये करना है",10).results.get(0);
        check(conceptResult.ayah.number==1&&conceptResult.meaning,"Quran remembered-question lane is ranked and labeled as meaning evidence");
        check(Arabic.safe("أَ").equals("أ"),"Safe lane preserves hamza");
        check(!Arabic.tolerant("نية").equals(Arabic.tolerant("نيه")),"Ta marbuta is not ha");
        ZonedDateTime late=ZonedDateTime.parse("2026-12-31T23:55+05:45[Asia/Kathmandu]");
        check(Recall.dueLabel(late.toInstant().toEpochMilli(), late).equals("Due now"),"Due at this instant");
        check(Recall.dueLabel(late.plusMinutes(10).toInstant().toEpochMilli(), late).equals("Tomorrow"),
                "A ten-minute delay can cross the local year boundary");
        ZonedDateTime spring=ZonedDateTime.parse("2026-03-07T23:50-05:00[America/New_York]");
        check(Recall.dueLabel(spring.plusHours(23).plusMinutes(15).toInstant().toEpochMilli(),spring).equals("In 2 days"),
                "A short DST day can put two midnights within 24 hours");
        ZonedDateTime fall=ZonedDateTime.parse("2026-11-01T00:15-04:00[America/New_York]");
        check(Recall.dueLabel(fall.plusHours(24).toInstant().toEpochMilli(),fall).equals("Later today"),
                "A repeated hour can keep a 24-hour delay on the same civil date");
        Recall.ConservativeScheduler scheduler=new Recall.ConservativeScheduler();
        Recall.State fresh=new Recall.State("Q:1:1");
        check(scheduler.nextInterval(fresh,Recall.Kind.HARD)<scheduler.nextInterval(fresh,Recall.Kind.GOOD),"First HARD must return sooner than GOOD");
        for(long interval:new long[]{0,10*Recall.MINUTE,4*60*Recall.MINUTE,Recall.DAY,30*Recall.DAY,365*Recall.DAY}){
            fresh.interval=interval;
            check(scheduler.nextInterval(fresh,Recall.Kind.HARD)<=scheduler.nextInterval(fresh,Recall.Kind.GOOD),"Rating order remains monotonic across intervals");
        }
        fresh.interval=0;
        check(scheduler.nextInterval(fresh,Recall.Kind.HARD,"conservative-1")== (long)(Recall.DAY*1.15),"Legacy interval is reproduced, not silently migrated");
        List<Recall.Event> legacy=Arrays.asList(new Recall.Event("old-enroll","Q:1:1",Recall.Kind.ENROLL,1,"old","Q:1:1","conservative-1"),
            new Recall.Event("old-hard","Q:1:1",Recall.Kind.HARD,2,"old","Q:1:1","conservative-1"));
        check(Recall.replay(legacy,scheduler).get("Q:1:1").interval==(long)(Recall.DAY*1.15),"Replay uses recorded scheduler version");
        boolean unknown=false;try{scheduler.nextInterval(fresh,Recall.Kind.GOOD,"future-unknown");}catch(IllegalArgumentException expected){unknown=true;}
        check(unknown,"Unknown historical algorithm must fail visibly");
        List<Recall.Event> events=new ArrayList<>();
        events.add(event("enroll",Recall.Kind.ENROLL,100));
        events.add(event("seen",Recall.Kind.SEEN,200));
        events.add(event("peek",Recall.Kind.PEEK,300));
        events.add(event("reveal",Recall.Kind.REVEAL,400));
        Recall.State state=Recall.replay(events,new Recall.ConservativeScheduler()).get("Q:1:1:W:1");
        check(state.reviews==0 && state.successes==0,"Exposure/peek/reveal never prove recall");
        events.add(event("rating",Recall.Kind.GOOD,500));events.add(event("rating",Recall.Kind.GOOD,500));
        state=Recall.replay(events,new Recall.ConservativeScheduler()).get("Q:1:1:W:1");
        check(state.reviews==1,"Duplicate review ID is idempotent");
        check(Recall.rescueNeed(false,1,0,1)==0,"Rarity cannot enroll untouched items");
        check(Recall.queue(Collections.singleton(state),Collections.emptyList(),state.due,1).size()==1,"Due item offered");
        List<Recall.Opportunity> next=Collections.singletonList(new Recall.Opportunity(state.target,2,true));
        check(Recall.queue(Collections.singleton(state),next,state.due,1).isEmpty(),"Exact upcoming occurrence can defer a practiced item");
        check(Recall.queue(Collections.singleton(state),next,state.due+Recall.DAY,1).size()==1,"Natural review deferral expires after one day");
        events.add(event("peek-again",Recall.Kind.PEEK,600));
        state=Recall.replay(events,new Recall.ConservativeScheduler()).get(state.target);
        check(state.peeksSinceReview==1,"New peek after review is fresh uncertainty");
        check(Recall.queue(Collections.singleton(state),next,state.due,1).size()==1,"Fresh difficulty cancels natural deferral");
        events.add(event("pause",Recall.Kind.PAUSE,700));events.add(event("paused-rating",Recall.Kind.EASY,800));
        check(Recall.replay(events,new Recall.ConservativeScheduler()).get(state.target).reviews==1,"Paused item cannot accumulate reviews");
        check(Recall.replay(Collections.singletonList(event("orphan",Recall.Kind.GOOD,100)),new Recall.ConservativeScheduler()).get(state.target).reviews==0,"Rating alone does not enroll an item");
        boolean conflict=false;try{Recall.replay(Arrays.asList(event("same",Recall.Kind.PEEK,1),event("same",Recall.Kind.GOOD,1)),new Recall.ConservativeScheduler());}catch(IllegalArgumentException expected){conflict=true;}
        check(conflict,"Conflicting event identity fails instead of silently losing history");
        check(RecallTarget.parse("Q:1:7:P:2-4").kind==RecallTarget.Kind.PHRASE,"Phrase has a stable canonical identity");
        check(RecallTarget.parse("Q:1:7:P:4-2")==null,"Reversed phrase rejected");
        check(RecallTarget.parse("Q:1:7:P:2-2")==null,"Single word not mislabelled as phrase");
        check(RecallTarget.parse("Q:115:1")==null,"Invalid surah rejected");
        check(RecallTarget.parse("Q:2:1:B:4")!=null,"Prefatory basmala word identity preserved");
        check(RecallTarget.parse("Q:2:1:B:5")==null,"Invalid basmala position rejected");
        check(RecallTarget.parse("Q:1:2:T:3").nextAyahId.equals("Q:1:3"),"Transition keeps both source identities");
        check(RecallTarget.parse("Q:1:2:T:4")==null,"Transition cannot skip an ayah");
        check(RecallTarget.parse("Q:1:2:T:1")==null,"Transition is directed, not reversible");
        check(RecallTarget.parse("Q:2:286:T:287")==null,"Transition cannot escape coordinate bounds");
        SourceText offsets=new SourceText("😀 أَحَدٌ، كلمةٌ ۞ أُخْرَى");
        check(offsets.tokens.size()==3,"Reading marks do not become source words");
        check(offsets.range(0,1).start==2&&offsets.range(0,1).text.equals("أَحَدٌ"),"Source ranges use code points including astral characters");
        check(offsets.range(0,3).text.equals("أَحَدٌ، كلمةٌ ۞ أُخْرَى"),"Source excerpt retains punctuation and marks between words");
        for(String control:new String[]{"\u200c","\u200d","\u200e","\u200f","\u2067","\u2069","\ufeff"}){
            String original="😀 وَبِحَ"+control+"مْدِكَ، أَسْتَغْفِرُكَ";
            SourceText joined=new SourceText(original);
            check(joined.tokens.size()==2&&joined.tokens.get(0).key.equals("وبحمدك"),
                "Invisible source controls must not split a searchable word");
            check(joined.range(0,1).start==2&&joined.range(0,1).text.equals("وَبِحَ"+control+"مْدِكَ"),
                "Source highlights retain the original joiner, marks and code-point boundaries");
        }
        check(new SourceText("أول \u200f \u200d ثان").tokens.size()==2,
            "Isolated formatting controls cannot become source words");
        Ayah from=doc(1,"كلمة واحدة ثانية ثالثة"," ").ayah,to=doc(2,"أخرى تالية"," ").ayah;
        AyahTransition edge=new AyahTransition(from,to);
        check(edge.ending.text.equals("واحدة ثانية ثالثة")&&edge.opening.text.equals(to.arabic),"Transition uses bounded exact source excerpts");
        boolean distant=false;try{new AyahTransition(from,doc(3,"بعيد"," ").ayah);}catch(IllegalArgumentException expected){distant=true;}
        check(distant,"Nonadjacent content cannot form a transition");
        boolean boundary=false;try{new AyahTransition(from,new Ayah(2,2,"حد","hash",2));}catch(IllegalArgumentException expected){boundary=true;}
        check(boundary,"Transitions do not bridge surah boundaries");
        List<Recall.Event> bridge=Arrays.asList(new Recall.Event("bridge-enroll",edge.id,Recall.Kind.ENROLL,1,"s",from.id),
            new Recall.Event("bridge-rating",edge.id,Recall.Kind.GOOD,2,"s",from.id));
        Map<String,Recall.State> bridgeState=Recall.replay(bridge,scheduler);
        check(bridgeState.size()==1&&bridgeState.get(edge.id).reviews==1&&!bridgeState.containsKey(to.id),"A transition review never inflates either ayah's mastery");
        ReadingPosition position=new ReadingPosition("Q:2:1","Q:2:5",12,-8.5f,false);
        ReadingPosition restored=ReadingPosition.parse(position.encode());
        check(restored!=null&&restored.codePoint==12&&restored.lineOffsetDp==-8.5f&&restored.anchorId.equals("Q:2:5"),"Reading position survives a portable round trip");
        check(ReadingPosition.parse("Q:2:1|Q:3:1|0|0|0")==null,"Reader anchor cannot point to another surah");
        check(ReadingPosition.parse("Q:2:1|Q:2:9|0|0|0")==null,"Reader anchor cannot escape its page");
        check(ReadingPosition.parse("Q:2:1|Q:2:1|0|NaN|0")==null,"Nonfinite viewport offsets rejected on restore");
        check(Recall.rescueNeed(true,Double.NaN,0,1)==0,"Invalid model output cannot inflate priority");
        Map<String,String> snapshot=Collections.singletonMap("Q:1:1","exact source");
        check(References.verify("\"exact source\" [Q:1:1]",snapshot).passed(),"Exact quote validates");
        check(!References.verify("\"invented\" [Q:1:1]",snapshot).passed(),"Wrong quote rejected");
        check(!References.verify("[Q:2:2]",snapshot).passed(),"Citation outside snapshot rejected");
        check(!References.verify("No evidence here",snapshot).passed(),"No citations cannot pass");
        check(References.verify("\"exact source\" [Q:1:1]",snapshot).checkedQuotes==1,"Report actual checked quote count");
        check(!References.verify("[Q:1:1] and [Q:bad]",snapshot).passed(),"Malformed citation is not ignored beside valid citation");
        check(!References.verify("[Q:1:1] plus \"unsourced quote\"",snapshot).passed(),"Unsupported quote cannot receive a verified badge");
        checks+=FragmentChecks.run();
        checks+=PassageChecks.run();
        checks+=RankingChecks.run();
        checks+=PronunciationChecks.run();
        checks+=AdvancedSearchChecks.run();
        checks+=WordSpacingChecks.run();
        checks+=QuranSpacingChecks.run();
        checks+=ArabicPassageChecks.run();
        checks+=VoiceChecks.run();
        checks+=VoiceGainChecks.run();
        checks+=VoiceBiasChecks.run();
        checks+=VoiceFollowChecks.run();
        checks+=LiveReadingChecks.run();
        checks+=FederatedSearchChecks.run();
        checks+=QuranReferenceChecks.run();
        checks+=QuranSmartSearchChecks.run();
        checks+=SearchNoiseChecks.run();
        checks+=RecitationSearchChecks.run();
        checks+=SearchIndexChecks.run();
        checks+=NegationChecks.run();
        checks+=ExportChecks.run();
        checks+=AmbientChecks.run();
        checks+=HijriCalendarChecks.run();
        System.out.println("Core checks: "+checks+" passed");
    }
}
