package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Deliberately noisy query strings. Only the fully marked fixtures are displayed sources. */
public final class ArabicPassageChecks {
    private static int checks;
    private static final String PATH = "ٱهْدِنَا ٱلصِّرَٰطَ ٱلْمُسْتَقِيمَ";
    private static final String ONE = "قُلْ هُوَ ٱللَّهُ أَحَدٌ";
    private static final String PRAISE = "ٱلْحَمْدُ لِلَّهِ رَبِّ ٱلْعَٰلَمِينَ";
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static Ayah ayah(int number, String source) {
        return new Ayah(1, number, source, References.sha256(source), number - 1);
    }
    private static ArabicPassage plan(String query) {
        return ArabicPassage.plan(TextMatch.tokens(query));
    }

    private static void search() {
        Ayah path = ayah(6, PATH), praise = ayah(2, PRAISE);
        Ayah one = new Ayah(112, 1, ONE, References.sha256(ONE), 6221);
        SearchEngine engine = new SearchEngine(Arrays.asList(
                new SearchEngine.Document(path, ""), new SearchEngine.Document(one, ""),
                new SearchEngine.Document(praise, ""),
                new SearchEngine.Document(ayah(7, "اهدنا فاصل الصرط المستقيم"), "")));
        for (String[] test : new String[][]{
                {"المستقيم اهدناالصراط", path.id}, {"اهدناالصراطالمستقيم", path.id},
                {"اه دناالصرا طالمستقيم", path.id}, {"الحمدللهربالعالمين", praise.id},
                {"احد قلهو الله", one.id}, {"كل هو الله اهد", one.id}}) {
            SearchEngine.Response response = engine.search(test[0], 10);
            check(!response.results.isEmpty() && response.results.get(0).ayah.id.equals(test[1]),
                    "Full adjacent Arabic passage lost " + test[0]);
            SearchEngine.Result first = response.results.get(0);
            check(response.query.equals(test[0]) && first.ayah.sha256.equals(References.sha256(first.ayah.arabic)),
                    "Search may change neither the typed query nor the source");
            check(!first.reference && !first.match.phrase && !first.match.verifiedSpacing && !first.meaning
                    && first.strength == SearchEngine.Strength.RELATED && first.evidenceQuery.isEmpty(),
                    "An approximate match cannot prove a literal quotation, reference or highlight");
            check(first.match.matched == first.match.total && first.match.exact == 0
                    && (first.match.spacingRepaired || first.match.pronunciation), "Missing approximation label");
            check(response.results.stream().noneMatch(r -> r.ayah.number == 7 && r.match.spacingRepaired),
                    "An intervening source word must break the repaired passage");
        }
        check(engine.search(ONE, 1).results.get(0).match.phrase, "Literal evidence lost priority");
        SearchEngine light = SearchEngine.forRecitation(Arrays.asList(path, one, praise));
        SearchEngine.Response preview = light.searchArabicPreview("المستقيم اهدناالصراط", 10);
        check(!preview.results.isEmpty() && preview.results.get(0).ayah.id.equals(path.id)
                && preview.trace.containsKey("arabic_preview") && !preview.trace.containsKey("recitation_source_only"),
                "Cold Arabic search lost the full source-based suggestion");
        SearchEngine.Result result = preview.results.get(0);
        check(result.match.spacingRepaired && !result.match.verifiedSpacing && !result.reference
                && result.evidenceQuery.isEmpty(), "An early suggestion must retain approximate evidence");
        SearchEngine withGloss = new SearchEngine(Collections.singletonList(new SearchEngine.Document(path, ONE)));
        check(withGloss.searchArabicPreview(ONE, 10).results.isEmpty()
                && withGloss.searchArabicPreview("1:6", 10).results.isEmpty(), "Preview searched translations or coordinates");
        check(engine.searchRecitation("المستقيم اهدناالصراط", 10).results.stream()
                .noneMatch(r -> r.match.spacingRepaired), "Reordering is not reader movement evidence");
        for (String query : Arrays.asList("لا اهدناالصراط المستقيم", "المستقيم المستقيم اهدناالصراط",
                "المستقيم اهدناالصراطططططططط", "المستقيم اهدناالصراط٦"))
            check(engine.search(query, 10).results.stream().noneMatch(r -> r.match.spacingRepaired),
                    "Unsupported context disappeared from " + query);
    }

