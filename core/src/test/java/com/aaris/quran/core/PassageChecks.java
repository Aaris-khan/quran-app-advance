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

    private static void spokenPassages() {
        SearchEngine.Document a = new SearchEngine.Document(row(112,1,1,
                "بسم الله الرحمن الرحيم قل هو الله احد").ayah, "", "bismi l-lahi l-rahmani l-rahimi qul huwa l-lahu ahadun");
        SearchEngine.Document b = new SearchEngine.Document(row(112,2,2,"الله الصمد").ayah, "", "al-lahu l-samadu");
        SearchEngine.Document c = new SearchEngine.Document(row(112,3,3,"لم يلد ولم يولد").ayah, "", "lam yalid walam yulad");
        SearchEngine search = new SearchEngine(Arrays.asList(c,b,a));
        String pair = "qul huwallahu ahad allahus samad";
        for (String input : Arrays.asList(pair, "qul huwallahu ahadallahus samad",
                "qulhuwallahuahadallahussamad", "कुल हुवल्लाह अहद अल्लाहुस समद", "قل هو الله احد allahus samad",
                pair+" lam yalid walam yulad", pair+" lam yalid wa lam yulad")) {
            SearchEngine.Response r = search.searchText(input,5);
            SearchEngine.Response early = search.previewPassage(input);
            check(early != null && early.passage.pronunciation && early.trace.containsKey("passage_preview")
                    && early.passage.reference().equals(r.passage.reference()),"Same possible passage before and after ranking " + input);
            check(r.passage != null && r.passage.pronunciation && r.passage.approximate
                    && r.passage.first == 1 && r.passage.last == (input.endsWith("yulad") ? 3 : 2),
                    "Connected speech across complete ayahs " + input);
            check(r.results.get(0).ayah == a.ayah && r.results.get(1).ayah == b.ayah
                    && r.results.get(0).match.exact == 0 && r.results.get(0).match.pronunciation
                    && r.results.get(1).evidenceQuery.isEmpty() && input.equals(r.query),
                    "Retain original query and avoid fabricated quotation highlights");
            check(search.searchRecitation(input,3).passage == null && search.exactSpeechPassage(input) == null,
                    "Sound matches cannot move a reader or certify a speech alternative");
        }
        for (String input : Arrays.asList(pair+" yalid walam yulad", pair+" lam yalid lam yulad",
                pair+" lam yalid", pair+" not",
                "qulhuwallahuahadallahussam", "qulhuwallahuahadallahussamadlamyalid",
                "qulhuwallahuahadallahussamad2", "allahussamadqulhuwallahuahad", pair+" a", pair+" lam yalid wala yulad",
                "allahus samad qul huwallahu ahad", "qul huwallahu ahad", "qul huwallahu ahad allahus")) {
            check(search.searchText(input,5).passage == null,"Reject incomplete or contradictory reading " + input);
            check(search.previewPassage(input) == null,"No provisional card for " + input);
        }
        SearchEngine.Document other = new SearchEngine.Document(row(113,1,3,a.ayah.arabic).ayah,"",a.transliteration);
        SearchEngine.Document duplicate = new SearchEngine.Document(row(113,2,4,b.ayah.arabic).ayah,"",b.transliteration);
        check(new SearchEngine(Arrays.asList(a,b,other,duplicate)).searchText(pair,5).passage == null,
                "Two locations cannot establish a unique passage");
        check(new SearchEngine(Arrays.asList(a,b,other,duplicate)).previewPassage("qulhuwallahuahadallahussamad")==null,
                "Unspaced readings also require one unique location");
        check(new SearchEngine(Arrays.asList(a,duplicate)).searchText(pair,5).passage == null,
                "Pronunciation never crosses a missing source or surah");
        check(new SearchEngine(Arrays.asList(a,new SearchEngine.Document(b.ayah,"","samad")))
                .searchText(pair,5).passage == null,"Misaligned hints must not support a passage");
    }

    private static void joinedAndMisspelled() {
        SearchEngine.Document a = row(2, 4, 3, "مدينة جميلة قرب شجرة خضراء");
        SearchEngine.Document b = row(2, 5, 4, "طريق طويل بين بيوت صغيرة");
        SearchEngine index = new SearchEngine(Arrays.asList(a, b));
        String joined = "مدينة جميلة قرب شجرةخضراء طريق طوبل بين بيوت صغيرة";
        String typo = "مدينة جمبلة قرب شجرة خضراء طريق طويلبين بيوت صغيرة";
        for (String input : Arrays.asList(joined, typo)) {
            SearchEngine.Response answer = index.searchText(input, 4);
            check(answer.passage != null && answer.passage.approximate
                    && answer.passage.reference().equals("2:4–5") && answer.passage.wordChanges == 1
                    && answer.passage.spacingChanges == 1, "Recover separate spacing and spelling errors " + input);
            check(answer.results.size() >= 2 && answer.results.get(0).match.exact == 0
                    && answer.results.get(0).match.matched == 9 && answer.trace.get("passage_edits") == 2
                    && answer.trace.get("passage_spacing") == 1
                    && !answer.results.get(input.equals(joined) ? 1 : 0).evidenceQuery.contains(
                            input.equals(joined) ? "طويل" : "جميلة"),
                    "Neither an inferred spelling nor an exact quotation can be displayed");
            check(index.exactSpeechPassage(input) == null && index.previewPassage(input) == null
                    && index.searchRecitation(input, 2).passage == null, "Repairs are search-only");
        }
        for (String bad : Arrays.asList(joined.replace("طوبل", "قصير"), joined.replace("طريق طوبل", "طربق طويل"),
                joined.replace("شجرةخضراء", "شجرةلاخضراء"), typo.replace("بيوت صغيرة", "بيوت صغبـرة")))
            check(index.searchText(bad, 5).passage == null, "Do not broaden the repair budget " + bad);
        for (SearchEngine.Document gap : Arrays.asList(row(3, 1, 4, b.ayah.arabic), row(2, 5, 8, b.ayah.arabic),
                row(2, 6, 4, b.ayah.arabic)))
            check(new SearchEngine(Arrays.asList(a,gap)).searchText(joined,5).passage == null, "Never bridge a source gap");
        SearchEngine repeated = new SearchEngine(Arrays.asList(a,b,row(3,1,5,a.ayah.arabic),row(3,2,6,b.ayah.arabic)));
        check(repeated.searchText(joined, 5).passage == null, "A tie cannot become a single repaired passage");
        for (String protectedWord : Arrays.asList("لا", "لم", "لن", "ما", "وما")) {
            SearchEngine.Document guarded = row(2,4,3,a.ayah.arabic.replace("خضراء",protectedWord));
            check(new SearchEngine(Arrays.asList(guarded,b)).searchText(joined.replace("خضراء",protectedWord), 4).passage == null,
                    "Do not hide a protected particle " + protectedWord);
        }
    }

    static int run() {
        checks = 0;
        joinedAndMisspelled();
        spokenPassages();
        SearchEngine.Document first = row(1, 1, 1, "بداية كلمة زرقاء");
        SearchEngine.Document middle = row(1, 2, 2, "شمس صغيرة");
        SearchEngine.Document last = row(1, 3, 3, "فوق جبل بعيد");
        SearchEngine index = new SearchEngine(Arrays.asList(last, first, middle));
        String phrase = "كلمة زرقاء شمس صغيرة فوق جبل";
        SearchEngine.Response preview=index.searchArabicPreview(phrase,2);
        check(index.previewPassage(phrase).passage.reference().equals("1:1–3")
                && index.previewPassage("1:1") == null && index.previewPassage(phrase.replace("زرقاء","صفراء")) == null,
                "Only complete Arabic passages can arrive ahead of ranking");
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
        String slips = "بداية كلنة زرقاء شمس صغبرة فوق جبل بعيد";
        SearchEngine.Response possible = index.search(slips, 5);
        check(possible.passage != null && possible.passage.wordChanges == 2 && possible.passage.approximate
                && possible.passage.first == 1 && possible.passage.last == 3, "Separate spelling slips in different ayahs");
        check(possible.results.get(0).match.exact == 6 && possible.results.get(1).evidenceQuery.equals("شمس")
                && !possible.results.get(0).evidenceQuery.contains("كلمة")
                && possible.results.get(2).evidenceQuery.equals(last.ayah.arabic)
                && possible.trace.get("passage_edits") == 2, "Neither substitution counts as a witness");
        check(index.exactSpeechPassage(slips) == null && index.searchRecitation(slips,5).passage == null
                && repeated.search(slips,5).passage == null, "No voice navigation or tied spelling repair");
        for (String unsafe : Arrays.asList(slips.replace("صغبرة","صغيرة").replace("بداية","بدايهه"),
                slips.replace("بعيد","بعيض"), slips.replace("كلنة","لمكلمة"), slips.replace("فوق جبل","جبل فوق"),
                slips.replace("صغبرة", "صغبرة لا"), slips.replace("صغبرة", "كبيرة"),slips.replace("بداية ", "")))
            check(index.search(unsafe, 5).passage == null, "Reject unsafe multi-word repairs " + unsafe);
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
