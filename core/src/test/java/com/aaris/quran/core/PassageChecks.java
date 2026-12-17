package com.aaris.quran.core;

import java.util.*;

/** Synthetic, non-scripture fixtures for ordered retrieval and search-only transcript context. */
final class PassageChecks {
    private static int checks;
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    private static SearchEngine.Document row(int surah, int number, int ordinal, String words) {
        return new SearchEngine.Document(new Ayah(surah, number, words, References.sha256(words), ordinal), "");
    }

    static int run() {
        checks = 0;
        SearchEngine.Document first = row(1, 1, 1, "بداية كلمة زرقاء");
        SearchEngine.Document middle = row(1, 2, 2, "شمس صغيرة");
        SearchEngine.Document last = row(1, 3, 3, "فوق جبل بعيد");
        SearchEngine index = new SearchEngine(Arrays.asList(last, first, middle));
        String phrase = "كلمة زرقاء شمس صغيرة فوق جبل";
        SearchEngine.Response preview=index.searchArabicPreview(phrase,2);
        check(preview.trace.containsKey("direct_passage") && preview.results.size()==2
                && preview.candidates==3 && preview.results.get(0).ayah==first.ayah
                && preview.passage.reference().equals("1:1–3"), "Fast preview respects the limit and keeps the whole reference");
        check(!index.search(phrase,5).trace.containsKey("direct_passage")
                && !index.searchArabicPreview(phrase.replace("زرقاء شمس","زرقاءشمس"),5).trace.containsKey("direct_passage"),
                "Full search and approximate previews must retain other candidates");
        Ayah shortSource=row(1,6,6,"شجرة زرقاء بجوار جبل").ayah;
        check(ArabicPassage.closeWholeAyah(Arabic.tokens("شجرت زرقاء بجوار جبل"),shortSource),
                "A soft onset can borrow context from the rest of the same short verse");
        for(String unrelated:Arrays.asList("شجرة زرقاء بجوار جبل","شجرة بجوار زرقاء جبل",
                "شجرة زرقاء بجوار لا","شجرة زرقاء بجوار ولم","شجرة زرقاء بجوار لمجبل",
                "شجرة زرقاء بجوار xyz","شجرة زرقاء بجوار بحر","شجرة زرقاء بجوار"))
            check(!ArabicPassage.closeWholeAyah(Arabic.tokens(unrelated),shortSource),
                    "No approximate voice priority for "+unrelated);
        for (String input : Arrays.asList(phrase, phrase.replace("شمس", "همس"),
                phrase.replace("شمس ", ""), phrase.replace("شمس", "ورد شمس"))) {
            for (SearchEngine.Response r : Arrays.asList(index.search(input, 5), index.searchArabicPreview(input, 5))) {
                check(r.passage != null && r.passage.first == 1 && r.passage.last == 3, "All source rows are recovered");
                check(r.passage.approximate != input.equals(phrase), "A changed word is disclosed");
                check(r.results.get(0).ayah == first.ayah && r.results.get(1).ayah == middle.ayah
                        && r.results.get(2).ayah == last.ayah, "Independent verse scores cannot reorder a span");
                check(r.results.get(0).match.exact == (phrase.equals(input) ? 6 : input.contains("ورد") ? 6 : 5),
                        "Only verbatim source witnesses count");
                check(r.query.equals(input) && r.fragments == null && r.results.stream().noneMatch(x -> x.reference),
                        "No scripture replacement, manufactured coordinate or competing fragments");
                check(r.results.get(0).evidenceQuery.equals("كلمة زرقاء")
                        && r.results.get(2).evidenceQuery.equals("فوق جبل"), "Boundary evidence excludes neighboring words");
                check(!r.results.get(1).evidenceQuery.contains("همس"), "A misheard word cannot become evidence");
            }
        }
        String joined = phrase.replace("زرقاء شمس", "زرقاءشمس");
        for (String input : Arrays.asList(joined, phrase.replace("زرقاء شمس", "زرق اءشمس"),
                phrase.replace("صغيرة", "صغ يرة"), phrase.replace("كلمة زرقاء", "كلمةزرقاء"),
                phrase.replace("فوق جبل", "فوقجبل"))) {
            for (SearchEngine.Response r : Arrays.asList(index.search(input, 5), index.searchArabicPreview(input, 5))) {
                check(r.passage != null && r.passage.first == 1 && r.passage.last == 3
                        && r.passage.approximate && r.passage.spacingRepaired, "Unique ordered spacing repair: " + input);
                check(r.query.equals(input) && r.results.get(0).match.spacingRepaired
                        && !r.results.get(0).match.phrase && r.results.get(0).match.exact == 0,
                        "Never certify a repaired query as exact");
                check(r.results.get(0).evidenceQuery.equals("كلمة زرقاء")
                        && r.results.get(1).evidenceQuery.equals("شمس صغيرة"), "Preserve per-ayah source evidence");
            }
            check(index.exactSpeechPassage(input) == null && index.searchRecitation(input, 5).passage == null,
                    "A spacing repair is not evidence for automatic movement or a reserve alternative");
        }
        check(index.search(joined.replace("فوق", "تحت"), 10).passage == null, "No spelling plus spacing repair");
        String doubleJoin = "بداية كلمة زرقاءشمس صغيرةفوق جبل بعيد";
        for (String input : Arrays.asList(doubleJoin,
                "بدا ية كلمة زرقاءشمس صغيرة فوق جبل بعيد",
                "بداية كل مة زرقاء شمس صغيرة فوق جبل بع يد",
                "بداية كلمة زرق اءشمس صغيرة فوقج بل بعيد",
                "بدايةكلمة زرقاء شمس صغيرة فوق جبلبعيد")) {
            for (SearchEngine.Response result : Arrays.asList(index.search(input, 5), index.searchArabicPreview(input, 5))) {
                check(result.passage != null && result.passage.spacingChanges == 2
                        && result.passage.reference().equals("1:1–3"), "Two independent spacing errors: " + input);
                check(result.results.get(0).match.exact == 0 && !result.results.get(0).match.phrase
                        && result.query.equals(input) && result.results.get(1).evidenceQuery.equals("شمس صغيرة"),
                        "Spacing must stay disclosed and preserve both the input and original evidence");
            }
            check(index.exactSpeechPassage(input) == null && index.searchRecitation(input, 5).passage == null,
                    "Multi-space search is separate from tracking and reserve hypotheses");
        }
        for (String input : Arrays.asList(doubleJoin.replace("بعيد", "قريب"), doubleJoin.replace("جبل بعيد", "جبلبعيد"),
                doubleJoin.replace("كلمة", "لم"), "كلمةزرقاء شمسصغيرة فوق جبل"))
            check(index.search(input, 5).passage == null, "Require wholly attested letters and three intact words");
        String longStart = "شجر كبير اخضر بعيد وسط حقل جميل قرب بحر ازرق فيه موج صغير جميل بداية كلمة زرقاء";
        SearchEngine longer = new SearchEngine(Arrays.asList(row(1,1,1,longStart), middle, last));
        SearchEngine.Response run = longer.searchArabicPreview(longStart + "شمس صغيرة فوق جبل", 5);
        check(run.passage != null && run.passage.spacingRepaired && run.passage.last == 3,
                "Long multi-ayah speech still locates the missing space");
        SearchEngine ordinary = new SearchEngine(Arrays.asList(row(1,1,1,"بداية كلمة كتٰب"), middle, last));
        SearchEngine.Response vowel = ordinary.searchArabicPreview("كلمة كتابشمس صغيرة فوق جبل", 5);
        check(vowel.passage != null && vowel.passage.spacingRepaired, "Indexed ordinary alif at the join");
        check(index.search(phrase, 2).results.size() == 2, "Span respects the requested result limit");
        check(index.searchRecitation(phrase, 10).passage == null, "Reader decisions keep independent continuity gates");
        for (String particle : Arrays.asList("لا", "لم", "ولم", "لن", "ما", "وما", "فما")) {
            check(index.search(phrase.replace("شمس",particle), 10).passage == null, "Never substitute " + particle);
            check(index.search(phrase.replace("شمس",particle+" شمس"), 10).passage == null, "Never lose " + particle);
            SearchEngine negative = new SearchEngine(Arrays.asList(first,row(1,2,2,particle+" شمس صغيرة"),last));
            check(negative.search(phrase,10).passage == null, "Never omit source particle " + particle);
            check(negative.search(phrase.replace("شمس", particle + "شمس"),10).passage == null,
                    "Never merge away a source particle " + particle);
            check(negative.search("بداية كلمة زرقاء" + particle + " شمس صغيرةفوق جبل بعيد", 10).passage == null,
                    "Two space changes cannot hide " + particle);
        }
        for (SearchEngine.Document bad : Arrays.asList(row(2,2,2,"شمس صغيرة"), row(1,4,2,"شمس صغيرة"),
                row(1,2,8,"شمس صغيرة"), row(1,2,2,""))) {
            check(new SearchEngine(Arrays.asList(first,bad,last)).search(phrase,10).passage == null,
                    "No jumps over a Surah, coordinate, missing source or ordinal gap");
            check(new SearchEngine(Arrays.asList(first,bad,last)).search(joined,10).passage == null,
                    "A space cannot bridge a source gap");
            check(new SearchEngine(Arrays.asList(first,bad,last)).search(doubleJoin,10).passage == null,
                    "Two missing spaces cannot bridge a source gap");
        }
        SearchEngine repeated = new SearchEngine(Arrays.asList(first,middle,last,
                row(2,1,4,first.ayah.arabic),row(2,2,5,middle.ayah.arabic),row(2,3,6,last.ayah.arabic)));
        check(repeated.search(joined,10).passage == null, "Never break ties between repaired runs");
        check(repeated.search(doubleJoin,10).passage == null, "No unique match after two space changes");
        check(repeated.search(phrase,10).passage == null, "Repeated whole runs have no unique winner");
        check(repeated.search(phrase.replace("فوق","تحت"),10).passage == null,"Two approximate matches abstain");
        check(index.search(phrase.replace("شمس صغيرة","ورد كبير"),10).passage == null,"Two unrelated substitutions abstain");
        check(index.search("كلمة زرقاء test شمس صغيرة فوق جبل",10).passage == null,"Do not erase another script");
        check(index.search("كلمة زرقاء ١ شمس صغيرة فوق جبل",10).passage == null,"Do not erase a number");
        check(index.search("كلمة زرقاء شمس صغيرة فوق جبل",Collections.singletonList(
                new SearchEngine.Query("test",SearchEngine.Origin.AI)),10).passage == null,"No cross-query assembly");

        String tail = "بيت ".repeat(24).trim();
        VoiceTranscript.Update variants=new VoiceTranscript().accept(1,
                Arrays.asList("بداية "+tail,"نهاية "+tail),true,0);
        check(variants.searchHypotheses.size()==2 && variants.hypotheses.size()==1,
                "Alternatives sharing a short suffix still have distinct openings");
        VoiceTranscript voice = new VoiceTranscript();
        VoiceDispatchQueue queue = new VoiceDispatchQueue();
        VoiceTranscript.Update a = voice.accept(1, Collections.singletonList("بداية " + tail), false, 0);
        VoiceTranscript.Update b = voice.accept(1, Collections.singletonList("نهاية " + tail), true, 20);
        check(a.hypotheses.equals(b.hypotheses) && a.primaryContextHypotheses.equals(b.primaryContextHypotheses),
                "Reader still sees the same bounded tail");
        check(a.searchHypotheses.get(0).startsWith("بداية") && b.searchHypotheses.get(0).startsWith("نهاية"),
                "Search retains the earlier ayahs and corrected opening");
        queue.offer(a, 0);
        VoiceDispatchQueue.Ticket ticket = queue.poll(1000);
        check(ticket != null && queue.offer(b, 1100), "A correction outside the last 24 words must dispatch");
        queue.complete(ticket.id);
        check(queue.poll(1500).update == b,"Final corrected transcript replaces the partial");
        check(voice.accept(2, Collections.singletonList("كلمة"), true, 6000).searchHypotheses.get(0).equals("كلمة"),
                "A long pause resets the extended window");
        for (String title : Arrays.asList("Ayatul Kursi","find ayat al-kursi","आयतुल कुर्सी दिखाओ","آية الكرسي","آیت الکرسی"))
            check(QuranReference.parse(title).canonical.equals("2:255"),"Closed title alias " + title);
        for (String text : Arrays.asList("not ayatul kursi","ayat al kursi 256","आयतुल कुर्सी नहीं","kursi"))
            check(!QuranReference.parse(text).isValid(),"A fragment must not become a title lookup");
        check(QuranReference.searchSurah("surah 112")==112 && QuranReference.searchSurah("सूरह बकरा")==2
                && QuranReference.searchSurah("open surah al baqara")==2,"Explicit Surah shortcuts");
        check(QuranReference.searchSurah("2")==0 && QuranReference.searchSurah("2:255")==0
                && QuranReference.searchSurah("not surah al baqara")==0,"Do not steal Hadith numbers or guess from prose");
        return checks;
    }
}