    private static void boundaries() {
        List<String> words = TextMatch.tokens("إنما الأعمال بالنيات");
        for (String query : Arrays.asList("انماالاعمالبالنياث", "انماالاعمالبلنيات", "انماالاعمال بالنياة")) {
            TextMatch hit = plan(query).search(words, null, null);
            check(hit != null && hit.accepted && hit.spacingRepaired && !hit.verifiedSpacing && !hit.phrase,
                    "An intact pair should anchor one changed word: " + query);
            check(hit.exact == 0 && hit.matched == 3, "Approximate words became literal");
        }
        for (String query : Arrays.asList("لا انماالاعمال بالنيات", "انماالاعمال بالززات", "انماالاعمال بالنيات شيء"))
            check(plan(query).search(words, null, null) == null, "Partial or unrelated text passed: " + query);
        for (String query : Arrays.asList("كله", "انماالاعمال4", "بحث abc بالنيات", "ا".repeat(97),
                "كلام ".repeat(17), "कुरान की आयत"))
            check(plan(query) == null, "Invalid script or length entered the Arabic passage matcher");
        check(plan("بالنياتانماالاعمال").reordered(TextMatch.tokens("بالنيات انما الاعمال"),
                TextMatch.tokens("انما فاصل الاعمال بالنيات"), null, null) == null, "Reordering crossed a gap");
        check(plan("بالنياتانماانما").reordered(TextMatch.tokens("بالنيات انما انما"), words, null, null) == null,
                "One source word counted twice");
        check(plan("لا يحب الخير").ordered(TextMatch.tokens("لا يحب الخير"), null, null) == null,
                "Exact text must remain in the literal path");
        String query = "الحق ولاتلبسوا بالبطل", original = "ولا تلبسوا الحق بالبطل";
        List<String> split = TextMatch.tokens("الحق ولا تلبسوا بالبطل");
        check(plan(query).reordered(split, TextMatch.tokens(original), null, null) != null,
                "Search must preserve the joined particle and its neighbor as one unit");
        for (String wrong : Arrays.asList("ولا الحق تلبسوا بالبطل", "تلبسوا الحق ولا بالبطل",
                "لا تلبسوا الحق بالبطل", "تلبسوا الحق بالبطل", "ولا تلبسوا الحق فاصل بالبطل"))
            check(plan(query).reordered(split, TextMatch.tokens(wrong), null, null) == null,
                    "A detached, changed or missing negative was accepted: " + wrong);
        check(plan("الحق ولا تلبسوا بالبطل").reordered(split, TextMatch.tokens(original), null, null) == null,
                "Only a joined negative can move as an intact unit");
        check(VoiceFollowTracker.sourceMatch(original, query) == null
                && VoiceFollowTracker.sourceMatch("تلبسوا الحق بالبطل", "ولاتلبسوا الحق بالبطل") == null,
                "A partial reader alignment discarded a joined negative");
        VoiceFollowTracker.Match spoken = VoiceFollowTracker.sourceMatch(original, "ولاتلبسوا الحق بالبطل");
        check(spoken != null && spoken.matched == 4 && spoken.exact == 2, "Ordered negative unit lost its source span");
        Ayah here = ayah(4, "وَلَا تَقْرَبَا هَٰذِهِ ٱلشَّجَرَةَ"), next = ayah(5, "عَنْ هَٰذِهِ ٱلشَّجَرَةِ");
        check(local(here, Arrays.asList(here, next), "هذه ولاتقربا الشجرة") == null,
                "A neighbor with a shared suffix won after dropping a possible negative");
        VoiceFollowTracker.Candidate ordered = local(here, Arrays.asList(here, next), "ولاتقربا هذه الشجرة");
        check(ordered != null && ordered.id.equals(here.id) && ordered.match.activeText(here.arabic).equals("ٱلشَّجَرَةَ"),
                "The ordered joined negative must keep the reader at the correct endpoint");
        check(VoiceFollowTracker.sourceMatch("للمؤمنين ولاية الحق", "للمؤمنين ولاية الحق").exact == 3,
                "A literal source word beginning with a possible negative is still a lexical word");
        check(plan("كل هو الله اهد").forReading(TextMatch.tokens(ONE + " " + ONE).toArray(new String[0]), null) == null,
                "Two equal repaired positions are ambiguous");
        boolean cancelled = false;
        try { plan("انماالاعمالبلنيات").search(words, null, () -> { throw new CancellationException(); }); }
        catch (CancellationException expected) { cancelled = true; }
        check(cancelled, "Cancellation must interrupt passage scans");
    }

