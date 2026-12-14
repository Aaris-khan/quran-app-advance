package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bounded, whole-input Quran coordinates. Never extracts two numbers from remembered prose.
 * Parsing is independent of Android and does not navigate: a valid intermediate keyboard or
 * voice hypothesis must remain a preview until its caller owns a deliberate navigation event.
 */
public final class QuranReference {
    public enum State { NOT_REFERENCE, INCOMPLETE, INVALID, VALID }

    public static final int MAX_CHARS = 256;
    // The immutable bundled Tanzil numbering; checked against the corpus and recitation addresses.
    private static final int[] COUNTS = {
        7,286,200,176,120,165,206,75,129,109,123,111,43,52,99,128,111,110,98,135,
        112,78,118,64,77,227,93,88,69,60,34,30,73,54,45,83,182,88,75,85,54,53,
        89,59,37,35,38,29,18,45,60,49,62,55,78,96,29,22,24,13,14,11,11,18,12,
        12,30,52,52,44,28,28,20,56,40,31,50,40,46,42,29,19,36,25,22,17,19,26,
        30,20,15,21,11,8,8,19,5,8,8,11,11,8,3,9,5,4,7,3,6,3,5,4,5,6
    };
    // Exact Arabic and roman names from the bundled quran.sqlite surah table, in ID order.
    // Only explicit Surah/Ayah syntax may resolve a name; English meanings and guessed
    // transliterations are deliberately absent. Actual-database regressions check every row.
    private static final String[] SURAH_NAMES = {
        "الفاتحة|Al-Faatiha",
        "البقرة|Al-Baqara",
        "آل عمران|Aal-i-Imraan",
        "النساء|An-Nisaa",
        "المائدة|Al-Maaida",
        "الأنعام|Al-An'aam",
        "الأعراف|Al-A'raaf",
        "الأنفال|Al-Anfaal",
        "التوبة|At-Tawba",
        "يونس|Yunus",
        "هود|Hud",
        "يوسف|Yusuf",
        "الرعد|Ar-Ra'd",
        "ابراهيم|Ibrahim",
        "الحجر|Al-Hijr",
        "النحل|An-Nahl",
        "الإسراء|Al-Israa",
        "الكهف|Al-Kahf",
        "مريم|Maryam",
        "طه|Taa-Haa",
        "الأنبياء|Al-Anbiyaa",
        "الحج|Al-Hajj",
        "المؤمنون|Al-Muminoon",
        "النور|An-Noor",
        "الفرقان|Al-Furqaan",
        "الشعراء|Ash-Shu'araa",
        "النمل|An-Naml",
        "القصص|Al-Qasas",
        "العنكبوت|Al-Ankaboot",
        "الروم|Ar-Room",
        "لقمان|Luqman",
        "السجدة|As-Sajda",
        "الأحزاب|Al-Ahzaab",
        "سبإ|Saba",
        "فاطر|Faatir",
        "يس|Yaseen",
        "الصافات|As-Saaffaat",
        "ص|Saad",
        "الزمر|Az-Zumar",
        "غافر|Al-Ghaafir",
        "فصلت|Fussilat",
        "الشورى|Ash-Shura",
        "الزخرف|Az-Zukhruf",
        "الدخان|Ad-Dukhaan",
        "الجاثية|Al-Jaathiya",
        "الأحقاف|Al-Ahqaf",
        "محمد|Muhammad",
        "الفتح|Al-Fath",
        "الحجرات|Al-Hujuraat",
        "ق|Qaaf",
        "الذاريات|Adh-Dhaariyat",
        "الطور|At-Tur",
        "النجم|An-Najm",
        "القمر|Al-Qamar",
        "الرحمن|Ar-Rahmaan",
        "الواقعة|Al-Waaqia",
        "الحديد|Al-Hadid",
        "المجادلة|Al-Mujaadila",
        "الحشر|Al-Hashr",
        "الممتحنة|Al-Mumtahana",
        "الصف|As-Saff",
        "الجمعة|Al-Jumu'a",
        "المنافقون|Al-Munaafiqoon",
        "التغابن|At-Taghaabun",
        "الطلاق|At-Talaaq",
        "التحريم|At-Tahrim",
        "الملك|Al-Mulk",
        "القلم|Al-Qalam",
        "الحاقة|Al-Haaqqa",
        "المعارج|Al-Ma'aarij",
        "نوح|Nooh",
        "الجن|Al-Jinn",
        "المزمل|Al-Muzzammil",
        "المدثر|Al-Muddaththir",
        "القيامة|Al-Qiyaama",
        "الانسان|Al-Insaan",
        "المرسلات|Al-Mursalaat",
        "النبإ|An-Naba",
        "النازعات|An-Naazi'aat",
        "عبس|Abasa",
        "التكوير|At-Takwir",
        "الإنفطار|Al-Infitaar",
        "المطففين|Al-Mutaffifin",
        "الإنشقاق|Al-Inshiqaaq",
        "البروج|Al-Burooj",
        "الطارق|At-Taariq",
        "الأعلى|Al-A'laa",
        "الغاشية|Al-Ghaashiya",
        "الفجر|Al-Fajr",
        "البلد|Al-Balad",
        "الشمس|Ash-Shams",
        "الليل|Al-Lail",
        "الضحى|Ad-Dhuhaa",
        "الشرح|Ash-Sharh",
        "التين|At-Tin",
        "العلق|Al-Alaq",
        "القدر|Al-Qadr",
        "البينة|Al-Bayyina",
        "الزلزلة|Az-Zalzala",
        "العاديات|Al-Aadiyaat",
        "القارعة|Al-Qaari'a",
        "التكاثر|At-Takaathur",
        "العصر|Al-Asr",
        "الهمزة|Al-Humaza",
        "الفيل|Al-Fil",
        "قريش|Quraish",
        "الماعون|Al-Maa'un",
        "الكوثر|Al-Kawthar",
        "الكافرون|Al-Kaafiroon",
        "النصر|An-Nasr",
        "المسد|Al-Masad",
        "الإخلاص|Al-Ikhlaas",
        "الفلق|Al-Falaq",
        "الناس|An-Naas"
    };
    private static final Map<String, Integer> NAMED_SURAHS = namedSurahs();
    /*
     * Hindi cardinal data: Unicode CLDR common/rbnf/hi.xml, blob
     * 91c242574514b6cdbd3534c6d14863282bfa89b6, spellout-cardinal, 0..99 and hundreds.
     * https://github.com/unicode-org/cldr/blob/main/common/rbnf/hi.xml
     * The small explicit spelling aliases below are application additions, not fuzzy matching.
     *
     * Copyright © 1991–2026 Unicode, Inc. Distributed under the Unicode data license:
     * Permission is hereby granted, free of charge, to any person obtaining a copy of data
     * files and any associated documentation (the "Data Files") or software and any associated
     * documentation (the "Software") to deal in the Data Files or Software without restriction,
     * including without limitation the rights to use, copy, modify, merge, publish, distribute,
     * and/or sell copies of the Data Files or Software, and to permit persons to whom the Data
     * Files or Software are furnished to do so, provided that either (a) this copyright and
     * permission notice appear with all copies of the Data Files or Software, or (b) this
     * copyright and permission notice appear in associated Documentation.
     * THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS
     * OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR
     * A PARTICULAR PURPOSE AND NONINFRINGEMENT OF THIRD PARTY RIGHTS. IN NO EVENT SHALL THE
     * COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE BE LIABLE FOR ANY CLAIM, OR ANY
     * SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES, OR ANY DAMAGES WHATSOEVER RESULTING FROM
     * LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER
     * TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
     * FILES OR SOFTWARE. Except as contained in this notice, the name of a copyright holder
     * shall not be used in advertising or otherwise to promote the sale, use or other dealings
     * in these Data Files or Software without prior written authorization of the copyright holder.
     */
    private static final String[] HINDI_CARDINALS = (
        "शून्य एक दो तीन चार पाँच छह सात आठ नौ दस ग्यारह बारह तेरह चौदह पन्द्रह सोलह सत्रह अठारह उन्नीस "
        + "बीस इक्कीस बाईस तेईस चौबीस पच्चीस छब्बीस सत्ताईस अट्ठाईस उनतीस तीस इकतीस बत्तीस तैंतीस चौंतीस पैंतीस छत्तीस सैंतीस अड़तीस उनतालीस "
        + "चालीस इकतालीस बयालीस तैंतालीस चौवालीस पैंतालीस छियालीस सैंतालीस अड़तालीस उनचास पचास इक्यावन बावन तिरेपन चौवन पचपन छप्पन सत्तावन अट्ठावन उनसठ "
        + "साठ इकसठ बासठ तिरेसठ चौंसठ पैंसठ छियासठ सड़सठ अड़सठ उनहत्तर सत्तर इकहत्तर बहत्तर तिहत्तर चौहत्तर पचहत्तर छिहत्तर सतहत्तर अठहत्तर उनासी "
        + "अस्सी इक्यासी बयासी तिरासी चौरासी पचासी छियासी सत्तासी अट्ठासी नवासी नब्बे इक्यानबे बानबे तिरानबे चौरानबे पंचानबे छियानबे सत्तानबे अट्ठानबे निन्यानबे"
    ).split(" ");
    private static final Map<String, Integer> HINDI_NUMBERS = hindiNumbers();
    private static final String HINDI_ATOM = hindiNumberPattern();

