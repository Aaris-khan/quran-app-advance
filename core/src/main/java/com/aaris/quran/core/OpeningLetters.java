package com.aaris.quran.core;

/** Arabic dictation may spell out the names of the disconnected opening letters.
 * Match complete names only. Removing arbitrary spaces could swallow a negation. */
public final class OpeningLetters {
    private static final String HEADER = "بسم الله الرحمن الرحيم ";
    private OpeningLetters() {}

    static String key(String spoken) {
        switch (spoken) {
            case "الف لام ميم": case "الف لاميم": case "الفلامميم": case "الفلاميم": return "الم";
            case "الف لام ميم صاد": case "الف لاميم صاد": return "المص";
            case "الف لام ميم را": case "الف لام ميم راء": return "المر";
            case "الف لام را": case "الف لام راء": return "الر";
            case "كاف ها يا عين صاد": case "كاف هاء ياء عين صاد": return "كهيعص";
            case "طا ها": case "طاء هاء": return "طه";
            case "طا سين ميم": case "طاء سين ميم": return "طسم";
            case "طا سين": case "طاء سين": return "طس";
            case "يا سين": case "ياء سين": return "يس";
            case "حا ميم": case "حاء ميم": case "حاميم": return "حم";
            case "عين سين قاف": return "عسق";
            default: return null;
        }
    }

    // Use the original hamza-bearing spelling to keep أَلَمْ distinct
    // from الٓمٓ even though ordinary tolerant search folds them together.
    static int position(Ayah ayah, String key) {
        if (key == null) return -1;
        if ("عسق".equals(key))
            return ayah.surah == 42 && ayah.number == 2 && Arabic.safe(ayah.arabic).equals(key) ? 0 : -1;
        if (ayah.number != 1 || ayah.surah == 1 || ayah.surah == 9) return -1;
        String printed = Arabic.safe(ayah.arabic);
        String start = HEADER + key;
        return printed.equals(start) || printed.startsWith(start + " ") ? 4 : -1;
    }

    static String readerKey(String normalized, boolean firstAyah) {
        if (firstAyah && normalized.startsWith(HEADER)) normalized = normalized.substring(HEADER.length());
        return key(normalized);
    }

    public static int heardAt(Ayah ayah, String normalized) {
        if (ayah.number != 1 && !(ayah.surah == 42 && ayah.number == 2)) return -1;
        return position(ayah, readerKey(normalized, ayah.number == 1));
    }
}
