package com.aaris.quran;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Routes only user-initiated, hash-pinned downloads. No discovery or startup requests. */
final class AudioMirror {
    // Test transports can request the original catalog even in a mirror-enabled build.
    static final AudioMirror ORIGIN_ONLY = new AudioMirror("");
    // Set by the maintainer's explicit verify --enable step after the live audit.
    static final AudioMirror RELEASE = new AudioMirror("");

    interface Fetch<T> { T run(String url) throws Exception; }
    private final String root;
    private volatile long failedAt;

    AudioMirror(String root) {
        if (!root.isEmpty() && !root.matches("https://[a-z0-9-]+(?:[.][a-z0-9-]+)+/"))
            throw new IllegalArgumentException("Audio mirror must be an HTTPS host ending in /");
        this.root = root;
    }

    <T> T fetch(String original, Fetch<T> fetch) throws Exception {
        long last = failedAt;
        if (!root.isEmpty() && original.startsWith(AyahArchive.BASE)
                && (last == 0 || System.nanoTime() - last >= TimeUnit.MINUTES.toNanos(2))) {
            String key = original.substring(AyahArchive.BASE.length());
            // Both catalogs validate the full release path before calling a downloader.
            if (key.matches("quran-[a-z0-9-]+/[0-9]{1,3}[.](zip|m4a|aqp)")) {
                try {
                    return fetch.run(root + key);
                } catch (IOException failure) {
                    if (AudioTransfer.interrupted(failure)) throw failure;
                    // Keep a missing mirror or a quota response from delaying every ayah.
                    failedAt = System.nanoTime();
                }
            }
        }
        return fetch.run(original);
    }
}
