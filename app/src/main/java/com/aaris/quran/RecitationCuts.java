package com.aaris.quran;

import com.aaris.quran.core.Ayah;
import java.io.*;

/** Frame boundaries for reviewed pairs of CDN files. Only used by the playback worker. */
final class RecitationCuts {
    private RecitationCuts() {}

    interface Previous {
        File obtain() throws Exception;
    }

    static final class Clip {
        final File file;
        final long length;

        Clip(File file, long length) {
            this.file = file;
            this.length = length;
        }
    }

    private static final class Boundary {
        final String voice, leftHash, rightHash, joinedHash;
        final int surah, leftAyah, cut, prefixEnd, rightStart;

        Boundary(String voice, int surah, int leftAyah, int cut, int prefixEnd, int rightStart,
                 String leftHash, String rightHash, String joinedHash) {
            this.voice = voice;
            this.surah = surah;
            this.leftAyah = leftAyah;
            this.cut = cut;
            this.prefixEnd = prefixEnd;
            this.rightStart = rightStart;
            this.leftHash = leftHash;
            this.rightHash = rightHash;
            this.joinedHash = joinedHash;
        }
    }

    // [cut, prefixEnd) contains the next onset plus quiet MPEG frames for decoder
    // warm-up. Exclude ID3 tags and the shared MP3 frame in the Minshawi pairs.
    // Husary 6:133/134 and 6:157/158 split a 418-byte frame into 287 and 131
    // bytes across the tags. Keep both pieces together on the right.
    // The third digest covers the final playable right ayah, including any end cut.
    private static final Boundary[] BOUNDARIES = {
        new Boundary("ar.husary", 2, 232, 1282716, 1287732, 0,
                "7e3cd0274fcd0b62c2cce745218d46ea2fb4436ae1a628e03778e10931d41d80",
                "56d9d7384a9477262cc255e10814eefd05d8917d8084ca48c7ccd9109ee1d15f",
                "f31ec567fe90276d0cbc3e7fdc3aa64d8e50d245257cc1dfc8a374ca3d0612d2"),
        new Boundary("ar.husary", 4, 23, 2491371, 2496387, 4096,
                "66136f570fe3b3cd4ca42f12a6ca0f5407a109a75a9cb3fa1ae778e023f9c373",
                "fdd2662fce410e29203d149831edc4561e96fe32296b4cdba4b9a516b2c99f01",
                "3ef7d39b77d19619e0b8c7a6d6016d44d206351a9e68a81a50ba2d2b9ffda39a"),
        new Boundary("ar.husary", 4, 67, 210150, 215166, 4096,
                "bf476af1d1fb80c5a812469ecd8f1e9c4066e605bcb6a60d6f1ed244d3a9db1b",
                "3d20588de84a7db599bd361f7a958bdf31acefd9f8133a1e15a884949f03afb7",
                "c335d51509b4d5188a8188a2bd41a92060acc0f1c9340d06b3e6fcaa33936485"),
        new Boundary("ar.husary", 4, 156, 212240, 217255, 4096,
                "09f81a12e7765bd2c4f3e570b18e22b032c694faa5ecff330e104e79e8fb117d",
                "f13f54b6d007e6ae0a591fef9c8075be8ad3d694fb86c496b5fc89f5b657db54",
                "ae3e0eb9c21b24d46a60fe9d0144fa3157199493b7bac10954a65ba41e4db93e"),
        new Boundary("ar.husary", 4, 162, 939488, 944504, 4096,
                "e4461cc4b32003fb8d215626873a8867cfc2c32f6cf9c101d0aff2bf44d97a56",
                "3b3c1a191801ac4f5ba4a3a3e50e86c6e86e292264bba50c93e3f4ac6813cbca",
                "22bfd4aedb2a3d482207889d3316d0775c764ed47744ece595b261ac7b41e8c6"),
        new Boundary("ar.husary", 6, 133, 593000, 597885, 4096,
                "63f73204c844e96ab94b9f49da5176fce34d63fdb180d05a0dc7d874d4e83852",
                "dc286e216c264c59e94a38ccdc23e07179d8f09ede4b69c8582b2aefa753df68",
                "78c7d3e90e20c12012a6b9bcbe648214e7321962366ffa267e43b850997d72c5"),
        new Boundary("ar.husary", 6, 157, 1137184, 1142068, 4096,
                "5f5ba08a9e454eeeb0c642a5a38b979c6a388e9a9e7efeb199dbf2667b94dfd2",
                "5507c1b7dc91583ed9e1034d8e37a36285fd79aefe7263f33c1f2a3e8eb31879",
                "d3a9199e80e81c06eddeab54c82fe07f1fbc60586c809b39a906c691ba617889"),
        new Boundary("ar.husary", 7, 8, 363958, 368974, 4096,
                "62254bab4ae531dd71955822a7ab38cfa9aa492c401a07db7fcb0756bca6c745",
                "c3a0a0b3283b2daaaf34dfa15da9f9b9e02345dd6b1325c0f365500f8c5de5a5",
                "14db28bf56056eacbbeb0b070dab058f722eef7bb5e8e9fedddb308e5daacc8c"),
        new Boundary("ar.husary", 7, 194, 401157, 406173, 4096,
                "02ee3ee03228c240b4c24ed3c4c68f0e6f34b6b4a2cec8105699870c7420ded7",
                "7d6e05279ea544e6623d027a41c62c1800750370136e3087d75e154e87789e8d",
                "18b03de436e7e0bbbb6dc2052e9a1da8155cb27be572bf5295dd230fede69786"),
        new Boundary("ar.husary", 9, 26, 641902, 646918, 4096,
                "bfca215a52d4206f83cd7a92383cb715261677a83249c83bfd3f7f3e5adb65aa",
                "e825e8a87f982a70a069d9b1c5a75a414c953006112fb824f142db77f392b159",
                "66109a7e15b4305b5ff623b713bf6f1cebefc64fc89d625ddbf21159b89e8e23"),
        new Boundary("ar.minshawi", 6, 162, 170527, 175125, 0,
                "2f382762e59583adc51d6667e21e0c2046481f354cc1c7b6ee68b5bd4d021671",
                "34e51abc688b4def4aab68d6b4a6423fd988004f9b0c741649ab7c99991aeb22",
                "d6b558b45b691eb92eb7997095528ec75b792f8e7b23004b6c726b4d8ca8a0aa"),
        new Boundary("ar.minshawi", 7, 117, 248268, 252865, 0,
                "8e93117bcd3e278eebdeba0fb8f9036deda90b498ca409f1705e91330a9f06a1",
                "1e1a3977ef602b39897e393b90372c20a95af932b832755da66f7adcdaae2e90",
                "d00c47eaf421516ccd7cc70ec1ed733c96e2dafda9ac151113be9bfb58f93bff"),
        new Boundary("ar.minshawi", 7, 118, 96131, 99893, 0,
                "1e1a3977ef602b39897e393b90372c20a95af932b832755da66f7adcdaae2e90",
                "71a8bc27de82a4ceec4b101e4d388a24a723306227357f1ebcf1a313a2d1c492",
                "70766e562784c20aba1a84ef40c2fdcc60111f5cbece7ca7a0c05ec8ee3a5964")
    };