    // A service may spell out Hindi/Urdu numbers in Latin or Urdu script.
    // Reuse the closed Hindi cardinal grammar so "do teen" cannot become
    // 23 or an implied pair, and unlabelled prose keeps its original words.
    private static final class SpokenNumbers {
        private static final String[] ROMAN = (
            "sifar ek do teen chaar paanch chhe saat aath nau das gyarah barah terah chaudah pandrah solah satrah atharah unnees "
            + "bees ikkees baais teis chaubees pachchees chhabbees sattaais atthaais untees tees iktees battees taintees chauntees paintees chhattees saintees adtees untaalis "
            + "chaalis iktaalis bayaalis taintaalis chauwaalis paintaalis chhiyaalis saintaalis adtaalis unchaas pachaas ikyavan baavan tirepan chauvan pachpan chhappan sattavan atthavan unsath "
            + "saath iksath baasath tirsath chaunsath painsath chhiyasath sadsath adsath unhattar sattar ikhattar bahattar tihattar chauhattar pachhattar chhihattar satahattar athhattar unaasi "
            + "assi ikyaasi bayaasi tiraasi chauraasi pachaasi chhiyaasi sattaasi atthaasi navaasi nabbe ikyaanve baanve tiraanve chauraanve pachaanve chhiyaanve sattaanve atthaanve ninyaanve"
        ).split(" ");
        private static final String[] URDU = (
            "صفر ایک دو تین چار پانچ چھ سات آٹھ نو دس گیارہ بارہ تیرہ چودہ پندرہ سولہ سترہ اٹھارہ انیس "
            + "بیس اکیس بائیس تئیس چوبیس پچیس چھبیس ستائیس اٹھائیس انتیس تیس اکتیس بتیس تینتیس چونتیس پینتیس چھتیس سینتیس اڑتیس انتالیس "
            + "چالیس اکتالیس بیالیس تینتالیس چوالیس پینتالیس چھیالیس سینتالیس اڑتالیس انچاس پچاس اکیاون باون ترپن چوّن پچپن چھپن ستاون اٹھاون انسٹھ "
            + "ساٹھ اکسٹھ باسٹھ تریسٹھ چونسٹھ پینسٹھ چھیاسٹھ سڑسٹھ اڑسٹھ انہتر ستر اکہتر بہتر تہتر چوہتر پچھتر چھہتر ستتر اٹھتر اناسی "
            + "اسی اکیاسی بیاسی تراسی چوراسی پچاسی چھیاسی ستاسی اٹھاسی نواسی نوے اکانوے بانوے ترانوے چورانوے پچانوے چھیانوے ستانوے اٹھانوے ننانوے"
        ).split(" ");
        private static final Map<String,String> WORDS = spellings();
        private static Map<String,String> spellings() {
            Map<String,String> words = new LinkedHashMap<>();
            if (ROMAN.length != 100 || URDU.length != 100) throw new IllegalStateException("Incomplete cardinals");
            for (int i = 0; i < 100; i++) add(words, i, ROMAN[i], URDU[i]);
            add(words,1,"aik"); add(words,4,"char"); add(words,5,"panch"); add(words,6,"chhah","chay","چھے");
            add(words,11,"gyara"); add(words,12,"bara"); add(words,14,"chauda");
            add(words,15,"pandra"); add(words,19,"unnis"); add(words,20,"bis"); add(words,21,"ikkis");
            add(words,22,"bais"); add(words,23,"teyis"); add(words,24,"chaubis");
            add(words,25,"pachis","pachees","pachchis"); add(words,26,"chhabbis");
            add(words,27,"sattais"); add(words,28,"atthais"); add(words,29,"untis"); add(words,30,"tis");
            add(words,31,"iktis"); add(words,32,"battis"); add(words,36,"chhattis","chattis");
            add(words,40,"chalis"); add(words,50,"pachas"); add(words,52,"bawan"); add(words,53,"tirpan");
            add(words,54,"chauwan"); add(words,56,"chappan"); add(words,66,"chiyasath");
            add(words,86,"chiyasi","chiyassi","chhiyasi"); add(words,90,"nabbey");
            words.put("sau","सौ"); words.put("سو","सौ");
            return Collections.unmodifiableMap(words);
        }
        private static void add(Map<String,String> words,int i,String... forms) {
            String value = Normalizer.normalize(HINDI_CARDINALS[i], Normalizer.Form.NFKC);
            for (String form : forms) {
                String key = form.charAt(0) < 128 ? form : normalize(form);
                String old = words.put(key,value);
                if (old != null && !old.equals(value)) throw new IllegalStateException("Ambiguous cardinal");
            }
        }
    }
    // English voice services can spell out either labeled component. Only canonical
    // cardinals are admitted, never a series of individually spoken digits or prose.
    private static final List<String> SMALL = Arrays.asList(("zero one two three four five six seven eight nine "
        + "ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen").split(" "));
    private static final List<String> TENS = Arrays.asList("twenty thirty forty fifty sixty seventy eighty ninety".split(" "));
    private static final String UNIT = "(?:" + String.join("|", SMALL.subList(1, 10)) + ")";
    private static final String UNDER_HUNDRED = "(?:" + String.join("|", SMALL.subList(1, 20))
        + "|(?:" + String.join("|", TENS) + ")(?:[ -]" + UNIT + ")?)";
    private static final String ENGLISH_VALUE = "(?<![a-z])(?:zero|" + UNIT + " hundred(?: (?:and )?"
        + UNDER_HUNDRED + ")?|" + UNDER_HUNDRED + ")(?![a-z])";
    private static final String LABELED_VALUE = "(?:[0-9]+|(?:(?:[0-9]+|" + HINDI_ATOM
        + ")\\s+)?सौ(?:\\s+(?:[0-9]+|" + HINDI_ATOM + "))?|" + HINDI_ATOM + "|" + ENGLISH_VALUE + ")";
    private static final String SURAH = "(?:surah|sura|surat|chapter|सूरह|सूरा|सूरत|सुरह|सुरा|सुरत|سورة|سوره|سورۃ|سورت|سورہ|السورة)";
    private static final String AYAH = "(?:ayah|aya|ayat|aayah|aayat|verse|आयत|आयात|اية|ايات|ايت|الاية)";
    private static final String NUMBER_WORD = "(?:number|no\\.?|num\\.?|नंबर|नम्बर|संख्या|नं\\.?|رقم|نمبر)";
    private static final String CONNECTOR = "(?:of|in|and|ki|ka|ke|mein|की|का|के|में|और|كي|كا|كے|من|في|و)";
    // A period belongs to an abbreviation ("no.", "नं."), never to a gap before
    // a number. Otherwise a fractional value such as "ayah .5" opens ayah 5.
    private static final String LABEL_GAP = "\\s*[:#]?\\s*";
    private static final String VALUE_GAP = LABEL_GAP + "(?:" + NUMBER_WORD + LABEL_GAP + ")?";
    private static final String BETWEEN = "\\s*(?:[,;/.-]\\s*)?(?:" + CONNECTOR + "\\s*)?";
    // A hyphen immediately before a numeric value is a sign, never a removable separator.
    private static final String BEFORE_VALUE = "\\s*(?:[,;/]\\s*)?(?:" + CONNECTOR + "\\s*)?";
    private static final String SURAH_PART = SURAH + VALUE_GAP + "(" + LABELED_VALUE + ")";
    private static final String AYAH_PART = AYAH + VALUE_GAP + "(" + LABELED_VALUE + ")";
    private static final String NUMERIC_SURAH_PART = SURAH + VALUE_GAP + "([0-9]+)";
    private static final String NUMERIC_AYAH_PART = AYAH + VALUE_GAP + "([0-9]+)";
    private static final String NAME_VALUE = "([\\p{L}\\p{M}][\\p{L}\\p{M}\\s'’‘ʼ\\p{Pd}]{0,80}?)";
    // Optional "no/number" belongs to numeric values; it must not consume "No" from Nooh.
    private static final String NAMED_SURAH_PART = SURAH + LABEL_GAP + NAME_VALUE;
    // Connectors following a name need a word boundary: the final "من" in الرحمن
    // and "in" in Al-Mutaffifin are part of the name, not removable prose.
    private static final String NAME_BETWEEN = "(?:\\s*(?:[,;/.-]\\s*)?|(?:\\s+|\\s*[,;/.-]\\s*)"
        + CONNECTOR + "\\s+)";
    private static final String PAIR_GAP = "\\s*(?:[,/:.]|\\s+)\\s*";
    private static final Pattern PREFIX = Pattern.compile(
        "^(?:quran|qur['’]an|कुरान|क़ुरआन|कुरआन|क़ुरान|قران|القران|q)(?=$|[\\s:#0-9+\\-])\\s*[:#]?\\s*(?:(?:में|mein)\\s+)?");
    private static final Pattern PAIR = Pattern.compile("^([0-9]+)" + PAIR_GAP + "([0-9]+)$");
    private static final Pattern FORWARD = Pattern.compile("^" + SURAH_PART + BETWEEN + AYAH_PART + "$" );
    private static final Pattern REVERSE = Pattern.compile("^" + AYAH_PART + BETWEEN + SURAH_PART + "$" );
    private static final Pattern NUMBER_FIRST = Pattern.compile(
        "^(" + LABELED_VALUE + ")\\s*" + SURAH + BEFORE_VALUE + "(" + LABELED_VALUE + ")\\s*" + AYAH + "$" );
    private static final Pattern NUMBER_FIRST_REVERSE = Pattern.compile(
        "^(" + LABELED_VALUE + ")\\s*" + AYAH + BEFORE_VALUE + "(" + LABELED_VALUE + ")\\s*" + SURAH + "$" );
    private static final Pattern SURAH_PAIR = Pattern.compile("^" + NUMERIC_SURAH_PART + PAIR_GAP + "([0-9]+)$");
    private static final Pattern IMPLICIT_SURAH = Pattern.compile("^([0-9]+)" + BETWEEN + NUMERIC_AYAH_PART + "$" );
    private static final Pattern NAMED_FORWARD = Pattern.compile("^" + NAMED_SURAH_PART + NAME_BETWEEN + AYAH_PART + "$" );
    private static final Pattern NAMED_REVERSE = Pattern.compile("^" + AYAH_PART + BETWEEN + NAMED_SURAH_PART + "$" );
    private static final Pattern NAME_FIRST = Pattern.compile(
        "^" + NAME_VALUE + "\\s*" + SURAH + BEFORE_VALUE + "(" + LABELED_VALUE + ")\\s*" + AYAH + "$" );
    private static final Pattern NAME_FIRST_REVERSE = Pattern.compile(
        "^(" + LABELED_VALUE + ")\\s*" + AYAH + BETWEEN + NAME_VALUE + "\\s*" + SURAH + "$" );
    private static final Pattern PARTIAL_NAMED_SURAH = Pattern.compile(
        "^" + NAMED_SURAH_PART + "(?:" + NAME_BETWEEN + AYAH + VALUE_GAP + ")?$" );
    // These do not infer a number. They only classify closed malformed values after
    // a known exact name, so a sign, decimal or repeated coordinate gets useful help.
    private static final Pattern NAMED_VALUE_SHAPE = Pattern.compile(
        "^" + NAMED_SURAH_PART + NAME_BETWEEN + AYAH + VALUE_GAP + "(.+)$" );
    private static final Pattern REVERSE_NAMED_VALUE_SHAPE = Pattern.compile(
        "^" + AYAH + VALUE_GAP + "(.+?)" + BETWEEN + NAMED_SURAH_PART + "$" );
    private static final Pattern NAME_FIRST_VALUE_SHAPE = Pattern.compile(
        "^" + NAME_VALUE + "\\s*" + SURAH + BEFORE_VALUE + "(.+?)\\s*" + AYAH + "$" );
    private static final Pattern REVERSE_NAME_FIRST_VALUE_SHAPE = Pattern.compile(
        "^(.+?)\\s*" + AYAH + BETWEEN + NAME_VALUE + "\\s*" + SURAH + "$" );
    private static final Pattern PARTIAL_SURAH = Pattern.compile(
        "^" + SURAH_PART + "(?:" + BETWEEN + AYAH + VALUE_GAP + ")?$" );
    private static final Pattern PARTIAL_AYAH = Pattern.compile(
        "^" + AYAH_PART + "(?:" + BETWEEN + SURAH + VALUE_GAP + ")?$" );
    private static final Pattern MISSING_AYAH = Pattern.compile("^([0-9]+)\\s*[,/:.]\\s*$");
    private static final Pattern MISSING_SURAH = Pattern.compile("^[,/:.]\\s*([0-9]+)$");
    private static final Pattern SINGLE_NUMBER = Pattern.compile("^[0-9]+$");
    private static final Pattern NUMERIC_SHAPE = Pattern.compile("^[0-9\\s,:/.+\\-]+$");
    private static final Pattern REFERENCE_WORD = Pattern.compile(
        "^(?:" + SURAH + "|" + AYAH + "|" + NUMBER_WORD + "|" + CONNECTOR + ")$");
    private static final Pattern SURAH_WORD = Pattern.compile("^" + SURAH + "$" );
    private static final Pattern AYAH_WORD = Pattern.compile("^" + AYAH + "$" );
    private static final Pattern CHAPTER_LABEL = Pattern.compile("(?:^|[ ,;:/])" + SURAH + "(?=$|[ ,;:/#0-9])");
    private static final Pattern SPOKEN_WORD = Pattern.compile("[\\p{L}\\p{M}\\p{Nd}]+");
    private static String spokenNumbers(String text) {
        if (!CHAPTER_LABEL.matcher(text).find()) return text;
        Matcher words = SPOKEN_WORD.matcher(text);
        StringBuilder mapped = null;
        int at = 0;
        while (words.find()) {
            String replacement = SpokenNumbers.WORDS.get(words.group());
            if (replacement == null) continue;
            if (mapped == null) mapped = new StringBuilder(text.length());
            mapped.append(text, at, words.start()).append(replacement);
            at = words.end();
        }
        return mapped == null ? text : mapped.append(text, at, text.length()).toString();
    }
    private static final Pattern COMMAND_PREFIX = Pattern.compile(
        "^(?:(?:please\\s+)?(?:show(?:\\s+me)?|open|go\\s+to|find|search(?:\\s+for)?)|कृपया(?:\\s+मुझे)?|मुझे|mujhe|افتح|اعرض(?: لي)?|مجھے)\\s+");
    private static final Pattern COMMAND_SUFFIX = Pattern.compile(
        "\\s+(?:please|दिखाओ|दिखाएं|दिखाएँ|दिखाइए|दिखा दो|खोलो|खोलें|खोलिए|खोल दो|बताओ|बताइए"
        + "|खोजो|खोजें|ढूंढो|ढूँढो|सर्च करो|dikhao|dikha do|kholo|khol do|batao|dhundo|khojo|دكھائيں|دكھاؤ|كھولو)$");
    private static final QuranReference NONE = new QuranReference(State.NOT_REFERENCE, 0, 0);

