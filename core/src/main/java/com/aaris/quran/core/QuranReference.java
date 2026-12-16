package com.aaris.quran.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.aaris.quran.core.ReferenceSpeech.*;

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
    private static final Pattern AYAT_AL_KURSI = Pattern.compile(
        "ayat(?:[ -]?(?:ul|al))?[ -]?kurs[iy]"
        + "|आयत(?:ुल| उल| अल)?[ -]?कुर्सी|اية الكرسي|ايت الكرسي|ايت كرسي");
    private static final Pattern PAIR = Pattern.compile("^([0-9]+)" + PAIR_GAP + "([0-9]+)$");
    private static final Pattern FORWARD = Pattern.compile("^" + SURAH_PART + BETWEEN + AYAH_PART + "$" );
    // Indo-Aryan word order also puts the value before its label. Require
    // the possessive and both labels to distinguish this from remembered prose.
    private static final String VERSE_BEFORE_LABEL = " (?:की|ki|كي) (" + LABELED_VALUE
        + ")(?: ?(?:वीं|vi|vin|veen|ويں))? " + AYAH;
    private static final Pattern POSSESSIVE = Pattern.compile("^" + SURAH_PART + VERSE_BEFORE_LABEL + "$");
    private static final Pattern NAMED_POSSESSIVE = Pattern.compile("^" + NAMED_SURAH_PART + VERSE_BEFORE_LABEL + "$");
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
    // Speech providers may attach the ordinal ending to a Roman or Urdu number.
    // Split only the last word before the ayah label. The complete reference grammar
    // still has to prove the chapter, possessive, cardinal and range.
    private static final Pattern JOINED_ORDINAL = Pattern.compile(
        " ([\\p{L}\\p{M}]+)(vi|vin|veen|ويں) " + AYAH + "$");
    private static final Pattern SIMPLE_ORDINAL = Pattern.compile(
        " (?:की|ki|كي) ([\\p{L}\\p{M}]+) " + AYAH + "$");

    private static String spokenNumbers(String text) {
        if (!CHAPTER_LABEL.matcher(text).find()) return text;
        Matcher simple = SIMPLE_ORDINAL.matcher(text);
        if (simple.find()) {
            int value = ordinal(simple.group(1));
            if (value != 0)
                return mapNumberWords(text.substring(0, simple.start(1))) + value + text.substring(simple.end(1));
        }
        Matcher joined = JOINED_ORDINAL.matcher(text);
        if (joined.find()) text = text.substring(0, joined.start(2)) + " " + text.substring(joined.start(2));
        return mapNumberWords(text);
    }

    private static int ordinal(String word) {
        switch (word) {
            case "पहली": case "پہلي": case "pehli": case "pahli": case "pehlee": return 1;
            case "दूसरी": case "دوسري": case "doosri": case "dusri": return 2;
            case "तीसरी": case "تيسري": case "teesri": case "tisri": return 3;
            case "चौथी": case "چوتھي": case "chauthi": case "chouthi": return 4;
            default: return 0;
        }
    }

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
        if (!match.matches()) match = NAMED_POSSESSIVE.matcher(text);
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

    /** A title shortcut may preview a reader action, never infer an ayah number. */
    public static int searchSurah(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_CHARS) return 0;
        String text = stripCommand(undecorate(normalize(raw)));
        Matcher prefix = PREFIX.matcher(text);
        if (prefix.find()) text = text.substring(prefix.end()).trim();
        Matcher numbered = SURAH_PART_PATTERN.matcher(spokenNumbers(text));
        if (numbered.matches()) return suggestSurah(text);
        Matcher title = LIST_NAME.matcher(text);
        if (!title.matches()) return 0;
        String name = title.group(1);
        int exact = namedSurah(name);
        if (exact > 0) return exact;
        // Bare topic words deserve a normal search. Only an explicit label enables a typo hint.
        if (name.equals(text)) return SuggestionNames.ALL.getOrDefault(nameKey(name), 0);
        return suggestedName(name);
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
        // Urdu titles can end in heh goal where the displayed Arabic has ta marbuta.
        // Keep this spelling bridge out of exact citation parsing.
        if (key.endsWith("ہ")) key = key.substring(0, key.length() - 1) + "ة";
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

    private static QuranReference parseReference(String text) {
        Matcher prefix = PREFIX.matcher(text);
        boolean explicitQuran = prefix.find();
        if (explicitQuran) {
            text = text.substring(prefix.end()).trim();
            // A copied citation may put the book name outside the brackets.
            if (!text.isEmpty() && closingDecoration(text.charAt(0)) != 0) text = undecorate(text);
        }
        if (text.isEmpty()) return explicitQuran ? incomplete(0, 0) : NONE;

        // A closed, whole-title lookup only. Never extract a title from surrounding prose.
        if (AYAT_AL_KURSI.matcher(text).matches()) return coordinate(2, 255);
        Matcher match = PAIR.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        text = spokenNumbers(text);
        match = FORWARD.matcher(text);
        if (match.matches()) return coordinate(match.group(1), match.group(2));
        match = POSSESSIVE.matcher(text);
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
        if (!match.matches()) match = NAMED_POSSESSIVE.matcher(text);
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
}