    private static void probes() {
        List<String> tokens = TextMatch.tokens("ابيتالب قال نحاني");
        Set<String> known = Set.of("ابي", "قال", "لا");
        int[] lookups = {0};
        List<String> phrases = ArabicSoundProbes.phrases(ArabicPassage.plan(tokens), tokens, known::contains, keys -> {
            lookups[0]++;
            check(keys.size() <= 256 && keys.containsAll(Arrays.asList("طالب", "نهاني")), "Invalid vocabulary batch");
            return Set.of("طالب", "نهاني");
        }, null);
        check(lookups[0] == 1 && phrases.equals(Collections.singletonList("ابي طالب قال نهاني")),
                "Recover one split and two attested consonants in a single lookup");
        for (String query : Arrays.asList("لا ابيتالب قال نحاني", "ابيتالب قال نحاني", "ابيتالب قال نحاني9",
                "ابيتالب قال nahani", "قال ".repeat(12))) {
            List<String> suggestions = ArabicSoundProbes.phrases(plan(query), TextMatch.tokens(query), known::contains,
                    keys -> query.startsWith("لا") ? Set.of("طالب", "نهاني") : Set.of("طالب"), null);
            check(suggestions.isEmpty() || query.startsWith("لا") && suggestions.stream().allMatch(s -> s.startsWith("لا ")),
                    "Unattested word, script, length or missing negative: " + query);
        }
        boolean cancelled = false;
        try {
            ArabicSoundProbes.phrases(ArabicPassage.plan(tokens), tokens, known::contains,
                    keys -> { throw new AssertionError("Cancelled probe opened a lookup"); },
                    () -> { throw new CancellationException(); });
        } catch (CancellationException expected) { cancelled = true; }
        check(cancelled, "Sound probes ignored cancellation");
    }

    private static VoiceFollowTracker.Candidate local(Ayah current, List<Ayah> page, String spoken) {
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update update = new VoiceTranscript().accept(1, Collections.singletonList(spoken), false, 100);
        Map<String,VoiceFollowTracker.Candidate> candidates = new LinkedHashMap<>();
        tracker.addLocalCandidates(candidates, page, update.primaryContextHypotheses, update, current.id, current.ordinal);
        return tracker.update(new ArrayList<>(candidates.values()), update,
                VoiceFollowTracker.evidenceKey(update.primaryContextHypotheses), current.id, current.ordinal, 100);
    }

