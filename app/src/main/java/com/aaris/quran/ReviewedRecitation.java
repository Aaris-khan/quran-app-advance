package com.aaris.quran;

import com.aaris.quran.core.Ayah;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import com.aaris.quran.core.RecitationAddress;

/** Whole MP3 frames for the reviewed joins where the next word starts in the preceding file. */
final class ReviewedRecitation {
    // All ends are exclusive. Leave quiet frames before speech to prime the MP3 bit
    // reservoir. At each Minshawi join keep the shared 418-byte frame only once.
    // Each entry pins one original download by reciter, global ayah number and hash.
    private static final Map<String, ReviewedRecitation> CLIPS = new HashMap<>();
    static {
        // Husary 2:232–233
        add("ar.husary", 239, "7e3cd0274fcd0b62c2cce745218d46ea2fb4436ae1a628e03778e10931d41d80",
                1282716, 1287732, 0, false);
        add("ar.husary", 240, "56d9d7384a9477262cc255e10814eefd05d8917d8084ca48c7ccd9109ee1d15f",
                0, 0, 0, true);
        // Husary 4:23–24
        add("ar.husary", 516, "66136f570fe3b3cd4ca42f12a6ca0f5407a109a75a9cb3fa1ae778e023f9c373",
                2491371, 2496387, 0, false);
        add("ar.husary", 517, "fdd2662fce410e29203d149831edc4561e96fe32296b4cdba4b9a516b2c99f01",
                0, 0, 4096, true);
        // Husary 4:67–68
        add("ar.husary", 560, "bf476af1d1fb80c5a812469ecd8f1e9c4066e605bcb6a60d6f1ed244d3a9db1b",
                210150, 215166, 0, false);
        add("ar.husary", 561, "3d20588de84a7db599bd361f7a958bdf31acefd9f8133a1e15a884949f03afb7",
                0, 0, 4096, true);
        // Husary 4:156–157
        add("ar.husary", 649, "09f81a12e7765bd2c4f3e570b18e22b032c694faa5ecff330e104e79e8fb117d",
                212240, 217255, 0, false);
        add("ar.husary", 650, "f13f54b6d007e6ae0a591fef9c8075be8ad3d694fb86c496b5fc89f5b657db54",
                0, 0, 4096, true);
        // Husary 4:162–163
        add("ar.husary", 655, "e4461cc4b32003fb8d215626873a8867cfc2c32f6cf9c101d0aff2bf44d97a56",
                939488, 944504, 0, false);
        add("ar.husary", 656, "3b3c1a191801ac4f5ba4a3a3e50e86c6e86e292264bba50c93e3f4ac6813cbca",
                0, 0, 4096, true);
        // Husary 7:8–9
        add("ar.husary", 962, "62254bab4ae531dd71955822a7ab38cfa9aa492c401a07db7fcb0756bca6c745",
                363958, 368974, 0, false);
        add("ar.husary", 963, "c3a0a0b3283b2daaaf34dfa15da9f9b9e02345dd6b1325c0f365500f8c5de5a5",
                0, 0, 4096, true);
        // Husary 7:194–195
        add("ar.husary", 1148, "02ee3ee03228c240b4c24ed3c4c68f0e6f34b6b4a2cec8105699870c7420ded7",
                401157, 406173, 0, false);
        add("ar.husary", 1149, "7d6e05279ea544e6623d027a41c62c1800750370136e3087d75e154e87789e8d",
                0, 0, 4096, true);
        // Husary 9:26–27
        add("ar.husary", 1261, "bfca215a52d4206f83cd7a92383cb715261677a83249c83bfd3f7f3e5adb65aa",
                641902, 646918, 0, false);
        add("ar.husary", 1262, "e825e8a87f982a70a069d9b1c5a75a414c953006112fb824f142db77f392b159",
                0, 0, 4096, true);
        // Minshawi 6:162–163
        add("ar.minshawi", 951, "2f382762e59583adc51d6667e21e0c2046481f354cc1c7b6ee68b5bd4d021671",
                170527, 175125, 0, false);
        add("ar.minshawi", 952, "34e51abc688b4def4aab68d6b4a6423fd988004f9b0c741649ab7c99991aeb22",
                0, 0, 0, true);
        // Minshawi 7:117–119
        add("ar.minshawi", 1071, "8e93117bcd3e278eebdeba0fb8f9036deda90b498ca409f1705e91330a9f06a1",
                248268, 252865, 0, false);
        add("ar.minshawi", 1072, "1e1a3977ef602b39897e393b90372c20a95af932b832755da66f7adcdaae2e90",
                96131, 99893, 0, true);
        add("ar.minshawi", 1073, "71a8bc27de82a4ceec4b101e4d388a24a723306227357f1ebcf1a313a2d1c492",
                0, 0, 0, true);

        // Husary 9:98–99
        add("ar.husary", 1333, "710642a4dd67af2514a1e4abe66dae871af49c8d296ba6be105a4395949ed71e",
                600523, 605957, 0, false);
        add("ar.husary", 1334, "1a954d4332ae7eaa8b4b80d144b4f4bce61feeb58320693329b43702e3b16c19",
                0, 0, 4096, true);
        // Husary 9:119–120
        add("ar.husary", 1354, "8ecd032fa7a4f791d668a5ec81aa2436b9e72402c5e8a1d8216459d614562093",
                279113, 284546, 0, false);
        add("ar.husary", 1355, "a391736fd6702a97fc41abdbc3da34d3e2df1febbac4c4d32a9cf54fb4408528",
                0, 0, 4096, true);
        // Husary 10:49–50
        // The cut lies inside the opening phrase, beyond the first syllable.
        add("ar.husary", 1413, "79b513c1ec53744847440ab68eb1c6cb0073d1ff027157d9791a34073ef3f662",
                627273, 650261, 0, false);
        add("ar.husary", 1414, "359a0b75187591a1d7e186044fddd17730cddf679feaf251edc0ca8ab44b866a",
                0, 0, 4096, true);
        // Husary 12:73–74
        add("ar.husary", 1669, "5047a7df148f8cac16b112a4e8511bc3f6e56d83414f872d1821487fc996dc4b",
                280367, 285801, 0, false);
        add("ar.husary", 1670, "47f38e4069fb1e1a4552f73bc688321abf6fe52ce82f610288b63edb25079222",
                0, 0, 4096, true);
        // Husary 15:53–54
        add("ar.husary", 1855, "0aa9c08a28f0e14d3b0f588acd8dc8e3aa59c56fa02fb3f0027080da63a0acf6",
                229376, 234809, 0, false);
        add("ar.husary", 1856, "25da962082ff66f71a41c94ea74e7723dd068f2fe625861e0efabc3baef4020f",
                0, 0, 4096, true);
        // Husary 15:92–93
        add("ar.husary", 1894, "4989eabfd46db723b3edba2e9622c20e64b137254045b14a231fde6a16316e0f",
                157905, 163338, 0, false);
        add("ar.husary", 1895, "d0e93b0f2a38560910a6af1e6aa978f403ff83ea6abdae969287db355ba150bc",
                0, 0, 4096, true);
        // Husary 16:72–73
        add("ar.husary", 1973, "20d4e307b6195136a0dd24f236ddbeb969e013882b5b94701a0f98624b43f021",
                622257, 627691, 0, false);
        add("ar.husary", 1974, "046c9cbb594e101a89674c946b313d7f08bcf86cb11e2719b5ea88931a98569c",
                0, 0, 4096, true);
        // Husary 16:93–94
        add("ar.husary", 1994, "40cafa1a6463bf131cf9c4eb6b8563a914b7da5d8f9e3d9f9e1bbc7b75b0198c",
                595090, 600524, 0, false);
        add("ar.husary", 1995, "12ca626b8761b3ce7db7f808c9a4249d0504893c90209ea79f619739f7635b66",
                0, 0, 4096, true);
        // Husary 16:106–107
        // The cut lies inside the opening phrase, beyond the first syllable.
        add("ar.husary", 2007, "c320adb6cb3a71d66f3743fcf522945fb0a6e1524cdaeaa62dc366b02a4db6a5",
                808249, 827475, 0, false);
        add("ar.husary", 2008, "99e64751a4397dee045d6b41125050d7e13a0ad6f1fa5d589ed72cb48493cf94",
                0, 0, 4096, true);
        // Husary 17:57–58
        add("ar.husary", 2086, "71ade6558f4950a223d0691253f6c86e9dc1096d4cec87a69e4023e52abff31f",
                617660, 623093, 0, false);
        add("ar.husary", 2087, "29de35434d5b684688558f11b6a3974913d1e15127513feeb12273ceb3fb9d3d",
                0, 0, 4096, true);
        // Husary 17:66–67
        add("ar.husary", 2095, "abe97bfaa21b266748d980130de5125c923c9b0805fdd842d10176649420db1e",
                391962, 397396, 0, false);
        add("ar.husary", 2096, "dd97212625facf19fecd089d802bbc6c7818749afb4eb7588b752c713484d289",
                0, 0, 4096, true);
        // Husary 18:2–3
        add("ar.husary", 2142, "64075d9d06c04051fe99a2f3752c0d9d5586f01782637525c66900d708c90ba8",
                352674, 358107, 0, false);
        add("ar.husary", 2143, "6f9376b50ef174c67e18c41a1f5c9cb1df038507d7e4e280b4cfd7b29b401b10",
                0, 0, 4096, true);
        // Husary 18:56–57
        add("ar.husary", 2196, "e264c0282ecdca305c976a246fb5940db5f596bed2159f450d1df8a20bf75213",
                668234, 673667, 0, false);
        add("ar.husary", 2197, "7814b25f84a7424b6360a0605bd38633a0555a3739bd22405d7a8747848d96ac",
                0, 0, 4096, true);
        // Husary 18:64–65
        add("ar.husary", 2204, "d8572218c7b312d1afc706bc18ec48573ca39b7cf17dfb7dac9a23a6652ae1ab",
                300429, 305862, 0, false);
        add("ar.husary", 2205, "a0924c2f11226ba6adf854c5d2b2b725ffb2081ff89257befaa71a3ce6e6b059",
                0, 0, 4096, true);
        // Husary 18:87–88
        add("ar.husary", 2227, "0ea15cc9b3e9b80ce44d8f259d5ce66492164e8b894746f04f5e18f4036cbddd",
                271172, 276605, 0, false);
        add("ar.husary", 2228, "c3e582af9ed956ae7d44a28cdb5465dd3c423f10f0307128f9852a97ea2d587b",
                0, 0, 4096, true);
        // Husary 19:52–53
        add("ar.husary", 2302, "076fc945ad99372c15494d214e176a41adef046e2d1d0ce6c8137fb6732b8e3c",
                186326, 191760, 0, false);
        add("ar.husary", 2303, "f73b69fe243b4f42ba6564201374e1100b88e7defc3ecdf3e4d5e5532ac16ad8",
                0, 0, 4096, true);
        // Husary 19:56–57
        add("ar.husary", 2306, "904c7170b8cc18662f31ad3066236fc357c7eb4c3b013a16c265c1ff9bc1421f",
                216837, 222270, 0, false);
        add("ar.husary", 2307, "4a50c05741840664c0605350973972c1006be5b004b2458fdf73d44e15b4dfb6",
                0, 0, 4096, true);
        // Husary 19:59–60
        add("ar.husary", 2309, "657717d002936652d12d35311f1b2221487dee9992cdb20d6c3e5a47acc110d9",
                297503, 302936, 0, false);
        add("ar.husary", 2310, "8232296ce661256828e811a059c8d34bfcb442b760dfbd3c7dc5ccf7aba4bad2",
                0, 0, 4096, true);
        // Husary 20:21–22
        add("ar.husary", 2369, "bedde4f2337ce6c0f4097e81d4ce1ba187459770de828db9fa04aa013cfa45d1",
                193014, 198447, 0, false);
        add("ar.husary", 2370, "c7d627baf19441996d2429a7539ffcc14b4f5b4316f6c6958fe5cb4e5ff12878",
                0, 0, 4096, true);
        // Husary 21:8 ends with a second copy of the onset already present in 21:9.
        add("ar.husary", 2491, "91e54653b46bee78c24a6a02ed99f7d6cf5ce7f636ccef0e080d5509c3b1fcfd",
                270419, 0, 0, false);
        // Husary 22:25–26
        add("ar.husary", 2620, "63584cc7a3787440603c632b3565514e2cb8ec4200635e83c6f1f9b40b0ad29c",
                766036, 771469, 0, false);
        add("ar.husary", 2621, "e88ab666ac11418cac1e0a08eb4fa168930487eac95b6529448ae1449e426e79",
                0, 0, 4096, true);
        // Husary 23:77–78
        add("ar.husary", 2750, "cb9e0a1cea2c011bb33ea7a068f041391771a23e0e8509b28f44a3dfd2d336fb",
                344733, 350167, 0, false);
        add("ar.husary", 2751, "c555c291e40466fd4a477e843e5b4854183eb0f0c1b5421f215d77d53fdee5cb",
                0, 0, 4096, true);
        // Husary 24:4–5
        add("ar.husary", 2795, "8380c504fcd2dce86c2dc393ed7f6f17d668d060d2bdbfada174e0d922e42a4c",
                644828, 650261, 0, false);
        add("ar.husary", 2796, "fd83aa7dbfa1ca384b703df65f691e1da103897034d52fb53c80327d34e10f05",
                0, 0, 4096, true);
        // Husary 24:8–9
        add("ar.husary", 2799, "319c97b9db000ec691b7f9fafcc45797bfa47fccb7d8c0676dfaaa1538f149d9",
                324670, 330104, 0, false);
        add("ar.husary", 2800, "66eef1a1c30ad83ae4d3552823d907c987f105b3c2ecf363224c32f3b81fd54d",
                0, 0, 4096, true);
        // Husary 25:51–52
        add("ar.husary", 2906, "c83126a10f1a59932ae11e22998d046115c0715d165f9e6d349b6ac294a00982",
                167518, 172951, 0, false);
        add("ar.husary", 2907, "824dc50e3d14fd85338b7ddd1a82de92c81a3bfea884c8169aebfb20895090e8",
                0, 0, 4096, true);
        // Husary 26:91–92
        add("ar.husary", 3023, "d0eea3ec30c185bf769e34e65b99cf7767dd690411b30a3a6ad97c3fdf8e70de",
                167518, 172951, 0, false);
        add("ar.husary", 3024, "a610329d83d452d019e26ab4c75238dedf64bb34cf993eaf4c9b16ace9bf88fb",
                0, 0, 4096, true);
        // Husary 26:139–140
        add("ar.husary", 3071, "eadd4bc7f589799bea01a13c111efdecef277792362ae5d99d361715463e39d6",
                409935, 415368, 0, false);
        add("ar.husary", 3072, "662d372142e3247b74a25caac207cdaca0d06a9502c442a66ed57f12e81d1518",
                0, 0, 4096, true);
        // Husary 27:49–50
        add("ar.husary", 3208, "635ce53b41e11b15df78893f05274994aadf717e5eb1a10c2ce1ffac65cac9c5",
                538248, 543682, 0, false);
        add("ar.husary", 3209, "4ba7fe8d72ff139f16caf6ea5b6f22e402973675945e21bd6933746b31c6ccc7",
                0, 0, 4096, true);
        // Husary 27:58–59
        add("ar.husary", 3217, "ca2129b0ae2ae01b9d8c7f036226cbbf43ad3f9c63944bb0433c81fdfde47e28",
                266157, 271590, 0, false);
        add("ar.husary", 3218, "80f310421c9af295bbe72fc231a7c3a86ee49d74d314b0f6718f72367987e7e6",
                0, 0, 4096, true);
        // Husary 28:5–6
        add("ar.husary", 3257, "0ec629c4c5a2d871a1f1ac7277ff94f0fbfbeeeae567620874c54eabb5a4dafa",
                444207, 449640, 0, false);
        add("ar.husary", 3258, "f8257c363ea824c9267e1e5d101e48d0361ddfb8bad0372c96133ed2b39cc328",
                0, 0, 4096, true);
        // Husary 28:86–87
        add("ar.husary", 3338, "9f0ad14dee8f109b2a3e86347d57ffac195f0b8f4fd83f04dfd7ed056ba60c09",
                520276, 525709, 0, false);
        add("ar.husary", 3339, "3d75250cf101e9e257ed9f157b492aac9f17ab22cb479aa7aa6755f5106bf31e",
                0, 0, 4096, true);
        // Minshawi 10:42–43
        add("ar.minshawi", 1406, "8d3694c13154d3c6a38839875400f230eea721c73a9a6d0055a016c446b25a47",
                248268, 253283, 0, false);
        add("ar.minshawi", 1407, "a30717f76cf2e1fa2d97c48fe0373606431e5c538fdd1339b7e16063c00202e4",
                0, 0, 0, true);
        // Minshawi 11:60–61
        add("ar.minshawi", 1533, "4cd67347e46173f862373942a3bc0d76b806a683c49a106df98e74756f11d11c",
                375328, 380343, 0, false);
        add("ar.minshawi", 1534, "0d3e7cb9862ad73a7e6a74ea68d9ac3c73ec24c67e9d510cffab2294eae66f68",
                0, 0, 0, true);
        // Minshawi 12:57–58
        add("ar.minshawi", 1653, "d5c5c442bb975b0518648739685d7c96ef10088249c55143194f67fcf0f93faf",
                176379, 181394, 0, false);
        add("ar.minshawi", 1654, "6209a9134915f6f986ec8fced70c0745a57c11ba44cc29f723138b102ede9bd4",
                0, 0, 0, true);
        // Minshawi 17:27–28
        add("ar.minshawi", 2056, "fe0b93c2837fa3b6124bdd62ca3a560baa5bd1b24f625f6a2a8d61b348acae0d",
                196441, 201456, 0, false);
        add("ar.minshawi", 2057, "b352a9cda73e09dd1c3edc5922fff5538dbb9c0d32a6ba21d5849abb22ac3958",
                0, 0, 0, true);
    }