    public final State state;
    /** Coordinates are meaningful only for VALID; a known incomplete component may also be kept. */
    public final int surah, ayah;
    /** Empty for incomplete, invalid and ordinary text input. */
    public final String canonical;

    private QuranReference(State state, int surah, int ayah) {
        this.state = state;
        this.surah = surah;
        this.ayah = ayah;
        canonical = state == State.VALID ? surah + ":" + ayah : "";
    }

    public boolean isValid() { return state == State.VALID; }
    public boolean isReference() { return state != State.NOT_REFERENCE; }
    public String ayahId() { return isValid() ? "Q:" + canonical : ""; }
    public static int ayahCount(int surah) { return surah < 1 || surah > COUNTS.length ? 0 : COUNTS[surah - 1]; }

    public static QuranReference parse(String raw) {
        // A long remembered passage belongs to text retrieval, never reference regexes or integers.
        if (raw == null || raw.isEmpty() || raw.length() > MAX_CHARS) return NONE;
        String text = normalize(raw);
        if (text.isEmpty()) return NONE;
        QuranReference direct = parseRequest(text);
        if (direct.isValid()) return direct;
        // Copying a complete reference often adds parentheses or sentence punctuation.
        // This is a secondary whole-input parse, never number extraction or repair of an
        // incomplete/signed/decimal coordinate. Failed decoration removal keeps its state.
        String undecorated = undecorate(text);
        if (!undecorated.equals(text)) {
            QuranReference candidate = parseRequest(undecorated);
            if (candidate.isValid()) return candidate;
        }
        return direct;
    }

