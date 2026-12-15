package com.aaris.quran.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

/** Whole-query grammar, corpus boundaries and corpus-routing regressions. */
public final class QuranReferenceChecks {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static void valid(String query, int surah, int ayah) {
        QuranReference parsed = QuranReference.parse(query);
        check(parsed.state == QuranReference.State.VALID && parsed.isValid() && parsed.isReference(),
            "Expected valid Quran reference: " + query + " (" + parsed.state + ")");
        check(parsed.surah == surah && parsed.ayah == ayah && parsed.canonical.equals(surah + ":" + ayah)
                && parsed.ayahId().equals("Q:" + surah + ":" + ayah),
            "Reference must resolve exactly, without swapped or clamped coordinates: " + query);
        UnifiedQuery routed = UnifiedQuery.parse(query, UnifiedQuery.ALL);
        check(routed.quran && !routed.hadith && routed.quranReference.isValid()
                && routed.quranText.equals(parsed.canonical),
            "Valid references must be canonicalized before Quran retrieval: " + query);
    }
    private static void state(String query, QuranReference.State state) {
        QuranReference parsed = QuranReference.parse(query);
        check(parsed.state == state, "Unexpected reference state for " + query + ": " + parsed.state);
        check(!parsed.isValid() && parsed.canonical.isEmpty() && parsed.ayahId().isEmpty(),
            "Non-valid references must not expose an actionable coordinate: " + query);
        if (state != QuranReference.State.NOT_REFERENCE) {
            check(parsed.isReference(), "Recognized incomplete/invalid references keep their intent: " + query);
            UnifiedQuery routed = UnifiedQuery.parse(query, UnifiedQuery.ALL);
            check(routed.quran && !routed.hadith,
                "Incomplete/invalid Quran coordinates must not leak into Hadith number guesses: " + query);
            check(QuranReference.parse(routed.quranText).state == state,
                "Routing must retain invalid/incomplete intent for the retrieval engine: " + query);
        }
    }