    private static void add(String voice, int number, String hash, int end, int prefixEnd, int start, boolean joined) {
        ReviewedRecitation prior = joined ? CLIPS.get(voice + ":" + (number - 1)) : null;
        CLIPS.put(voice + ":" + number, new ReviewedRecitation(hash, end, prefixEnd, prior, start));
    }

    private final String hash;
    private final int end, prefixEnd, start;
    private final ReviewedRecitation previous;

    private ReviewedRecitation(String hash, int end, int prefixEnd, ReviewedRecitation previous, int start) {
        this.hash = hash;
        this.end = end;
        this.prefixEnd = prefixEnd;
        this.previous = previous;
        this.start = start;
    }

    // Called on the serialized playback worker. Never replace the original download
    // or its integrity marker. A direct tap may need the adjacent file for the onset.
    static File playback(File source, RecitationDownloads downloads, ContentStore content, String voice, Ayah ayah)
            throws Exception {
        ReviewedRecitation clip = CLIPS.get(voice + ":" + RecitationAddress.globalNumber(ayah));
        if (clip == null || !clip.hash.equals(ContentStore.hash(source))) return source;
        ReviewedRecitation prior = clip.previous;
        byte[] prefix = null;
        if (prior != null) {
            Ayah neighbor = content.ayah("Q:" + ayah.surah + ":" + (ayah.number - 1));
            File other = downloads.obtain(voice, neighbor);
            if (!prior.hash.equals(ContentStore.hash(other))) return source;
            prefix = Files.readAllBytes(other.toPath());
        }
        byte[] current = Files.readAllBytes(source.toPath());
        File output = new File(source.getParentFile(), ayah.number + ".play.mp3");
        File temp = File.createTempFile("play", ".tmp", source.getParentFile());
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                if (prefix != null) out.write(prefix, prior.end, prior.prefixEnd - prior.end);
                out.write(current, clip.start, (clip.end == 0 ? current.length : clip.end) - clip.start);
            }
            if (!temp.renameTo(output)) throw new IOException("Could not prepare recitation");
            return output;
        } finally {
            temp.delete();
        }
    }
}
