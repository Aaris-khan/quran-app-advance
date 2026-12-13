package com.aaris.quran;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;

/** Host-side check against the generated Android database. No emulator or network required. */
public final class HadithHindiCheck {
    private static void require(boolean test) {
        if (!test) throw new AssertionError();
    }

    private static void expect(HadithHindi row, int position, String hindi) {
        var source = row.source.get(position - 1);
        var linked = row.paired(source, true);
        if (linked.size() != 1 || !linked.get(0).read(row.hindi).equals(hindi)) {
            throw new AssertionError("Arabic position " + position + " (" + source.read(row.arabic)
                    + ") expected " + hindi + ", found " + row.meaning(linked));
        }
        require(row.paired(linked.get(0), false).equals(java.util.List.of(source)));
    }

    private static void expectMeaning(HadithHindi row, int position, String text) {
        var linked = row.paired(row.source.get(position - 1), true);
        require(row.meaning(linked).contains(text));
        for (var piece : linked) {
            require(row.hindiGroup(piece).equals(linked));
            require(row.paired(piece, false).equals(java.util.List.of(row.source.get(position - 1))));
        }
    }

    private static void expectExactMeaning(HadithHindi row, int position, String meaning) {
        var linked = row.paired(row.source.get(position - 1), true);
        require(row.meaning(linked).equals(meaning));
    }

    private static void expectSharedPair(HadithHindi row, int first, String meaning) {
        var pair = row.source.subList(first - 1, first + 1);
        var linked = row.paired(pair.get(0), true);
        require(linked.size() == 2 && linked.equals(row.paired(pair.get(1), true)));
        require(row.meaning(linked).equals(meaning));
        for (var piece : linked) require(row.paired(piece, false).equals(pair));
    }

    private static void reject(HadithHindiPack pack, byte[] bytes) throws Exception {
        try {
            pack.install(new ByteArrayInputStream(bytes));
            throw new AssertionError("Accepted corrupt bytes");
        } catch (IOException expected) {
            // The previous verified installation must survive this failure.
        }
    }

