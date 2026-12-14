package com.aaris.quran.core;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Source-offset, lock-stability and frame-rate regressions; no microphone hardware is simulated. */
public final class VoiceFollowChecks {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        System.out.println("Voice follow checks passed: " + run());
    }

    public static int run() {
        checks = 0;
        VoiceGlideMotion hysteresis = new VoiceGlideMotion(2);
        check(!hysteresis.shouldStart(55) && hysteresis.shouldStart(57), "28dp start dead zone scales with density");
        check(hysteresis.isSettled(4) && !hysteresis.isSettled(5), "Tighter stop zone avoids repeated short starts");
        check(!hysteresis.shouldStart(Double.NaN) && hysteresis.step(Double.NaN, .016) == 0, "Invalid geometry never scrolls");
        int at60 = simulate(60, 1, 600), at120 = simulate(120, 1, 600);
        check(Math.abs(at60 - at120) <= 3, "60 and 120Hz use the same physical speed: " + at60 + "/" + at120);
        check(at60 > 200 && at60 < 400, "Glide moves steadily without a page jump");
        VoiceGlideMotion frameDrop = new VoiceGlideMotion(2);
        for (int i = 0; i < 60; i++) frameDrop.step(2000, 1. / 60.);
        check(frameDrop.step(2000, 10) <= 18, "A ten-second blocked frame cannot cause a catch-up jump");
        check(frameDrop.step(-2000, 1. / 60.) <= 0, "New reverse target never inherits forward velocity");
        check(simulate(120, 10, 603) <= 603 && simulate(120, 10, 603) >= 599, "Subpixel carry settles without overshoot");
        float anchor = VoiceGlideMotion.opticalAnchor(1000, 16, 96, 100);
        check(Math.abs(anchor - 387.28f) < .01f, "Optical center uses the viewport above the mic");
        check(anchor == VoiceGlideMotion.opticalAnchor(1000, 16, 0, 100), "Mic occlusion and bottom padding are not counted twice");
        check(1000 - anchor > 600, "Final-line centering requires an adaptive spacer, not a fixed 96 pixels");
        VoiceFollowYield user = new VoiceFollowYield();
        user.touchDown(1000);
        check(user.isBlocked(601000) && user.remainingDelay(601000) == Long.MAX_VALUE, "Ten-minute held touch never loses priority to auto-follow");
        user.touchUp(601000);
        check(user.isBlocked(604999) && !user.isBlocked(605000), "Touch yield starts from release, not initial DOWN");
        user.touchDown(610000); user.touchUp(610100);
        check(user.externalScroll(611000), "Post-UP fling postpones the pending automatic target");
        check(user.isBlocked(614999) && !user.isBlocked(615000), "Four seconds are counted from the last fling movement");
        check(!user.externalScroll(620000), "Unrelated programmatic scrolling does not start a user lock");
        user.scrollCommand(620000);
        check(user.isBlocked(623999) && !user.isBlocked(624000), "An accepted non-touch scroll gets the same four-second priority");
        user.scrollCommand(625000);
        check(user.externalScroll(627000) && user.isBlocked(630999) && !user.isBlocked(631000),
                "Accessibility/keyboard animation extends priority from its last movement");
        user.touchDown(640000);user.scrollCommand(640100);
        check(user.isTouching() && user.isBlocked(1240100), "A non-touch command cannot release a finger still held on the reader");
        user.touchUp(1240200);

        String original = "🔊 قَالَ إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ";
        VoiceFollowTracker.Match match = VoiceFollowTracker.sourceMatch(original, "انما الاعمال بالنيات");
        check(match != null && match.matched == 3 && match.exact == 3, "Normalization preserves exact source-word evidence");
        check("بِالنِّيَّاتِ".equals(match.activeText(original)), "Last active word keeps all source vowel marks");
        check(match.start == original.codePointCount(0, original.indexOf('إ')), "Source offsets count supplementary symbols once");
        check(original.equals("🔊 قَالَ إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ"), "Matching never rewrites source text");

        String interrupted = "إِنَّمَا الْأَعْمَالُ قَالَ وَإِنَّمَا لِكُلِّ امْرِئٍ مَا نَوَى";
        VoiceFollowTracker.Match interruption = VoiceFollowTracker.sourceMatch(interrupted, "الاعمال وانما لكل امرئ ما نوى");
        check(interruption != null && interruption.matched == 6 && "نَوَى".equals(interruption.activeText(interrupted)), "Narration interruption can be skipped without shifting word offsets");
        check(VoiceFollowTracker.sourceMatch("تغضب كثيرا", "لا تغضب كثيرا") == null, "Missing negative evidence prevents an opposite-meaning lock");
        check(VoiceFollowTracker.sourceMatch("قُلْ هُوَ اللَّهُ أَحَدٌ", "qul huwa allahu ahad") == null, "Cross-script search results do not invent Arabic word alignment");
        check(VoiceFollowTracker.sourceMatch("ordinary source passage", "telescope crayon") == null, "Unrelated speech has no source word");
        VoiceFollowTracker.Match typo = VoiceFollowTracker.sourceMatch("distinctive silver morning", "distinctive silver mornign");
        check(typo != null && typo.matched == 3 && typo.exact == 2 && typo.activeText("distinctive silver morning").equals("morning"), "One anchored long-word transposition retains original offsets");
        check(VoiceFollowTracker.evidenceKey(Arrays.asList("silver morning", "Silver  morning")).equals(
                VoiceFollowTracker.evidenceKey(Collections.singletonList("silver morning"))), "Duplicate N-best hypotheses are one evidence update");
        check(VoiceFollowTracker.evidenceKey(Arrays.asList("silver morning", "golden evening")).equals(
                VoiceFollowTracker.evidenceKey(Arrays.asList("golden evening", "silver morning"))), "N-best ordering cannot fabricate confirmation");

        VoiceFollowTracker firstAyah = new VoiceFollowTracker();
        Ayah secondAyah = new Ayah(1, 2, "الْحَمْدُ لِلَّهِ رَبِّ الْعَالَمِينَ", "fixture", 1);
        VoiceFollowTracker.Candidate firstContinuation = firstAyah.observe(Collections.singletonList(secondAyah),
                Collections.singletonList("الحمد لله رب العالمين"), "Q:1:1", 0, 1000);
        check(firstContinuation != null && firstContinuation.id.equals(secondAyah.id),
                "Zero-based first-ayah ordinal allows immediate canonical-next continuation");
        VoiceFollowTracker unknownOrdinal = new VoiceFollowTracker();
        Ayah openingAyah = new Ayah(1, 1, "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ", "fixture", 0);
        check(unknownOrdinal.observe(Collections.singletonList(openingAyah),
                Collections.singletonList("بسم الله الرحمن الرحيم"), "Q:2:1", -1, 1000) == null,
                "Unknown ordinal cannot confer next-ayah continuity on ordinal zero");

        Ayah distant = new Ayah(2, 40, "distinctive silver morning beautiful", "fixture", 47);
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        check(tracker.observe(Collections.singletonList(distant), Collections.singletonList("distinctive silver"), "Q:1:1", 1, 1000) == null,
                "A distant result waits for independent evidence");
        check(tracker.observe(Collections.singletonList(distant), Collections.singletonList("distinctive silver"), "Q:1:1", 1, 1100) == null,
                "Repeated partial/final callbacks do not confirm a distant jump");
        check(tracker.observe(Collections.singletonList(distant), Collections.singletonList("unmatched distinctive silver"), "Q:1:1", 1, 1200) == null,
                "Unmatched leading ASR noise adds no supported confirmation");
        VoiceFollowTracker.Candidate confirmed = tracker.observe(Collections.singletonList(distant), Collections.singletonList("distinctive silver morning"), "Q:1:1", 1, 1400);
        check(confirmed != null && confirmed.id.equals(distant.id) && confirmed.match.activeText(distant.arabic).equals("morning"),
                "Additional supported speech confirms a distant candidate with its new active word");

        Ayah repeatedNext = new Ayah(55, 13, "فَبِأَيِّ آلَاءِ رَبِّكُمَا تُكَذِّبَانِ", "fixture", 500);
        Ayah repeatedLater = new Ayah(55, 16, repeatedNext.arabic, "fixture", 503);
        VoiceFollowTracker repetitions = new VoiceFollowTracker();
        VoiceFollowTracker.Candidate next = repetitions.observe(Arrays.asList(repeatedLater, repeatedNext),
                Collections.singletonList("فباي الاء ربكما تكذبان"), "Q:55:12", 499, 1000);
        check(next != null && next.id.equals(repeatedNext.id), "Canonical next ayah resolves a true repeated-text tie");
        repetitions.reset();
        check(repetitions.observe(Arrays.asList(repeatedLater, repeatedNext), Collections.singletonList("فباي الاء ربكما تكذبان"),
                "Q:2:1", 8, 1000) == null, "Repeated phrases far from the reader remain ambiguous");
        check(repetitions.observe(Arrays.asList(repeatedLater, repeatedNext), Collections.singletonList("الاء ربكما تكذبان"),
                "Q:2:1", 8, 1400) == null, "Two ambiguous updates do not pick an arbitrary repeated verse");
        VoiceFollowTracker.Match hadithMatch = VoiceFollowTracker.sourceMatch("distinctive silver morning", "distinctive silver");
        VoiceFollowTracker generic = new VoiceFollowTracker();
        check(generic.update(Collections.singletonList(new VoiceFollowTracker.Candidate("H:muslim:2", 2, hadithMatch)),
                "distinctive silver", "H:bukhari:1", 1, 1000) == null,
                "Different Hadith books cannot acquire canonical-next bias from matching numbers");
        VoiceFollowTracker oneCommon = new VoiceFollowTracker();
        Ayah longNext = new Ayah(2, 2, "many different source words", "fixture", 9);
        check(oneCommon.observe(Collections.singletonList(longNext), Collections.singletonList("unmatched trailing words"),
                "Q:2:1", 8, 1000) == null, "One coincidental common word cannot advance a multiword next ayah");
        Ayah sameAyahRepeated = new Ayah(2, 3, "first silver morning then silver morning", "fixture", 10);
        VoiceFollowTracker insideAyah = new VoiceFollowTracker();
        VoiceFollowTracker.Candidate laterOccurrence = insideAyah.observe(Collections.singletonList(sameAyahRepeated),
                Collections.singletonList("then silver morning"), sameAyahRepeated.id, 10, 1000);
        VoiceFollowTracker.Candidate shorterPartial = insideAyah.observe(Collections.singletonList(sameAyahRepeated),
                Collections.singletonList("silver morning"), sameAyahRepeated.id, 10, 1200);
        check(laterOccurrence != null && shorterPartial != null && laterOccurrence.match.activeEnd == shorterPartial.match.activeEnd,
                "A revised shorter partial does not jump back to an earlier equal phrase inside a long ayah");
        allComparablePassagesRemainAmbiguous();
        rollingNegationBoundaries();
        retainedBoundaryWitnesses();
        singleWordFirstAyahs();
        confirmedAyahBoundaries();
        checks += VoiceBoundaryChecks.run();
        return checks;
    }

    private static void rollingNegationBoundaries() {
        String source="alpha bravo charlie delta echo foxtrot golf hotel india juliet kilo lima "
                +"mike november oscar papa quebec romeo sierra tango uniform victor whiskey zulu";
        check(TextMatch.tokens(source).size()==VoiceTranscript.SEARCH_TOKENS,"The regression reaches the actual rolling-window boundary");
        VoiceTranscript transcript=new VoiceTranscript();
        VoiceTranscript.Update heard=transcript.accept(1,Collections.singletonList("not "+source),true,0);
        check(heard.primaryContextHypotheses.get(0).equals("not "+source),
                "The transcript owner has already retained the adjacent negative");
        check(VoiceFollowTracker.sourceMatch(source,heard.primaryContextHypotheses.get(0))==null,
                "The alignment window must not drop the negative preserved by its transcript owner");
        VoiceFollowTracker.Match positive=VoiceFollowTracker.sourceMatch(source,source);
        check(positive!=null&&positive.matched==24&&positive.activeText(source).equals("zulu"),
                "An ordinary complete twenty-four-word passage keeps its source offsets");
        String qualified="not "+source;
        VoiceFollowTracker.Match preserved=VoiceFollowTracker.sourceMatch(qualified,qualified);
        check(preserved!=null&&preserved.matched==25&&preserved.activeText(qualified).equals("zulu"),
                "A source-attested adjacent negative can extend the bounded alignment by its own token");
        for(String negative:Arrays.asList("لا","ولا","نہیں","नहीं"))
            check(VoiceFollowTracker.sourceMatch(source,negative+" "+source)==null,
                "Multilingual explicit negative context cannot disappear at the alignment boundary: "+negative);
        check(VoiceFollowTracker.sourceMatch(source,"not never "+source)==null,
                "A consecutive protected-negative run is retained together");
        check(VoiceFollowTracker.sourceMatch(source,"not ".repeat(1000)+source)==null,
                "An over-budget negative run abstains without creating an unbounded alignment matrix");
    }

    private static void retainedBoundaryWitnesses() {
        // Synthetic Arabic prose, not a Quran source or an authored translation.
        String source="كتب الطالب نصا قصيرا ثم قرأ كلامه أمام جميع زملائه";
        String spoken="ما "+source;
        String heard=VoiceTranscript.trailingQuery(spoken,10);
        check(!TextMatch.negative("ما"),"Ambiguous Arabic ma is not globally classified as negation");
        check(TextMatch.tokens(source).size()==10&&TextMatch.tokens(heard).size()==11&&heard.equals(spoken),
                "The reader window deliberately retains the preceding ambiguous boundary word");
        check(VoiceFollowTracker.sourceMatch(source,heard)==null,
                "An unmatched retained ma cannot turn an opposite statement into a complete positive match");
        Ayah positive=new Ayah(2,3,source,"synthetic-non-scripture-only",9);
        check(new VoiceFollowTracker().observe(Collections.singletonList(positive),Collections.singletonList(heard),
                positive.id,positive.ordinal,1000)==null,
                "A nearby positive source cannot move the reader after discarding retained ma");
        VoiceFollowTracker.Match attested=VoiceFollowTracker.sourceMatch(spoken,heard);
        check(attested!=null&&attested.matched==11&&attested.exact==11&&attested.activeText(spoken).equals("زملائه"),
                "A source-attested ma keeps all eleven exact words and the original active offset");
        Ayah qualified=new Ayah(2,3,spoken,"synthetic-non-scripture-only",9);
        check(new VoiceFollowTracker().observe(Collections.singletonList(qualified),Collections.singletonList(heard),
                qualified.id,qualified.ordinal,1000)!=null,
                "An attested leading boundary word still permits local reader following");
        VoiceFollowTracker.Match ordinary=VoiceFollowTracker.sourceMatch(source,source);
        check(ordinary!=null&&ordinary.matched==10&&ordinary.exact==10&&ordinary.activeText(source).equals("زملائه"),
                "The ordinary ten-word positive passage retains its exact source offsets");
        check(new VoiceFollowTracker().observe(Collections.singletonList(positive),Collections.singletonList(source),
                positive.id,positive.ordinal,1000)!=null,
                "Ordinary local reader following remains available without a preceding boundary word");
        check(VoiceFollowTracker.sourceMatch(source,VoiceTranscript.trailingQuery("لا "+source,10))==null,
                "The same reader window continues to protect an explicit Arabic negative");

        String full="alpha bravo charlie delta echo foxtrot golf hotel india juliet kilo lima "
                +"mike november oscar papa quebec romeo sierra tango uniform victor whiskey zulu";
        check(TextMatch.tokens(full).size()==VoiceTranscript.SEARCH_TOKENS,
                "The direct aligner control reaches the twenty-four-token cutoff");
        check(VoiceFollowTracker.sourceMatch(full,"ما "+full)==null,
                "The aligner cannot discard ambiguous ma before checking its source witness at the cutoff");
        VoiceFollowTracker.Match longAttested=VoiceFollowTracker.sourceMatch("ما "+full,"ما "+full);
        check(longAttested!=null&&longAttested.matched==25&&longAttested.exact==25,
                "A source-attested ma can extend the full rolling window by its own token");
        String negativeRun="not never "+full;
        check(VoiceFollowTracker.sourceMatch(negativeRun,"ما "+negativeRun)==null,
                "The complete protected-negative run must also retain its immediately preceding ma");
        VoiceFollowTracker.Match runAttested=VoiceFollowTracker.sourceMatch("ما "+negativeRun,"ما "+negativeRun);
        check(runAttested!=null&&runAttested.matched==27&&runAttested.exact==27,
                "An attested boundary word and complete negative run remain aligned together");
        check(VoiceFollowTracker.sourceMatch(full,"ما "+"not ".repeat(1000)+full)==null,
                "Boundary-word retention cannot remove the excessive-negative-run bound");
        for(String boundary:Arrays.asList("وما","فما")) {
            String qualifiedSpeech=boundary+" "+source;
            String window=VoiceTranscript.trailingQuery(qualifiedSpeech,10);
            check(!TextMatch.negative(boundary),"An attached ma particle is not a global negative: "+boundary);
            check(window.equals(qualifiedSpeech)&&TextMatch.tokens(window).size()==11,
                    "The reader window retains the attached boundary particle: "+boundary);
            check(VoiceFollowTracker.sourceMatch(source,window)==null,
                    "An unmatched attached ma particle cannot disappear from local source evidence: "+boundary);
            check(new VoiceFollowTracker().observe(Collections.singletonList(positive),Collections.singletonList(window),
                    positive.id,positive.ordinal,1000)==null,
                    "The reader abstains when the attached boundary particle has no source witness: "+boundary);
            VoiceFollowTracker.Match attached=VoiceFollowTracker.sourceMatch(qualifiedSpeech,window);
            check(attached!=null&&attached.matched==11&&attached.exact==11,
                    "An attested attached ma particle keeps every exact source word: "+boundary);
            check(VoiceFollowTracker.sourceMatch(full,boundary+" "+full)==null,
                    "The aligner's twenty-four-token cutoff retains the attached boundary particle: "+boundary);
            VoiceFollowTracker.Match fullAttached=VoiceFollowTracker.sourceMatch(boundary+" "+full,boundary+" "+full);
            check(fullAttached!=null&&fullAttached.matched==25&&fullAttached.exact==25,
                    "An attested attached particle remains aligned across the full rolling cutoff: "+boundary);
            check(VoiceFollowTracker.sourceMatch(negativeRun,boundary+" "+negativeRun)==null,
                    "The attached particle remains with the entire protected-negative run: "+boundary);
        }
    }

    private static void allComparablePassagesRemainAmbiguous() {
        Ayah current=new Ayah(2,20,"distinctive silver today morning","fixture",27);
        Ayah repeated=new Ayah(2,10,current.arabic,"fixture",17);
        Ayah competing=new Ayah(2,15,"distinctive silver later morning","fixture",22);
        String phrase="distinctive silver morning";
        VoiceFollowTracker.Match first=VoiceFollowTracker.sourceMatch(current.arabic,phrase);
        VoiceFollowTracker.Match alternative=VoiceFollowTracker.sourceMatch(competing.arabic,phrase);
        check(first!=null&&alternative!=null&&first.score==alternative.score
                &&!first.sourceFingerprint.equals(alternative.sourceFingerprint),
                "Two different original passages have equal observed-word evidence");
        List<Ayah> sources=Arrays.asList(current,repeated,competing);
        for(int a=0;a<3;a++)for(int b=0;b<3;b++)if(a!=b){
            int c=3-a-b;
            VoiceFollowTracker tracker=new VoiceFollowTracker();
            check(tracker.observe(Arrays.asList(sources.get(a),sources.get(b),sources.get(c)),
                    Collections.singletonList(phrase),current.id,current.ordinal,1000)==null,
                    "A repeated-text continuity tie cannot hide another equally supported passage; ordering "+a+b+c);
        }
        VoiceFollowTracker unambiguous=new VoiceFollowTracker();
        VoiceFollowTracker.Candidate accepted=unambiguous.observe(Arrays.asList(repeated,current),
                Collections.singletonList(phrase),current.id,current.ordinal,1000);
        check(accepted!=null&&accepted.id.equals(current.id),
                "With no competing passage, the current occurrence still resolves a repeated-text tie");
    }

    private static void singleWordFirstAyahs() {
        // Verbatim55:1 source: the repeated normalized word has different original vowel marks.
        String original = "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ ٱلرَّحْمَٰنُ";
        Ayah opening = new Ayah(55, 1, original, "source-asset", 4901);
        SourceText source = new SourceText(original);
        VoiceFollowTracker.Match raw = VoiceFollowTracker.sourceMatch(original, "الرحمن");
        check(raw != null && raw.activeText(original).equals("ٱلرَّحْمَٰنِ"),
                "Generic alignment retains the first header occurrence without Quran metadata");
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceFollowTracker.Candidate current = tracker.observe(Collections.singletonList(opening),
                Collections.singletonList("الرحمن"), opening.id, opening.ordinal, 1000);
        check(current != null, "The exact one-word55:1 body can follow despite its stored unnumbered Bismillah");
        check(current.match.activeStart == source.tokens.get(4).start
                && current.match.activeEnd == source.tokens.get(4).end
                && current.match.activeText(original).equals("ٱلرَّحْمَٰنُ"),
                "The highlighted body keeps original nominative marks and code-point offsets, never the header genitive");
        check(current.match.sourceTokens == 5 && opening.arabic.equals(original),
                "Body eligibility neither rewrites the source nor pretends the stored source has one token");
        check(new VoiceFollowTracker().observe(Collections.singletonList(opening), Collections.singletonList("الرحمن"),
                "Q:54:55", 4900, 1000) != null, "Canonical-next continuity permits the exact first-ayah body");
        check(new VoiceFollowTracker().observe(Collections.singletonList(opening), Collections.singletonList("الرحمن"),
                "Q:2:1", 7, 1000) == null, "One body word cannot authorize a distant first-ayah jump");
        check(new VoiceFollowTracker().update(Collections.singletonList(new VoiceFollowTracker.Candidate("H:fixture:1", 0, raw)),
                "الرحمن", "H:fixture:1", 0, 1000) == null,
                "A Hadith with the same prefixed words receives no Quran-only singleton exception");
        for (List<String> alternatives : Arrays.asList(Arrays.asList("noise الرحمن", "الرحمن"),
                Arrays.asList("الرحمن", "noise الرحمن"))) {
            VoiceFollowTracker.Candidate selected = new VoiceFollowTracker().observe(Collections.singletonList(opening),
                    alternatives, opening.id, opening.ordinal, 1000);
            check(selected != null && selected.match.activeStart == source.tokens.get(4).start,
                    "An actual exact singleton alternative is not lost behind equal localized primary evidence: " + alternatives);
        }
        VoiceFollowTracker.Candidate strongerHeader = new VoiceFollowTracker().observe(Collections.singletonList(opening),
                Arrays.asList("بسم الله", "الرحمن"), opening.id, opening.ordinal, 1000);
        check(strongerHeader != null && strongerHeader.match.activeEnd == source.tokens.get(1).end,
                "A one-word body alternative cannot displace stronger multiword header evidence");

        for (String spoken : Arrays.asList("noise الرحمن", "الرحمنن", "لا الرحمن"))
            check(new VoiceFollowTracker().observe(Collections.singletonList(opening), Collections.singletonList(spoken),
                    opening.id, opening.ordinal, 1000) == null,
                    "Only a complete exact singleton is eligible; unmatched words, repairs and negation are not discarded: " + spoken);
        for (Ayah excluded : Arrays.asList(
                new Ayah(1, 1, original, "metadata-guard", 0), new Ayah(9, 1, original, "metadata-guard", 1235),
                new Ayah(55, 2, original, "metadata-guard", 4902),
                new Ayah(55, 1, original.replace("بِسْمِ", "بِاسْمِ"), "prefix-guard", 4901),
                new Ayah(55, 1, original + " الرحيم", "multiword-guard", 4901)))
            check(new VoiceFollowTracker().observe(Collections.singletonList(excluded), Collections.singletonList("الرحمن"),
                    excluded.id, excluded.ordinal, 1000) == null,
                    "Exact source metadata, canonical header and a one-token body are all required: " + excluded.id);

        tracker = new VoiceFollowTracker();
        check(tracker.observe(Collections.singletonList(opening), Collections.singletonList("بسم الله"),
                opening.id, opening.ordinal, 1000) != null, "Multiword header progress remains normally alignable");
        check(tracker.observe(Collections.singletonList(opening), Collections.singletonList("الرحمن"),
                opening.id, opening.ordinal, 2000) == null,
                "An isolated duplicated word cannot overwrite already confirmed progress inside the header");
        check(tracker.observe(Collections.singletonList(opening), Arrays.asList("noise الرحمن", "الرحمن"),
                opening.id, opening.ordinal, 2100) == null,
                "N-best body resolution cannot bypass the confirmed header occurrence guard");
        tracker.reset();
        check(tracker.observe(Collections.singletonList(opening), Collections.singletonList("الرحمن"),
                opening.id, opening.ordinal, 3000) != null, "Reset clears old occurrence preference for a fresh local reading session");
        VoiceFollowTracker.Candidate header = new VoiceFollowTracker().observe(Collections.singletonList(opening),
                Collections.singletonList("بسم الله الرحمن الرحيم"), opening.id, opening.ordinal, 1000);
        check(header != null && header.match.activeEnd == source.tokens.get(3).end,
                "A spoken Bismillah continues to highlight its actual final header word");

        VoiceTranscript transcript = new VoiceTranscript();
        tracker = new VoiceFollowTracker();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList("الرحمن"), true, 1000);
        check(followUpdate(tracker, Collections.singletonList(opening), first, opening.id, opening.ordinal, 1000) != null,
                "Metadata-aware local following accepts the source-verified body");
        Ayah next = new Ayah(55, 2, "عَلَّمَ ٱلْقُرْءَانَ", "source-asset", 4902);
        VoiceTranscript.Update second = transcript.accept(2, Collections.singletonList(next.arabic), true, 2000);
        check(tracker.continuationMatch(next, second, opening.id, opening.ordinal) != null,
                "An exact actual body permits its canonical successor without claiming that the stored header was spoken");
        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        VoiceTranscript.Update alternatives = transcript.accept(1, Arrays.asList("noise الرحمن", "الرحمن"), true, 1000);
        check(followUpdate(tracker, Collections.singletonList(opening), alternatives,
                opening.id, opening.ordinal, 1000) != null && alternatives.displayText.equals("noise الرحمن")
                && alternatives.primaryContextHypotheses.get(0).equals("noise الرحمن"),
                "Using a supplied secondary for source alignment never rewrites the provider's primary text");
        second = transcript.accept(2, Collections.singletonList(next.arabic), true, 2000);
        check(tracker.continuationMatch(next, second, opening.id, opening.ordinal) == null,
                "A secondary body alternative is not proof that unmatched primary or header words were consumed");
    }

    private static void confirmedAyahBoundaries() {
        // Verbatim strings and zero-based ordinals from the bundled, unchanged Quran asset.
        Ayah preceding = new Ayah(92, 15, "لَا يَصْلَىٰهَآ إِلَّا ٱلْأَشْقَى", "fixture", 6072);
        Ayah following = new Ayah(92, 16, "ٱلَّذِى كَذَّبَ وَتَوَلَّىٰ", "fixture", 6073);
        Ayah third = new Ayah(92, 17, "وَسَيُجَنَّبُهَا ٱلْأَتْقَى", "fixture", 6074);
        VoiceTranscript transcript = new VoiceTranscript();
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList(preceding.arabic), true, 1000);
        check(followUpdate(tracker, Collections.singletonList(preceding), first,
                preceding.id, preceding.ordinal, 1000) != null, "The completed preceding ayah is source-confirmed");
        VoiceTranscript.Update second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        VoiceFollowTracker.Candidate advanced = followUpdate(tracker, Collections.singletonList(following), second,
                preceding.id, preceding.ordinal, 2000);
        check(advanced != null && advanced.id.equals(following.id),
                "Finalized 92:15 → 92:16 advances without inheriting the consumed preceding لا");
        check(advanced.match.activeText(following.arabic).equals("وَتَوَلَّىٰ"),
                "Continuation returns untouched original word marks and source offsets");
        VoiceTranscript.Update thirdUpdate = transcript.accept(3, Collections.singletonList(third.arabic), true, 3000);
        check(followUpdate(tracker, Collections.singletonList(third), thirdUpdate,
                following.id, following.ordinal, 3000) != null,
                "A source-confirmed prefix extends through the next complete ayah without resurrecting its old negative");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), false, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        transcript.accept(1, Collections.singletonList(preceding.arabic), true, 1100); // Same-text final is not dispatched.
        second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        check(followUpdate(tracker, Collections.singletonList(following), second,
                preceding.id, preceding.ordinal, 2000) != null,
                "The committed rolling prefix proves finality when same-text partial → final work was deduplicated");
        check(followUpdate(tracker, Collections.singletonList(preceding), first,
                preceding.id, preceding.ordinal, 2100) == null, "A stale update cannot roll completed-source evidence backward");
        tracker.reset();
        check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                "Session/manual-navigation reset discards the completed-source exception");

        for (String unconsumedTail : Arrays.asList("لا", "شيء")) {
            transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
            first = transcript.accept(1, Collections.singletonList(preceding.arabic), false, 1000);
            followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
            // The final corrects an earlier complete-looking partial; it may itself be coalesced away.
            transcript.accept(1, Collections.singletonList(preceding.arabic + " " + unconsumedTail), true, 1100);
            second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
            check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                    "A finalized unconsumed tail is never discarded after a complete-looking partial: " + unconsumedTail);
            check(followUpdate(tracker, Collections.singletonList(following), second,
                    preceding.id, preceding.ordinal, 2000) == null,
                    "Corrected preceding context keeps the ordinary conservative matcher: " + unconsumedTail);
        }

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), false, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        transcript.accept(1, Arrays.asList(preceding.arabic + " لا", preceding.arabic), true, 1100);
        second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        String historicalSecondary = preceding.arabic + " " + following.arabic;
        check(second.hypotheses.contains(historicalSecondary), "Search can still retrieve a real earlier provider alternative");
        check(!second.primaryContextHypotheses.contains(historicalSecondary),
                "Historical secondary context is separate from the primary actually committed with a trailing negative");
        check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                "An earlier source-confirmed partial cannot consume a finalized primary negative through a historical secondary");
        check(followUpdate(tracker, Collections.singletonList(following), second,
                preceding.id, preceding.ordinal, 2000) == null,
                "Ordinary follow also retains the actual primary's unconsumed negative despite the wider search beam");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        transcript.accept(1, Collections.singletonList("لا"), true, 1000);
        VoiceTranscript.Update split = transcript.accept(2, Collections.singletonList("تغضب كثيرا"), true, 2000);
        Ayah positiveFixture = new Ayah(2, 3, "تغضب كثيرا", "non-scripture polarity fixture", 9);
        check(followUpdate(tracker, Collections.singletonList(positiveFixture), split, "Q:2:2", 8, 2000) == null,
                "A lone لا finalized separately from its verb never permits opposite-polarity continuation");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Arrays.asList("لا شيء آخر", preceding.arabic), true, 1000);
        check(followUpdate(tracker, Collections.singletonList(preceding), first,
                preceding.id, preceding.ordinal, 1000) != null, "N-best source evidence can still identify the current ayah");
        second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                "An accepted secondary hypothesis cannot certify the different primary that was actually committed");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), true, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        VoiceTranscript.Update alternative = transcript.accept(2, Arrays.asList("لا كلام مختلف", following.arabic), false, 1500);
        check(followUpdate(tracker, Collections.singletonList(following), alternative,
                preceding.id, preceding.ordinal, 1500) != null, "A paired current alternative can identify the exact canonical-next ayah");
        second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        check(followUpdate(tracker, Collections.singletonList(following), second,
                following.id, following.ordinal, 2000) != null,
                "The same next ayah can be confirmed after an N-best alternative already displayed it");
        thirdUpdate = transcript.accept(3, Collections.singletonList(third.arabic), true, 3000);
        check(followUpdate(tracker, Collections.singletonList(third), thirdUpdate,
                following.id, following.ordinal, 3000) != null, "Only the corrected, source-confirmed primary extends the consumed context");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), true, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        transcript.accept(2, Collections.singletonList(preceding.arabic), true, 1500); // Unobserved/coalesced utterance.
        second = transcript.accept(3, Collections.singletonList(following.arabic), true, 2000);
        check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                "A skipped utterance cannot impersonate the confirmed preceding boundary by repeating its words");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        transcript.accept(1, Collections.singletonList("مقدمة"), true, 500);
        first = transcript.accept(2, Collections.singletonList(preceding.arabic), true, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        second = transcript.accept(3, Collections.singletonList(following.arabic), true, 2000);
        check(tracker.continuationMatch(following, second, preceding.id, preceding.ordinal) == null,
                "Older unconfirmed rolling context is not relabeled as consumed by one exact final ayah");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), true, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        second = transcript.accept(2, Collections.singletonList(following.arabic), true, 2000);
        check(tracker.continuationMatch(following, second, "Q:2:1", 7) == null,
                "Confirmed context cannot bypass the distant-jump gate after navigation elsewhere");
        Ayah differentSource = new Ayah(93, 1, following.arabic, "non-scripture identity fixture", 6082);
        check(tracker.continuationMatch(differentSource, second, preceding.id, preceding.ordinal) == null,
                "Identical distant text receives no canonical-next exception");

        transcript = new VoiceTranscript(); tracker = new VoiceFollowTracker();
        first = transcript.accept(1, Collections.singletonList(preceding.arabic), false, 1000);
        followUpdate(tracker, Collections.singletonList(preceding), first, preceding.id, preceding.ordinal, 1000);
        transcript.accept(1, Collections.singletonList(preceding.arabic.replace("لَا", "لَيْسَ")), true, 1100);
        Ayah longFixture = new Ayah(92, 16,
                "amber birch cedar dawn elm fern grove hazel iris jade kite lake moss north oak pine quartz reed sage thyme umber vine willow",
                "non-scripture truncated-boundary fixture", 6073);
        second = transcript.accept(2, Collections.singletonList(longFixture.arabic), true, 2000);
        check(tracker.continuationMatch(longFixture, second, preceding.id, preceding.ordinal) == null,
                "A 23-word next utterance cannot certify a predecessor whose changed first words were truncated away");
        check(followUpdate(tracker, Collections.singletonList(longFixture), second,
                preceding.id, preceding.ordinal, 2000) != null,
                "Declining truncated-boundary rescue leaves independently sufficient ordinary source matching intact");
    }

    private static VoiceFollowTracker.Candidate followUpdate(VoiceFollowTracker tracker, List<Ayah> ayahs,
            VoiceTranscript.Update update, String currentId, int currentOrdinal, long now) {
        List<String> phrases = new ArrayList<>();
        for (String hypothesis : update.primaryContextHypotheses) {
            phrases.add(VoiceTranscript.trailingQuery(hypothesis, 10));
            if (phrases.size() == 3) break;
        }
        List<VoiceFollowTracker.Candidate> candidates = new ArrayList<>();
        for (Ayah ayah : ayahs) {
            VoiceFollowTracker.Match best = null;
            for (String phrase : phrases) {
                VoiceFollowTracker.Match match = VoiceFollowTracker.sourceMatch(ayah.arabic, phrase,
                        tracker.preferredCodePointFor(ayah.id));
                if (match != null && (best == null || match.score > best.score)) best = match;
            }
            VoiceFollowTracker.Match continuation = tracker.continuationMatch(ayah, update, currentId, currentOrdinal);
            if (continuation != null) best = continuation;
            if (best != null) candidates.add(tracker.quranCandidate(ayah, best, phrases));
        }
        return tracker.update(candidates, update, VoiceFollowTracker.evidenceKey(phrases), currentId, currentOrdinal, now);
    }

    private static int simulate(int fps, int seconds, int target) {
        VoiceGlideMotion motion = new VoiceGlideMotion(2);
        int position = 0;
        for (int frame = 0; frame < fps * seconds; frame++) {
            int delta = motion.step(target - position, 1. / fps);
            if (delta < 0 || position + delta > target) throw new AssertionError("Glide overshoot");
            position += delta;
        }
        return position;
    }
}