    static Clip prepare(File cache, String voice, Ayah ayah, File original, Previous previous) throws Exception {
        // Very faint unrelated speech after the final echo. It belongs to neither ayah.
        if (ayah.surah == 3 && ayah.number == 182 && "ar.husary".equals(voice)
                && "5cf90521d4a6810a218cf496bd2a5b097d23d3ce268714c0088bc44075d4d5a0"
                        .equals(ContentStore.hash(original)))
            return new Clip(original, 279531L);
        Boundary head = null, tail = null;
        for (Boundary boundary : BOUNDARIES) {
            if (boundary.surah != ayah.surah || !boundary.voice.equals(voice)) continue;
            if (boundary.leftAyah == ayah.number) tail = boundary;
            if (boundary.leftAyah + 1 == ayah.number) head = boundary;
        }
        if (head == null && tail == null) return new Clip(original, original.length());
        String hash = ContentStore.hash(original);
        if (head != null && !head.rightHash.equals(hash)) head = null;
        long end = tail != null && tail.leftHash.equals(hash) ? tail.cut : original.length();
        if (head == null) return new Clip(original, end);

        // Leave the download inventory intact. A direct tap needs the same beginning
        // as sequential playback, even when the preceding ayah has never been played.
        File joined = new File(cache, "recitation-" + head.joinedHash + ".mp3");
        if (!joined.isFile() || !head.joinedHash.equals(ContentStore.hash(joined))) {
            File left = previous.obtain();
            if (!head.leftHash.equals(ContentStore.hash(left)))
                throw new IOException("Recitation source pair changed");
            File staging = File.createTempFile("recitation-", ".tmp", cache);
            try {
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(staging))) {
                    copy(left, head.cut, head.prefixEnd, out);
                    copy(original, head.rightStart, end, out);
                }
                if (!head.joinedHash.equals(ContentStore.hash(staging)))
                    throw new IOException("Recitation join failed verification");
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (!staging.renameTo(joined)) throw new IOException("Cannot cache recitation");
            } finally {
                if (staging.exists()) staging.delete();
            }
        }
        return new Clip(joined, joined.length());
    }

    private static void copy(File file, long start, long end, OutputStream out) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            input.seek(start);
            byte[] buffer = new byte[32768];
            for (long remaining = end - start; remaining > 0;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int length = (int) Math.min(buffer.length, remaining);
                input.readFully(buffer, 0, length);
                out.write(buffer, 0, length);
                remaining -= length;
            }
        }
    }
}
