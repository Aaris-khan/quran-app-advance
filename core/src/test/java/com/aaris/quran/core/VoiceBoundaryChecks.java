package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Provider segmentation and revision boundaries, using unchanged source coordinates. */
public final class VoiceBoundaryChecks {
    private static int checks;
    private static final Ayah PRECEDING = new Ayah(92, 15,
            "لَا يَصْلَىٰهَآ إِلَّا ٱلْأَشْقَى", "bundled-source", 6072);
    private static final Ayah FOLLOWING = new Ayah(92, 16,
            "ٱلَّذِى كَذَّبَ وَتَوَلَّىٰ", "bundled-source", 6073);
    private static final Ayah FIRST_BODY = new Ayah(90, 1,
            "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ لَآ أُقْسِمُ بِهَٰذَا ٱلْبَلَدِ", "bundled-source", 6023);
    private static final Ayah AFTER_BODY = new Ayah(90, 2,
            "وَأَنتَ حِلٌّۢ بِهَٰذَا ٱلْبَلَدِ", "bundled-source", 6024);

    public static void main(String[] args) { System.out.println("Voice boundary checks passed: " + run()); }

    public static int run() {
        checks = 0;
        chunkedWholeSource();
        punctuationOnlyFinalCorrection();
        unconfirmedPrefixesAndCorrections();
        negationSurvivesAlignmentWindow();
        repeatedCandidatesCannotHideAmbiguity();
        completedSourceToSegmentedNextSource();
        segmentedPrimaryRevisions();
        clippedProvenanceCannotCertifySource();
        segmentedChronologyAndGaps();
        repeatedCanonicalPrefixes();
        transcriptProvenanceBounds();
        shortenedFinalRestoresExactPrefix();
        reorderedPrimaryCanConfirmDisplayedSource();
        reorderedAmbiguityCannotBorrowOldAcceptance();
        cumulativeSameEndpointRecitation();
        silenceRequestIdsDoNotInventSpeech();
        wholePrimaryLocalSourceProof();
        canonicalFirstAyahBodyProof();
        unprovedFirstAyahBodiesCannotConsumeHistory();
        firstAyahBodyMetadataAndLocality();
        return checks;
    }