    /**
     * Optional UI hint, separate from the exact parser and from spoken navigation.
     * Never repair numbers, labels, malformed coordinates or remembered prose.
     * Ambiguity is checked before range validation so a number cannot break a tie.
     */
    public static QuranReference suggestNamedAyah(String raw) {
        if (raw == null || raw.length() > MAX_CHARS || raw.isEmpty()) return NONE;
        String text = stripCommand(undecorate(normalize(raw)));
        Matcher prefix = PREFIX.matcher(text);
        if (prefix.find()) text = text.substring(prefix.end()).trim();
        text = spokenNumbers(text);
        Matcher match = NAMED_FORWARD.matcher(text);
        boolean reverse = !match.matches();
        if (reverse) {
            match = NAMED_REVERSE.matcher(text);
            if (!match.matches()) return NONE;
        }
        String name = match.group(reverse ? 2 : 1);
        if (NAMED_SURAHS.containsKey(nameKey(name))) return NONE;
        int closest = suggestedName(name);
        int verse = number(match.group(reverse ? 1 : 2));
        return closest > 0 && verse > 0 && verse <= ayahCount(closest) ? coordinate(closest, verse) : NONE;
    }

    /** Optional extra row in the Surah list. A spelling match never opens the reader. */
    public static int suggestSurah(String raw) {
        if (raw == null || raw.length() > MAX_CHARS) return 0;
        String text = normalize(raw);
        if (SINGLE_NUMBER.matcher(text).matches()) {
            int id = digits(text);
            return ayahCount(id) > 0 ? id : 0;
        }
        Matcher numbered = SURAH_PART_PATTERN.matcher(spokenNumbers(text));
        if (numbered.matches()) {
            int id = number(numbered.group(1));
            return ayahCount(id) > 0 ? id : 0;
        }
        Matcher title = LIST_NAME.matcher(text);
        if (!title.matches()) return 0;
        String name = title.group(1);
        int exact = namedSurah(name);
        return exact != 0 ? exact : suggestedName(name);
    }

