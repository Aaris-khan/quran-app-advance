package com.aaris.quran;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.MediaPlayer;
import android.util.Log;
import com.aaris.quran.core.QuranReference;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;

/**
 * Read-only, signed APK / install-time asset pack. The sorted index is loaded once on the
 * content worker. No unpacking, time-based cuts, network calls or per-word file handles.
 */
final class OfflineOpus {
    private static final long MAGIC = 0x4141524f5030310aL; // AAROP01\n
    private final AssetManager assets;
    private final String path;
    private final int[] keys, starts, lengths;
    final int bytes;

    static OfflineOpus load(AssetManager assets, String name, int expected) {
        try {
            return new OfflineOpus(assets, "voice/" + name, expected);
        } catch (FileNotFoundException missing) {
            return null; // The owning feature decides how to present a missing install-time pack.
        } catch (IOException | RuntimeException e) {
            Log.w("OfflineOpus", "Cannot use local pack " + name, e);
            return null;
        }
    }

    private OfflineOpus(AssetManager assets, String prefix, int expected) throws IOException {
        this.assets = assets;
        path = prefix + ".ogg";
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                     assets.open(prefix + ".vix"), 32768));
             AssetFileDescriptor fd = assets.openFd(path)) {
            if (in.readLong() != MAGIC || in.readInt() != expected)
                throw new IOException("Unknown audio index");
            bytes = in.readInt();
            if (bytes <= 0 || bytes != fd.getLength()) throw new IOException("Audio pack size mismatch");
            keys = new int[expected];
            starts = new int[expected];
            lengths = new int[expected];
            boolean ayahPack = expected == 6236;
            int previous = 0, nextOffset = 0;
            for (int i = 0; i < expected; i++) {
                int k = in.readInt(), offset = in.readInt(), length = in.readInt();
                int surah = k >>> 20, ayah = (k >>> 10) & 1023;
                if (k <= previous || surah < 1 || surah > 114 || ayah < 1
                        || ayah > QuranReference.ayahCount(surah)
                        || ((k & 1023) == 0) != ayahPack
                        || offset < 0 || length < 32 || offset > bytes - length)
                    throw new IOException("Invalid clip " + i);
                // A swapped or repeated range can still be in bounds and decode
                // successfully. Only isolated words may share a recording.
                if (ayahPack && offset != nextOffset) throw new IOException("Misordered ayah " + i);
                nextOffset = offset + length;
                keys[i] = previous = k;
                starts[i] = offset;
                lengths[i] = length;
            }
            if (ayahPack && nextOffset != bytes) throw new IOException("Incomplete ayah pack");
            if (in.read() != -1) throw new IOException("Unexpected audio index data");
        }
    }

    Clip find(int surah, int ayah, int word) {
        if (surah < 1 || surah > 114 || ayah < 1 || ayah > 286 || word < 0 || word >= 1024)
            return null;
        int i = Arrays.binarySearch(keys, (surah << 20) | (ayah << 10) | word);
        return i < 0 ? null : new Clip(starts[i], lengths[i]);
    }

    final class Clip {
        final int offset, length;
        private Clip(int offset, int length) { this.offset = offset; this.length = length; }

        void bind(MediaPlayer player) throws IOException {
            // openFd starts at the APK entry, not at byte zero of the underlying ZIP.
            // MediaPlayer duplicates the descriptor before returning.
            try (AssetFileDescriptor fd = assets.openFd(path)) {
                player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset() + offset, length);
            }
        }
    }
}
