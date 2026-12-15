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

/** Shared, whole-input grammar for explicitly labeled Quran and Hadith lookups. */
final class ReferenceSpeech {
    private ReferenceSpeech() {}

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
    static final Map<String, Integer> HINDI_NUMBERS = hindiNumbers();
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
    static final String LABELED_VALUE = "(?:[0-9]+|(?:(?:[0-9]+|" + HINDI_ATOM
        + ")\\s+)?सौ(?:\\s+(?:[0-9]+|" + HINDI_ATOM + "))?|" + HINDI_ATOM + "|" + ENGLISH_VALUE + ")";
    private static final Pattern CARDINAL = Pattern.compile(LABELED_VALUE);
    private static final Pattern THOUSAND = Pattern.compile(" (?:thousand|हज़ार|हजार|hazaar|hazar|ہزار)(?: |$)");

    /** One complete number in words, up to 99,999. Digit references keep their own punctuation checks. */
    static int spokenCardinal(String value) {
        if (value.isEmpty() || value.length() > 128 || value.codePoints().anyMatch(Character::isDigit)) return -1;
        String mapped = mapNumberWords(value);
        Matcher scale = THOUSAND.matcher(mapped);
        if (!scale.find()) return positiveGroup(mapped);
        int thousands = positiveGroup(mapped.substring(0, scale.start()));
        if (thousands < 1 || thousands > 99) return -1;
        String rest = mapped.substring(scale.end());
        if (rest.isEmpty()) return thousands * 1000;
        if (rest.startsWith("and ")) rest = rest.substring(4);
        int units = positiveGroup(rest);
        return units < 1 ? -1 : thousands * 1000 + units;
    }

    private static int positiveGroup(String text) {
        if (!CARDINAL.matcher(text).matches() || text.endsWith(" शून्य")) return -1;
        int value = number(text);
        return value > 0 && value < 1000 ? value : -1;
    }

    private static final Pattern SPOKEN_WORD = Pattern.compile("[\\p{L}\\p{M}\\p{Nd}]+");
    static String mapNumberWords(String text) {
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

    static String stripCommand(String text) {
        // A closed request wrapper is removable only at the edges of an otherwise whole
        // reference. No embedded-number extraction, negation deletion or prose rewriting.
        Matcher leading = COMMAND_PREFIX.matcher(text);
        String command = leading.find() ? text.substring(leading.end()) : text;
        Matcher trailing = COMMAND_SUFFIX.matcher(command);
        if (trailing.find()) command = command.substring(0, trailing.start());
        return command.trim();
    }

    static String undecorate(String text) {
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
    static char closingDecoration(char open) {
        switch (open) {
            case '(': return ')'; case '[': return ']'; case '{': return '}';
            case '\"': return '\"'; case '\'': return '\'';
            case '\u2018': return '\u2019'; case '\u201C': return '\u201D';
            case '\u00AB': return '\u00BB';
            default: return 0;
        }
    }

    static int number(String value) {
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

    static int digits(String value) {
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

    static String normalize(String raw) {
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
