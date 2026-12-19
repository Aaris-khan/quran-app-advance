package com.aaris.quran;

import java.io.*;
import java.nio.ByteBuffer;

/**
 * Lossless rewrap of the hash-pinned Archive DASH files as one indexed ADTS stream.
 * Restricted to this recording set (AAC-LC stereo, 44.1 kHz, 1024 samples per unit).
 * Each ayah is a bounded file-descriptor range, so completion never depends on a timer.
 */
final class UrduAac {
    private UrduAac() {}

    static void rewrap(File source, File destination, long expectedSize) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(source), 65536));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(destination), 65536)) {
            skipBox(in, 0x66747970); // ftyp
            skipBox(in, 0x6d6f6f76); // moov
            skipBox(in, 0x73696478); // sidx
            byte[] packet = new byte[8191];
            long written = 0;
            int frames = 0;
            while (written < expectedSize) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                int length = box(in, 0x6d6f6f66); // moof
                if (length < 88 || length > 4096) throw new IOException("Invalid fragment");
                ByteBuffer fragment = ByteBuffer.allocate(length);
                in.readFully(fragment.array());
                // mfhd, traf(tfhd, tfdt, trun). Only one track and one run per fragment.
                int headerSize = fragment.getInt(24);
                int run = 24 + headerSize + 16;
                if ((headerSize != 28 && headerSize != 32) || run + 20 > length
                        || fragment.getInt(28) != 0x74666864 || fragment.getInt(44) != 1024
                        || fragment.getInt(run - 4) != frames * 1024
                        || fragment.getInt(run + 4) != 0x7472756e
                        || fragment.getInt(run + 16) != length + 16) throw new IOException("Invalid AAC timebase");
                int flags = fragment.getInt(run + 8);
                int count = fragment.getInt(run + 12);
                // The final fragment of 43 has one constant-size frame (tfhd default size).
                if (count <= 0 || count > 512 || !(flags == 0x201 && run + 20 + count * 4 == length
                        || flags == 1 && headerSize == 32 && count == 1)) throw new IOException("Invalid AAC run");
                int remaining = box(in, 0x6d646174); // mdat
                for (int i = 0; i < count; i++) {
                    int size = flags == 1 ? fragment.getInt(48) : fragment.getInt(run + 20 + i * 4);
                    if (size <= 0 || size > packet.length - 7 || size > remaining) throw new IOException("Invalid AAC frame");
                    writePacket(in,out,packet,size);
                    remaining -= size;
                    written += size + 7;
                    frames++;
                }
                if (remaining != 0) throw new IOException("Unexpected AAC data");
            }
            if (written != expectedSize || in.read() != -1) throw new IOException("Unexpected translation length");
        }
    }

    static byte[] rewrapRange(InputStream data, int[] sizes) throws IOException {
        DataInputStream in = new DataInputStream(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] packet = new byte[8191];
        for (int size : sizes) writePacket(in, out, packet, size);
        if (in.read() != -1) throw new IOException("Unexpected Urdu range length");
        return out.toByteArray();
    }

    private static void writePacket(DataInputStream in, OutputStream out, byte[] packet, int size)
            throws IOException {
        // ADTS, MPEG-4, no CRC, profile LC, sampling index 4, channel config 2.
        packet[0] = (byte)0xff;
        packet[1] = (byte)0xf1;
        packet[2] = 0x50;
        packet[6] = (byte)0xfc;
        int total = size + 7;
        packet[3] = (byte)(0x80 | (total >> 11));
        packet[4] = (byte)(total >> 3);
        packet[5] = (byte)((total << 5) | 31);
        in.readFully(packet, 7, size);
        out.write(packet, 0, total);
    }

    private static int box(DataInputStream in, int type) throws IOException {
        int size = in.readInt();
        if (size < 8 || size > 524288 || in.readInt() != type) throw new IOException("Unexpected M4A layout");
        return size - 8;
    }
    private static void skipBox(DataInputStream in, int type) throws IOException {
        int size = box(in, type);
        if (in.skipBytes(size) != size) throw new EOFException();
    }
}