    public static void main(String[] args) throws Exception {
        File cache = new File(args[0]);
        boolean download = args.length == 2 && "--download".equals(args[1]);
        boolean[] supported = new boolean[7009];
        for (var volume : HadithHindiPack.VOLUMES) {
            checkVolume(cache, volume, download);
            for (int n = volume.first; n < volume.first + volume.count; n++) {
                require(n > 0 && !supported[n]);
                supported[n] = true;
            }
        }
        for (int n = 0; n < supported.length; n++)
            require(HadithHindiPack.supports(HadithHindi.PREFIX + n) == supported[n]);
        for (int n = 1; n < supported.length; n++) require(supported[n]);
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "01001"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "04000"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "7009"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "06001"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "07008"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "05000"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "03000"));
        require(!HadithHindiPack.supports(HadithHindi.PREFIX + "02001"));
    }

    private static void checkVolume(File cache, HadithHindiPack.Volume volume, boolean download) throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of(volume.path));
        HadithHindiPack pack = new HadithHindiPack(cache, volume);
        String first = HadithHindi.PREFIX + volume.first;
        require(pack.open(first, "") == null);
        require(!HadithHindiPack.supports("H:muslim:open-hadith-data-1515f6cba21e:0:1"));
        require(!HadithHindiPack.supports("H:bukhari:other:0:1"));
        require(!HadithHindiPack.supports(first + "0000"));
        if (download) {
            HadithHindiDownload.download(pack);
        } else {
            pack.install(new ByteArrayInputStream(bytes));
        }
        reject(pack, Arrays.copyOf(bytes, bytes.length - 1));
        reject(pack, Arrays.copyOf(bytes, bytes.length + 1));
        bytes[10] ^= 1;
        reject(pack, bytes);
        pack = new HadithHindiPack(cache, volume);
        try {
            pack.open(first, "different source");
            throw new AssertionError("Accepted changed source");
        } catch (IOException expected) { /* Correct edition but different wording. */ }

        int count = 0, words = 0, pieces = 0, glosses = 0;
        try (var db = DriverManager.getConnection("jdbc:sqlite:file:app/src/main/assets/hadith.sqlite?mode=ro");
             var query = db.prepareStatement("SELECT arabic FROM hadith WHERE id=?")) {
            for (int n = volume.first; n < volume.first + volume.count; n++) {
                String id = HadithHindi.PREFIX + n;
                query.setString(1, id);
                try (var result = query.executeQuery()) {
                    require(result.next());
                    String ar = result.getString(1);
                    HadithHindi row = pack.open(id, ar);
                    require(HadithHindiPack.supports(id) && HadithHindiPack.volumeFor(n) == volume);
                    require(row != null && row.arabic.equals(ar));
                    count++;
                    for (var word : row.source) {
                        var matches = row.paired(word, true);
                        require(!matches.isEmpty() && !row.meaning(matches).isBlank());
                        for (var part : matches) require(row.paired(part, false).contains(word));
                        words++;
                    }
                    for (var piece : row.translation) {
                        require(row.paired(piece, false).size() == piece.words.length);
                        var group = row.hindiGroup(piece);
                        require(group.contains(piece) && !row.meaning(group).isBlank());
                        for (var sibling : group) require(Arrays.equals(sibling.words, piece.words));
                        if (!piece.gloss.isEmpty()) glosses++;
                        pieces++;
                    }
                    if (n == 1) {
                        var messenger = row.paired(row.source.get(39), true);
                        require(messenger.size() == 2 && messenger.get(1).read(row.hindi).equals("को"));
                        var blessing = row.paired(row.source.get(44), true);
                        require(blessing.size() == 1 && blessing.get(0).read(row.hindi).equals("और सलामती दे"));
                        require(row.paired(row.source.get(47), true).get(0).read(row.hindi).contains("कामों"));
                        require(row.paired(row.source.get(48), true).get(0).read(row.hindi).contains("नीयतों"));
                        require(row.meaning(row.paired(row.source.get(48), true)).contains("इरादा"));
                        var firstHeard = row.paired(row.source.get(28), true);
                        var nextHeard = row.paired(row.source.get(38), true);
                        require(firstHeard.size() == 2 && nextHeard.size() == 2);
                        require(row.hindiGroup(firstHeard.get(1)).equals(firstHeard));
                        require(firstHeard.get(1).end < nextHeard.get(0).start);
                        require(row.paired(firstHeard.get(1), false).get(0).words[0] == 29);
                    }
                    if (n == 76) {
                        var heard = row.paired(row.source.get(66), true);
                        require(heard.size() == 2 && heard.get(1).read(row.hindi).equals("सुना है"));
                        require(!row.hindi.contains("रास्ता रास्ता"));
                    }
                    if (n == 358) {
                        expect(row, 168, "सिवा");
                        expect(row, 169, "आपके");
                    }
                    if (n == 462) expect(row, 272, "रात के");
                    if (n == 542) expect(row, 46, "के बीच");
                    if (n == 702) {
                        expect(row, 33, "बीच");
                        expect(row, 35, "और");
                    }
                    if (n == 837) {
                        expect(row, 82, "आपने");
                        expect(row, 87, "कही थी");
                    }
                    if (n == 947) expect(row, 31, "लेकिन");
                    if (n == 1000) {
                        expect(row, 42, "नहीं");
                        var eclipse = row.paired(row.source.get(42), true);
                        require(eclipse.size() == 3 && eclipse.get(1).read(row.hindi).equals("ग्रहण"));
                        require(row.hindiGroup(eclipse.get(2)).equals(eclipse));
                        require(row.paired(row.source.get(36), true).get(0).read(row.hindi).contains("चाँद"));
                    }
                    if (n == 1001) {
                        expect(row, 23, "ग्रहण लगा");
                        expect(row, 24, "सूरज को");
                    }
                    if (n == 1002) {
                        expect(row, 51, "नहीं");
                        var eclipse = row.paired(row.source.get(51), true);
                        require(eclipse.size() == 2 && eclipse.get(0).read(row.hindi).equals("ग्रहण")
                                && eclipse.get(1).read(row.hindi).equals("लगता"));
                        require(row.hindiGroup(eclipse.get(1)).equals(eclipse));
                    }
                    // In all three narrations ما يجد negates finding room to prostrate.
                    if (n == 1013 || n == 1014 || n == 1017) {
                        int position = n == 1013 ? 33 : n == 1014 ? 35 : 37;
                        expect(row, position, "नहीं");
                        expect(row, position + 1, "मिलती");
                        require(row.hindi.contains("नहीं मिलती"));
                    }
                    // The same spelling can refer to a narrator or to a religious practice.
                    if (n == 1017 || n == 1086 || n == 1343 || n == 1965) {
                        expectMeaning(row, 2, "सुनाने वाले का नाम");
                    }
                    if (n == 1018) {
                        // Each occurrence of nineteen links to its own two Arabic words.
                        for (int index : new int[]{26, 32}) {
                            var phrase = row.paired(row.source.get(index), true);
                            require(phrase.size() == 1 && phrase.get(0).read(row.hindi).equals("उन्नीस दिन"));
                            require(row.paired(phrase.get(0), false).equals(row.source.subList(index, index + 2)));
                        }
                    }
                    if (n == 1043) expect(row, 43, "और इशा को");
                    if (n == 1102) expect(row, 45, "और इशा");
                    if (n == 1336) {
                        expect(row, 33, "बिना");
                        expect(row, 34, "बर्बादी किए");
                    }
                    if (n == 1353) expectMeaning(row, 26, "मदद करना");
                    if (n == 1362) {
                        expect(row, 153, "चालीस");
                        expect(row, 189, "चालीस से");
                        expect(row, 227, "चालीस");
                    }
                    if (n == 1368) expectMeaning(row, 130, "मैंने सुन लिया है");
                    if (n == 1410) {
                        for (int position : new int[]{36, 40, 44, 48, 52}) expect(row, position, "एक सा");
                    }
                    if (n == 1443) expectMeaning(row, 65, "मिना");
                    if (n == 1465) expectMeaning(row, 7, "अबू जमरा हदीस सुनाने वाले");
                    if (n == 1473) expect(row, 60, "सईद को");
                    if (n == 1483) {
                        expectMeaning(row, 63, "ज़ुबैर को");
                        expect(row, 73, "ज़ुबैर के पास");
                    }
                    if (n == 1524) expect(row, 37, "ज़ुबैर को");
                    if (n == 1534) {
                        require(row.meaning(row.paired(row.source.get(139), true)).contains("सफ़ा और मरवा"));
                        require(row.meaning(row.paired(row.source.get(187), true)).contains("काबा"));
                    }
                    if (n == 1565) expectMeaning(row, 28, "मुज़दलिफ़ा");
                    if (n == 1575) expectMeaning(row, 11, "अबू जमरा हदीस सुनाने वाले");
                    if (n == 1607) {
                        for (int position : new int[]{33, 41, 49}) {
                            expect(row, position, "नहीं");
                            expect(row, position + 1, "कोई हरज");
                        }
                    }
                    if (n == 1749) {
                        expect(row, 49, "मना होगा");
                        require(row.meaning(row.paired(row.source.get(48), true)).contains("दाख़िल होना मना"));
                    }
                    if (n == 1770) expect(row, 36, "नहीं");
                    if (n == 1871) {
                        expect(row, 12, "अब्द");
                        expect(row, 13, "क़ारी");
                    }
                    if (n == 2000) {
                        expect(row, 35, "मुनाबज़ा के सौदे");
                        expect(row, 51, "मुलामसा के सौदे");
                        expect(row, 52, "मुलामसा का मतलब है");
                        expect(row, 55, "न");
                    }
                    if (n == 2002) {
                        expect(row, 32, "मुलामसा");
                        expect(row, 33, "और मुनाबज़ा");
                        require(row.meaning(row.paired(row.source.get(31), true)).contains("छूते"));
                    }
                    if (n == 2002) expect(row, 11, "हब्बान");
                    if (n == 2025 || n == 2028) {
                        int firstExchange = n == 2025 ? 29 : 63;
                        for (int pos = firstExchange; pos < row.source.size(); pos += 6) {
                            expect(row, pos, "उसी वक़्त दिया");
                            expectMeaning(row, pos, "हाथों-हाथ");
                            expectMeaning(row, pos + 1, "और लिया न जाए");
                        }
                    }
                    if (n == 2032) {
                        require(row.meaning(row.paired(row.source.get(16), true)).contains("नाम"));
                        require(row.meaning(row.paired(row.source.get(31), true)).contains("सिक्का"));
                        for (var word : row.source) {
                            if (word.read(ar).equals("مِنْ")) require(row.meaning(row.paired(word, true)).equals("से"));
                        }
                    }
                    if (n == 2059) {
                        var said = row.paired(row.source.get(14), true);
                        require(said.size() == 2 && said.get(0).read(row.hindi).equals("ने")
                                && said.get(1).read(row.hindi).equals("कहा"));
                        require(row.hindiGroup(said.get(1)).equals(said));
                    }
                    if (n == 2100) {
                        expect(row, 30, "ख़ज़ांची");
                        expect(row, 31, "ईमानदार");
                    }
                    if (n == 2106) expect(row, 25, "कुछ और जोड़ते हैं");
                    if (n == 2178) {
                        expect(row, 48, "नहीं");
                        expectMeaning(row, 53, "न होती");
                        expect(row, 56, "न");
                    }
                    if (n == 2042) expect(row, 14, "बुशैर");
                    if (n == 2184) expect(row, 10, "हसीन");
                    if (n == 2186) expectMeaning(row, 81, "मैंने");
                    if (n == 2209) {
                        expect(row, 15, "बुशैर");
                        expect(row, 57, "बुशैर ने");
                    }
                    if (n == 2288) {
                        expect(row, 59, "सचमुच सही रुख़ से हट गए हैं");
                        expect(row, 100, "सचमुच सही रुख़ से हट गए हैं");
                    }
                    if (n == 2290) expect(row, 5, "अक़ील");
                    if (n == 2317) {
                        for (int pos : new int[]{25, 33, 59}) {
                            var hands = row.paired(row.source.get(pos - 1), true);
                            require(hands.size() == 1 && hands.get(0).read(row.hindi).contains("हाथों-हाथ"));
                            require(row.paired(hands.get(0), false).equals(row.source.subList(pos - 1, pos + 1)));
                        }
                    }
                    if (n == 2373 || n == 2376) {
                        expect(row, 62, "अल्लाह के");
                        var messenger = row.paired(row.source.get(60), true);
                        require(messenger.size() == 2 && messenger.get(0).read(row.hindi).equals("रसूल")
                                && messenger.get(1).read(row.hindi).equals("से"));
                    }
                    if (n == 2443) {
                        expect(row, 109, "मेरे घर");
                        expect(row, 108, "वालों के");
                    }
                    if (n == 2377) expect(row, 11, "मेरे पिता");
                    if (n == 2458 || n == 2714) expect(row, 12, "अबीदा");
                    if (n == 2476) expect(row, 77, "उसने दी थी");
                    if (n == 2479) expect(row, 31, "उसने वह क़ीमत दी थी");
                    if (n == 2537) expect(row, 95, "तुम्हें लंबी उम्र दे");
                    if (n == 2539) expect(row, 47, "तुम्हें इस बीमारी से शिफ़ा देगा");
                    if (n == 2652 || n == 2662 || n == 2713 || n == 2815) {
                        int pos = n == 2652 ? 88 : n == 2662 ? 71 : n == 2713 ? 91 : 56;
                        expect(row, pos, "पोता हूँ");
                        expectMeaning(row, pos, "दादा");
                    }
                    if (n == 2668) expect(row, 43, "नवासी को");
                    if (n == 2669 || n == 2670) expect(row, n == 2669 ? 15 : 12, "रुबय्यिअ");
                    if (n == 2757) expect(row, 47, "हम उन दोनों को बाँध सकें");
                    if (n == 2818) expect(row, 315, "उन्होंने उन्हें नमाज़ पढ़ने दी");
                    if (n == 2891) expect(row, 31, "कोई और चीज़ न");
                    if (n == 2926) expect(row, 41, "उनकी बस्ती के बारे में");
                    if (n == 2945) expect(row, 118, "वह");
                    if (n >= 2962 && n <= 2965) {
                        int pos = new int[]{46, 44, 101, 32}[n - 2962];
                        expect(row, pos - 1, "और न");
                        expect(row, pos, "किसी के पैदा होने से");
                    }
                    if (n == 2875) expect(row, 23, "की ओर");
                    if (n == 2605 || n == 2635 || n == 2761 || n == 2805 || n == 2893)
                        expectMeaning(row, 2, "सुनाने वाले का नाम");
                    if (n == 2643) expect(row, 13, "उबय्य");
                    if (n == 2661) expectMeaning(row, 32, "दान");
                    if (n == 2934) {
                        expect(row, 70, "नबी");
                        expect(row, 71, "रहमत भेजे");
                        expectMeaning(row, 72, "अल्लाह");
                        expect(row, 73, "उन पर");
                        expectMeaning(row, 74, "और सलामती दे");
                    }
                    if (n == 2982) {
                        for (int pos : new int[]{61, 64, 67, 70, 73}) {
                            expect(row, pos, "मैंने नमाज़ पढ़ी");
                            expect(row, pos + 1, "उनके साथ");
                        }
                    }
                    if (n == 2999) {
                        expect(row, 71, "मुझे चादर ओढ़ा दो");
                        expect(row, 72, "मुझे चादर ओढ़ा दो");
                    }
                    if (n == 3000) {
                        int previous = -1;
                        for (int pos : new int[]{44, 57, 68}) {
                            expectMeaning(row, pos, "मैंने देखा");
                            var pair = row.paired(row.source.get(pos - 1), true);
                            require(pair.size() == 2 && previous < pair.get(0).start);
                            previous = pair.get(1).end;
                        }
                        expectMeaning(row, 69, "दरबान फ़रिश्ते");
                        expect(row, 72, "और दज्जाल को");
                        expect(row, 98, "दज्जाल");
                    }
                    if (n == 2529) {
                        for (int pos : new int[]{1425, 1527, 1822}) expect(row, pos, "बसीर");
                        expect(row, 1851, "हदीस");
                    }
                    if (n == 2562) {
                        expect(row, 58, "नेकी");
                        expect(row, 75, "नेकी");
                    }
                    if (n == 2467) {
                        for (int pos : new int[]{19, 1229, 1231}) expect(row, pos, "उरवा");
                        for (int pos : new int[]{1238, 1258}) expect(row, pos, "इसी तरह बताया");
                    }
                    if (n == 2150) {
                        expect(row, 55, "नेकी");
                        expect(row, 82, "नेकी");
                    }
                    if (n == 2127) {
                        for (int pos : new int[]{35, 59, 86}) {
                            expect(row, pos, "क़र्ज़ है");
                            var linked = row.paired(row.source.get(pos - 1), true);
                            require(row.hindiGroup(linked.get(0)).equals(linked));
                        }
                    }
                    if (n == 3001) {
                        expect(row, 48, "जहन्नम");
                        expect(row, 51, "जहन्नम");
                    }
                    if (n == 3004) {
                        expect(row, 37, "तीस");
                        expect(row, 58, "साठ");
                    }
                    if (n == 3034) {
                        expect(row, 34, "किसने");
                        expect(row, 37, "किसने");
                        expect(row, 42, "किसने");
                    }
                    // Distinguish personal names from charity and Quran reciters.
                    switch (n) {
                        case 3062, 3180, 3364, 3463, 3877, 3950 -> expectMeaning(row, 2, "सदक़ा हदीस बयान");
                        case 3388 -> expectMeaning(row, 6, "सदक़ा हदीस बयान");
                        case 3468 -> expectMeaning(row, 5, "सदक़ा हदीस बयान");
                        case 3531 -> expectMeaning(row, 34, "सदक़ा हदीस बयान");
                        case 3435 -> expectMeaning(row, 71, "दी गई मदद");
                        case 3511 -> expectMeaning(row, 10, "क़ुर्राह एक व्यक्ति");
                        case 3624 -> expectMeaning(row, 12, "क़ुर्राह एक व्यक्ति");
                        case 3647 -> expectMeaning(row, 6, "क़ुर्राह एक व्यक्ति");
                        case 3774, 3945 -> expectMeaning(row, 9, "क़ुर्राह एक व्यक्ति");
                        case 3838 -> expectMeaning(row, 51, "क़ुर्राह एक व्यक्ति");
                        case 3915 -> expectMeaning(row, 4, "क़ुर्राह एक व्यक्ति");
                        case 3781 -> expectMeaning(row, 42, "क़ुरआन पढ़ने वाले लोग");
                    }
                    if (n == 3113 || n == 3114) {
                        int firstPrayer = n == 3113 ? 819 : 423;
                        int secondPrayer = n == 3113 ? 835 : 447;
                        expect(row, firstPrayer, "क़बूल कर");
                        expect(row, secondPrayer, "क़बूल कर");
                        var firstLink = row.paired(row.source.get(firstPrayer - 1), true).get(0);
                        var secondLink = row.paired(row.source.get(secondPrayer - 1), true).get(0);
                        require(firstLink.end < secondLink.start);
                        require(!row.hindiGroup(firstLink).contains(secondLink));
                    }
                    if (n == 3162) {
                        for (int pos : new int[]{38, 52}) {
                            expectMeaning(row, pos, "बढ़कर चुनना");
                            expect(row, pos + 2, "पर");
                        }
                    }
                    if (n == 3165) {
                        expect(row, 41, "ज़रूर रोज़ा रखूँगा");
                        expect(row, 59, "ज़रूर रोज़ा रखूँगा");
                        expect(row, 43, "ज़रूर नमाज़ पढ़ूँगा");
                        expect(row, 61, "ज़रूर नमाज़ पढ़ूँगा");
                    }
                    if (n == 3200) {
                        for (int i : new int[]{55, 63, 77, 88})
                            expect(row, i, i == 55 ? "एक क़ीरात मिलेगा" : "एक क़ीरात");
                        expect(row, 102, "दो क़ीरात");
                        expect(row, 115, "दो क़ीरात");
                    }
                    if (n == 3217) {
                        expect(row, 22, "उन्होंने कहा");
                    }
                    if (n == 3233) {
                        expect(row, 7, "कुलैब ने");
                    }
                    if (n == 3242) {
                        expect(row, 41, "अशजा");
                        expect(row, 42, "और ग़िफ़ार");
                    }
                    if (n == 3250) {
                        expect(row, 33, "ग़िफ़ार");
                        expect(row, 34, "और अशजा");
                    }
                    if (n == 3311 || n == 3312) {
                        int tens = n == 3311 ? 79 : 19;
                        var firstDigit = row.paired(row.source.get(tens - 1), true);
                        require(firstDigit.size() == 1);
                        require(firstDigit.equals(row.paired(row.source.get(tens), true)));
                        require(firstDigit.get(0).read(row.hindi).equals(n == 3311 ? "पंद्रह" : "चौदह"));
                        expect(row, tens + 2, n == 3311 ? "सौ थे" : "सौ");
                    }
                    if (n == 3313) {
                        for (int i : new int[]{215, 226, 237, 248}) expect(row, i, "दस लोगों को");
                    }
                    if (n == 3328) {
                        expect(row, 231, "सादान");
                        expect(row, 236, "मुजाहिद ने");
                    }
                    if (n == 3346) {
                        expect(row, 33, "मेरे पिता के");
                        expect(row, 35, "उनके घर");
                    }
                    if (n == 3344) {
                        // The displayed narration has الأرض first, then النار in the reply.
                        expect(row, 72, "धरती");
                        expectMeaning(row, 72, "अन-नार");
                        expect(row, 98, "जहन्नम");
                        expect(row, 102, "जन्नत");
                    }
                    if (n == 3376) {
                        int previous = -1;
                        for (int i : new int[]{51, 76, 103}) {
                            expect(row, i, "हाँ");
                            expect(row, i + 1, "जीत मिलेगी");
                            var answer = row.paired(row.source.get(i - 1), true).get(0);
                            var victory = row.paired(row.source.get(i), true).get(0);
                            require(previous < answer.start && answer.end < victory.start);
                            previous = victory.end;
                        }
                    }
                    if (n == 3420) expect(row, 232, "उन्हें अस्सी");
                    if (n == 3424) {
                        require(row.source.size() == 886);
                        var debt = row.paired(row.source.get(407), true);
                        require(debt.size() == 1 && debt.get(0).read(row.hindi).equals("तो छियासी"));
                        require(row.paired(debt.get(0), false).equals(row.source.subList(407, 409)));
                        expect(row, 410, "हज़ार");
                        expect(row, 886, "और उनकी बैअत की");
                    }
                    if (n == 3429) {
                        int previous = -1;
                        for (int i : new int[]{85, 88, 91}) {
                            var numberParts = row.paired(row.source.get(i - 1), true);
                            require(numberParts.size() == 1);
                            String text = numberParts.get(0).read(row.hindi);
                            require(text.endsWith(i == 85 ? "चौंतीस बार" : "तैंतीस बार"));
                            require(row.paired(numberParts.get(0), false).equals(row.source.subList(i - 1, i + 1)));
                            require(numberParts.get(0).start > previous);
                            previous = numberParts.get(0).end;
                        }
                    }
                    if (n == 3583) expect(row, 309, "चालीस");
                    if (n == 3598) {
                        for (int index : new int[]{140, 193, 246, 296, 346, 395, 466})
                            expect(row, index, "हाँ");
                        for (int index : new int[]{609, 618, 627, 635}) expect(row, index, "दस");
                        expect(row, 644, "पाँच");
                    }
                    if (n == 3616) {
                        expect(row, 1384, "कच्ची ईंटें");
                        expect(row, 1390, "ईंटें");
                        expect(row, 1437, "शेर");
                    }
                    if (n == 3681 || n == 3682) {
                        expect(row, n == 3681 ? 79 : 36, "सुन रहे हैं");
                        expect(row, n == 3681 ? 86 : 51, "पता चल गया है");
                    }
                    if (n == 3746) {
                        expect(row, 47, "नौ");
                        expect(row, 48, "बेटियाँ");
                        expect(row, 51, "नौ");
                        expect(row, 52, "बहनें");
                    }
                    if (n == 3747) {
                        expect(row, 35, "छह");
                        expect(row, 36, "बेटियाँ");
                    }
                    if (n == 3804) {
                        for (int index : new int[]{29, 38, 47}) expect(row, index, "मैं");
                    }
                    if (n == 3826) {
                        for (int index : new int[]{699, 1005, 1020}) expect(row, index, "आँसू");
                        expect(row, 1569, "अल्लाह की");
                    }
                    if (n == 3936) {
                        expect(row, 25, "सात");
                        expect(row, 32, "नौ");
                        expect(row, 65, "सात");
                        expect(row, 72, "नौ");
                    }
                    if (n == 3942) {
                        expect(row, 42, "अपनी हथेली");
                        expect(row, 45, "अपनी सवारी");
                    }
                    if (n == 3944) {
                        expect(row, 329, "कदा");
                        expect(row, 337, "कुदा");
                    }
                    if (n == 3963) {
                        expect(row, 40, "लोगों का");
                        expect(row, 42, "लोगों का");
                        expect(row, 144, "छह");
                        expect(row, 146, "सात");
                    }
                    if (n == 3978) {
                        expect(row, 103, "कौन");
                        expect(row, 119, "कौन");
                        expect(row, 187, "पहली");
                        expect(row, 370, "पहली");
                    }
                    int question = switch (n) {
                        case 3986 -> 146;
                        case 3987 -> 36;
                        case 3988 -> 79;
                        case 3989 -> 41;
                        case 3992 -> 142;
                        default -> 0;
                    };
                    if (question != 0) {
                        expectMeaning(row, question, "क्या नहीं");
                        expectMeaning(row, question + 1, "तुम राज़ी हो");
                    }
                    if (n == 3992) {
                        expect(row, 61, "अपनी दाईं");
                        expect(row, 77, "अपनी बाईं");
                        expect(row, 72, "हम");
                        expect(row, 88, "हम");
                    }
                    if (n == 3997) {
                        expect(row, 48, "शहद का");
                        expect(row, 51, "जौ का");
                    }
                    if (n == 3998) {
                        expect(row, 44, "जौ");
                        expect(row, 48, "और शहद");
                    }
                    if (n == 3999) {
                        expect(row, 101, "उमर");
                    }
                    if (n == 4000) {
                        for (int i : new int[]{125, 126, 127}) expectMeaning(row, i, "मैंने बात मान ली");
                        expectMeaning(row, 52, "तो उन्हें दावत दो");
                        expect(row, 53, "इस बात की");
                        expectMeaning(row, 93, "ज़कात");
                        for (int i : new int[]{69, 86, 104}) expect(row, i, "इस बात में");
                        require(row.meaning(row.paired(row.source.get(109), true)).contains("ज़ुल्म"));
                    }
                    if (n == 4001) {
                        expectMeaning(row, 21, "मुआज़ बिन जबल");
                        expectMeaning(row, 46, "शुबा");
                        expect(row, 34, "इब्राहीम को");
                        expect(row, 76, "इब्राहीम को");
                        var firstVerb = row.paired(row.source.get(31), true);
                        var secondVerb = row.paired(row.source.get(73), true);
                        require(firstVerb.size() == 2 && secondVerb.size() == 2);
                        require(row.hindiGroup(firstVerb.get(1)).equals(firstVerb));
                        require(firstVerb.get(1).end < secondVerb.get(0).start);
                    }
                    if (n == 4009) {
                        expectMeaning(row, 109, "संदेश लेकर");
                        expectMeaning(row, 110, "पैग़ाम");
                    }
                    if (n == 4020) {
                        expect(row, 23, "नबीज़");
                        expectMeaning(row, 75, "हमें बताइए");
                        require(row.meaning(row.paired(row.source.get(22), true)).contains("भिगो"));
                    }
                    if (n == 4021) expectMeaning(row, 53, "और बुलाएँ");
                    if (n == 4022) expectMeaning(row, 54, "हमें बताया गया");
                    if (n == 4027) expectMeaning(row, 18, "पत्थर");
                    if (n == 4068) expectMeaning(row, 27, "जगह");
                    if (n == 4153) expectMeaning(row, 147, "पाँच नमाज़ों");
                    if (n == 4280) {
                        expect(row, 92, "अबू");
                        expect(row, 93, "सईद से");
                    }
                    if (n == 4286) expectMeaning(row, 76, "गिनती");
                    if (n == 4287) expectMeaning(row, 28, "अत-तौबा");
                    if (n == 4381) expectMeaning(row, 648, "बेगुनाही");
                    if (n == 4406) {
                        expectMeaning(row, 52, "तो नहीं");
                        expect(row, 68, "अबू");
                        expect(row, 69, "ज़िनाद ने");
                        expectMeaning(row, 70, "जिनसे यह बात मिली");
                    }
                    if (n == 4419) expect(row, 53, "नहीं");
                    if (n == 4421) {
                        expect(row, 41, "नहीं");
                        expect(row, 88, "नहीं");
                    }
                    if (n == 4441) expectMeaning(row, 37, "मुझे बताइए");
                    if (n == 4522) expectMeaning(row, 88, "जिनसे यह बात मिली");
                    if (n == 4543) expectMeaning(row, 90, "दिशा");
                    if (n == 4572) expectMeaning(row, 59, "संदेश");
                    if (n == 4723) expectMeaning(row, 42, "मना किया");
                    if (n == 4738) expectMeaning(row, 24, "उम्र");
                    if (n == 4768) expectMeaning(row, 35, "मौसी");
                    if (n == 4881) expectSharedPair(row, 69, "और बारह");
                    if (n == 4898) expectSharedPair(row, 151, "और अब्दुल्लाह");
                    if (n == 4943) expectSharedPair(row, 55, "और अल्लाहु अकबर कहो");
                    if (n == 4952) expectMeaning(row, 33, "क़र्ज़");
                    if (n == 4851) expect(row, 16, "तलाक़ दी");
                    if (n == 4899) {
                        for (int i : new int[]{39, 49, 59}) expect(row, i, "कोई तौबा करने वाला है");
                    }
                    if (n == 4953) {
                        expect(row, 92, "बेटी हैं");
                        expect(row, 93, "मेरे भाई की");
                    }
                    if (n == 4963) {
                        expect(row, 66, "या");
                        expect(row, 67, "तोहफ़ा है");
                    }
                    if (n == 5000) {
                        expectMeaning(row, 40, "शोरबे");
                        expectMeaning(row, 52, "ढूँढ़ना");
                        expect(row, 53, "लौकी के टुकड़े");
                        expect(row, 65, "लौकी");
                    }
                    if (n == 5002) {
                        var saw = row.paired(row.source.get(21), true);
                        require(saw.size() == 2 && row.meaning(saw).equals("मैंने देखा"));
                        for (var half : saw) {
                            require(row.hindiGroup(half).equals(saw));
                            require(row.paired(half, false).equals(java.util.List.of(row.source.get(21))));
                        }
                        expect(row, 31, "कंधे");
                        expect(row, 40, "छुरी");
                        expect(row, 42, "नहीं");
                    }
                    if (n == 5007) {
                        for (int pos : new int[]{26, 38, 50, 62}) expect(row, pos, "क़ुरआन");
                        for (int pos : new int[]{36, 60}) expect(row, pos, "नहीं");
                        for (int pos : new int[]{42, 67}) expect(row, pos, "ख़ुशबू");
                    }
                    if (n == 5027 || n == 5029) {
                        expect(row, n == 5027 ? 27 : 30, "ताज़ी पकी खजूरें");
                        expect(row, n == 5027 ? 28 : 31, "ककड़ी के साथ");
                    }
                    if (n == 5094) {
                        for (int pos : new int[]{114, 116}) {
                            expect(row, pos, "कहाँ हैं");
                            expect(row, pos + 1, "अशअरी लोग");
                            var where = row.paired(row.source.get(pos - 1), true).get(0);
                            var people = row.paired(row.source.get(pos), true).get(0);
                            require(people.end < where.start && row.hindiGroup(where).size() == 1);
                        }
                    }
                    if (n == 5100) expect(row, 27, "गधों का");
                    if (n >= 4000 && n <= 6000) {
                        require(!row.hindi.contains("। कि "));
                        require(!row.hindi.contains("  "));
                        // Split Hindi pieces should select the same group in either direction.
                        for (var word : row.source) {
                            var linked = row.paired(word, true);
                            if (linked.size() > 1) require(row.hindiGroup(linked.get(0)).equals(linked));
                        }
                    }
                    if (n == 5034) expect(row, 10, "बुशैर");
                    if (n == 5094) expect(row, 182, "खाता हूँ");
                    if (n == 5180) expectMeaning(row, 44, "और पिया करते");
                    if (n == 5240) expectMeaning(row, 49, "हमें रोका होता, तो");
                    if (n == 5108) expectMeaning(row, 41, "तुम ख़रीद लोगे");
                    if (n == 5145) expect(row, 102, "जुमे की नमाज़ का");
                    if (n == 5873 || n == 5950 || n == 5240) {
                        int position = n == 5873 ? 16 : n == 5950 ? 21 : 42;
                        expectExactMeaning(row, position, "अगर न");
                        if (n == 5873) expectExactMeaning(row, 51, "अगर न");
                        require(row.hindi.contains("मौत की दुआ करने से न रोका होता"));
                    }
                    if (n == 5253) expectMeaning(row, 49, "आपने लोगों को भेजा");
                    if (n == 5286) expect(row, 92, "भेजा");
                    if (n == 5293) {
                        expect(row, 4, "हब्बान ने");
                        expectMeaning(row, 49, "जिसे भेजता था");
                        expect(row, 51, "पर");
                    }
                    if (n == 5360) expect(row, 110, "नहीं");
                    if (n == 5395) expect(row, 194, "नहीं");
                    if (n == 5830 || n == 5890) expect(row, 7, "अपने पिता");
                    if (n == 5808) expectExactMeaning(row, 100, "तुराब यानी मिट्टी");
                    if (n == 5976) expect(row, 30, "पतली बेली हुई");
                    if (n == 6000) expectMeaning(row, 27, "आपने ज़िक्र किया");
                    // In these reports أَوَلَمْ introduces a question. Only أَوْلِمْ
                    // calls for a wedding meal. The unvocalized spelling is identical.
                    if (n >= 5000 && n <= 6000) {
                        for (var word : row.source) {
                            String token = word.read(row.arabic);
                            if (token.equals("أَوَلَمْ")) {
                                String subject = row.source.get(word.words[0]).read(row.arabic);
                                expectExactMeaning(row, word.words[0], subject.equals("تَسْمَعِي")
                                        ? "क्या तुमने नहीं" : "क्या आपने नहीं");
                            } else if (token.equals("أَوْلِمْ")) {
                                expectMeaning(row, word.words[0], "वलीमा यानी");
                            }
                        }
                    }
                    if (n == 5102) {
                        expect(row, 30, "खा लिए गए हैं");
                        expect(row, 36, "खा लिए गए हैं");
                        expect(row, 42, "ख़त्म कर दिए गए हैं");
                    }
                    if (n == 5124) {
                        expect(row, 185, "मैंने बात पहुँचा दी");
                        expect(row, 188, "मैंने बात पहुँचा दी");
                    }
                    if (n == 5157) {
                        expect(row, 32, "जो नशा पैदा करे");
                        expect(row, 34, "हराम है");
                    }
                    if (n == 5192) {
                        for (int pos : new int[]{52, 63, 68}) {
                            var pair = row.paired(row.source.get(pos - 1), true);
                            require(pair.size() == 2 && row.meaning(pair).contains("अल्लाह का नाम लो"));
                            require(row.hindiGroup(pair.get(1)).equals(pair));
                            expect(row, pos + 1, "नाम");
                        }
                    }
                    if (n == 5200) {
                        expect(row, 23, "दो");
                        expect(row, 25, "तीन बार");
                        expect(row, 35, "तीन बार");
                    }
                    if (n == 5208) {
                        expect(row, 93, "एक हज़ार");
                        expect(row, 94, "चार");
                        expect(row, 95, "सौ");
                        expect(row, 113, "सौ");
                    }
                    if (n == 5227) {
                        expect(row, 39, "दो तिहाई की");
                        expect(row, 47, "आधे की");
                        expect(row, 54, "एक तिहाई की");
                    }
                    if (n == 5252) {
                        for (int pos : new int[]{31, 37, 43, 56}) {
                            var parts = row.paired(row.source.get(pos - 1), true);
                            require(parts.size() == 2 && row.meaning(parts).equals("उसे पिलाओ"));
                            require(row.hindiGroup(parts.get(1)).equals(parts));
                            expect(row, pos + 1, "शहद");
                            var honey = row.paired(row.source.get(pos), true).get(0);
                            require(parts.get(0).end < honey.start && honey.end < parts.get(1).start);
                        }
                    }
                    if (n == 5288) {
                        for (int pos : new int[]{60, 78, 111, 159}) expect(row, pos, "महामारी");
                        expect(row, 260, "भागने के लिए");
                    }
                    if (n == 5300) {
                        expect(row, 22, "दम करने");
                        expect(row, 32, "दम करने की");
                    }
                    if (n == 5345) {
                        expect(row, 95, "उक़्बा");
                        expect(row, 96, "उमर");
                    }
                    if (n == 5360) {
                        expect(row, 221, "तीन");
                        expect(row, 222, "रातें");
                        expect(row, 288, "हर");
                        expect(row, 289, "रात");
                        expect(row, 293, "तीन");
                    }
                    if (n == 5379) {
                        for (int pos : new int[]{63, 73, 83}) {
                            expect(row, pos, "मैंने पूछा");
                            expect(row, pos + 4, "चोरी की हो");
                        }
                    }
                    if (n == 5395) {
                        var digit = row.paired(row.source.get(301), true);
                        require(digit.size() == 1 && digit.get(0).read(row.hindi).equals("उनतीस"));
                        require(row.paired(digit.get(0), false).equals(row.source.subList(301, 303)));
                    }
                    if (n == 5400) expect(row, 26, "लाल");
                    if (n == 5407) {
                        expect(row, 31, "दाएँ से");
                        expect(row, 35, "बाएँ से");
                    }
                    if (n == 5422) {
                        for (int pos : new int[]{68, 78}) expect(row, pos, "लोहे");
                        expect(row, 95, "इन्होंने पहन ली");
                        expect(row, 102, "तुमने पहन ली");
                    }
                    if (n == 5460) {
                        for (int pos : new int[]{35, 37, 38, 42}) expect(row, pos, "मैं हाज़िर हूँ");
                    }
                    if (n == 5484) {
                        expect(row, 23, "बालों में दूसरे बाल जोड़ने वाली");
                        expect(row, 24, "जुड़वाने वाली");
                        expect(row, 25, "गोदना गोदने वाली");
                        expect(row, 26, "और गुदवाने वाली पर");
                    }
                    if (n == 5500) expect(row, 59, "नहीं");
                    if (n == 5514) {
                        for (int pos : new int[]{42, 48, 54}) expect(row, pos, "तुम्हारी माँ");
                        expect(row, 60, "तुम्हारे पिता");
                    }
                    if (n == 5517) {
                        for (int pos : new int[]{141, 149}) expect(row, pos, "आसमान");
                        expect(row, 175, "सौ");
                        expect(row, 176, "दीनार");
                    }
                    if (n == 5538) {
                        var active = row.paired(row.source.get(59), true);
                        var passive = row.paired(row.source.get(61), true);
                        require(row.meaning(active).equals("रहम करता"));
                        require(row.meaning(passive).equals("रहम किया जाता"));
                        require(active.size() == 2 && passive.size() == 2);
                        require(active.get(1).end <= passive.get(0).start);
                    }
                    if (n == 5557) {
                        for (int pos : new int[]{21, 24, 27}) expect(row, pos, "अल्लाह की क़सम");
                    }
                    if (n == 5591) {
                        for (int pos : new int[]{22, 86}) expect(row, pos, "दो रकअत");
                    }
                    if (n == 5600) expect(row, 44, "कमर");
                    if (n == 5605) expect(row, 42, "दिन से");
                    if (n == 5612) expect(row, 41, "रातों से");
                    if (n == 5651) {
                        for (int pos : new int[]{33, 38}) {
                            expect(row, pos, "मत");
                            var verb = row.paired(row.source.get(pos), true);
                            require(verb.size() == 2 && row.meaning(verb).equals("ग़ुस्सा करो"));
                        }
                    }
                    if (n == 5735) expect(row, 40, "तुम्हारी छोटी चिड़िया ने");
                    if (n == 5756) {
                        for (int pos : new int[]{43, 48}) expect(row, pos, "तुम पर रहम करे");
                        expect(row, 51, "तुम्हें सही राह दिखाए");
                    }
                    if (n == 5782) {
                        for (int pos : new int[]{120, 130, 172}) expect(row, pos, "बैठ जाओ");
                        expect(row, 144, "खड़े हो जाओ");
                    }
                    if (n == 5836) {
                        expect(row, 65, "और तेरे नबी पर");
                        expect(row, 79, "और तेरे रसूल पर");
                        expect(row, 84, "और तेरे नबी पर");
                    }
                    if (n == 5841) {
                        int last = -1;
                        for (int pos : new int[]{101, 104, 107, 110, 113, 115, 117, 119, 121, 124}) {
                            expect(row, pos, "नूर");
                            var part = row.paired(row.source.get(pos - 1), true).get(0);
                            require(part.start > last);
                            last = part.end;
                        }
                    }
                    if (n == 5843) {
                        for (int pos : new int[]{77, 80, 83, 99}) {
                            var pair = row.paired(row.source.get(pos - 1), true);
                            require(pair.size() == 1);
                            require(row.meaning(pair).contains(pos == 99 ? "चौंतीस" : "तैंतीस"));
                            require(row.paired(pair.get(0), false).equals(row.source.subList(pos - 1, pos + 1)));
                        }
                    }
                    if (n == 5900) {
                        expect(row, 55, "मेरा दिल");
                        expect(row, 60, "मेरे दिल को");
                    }
                    // The same Arabic spelling can be a name, a common noun or an adjective.
                    if (n == 5080) expectExactMeaning(row, 2, "सदक़ा ने");
                    if (n == 5255) {
                        expectExactMeaning(row, 80, "साम का मतलब मौत है");
                        expectExactMeaning(row, 83, "साम का मतलब मौत है");
                    }
                    if (n == 5633) expectExactMeaning(row, 20, "तरीक़ा");
                    if (n == 5914) expectExactMeaning(row, 34, "आख़िरी");
                    if (n == 5924) {
                        for (int pos : new int[]{48, 57, 61}) expect(row, pos, "सौ");
                    }
                    if (n == 5956) expect(row, 35, "पेट");
                    if (n == 5957) expect(row, 38, "आँख");
                    if (n == 5959) expect(row, 43, "उसका मुँह");
                    if (n == 5971) {
                        for (int pos : new int[]{259, 268, 275}) expect(row, pos, "जी भर जाता");
                        for (int pos : new int[]{323, 328}) expect(row, pos, "पियो");
                    }
                    if (n == 5994) {
                        expect(row, 38, "वह अच्छी बात");
                        expect(row, 40, "चुप रहे");
                        expect(row, 49, "अपने पड़ोसी को");
                        expect(row, 57, "अपने मेहमान की");
                    }
                    if (n == 5997) {
                        expect(row, 38, "ख़ुशी");
                        expect(row, 53, "नाराज़गी");
                    }
                    if (n == 6000) {
                        expect(row, 54, "नहीं");
                        expect(row, 61, "नहीं");
                        expect(row, 83, "हवा");
                        expect(row, 109, "तेरे डर ने");
                    }
                    if (n == 6001) {
                        expect(row, 41, "फ़ौज");
                        expect(row, 42, "अपनी दोनों आँखों से");
                        expect(row, 58, "फ़ौज ने");
                        var saw = row.paired(row.source.get(39), true);
                        require(saw.size() == 2 && row.hindiGroup(saw.get(1)).equals(saw));
                        require(row.meaning(saw).equals("मैंने देखी है"));
                    }
                    if (n == 6004 || n == 6005) {
                        int position = n == 6004 ? 36 : 28;
                        expect(row, position, "कम");
                        expect(row, position + 2, "ज़्यादा");
                    }
                    if (n == 6010) {
                        expect(row, 65, "दस");
                        expect(row, 68, "सात");
                        expect(row, 69, "सौ");
                        var negative = row.paired(row.source.get(76), true);
                        require(negative.size() == 2 && row.meaning(negative).equals("मगर न"));
                        require(row.hindiGroup(negative.get(1)).equals(negative));
                        expect(row, 94, "सिर्फ़ एक");
                    }
                    if (n == 6030 || n == 6394 || n == 6404 || n == 6725 || n == 6620) {
                        int pos = switch (n) {
                            case 6404 -> 20;
                            case 6725 -> 12;
                            case 6620 -> 69;
                            default -> 2;
                        };
                        expect(row, pos, n == 6725 ? "तौबा" : "सदक़ा");
                        String gloss = row.meaning(row.paired(row.source.get(pos - 1), true));
                        require(gloss.contains(n == 6620 ? "दान" : "नाम"));
                    }
                    if (n == 6030) {
                        expect(row, 25, "क़यामत");
                        expect(row, 40, "तुम्हारी क़यामत");
                        require(row.meaning(row.paired(row.source.get(24), true)).contains("हिसाब"));
                        require(row.meaning(row.paired(row.source.get(39), true)).contains("मौत"));
                    }
                    if (n == 6133) expect(row, 48, "तीन");
                    if (n == 6158) expect(row, 104, "पाँच");
                    if (n == 6188) {
                        expect(row, 28, "हल्की हैं");
                        expect(row, 31, "भारी हैं");
                    }
                    if (n == 6195) {
                        expect(row, 42, "कामों का फ़ैसला");
                        expect(row, 43, "नीयत के हिसाब से");
                    }
                    if (n == 6328) {
                        expect(row, 79, "उमर की");
                        expect(row, 812, "बढ़ाइए");
                        expect(row, 896, "दोनों की जान चली जाए");
                    }
                    if (n == 6400) {
                        expect(row, 57, "क्यों");
                        expect(row, 65, "क्यों");
                        expect(row, 66, "नहीं");
                    }
                    if (n == 6525) {
                        expect(row, 119, "चलिए");
                        expect(row, 120, "चलिए");
                        expect(row, 385, "चलिए");
                        expect(row, 386, "चलिए");
                    }
                    if (n == 6613) {
                        expect(row, 54, "कफ़्फ़ारा दो");
                        expect(row, 57, "और करो");
                    }
                    if (n == 6614) {
                        expect(row, 55, "करो");
                        expect(row, 59, "कफ़्फ़ारा दो");
                    }
                    if (n == 6766) {
                        expect(row, 91, "दो भी");
                        expect(row, 97, "दो भी");
                        expect(row, 98, "दो भी");
                        expect(row, 99, "दो भी");
                    }
                    if (n == 6861) {
                        expect(row, 301, "जौ का एक दाना");
                        expect(row, 319, "गेहूँ का एक दाना");
                        expect(row, 337, "एक कण");
                    }
                    if (n == 6885) {
                        expect(row, 510, "इतना ही और");
                        expect(row, 546, "दस");
                    }
                    if (n == 6886) {
                        expect(row, 347, "एक दीनार के");
                        expect(row, 379, "आधे");
                        expect(row, 394, "एक कण के");
                        expect(row, 729, "उन्हें निकालूँगा");
                        expect(row, 788, "उन्हें निकालूँगा");
                        expect(row, 848, "उन्हें निकालूँगा");
                    }
                    if (n == 6895) {
                        expect(row, 80, "जहन्नम के लिए");
                        require(row.meaning(row.paired(row.source.get(79), true)).contains("दूसरी रिवायतों"));
                    }
                    if (n == 6902 || n == 6908) {
                        int verb = n == 6902 ? 68 : 90;
                        var word = row.source.get(verb - 1);
                        var phrase = row.paired(word, true);
                        require(phrase.size() == 3);
                        require(row.meaning(phrase).equals(n == 6902 ? "तुम्हें दिया गया" : "उन्हें दिया गया"));
                        for (var part : phrase) require(row.hindiGroup(part).equals(phrase));
                    }
                    if (n == 6942) {
                        expect(row, 5, "तुम ख़र्च करो");
                        expect(row, 6, "मैं ख़र्च करूँगा");
                    }
                    if (n == 6954) {
                        expect(row, 81, "अल-इस्कंदरिया");
                        require(row.meaning(row.paired(row.source.get(80), true)).contains("शरह"));
                    }
                    if (n == 6956) {
                        expect(row, 189, "जौ के एक दाने");
                        expect(row, 229, "एक कण");
                        expect(row, 231, "राई के एक दाने");
                        expect(row, 385, "चौथी बार");
                    }
                    if (n == 6963) {
                        expect(row, 413, "पचास");
                        expect(row, 437, "पचास");
                        expect(row, 490, "दस");
                        expect(row, 506, "पाँच");
                        expect(row, 596, "पचास हैं");
                        expect(row, 601, "पाँच हैं");
                    }
                    if (n == 6986) {
                        expect(row, 74, "आ");
                        expect(row, 75, "आ");
                        expect(row, 76, "आ");
                    }
                    if (n == 7000) {
                        expect(row, 102, "पाँच");
                    }
                    if (n == 7008) {
                        int previous = -1;
                        for (int position : new int[]{40, 43}) {
                            expect(row, position, "अल्लाह");
                            var link = row.paired(row.source.get(position - 1), true).get(0);
                            require(link.start > previous && row.hindiGroup(link).size() == 1);
                            previous = link.end;
                        }
                        expect(row, 33, "हल्की हैं");
                        expect(row, 36, "भारी हैं");
                    }
                }
            }
        }
        require(count == volume.count);
        System.out.printf("PASS %d readings, %d Arabic words, %d Hindi fragments, %d glosses%n", count, words, pieces, glosses);
    }
}
