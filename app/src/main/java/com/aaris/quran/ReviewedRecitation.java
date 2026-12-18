package com.aaris.quran;

import com.aaris.quran.core.Ayah;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;

/** Whole MP3 frames for the three joins where the next word starts in the preceding file. */
final class ReviewedRecitation {
    // All ends are exclusive. Leave enough quiet frames before speech to prime the MP3
    // bit reservoir. Minshawi repeats one 418-byte frame at the join. Keep it only once.
    private static final ReviewedRecitation H8 = new ReviewedRecitation(
        "62254bab4ae531dd71955822a7ab38cfa9aa492c401a07db7fcb0756bca6c745", 363958, 368974, null, 0);
    private static final ReviewedRecitation H9 = new ReviewedRecitation(
        "c3a0a0b3283b2daaaf34dfa15da9f9b9e02345dd6b1325c0f365500f8c5de5a5", 0, 0, H8, 4096);
    private static final ReviewedRecitation M117 = new ReviewedRecitation(
        "8e93117bcd3e278eebdeba0fb8f9036deda90b498ca409f1705e91330a9f06a1", 248268, 252865, null, 0);
    private static final ReviewedRecitation M118 = new ReviewedRecitation(
        "1e1a3977ef602b39897e393b90372c20a95af932b832755da66f7adcdaae2e90", 96131, 99893, M117, 0);
    private static final ReviewedRecitation M119 = new ReviewedRecitation(
        "71a8bc27de82a4ceec4b101e4d388a24a723306227357f1ebcf1a313a2d1c492", 0, 0, M118, 0);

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

    private static ReviewedRecitation find(String voice, Ayah ayah) {
        if (ayah.surah != 7) return null;
        if ("ar.husary".equals(voice)) {
            if (ayah.number == 8) return H8;
            if (ayah.number == 9) return H9;
        } else if ("ar.minshawi".equals(voice)) {
            if (ayah.number == 117) return M117;
            if (ayah.number == 118) return M118;
            if (ayah.number == 119) return M119;
        }
        return null;
    }

    // Called on the serialized playback worker. Never replace the original download
    // or its integrity marker. A direct tap may need the adjacent file for the onset.
    static File playback(File source, RecitationDownloads downloads, ContentStore content, String voice, Ayah ayah)
            throws Exception {
        ReviewedRecitation clip = find(voice, ayah);
        if (clip == null || !clip.hash.equals(ContentStore.hash(source))) return source;
        ReviewedRecitation prior = clip.previous;
        byte[] prefix = null;
        if (prior != null) {
            Ayah neighbor = content.ayah("Q:7:" + (ayah.number - 1));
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
