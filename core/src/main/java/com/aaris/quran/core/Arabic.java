package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Search shadows only. Never pass any of these strings to the scripture renderer. */
public final class Arabic {
    private static final Pattern SEARCH_SPACES = Pattern.compile("\\s+");
    private Arabic() {}
    public static String safe(String input) {
        // Compatibility shaping/ligatures and copied bidi controls affect retrieval only.
        String text = Normalizer.normalize(input == null ? "" : input, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            if (searchMark(cp) || type == Character.FORMAT) return;
            if (cp == 0x671) cp = 0x627;
            int digit=Character.digit(cp,10);if(digit>=0)cp='0'+digit;
            if (Character.isLetterOrDigit(cp) || type == Character.NON_SPACING_MARK ||
                type == Character.COMBINING_SPACING_MARK) out.appendCodePoint(Character.toLowerCase(cp));
            else out.append(' ');
        });
        return SEARCH_SPACES.matcher(out.toString().trim()).replaceAll(" ");
    }
    static boolean searchMark(int cp) {
        return (cp >= 0x610 && cp <= 0x61A) || (cp >= 0x64B && cp <= 0x65F) || cp == 0x670 ||
            (cp >= 0x6D6 && cp <= 0x6ED) || (cp >= 0x8D3 && cp <= 0x8FF) ||
            (cp >= 0x898 && cp <= 0x89F) || cp == 0x640;
    }
    public static String tolerant(String input) {
        return safe(input).replace('أ','ا').replace('إ','ا').replace('آ','ا')
            .replace('ى','ي').replace('ی','ي').replace('ک','ك');
        // Deliberately do not collapse ta marbuta to ha or delete negation.
    }

    /** Ordinary spelling of source-attested long vowels, for matching only.
     * A dagger alif over a maqsura marks one long vowel. With a suffix it
     * can be written as alif (أَلْهَىٰكُمُ → ألهاكم), while a final maqsura
     * stays in place (عَلَىٰ → على). Never add a second letter in either case.
     * Return a separate normalized key, never an offset into the source. */
    public static String expandedAlif(String original) {
        if (original.indexOf('\u0670') < 0) return tolerant(original);
        StringBuilder spelling = new StringBuilder(original.length());
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            // In the printed ـوٰة ending the waw carries the long vowel
            // (الصَّلَوٰة → الصلاة). Replacing just the mark adds a spurious
            // consonant. Never apply this fold to an unmarked waw.
            if (c == 'و' && original.startsWith("وٰة", i)) {
                c = 'ا';
                i++;
            } else if (c == 'ى' && i + 1 < original.length() && original.charAt(i + 1) == '\u0670') {
                i++;
                int next = i + 1;
                while (next < original.length() && searchMark(original.charAt(next))) next++;
                if (next < original.length() && Character.isLetter(original.charAt(next))) c = 'ا';
            } else if (c == '\u0670') c = 'ا';
            // A small ya after kasra on initial hamza is pronounced in
            // إِۦلَٰفِهِمْ. Never expand marks on a possessive suffix.
            else if (c == '\u06e6' && i >= 2 && original.charAt(i-2) == 'إ'
                    && original.charAt(i-1) == '\u0650') c = 'ي';
            spelling.append(c);
        }
        return tolerant(spelling.toString());
    }
    public static List<String> tokens(String text) {
        String s = safe(text);
        return s.isEmpty() ? Collections.emptyList() : Arrays.asList(s.split(" "));
    }
    /** Fold Latin pronunciation accents only; Hindi/Urdu vowel signs keep their meaning. */
    public static String glossSearch(String input) {
        String decomposed=Normalizer.normalize(input==null?"":input,Normalizer.Form.NFD);
        StringBuilder out=new StringBuilder();boolean latin=false;
        for(int offset=0;offset<decomposed.length();) {
            int cp=decomposed.codePointAt(offset);offset+=Character.charCount(cp);
            int type=Character.getType(cp);
            boolean mark=type==Character.NON_SPACING_MARK||type==Character.COMBINING_SPACING_MARK;
            if(mark&&latin)continue;
            if(!mark)latin=Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN;
            out.appendCodePoint(cp);
        }
        return tolerant(Normalizer.normalize(out,Normalizer.Form.NFC));
    }
    public static boolean hasArabic(String text) {
        return text.codePoints().anyMatch(c -> c >= 0x620 && c <= 0x6ff);
    }
    private static final String[] LIGHT_PREFIXES={
        "وبال","فبال","وال","فال","بال","كال","ولل","فلل","ال","لل","و","ف","ب","ك","ل","س"
    };
    private static final String[] LIGHT_SUFFIXES={"كما","هما","كم","كن","هم","هن","نا","ها","ه","ك","ي"};

    /**
     * Conservative Arabic retrieval shadows for attached conjunctions/prepositions/articles and
     * common pronominal suffixes. This is deliberately much lighter than root stemming so unrelated
     * words from the same triliteral root are not conflated.
     */
    public static Set<String> lightForms(String token) {
        String value=tolerant(token).replace(" ","");
        LinkedHashSet<String> out=new LinkedHashSet<>();
        if(value.isEmpty()){return out;}
        out.add(value);
        if(!hasArabic(value))return out;
        List<String> first=new ArrayList<>();first.add(value);
        int valueLength=value.codePointCount(0,value.length());
        for(String prefix:LIGHT_PREFIXES)if(value.startsWith(prefix)){
            int prefixLength=prefix.codePointCount(0,prefix.length());
            // Single-letter clitics are productive, but stripping them from short lexical words
            // (for example سعيد -> عيد) creates avoidable false positives.
            if(prefixLength==1&&valueLength<5)continue;
            String stem=value.substring(prefix.length());
            if(stem.codePointCount(0,stem.length())>=3){out.add(stem);first.add(stem);}
        }
        for(String form:first)for(String suffix:LIGHT_SUFFIXES)if(form.endsWith(suffix)&&form.length()>suffix.length()){
            int formLength=form.codePointCount(0,form.length());
            int suffixLength=suffix.codePointCount(0,suffix.length());
            if(suffixLength==1&&formLength<5)continue;
            String stem=form.substring(0,form.length()-suffix.length());
            if(stem.codePointCount(0,stem.length())>=3)out.add(stem);
        }
        return out;
    }
    public static boolean lightFormRelated(String a,String b) {
        if(a==null||b==null)return false;
        Set<String> left=lightForms(a),right=lightForms(b);
        if(left.isEmpty()||right.isEmpty())return false;
        for(String form:left)if(right.contains(form))return true;
        return false;
    }

    public static String asciiDigits(String input) {
        StringBuilder b = new StringBuilder();
        input.codePoints().forEach(c -> { int d = Character.digit(c, 10); if (d >= 0) b.append(d); else b.appendCodePoint(c); });
        return b.toString();
    }
    public static Set<String> trigrams(String input) {
        String text = "^" + input + "$";
        Set<String> set = new HashSet<>();
        if (text.length() < 3) { set.add(text); return set; }
        for (int i = 0; i + 3 <= text.length(); i++) set.add(text.substring(i, i+3));
        return set;
    }
    public static int editDistance(String a, String b, int limit) {
        if (Math.abs(a.length()-b.length()) > limit) return limit+1;
        int[] prev = new int[b.length()+1], next = new int[b.length()+1];
        for (int j=0;j<prev.length;j++) prev[j]=j;
        for (int i=1;i<=a.length();i++) {
            next[0]=i; int minimum=i;
            for (int j=1;j<=b.length();j++) {
                next[j]=Math.min(Math.min(next[j-1]+1,prev[j]+1),prev[j-1]+(a.charAt(i-1)==b.charAt(j-1)?0:1));
                minimum=Math.min(minimum,next[j]);
            }
            if (minimum>limit) return limit+1;
            int[] swap=prev;prev=next;next=swap;
        }
        return prev[b.length()];
    }
}
