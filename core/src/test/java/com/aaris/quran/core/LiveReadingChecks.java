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
        final List<Ayah> page;
        Ayah current;
        boolean anchored;
        Reader(Ayah current) { this(current, PAGE); }
        Reader(Ayah current, List<Ayah> page) { this.current = current; this.page = page; }
        VoiceFollowTracker.Candidate hear(long id, long ms, boolean done, String... spoken) {
            VoiceTranscript.Update update = speech.acceptReader(id, Arrays.asList(spoken), done, ms);
            List<String> phrases = new ArrayList<>();
            for (String phrase : update.primaryContextHypotheses) phrases.add(VoiceTranscript.trailingQuery(phrase, 10));
            Map<String, VoiceFollowTracker.Candidate> local = new LinkedHashMap<>();
            anchored = tracker.addLocalCandidates(local, page, phrases, update, current.id, current.ordinal);
            VoiceFollowTracker.Candidate accepted = tracker.update(new ArrayList<>(local.values()), update,
                    VoiceFollowTracker.evidenceKey(phrases), current.id, current.ordinal, ms);
            if (accepted != null) current = page.get(accepted.ordinal - page.get(0).ordinal);
            return accepted;
        }
    }

    public static int run() {
        checks = 0;
        longNoisyPrimary();
        droppedBoundary();
        shortBoundary();
        repeatedEnding();
        joinedBoundary();
        longVowelSpelling();
        spokenOpeningLetters();
        rapidCardMotion();
        readingSpace();
        primaryEndings();
        splitReaderCallbacks();
        clippedReaderCallbacks();
        bidirectionalReading();
        slowAndAmbiguousReading();
        continuedReading();
        uninterruptedRepeats();
        sharedOpenings();
        sharedEnding();
        uniqueSourcePosition();
        crossBoundaryLocation();
        alternateRetrieval();
        softVoiceFrames();
        dispatchAndPace();
        rapidSpeech();
        return checks;
    }

    private static void primaryEndings() {
        Reader live = new Reader(SECOND);
        VoiceFollowTracker.Candidate before = live.hear(1, 0, false, "الحمد لله رب");
        check(before != null && !before.primaryEnding, "A pause before the last word cannot turn the page");
        VoiceFollowTracker.Candidate last = live.hear(1, 450, false, "الحمد لله رب العالمين");
        check(last != null && last.primaryEnding && live.current == SECOND,
                "The primary ending can reveal the next opening before a provider final");
        check(live.hear(1, 800, true, "الحمد لله رب العالمين") == null,
                "A duplicate final must not turn the page twice");
        Reader alternate = new Reader(SECOND);
        VoiceFollowTracker.Candidate secondary = alternate.hear(1, 0, true, "الحمد لله", SECOND.arabic);
        check(secondary != null && secondary.match.activeWordIndex == 3 && !secondary.primaryEnding,
                "A longer secondary hypothesis alone cannot skip the translation");
        Ayah old = new Ayah(97,2,"وما ادراك ما ليلة القدر","fixture",1);
        Ayah next = new Ayah(97,3,"ليلة القدر خير من ألف شهر","fixture",2);
        Reader overlap = new Reader(old, Arrays.asList(old,next));
        check(overlap.hear(1,0,true,old.arabic).primaryEnding, "97:2 ends on the primary");
        check(overlap.hear(2,350,false,"ليلة القدر") == null && overlap.anchored && overlap.current == old,
                "A shared opening cannot drag the screen back to the previous ending");
        VoiceFollowTracker.Candidate forward = overlap.hear(2,700,false,"ليلة القدر خير");
        check(forward != null && overlap.current == next && forward.match.activeWordIndex == 2,
                "The next distinctive word advances immediately");
    }

    private static void splitReaderCallbacks() {
        Reader fragment = new Reader(SECOND);
        String ending = "لله رب العالمين";
        VoiceFollowTracker.Candidate atEnd = fragment.hear(1, 0, false, ending);
        check(atEnd != null && !atEnd.primaryEnding && fragment.tracker.awaitsEndingFinal(),
                "An isolated partial locates the last word and retains a pending confirmation");
        VoiceFollowTracker.Candidate committed = fragment.hear(1, 300, true, ending);
        check(committed != null && committed.primaryEnding && !fragment.tracker.awaitsEndingFinal(),
                "An identical committed fragment reveals the next opening once");
        Reader corrected = new Reader(SECOND);
        corrected.hear(1, 0, false, ending);
        VoiceFollowTracker.Candidate shorter = corrected.hear(1, 310, true, "لله رب");
        check((shorter == null || !shorter.primaryEnding) && !corrected.tracker.awaitsEndingFinal(),
                "A provider correction cancels the outstanding ending");

        Reader split = new Reader(SECOND);
        split.hear(1, 0, true, "الحمد");
        split.hear(2, 410, true, "لله");
        split.hear(3, 820, true, "رب");
        VoiceFollowTracker.Candidate last = split.hear(4, 1230, true, "العلمين");
        check(last != null && last.primaryEnding && last.match.activeWordIndex == 3,
                "One committed word per callback can finish a verified sentence");
        Reader burst = new Reader(SECOND);
        burst.hear(1, 0, false, "الحمد لله");
        VoiceFollowTracker.Candidate joined = burst.hear(1, 1200, false,
                SECOND.arabic + " " + THIRD.arabic + " " + FOURTH.arabic);
        check(joined != null && joined.id.equals(FOURTH.id) && joined.primaryEnding
                && joined.match.activeText(FOURTH.arabic).equals("ٱلدِّينِ"),
                "One burst can account for every intervening word and stop on the correct source");
        Reader omitted = new Reader(SECOND);
        omitted.hear(1, 0, false, "الحمد لله");
        VoiceFollowTracker.Candidate skip = omitted.hear(1, 1200, false, SECOND.arabic + " " + FOURTH.arabic);
        check(skip == null || !skip.primaryEnding, "A missing intervening ayah cannot earn a verified advance");

        Ayah a = new Ayah(97,2,"وما ادراك ما ليلة القدر","fixture",1);
        Ayah b = new Ayah(97,3,"ليلة القدر خير من ألف شهر","fixture",2);
        Reader shared = new Reader(a, Arrays.asList(a,b));
        shared.hear(1, 0, true, a.arabic);
        check(shared.hear(2, 400, true, "ليلة") == null && shared.hear(3, 800, true, "القدر") == null,
                "A repeated opening may straddle two separate endpoints");
        VoiceFollowTracker.Candidate distinct = shared.hear(4, 1200, true, "خير");
        check(distinct != null && distinct.id.equals(b.id) && distinct.match.activeWordIndex == 2,
                "The distinguishing word releases an opening held across endpoints");
        Reader changed = new Reader(a, Arrays.asList(a,b));
        changed.hear(1, 0, true, a.arabic);
        changed.hear(2, 400, false, "ليلة");
        changed.speech.acceptReader(2, List.of("ليلة لا"), true, 650);
        VoiceFollowTracker.Candidate denied = changed.hear(3, 900, false, "القدر");
        check(denied == null || !denied.id.equals(b.id), "An intervening negative invalidates the pending prefix");
    }

    private static void clippedReaderCallbacks() {
        VoiceTranscript speech = new VoiceTranscript();
        String first = "الحق ".repeat(48).trim();
        VoiceTranscript.Update a = speech.acceptReader(1, List.of(first), false, 0);
        VoiceTranscript.Update b = speech.acceptReader(1, List.of(first + " من"), false, 100);
        check(b.primaryTextTruncated && List.of("من").equals(b.appendedSince(a.progress)),
                "A literal addition can cross the display bound");
        String corrected = first.replaceFirst("الحق", "لا") + " من ربك";
        VoiceTranscript.Update c = speech.acceptReader(1, List.of(corrected), false, 200);
        check(c.appendedSince(b.progress) == null, "An edit outside the visible window still breaks continuity");
        VoiceTranscript.Update d = speech.acceptReader(1, List.of(corrected), true, 300);
        VoiceTranscript.Update e = speech.acceptReader(2, List.of("فلا"), false, 600);
        check(List.of("فلا").equals(e.appendedSince(d.progress)), "A committed clipped endpoint continues in order");
        speech.discardPartial(2);
        VoiceTranscript.Update f = speech.acceptReader(3, List.of("تكن"), false, 7000);
        check(f.appendedSince(d.progress) == null, "A silence gap cannot reuse old reader progress");
        speech.reset();
        VoiceTranscript.Update longInput = speech.acceptReader(1, List.of("الحق ".repeat(1800)), false, 8000);
        check(longInput.progress == null, "An input beyond the hard limit cannot prove a hidden prefix");
        check(new VoiceTranscript().accept(1, List.of(first), false, 0).progress == null,
                "Search never retains a reader continuity marker");
    }

    private static void readingSpace() {
        VoiceGlideMotion motion = new VoiceGlideMotion(1);
        double normal = motion.readingAnchor(600, 54, 120);
        check(motion.leadLines() == 2, "Normal reading starts with two lines of lead");
        motion.onTarget(0, false, 1);
        motion.onTarget(240, false, 2);
        check(motion.leadLines() == 3 && motion.readingAnchor(600, 54, 120) < normal,
                "Fast accepted batches reserve more space below the marked word");
        check(motion.readingAnchor(600, 54, 440) + 440 <= 600, "Show the next line above the dock");
        check(motion.revealLine(400, 368, 88) == 24 && motion.revealLine(400, 32, 88) == -24,
                "Rescue a clipped baseline or vowel marks even when the center is still visible");
        check(motion.revealLine(400, 350, 88) == 0 && motion.revealLine(110, 55, 144) == 0,
                "Fully visible and oversized centered lines must not jitter");
        motion.rebaseLine(380, 4200);
        check(motion.leadLines()==3,"Real word speed survives a skipped translation");
        VoiceGlideMotion slow = new VoiceGlideMotion(1);
        slow.onLine(0,100,false);
        slow.rebaseLine(300,2800);
        slow.onLine(1300,2850,false);
        check(slow.leadLines()==2,"Translation height is not evidence of faster recitation");
        slow.onLine(1500,3150,false);
        slow.onTarget(1520,true);
        check(slow.leadLines()==2,"A deliberate reposition clears the previous line velocity");
        for (int height : new int[]{180, 240, 320, 500, 810}) {
            double room = motion.readingRoom(height, 90);
            double center = motion.readingAnchor(height, 90, room);
            check(center >= 45 && center + room < height, "Tall current line and opening fit in the same clear viewport");
        }
        VoiceGlideMotion corrections = new VoiceGlideMotion(1);
        corrections.onTarget(0, false);
        for (int i = 1; i <= 6; i++) corrections.onTarget(i * 140, false, -1);
        check(corrections.leadLines() == 2, "Backward corrections cannot be counted as a burst of reading");
        VoiceGlideMotion rapid = new VoiceGlideMotion(1);
        rapid.onTarget(0, false);
        rapid.onTarget(55, false);
        check(rapid.leadLines() == 2, "A single burst cannot set the speed");
        for (int i = 2; i < 9; i++) rapid.onTarget(i * 55, false);
        check(rapid.leadLines() == 3, "Rapid partials accumulate over a measured interval");
        rapid.onTarget(4200, false);
        check(rapid.leadLines() == 2, "A pause releases the extra line");
        rapid.clearPace();
        for (int i = 0; i < 8; i++) rapid.onTarget(100, false);
        check(rapid.leadLines() == 2, "Buffered callbacks with no clock progress have no speed");
        for (int height : new int[]{1, 80, 160, 320, 600, 950}) {
            double anchor = motion.readingAnchor(height, 72, 1800);
            check(anchor >= Math.min(height / 2.,36) && anchor <= height / 2.,
                    "A long translation never pushes the current line above the viewport");
        }
        motion.clearPace();
        check(motion.readingAnchor(600, 54, 120) == normal, "A manual interruption clears the pace estimate");
    }

    private static void longNoisyPrimary() {
        Ayah a = new Ayah(107,3,"ولا يحض على طعام المسكين","fixture",0);
        Ayah b = new Ayah(107,4,"فويل للمصلين","fixture",1);
        Ayah c = new Ayah(107,5,"الذين هم عن صلاتهم ساهون","fixture",2);
        Reader reader = new Reader(a,Arrays.asList(a,b,c));
        reader.hear(1,0,false,a.arabic);
        String line = "الذين هم عن خلاتهم ساهون";
        VoiceFollowTracker.Candidate result = reader.hear(1,1100,false,a.arabic+" فويل للمخلين "+line);
        check(result != null && reader.current == c && result.match.exact == 4
                && result.match.activeText(c.arabic).equals("ساهون"),
                "A noisy retained phrase can reacquire a whole distinctive local ayah");
        Reader guarded = new Reader(a,Arrays.asList(a,b,c));
        guarded.hear(1,0,false,a.arabic);
        check(guarded.hear(1,1100,false,a.arabic+" فويل لا "+line)==null,
                "Do not strip a negative before a possible new ayah");
        Ayah repeat = new Ayah(107,6,c.arabic,"duplicate fixture",3);
        Reader ambiguous = new Reader(a,Arrays.asList(a,b,c,repeat));
        ambiguous.hear(1,0,false,a.arabic);
        check(ambiguous.hear(1,1100,false,a.arabic+" فويل للمخلين "+line)==null,
                "A repeated close match remains unresolved");
    }

    private static void droppedBoundary() {
        for (boolean intrusion : new boolean[]{false,true}) {
            Reader reader = new Reader(OPENING);
            reader.hear(1,0,true,"بسم الله الرحمن");
            VoiceFollowTracker.Candidate step = reader.hear(2,400,false,
                    (intrusion ? "ضجيج " : "")+"الحمد لله رب","الله الرحمن الرحيم");
            check(step != null && reader.current == SECOND && step.match.activeWordIndex == 2,
                    "The new primary opening survives a missing prior word and a stale provider alternative");
            check(step.match.matched == 3 && step.match.queryTokens == (intrusion ? 4 : 3),
                    "An intrusion never counts as read");
        }
        Ayah a = new Ayah(59,22,"هو الله الذي لا اله الا هو عالم الغيب والشهادة هو الرحمن الرحيم","fixture",0);
        Ayah b = new Ayah(59,23,"هو الله الذي لا اله الا هو الملك القدوس السلام المؤمن","excerpt",1);
        Reader repeated = new Reader(a,Arrays.asList(a,b));
        repeated.hear(1,0,true,"هو عالم الغيب والشهادة هو الرحمن");
        check(repeated.hear(2,400,false,"هو الله الذي") == null && repeated.current == a,
                "An ambiguous restart at a shared opening cannot rewind the reader");
        check(repeated.hear(2,950,false,"هو الله الذي لا اله الا هو الملك") != null && repeated.current == b,
                "The first distinguishing word releases a held position");
    }

    private static void spokenOpeningLetters() {
        Ayah opening=new Ayah(2,1,OPENING.arabic+" الٓمٓ","fixture",7);
        Ayah following=new Ayah(2,2,"ذلك الكتاب لا ريب فيه","fixture",8);
        List<Ayah> page=Arrays.asList(opening,following);
        for(String spoken:Arrays.asList("ألف لام ميم","ألف لاميم","بسم الله الرحمن الرحيم ألف لام ميم")){
            Reader reader=new Reader(opening,page);
            VoiceFollowTracker.Candidate hit=reader.hear(1,100,true,spoken);
            check(hit!=null&&hit.id.equals(opening.id)&&hit.match.activeText(opening.arabic).equals("الٓمٓ")
                    &&hit.match.exact==0,"Spoken letters retain their actual source token");
            check(reader.hear(2,450,false,"ذلك الكتاب لا ريب")!=null&&reader.current==following,
                    "A following ayah needs no second recognition request");
        }
        for(String unsafe:Arrays.asList("ألف لا ميم","ألف لام","ألف لام ميم صاد","ألف لام ميم لا")){
            Reader reader=new Reader(opening,page);
            check(reader.hear(1,100,false,unsafe)==null,"Opening letters require all names "+unsafe);
        }
        check(new Reader(following,page).hear(1,100,true,"ألف لام ميم")==null,
                "Letter names alone cannot move the reader to another ayah");
        check(OpeningLetters.heardAt(new Ayah(94,1,OPENING.arabic+" أَلَمْ نَشْرَحْ","fixture",0),"الف لام ميم")==-1,
                "Never match an interrogative hamza as a letter name");
    }

    private static void shortBoundary() {
        Ayah a = first(1,"وإذ أخذنا ميثاق بني إسرائيل");
        Ayah b = first(2,"وإذ أخذنا ميثاقكم من بعد");
        for (boolean committed : new boolean[]{true,false}) {
            String start = "وإذ أخذنا ميثاق بني";
            Reader reader = new Reader(a,Arrays.asList(a,b));
            reader.hear(1,0,committed,start);
            String prefix = committed ? "" : start + " ";
            check(reader.hear(committed?2:1, 220, false, prefix+"وإذ أخذنا") == null && reader.current == a,
                    "A lost ending and a shared opening cannot rewind the reader");
            VoiceFollowTracker.Candidate next = reader.hear(committed?2:1, 340, false, prefix+"وإذ أخذنا ميثاقكم");
            check(next != null && reader.current == b && next.match.activeWordIndex==2,
                    "A distinctive third word releases a held opening");
        }
        for (String heard : Arrays.asList("الحمدلله رب", "الحمد للهرب")) {
            Reader reader = new Reader(OPENING);
            reader.hear(1,0,true,OPENING.arabic);
            VoiceFollowTracker.Candidate accepted = reader.hear(2,200,false,heard);
            check(accepted != null && reader.current == SECOND && accepted.match.activeWordIndex == 2
                    && accepted.match.exact == 1 && accepted.match.activeText(SECOND.arabic).equals("رَبِّ"),
                    "An intact word anchors a neighboring join, retain printed offsets");
            Reader tie = new Reader(OPENING,Arrays.asList(OPENING, SECOND, first(3,"الحمد لله رب الناس")));
            tie.hear(1,0,true,OPENING.arabic);
            check(tie.hear(2,200,false,heard) == null, "A shared joined phrase waits for distinguishing speech");
        }
        Reader guarded = new Reader(OPENING, Arrays.asList(OPENING, first(2,"لا تتبعوا خطوات الشيطان")));
        guarded.hear(1,0,true,OPENING.arabic);
        check(guarded.hear(2,310,false,"تتبعوا خطوات")==null, "Cannot skip a negative at the opening");
        Reader late = new Reader(OPENING);
        late.hear(1,0,true,OPENING.arabic);
        check(late.hear(2,300,false,"لله رب") == null, "A missing opening requires a distinctive phrase");
    }

    private static void repeatedEnding() {
        Reader reader = new Reader(OPENING);
        reader.hear(1, 0, true, OPENING.arabic);
        VoiceFollowTracker.Candidate next = reader.hear(2, 180, false, "الحمد لله", "الله الرحمن الرحيم");
        check(next != null && reader.current == SECOND && next.match.activeWordIndex == 1
                && next.match.exact == 2, "A stale prior ending cannot delay two unique new words");
        check(reader.hear(2, 270, false, "الحمد لله رب").match.activeWordIndex == 2,
                "The third word extends the new reading");
        Ayah repeated = first(3, "الحمد لله الذي");
        Reader tie = new Reader(OPENING, Arrays.asList(OPENING, SECOND, repeated));
        tie.hear(1, 0, true, OPENING.arabic);
        check(tie.hear(2, 180, false, "الحمد لله", "الله الرحمن الرحيم") == null,
                "A shared opening waits for more primary text");
        check(tie.hear(2, 270, false, "الحمد لله رب", "الله الرحمن الرحيم") != null
                && tie.current == SECOND, "Distinctive word releases the held opening");
        Ayah guarded = first(1, "كلمة طويلة هنا لا");
        Reader qualifier = new Reader(guarded, Arrays.asList(guarded, SECOND));
        qualifier.hear(1, 0, true, "كلمة طويلة هنا");
        check(qualifier.hear(2, 180, false, "الحمد لله رب", "طويلة هنا لا") == null,
                "A missing qualifier cannot be dismissed as a stale ending");
    }

    private static void longVowelSpelling() {
        check(Arabic.expandedAlif("عَلَىٰ إِلَىٰ هَدَىٰكُمْ هُدَىٰهُمْ مَوْلَىٰنَا").equals(
                Arabic.tolerant("على إلى هداكم هداهم مولانا")), "A long vowel cannot be counted twice");
        check(Arabic.expandedAlif("ٱلصَّلَوٰةَ وَٱلزَّكَوٰةَ ٱلْحَيَوٰةُ صلوة").equals(
                Arabic.tolerant("الصلاة والزكاة الحياة صلوة")), "A marked waw in the feminine ending spells one long vowel");
        check(Arabic.expandedAlif("إِۦلَٰفِهِمْ").equals(Arabic.tolerant("إيلافهم")),
                "Keep the initial long vowel alongside the source alif");
        Ayah start = new Ayah(102, 1, OPENING.arabic + " أَلْهَىٰكُمُ ٱلتَّكَاثُرُ", "fixture", 0);
        Reader reader = new Reader(start, Collections.singletonList(start));
        VoiceFollowTracker.Candidate lock = reader.hear(1, 0, false, "ألهاكم التكاثر");
        check(lock != null && lock.match.activeWordIndex == 5 && lock.match.exact == 1
                        && lock.match.activeText(start.arabic).equals("ٱلتَّكَاثُرُ"),
                "Ordinary spelling may locate a body but never change its printed offset or certify every word");
        Reader denied = new Reader(start, Collections.singletonList(start));
        check(denied.hear(1, 0, false, "لا ألهاكم التكاثر") == null, "Keep a spoken negative intact");
    }

    private static void joinedBoundary() {
        for (boolean continuous : new boolean[]{false, true}) {
            Reader reader = new Reader(OPENING);
            reader.hear(1, 0, !continuous, OPENING.arabic);
            VoiceFollowTracker.Candidate step = continuous
                    ? reader.hear(1, 200, false, OPENING.arabic + " الحمدلله")
                    : reader.hear(2, 200, false, "الحمدلله", "الله الرحمن الرحيم");
            check(step != null && reader.current == SECOND && step.match.activeWordIndex == 1
                    && step.match.exact == 0, "Joined opening uses actual printed bounds without claiming literal words");
            VoiceFollowTracker.Candidate more = reader.hear(continuous ? 1 : 2, 400, false,
                    (continuous ? OPENING.arabic + " " : "") + "الحمد لله رب");
            check(more != null && more.match.activeWordIndex == 2, "A restored space continues the same source");
        }
        for (Ayah competitor : Arrays.asList(first(3, "الحمد لله السلام"), first(3, "شيء الحمدلله غيره"),
                first(3, "شيء الحمد لله غيره"))) {
            Reader tied = new Reader(OPENING, Arrays.asList(OPENING, SECOND, competitor));
            tied.hear(1, 0, true, OPENING.arabic);
            check(tied.hear(2, 210, false, "الحمدلله", "الله الرحمن الرحيم") == null,
                    "A competing word or joined pair holds the marker");
        }
        for (String fragment : Arrays.asList("الحمدلل", "الحمدبله", "الحمدالله", "الحمدللهربب")) {
            Reader reader = new Reader(OPENING);
            reader.hear(1, 0, true, OPENING.arabic);
            reader.hear(2, 180, false, fragment);
            check(reader.current == OPENING, "Changed or truncated letters cannot bridge a boundary " + fragment);
        }
        Reader incomplete = new Reader(OPENING);
        incomplete.hear(1, 0, true, "بسم الله الرحمن");
        incomplete.hear(2, 200, false, "الحمدلله");
        check(incomplete.current == OPENING, "Joined first words cannot excuse an omitted ending");
    }

    private static void rapidCardMotion() {
        for (int hz : new int[]{30,60,120}) {
            VoiceGlideMotion motion = new VoiceGlideMotion(1);
            int target = 0, y = 0, lag = 0, biggest = 0;
            for (int frame = 0; frame < hz*10; frame++) {
                long now = frame*1000L/hz;
                if (frame % (hz/2) == 0) {
                    if (frame > 0) target += frame % (hz*2) == 0 ? 120 : 205;
                    motion.onTarget(now,false,1);
                    motion.onLine(now,target,false);
                }
                int step = motion.step(target-y,1./hz);
                biggest = Math.max(biggest,step);
                y += step;
                lag = Math.max(lag,target-y);
            }
            check(lag < 250 && biggest <= 600/hz && y <= target,
                    "Glide stays within one card plus margin at "+hz+" Hz, lag "+lag+", step "+biggest);
            for (int frame = 0; frame < 3*hz; frame++) y += motion.step(target-y,1./hz);
            check(motion.isSettled(target-y) && y <= target && motion.step(target-y,1./hz)==0,"A pause must settle without prediction");
        }
    }

    private static void sharedOpenings() {
        Ayah earlier = new Ayah(2,11,"وإذا قيل لهم لا تفسدوا في الأرض","excerpt",17);
        Ayah middle = new Ayah(2,12,"ألا إنهم هم المفسدون ولكن لا يشعرون","fixture",18);
        Ayah later = new Ayah(2,13,"وإذا قيل لهم ءامنوا كما ءامن الناس","excerpt",19);
        Reader reader = new Reader(middle, Arrays.asList(earlier, middle, later));
        reader.hear(1, 100, false, "الا انهم هم");
        String shared = "الا انهم هم واذا قيل لهم";
        check(reader.hear(1, 500, false, shared) == null && reader.anchored && reader.current == middle,
                "A mid-ayah interruption could be either surrounding opening");
        check(reader.hear(1, 800, false, shared + " لا تفسدوا") != null && reader.current == earlier,
                "The distinguishing words locate the earlier opening without another endpoint");
        Ayah complete = new Ayah(26,87,"ولا تخزني يوم يبعثون","fixture",3018);
        Ayah next = new Ayah(26,88,"يوم لا ينفع مال ولا بنون","fixture",3019);
        Reader forward = new Reader(complete, Arrays.asList(complete, next));
        forward.hear(1, 0, true, complete.arabic);
        check(forward.hear(2, 500, false, "يوم") == null && forward.anchored,
                "The first word of 26:88 cannot rewind into the middle of 26:87");
        check(forward.hear(2, 800, false, "يوم لا ينفع") != null && forward.current == next,
                "Distinctive words advance without retaining the old qualifier");
    }

    private static void uninterruptedRepeats() {
        Reader reciting = new Reader(SECOND);
        String text = "الحمد لله رب العالمين";
        reciting.hear(1, 100, false, text);
        text += " الرحمن الرحيم";
        check(reciting.hear(1, 400, false, text) != null && reciting.current == THIRD,
                "Ordinary spelling passes the printed small alif without changing the source");
        check(reciting.hear(1, 650, false, text + " الحمد") == null && reciting.anchored,
                "A single word of a repeat waits locally without pulling the marker back");
        text += " الحمد لله";
        VoiceFollowTracker.Candidate back = reciting.hear(1, 900, false, text);
        check(back != null && back.isReposition() && reciting.current == SECOND && back.match.activeWordIndex == 1,
                "One ongoing primary can cross two ayahs and reverse on a two-word opening");
        text += " رب العالمين";
        check(reciting.hear(1, 1300, false, text).match.activeWordIndex == 3, "The repeated ayah continues in place");
        text += " الرحمن الرحيم";
        check(reciting.hear(1, 1600, false, text) != null && reciting.current == THIRD, "Same-utterance forward recovery");
        VoiceFollowTracker.Candidate partial = reciting.hear(1, 2100, false, text + " مالك يوم");
        check(partial != null && reciting.current == FOURTH && partial.match.exact == 1
                && partial.match.activeText(FOURTH.arabic).equals("يَوْمِ"), "Source-attested alif is a local spelling aid");
        check(reciting.hear(1, 2450, false, text + " مالك يوم الرحمن الرحيم") != null && reciting.current == THIRD,
                "Mid-ayah return without an endpoint or silence");

        for (String correction : Arrays.asList("لا", "فما", "صوت")) {
            Reader changed = new Reader(FIFTH);
            changed.hear(1, 0, false, "اياك نعبد");
            VoiceFollowTracker.Candidate result = changed.hear(1, 400, false, "اياك " + correction + " ملك يوم الدين");
            check(result == null || !result.isReposition(), "A changed prefix cannot authorize a reversal");
        }
        Reader mid = new Reader(FIFTH);
        mid.hear(1, 100, false, "اياك نعبد واياك");
        check(mid.hear(1, 500, false, "اياك نعبد واياك ملك يوم الدين") != null && mid.current == FOURTH,
                "A verified partial source need not be read to its end before turning back");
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
        VoiceTranscript.Update ordinary = new VoiceTranscript().accept(1,
                Collections.singletonList("الحمد لله رب العالمين"), false, 0);
        VoiceFollowTracker.Candidate expanded = tracker.locateRecitation(engine, ordinary, FIFTH.id, FIFTH.ordinal);
        check(expanded != null && expanded.id.equals(SECOND.id) && expanded.match.exact == 3
                && expanded.match.activeText(SECOND.arabic).equals("ٱلْعَٰلَمِينَ"),
                "The entire corpus can locate an ordinary spelling while preserving the original word");
        List<Ayah> conflicting = new ArrayList<>(PAGE);
        conflicting.add(first(6, "الحمد لله رب العالمين"));
        check(tracker.locateRecitation(SearchEngine.forRecitation(conflicting), ordinary, FIFTH.id, FIFTH.ordinal) == null,
                "A literal and a small-alif occurrence compete, even across distant sources");
        VoiceTranscript.Update longThree = new VoiceTranscript().accept(1,
                Collections.singletonList("اياك نعبد واياك"), false, 0);
        check(tracker.locateRecitation(engine, longThree, OPENING.id, 0) == null,
                "Three short words remain insufficient for a one-update global jump");
        Ayah sixth = first(6,"ٱهْدِنَا ٱلصِّرَٰطَ ٱلْمُسْتَقِيمَ");
        VoiceTranscript.Update three = new VoiceTranscript().accept(1,Collections.singletonList(sixth.arabic),false,0);
        check(tracker.locateRecitation(SearchEngine.forRecitation(Collections.singletonList(sixth)),three,OPENING.id,0)!=null,
                "Three sufficiently long, unique literal words can identify a distant ayah");
    }

    private static void alternateRetrieval() {
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        Map<String,VoiceFollowTracker.Candidate> sources = new LinkedHashMap<>();
        VoiceFollowTracker.Retrieval pass = tracker.new Retrieval(Arrays.asList("الحمد لله", SECOND.arabic, THIRD.arabic));
        pass.consider(sources, SECOND.id, SECOND.ordinal, SECOND.arabic);
        VoiceFollowTracker.Candidate best = sources.get(SECOND.id);
        check(best != null && best.match.exact == 4, "All provider alternatives compete for the same source");
        pass.consider(sources, SECOND.id, SECOND.ordinal, SECOND.arabic);
        pass.consider(sources, "H:book:1", -1, SECOND.arabic);
        check(sources.size() == 2 && sources.get(SECOND.id) == best, "Deduplicate by source identity only");
    }

    private static void crossBoundaryLocation() {
        String phrase = "الحمد لله رب العالمين الرحمن الرحيم";
        VoiceTranscript.Update recited = new VoiceTranscript().accept(1, Collections.singletonList(phrase), false, 0);
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        SearchEngine index = SearchEngine.forRecitation(PAGE);
        VoiceFollowTracker.Candidate location = tracker.locateRecitation(index, recited, FIFTH.id, FIFTH.ordinal);
        check(location != null && location.id.equals(THIRD.id) && location.match.exact == 2
                && location.match.activeText(THIRD.arabic).equals("ٱلرَّحِيمِ"), "One partial across 1:2–3 ends in the original 1:3");
        check(tracker.update(Collections.singletonList(location),recited,VoiceFollowTracker.evidenceKey(recited.hypotheses),
                FIFTH.id,FIFTH.ordinal,0) == location, "A full cross-boundary witness needs no second endpoint");
        tracker.reset();
        Map<String,VoiceFollowTracker.Candidate> local = new LinkedHashMap<>();
        check(!tracker.addLocalCandidates(local, Collections.singletonList(OPENING), recited.hypotheses,
                recited, OPENING.id, OPENING.ordinal) && local.containsKey(OPENING.id),
                "An embedded ending cannot short-circuit a distant primary");
        local.put(location.id, location);
        check(tracker.update(new ArrayList<>(local.values()), recited, VoiceFollowTracker.evidenceKey(recited.hypotheses),
                OPENING.id, OPENING.ordinal, 0) == location, "The entire pair outranks its repeated ending");
        tracker.reset();
        String three = phrase + " مالك يوم الدين";
        VoiceTranscript.Update many = new VoiceTranscript().accept(1, Collections.singletonList(three), false, 0);
        VoiceFollowTracker.Candidate third = tracker.locateRecitation(index, many, OPENING.id, 0);
        check(third != null && third.id.equals(FOURTH.id) && third.match.matched == 3
                && third.match.exact == 2 && third.match.activeText(FOURTH.arabic).equals("ٱلدِّينِ"),
                "A three-ayah partial accounts for small alif separately in 1:2 and 1:4");
        check(index.uniqueRecitation(TextMatch.tokens(three + " " + FIFTH.arabic)) == FIFTH,
                "The rarest word can be on the far side of multiple boundaries");
        check(index.uniqueRecitation(TextMatch.tokens("الحمد لله رب العالمين مالك يوم الدين")) == null,
                "An omitted middle ayah cannot supply a continuous witness");
        check(index.uniqueRecitation(TextMatch.tokens(phrase + " لا مالك يوم الدين")) == null,
                "Never skip a spoken negative at an internal boundary");
        check(tracker.locateRecitation(index, new VoiceTranscript().accept(1, Collections.singletonList(
                phrase + " مالك يوم"),false,0), OPENING.id, 0) == null,
                "One repaired and one exact word are insufficient at the end");
        List<Ayah> across = new ArrayList<>(PAGE);
        across.add(first(6, three));
        check(SearchEngine.forRecitation(across).uniqueRecitation(TextMatch.tokens(three)) == null,
                "An identical single-ayah occurrence vetoes a multi-ayah jump");
        check(tracker.locateRecitation(index, new VoiceTranscript().accept(1, Arrays.asList(three, FIFTH.arabic),
                false,0), OPENING.id, 0) == null, "A disagreeing provider alternative vetoes a multi-ayah jump");
        check(index.uniqueRecitation(TextMatch.tokens("لا " + phrase)) == null, "Every word including negation must match");
        check(tracker.locateRecitation(index,new VoiceTranscript().accept(1,Collections.singletonList(
                "الحمد لله رب العالمين الرحمن"),true,0),FIFTH.id,FIFTH.ordinal) == null, "One final word cannot move to another ayah");
        check(tracker.locateRecitation(index,new VoiceTranscript().accept(1,Arrays.asList(phrase,FIFTH.arabic),true,0),
                FIFTH.id,FIFTH.ordinal) == null, "A competing provider location vetoes a jump");
        List<Ayah> tied = new ArrayList<>(PAGE);tied.add(first(6,phrase));
        check(SearchEngine.forRecitation(tied).uniqueRecitation(TextMatch.tokens(phrase)) == null,
                "An in-ayah copy competes with an adjacent pair");
        for (Ayah other : Arrays.asList(first(4,THIRD.arabic),new Ayah(2,1,THIRD.arabic,"fixture",2),
                new Ayah(1,3,THIRD.arabic,"fixture",42))) {
            check(SearchEngine.forRecitation(Arrays.asList(SECOND,other)).uniqueRecitation(TextMatch.tokens(phrase)) == null,
                    "Coordinate, Surah and ordinal gaps cannot join arbitrary sources");
        }
    }

    private static void softVoiceFrames() {
        Random faintNoise = new Random(1292);
        for (int pitch : new int[]{105, 175, 235, 340}) {
            short[] weak = new short[VoiceGain.FRAME_SAMPLES];
            for (int i = 0; i < weak.length; i++) {
                double angle = i * 2 * Math.PI * pitch / VoiceGain.SAMPLE_RATE;
                weak[i] = (short)Math.round(8 * Math.sin(angle) + 2 * Math.sin(2 * angle) + faintNoise.nextGaussian());
            }
            double input = rms(weak);
            new VoiceGain().process(weak);
            check(rms(weak) > 2 * input, "A faint voiced start needed another frame at " + pitch);
        }
        VoiceGain background = new VoiceGain();
        short[] hiss = new short[VoiceGain.FRAME_SAMPLES];
        for (int n = 0; n < 60; n++) {
            for (int i = 0; i < hiss.length; i++) hiss[i] = (short)Math.round(5 * faintNoise.nextGaussian());
            background.process(hiss);
            check(rms(hiss) < 7, "Weak steady background sounded like a voiced syllable");
        }
        for (int frequency : new int[]{50, 60, 95, 180, 325, 425}) {
            for (int phase = 0; phase < 8; phase++) {
                short[] wave = new short[VoiceGain.FRAME_SAMPLES];
                for (int i = 0; i < wave.length; i++)
                    wave[i] = (short)Math.round(38 * Math.sin(2 * Math.PI * frequency * i / VoiceGain.SAMPLE_RATE
                            + phase * Math.PI / 4));
                new VoiceGain().process(wave);
                check(frequency < 90 ? rms(wave) < 25 : rms(wave) > 150,
                        "Low hum and voiced onsets should receive different gain at " + frequency + " Hz");
            }
        }
        VoiceGain onset = new VoiceGain();
        short[] syllable = new short[VoiceGain.FRAME_SAMPLES];
        for (int frameNumber = 0; frameNumber < 200; frameNumber++) {
            for (int i = 0; i < syllable.length; i++) {
                double time = (frameNumber * syllable.length + i) * (2 * Math.PI * 175 / VoiceGain.SAMPLE_RATE);
                syllable[i] = (short)Math.round(28 * Math.sin(time) + 9 * Math.sin(3 * time));
            }
            onset.process(syllable);
            if (frameNumber == 0 || frameNumber == 199)
                check(rms(syllable) > 140, "A soft vowel needs gain from the first frame through sustained speech");
        }
        Random noise = new Random(492);
        for (int n = 0; n < 80; n++) {
            for (int i = 0; i < syllable.length; i++) syllable[i] = (short)Math.round(60 * noise.nextGaussian());
            onset.process(syllable);
        }
        check(rms(syllable) < 80 && rms(syllable) > 30, "Steady hiss should settle near its input level without gating");
        for (int i = 0; i < syllable.length; i++) syllable[i] = (short)Math.round(42 * Math.sin(i * Math.PI / 40));
        onset.process(syllable);
        check(rms(syllable) > 180, "A new short syllable below the previous noise estimate needs immediate gain");
        Arrays.fill(syllable, (short)0);
        syllable[0] = Short.MIN_VALUE;
        syllable[1] = Short.MAX_VALUE;
        onset.process(syllable);
        boolean safe = true;
        for (short sample : syllable) safe &= Math.abs((int)sample) <= 30000;
        check(syllable[0] < 0 && syllable[1] > 0 && safe,
                "The first peak after maximum gain must not wrap or clip");
        for (int n = 0; n < 10; n++) {
            Arrays.fill(syllable, (short)0);
            onset.process(syllable);
        }
        check(rms(syllable) == 0, "The filter must settle back to digital silence");
        VoiceGain filter = new VoiceGain();
        short[] frame = new short[VoiceGain.FRAME_SAMPLES];
        filter.process(frame);
        check(Arrays.equals(frame,new short[frame.length]),"Silence stays silent");
        for (int i=0;i<frame.length;i++) frame[i]=(short)(i%2==0?7:-7);
        filter.process(frame);
        int noisePeak = 0;
        for (short value : frame) noisePeak = Math.max(noisePeak, Math.abs(value));
        check(noisePeak <= 8, "Very low background must not be boosted");
        for (int n=0;n<30;n++) {
            for(int i=0;i<frame.length;i++) frame[i]=(short)(110*Math.sin(i*Math.PI/40)+45*Math.sin(i*Math.PI/10));
            filter.process(frame);
        }
        long energy=0;
        for(short value:frame) energy+=(long)value*value;
        check(Math.sqrt((double)energy/frame.length)>400,"Quiet, uneven voice-band signal receives gain");
        for(int i=0;i<frame.length;i++) frame[i]=(short)(i%2==0?Short.MIN_VALUE:Short.MAX_VALUE);
        filter.process(frame);
        boolean peaksSafe = true;
        for(int i=0;i<frame.length;i++) peaksSafe &= Math.abs((int)frame[i])<=30000 && (i%2==0)==(frame[i]<0);
        check(peaksSafe, "Sudden peaks retain sign and never wrap");
        for(int n=0;n<10;n++){Arrays.fill(frame,(short)500);filter.process(frame);}
        check(frame[frame.length-1]==0,"DC offset is removed");
    }

    private static double rms(short[] frame) {
        long energy = 0;
        for (short sample : frame) energy += (long)sample * sample;
        return Math.sqrt((double)energy / frame.length);
    }

    private static void rapidSpeech() {
        VoiceTranscript speech = new VoiceTranscript();
        speech.acceptReader(1, Arrays.asList("الحمد لله", "نص مختلف"), true, 0);
        VoiceTranscript.Update next = speech.acceptReader(2, Arrays.asList("رب", "كبر"), false, 60);
        check(next.primaryContextHypotheses.equals(Arrays.asList("الحمد لله رب", "الحمد لله كبر"))
                && next.searchHypotheses.equals(next.primaryContextHypotheses),
                "Reader publication carries no previous secondary into a new utterance");
        speech.reset();
        check(speech.accept(3, Collections.singletonList("رب"), false, 80).displayText.equals("رب"),
                "A new search cannot inherit reader context");

        String start = "الحمد لله رب العالمين";
        Reader reciter = new Reader(SECOND);
        reciter.hear(1,0,false,start);
        String resumed = start+" ضجيج اياك نعبد واياك";
        VoiceFollowTracker.Candidate recovered = reciter.hear(1,60,false,resumed);
        check(recovered!=null && reciter.anchored && reciter.current==FIFTH && recovered.match.activeWordIndex==2,
                "A local skip plus provider intrusion recovers on the first distinctive three-word run");
        check(reciter.hear(1,120,false,resumed+" نستعين").match.activeWordIndex==3,
                "The next word follows the recovered source");
        for(String negative:Arrays.asList("لا","ما","ولم")){
            Reader guarded = new Reader(SECOND);
            guarded.hear(1,0,false,start);
            check(guarded.hear(1,60,false,start+" "+negative+" اياك نعبد واياك")==null,
                    "A dropped qualifier cannot authorize recovery");
        }
        Reader ambiguous=new Reader(SECOND,Arrays.asList(SECOND,THIRD,FOURTH,FIFTH,first(6,FIFTH.arabic)));
        ambiguous.hear(1,0,false,start);
        check(ambiguous.hear(1,60,false,resumed)==null,"Two matching runs cannot certify a recovery");
        Ayah repeated=first(5,FIFTH.arabic+" "+FIFTH.arabic);
        Reader duplicate=new Reader(SECOND,Arrays.asList(SECOND,THIRD,FOURTH,repeated));
        duplicate.hear(1,0,false,start);
        check(duplicate.hear(1,60,false,resumed)==null,"A duplicate run in one ayah is equally ambiguous");
        Ayah six=first(6,"اهدنا الصراط المستقيم");
        String opening=FIFTH.arabic+" إهدن الصراط";
        Reader soft=new Reader(FIFTH,Arrays.asList(FIFTH,six));
        soft.hear(1,0,false,FIFTH.arabic);
        VoiceFollowTracker.Candidate nextLine=soft.hear(1,60,false,opening);
        check(nextLine!=null && soft.current==six && nextLine.match.exact==1
                && nextLine.match.activeWordIndex==1,"A clipped first word can resume at the next distinctive word");
        Reader uncertain=new Reader(FIFTH,Arrays.asList(FIFTH,six,first(7,six.arabic)));
        uncertain.hear(1,0,false,FIFTH.arabic);
        check(uncertain.hear(1,60,false,opening)==null,"A second plausible opening suppresses fuzzy advancement");
        Reader unsupported=new Reader(FIFTH,Arrays.asList(FIFTH,six));
        check(unsupported.hear(1,60,false,"إهدن الصراط")==null,"An isolated clipped pair cannot switch ayahs");
        Reader missed = new Reader(SECOND);
        missed.hear(1,0,false,"الحمد لله رب العامين");
        check(missed.hear(1,60,false,"الحمد لله رب العامين الرحمن الرحيم")!=null && missed.current==THIRD,
                "Recover after an STT substitution without an endpoint");
        check(missed.hear(1,120,false,"الحمد لله رب العامين الرحمن الرحيم يوم الدين")!=null && missed.current==FOURTH,
                "Recover the next ayah after a skipped first word");
    }

    /** Host diagnostic, excluding audio decoding, provider delay and rendering. */
    private static void benchmark() {
        String[] words="الحمد لله رب العالمين الرحمن الرحيم مالك يوم الدين اياك نعبد واياك نستعين".split(" ");
        long[] times=new long[100*words.length];
        int measured=0;
        for(int run=-20;run<100;run++){
            Reader reader=new Reader(OPENING);
            String phrase="";
            for(int i=0;i<words.length;i++){
                phrase=(phrase+" "+words[i]).trim();
                long before=System.nanoTime();
                reader.hear(1,60L*i,false,phrase);
                long duration=System.nanoTime()-before;
                if(run>=0)times[measured++]=duration;
            }
            check(reader.current==FIFTH,"Uninterrupted partial replay");
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"Host callbacks %d, median %.3f ms, p95 %.3f ms, p99 %.3f ms%n",
                measured,times[measured/2]/1e6,times[measured*95/100]/1e6,times[measured*99/100]/1e6);
    }

    private static void dispatchAndPace() {
        VoiceTranscript speech = new VoiceTranscript();
        VoiceDispatchQueue queue = new VoiceDispatchQueue();
        queue.offer(speech.accept(1, Collections.singletonList("الحمد لله"), false, 0), 0, true);
        check(queue.nextDelayMs(0) == 0, "An idle reader has no debounce");
        VoiceDispatchQueue.Ticket first = queue.poll(0);
        check(first != null && queue.complete(first.id), "First reader partial dispatches at arrival");
        for (int ms = 50; ms <= 150; ms += 10)
            queue.offer(speech.accept(1, Collections.singletonList("الحمد لله " + ms), false, ms), ms, true);
        check(queue.nextDelayMs(150) == 0 && queue.poll(150).update.displayText.endsWith("150"), "Sustained changes cannot starve a reader update");
        int slow = move(1400, 60), fast = move(180, 60), fast120 = move(180, 120);
        check(fast > slow + 20 && fast < 180, "Fast speech catches up faster, without overshoot");
        check(Math.abs(fast - fast120) <= 3, "Cadence stays stable on a 120Hz screen");
        check(move(900,60,3)==move(300,60,1), "Batched updates follow the same word rate");
        check(move(900,60,3)>move(900,60,1), "A three-word batch is faster than a single slow word");
        check(move(5000,60,6)==move(5000,60,1), "An old batch cannot accelerate the reader after silence");
    }
    private static int move(int spacing, int hz) {
        return move(spacing, hz, 1);
    }
    private static int move(int spacing, int hz, int words) {
        VoiceGlideMotion motion = new VoiceGlideMotion(1);
        for (int i = 0; i < 4; i++) motion.onTarget((long) i * spacing, false, words);
        int y = 0;
        for (int i = 0; i < hz / 3; i++) y += motion.step(180 - y, 1. / hz);
        return y;
    }
    public static void main(String[] args) {
        System.out.println("Live reader checks passed: " + run());
        if (Arrays.asList(args).contains("--benchmark")) benchmark();
    }
}