    public static int run() {
        checks = 0;
        for (String spoken : new String[]{"सूरह दो की दो सौ पचपन आयत",
                "मुझे सूरह २ की २५५वीं आयत दिखाओ।", "सूरह दो की 255 वीं आयत",
                "surah do ki do sau pachpan ayat", "surah 2 ki 255vi ayat",
                "surah do ki do sau pachpanvi ayat", "mujhe surah do ki do sau pachpanveen ayat dikhao",
                "سورہ دو کی دو سو پچپنویں آیت", "सूरह दो की दो सौ पचपनवीं आयत",
                "सूरह Al-Baqara की 255वीं आयत",
                "سورہ دو کی دو سو پچپن آیت", "سورہ ۲ کی ۲۵۵ ویں آیت"})
            valid(spoken,2,255);
        for (String input : new String[]{"surah do ki pehli ayat", "surah Al-Baqara ki pahli ayat",
                "मुझे सूरह दो की पहली आयत दिखाओ", "سورہ دو کی پہلی آیت"})
            valid(input,2,1);
        valid("surah 2 ki doosri ayat",2,2);
        valid("सूरह दो की तीसरी आयत",2,3);
        valid("سورہ دو کی چوتھی آیت",2,4);
        valid("surah do ki panchvi ayat",2,5);
        for (String malformed : new String[]{"सूरह दो की २८७वीं आयत",
                "pehli ayat", "surah do ki pehli ayat nahi", "surah do ki -pehli ayat",
                "surah do ki do sau pehli ayat", "surah do ki do sau pachpanvi ayat mat dikhao",
                "surah 108 ki chauthi ayat", "surah do ki doosri ya teesri ayat","सूरह दो की 0वीं आयत",
                "सूरह दो की -255वीं आयत","सूरह दो की 2.55वीं आयत","सूरह दो की 2 55 आयत",
                "सूरह दो की दो सौ पचपन आयत मत दिखाओ","surah do ki 255 ayat nahi dikhao",
                "surah do ki 255 ayat or 256", "surah 2 ki 2:55 ayat","सूरह २ की २५५वीं आयत का मतलब"})
            check(!QuranReference.parse(malformed).isValid(),"Unsafe value-before-label reference: "+malformed);
        for (String name : new String[]{"मुझे सूरह बकरा की 255वीं आयत दिखाओ", "surah Baqarah ki 255vi ayat",
                "سورہ بقرہ آیت نمبر دو سو پچپن", "سورہ بقرہ کی ۲۵۵ ویں آیت"}){
            check(QuranReference.suggestNamedAyah(name).canonical.equals("2:255"),"Explicit preview: "+name);
            check(!QuranReference.parse(name).isValid(),"An approximate name must remain a suggestion: "+name);
        }
        for (String[] row : new String[][] {
                {"फ़ातिहा","1"}, {"सूरह बकरा","2"}, {"Baqarah","2"}, {"سورة البقرة","2"},
                {"सूरह नंबर दो","2"}, {"००२","2"}, {"यासीन","36"}, {"Rahman","55"},
                {"इखलास","112"}, {"surah An-Naas","114"}, {"۱۱۴","114"}, {"chapter 114","114"}})
            check(QuranReference.suggestSurah(row[0]) == Integer.parseInt(row[1]), "Surah filter: " + row[0]);
        for (String invalid : new String[]{"", "-2", "+2", "0", "115", "surah -2", "2:5", "surah 2 ayah 5",
                "2 5", "2.0", "०", "not Baqarah", "there were two", "A".repeat(300)})
            check(QuranReference.suggestSurah(invalid) == 0, "Unexpected Surah suggestion: " + invalid);
        for(String[] example:new String[][]{
                {"surah al baqraa ayah 255","2:255"},{"surah Baqarah ayat ٢٥٥","2:255"},
                {"सूरह al fatiha आयत ७","1:7"},{"سورة البقوة آية ٢٥٥","2:255"},
                {"verse 3 surah Ikhlaas","112:3"},{"सूरह बकरा आयत २५५","2:255"},
                {"सूरह फ़ातिहा आयत ५","1:5"},{"सूरह यासीन आयत १२","36:12"},
                {"सूरह रहमान आयत १३","55:13"},
                {"सूरह बकरा की आयत २५५ दिखाओ।","2:255"},
                {"मुझे कुरान में सूरह फ़ातिहा आयत पाँच खोजो","1:5"},
                {"open surah Baqarah ayat 255","2:255"},
                {"please find verse 3 of surah Ikhlaas!","112:3"},
                {"mujhe surah Baqarah ki ayat 255 dikhao","2:255"}}){
            QuranReference hint=QuranReference.suggestNamedAyah(example[0]);
            check(hint.isValid()&&hint.canonical.equals(example[1]),"Missing named spelling suggestion: "+example[0]);
            check(!QuranReference.parse(example[0]).isValid(),"A suggested spelling silently became a citation");
        }
        for(String raw:new String[]{"surah Al-Baqara ayah 255","surah al baqraa ayah 287","surah Al-Baqraa ayah 2.55",
                "surah baqraa ayah -2","do not open surah al baqraa ayah 255","surah not baqraa ayah 1",
                "Al baqraa 255","sura 2 ayat 255","surah baqraa ayah 255 or 256","surah baqraa ayah 255"+" ".repeat(300),
                "open surah Baqarah ayah .5","सूरह बकरा आयत २५५ नहीं दिखाओ","open surah Baqarah ayah 287.",
                "please find surah Baqarah ayah 2.55","show me surah Al-Baqara ayat 5!"})
            check(!QuranReference.suggestNamedAyah(raw).isValid(),"Unsafe or redundant suggestion: "+raw);
        String[] coordinateForms = {
            "25, 32", "25,32", "25:32", "25/32", "25.32", "25 32", "25\t32",
            "२५, ३२", "٢٥:٣٢", "۲۵/۳۲", "२५, 32", "25:٣٢", "۲۵ ३२", "２５：３２",
            "25،32", "25，32", "25、32", "25﹐32", "25､32", "25∶32", "25۔32",
            "\u00a0२५\u00a0,\u202f३२\u00a0", "\u200f٢٥،\u200e٣٢", "025,00032",
            "Q25:32", "q 25 / 32", "Q:25:32", "Quran 25,32", "QUR'AN: 25.32", "Qur’an 25 32",
            "कुरान २५,३२", "क़ुरआन २५:३२", "कुरआन २५/३२", "قُرْآن ٢٥،٣٢", "القرآن ٢٥:٣٢"
        };
        for (String query : coordinateForms) valid(query, 25, 32);
        // Only outer decorations around an already complete, exact reference are removable.
        for (String query : new String[] {
                "Quran 2:255.", "2:255!", "2:255?", "2:255…", "(2:255)", "[2:255]",
                "{2:255}", "\"2:255\"", "'2:255'", "‘2:255’", "“2:255”", "«2:255»",
                "((2:255))!", "[Quran 2:255].", "Quran: (2:255)", "Qur’an [2:255].", "२：२५५।", "٢∶٢٥٥؟", "２：２５５。",
                "(2:255!)", "सूरह दो आयत दो सौ पचपन।" })
            valid(query, 2, 255);
        for (String query : new String[] {
                "2:255.0", "2:255.0.", "-2:255.", "2:-255.", "+2:255.", "2:255:1.",
                "2:255-256.", "2::255.", "2:255,.", "2:255/.", "(2:255", "2:255)",
                "[2:255)", "(2:255].", "((2:255)", "(2:255) explanation.", "explain (2:255).",
                "2:255 not.", "do not open 2:255.", "(2:255 or 2:256).", "(2:999).",
                "(2:).", "Quran 2.", "(255)", "(((((2:255)))))", "Quran: (-2:255)", "Quran [2:255)" }) {
            QuranReference decorated = QuranReference.parse(query);
            check(!decorated.isValid() && decorated.canonical.isEmpty() && decorated.ayahId().isEmpty(),
                "Decoration handling manufactured an actionable coordinate: " + query);
        }
        String[] labeledForms = {
            "surah 25 ayah 32", "SURA 25, VERSE 32", "chapter 25 verse 32",
            "surah no. 25 ayah number 32", "surah:25 ayah:32", "surah25ayah32",
            "surah 25,32", "surah 25 32", "25 ayah 32", "25 surah 32 ayah",
            "ayah 32 surah 25", "verse number 32 of chapter 25", "32 ayah 25 surah",
            "सूरह २५ की आयत ३२", "सूरत 25 आयत 32", "सुरा२५आयत३२",
            "सूरह संख्या २५ की आयत नंबर ३२", "आयत ३२ सूरह २५", "२५ सूरह ३२ आयत",
            "سُورَة ٢٥ آيَة ٣٢", "السورة ٢٥، الاية ٣٢", "آية ٣٢ من سورة ٢٥",
            "سورہ ۲۵ آیت ۳۲", "سورۃ نمبر ۲۵ کی آیت نمبر ۳۲", "آیت ۳۲ سورہ ۲۵",
            "Quran surah 25 ayah 32", "قرآن سورة ٢٥ اية ٣٢"
        };
        for (String query : labeledForms) valid(query, 25, 32);
        for (String query : new String[]{"सूरह दो की आयत नंबर दो सौ पचपन खोजो", "कुरान में सूरह २ आयत २५५ ढूँढो",
                "please find chapter two verse two hundred fifty-five", "search for Quran 2:255",
                "surah no.2 ayah no.255", "सूरह नं.२ आयत नं.२५५", "mujhe surah 2 ayat 255 dhundo"})
            valid(query, 2, 255);

        for (String query : new String[] {
                "surah two ayah two hundred and fifty-five", "Open chapter two verse two hundred fifty five",
                "show me surah Al-Baqara ayah two hundred and fifty five", "surah 2 verse two hundred fifty-five",
                "कुरान में सूरह दो की आयत दो सौ पचपन दिखाओ", "मुझे क़ुरआन में सूरह नं. २ आयत नं. २५५ बताओ",
                "mujhe surah 2 ki ayat 255 dikhao", "Quran mein surah 2 ayat 255 khol do",
                "افتح سورة البقرة آية ٢٥٥", "اعرض لي سورة ٢ آية ٢٥٥", "مجھے سورہ ۲ آیت ۲۵۵ دکھائیں",
                "سورہ ۲ آیت ۲۵۵ دکھاؤ", "سورہ ۲ آیت ۲۵۵ کھولو" }) valid(query, 2, 255);
        valid("verse thirty-two of chapter twenty-five", 25, 32);
        valid("chapter one hundred and fourteen verse six", 114, 6);
        valid("surah two ayah two hundred eighty-six", 2, 286);
        valid("surah one hundred ayah eleven", 100, 11);
        valid("surah twelve verse nineteen", 12, 19);
        state("chapter one hundred and fourteen verse", QuranReference.State.INCOMPLETE);
        for (String query : new String[] { "surah two ayah two hundred eighty-seven", "surah zero ayah one",
                "chapter one hundred fifteen verse one", "surah one ayah zero", "Quran-2:255", "Quran+2:255" })
            state(query, QuranReference.State.INVALID);
        for (String query : new String[] { "two hundred fifty-five", "two fifty five", "surah two ayah five six",
                "surah two verse one hundred and", "surah two verse one hundred and and three",
                "surah two verse fifty--five", "chapter two verse -one", "do not open surah two verse five",
                "mujhe surah 2 ki ayat 255 nahi dikhao", "कुरान में सूरह दो आयत एक नहीं दिखाओ",
                "لا تفتح سورة ٢ آية ٢٥٥", "سورہ ۲ آیت ۲۵۵ نہ دکھائیں" })
            state(query, QuranReference.State.NOT_REFERENCE);
        for (String ordinary : new String[] { "Quranic patience", "कुरानिक", "قرآني" })
            check(UnifiedQuery.parse(ordinary, UnifiedQuery.ALL).quranText.equals(ordinary),
                "A prefix inside a longer word must survive: " + ordinary);

        // Recognition providers may return Hindi cardinal words instead of decimal digits.
        // Keep this finite and label-owned: it must never turn ordinary remembered prose
        // or a spoken Hadith number into two Quran coordinates.
        for (String query : new String[] {
                "सूरह पच्चीस आयत बत्तीस", "आयत बत्तीस की सूरह पच्चीस",
                "सूरह संख्या पच्चीस की आयत नंबर बत्तीस", "सूरहपच्चीसआयतबत्तीस",
                "पच्चीस सूरह बत्तीस आयत", "बत्तीस आयत पच्चीस सूरह",
                "surah पच्चीस ayah ३२", "سورہ पच्चीस آیت बत्तीस" })
            valid(query, 25, 32);
        for (String input : new String[] {
                "mujhe surah do ki ayat do sau pachpan dikhao", "surah 2 ayah do sau 55",
                "ayah do sau pachpan surah do", "surah Al-Baqara ayat do sau pachpan",
                "سورہ دو آیت دو سو پچپن", "سورۃ نمبر دو کی آیت نمبر دو سو پچپن دکھائیں",
                "مجھے سورہ ۲ آیت دو سو ۵۵ دکھائیں", "آیت دو سو پچپن سورہ دو"})
            valid(input,2,255);
        valid("surah ek sau chaudah ayat chhe",114,6);
        valid("سورہ ایک سو چودہ آیت چھ",114,6);
        valid("surah pachis ayat battis",25,32);
        valid("surah do ayah do sau chhiyaasi",2,286);
        valid("سورہ دو آیت دو سو چھیاسی",2,286);
        valid("surah do ayat do dikha do",2,2);
        check(QuranReference.suggestSurah("surah ek sau bara") == 112,"Roman Surah list number");
        check(QuranReference.suggestNamedAyah("surah Baqarah ayat do sau pachpan").canonical.equals("2:255"),
                "Alternative spelling stays a suggestion");
        for (String input : new String[] {"do sau pachpan", "دو سو پچپن", "do teen", "do not open surah do ayat do",
                "surah do ayat do nahi dikhao", "surah do ayat do teen", "surah do ayat do sau sattasi",
                "surah do ayat do sau 87", "surah ek sau pandrah ayat ek", "سورہ دو آیت دو سو ستاسی",
                "سورہ دو آیت دو نہ دکھاؤ", "surah do ayat do sau pachpan or teen", "surah do ayat -pachpan",
                "surah do ayat 2.55","surah dono ayat teen", "Bukhari do sau pachpan"})
            check(!QuranReference.parse(input).isValid(),"Unsafe spoken coordinate: "+input);
        VoiceTranscript mic = new VoiceTranscript();
        VoiceTranscript.Update partialNumber = mic.accept(1,Collections.singletonList("surah do ayat do sau"),true,10);
        mic.markSearchReference(partialNumber,UnifiedQuery.ALL);
        VoiceTranscript.Update completedNumber = mic.accept(2,Collections.singletonList("pachpan"),true,200);
        valid(completedNumber.hypotheses.get(0),2,255);
        mic.markSearchReference(completedNumber,UnifiedQuery.ALL);
        check(mic.accept(3,Collections.singletonList("surah ek ayat teen"),true,350).displayText.equals("surah ek ayat teen"),
                "The previous number must not leak into the next spoken lookup");
        valid("सूरह दो आयत दो सौ पचपन", 2, 255);
        valid("आयत दो सौ पचपन सूरह दो", 2, 255);
        valid("सूरह ٢ आयत दो सौ ५५", 2, 255);
        valid("surah दो ayah 2 सौ 55", 2, 255);
        valid("सूरह दो आयत दो सौ छियासी", 2, 286);
        valid("सूरह एक सौ चौदह आयत छह", 114, 6);
        valid("सूरह एक सौ चौदह आयत छः", 114, 6);
        valid("सूरह एक सौ पाँच आयत पांच", 105, 5);
        valid("सूरह एक सौ छह आयत चार", 106, 4);
        valid("सूरह सौ आयत एक", 100, 1);
        valid("सूरह सौ एक आयत एक", 101, 1);
        valid("सूरह दो आयत सौ", 2, 100);
        valid("सूरह दो आयत दो सौ शून्य", 2, 200);
        valid("सूरह चौदह आयत पंद्रह", 14, 15);
        valid("सूरह चौदह आयत पन्द्रह", 14, 15);
        valid("सूरह तिरेपन आयत तिरपन", 53, 53);
        valid("सूरह सड़सठ आयत तीस", 67, 30);
        valid("सूरह अड़तीस आयत अड़तीस", 38, 38);
        valid(java.text.Normalizer.normalize("सूरह अड़तीस आयत अड़तीस", java.text.Normalizer.Form.NFD), 38, 38);
        valid("सूरह दो आयत सात", 2, 7);
        valid("सूरह दो आयत सत्रह", 2, 17);
        valid("सूरह दो आयत साठ", 2, 60);
        valid("सूरह दो आयत सत्तर", 2, 70);
        valid("सूरह दो आयत इक्यानबे", 2, 91);
        valid("सूरह दो आयत इक्यानवे", 2, 91);
        valid("सूरह दो आयत बानबे", 2, 92);
        valid("सूरह दो आयत बयानवे", 2, 92);
        valid("सूरह दो आयत तिरानवे", 2, 93);
        valid("सूरह दो आयत चौरानबे", 2, 94);
        valid("सूरह दो आयत पचानवे", 2, 95);
        valid("सूरह दो आयत छियानबे", 2, 96);
        valid("सूरह दो आयत सत्तानवे", 2, 97);
        valid("सूरह दो आयत अट्ठानबे", 2, 98);
        valid("सूरह दो आयत निन्यानवे", 2, 99);

        // Only closed commands at the boundaries are removable. The remaining whole input
        // must still satisfy reference grammar; middle context and negation remain evidence.
        for (String query : new String[] {
                "show 25,32", "show me 25:32", "please show me surah25 ayah32",
                "open Quran 25,32", "go to २५:३२", "surah 25 ayah 32 please",
                "सूरह 25 आयत 32 दिखाओ", "मुझे सूरह पच्चीस आयत बत्तीस दिखाओ",
                "कृपया मुझे सूरह पच्चीस की आयत बत्तीस दिखाएँ", "२५,३२ खोलो",
                "मुझे 25:32 दिखा दो", "कृपया 25:32 खोलिए" })
            valid(query, 25, 32);

        // Names are the exact bundled Arabic/roman names. Case and punctuation are
        // presentation differences; missing letters, meanings and alternate names are not.
        valid("surah Al-Faatiha ayah 7", 1, 7);
        valid("سُورَةُ الْفَاتِحَةِ آيَة ٧", 1, 7);
        valid("surah Al-Baqara ayah 255", 2, 255);
        valid("verse 255 of chapter AL BAQARA", 2, 255);
        valid("Al-Baqara surah 255 ayah", 2, 255);
        valid("255 ayah Al-Baqara surah", 2, 255);
        valid("show me surah Al-Baqara ayah दो सौ पचपन", 2, 255);
        valid("سورة البقرة آية ٢٨٦", 2, 286);
        valid("सूरह Al-Furqaan आयत बत्तीस दिखाओ", 25, 32);
        valid("surah Aal-i-Imraan ayah 200", 3, 200);
        valid("surah Aal\u2011i\u2011Imraan ayah 200", 3, 200);
        valid("سورة آل عمران آية ٢٠٠", 3, 200);
        valid("آل عمران سورة ٢٠٠ آية", 3, 200);
        valid("आयत दो सौ सूरह آل عمران", 3, 200);
        valid("surah Al\u2011An\u2019aam ayah 165", 6, 165);
        valid("surah Al An‘aam ayah 165", 6, 165);
        valid("surah Ash\u2011Shu\u02bcaraa ayah 227", 26, 227);
        valid("سورة سبإ آية 54", 34, 54);
        valid("surah Qaaf ayah 45", 50, 45);
        valid("سورة ق آية ٤٥", 50, 45);
        valid("सूरह الرحمن की आयत 78", 55, 78);
        valid("surah Nooh ayah 28", 71, 28);
        valid("surah Al-Mutaffifin ayah 36", 83, 36);
        valid("سورة الإنشقاق آية 25", 84, 25);
        valid("surah An-Naas ayah 6", 114, 6);

        for (String query : new String[] {
                "25,", "25:", "25/", "25.", ":32", ",32", "Q 25", "Quran 25",
                "surah 25", "surah 25 ayah", "ayah 32", "ayah 32 surah", "surah", "ayah",
                "सूरह २५ की आयत", "سورة ٢٥ اية", "سورہ ۲۵ آیت", "Quran",
                "सूरह पच्चीस", "आयत दो सौ पचपन", "सूरह पच्चीस की आयत",
                "आयत दो सौ पचपन सूरह", "सूरह एक सौ चौदह आयत", "open surah25",
                "कृपया सूरह पच्चीस आयत दिखाओ", "surah Al-Baqara", "surah Al-Baqara ayah",
                "سورة آل عمران آية", "open surah Al-Mulk" })
            state(query, QuranReference.State.INCOMPLETE);
        for (String query : new String[] {
                "0:1", "115:1", "1:0", "1:8", "25:78", "114:7", "2:287",
                "-25:32", "25:-32", "+25:32", "25::32", "25:32:4", "25,32.4", "25-32",
                "surah .2 ayat 5", "surah 2 ayat .5", "सूरह २ आयत .५", "सूरह नंबर 2 आयत नंबर .5",
                "surah Al-Baqara ayah .5", "verse .5 of chapter 2", "2 surah .5 ayah",
                "surah 2 ayah number .5", "surah 2 ayah no .5", "सूरह २ आयत नं .५",
                "25/32/4", "Q 25 32 4", "surah 25 ayah 0", "surah 0 ayah", "ayah 9999",
                "surah 25 ayah 32 ayah 33", "surah 25 surah 32", "25,32,",
                "9999999999999999999999999999999:1", "25:9999999999999999999999999999999",
                "सूरह शून्य आयत एक", "सूरह एक आयत शून्य", "सूरह एक आयत आठ",
                "सूरह एक सौ पंद्रह आयत एक", "सूरह एक सौ चौदह आयत सात",
                "सूरह दो आयत दो सौ सत्तासी", "सूरह दो आयत दो सौ निन्यानबे",
                "सूरह दो सौ आयत एक", "सूरह शून्य सौ आयत एक", "सूरह दो आयत एक सौ 114",
                "सूरह दो आयत नब्बे सौ", "सूरह पच्चीस आयत+बत्तीस", "सूरह पच्चीस आयत-बत्तीस",
                "सूरह पच्चीस आयत एक दो", "सूरह एक सौ सौ आयत एक",
                "सूरह दो आयत २ सौ 9999999999999999999999999999", "open 1:8",
                "सूरह एक आयत आठ दिखाओ", "surah Al-Faatiha ayah 0", "surah Al-Faatiha ayah 8",
                "surah Al-Baqara ayah 287", "سورة آل عمران آية 201", "surah An-Naas ayah 7",
                "surah Al-Faatiha ayah -1", "surah Al-Faatiha ayah +1", "surah Al-Faatiha ayah 1:2",
                "surah Al-Faatiha ayah - 1", "surah Al-Faatiha ayah 1.5", "surah Al-Faatiha ayah 1,",
                "surah Al-Faatiha ayah 1 / 2", "surah Nooh ayah 1 + 2", "सूरह الرحمن आयत -एक",
                "सूरह البقرة आयत एक दो", "सूरह البقرة आयत एक सौ सौ", "سورة آل عمران آية 1:2",
                "ayah -1 surah Al-Faatiha", "ayah 1:2 of surah Al-Faatiha",
                "Al-Faatiha surah -1 ayah", "1:2 ayah Al-Faatiha surah",
                "25 surah -32 ayah", "32 ayah -25 surah", "पच्चीस सूरह -बत्तीस आयत",
                "show me surah Al-Faatiha ayah -1", "सूरह Al-Faatiha आयत १:२ दिखाओ" })
            state(query, QuranReference.State.INVALID);

        for (String query : new String[] {
                "", "  ", "556", "25", "५ ५ ६", "25 32 4", "55 6 4", "Surahnames",
                "There are 25 people and 32 days", "25 लोग और 32 दिन", "25:32 hello", "hello 25:32",
                "surah 25 ayah 32 explanation", "Bukhari 25 32", "बुखारी २५ ३२", "H:bukhari:1:1",
                "Sahih Muslim 25", "Quran patience", "verse about patience", "सूरह में नमाज",
                "25,xyz", "25e1:32", "0x25:32", "Quranic 25:32", "quranfoo25:32",
                "पच्चीस बत्तीस", "पच्चीस,बत्तीस", "पच्चीस ३२", "दो सौ पचपन", "दो सौ लोग",
                "सूरह पच्चीस आयत बत्तीस के बारे में", "सूरह पच्चीस आयत बत्तीस नहीं दिखाओ",
                "do not open 25:32", "show me 25 people and 32 days", "show me 25:32 explanation",
                "do not search for 2:255", "सूरह २ आयत २५५ मत खोजो", "find 2:255 and 2:256",
                "please show me 25:32 and 2:255", "25:32 or 2:255", "show me 25",
                "सूरह हजार आयत एक", "सूरह एक आयत साढ़े तीन", "सूरह दो आयत नहीं",
                "सूरह दो आयत दो में क्या है", "सूरह पाँच में दो आयतें",
                "surah The Cow ayah 255", "surah baqara ayah 255", "surah al-baqarah ayah 255",
                "surah al fatiha ayah 7", "Al-Baqara 255", "Al-Baqara:255",
                "surah Al-Baqara about patience ayah 255", "surah Al-Faatiha or Al-Baqara ayah 7",
                "surah Al-Baqara ayah 255 not", "surah Muhammad was a prophet", "सूरह बकरा आयत 255",
                "surah The Cow ayah -1", "surah unknown ayah 1:2", "surah Al-Faatiha ayah -1 about mercy",
                "surah Al-Faatiha ayah 1 no 2", "सूरह الرحمن आयत -एक नहीं",
                "ayah 1 about mercy surah Al-Faatiha", "Al-Faatiha surah one two ayah",
                "1:2 about mercy ayah Al-Faatiha surah" })
            state(query, QuranReference.State.NOT_REFERENCE);
        state(null, QuranReference.State.NOT_REFERENCE);
        state("9".repeat(QuranReference.MAX_CHARS + 1), QuranReference.State.NOT_REFERENCE);
        state("surah 25 ayah 32 " + "context ".repeat(1000), QuranReference.State.NOT_REFERENCE);
        externalVariantLengthBoundaries();

        // The ordinary number and spaced-digit grammar must continue selecting Hadith.
        for (String query : new String[] { "556", "५ ५ ६", "Sahih Muslim 5556", "बुखारी २५", "H:bukhari:1:1" }) {
            UnifiedQuery routed = UnifiedQuery.parse(query, UnifiedQuery.ALL);
            check(!routed.quran && routed.hadith && !routed.quranReference.isReference(),
                "Existing Hadith intent changed: " + query);
        }
        UnifiedQuery hadith = UnifiedQuery.parse("25,32", UnifiedQuery.HADITH);
        check(!hadith.quran && hadith.hadith && hadith.quranReference.isValid(),
            "An explicit Hadith filter still owns routing even when the text is a Quran coordinate");
        UnifiedQuery quran = UnifiedQuery.parse("Bukhari 556", UnifiedQuery.QURAN);
        check(quran.quran && !quran.hadith, "An explicit Quran filter still owns routing");
        for (String query : new String[] { "patience prayer", "25 लोग और 32 दिन", "Muslim prayer after fard" }) {
            UnifiedQuery routed = UnifiedQuery.parse(query, UnifiedQuery.ALL);
            check(routed.quran && routed.hadith, "Ordinary prose must retain both corpora: " + query);
        }

        // Stable parse results are not a submit signal: 25,3 and 25,32 are both valid while typing.
        valid("25,3", 25, 3);
        valid("25,32", 25, 32);
        state("25,", QuranReference.State.INCOMPLETE);
        int ordinal = 0;
        for (int surah = 1; surah <= 114; surah++) {
            int count = QuranReference.ayahCount(surah);
            check(count > 0 && count <= 286, "Invalid immutable surah metadata: " + surah);
            valid(surah + ":1", surah, 1);
            valid(surah + ":" + count, surah, count);
            state(surah + ":" + (count + 1), QuranReference.State.INVALID);
            Ayah last = new Ayah(surah, count, "", "", ordinal + count - 1);
            check(RecitationAddress.globalNumber(last) == ordinal + count,
                "Reference counts diverged from validated recitation metadata: " + surah);
            ordinal += count;
        }
        check(ordinal == 6236, "Quran reference bounds must cover exactly the bundled 6,236 ayahs");
        check(QuranReference.ayahCount(0) == 0 && QuranReference.ayahCount(115) == 0
                && QuranReference.ayahCount(Integer.MAX_VALUE) == 0,
            "Invalid surah indices must not be clamped into a valid chapter");

        // Mixed decimal alphabets and separators must not change canonical identity.
        Random random = new Random(872341);
        int[] zeros = { '0', 0x660, 0x6F0, 0x966, 0xFF10 };
        String[] separators = { ":", ",", "،", "/", ".", " ", "\u00a0" };
        for (int sample = 0; sample < 160; sample++) {
            int surah = 1 + random.nextInt(114), ayah = 1 + random.nextInt(QuranReference.ayahCount(surah));
            StringBuilder query = new StringBuilder();
            String left = Integer.toString(surah), right = Integer.toString(ayah);
            for (int at = 0; at < left.length(); at++) query.appendCodePoint(zeros[random.nextInt(zeros.length)] + left.charAt(at) - '0');
            query.append(separators[random.nextInt(separators.length)]);
            for (int at = 0; at < right.length(); at++) query.appendCodePoint(zeros[random.nextInt(zeros.length)] + right.charAt(at) - '0');
            valid(query.toString(), surah, ayah);
        }
        return checks;
    }

