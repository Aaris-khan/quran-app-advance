package com.aaris.quran.core;

import java.util.*;

/** Speech publication, primary-source acceptance, and movement without Android hardware. */
public final class LiveReadingChecks {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static Ayah first(int number, String text) {
        return new Ayah(1, number, text, "fixture", number - 1);
    }
    private static final Ayah OPENING = first(1, "بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ");
    private static final Ayah SECOND = first(2, "ٱلْحَمْدُ لِلَّهِ رَبِّ ٱلْعَٰلَمِينَ");
    private static final Ayah THIRD = first(3, "ٱلرَّحْمَٰنِ ٱلرَّحِيمِ");
    private static final Ayah FOURTH = first(4, "مَٰلِكِ يَوْمِ ٱلدِّينِ");
    private static final Ayah FIFTH = first(5, "إِيَّاكَ نَعْبُدُ وَإِيَّاكَ نَسْتَعِينُ");
    private static final List<Ayah> PAGE = Arrays.asList(OPENING, SECOND, THIRD, FOURTH, FIFTH);

    private static final class Reader {
        final VoiceFollowTracker tracker = new VoiceFollowTracker();
        final VoiceTranscript speech = new VoiceTranscript();
        Ayah current;
        boolean anchored;
        Reader(Ayah current) { this.current = current; }
        VoiceFollowTracker.Candidate hear(long id, long ms, boolean done, String... spoken) {
            VoiceTranscript.Update update = speech.accept(id, Arrays.asList(spoken), done, ms);
            List<String> phrases = new ArrayList<>();
            for (String phrase : update.primaryContextHypotheses) phrases.add(VoiceTranscript.trailingQuery(phrase, 10));
            Map<String, VoiceFollowTracker.Candidate> local = new LinkedHashMap<>();
            anchored = tracker.addLocalCandidates(local, PAGE, phrases, update, current.id, current.ordinal);
            VoiceFollowTracker.Candidate accepted = tracker.update(new ArrayList<>(local.values()), update,
                    VoiceFollowTracker.evidenceKey(phrases), current.id, current.ordinal, ms);
            if (accepted != null) current = PAGE.get(accepted.ordinal);
            return accepted;
        }
    }

    public static int run() {
        checks = 0;
        bidirectionalReading();
        slowAndAmbiguousReading();
        continuedReading();
        sharedEnding();
        uniqueSourcePosition();
        dispatchAndPace();
        return checks;
    }

    private static void bidirectionalReading() {
        Reader reader = new Reader(THIRD);
        check(reader.hear(1, 100, true, THIRD.arabic) != null, "Current short ayah beats the repeated preface");
        VoiceFollowTracker.Candidate back = reader.hear(2, 600, false, "الحمد لله");
        check(back != null && back.isReposition() && reader.current == SECOND && reader.anchored,
                "The first clear partial returns from 1:3 to 1:2 without global retrieval");
        check(back.match.activeText(SECOND.arabic).equals("لِلَّهِ"), "Reverse marker keeps the exact source vowel marks");
        VoiceFollowTracker.Candidate finish = reader.hear(2, 1200, true, "الحمد لله رب العالمين");
        check(finish != null && finish.match.exact == 3 && finish.match.activeText(SECOND.arabic).equals("ٱلْعَٰلَمِينَ"),
                "Ordinary spelling keeps the last marked word and does not claim a literal spelling");
        check(reader.hear(3, 1800, true, THIRD.arabic) != null && reader.current == THIRD, "Resume forward after a repeat");
        check(reader.hear(4, 2400, true, "مالك يوم الدين") != null && reader.current == FOURTH,
                "Source small alif allows ordinary spelling with two exact anchors");
        check(reader.hear(5, 3000, true, THIRD.arabic) != null && reader.current == THIRD,
                "A complete immediate predecessor outranks an embedded copy in the preface");
        Reader cumulative = new Reader(THIRD);
        cumulative.hear(1, 0, false, THIRD.arabic);
        check(cumulative.hear(1, 500, false, THIRD.arabic + " " + SECOND.arabic) != null
                && cumulative.current == SECOND, "Cumulative partial can turn back over a proved boundary");
        Reader skip = new Reader(SECOND);
        check(skip.hear(1, 0, false, FIFTH.arabic) != null && skip.current == FIFTH, "Local three-ayah skip");
        check(skip.hear(1, 400, true, FIFTH.arabic) == null, "Repeated final does not move twice");
    }