    private static void speech() {
        Ayah path = ayah(6, PATH);
        for (String query : Arrays.asList("اهدنا الصراط المستكيم", "اهدناالصراطالمستقيم", "اهدنا السراط المستقيم")) {
            VoiceFollowTracker.Candidate active = local(path, Collections.singletonList(path), query);
            check(active != null && active.match.activeText(PATH).equals("ٱلْمُسْتَقِيمَ")
                    && active.match.exact < 3 && !active.isReposition(), "Wrong live word: " + query);
        }
        for (String query : Arrays.asList("لا اهدناالصراطالمستقيم", "ما اهدناالصراطالمستقيم",
                "المستقيم اهدناالصراط", "اهدناالصراطالمستقيم كلام", "اهدناالصراط المستقين", "السراط"))
            check(local(path, Collections.singletonList(path), query) == null, "Unsupported position for " + query);
        Ayah far = ayah(2, PRAISE);
        for (String input : Arrays.asList("الحمدلله", "الحمد لل ه", "الحمد للح")) {
            VoiceFollowTracker.Candidate marked = local(far, Collections.singletonList(far), input);
            check(marked != null && marked.match.matched == 2 && marked.match.exact < 2
                    && marked.match.activeText(PRAISE).equals("لِلَّهِ") && !marked.isReposition(),
                    "Short local primary lost an original word " + input);
        }
        Ayah pair = ayah(3, "ٱلرَّحْمَٰنِ ٱلرَّحِيمِ");
        for (String input : Arrays.asList("الرحمنالرحيم", "الرحمانالرحيم", "الرحمن الرهيم")) {
            VoiceFollowTracker.Candidate marked = local(pair, Collections.singletonList(pair), input);
            check(marked != null && marked.match.activeText(pair.arabic).equals("ٱلرَّحِيمِ")
                    && marked.match.exact < 2, "Short ayah with ordinary alif or sound " + input);
            check(local(far, Arrays.asList(far, pair), input) == null, "Pair advanced to an unconfirmed neighbor");
        }
        for (String input : Arrays.asList("الرحمنالرهيم", "الرحمنالرحيم لا", "ما الرحمنالرحيم",
                "الرحمنالرحيم كلام", "الرحيمالرحمن", "الرحمنالرحيم١", "الرحمنالرحيمabc"))
            check(local(pair, Collections.singletonList(pair), input) == null, "Unsupported pair " + input);
        Ayah repeatedPair = ayah(3, pair.arabic + " " + pair.arabic);
        check(local(repeatedPair, Collections.singletonList(repeatedPair), "الرحمنالرحيم") == null,
                "Repeated short words cannot determine the position");
        Ayah ambiguousPair = ayah(3, pair.arabic + " الرحمنالرحيم");
        check(local(ambiguousPair, Collections.singletonList(ambiguousPair), "الرحمنالرحيم") == null,
                "A complete lexical word cannot be forced apart");
        check(local(far, Arrays.asList(far, path), "اهدناالصراطالمستقيم") == null,
                "A merged local exception leaked into global navigation");
        VoiceFollowTracker.Match shortSound = VoiceFollowTracker.sourceMatch(ONE, "كل هو الله اهد");
        check(shortSound != null && shortSound.exact == 2 && shortSound.matched == 4
                && shortSound.activeText(ONE).equals("أَحَدٌ"), "Two literal words must anchor the sound changes");
        VoiceFollowTracker.Match joined = VoiceFollowTracker.sourceMatch(PRAISE, "الحمد لله ربالعالمين");
        check(joined != null && joined.exact == 2 && joined.activeText(PRAISE).equals("ٱلْعَٰلَمِينَ"),
                "A joined endpoint must use original code points");
        String hadith = "مقدمة إِنَّمَا الأَعْمَالُ بِالنِّيَّاتِ خاتمة";
        VoiceTranscript.Update turn = new VoiceTranscript().accept(1, Collections.singletonList("انماالاعمالبالنيات"), false, 100);
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceFollowTracker.Retrieval retrieval = tracker.new Retrieval(turn.primaryContextHypotheses);
        Map<String,VoiceFollowTracker.Candidate> candidates = new LinkedHashMap<>();
        retrieval.consider(candidates, "H:remote", -1, hadith);
        check(candidates.isEmpty(), "A single compound cannot select a remote Hadith");
        check(retrieval.considerCurrentHadith(candidates, "H:open", hadith, turn), "Open Hadith lost merged transcript");
        VoiceFollowTracker.Candidate active = tracker.update(new ArrayList<>(candidates.values()), turn,
                VoiceFollowTracker.evidenceKey(turn.primaryContextHypotheses), "H:open", -1, 100);
        check(active != null && active.match.activeText(hadith).equals("بِالنِّيَّاتِ") && active.match.exact == 0,
                "The exact source word should be painted without claiming literal tokens");
        tracker.reset();
        candidates.clear();
        turn = new VoiceTranscript().accept(1, Collections.singletonList("انماالاعمال"), false, 100);
        retrieval = tracker.new Retrieval(turn.primaryContextHypotheses);
        check(retrieval.considerCurrentHadith(candidates, "H:open", hadith, turn)
                        && candidates.get("H:open").match.activeText(hadith).equals("الأَعْمَالُ"),
                "Two joined words in the open narration should mark their original second word");
        retrieval.consider(candidates, "H:elsewhere", -1, hadith);
        check(!candidates.containsKey("H:elsewhere"), "Two joined words selected a distant narration");

        String opening = "تُسَبِّحُ لَهُ ٱلسَّمَٰوَٰتُ ٱلسَّبْعُ";
        Ayah here = ayah(5, opening + " وَٱلْأَرْضُ");
        for (String spoken : Arrays.asList("تسبحله السموت الصبع", "تصبحله السموت الصبع")) {
            active = local(here, Collections.singletonList(here), spoken);
            check(active != null && active.match.activeText(here.arabic).equals("ٱلسَّبْعُ")
                    && active.match.exact == 1 && !active.isReposition(), "Combined errors lost the local word");
            Ayah previous = ayah(4, PRAISE), neighbor = ayah(5, opening);
            check(local(previous, Arrays.asList(previous, neighbor), spoken) == null,
                    "A merged, accented fragment cannot authorize the next ayah");
            Ayah repeated = ayah(5, opening + " " + opening);
            check(local(repeated, Collections.singletonList(repeated), spoken) == null,
                    "Equally plausible readings must not choose a position");
        }
        for (String spoken : Arrays.asList("تصبحلهالسموتالصبع", "تسبحله السموت الصبع لا", "تسبحله الصبع السموت"))
            check(local(here, Collections.singletonList(here), spoken) == null,
                    "Unanchored, reordered or incomplete combined evidence: " + spoken);
        String saying = "مَنْ سَلِمَ الْمُسْلِمُونَ مِنْ لِسَانِهِ وَيَدِهِ";
        turn = new VoiceTranscript().accept(2, Collections.singletonList("منسلم المسلمون منلصانه"), false, 200);
        tracker.reset();
        candidates.clear();
        retrieval = tracker.new Retrieval(turn.primaryContextHypotheses);
        check(retrieval.considerCurrentHadith(candidates, "H:open", saying, turn)
                && candidates.get("H:open").match.activeText(saying).equals("لِسَانِهِ"),
                "An anchored sound change within joined words must use the original Hadith");
    }

    public static int run() {
        checks = 0;
        search();
        boundaries();
        probes();
        speech();
        return checks;
    }
}
