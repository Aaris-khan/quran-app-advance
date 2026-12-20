package com.aaris.quran;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Maintainer-only network check of public release links with the app's own index and range parser. */
public final class VerifyMirror {
    private static final Path ASSETS = Path.of("app/src/main/assets");

    private static void require(boolean ok, String reason) throws IOException {
        if (!ok) throw new IOException(reason);
    }

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static byte[] get(String address, int size, AyahArchive.Clip clip, int saved) throws Exception {
        for (int attempt = 0; ; attempt++) {
            HttpURLConnection connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "Aaris-Quran/0.5 recitation");
            if (clip != null) connection.setRequestProperty("Range", clip.range(saved));
            try {
                int code = connection.getResponseCode();
                require("https".equals(connection.getURL().getProtocol()), "Insecure redirect");
                require(code == (clip == null ? 200 : 206), address + " HTTP " + code);
                if (clip != null) {
                    AudioHttpRange.Range range = AudioHttpRange.parse(connection.getHeaderField("Content-Range"),
                            clip.offset + saved, clip.archiveBytes, connection.getContentLengthLong());
                    require(range.length == size, "Wrong returned range at " + address);
                }
                try (InputStream in = connection.getInputStream()) {
                    byte[] data = in.readNBytes(size);
                    require(data.length == size && in.read() == -1, "Incorrect size at " + address);
                    return data;
                }
            } catch (IOException failure) {
                if (attempt >= 3) throw failure;
                Thread.sleep(2000L << attempt);
            } finally {
                connection.disconnect();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && "ar.alafasy".equals(args[0]), "Expected ar.alafasy");
        String voice = args[0];
        AyahArchive catalog = new AyahArchive(name -> Files.newInputStream(ASSETS.resolve(name)));
        String prefix = AyahArchive.url(voice, 1).replace("001.zip", "");
        byte[] index = Files.readAllBytes(ASSETS.resolve("ayah-audio/" + voice + ".idx"));
        require(sha(index).equals(sha(get(prefix + voice + ".idx", index.length, null, 0))), "Index mismatch");
        int global = 1;
        long bytes = 0;
        for (int surah = 1; surah <= 114; surah++) {
            String url = AyahArchive.url(voice, surah);
            AyahArchive.Clip first = catalog.clip(voice, global);
            byte[] zip = get(url, first.archiveBytes, null, 0);
            int start = global;
            try (ZipInputStream archive = new ZipInputStream(new ByteArrayInputStream(zip))) {
                for (ZipEntry entry; (entry = archive.getNextEntry()) != null; global++) {
                    AyahArchive.Clip clip = catalog.clip(voice, global);
                    require(entry.getName().equals(String.format(Locale.ROOT, "%04d.mp3", global))
                            && entry.getMethod() == ZipEntry.STORED && entry.getSize() == clip.length,
                            "Member mismatch at " + global);
                    byte[] recording = archive.readNBytes(clip.length);
                    require(archive.read() == -1 && sha(recording).equals(clip.sha256)
                            && java.util.Arrays.equals(zip, clip.offset, clip.offset + clip.length,
                                    recording, 0, recording.length), "Incorrect MP3 " + global);
                    bytes += clip.length;
                }
            }
            require(global > start, "Empty ZIP");
            // Use a non-initial ayah in each Surah to catch redirects losing Range headers.
            AyahArchive.Clip last = catalog.clip(voice, global - 1);
            require(sha(get(url, last.length, last, 0)).equals(last.sha256), "Range mismatch at " + url);
            if (surah == 1 || surah == 2 || surah == 114) {
                int saved = first.length / 2;
                byte[] remainder = get(url, first.length - saved, first, saved);
                require(java.util.Arrays.equals(zip, first.offset + saved, first.offset + first.length,
                        remainder, 0, remainder.length), "Resume mismatch at " + url);
            }
            if (surah % 10 == 0) System.out.println(voice + " verified through Surah " + surah);
        }
        require(global == 6237, "Incomplete recording set");
        System.out.printf("%s PASS: 114 ZIPs, 6236 MP3s, %d bytes, 114 ayah ranges and 3 resumes%n", voice, bytes);
    }
}