    private static void slowAndAmbiguousReading() {
        Reader slow = new Reader(SECOND);
        slow.hear(1, 100, true, "الحمد لله");
        VoiceFollowTracker.Candidate resumed = slow.hear(2, 7100, false, "رب");
        check(resumed != null && slow.anchored && resumed.match.activeText(SECOND.arabic).equals("رَبِّ"),
                "After seven quiet seconds just the next source word resumes the same ayah");
        Reader uncertain = new Reader(SECOND);
        uncertain.hear(1, 100, true, "الحمد لله");
        check(uncertain.hear(2, 7100, false, "العلمين") == null, "One word cannot skip a missing word");
        check(new Reader(THIRD).hear(1, 0, true, "الحمد") == null, "A lone word cannot select a different ayah");
        check(new Reader(THIRD).hear(1, 0, true, "ضجيج", SECOND.arabic) == null,
                "An alternative cannot grant a one-update reversal");
        for (String qualifier : Arrays.asList("لا", "وما", "فما")) {
            Reader r = new Reader(THIRD);
            r.hear(1, 0, false, THIRD.arabic);
            r.hear(1, 100, true, THIRD.arabic + " " + qualifier);
            check(r.hear(2, 300, true, SECOND.arabic) == null, "An unconsumed qualifier blocks fast reversal: " + qualifier);
        }
        Reader conflict = new Reader(THIRD);
        check(conflict.hear(1, 0, false, SECOND.arabic, FIFTH.arabic) == null,
                "Equally strong alternative source blocks the quick jump");
        Reader afterReset = new Reader(SECOND);
        afterReset.hear(1, 0, true, "الحمد لله");
        afterReset.tracker.reset();
        check(afterReset.hear(2, 6000, true, "رب") == null, "Reset clears the old word anchor");
    }

    private static void continuedReading() {
        Reader longSession = new Reader(SECOND);
        for (int i = 0; i < 11; i++) {
            check(longSession.hear(i + 1, (i + 1) * 1000L, true, i % 2 == 0 ? "الحمد لله رب" : "الحمد لله") != null,
                    "A repeated partial source can remain locked beyond the 24-word window");
        }
        check(longSession.hear(12, 12000, false, OPENING.arabic) != null && longSession.current == OPENING,
                "A fully retained pair of proven endpoints supports a late return");
        Reader alternative = new Reader(THIRD);
        check(alternative.hear(1, 0, true, "صوت آخر", THIRD.arabic) != null, "Secondary can locate the current source");
        check(alternative.hear(2, 700, false, "الحمد لله") == null, "A secondary cannot certify an unrelated previous primary");
        Reader clipped = new Reader(THIRD);
        clipped.speech.accept(1, Collections.singletonList("لا " + "صوت ".repeat(30)), true, 0);
        clipped.hear(2, 500, true, THIRD.arabic);
        check(clipped.hear(3, 900, false, SECOND.arabic) == null,
                "Clipped unverified history cannot grant a fast jump");
        Reader nearMiss = new Reader(THIRD);
        nearMiss.hear(1, 0, false, THIRD.arabic);
        nearMiss.speech.accept(1, Collections.singletonList(THIRD.arabic + " لا"), true, 50);
        check(nearMiss.hear(2, 100, true, SECOND.arabic) == null, "Corrected prior primary invalidates a restart");
    }