    private static void canonicalFirstAyahBodyProof() {
        List<Ayah> ikhlas = Arrays.asList(
                new Ayah(112, 1, "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ قُلْ هُوَ ٱللَّهُ أَحَدٌ", "bundled-source", 6221),
                new Ayah(112, 2, "ٱللَّهُ ٱلصَّمَدُ", "bundled-source", 6222),
                new Ayah(112, 3, "لَمْ يَلِدْ وَلَمْ يُولَدْ", "bundled-source", 6223),
                new Ayah(112, 4, "وَلَمْ يَكُن لَّهُۥ كُفُوًا أَحَدٌۢ", "bundled-source", 6224));
        for (List<Ayah> sequence : Arrays.asList(Arrays.asList(FIRST_BODY, AFTER_BODY), ikhlas)) {
            for (boolean includeHeader : Arrays.asList(false, true)) {
                VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
                Ayah current = sequence.get(0);
                for (int index = 0; index < sequence.size(); index++) {
                    Ayah expected = sequence.get(index);SourceText source = new SourceText(expected.arabic);
                    String spoken = index == 0 && !includeHeader ? source.range(4, source.tokens.size()).text : expected.arabic;
                    VoiceTranscript.Update update = transcript.accept(index + 1, Collections.singletonList(spoken), true, 1000 + index * 200);
                    if (index > 0) require(tracker.continuationMatch(expected, update, current.id, current.ordinal) != null,
                            "The exact first-ayah body certifies each subsequent boundary, including consumed negatives: " + expected.id);
                    VoiceFollowTracker.Candidate accepted = follow(tracker, expected, update, current, 1000 + index * 200);
                    require(accepted != null && accepted.id.equals(expected.id)
                                    && accepted.match.activeEnd == source.tokens.get(source.tokens.size() - 1).end,
                            "The canonical body/header sequence reaches every source's final word: " + expected.id + "/" + includeHeader);
                    if (index == 0 && !includeHeader) require(accepted.match.start == source.tokens.get(4).start,
                            "A body proof retains the original offset after the unspoken stored header");
                    require(source.original.equals(expected.arabic)
                                    && accepted.match.activeText(expected.arabic).equals(source.range(source.tokens.size() - 1, source.tokens.size()).text),
                            "Completion proof preserves the original source text and marked active word");
                    current = expected;
                }
            }
        }
        // A proved body uses the existing endpoint and cumulative continuation paths unchanged.
        for (boolean sameEndpoint : Arrays.asList(false, true)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            String body = firstBody();SourceText nextSource = new SourceText(AFTER_BODY.arabic);
            follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList(body), !sameEndpoint, 1000), FIRST_BODY, 1000);
            String prefix = nextSource.range(0, 1).text, suffix = nextSource.range(1, nextSource.tokens.size()).text;
            VoiceTranscript.Update beginning = transcript.accept(sameEndpoint ? 1 : 2,
                    Collections.singletonList(sameEndpoint ? body + " " + prefix : prefix), !sameEndpoint, 1200);
            require(follow(tracker, AFTER_BODY, beginning, FIRST_BODY, 1200) == null,
                    "Body completion does not lower the next source's ordinary two-word movement gate");
            VoiceTranscript.Update ending = transcript.accept(sameEndpoint ? 1 : 3,
                    Collections.singletonList(sameEndpoint ? body + " " + AFTER_BODY.arabic : suffix), true, 1400);
            require(follow(tracker, AFTER_BODY, ending, FIRST_BODY, 1400) != null,
                    "A body-confirmed predecessor supports exact split/cumulative next-source completion");
        }
    }

    private static void unprovedFirstAyahBodiesCannotConsumeHistory() {
        String body = firstBody();
        for (String spoken : Arrays.asList("أقسم بهذا البلد", "ما أقسم بهذا البلد", "لا أقسم البلد",
                "شيء " + body, "ما " + body, body + " لا", "بسم الله " + body)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList(spoken), true, 1000), FIRST_BODY, 1000);
            VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
            require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) == null,
                    "Missing/changed body words, added negatives and arbitrary omitted prefixes cannot certify the body: " + spoken);
        }
        for (boolean earlierEndpoint : Arrays.asList(false, true)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            if (earlierEndpoint) transcript.accept(1, Collections.singletonList("كلام مختلف"), true, 800);
            VoiceTranscript.Update initial = transcript.accept(earlierEndpoint ? 2 : 1,
                    earlierEndpoint ? Collections.singletonList(body) : Arrays.asList("لا كلام مختلف", body), true, 1000);
            follow(tracker, FIRST_BODY, initial, FIRST_BODY, 1000);
            VoiceTranscript.Update next = transcript.accept(earlierEndpoint ? 3 : 2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
            require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) == null,
                    "Unknown prior primary history and a whole-body secondary cannot impersonate exact actual primary history");
        }
        for (int length : Arrays.asList(1300, 2300, 9000)) for (boolean earlierEndpoint : Arrays.asList(false, true)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            String hidden = "لا " + "x".repeat(length);
            if (earlierEndpoint) transcript.accept(1, Collections.singletonList(hidden), true, 800);
            VoiceTranscript.Update clipped = transcript.accept(earlierEndpoint ? 2 : 1,
                    Collections.singletonList(earlierEndpoint ? body : hidden + " " + body), true, 1000);
            require(clipped.primaryContextTruncated, "The body-looking tail retains its hidden-history truncation provenance");
            follow(tracker, FIRST_BODY, clipped, FIRST_BODY, 1000);
            VoiceTranscript.Update next = transcript.accept(earlierEndpoint ? 3 : 2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
            require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) == null,
                    "A clipped body-looking primary/history cannot certify its omitted negative words");
        }
        for (String correction : Arrays.asList("لا أقسم", "ما أقسم بهذا البلد", "كلام مختلف " + body)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            require(follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList(body), false, 1000), FIRST_BODY, 1000) != null,
                    "An exact provisional body may locate the current source");
            transcript.accept(1, Collections.singletonList(correction), true, 1100);
            VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
            require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) == null,
                    "A shortened or changed final invalidates the provisional whole-body proof");
        }
    }

    private static void firstAyahBodyMetadataAndLocality() {
        String body = firstBody();
        for (Ayah altered : Arrays.asList(
                new Ayah(90, 2, FIRST_BODY.arabic, "non-scripture metadata fixture", 6023),
                new Ayah(1, 1, FIRST_BODY.arabic, "non-scripture metadata fixture", 6023),
                new Ayah(9, 1, FIRST_BODY.arabic, "non-scripture metadata fixture", 6023),
                new Ayah(90, 1, "كلام آخر غير مسموع " + body, "non-scripture metadata fixture", 6023))) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            follow(tracker, altered, transcript.accept(1, Collections.singletonList(body), true, 1000), altered, 1000);
            VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
            require(tracker.continuationMatch(AFTER_BODY, next, altered.id, altered.ordinal) == null,
                    "Only ayah1 outside surahs1/9 with the exact stored Bismillah has an unnumbered-header body exception");
        }
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        require(follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList(body), true, 1000),
                        new Ayah(89, 30, "", "non-scripture coordinate fixture", FIRST_BODY.ordinal - 1), 1000) != null,
                "The exact next canonical first-ayah body keeps ordinary local eligibility");
        VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
        require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) != null,
                "Canonical-next body evidence may certify its own subsequent source boundary");

        Ayah distantCurrent = new Ayah(89, 20, "", "non-scripture coordinate fixture", 6013);
        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList("لا أقسم"), false, 1000), distantCurrent, 1000);
        require(follow(tracker, FIRST_BODY, transcript.accept(1, Collections.singletonList(body), true, 1100), distantCurrent, 1100) != null,
                "Existing independently strengthened evidence can still locate a distant source");
        next = transcript.accept(2, Collections.singletonList(AFTER_BODY.arabic), true, 1200);
        require(tracker.continuationMatch(AFTER_BODY, next, FIRST_BODY.id, FIRST_BODY.ordinal) == null,
                "A distant body match does not gain the local-only completion exception");

        Ayah singleton = new Ayah(55, 1, "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ ٱلرَّحْمَٰنُ", "bundled-source", 4901);
        Ayah afterSingleton = new Ayah(55, 2, "عَلَّمَ ٱلْقُرْءَانَ", "bundled-source", 4902);
        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        SourceText source = new SourceText(singleton.arabic);
        VoiceFollowTracker.Candidate accepted = follow(tracker, singleton,
                transcript.accept(1, Collections.singletonList(source.range(4, 5).text), true, 1000), singleton, 1000);
        require(accepted != null && accepted.match.start == source.tokens.get(4).start,
                "Existing singleton-body eligibility keeps the real body occurrence after the header");
        next = transcript.accept(2, Collections.singletonList(afterSingleton.arabic), true, 1200);
        require(tracker.continuationMatch(afterSingleton, next, singleton.id, singleton.ordinal) != null,
                "The exact actual singleton body also certifies its canonical successor");
        require(follow(new VoiceFollowTracker(), singleton,
                new VoiceTranscript().accept(1, Collections.singletonList("الرحمن"), true, 1000), distantCurrent, 1000) == null,
                "The body completion witness never grants a distant singleton movement");
    }

    private static String firstBody() {
        SourceText source = new SourceText(FIRST_BODY.arabic);
        return source.range(4, source.tokens.size()).text;
    }

    private static void completedSourceToSegmentedNextSource() {
        SourceText source = new SourceText(FOLLOWING.arabic);
        for (int split = 1; split < source.tokens.size(); split++) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000);
            require(follow(tracker, PRECEDING, first, PRECEDING, 1000) != null, "The previous complete source is confirmed");
            VoiceTranscript.Update prefix = transcript.accept(2, Collections.singletonList(source.range(0, split).text), true, 2000);
            VoiceFollowTracker.Candidate early = follow(tracker, FOLLOWING, prefix, PRECEDING, 2000);
            VoiceTranscript.Update suffix = transcript.accept(3, Collections.singletonList(source.range(split, source.tokens.size()).text), true, 3000);
            VoiceFollowTracker.Candidate completed = follow(tracker, FOLLOWING, suffix, early == null ? PRECEDING : FOLLOWING, 3000);
            require(completed != null && completed.id.equals(FOLLOWING.id),
                    "A completed previous ayah permits an exact canonical-next ayah split across ASR endpoints: " + split);
            require(completed.match.activeText(FOLLOWING.arabic).equals("وَتَوَلَّىٰ"),
                    "A segmented next ayah ends on the untouched source word");
        }
    }

    private static void segmentedPrimaryRevisions() {
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        VoiceTranscript.Update initial = transcript.accept(2, Collections.singletonList("الذي كذب"), false, 2000);
        require(follow(tracker, FOLLOWING, initial, PRECEDING, 2000) != null,
                "Two exact next-prefix words meet the ordinary movement threshold");
        VoiceTranscript.Update revised = transcript.accept(2, Collections.singletonList("الذي"), false, 2100);
        follow(tracker, FOLLOWING, revised, FOLLOWING, 2100);
        transcript.accept(2, Collections.singletonList("الذي،"), true, 2200); // Same normalized final can be coalesced.
        VoiceTranscript.Update ending = transcript.accept(3, Collections.singletonList("كذب وتولى"), true, 3000);
        require(follow(tracker, FOLLOWING, ending, FOLLOWING, 3000) != null,
                "A revised shorter prefix replaces its own endpoint and a punctuation-only final remains provable");

        for (String correction : Arrays.asList("لا الذي", "شيء الذي", "الذي لا", "ليس الذي")) {
            transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
            VoiceTranscript.Update prefix = transcript.accept(2, Collections.singletonList("الذي"), false, 2000);
            require(follow(tracker, FOLLOWING, prefix, PRECEDING, 2000) == null,
                    "A single next-prefix word records provenance without moving the reader");
            transcript.accept(2, Collections.singletonList(correction), true, 2100);
            ending = transcript.accept(3, Collections.singletonList("كذب وتولى"), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, ending, PRECEDING.id, PRECEDING.ordinal) == null,
                    "Changed final primary cannot be consumed by an earlier provisional prefix: " + correction);
        }

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        VoiceTranscript.Update alternative = transcript.accept(2, Arrays.asList("لا كلام مختلف", "الذي"), true, 2000);
        follow(tracker, FOLLOWING, alternative, PRECEDING, 2000);
        ending = transcript.accept(3, Collections.singletonList("كذب وتولى"), true, 3000);
        require(tracker.continuationMatch(FOLLOWING, ending, PRECEDING.id, PRECEDING.ordinal) == null,
                "An exact secondary prefix cannot certify the different primary which was committed");

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        alternative = transcript.accept(2, Arrays.asList("الذي", FOLLOWING.arabic), true, 2000);
        require(follow(tracker, FOLLOWING, alternative, PRECEDING, 2000) != null,
                "A source-attested whole alternative may locate the next ayah while its primary remains a prefix");
        Ayah third = new Ayah(92, 17, "وَسَيُجَنَّبُهَا ٱلْأَتْقَى", "bundled-source", 6074);
        VoiceTranscript.Update premature = transcript.accept(3, Collections.singletonList(third.arabic), true, 3000);
        require(tracker.continuationMatch(third, premature, FOLLOWING.id, FOLLOWING.ordinal) == null,
                "A whole secondary cannot promote its incomplete primary to a completed boundary");
    }

    private static void clippedProvenanceCannotCertifySource() {
        for (int padding : Arrays.asList(2300, 9000)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
            follow(tracker, FOLLOWING, transcript.accept(2, Collections.singletonList("الذي"), false, 2000), PRECEDING, 2000);
            VoiceTranscript.Update clipped = transcript.accept(2,
                    Collections.singletonList("لا " + "x".repeat(padding) + " الذي"), true, 2100);
            require(clipped.utteranceHypotheses.get(0).equals("الذي") && clipped.primaryTextTruncated,
                    "A final can retain an identical-looking prefix while carrying explicit raw/display truncation provenance");
            VoiceTranscript.Update ending = transcript.accept(3, Collections.singletonList("كذب وتولى"), true, 3000);
            require(ending.previousPrimaryText.equals("الذي") && ending.previousPrimaryTextTruncated,
                    "The next endpoint preserves the actual prior final's truncation status");
            require(tracker.continuationMatch(FOLLOWING, ending, PRECEDING.id, PRECEDING.ordinal) == null,
                    "A negative hidden before a clipped prior-final tail cannot certify a source prefix");
        }

        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        transcript.accept(1, Collections.singletonList("لا " + "x".repeat(1300)), true, 1000);
        VoiceTranscript.Update current = transcript.accept(2, Collections.singletonList(PRECEDING.arabic), true, 2000);
        require(current.primaryContextHypotheses.get(0).equals(PRECEDING.arabic)
                        && current.primaryContextTruncated && !current.primaryTextTruncated,
                "Search's character window records earlier omitted history even when the current utterance is intact");
        require(follow(tracker, PRECEDING, current, PRECEDING, 2000) != null,
                "An independently sufficient visible source match can still locate the current ayah");
        VoiceTranscript.Update next = transcript.accept(3, Collections.singletonList(FOLLOWING.arabic), true, 3000);
        require(tracker.continuationMatch(FOLLOWING, next, PRECEDING.id, PRECEDING.ordinal) == null,
                "Locating a clipped rolling tail cannot declare its hidden unconfirmed negative consumed");
    }

    private static void segmentedChronologyAndGaps() {
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        VoiceTranscript.Update prefix = transcript.accept(2, Collections.singletonList("الذي"), true, 2000);
        follow(tracker, FOLLOWING, prefix, PRECEDING, 2000);
        transcript.accept(3, Collections.singletonList("كذب"), true, 2100); // An entire unobserved endpoint.
        VoiceTranscript.Update suffix = transcript.accept(4, Collections.singletonList("وتولى"), true, 3000);
        require(tracker.continuationMatch(FOLLOWING, suffix, PRECEDING.id, PRECEDING.ordinal) == null,
                "An unproved skipped endpoint cannot be reconstructed from plausible source words");

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        prefix = transcript.accept(2, Collections.singletonList("الذي"), true, 2000);
        follow(tracker, FOLLOWING, prefix, PRECEDING, 2000);
        VoiceTranscript.Update middle = transcript.accept(3, Collections.singletonList("كذب"), false, 3000);
        require(follow(tracker, FOLLOWING, middle, PRECEDING, 3000) != null,
                "Chronological exact prefixes can accumulate across multiple short endpoints");
        require(follow(tracker, FOLLOWING, prefix, PRECEDING, 3100) == null,
                "An older callback cannot roll an accumulated prefix backward");
        transcript.accept(3, Collections.singletonList("كذب"), true, 3200);
        suffix = transcript.accept(4, Collections.singletonList("وتولى"), true, 4000);
        require(follow(tracker, FOLLOWING, suffix, FOLLOWING, 4000) != null,
                "A stale callback cannot prevent the valid chronological completion that follows it");

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        prefix = transcript.accept(2, Collections.singletonList("الذي"), true, 2000);
        follow(tracker, FOLLOWING, prefix, PRECEDING, 2000);
        suffix = transcript.accept(3, Collections.singletonList("كذب وتولى"), true, 7001);
        require(suffix.previousUtteranceId == -1 && suffix.previousPrimaryText.isEmpty(),
                "A pause over five seconds clears previous-endpoint provenance together with rolling context");
        require(tracker.continuationMatch(FOLLOWING, suffix, PRECEDING.id, PRECEDING.ordinal) == null,
                "A new phrase cannot consume a provisional prefix from before the context gap");
        tracker.reset();
        require(tracker.continuationMatch(FOLLOWING, suffix, PRECEDING.id, PRECEDING.ordinal) == null,
                "Explicit reader/session reset discards every exact-prefix snapshot");
    }

    private static void repeatedCanonicalPrefixes() {
        // Synthetic identical canonical neighbors test chronology, not scripture content.
        Ayah repeated = new Ayah(92, 16, PRECEDING.arabic, "non-scripture repeated-boundary fixture", 6073);
        Ayah after = new Ayah(92, 17, FOLLOWING.arabic, "non-scripture repeated-boundary fixture", 6074);
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        SourceText source = new SourceText(repeated.arabic);
        VoiceTranscript.Update prefix = transcript.accept(2, Collections.singletonList(source.range(0, 2).text), true, 2000);
        follow(tracker, repeated, prefix, PRECEDING, 2000);
        VoiceTranscript.Update suffix = transcript.accept(3, Collections.singletonList(source.range(2, 4).text), true, 3000);
        require(follow(tracker, repeated, suffix, repeated, 3000) != null,
                "A repeated canonical phrase remains distinguishable by actual adjacent endpoint provenance");
        VoiceTranscript.Update next = transcript.accept(4, Collections.singletonList(after.arabic), true, 4000);
        require(follow(tracker, after, next, repeated, 4000) != null,
                "Every word of the repeated completed source is proved before its boundary is consumed");
    }

    private static void transcriptProvenanceBounds() {
        VoiceTranscript transcript = new VoiceTranscript();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList("  alpha\u2003beta  "), false, 1000);
        require(!first.primaryTextTruncated && !first.primaryContextTruncated && first.previousUtteranceId == -1,
                "Whitespace cleanup alone is not loss of spoken provenance");
        transcript.accept(1, Collections.singletonList("alpha beta."), true, 1100);
        VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList("gamma"), false, 2000);
        require(next.previousUtteranceId == 1 && next.previousPrimaryText.equals("alpha beta."),
                "The next endpoint carries its real final primary even when the earlier final was not dispatched");
        VoiceTranscript.Update revised = transcript.accept(2, Collections.singletonList("gamma delta"), true, 2100);
        require(revised.previousUtteranceId == 1 && revised.previousPrimaryText.equals("alpha beta."),
                "Current revisions retain a frozen previous-final boundary");
        transcript.reset();
        VoiceTranscript.Update restarted = transcript.accept(1, Collections.singletonList("new phrase"), true, 3000);
        require(restarted.previousUtteranceId == -1 && restarted.previousPrimaryText.isEmpty()
                        && restarted.revision > revised.revision,
                "Reset clears bounded provenance without reusing callback revision identities");
        String many = String.join(" ", Collections.nCopies(10000, "bounded"));
        VoiceTranscript.Update huge = transcript.accept(2, Collections.singletonList(many), true, 4000);
        VoiceTranscript.Update after = transcript.accept(3, Collections.singletonList("tail"), true, 5000);
        require(huge.primaryTextTruncated && after.previousPrimaryTextTruncated
                        && after.previousPrimaryText.length() <= VoiceTranscript.DISPLAY_CHARS + VoiceTranscript.NEGATION_CONTEXT_CHARS + 1
                        && TextMatch.tokens(after.previousPrimaryText).size() <= VoiceTranscript.DISPLAY_TOKENS + 1,
                "Previous-final metadata is bounded independently of arbitrarily large provider text");
    }

    private static void shortenedFinalRestoresExactPrefix() {
        for (boolean dispatchFinal : Arrays.asList(false, true)) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
            VoiceTranscript.Update apparent = transcript.accept(2, Collections.singletonList(FOLLOWING.arabic), false, 2000);
            require(follow(tracker, FOLLOWING, apparent, PRECEDING, 2000) != null,
                    "A complete-looking next partial can locate its source before provider finality");
            VoiceTranscript.Update shortened = transcript.accept(2, Collections.singletonList("الذي كذب"), true, 2100);
            if (dispatchFinal) follow(tracker, FOLLOWING, shortened, FOLLOWING, 2100);
            VoiceTranscript.Update ending = transcript.accept(3, Collections.singletonList("وتولى"), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, ending, FOLLOWING.id, FOLLOWING.ordinal) != null,
                    "A shorter literal final prefix resumes whether or not its own callback was dispatched");
            follow(tracker, FOLLOWING, ending, FOLLOWING, 3000);
            Ayah third = new Ayah(92, 17, "وَسَيُجَنَّبُهَا ٱلْأَتْقَى", "bundled-source", 6074);
            VoiceTranscript.Update next = transcript.accept(4, Collections.singletonList(third.arabic), true, 4000);
            require(follow(tracker, third, next, FOLLOWING, 4000) != null,
                    "A resumed exact source promotes only after its missing final word was actually spoken");
        }
        for (String changed : Arrays.asList("ما الذي كذب", "الذي شيء", "لا " + "x".repeat(2300) + " الذي كذب")) {
            VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
            follow(tracker, FOLLOWING, transcript.accept(2, Collections.singletonList(FOLLOWING.arabic), false, 2000), PRECEDING, 2000);
            transcript.accept(2, Collections.singletonList(changed), true, 2100);
            VoiceTranscript.Update ending = transcript.accept(3, Collections.singletonList("وتولى"), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, ending, FOLLOWING.id, FOLLOWING.ordinal) == null,
                    "Rollback cannot turn changed/negative/clipped prior words into a literal confirmed source prefix");
        }
    }

    private static void reorderedPrimaryCanConfirmDisplayedSource() {
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        VoiceTranscript.Update partial = transcript.accept(2, Arrays.asList("الذي كذب", FOLLOWING.arabic), false, 2000);
        require(follow(tracker, FOLLOWING, partial, PRECEDING, 2000) != null,
                "A real whole alternative can locate the source before a shorter primary finishes");
        VoiceTranscript.Update ranked = transcript.accept(2, Arrays.asList(FOLLOWING.arabic, "الذي كذب"), true, 2100);
        require(follow(tracker, FOLLOWING, ranked, FOLLOWING, 2100) == null,
                "Reordering the same evidence set adds no new reader movement");
        Ayah third = new Ayah(92, 17, "وَسَيُجَنَّبُهَا ٱلْأَتْقَى", "bundled-source", 6074);
        VoiceTranscript.Update next = transcript.accept(3, Collections.singletonList(third.arabic), true, 3000);
        require(follow(tracker, third, next, FOLLOWING, 3000) != null,
                "The reordered actual whole primary can certify the source that was already accepted");
    }

    private static void reorderedAmbiguityCannotBorrowOldAcceptance() {
        Ayah a = new Ayah(92, 15, "silver morning", "non-scripture ambiguity fixture", 6072);
        Ayah competing = new Ayah(93, 3, "silver golden morning", "non-scripture ambiguity fixture", 6081);
        Ayah next = new Ayah(92, 16, "clear ending", "non-scripture ambiguity fixture", 6073);
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update initial = transcript.accept(1, Arrays.asList("unknown words", a.arabic), false, 1000);
        require(follow(tracker, a, initial, a, 1000) != null, "An initial secondary can locate a source without certifying its primary");
        List<VoiceFollowTracker.Candidate> ambiguous = Arrays.asList(
                new VoiceFollowTracker.Candidate(a, VoiceFollowTracker.sourceMatch(a.arabic, a.arabic)),
                new VoiceFollowTracker.Candidate(competing, VoiceFollowTracker.sourceMatch(competing.arabic, a.arabic)));
        VoiceTranscript.Update changed = transcript.accept(1, Arrays.asList(a.arabic, competing.arabic), false, 2000);
        require(tracker.update(ambiguous, changed, VoiceFollowTracker.evidenceKey(changed.primaryContextHypotheses), a.id, a.ordinal, 2000) == null,
                "A new ambiguous evidence set cannot certify the old located source");
        VoiceTranscript.Update finalText = transcript.accept(1, Arrays.asList(a.arabic + ".", competing.arabic), true, 2100);
        require(tracker.update(ambiguous, finalText, VoiceFollowTracker.evidenceKey(finalText.primaryContextHypotheses), a.id, a.ordinal, 2100) == null,
                "Equivalent punctuation adds no disambiguating evidence");
        VoiceTranscript.Update following = transcript.accept(2, Collections.singletonList(next.arabic), true, 3000);
        require(tracker.continuationMatch(next, following, a.id, a.ordinal) == null,
                "Completion on a repeated key requires that exact evidence set's accepted source, not an older acceptance");
    }

    private static void cumulativeSameEndpointRecitation() {
        Ayah third = new Ayah(92, 17, "وَسَيُجَنَّبُهَا ٱلْأَتْقَى", "bundled-source", 6074);
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList(PRECEDING.arabic), false, 1000);
        require(follow(tracker, PRECEDING, first, PRECEDING, 1000) != null, "The first cumulative source is proved");
        VoiceTranscript.Update second = transcript.accept(1, Collections.singletonList(PRECEDING.arabic + " " + FOLLOWING.arabic), false, 2000);
        require(follow(tracker, FOLLOWING, second, PRECEDING, 2000) != null,
                "An exact growing same-endpoint primary can cross the proved canonical boundary");
        VoiceTranscript.Update finalText = transcript.accept(1, Collections.singletonList(PRECEDING.arabic + " " + FOLLOWING.arabic + " " + third.arabic), true, 3000);
        require(follow(tracker, third, finalText, FOLLOWING, 3000) != null,
                "The updated whole primary/rolling snapshot proves the next cumulative boundary too");
        require(finalText.displayText.equals(PRECEDING.arabic + " " + FOLLOWING.arabic + " " + third.arabic),
                "Cumulative following never rewrites or trims the provider display as scripture");

        for (String changed : Arrays.asList(PRECEDING.arabic.replace("لَا", "لَيْسَ"), "لا " + PRECEDING.arabic,
                "لا " + "x".repeat(2300) + " " + PRECEDING.arabic)) {
            transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), false, 1000), PRECEDING, 1000);
            VoiceTranscript.Update correction = transcript.accept(1,
                    Arrays.asList(changed + " " + FOLLOWING.arabic, PRECEDING.arabic + " " + FOLLOWING.arabic), false, 2000);
            require(tracker.continuationMatch(FOLLOWING, correction, PRECEDING.id, PRECEDING.ordinal) == null,
                    "A current alternative cannot preserve an older source after its actual primary prefix changed or clipped");
        }

        for (boolean dispatchFinal : Arrays.asList(false, true)) {
            transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
            follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), false, 1000), PRECEDING, 1000);
            follow(tracker, FOLLOWING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic + " " + FOLLOWING.arabic), false, 2000), PRECEDING, 2000);
            VoiceTranscript.Update shortened = transcript.accept(1, Collections.singletonList(PRECEDING.arabic + " الذي كذب"), true, 2100);
            if (dispatchFinal) follow(tracker, FOLLOWING, shortened, FOLLOWING, 2100);
            VoiceTranscript.Update ending = transcript.accept(2, Collections.singletonList("وتولى"), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, ending, FOLLOWING.id, FOLLOWING.ordinal) != null,
                    "A shortened cumulative final retains only its literal source prefix for the next endpoint");
            follow(tracker, FOLLOWING, ending, FOLLOWING, 3000);
            VoiceTranscript.Update next = transcript.accept(3, Collections.singletonList(third.arabic), true, 4000);
            require(follow(tracker, third, next, FOLLOWING, 4000) != null,
                    "Restoring cumulative finality permits the following source without repeating reader movement");
        }

        Ayah before = new Ayah(92, 15, "not alpha beta", "non-scripture repeated-boundary fixture", 6072);
        Ayah after = new Ayah(92, 16, "beta gamma", "non-scripture repeated-boundary fixture", 6073);
        for (String nextWords : Arrays.asList("beta gamma", "gamma")) {
            transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
            follow(tracker, before, transcript.accept(1, Collections.singletonList(before.arabic), false, 1000), before, 1000);
            VoiceTranscript.Update growing = transcript.accept(1, Collections.singletonList(before.arabic + " " + nextWords), false, 2000);
            VoiceFollowTracker.Match match = tracker.continuationMatch(after, growing, before.id, before.ordinal);
            require((match != null) == nextWords.startsWith("beta"),
                    "The same-endpoint proof never collapses a genuinely repeated boundary word");
        }
    }

    private static void silenceRequestIdsDoNotInventSpeech() {
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        require(transcript.accept(2, Collections.emptyList(), true, 1500) == null,
                "An empty provider endpoint commits no speech");
        transcript.discardPartial(2);
        transcript.discardPartial(3);
        VoiceTranscript.Update next = transcript.accept(4, Collections.singletonList(FOLLOWING.arabic), true, 4000);
        require(next.previousUtteranceId == 1 && follow(tracker, FOLLOWING, next, PRECEDING, 4000) != null,
                "Short silence request IDs cannot break exact adjacency of the actual committed primaries");

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        follow(tracker, FOLLOWING, transcript.accept(2, Collections.singletonList("الذي"), true, 2000), PRECEDING, 2000);
        transcript.discardPartial(3);
        VoiceTranscript.Update ending = transcript.accept(7, Collections.singletonList("كذب وتولى"), true, 4000);
        require(ending.previousUtteranceId == 2 && follow(tracker, FOLLOWING, ending, PRECEDING, 4000) != null,
                "An exact pending prefix survives only silent intervening request IDs");

        transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
        follow(tracker, PRECEDING, transcript.accept(1, Collections.singletonList(PRECEDING.arabic), true, 1000), PRECEDING, 1000);
        transcript.accept(2, Collections.singletonList(PRECEDING.arabic), true, 2000);
        transcript.discardPartial(3);
        next = transcript.accept(4, Collections.singletonList(FOLLOWING.arabic), true, 3000);
        require(next.previousUtteranceId == 2
                        && tracker.continuationMatch(FOLLOWING, next, PRECEDING.id, PRECEDING.ordinal) == null,
                "A skipped spoken endpoint still fails even when it repeats the same exact source tail");
    }

    private static void wholePrimaryLocalSourceProof() {
        Ayah before = new Ayah(71, 21,
                "قَالَ نُوحٌ رَّبِّ إِنَّهُمْ عَصَوْنِى وَٱتَّبَعُوا۟ مَن لَّمْ يَزِدْهُ مَالُهُۥ وَوَلَدُهُۥٓ إِلَّا خَسَارًا",
                "bundled-source", 5439);
        Ayah after = new Ayah(71, 22, "وَمَكَرُوا۟ مَكْرًا كُبَّارًا", "bundled-source", 5440);
        require(new SourceText(before.arabic).tokens.size() == 13, "The real whole-source control exceeds the ordinary ten-word query");
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList(before.arabic), true, 1000);
        VoiceFollowTracker.Match whole = VoiceFollowTracker.wholePrimaryMatch(before, first);
        require(whole != null && whole.matched == 13 && whole.exact == 13 && whole.queryTokens == 13
                        && whole.sourceTokens == 13 && whole.coverage == 1 && whole.density == 1,
                "Whole-primary local proof accounts for every supplied and source word without a skip");
        require(whole.activeText(before.arabic).equals("خَسَارًا") && whole.start == 0
                        && whole.end == before.arabic.codePointCount(0, before.arabic.length()),
                "The direct whole-source match retains all original marks and full source offsets");
        require(follow(tracker, before, first, before, 1000) != null, "The production-shaped local path certifies the actual thirteen-word primary");
        VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(after.arabic), true, 2000);
        require(follow(tracker, after, next, before, 2000) != null,
                "The real71:21 to71:22 control advances after its longer predecessor is completely proved");

        for (String supplied : Arrays.asList("لا " + before.arabic, "كلام مختلف " + before.arabic,
                before.arabic + " لا", before.arabic.replace("نُوحٌ", "شيء"))) {
            VoiceTranscript.Update update = new VoiceTranscript().accept(1, Collections.singletonList(supplied), true, 1000);
            require(VoiceFollowTracker.wholePrimaryMatch(before, update) == null,
                    "Whole-primary proof rejects added negatives, unknown prefix/tail and changed source words");
        }
        VoiceTranscript.Update secondary = new VoiceTranscript().accept(1,
                Arrays.asList("لا كلام مختلف", before.arabic), true, 1000);
        require(VoiceFollowTracker.wholePrimaryMatch(before, secondary) == null,
                "An exact whole secondary cannot impersonate the actual primary for longer-source proof");

        for (boolean earlierEndpoint : Arrays.asList(false, true)) {
            transcript = new VoiceTranscript();tracker = new VoiceFollowTracker();
            String unknown = "لا " + "x".repeat(1300);
            if (earlierEndpoint) transcript.accept(1, Collections.singletonList(unknown), true, 1000);
            VoiceTranscript.Update clipped = transcript.accept(earlierEndpoint ? 2 : 1,
                    Collections.singletonList(earlierEndpoint ? before.arabic : unknown + " " + before.arabic), true, 2000);
            require(clipped.primaryContextHypotheses.get(0).equals(before.arabic) && clipped.primaryContextTruncated,
                    "A search tail can look like the exact source after earlier unknown words were clipped");
            require(VoiceFollowTracker.wholePrimaryMatch(before, clipped) == null,
                    "Whole-source equality never conceals clipped unknown history from this or a prior endpoint");
            follow(tracker, before, clipped, before, 2000);
            next = transcript.accept(earlierEndpoint ? 3 : 2, Collections.singletonList(after.arabic), true, 3000);
            require(tracker.continuationMatch(after, next, before.id, before.ordinal) == null,
                    "An ordinary located source with hidden history cannot acquire a new completion exception");
        }
        transcript = new VoiceTranscript();
        transcript.accept(1, Collections.singletonList("كلام مختلف"), true, 1000);
        VoiceTranscript.Update unknown = transcript.accept(2, Collections.singletonList(before.arabic), true, 2000);
        require(VoiceFollowTracker.wholePrimaryMatch(before, unknown) == null,
                "Intact but unknown older primary history is not silently consumed by the whole-source helper");

        String twentyFour = String.join(" ", Collections.nCopies(24, "amber"));
        Ayah bounded = new Ayah(92, 15, twentyFour, "non-scripture maximum-window fixture", 6072);
        VoiceTranscript.Update atLimit = new VoiceTranscript().accept(1, Collections.singletonList(twentyFour), true, 1000);
        require(VoiceFollowTracker.wholePrimaryMatch(bounded, atLimit) != null,
                "Exact complete local proof supports its declared twenty-four-word maximum");
        Ayah oversized = new Ayah(92, 15, "لا " + twentyFour, "non-scripture maximum-window fixture", 6072);
        VoiceTranscript.Update extraBoundary = new VoiceTranscript().accept(1, Collections.singletonList(oversized.arabic), true, 1000);
        require(!extraBoundary.primaryContextTruncated && TextMatch.tokens(extraBoundary.primaryContextHypotheses.get(0)).size() == 25
                        && VoiceFollowTracker.wholePrimaryMatch(oversized, extraBoundary) == null,
                "The whole-source helper stays within twenty-four words even when another window retains an adjacent negative");
        Ayah singleton = new Ayah(20, 1, "طه", "non-scripture singleton-rule fixture", 2348);
        require(VoiceFollowTracker.wholePrimaryMatch(singleton,
                new VoiceTranscript().accept(1, Collections.singletonList(singleton.arabic), true, 1000)) == null,
                "The helper leaves singleton-source eligibility to the existing specialized rules");
    }

    private static void chunkedWholeSource() {
        SourceText source = new SourceText(PRECEDING.arabic);
        for (int split = 1; split < source.tokens.size(); split++) {
            VoiceTranscript transcript = new VoiceTranscript();
            VoiceFollowTracker tracker = new VoiceFollowTracker();
            VoiceTranscript.Update first = transcript.accept(1,
                    Collections.singletonList(source.range(0, split).text), true, 1000);
            follow(tracker, PRECEDING, first, PRECEDING, 1000);
            VoiceTranscript.Update second = transcript.accept(2,
                    Collections.singletonList(source.range(split, source.tokens.size()).text), true, 2000);
            VoiceFollowTracker.Candidate completed = follow(tracker, PRECEDING, second, PRECEDING, 2000);
            require(completed != null && completed.match.matched == source.tokens.size(),
                    "The concatenated provider segments exactly cover the source at split " + split);
            VoiceTranscript.Update next = transcript.accept(3,
                    Collections.singletonList(FOLLOWING.arabic), true, 3000);
            VoiceFollowTracker.Candidate advanced = follow(tracker, FOLLOWING, next, PRECEDING, 3000);
            require(advanced != null && advanced.id.equals(FOLLOWING.id),
                    "A complete source read across segments can advance without reusing its consumed لا: split " + split);
            require(advanced.match.activeText(FOLLOWING.arabic).equals("وَتَوَلَّىٰ"),
                    "Segment completion still highlights the unchanged marked source word");
            require(next.displayText.equals(PRECEDING.arabic + " " + FOLLOWING.arabic),
                    "Boundary evidence never deletes recognized words from the displayed transcript");
        }
    }

    private static void punctuationOnlyFinalCorrection() {
        for (String ending : Arrays.asList(".", "،", "؟")) {
            VoiceTranscript transcript = new VoiceTranscript();
            VoiceFollowTracker tracker = new VoiceFollowTracker();
            VoiceTranscript.Update partial = transcript.accept(1,
                    Collections.singletonList(PRECEDING.arabic), false, 1000);
            require(follow(tracker, PRECEDING, partial, PRECEDING, 1000) != null,
                    "The partial already confirms every normalized source word");
            VoiceTranscript.Update corrected = transcript.accept(1,
                    Collections.singletonList(PRECEDING.arabic + ending), true, 1100);
            // The final may be coalesced while its matching partial is still being searched.
            VoiceTranscript.Update next = transcript.accept(2,
                    Collections.singletonList(FOLLOWING.arabic), true, 2000);
            require(follow(tracker, FOLLOWING, next, PRECEDING, 2000) != null,
                    "Provider-added final punctuation cannot block an unchanged source boundary: " + ending);
            require(corrected.displayText.endsWith(ending)
                    && next.displayText.contains(PRECEDING.arabic + ending),
                    "Normalized source proof preserves the provider's real final punctuation");
        }
    }

    private static void unconfirmedPrefixesAndCorrections() {
        for (String oldPrefix : Arrays.asList("لا شيء مختلف", "كلام آخر")) {
            VoiceTranscript transcript = new VoiceTranscript();
            VoiceFollowTracker tracker = new VoiceFollowTracker();
            transcript.accept(1, Collections.singletonList(oldPrefix), true, 100);
            VoiceTranscript.Update first = transcript.accept(2, Collections.singletonList("لَا يَصْلَىٰهَآ"), true, 1000);
            follow(tracker, PRECEDING, first, PRECEDING, 1000);
            VoiceTranscript.Update second = transcript.accept(3, Collections.singletonList("إِلَّا ٱلْأَشْقَى"), true, 2000);
            follow(tracker, PRECEDING, second, PRECEDING, 2000);
            VoiceTranscript.Update next = transcript.accept(4, Collections.singletonList(FOLLOWING.arabic), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, next, PRECEDING.id, PRECEDING.ordinal) == null,
                    "Whole-source evidence cannot relabel older unmatched context as consumed: " + oldPrefix);
        }

        for (String correction : Arrays.asList("لا", "شيء", "ليس")) {
            VoiceTranscript transcript = new VoiceTranscript();
            VoiceFollowTracker tracker = new VoiceFollowTracker();
            VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList("لَا يَصْلَىٰهَآ"), true, 1000);
            follow(tracker, PRECEDING, first, PRECEDING, 1000);
            VoiceTranscript.Update second = transcript.accept(2, Collections.singletonList("إِلَّا ٱلْأَشْقَى"), false, 2000);
            follow(tracker, PRECEDING, second, PRECEDING, 2000);
            transcript.accept(2, Collections.singletonList("إِلَّا ٱلْأَشْقَى " + correction), true, 2100);
            VoiceTranscript.Update next = transcript.accept(3, Collections.singletonList(FOLLOWING.arabic), true, 3000);
            require(tracker.continuationMatch(FOLLOWING, next, PRECEDING.id, PRECEDING.ordinal) == null,
                    "A changed final after split-source completion cannot erase an unconsumed token: " + correction);
        }

        VoiceTranscript transcript = new VoiceTranscript();
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        SourceText source = new SourceText(PRECEDING.arabic);
        VoiceTranscript.Update first = transcript.accept(1,
                Collections.singletonList(source.range(0, 3).text), true, 1000);
        follow(tracker, PRECEDING, first, PRECEDING, 1000);
        VoiceTranscript.Update ending = transcript.accept(2,
                Collections.singletonList(source.range(3, 4).text), false, 2000);
        follow(tracker, PRECEDING, ending, PRECEDING, 2000);
        transcript.accept(2, Collections.singletonList("لا " + source.range(3, 4).text), true, 2100);
        Ayah longNext = new Ayah(92, 16,
                "amber birch cedar dawn elm fern grove hazel iris jade kite lake moss north oak pine quartz reed sage thyme umber vine willow",
                "non-scripture truncated-boundary fixture", 6073);
        VoiceTranscript.Update next = transcript.accept(3, Collections.singletonList(longNext.arabic), true, 3000);
        require(tracker.continuationMatch(longNext, next, PRECEDING.id, PRECEDING.ordinal) == null,
                "A short final source segment cannot certify a boundary whose newly added negative was truncated away");
    }

    private static void negationSurvivesAlignmentWindow() {
        String positive = "amber birch cedar dawn elm fern grove hazel iris jade kite lake moss north oak pine quartz reed sage thyme umber vine willow zenith";
        for (String negative : Arrays.asList("لا", "ولا", "ما", "not", "नहीं", "ना", "wala", "walam", "walan")) {
            require(VoiceFollowTracker.sourceMatch(positive, negative + " " + positive) == null,
                    "Alignment's own token cutoff cannot discard an adjacent negative: " + negative);
            VoiceFollowTracker.Match supported = VoiceFollowTracker.sourceMatch(negative + " " + positive, negative + " " + positive);
            require(supported != null && supported.matched == 25 && supported.exact == 25,
                    "The bounded extra negative can match when the original source attests it: " + negative);
        }
        String source = "تقبل صلاة عبد وقف عند الباب ثم قال كلاما حسنا";
        String heard = VoiceTranscript.trailingQuery("ما " + source, 10);
        require(heard.startsWith("ما "), "The actual ten-word reader window preserves its adjacent particle");
        require(VoiceFollowTracker.sourceMatch(source, heard) == null,
                "A boundary already retained by the ten-word reader window cannot be discarded as leading noise");
        Ayah fixture = new Ayah(2, 3, source, "non-scripture context-boundary fixture", 9);
        require(new VoiceFollowTracker().observe(Collections.singletonList(fixture), Collections.singletonList(heard),
                fixture.id, fixture.ordinal, 1000) == null,
                "Retained ambiguous context cannot move a reader onto a source that omits it");
        VoiceFollowTracker.Match attested = VoiceFollowTracker.sourceMatch("ما " + source, heard);
        require(attested != null && attested.matched == 11 && attested.exact == 11,
                "An explicitly attested ما remains alignable without interpreting its grammatical role");

        Ayah before = new Ayah(93, 3, "مَا وَدَّعَكَ رَبُّكَ وَمَا قَلَىٰ", "bundled-source", 6081);
        Ayah after = new Ayah(93, 4, "وَلَلْـَٔاخِرَةُ خَيْرٌ لَّكَ مِنَ ٱلْأُولَىٰ", "bundled-source", 6082);
        VoiceTranscript transcript = new VoiceTranscript();VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update first = transcript.accept(1, Collections.singletonList(before.arabic), true, 1000);
        require(follow(tracker, before, first, before, 1000) != null, "The preceding source containing ما is fully confirmed");
        VoiceTranscript.Update next = transcript.accept(2, Collections.singletonList(after.arabic), true, 2000);
        require(VoiceFollowTracker.sourceMatch(after.arabic, VoiceTranscript.trailingQuery(next.primaryContextHypotheses.get(0), 10)) == null,
                "Ordinary matching alone cannot silently consume the preceding source's leading ما");
        require(follow(tracker, after, next, before, 2000) != null,
                "Canonical-next following can consume ما only through the completed-source boundary proof");
    }

    private static void repeatedCandidatesCannotHideAmbiguity() {
        // Synthetic passages exercise ranking only; none are scripture or app content.
        Ayah current = new Ayah(2, 4, "silver morning", "ranking-fixture", 11);
        Ayah repeated = new Ayah(2, 40, current.arabic, "ranking-fixture", 47);
        Ayah different = new Ayah(2, 50, "silver golden morning", "ranking-fixture", 57);
        List<String> spoken = Collections.singletonList("silver morning");
        require(new VoiceFollowTracker().observe(Arrays.asList(current, different), spoken,
                current.id, current.ordinal, 1000) == null,
                "These distinct passages are too close under the existing ambiguity threshold");
        List<Ayah> candidates = new ArrayList<>(Arrays.asList(current, repeated, different));
        for (int turn = 0; turn < 6; turn++) {
            Collections.rotate(candidates, 1);
            if (turn == 3) Collections.reverse(candidates);
            require(new VoiceFollowTracker().observe(candidates, spoken, current.id, current.ordinal, 1000) == null,
                    "A second occurrence of the best passage cannot hide a third close, different passage");
        }
        require(new VoiceFollowTracker().observe(Arrays.asList(repeated, current), spoken,
                current.id, current.ordinal, 1000) != null,
                "A real repeated-source tie still resolves to the currently open passage");
    }

    private static VoiceFollowTracker.Candidate follow(VoiceFollowTracker tracker, Ayah ayah,
            VoiceTranscript.Update update, Ayah current, long now) {
        List<String> phrases = new ArrayList<>();
        for (String hypothesis : update.primaryContextHypotheses) {
            phrases.add(VoiceTranscript.trailingQuery(hypothesis, 10));
            if (phrases.size() == 3) break;
        }
        VoiceFollowTracker.Match best = null;
        for (String phrase : phrases) {
            VoiceFollowTracker.Match match = VoiceFollowTracker.sourceMatch(ayah.arabic, phrase,
                    tracker.preferredCodePointFor(ayah.id));
            if (match != null && (best == null || match.score > best.score)) best = match;
        }
        if (ayah.id.equals(current.id) || ayah.ordinal == current.ordinal + 1) {
            VoiceFollowTracker.Match whole = VoiceFollowTracker.wholePrimaryMatch(ayah, update);
            if (whole != null) best = whole;
        }
        VoiceFollowTracker.Match continuation = tracker.continuationMatch(ayah, update, current.id, current.ordinal);
        if (continuation != null) best = continuation;
        List<VoiceFollowTracker.Candidate> candidates = best == null ? Collections.emptyList()
                : Collections.singletonList(tracker.quranCandidate(ayah, best, phrases));
        return tracker.update(candidates, update, VoiceFollowTracker.evidenceKey(phrases), current.id, current.ordinal, now);
    }

    private static void require(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
}