    private static void externalVariantLengthBoundaries() {
        // The coordinate map needs metadata only; no source wording is invented for this fixture.
        Ayah ayah = new Ayah(2, 255, "", References.sha256(""), 261);
        SearchEngine engine = new SearchEngine(Collections.singletonList(new SearchEngine.Document(ayah, "")));
        String original = "ordinary unmatched wording";
        String[] oversized = { "Quran" + " ".repeat(260) + "2:255", "2" + " ".repeat(260) + "255" };
        String atLimit = "Quran" + " ".repeat(QuranReference.MAX_CHARS - 10) + "2:255";
        for (SearchEngine.Origin origin : SearchEngine.Origin.values()) {
            for (String query : oversized) {
                check(!QuranReference.parse(query).isReference(),
                    "The original oversized formulation must remain outside reference grammar");
                SearchEngine.Response response = engine.search(original,
                    Collections.singletonList(new SearchEngine.Query(query, origin)), 10);
                check(response.results.stream().noneMatch(result -> result.reference),
                    "Planning manufactured a Quran reference from an oversized " + origin + " formulation");
            }
            for (String query : new String[] { "Quran 2:255", atLimit }) {
                SearchEngine.Response response = engine.search(original,
                    Collections.singletonList(new SearchEngine.Query(query, origin)), 10);
                check(response.results.size() == 1 && response.results.get(0).reference
                        && response.results.get(0).ayah.id.equals(ayah.id),
                    "A valid " + origin + " reference within the inclusive length limit must remain exact");
            }
            for (String query : new String[] { "Quran -2:255", "Quran 2:255.5", original }) {
                SearchEngine.Response response = engine.search(original,
                    Collections.singletonList(new SearchEngine.Query(query, origin)), 10);
                check(response.results.stream().noneMatch(result -> result.reference),
                    "Malformed coordinates and ordinary " + origin + " formulations cannot supply a reference");
            }
            SearchEngine.Response mixed = engine.search(original, Arrays.asList(
                new SearchEngine.Query(oversized[0], origin), new SearchEngine.Query("Quran 2:255", origin)), 10);
            check(mixed.results.size() == 1 && mixed.results.get(0).reference
                    && mixed.results.get(0).ayah.id.equals(ayah.id),
                "An oversized lexical formulation cannot suppress a separate valid " + origin + " reference");
        }
    }

    public static void main(String[] args) throws Exception {
        int total = run();
        // Optional TSV exported from the bundled database: each row has ID, ayah count,
        // and optionally Arabic/roman names. No JVM SQLite or Android dependency is needed.
        if (args.length == 1) {
            int rows = 0;
            for (String line : Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8)) {
                if (line.isEmpty()) continue;
                String[] fields = line.split("\t");
                int surah = Integer.parseInt(fields[0]), count = Integer.parseInt(fields[1]);
                check(surah == ++rows && QuranReference.ayahCount(surah) == count,
                    "Immutable reference count differs from bundled corpus for surah " + surah);
                if (fields.length >= 4) for (int name = 2; name <= 3; name++) {
                    valid("surah " + fields[name] + " ayah " + count, surah, count);
                    valid("ayah " + count + " surah " + fields[name], surah, count);
                    state("surah " + fields[name] + " ayah " + (count + 1), QuranReference.State.INVALID);
                }
            }
            check(rows == 114, "All bundled surahs must be checked");
            total = checks;
        }
        System.out.println("Quran reference grammar, bounds and routing: " + total + " checks passed");
    }
}
