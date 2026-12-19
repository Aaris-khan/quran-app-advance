package com.aaris.quran;

/** All remote archives retain their immutable release path and source digest. */
final class RemoteAudioConfig {
    static final String GITHUB = "https://github.com/sundamunda299-rok/quran-app-advance/releases/download/";
    // An HTTPS mirror needs exactly the same release directories and byte ranges.
    private static final String BASE = GITHUB;

    static String resolve(String original) {
        if (!original.startsWith(GITHUB) || !BASE.startsWith("https://") || !BASE.endsWith("/"))
            throw new IllegalArgumentException("Unexpected audio origin");
        return BASE + original.substring(GITHUB.length());
    }

    private RemoteAudioConfig() {}
}