    private static void sharedEnding() {
        Ayah opening = new Ayah(114, 1, "بسم الله الرحمن الرحيم قل أعوذ برب الناس", "fixture", 6230);
        Ayah second = new Ayah(114, 2, "ملك الناس", "fixture", 6231);
        Ayah third = new Ayah(114, 3, "إله الناس", "fixture", 6232);
        VoiceTranscript speech = new VoiceTranscript();
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        List<Ayah> page = Arrays.asList(opening, second, third);
        Ayah current = opening;
        for (Ayah expected : page) {
            List<String> spoken = expected == opening ? Collections.singletonList(opening.arabic)
                    : Arrays.asList(expected.arabic, "صوت الناس");
            VoiceTranscript.Update update = speech.accept(expected.number, spoken, true, expected.number * 1500L);
            List<String> phrases = new ArrayList<>();
            for (String alternative : update.primaryContextHypotheses)
                phrases.add(VoiceTranscript.trailingQuery(alternative, 10));
            Map<String, VoiceFollowTracker.Candidate> local = new LinkedHashMap<>();
            tracker.addLocalCandidates(local, page, phrases, update, current.id, current.ordinal);
            VoiceFollowTracker.Candidate result = tracker.update(new ArrayList<>(local.values()), update,
                    VoiceFollowTracker.evidenceKey(phrases), current.id, current.ordinal, expected.number * 1500L);
            check(result != null && expected.id.equals(result.id), "Prior words outvoted the new ending in " + expected.id);
            current = expected;
        }
    }

    private static void uniqueSourcePosition() {
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update update = new VoiceTranscript().accept(1, Collections.singletonList(FIFTH.arabic), false, 0);
        SearchEngine engine = SearchEngine.forRecitation(PAGE);
        VoiceFollowTracker.Candidate found = tracker.locateRecitation(engine, update, OPENING.id, 0);
        check(found != null && found.id.equals(FIFTH.id) && found.match.exact == 4, "Unique four-word primary finds a distant position");
        check(tracker.update(Collections.singletonList(found), update, VoiceFollowTracker.evidenceKey(update.hypotheses),
                OPENING.id, 0, 0) == found, "Unique indexed position needs no second partial");
        tracker.reset();
        for (Ayah duplicate : Arrays.asList(first(6, FIFTH.arabic), first(6, FIFTH.arabic + " " + FIFTH.arabic))) {
            List<Ayah> repeated = new ArrayList<>(PAGE);repeated.add(duplicate);
            check(tracker.locateRecitation(SearchEngine.forRecitation(repeated), update, OPENING.id, 0) == null,
                    "Repeated phrases are checked against the whole index");
        }
        check(SearchEngine.forRecitation(Collections.singletonList(first(6, FIFTH.arabic + " " + FIFTH.arabic)))
                .uniqueRecitation(TextMatch.tokens(FIFTH.arabic)) == null, "Repeated locations within one ayah are ambiguous");
        check(tracker.locateRecitation(engine, update, "H:book:1", -1) == null, "No global shortcut from a Hadith position");
        VoiceTranscript.Update negative = new VoiceTranscript().accept(1, Collections.singletonList("لا " + FIFTH.arabic), true, 0);
        check(tracker.locateRecitation(engine, negative, OPENING.id, 0) == null, "A missing negative prevents global lock");
    }

    private static void dispatchAndPace() {
        VoiceTranscript speech = new VoiceTranscript();
        VoiceDispatchQueue queue = new VoiceDispatchQueue();
        queue.offer(speech.accept(1, Collections.singletonList("الحمد لله"), false, 0), 0, true);
        check(queue.poll(44) == null && queue.nextDelayMs(44) == 1, "Short reader debounce remains bounded");
        VoiceDispatchQueue.Ticket first = queue.poll(45);
        check(first != null && queue.complete(first.id), "Settled reader partial can dispatch at 45 ms");
        for (int ms = 50; ms <= 150; ms += 10)
            queue.offer(speech.accept(1, Collections.singletonList("الحمد لله " + ms), false, ms), ms, true);
        check(queue.nextDelayMs(150) == 20 && queue.poll(170) != null, "Sustained changes cannot starve a reader update");
        int slow = move(1400, 60), fast = move(180, 60), fast120 = move(180, 120);
        check(fast > slow + 20 && fast < 180, "Fast speech catches up faster, without overshoot");
        check(Math.abs(fast - fast120) <= 3, "Cadence stays stable on a 120Hz screen");
    }
    private static int move(int spacing, int hz) {
        VoiceGlideMotion motion = new VoiceGlideMotion(1);
        for (int i = 0; i < 4; i++) motion.onTarget((long) i * spacing, false);
        int y = 0;
        for (int i = 0; i < hz / 3; i++) y += motion.step(180 - y, 1. / hz);
        return y;
    }
    public static void main(String[] args) { System.out.println("Live reader checks passed: " + run()); }
}