    private static final Pattern SURAH_PART_PATTERN = Pattern.compile(SURAH_PART);
    private static final Pattern LIST_NAME = Pattern.compile("(?:" + SURAH + "\\s+)?" + NAME_VALUE);

    private static int suggestedName(String name) {
        String key = nameKey(name);
        for (String word : TextMatch.tokens(name)) if (TextMatch.negative(word)) return 0;
        // Use the app's existing Hindi transliteration only for a suggestion.
        // Do not drop a mixed-script qualifier while building the comparison key.
        if (key.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.DEVANAGARI))
            key = nameKey(MeaningSearch.romanizeHindi(name)).replace("ph", "f");
        if (key.length() < 4 || key.length() > 24) return 0;
        int closest = 0, best = Integer.MAX_VALUE;
        int budget = key.length() >= 9 ? 2 : key.length() >= 5 ? 1 : 0;
        for (Map.Entry<String,Integer> entry : SuggestionNames.ALL.entrySet()) {
            String candidate = entry.getKey();
            if (Math.abs(candidate.length() - key.length()) > budget
                    || Character.UnicodeScript.of(candidate.codePointAt(0)) != Character.UnicodeScript.of(key.codePointAt(0))) continue;
            int edits = TextMatch.distance(key, candidate, budget);
            if (edits > budget) continue;
            if (edits < best) { best = edits; closest = entry.getValue(); }
            else if (edits == best && closest != entry.getValue()) closest = 0;
        }
        return closest;
    }

    private static final class SuggestionNames {
        static final Map<String,Integer> ALL = build();
        private static Map<String,Integer> build() {
            Map<String,Integer> entries = new LinkedHashMap<>(NAMED_SURAHS);
            for (int i = 0; i < SURAH_NAMES.length; i++) {
                for (String name : SURAH_NAMES[i].split("\\|")) {
                    // A missing definite article can suggest the displayed title.
                    String shortName = name.replaceFirst("^(?:ال|A(?:l|n|r|s|sh|t|th|d|dh|z)-)", "");
                    String key = nameKey(shortName);
                    if (key.length() >= 4) {
                        entries.merge(key, i + 1, (a,b) -> a.equals(b) ? a : 0);
                        String simple = key.replace("ee", "i").replace("aa", "a").replace("oo", "u");
                        if (simple.length() >= 4) entries.merge(simple, i + 1, (a,b) -> a.equals(b) ? a : 0);
                    }
                }
            }
            return Collections.unmodifiableMap(entries);
        }
    }

    private static QuranReference parseRequest(String text) {
        QuranReference direct = parseReference(text);
        if (direct.isReference()) return direct;
        String command = stripCommand(text);
        return command.equals(text) ? NONE : parseReference(command);
    }

    private static String stripCommand(String text) {
        // A closed request wrapper is removable only at the edges of an otherwise whole
        // reference. No embedded-number extraction, negation deletion or prose rewriting.
        Matcher leading = COMMAND_PREFIX.matcher(text);
        String command = leading.find() ? text.substring(leading.end()) : text;
        Matcher trailing = COMMAND_SUFFIX.matcher(command);
        if (trailing.find()) command = command.substring(0, trailing.start());
        return command.trim();
    }

    private static String undecorate(String text) {
        String value = text;
        for (int layer = 0; layer < 4; layer++) {
            int end = value.length();
            while (end > 0 && sentenceEnd(value.charAt(end - 1))) end--;
            value = value.substring(0, end).trim();
            if (value.length() < 2) break;
            char close = closingDecoration(value.charAt(0));
            if (close == 0 || value.charAt(value.length() - 1) != close) break;
            value = value.substring(1, value.length() - 1).trim();
        }
        return value;
    }
    private static boolean sentenceEnd(char value) {
        // Commas, signs and coordinate separators are deliberately not decorations.
        return value == '.' || value == '!' || value == '?' || value == '\u061F'
            || value == '\u0964' || value == '\u0965' || value == '\u3002';
    }
    private static char closingDecoration(char open) {
        switch (open) {
            case '(': return ')'; case '[': return ']'; case '{': return '}';
            case '\"': return '\"'; case '\'': return '\'';
            case '\u2018': return '\u2019'; case '\u201C': return '\u201D';
            case '\u00AB': return '\u00BB';
            default: return 0;
        }
    }

    private static QuranReference parseReference(String text) {
        Matcher prefix = PREFIX.matcher(text);
        boolean explicitQuran = prefix.find();
        if (explicitQuran) {
            text = text.substring(prefix.end()).trim();
            // A copied citation may put the book name outside the brackets.
            if (!text.isEmpty() && closingDecoration(text.charAt(0)) != 0) text = undecorate(text);
        }
        if (text.isEmpty()) return explicitQuran ? incomplete(0, 0) : NONE;

        Matcher match = PAIR.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        text = spokenNumbers(text);
        match = FORWARD.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        match = REVERSE.matcher(text);
        if (match.matches()) return coordinate(match.group(2), match.group(1));
        match = NUMBER_FIRST.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        match = NUMBER_FIRST_REVERSE.matcher(text);
        if (match.matches()) return coordinate(match.group(2), match.group(1));
        match = SURAH_PAIR.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        match = IMPLICIT_SURAH.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        match = NAMED_FORWARD.matcher(text);
        if (match.matches()) {
            QuranReference named = namedCoordinate(match.group(1), match.group(2));
            if (named.isReference()) return named;
        }
        match = NAMED_REVERSE.matcher(text);
        if (match.matches()) {
            QuranReference named = namedCoordinate(match.group(2), match.group(1));
            if (named.isReference()) return named;
        }
        match = NAME_FIRST.matcher(text);
        if (match.matches()) {
            QuranReference named = namedCoordinate(match.group(1), match.group(2));
            if (named.isReference()) return named;
        }
        match = NAME_FIRST_REVERSE.matcher(text);
        if (match.matches()) {
            QuranReference named = namedCoordinate(match.group(2), match.group(1));
            if (named.isReference()) return named;
        }

        match = PARTIAL_SURAH.matcher(text);
        if (match.matches()) return partialSurah(match.group(1));
        match = PARTIAL_AYAH.matcher(text);
        if (match.matches()) return partialAyah(match.group(1));
        match = PARTIAL_NAMED_SURAH.matcher(text);
        if (match.matches()) {
            int surah = namedSurah(match.group(1));
            if (surah != 0) return incomplete(surah, 0);
        }
        match = MISSING_AYAH.matcher(text);
        if (match.matches()) return partialSurah(match.group(1));
        match = MISSING_SURAH.matcher(text);
        if (match.matches()) return partialAyah(match.group(1));
        if (SINGLE_NUMBER.matcher(text).matches()) {
            // A lone number belongs to existing Hadith number routing unless explicitly Quran.
            return explicitQuran ? partialSurah(text) : NONE;
        }
        if (NUMERIC_SHAPE.matcher(text).matches()) {
            // Three spaced single digits are an existing spoken Hadith-number grammar. Only
            // explicit Quran or coordinate punctuation makes malformed numeric input our own.
            if (explicitQuran || hasCoordinatePunctuation(text)) return invalid(0, 0);
            return NONE;
        }
        match = NAMED_VALUE_SHAPE.matcher(text);
        if (match.matches()) {
            QuranReference malformed = malformedNamedValue(match.group(1), match.group(2));
            if (malformed.isReference()) return malformed;
        }
        match = REVERSE_NAMED_VALUE_SHAPE.matcher(text);
        if (match.matches()) {
            QuranReference malformed = malformedNamedValue(match.group(2), match.group(1));
            if (malformed.isReference()) return malformed;
        }
        match = NAME_FIRST_VALUE_SHAPE.matcher(text);
        if (match.matches()) {
            QuranReference malformed = malformedNamedValue(match.group(1), match.group(2));
            if (malformed.isReference()) return malformed;
        }
        match = REVERSE_NAME_FIRST_VALUE_SHAPE.matcher(text);
        if (match.matches()) {
            QuranReference malformed = malformedNamedValue(match.group(2), match.group(1));
            if (malformed.isReference()) return malformed;
        }
        return labeledShape(text);
    }

    private static QuranReference coordinate(String chapter, String verse) {
        return coordinate(number(chapter), number(verse));
    }
    private static QuranReference coordinate(int surah, int ayah) {
        if (ayahCount(surah) == 0 || ayah < 1 || ayah > ayahCount(surah)) return invalid(surah, ayah);
        return new QuranReference(State.VALID, surah, ayah);
    }
    private static QuranReference namedCoordinate(String name, String verse) {
        int surah = namedSurah(name);
        return surah == 0 ? NONE : coordinate(surah, number(verse));
    }
    private static QuranReference malformedNamedValue(String name, String value) {
        int surah = namedSurah(name);
        if (surah == 0) return NONE;
        boolean numberSeen = false;
        for (String token : value.split("[\\s,:/.#;\\-+]+")) {
            if (token.isEmpty()) continue;
            if (!SINGLE_NUMBER.matcher(token).matches() && !HINDI_NUMBERS.containsKey(token)
                    && !token.equals("सौ")) return NONE;
            numberSeen = true;
        }
        // Unknown words (including negation) remain a text query. Never pick one number
        // from malformed input or reinterpret this shape as a valid reference.
        return numberSeen ? invalid(surah, 0) : NONE;
    }
    private static QuranReference partialSurah(String value) {
        int surah = number(value);
        return ayahCount(surah) == 0 ? invalid(surah, 0) : incomplete(surah, 0);
    }
    private static QuranReference partialAyah(String value) {
        int ayah = number(value);
        return ayah < 1 || ayah > 286 ? invalid(0, ayah) : incomplete(0, ayah);
    }
    private static QuranReference incomplete(int surah, int ayah) { return new QuranReference(State.INCOMPLETE, surah, ayah); }
    private static QuranReference invalid(int surah, int ayah) { return new QuranReference(State.INVALID, surah, ayah); }

    private static int number(String value) {
        Integer cardinal = HINDI_NUMBERS.get(value);
        if (cardinal != null) return cardinal;
        if (!value.isEmpty() && value.charAt(0) >= 'a' && value.charAt(0) <= 'z') {
            // ENGLISH_VALUE has already verified order and word boundaries.
            int result = 0;
            for (String part : value.split("[ -]")) {
                if (part.equals("hundred")) result *= 100;
                else if (part.equals("and")) continue;
                else if (SMALL.contains(part)) result += SMALL.indexOf(part);
                else if (TENS.contains(part)) result += (TENS.indexOf(part) + 2) * 10;
                else return 1000;
            }
            return result;
        }
        if (value.indexOf('स') >= 0) {
            String[] parts = value.split(" ");
            int hundredAt = parts[0].equals("सौ") ? 0 : parts.length > 1 && parts[1].equals("सौ") ? 1 : -1;
            if (hundredAt < 0 || parts.length > hundredAt + 2) return 1000;
            int factor = hundredAt == 0 ? 1 : smallNumber(parts[0]);
            int remainder = parts.length == hundredAt + 2 ? smallNumber(parts[hundredAt + 1]) : 0;
            if (factor < 1 || factor > 9 || remainder < 0 || remainder > 99) return 1000;
            return factor * 100 + remainder;
        }
        return digits(value);
    }

    private static int smallNumber(String value) {
        Integer cardinal = HINDI_NUMBERS.get(value);
        return cardinal != null ? cardinal : digits(value);
    }

    private static int digits(String value) {
        int result = 0;
        if (value.isEmpty()) return 1000;
        for (int i = 0; i < value.length(); i++) {
            char digit = value.charAt(i);
            if (digit < '0' || digit > '9') return 1000;
            result = result * 10 + digit - '0';
            // Every valid component is <=286. Sentinel 1000 also keeps large pasted integers
            // bounded without Integer.parseInt overflow or manufacturing a clamped coordinate.
            if (result > 999) return 1000;
        }
        return result;
    }

    private static Map<String, Integer> hindiNumbers() {
        LinkedHashMap<String, Integer> values = new LinkedHashMap<>();
        for (int number = 0; number < HINDI_CARDINALS.length; number++)
            values.put(Normalizer.normalize(HINDI_CARDINALS[number], Normalizer.Form.NFKC), number);
        aliases(values, 5, "पांच"); aliases(values, 6, "छः"); aliases(values, 15, "पंद्रह");
        aliases(values, 27, "सत्ताइस"); aliases(values, 28, "अट्ठाइस"); aliases(values, 31, "इकत्तीस");
        aliases(values, 44, "चवालीस"); aliases(values, 53, "तिरपन"); aliases(values, 63, "तिरसठ");
        aliases(values, 64, "चौसठ"); aliases(values, 79, "उन्नासी");
        aliases(values, 91, "इक्यानवे"); aliases(values, 92, "बानवे", "बयानवे", "बयानबे");
        aliases(values, 93, "तिरानवे"); aliases(values, 94, "चौरानवे");
        aliases(values, 95, "पंचानवे", "पचानवे", "पचानबे"); aliases(values, 96, "छियानवे");
        aliases(values, 97, "सत्तानवे"); aliases(values, 98, "अट्ठानवे"); aliases(values, 99, "निन्यानवे");
        return Collections.unmodifiableMap(values);
    }

    private static void aliases(Map<String, Integer> values, int number, String... words) {
        for (String word : words) values.put(Normalizer.normalize(word, Normalizer.Form.NFKC), number);
    }

    private static String hindiNumberPattern() {
        StringBuilder pattern = new StringBuilder("(?:");
        for (String word : HINDI_NUMBERS.keySet()) {
            if (pattern.length() > 3) pattern.append('|');
            pattern.append(Pattern.quote(word));
        }
        return pattern.append(')').toString();
    }

    private static Map<String, Integer> namedSurahs() {
        LinkedHashMap<String, Integer> names = new LinkedHashMap<>();
        for (int at = 0; at < SURAH_NAMES.length; at++) {
            for (String name : SURAH_NAMES[at].split("\\|")) {
                String key = nameKey(name);
                Integer previous = names.get(key);
                // A future metadata collision must abstain instead of choosing the first ID.
                names.put(key, previous == null || previous == at + 1 ? at + 1 : 0);
            }
        }
        return Collections.unmodifiableMap(names);
    }

    private static int namedSurah(String name) {
        Integer surah = NAMED_SURAHS.get(nameKey(name));
        return surah == null ? 0 : surah;
    }

    private static String nameKey(String name) {
        String source = normalize(name);
        StringBuilder key = new StringBuilder(source.length());
        for (int at = 0; at < source.length();) {
            int cp = source.codePointAt(at); at += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.getType(cp) == Character.DASH_PUNCTUATION
                    || cp == '\'' || cp == 0x2018 || cp == 0x2019 || cp == 0x2BC) continue;
            key.appendCodePoint(cp);
        }
        return key.toString();
    }

    private static boolean hasCoordinatePunctuation(String text) {
        for (int i = 0; i < text.length(); i++) if (",:/.–—-+".indexOf(text.charAt(i)) >= 0) return true;
        return false;
    }

    private static QuranReference labeledShape(String text) {
        // Recognize a partial reference vocabulary, but never delete arbitrary prose around it.
        String separated = text.replaceAll("(?<=[\\p{L}\\p{M}])(?=[0-9])|(?<=[0-9])(?=[\\p{L}\\p{M}])", " ");
        String[] tokens = separated.split("[\\s,:/.#;\\-+]+");
        int surahs = 0, ayahs = 0, numbers = 0;
        for (String token : tokens) {
            if (token.isEmpty()) continue;
            if (SINGLE_NUMBER.matcher(token).matches()) { numbers++; continue; }
            if (HINDI_NUMBERS.containsKey(token) || token.equals("सौ")) { numbers++; continue; }
            if (!REFERENCE_WORD.matcher(token).matches()) return NONE;
            if (SURAH_WORD.matcher(token).matches()) surahs++;
            if (AYAH_WORD.matcher(token).matches()) ayahs++;
        }
        if (surahs == 0 && ayahs == 0) return NONE;
        if (surahs > 1 || ayahs > 1 || numbers >= 2) return invalid(0, 0);
        return incomplete(0, 0);
    }

    private static String normalize(String raw) {
        String source = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder(source.length());
        for (int at = 0; at < source.length();) {
            int cp = source.codePointAt(at); at += Character.charCount(cp);
            if (Arabic.searchMark(cp) || Character.getType(cp) == Character.FORMAT) continue;
            int digit = Character.digit(cp, 10);
            if (digit >= 0) { out.append((char) ('0' + digit)); continue; }
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) { out.append(' '); continue; }
            if (cp == 0x623 || cp == 0x625 || cp == 0x622 || cp == 0x671) cp = 0x627;
            if (cp == 0x6CC) cp = 0x64A;
            if (cp == 0x6A9) cp = 0x643;
            if (cp == 0x60C || cp == 0x3001 || cp == 0xFF64) cp = ',';
            if (cp == 0x2236) cp = ':';
            if (cp == 0x6D4) cp = '.';
            out.appendCodePoint(cp);
        }
        return out.toString().toLowerCase(Locale.ROOT).trim().replaceAll(" +", " ");
    }
}
