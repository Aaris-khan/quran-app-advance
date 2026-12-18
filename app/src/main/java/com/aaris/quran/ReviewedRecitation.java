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
