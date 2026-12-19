package com.aaris.quran;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Asset metadata only. Each range contains one intact MP3 inside a stored Surah ZIP. */
final class AyahArchive {
    static final String BASE = "https://github.com/sundamunda299-rok/quran-app-advance/releases/download/";
    private static final int RECORD_BYTES = 44;
    private static final int AYAH_COUNT = 6236;
    private static final String HEX = "0123456789abcdef";

    interface Assets { InputStream open(String name) throws IOException; }

    static final class Clip {
        final int offset, length, archiveBytes;
        final String sha256;

        private Clip(ByteBuffer record) throws IOException {
            offset = record.getInt();
            length = record.getInt();
            archiveBytes = record.getInt();
            if (offset < 38 || length < 512 || length > 20 * 1024 * 1024
                    || offset + (long) length >= archiveBytes)
                throw new IOException("Invalid recitation byte range");
            StringBuilder hex = new StringBuilder(64);
            for (int i = 0; i < 32; i++) {
                int value = record.get() & 255;
                hex.append(HEX.charAt(value >>> 4)).append(HEX.charAt(value & 15));
            }
            sha256 = hex.toString();
        }

        String range(long saved) {
            return "bytes=" + (offset + saved) + "-" + (offset + length - 1);
        }
    }

    private final Assets assets;
    private final Map<String, byte[]> indexes = new HashMap<>();

    AyahArchive(Assets assets) { this.assets = assets; }

    static String url(String voice, int surah) {
        if (surah < 1 || surah > 114) throw new IllegalArgumentException("Invalid Surah");
        return BASE + "quran-ayah-128-" + voice.replace('.', '-') + "-v1/"
                + String.format(Locale.ROOT, "%03d.zip", surah);
    }

    // Called only on a worker after a cache miss. Keep the compact index, not 6,236 objects.
    synchronized Clip clip(String voice, int global) throws IOException {
        if (global < 1 || global > AYAH_COUNT) throw new IOException("Invalid recitation number");
        byte[] index = indexes.get(voice);
        if (index == null) {
            index = new byte[RECORD_BYTES * AYAH_COUNT];
            try (DataInputStream in = new DataInputStream(assets.open("ayah-audio/" + voice + ".idx"))) {
                in.readFully(index);
                if (in.read() != -1) throw new IOException("Invalid recitation index size");
            }
            indexes.put(voice, index);
        }
        return new Clip(ByteBuffer.wrap(index, (global - 1) * RECORD_BYTES, RECORD_BYTES));
    }
}
