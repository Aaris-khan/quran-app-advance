package com.aaris.quran;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;

/** Authored Hindi reading layer. Source translations and canonical Arabic stay independent. */
final class EasyHindiStore {
    static final String ID = "aaris_easy_hindi";
    private static final int[] COUNTS = {0, 7, 286, 200, 176, 120, 165, 206, 75, 129,
            109, 123, 111, 43, 52, 99, 128, 111, 110, 98,
            135, 112, 78, 118, 64, 77, 227, 93, 88, 69,
            60, 34, 30, 73, 54, 45, 83, 182, 88, 75,
            85, 54, 53, 89, 59, 37, 35, 38, 29, 18,
            45, 60, 49, 62, 55, 78, 96, 29, 22, 24,
            13, 14, 11, 11, 18, 12, 12, 30, 52, 52,
            44, 28, 28, 20, 56, 40, 31, 50, 40, 46,
            42, 29, 19, 36, 25, 22, 17, 19, 26, 30,
            20, 15, 21, 11, 8, 8, 19, 5, 8, 8,
            11, 11, 8, 3, 9, 5, 4, 7, 3, 6,
            3, 5, 4, 5, 6};
    static final int LAST_SURAH = COUNTS.length - 1;
    private final Context context;
    private final Map<Integer, String> hashes = new HashMap<>();
    private final LinkedHashMap<Integer, ReadingAlignment> cache =
            new LinkedHashMap<Integer, ReadingAlignment>(3, .75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<Integer, ReadingAlignment> entry) {
                    return size() > 2;
                }
            };
    private boolean available;
    private String version="";

    EasyHindiStore(Context context) {
        this.context = context.getApplicationContext();
        try {
            JSONObject manifest = new JSONObject(ContentStore.asset(context, "easy-hindi/manifest.json"));
            String manifestVersion=manifest.getString("version");
            if(manifestVersion.trim().isEmpty())throw new IllegalArgumentException("Missing easy Hindi edition version");
            JSONArray surahs = manifest.getJSONArray("surahs");
            JSONArray range = manifest.getJSONArray("surahRange");
            int expectedAyahs = 0;
            for (int count : COUNTS) expectedAyahs += count;
            if (manifest.getInt("schema") != 1 || !ID.equals(manifest.getString("editionId"))
                    || manifest.getInt("ayahCount") != expectedAyahs
                    || manifest.getInt("newAyahCount") != expectedAyahs - COUNTS[1]
                    || surahs.length() != LAST_SURAH - 1
                    || range.length() != 2 || range.getInt(0) != 1 || range.getInt(1) != LAST_SURAH) {
                throw new IllegalArgumentException("Incomplete easy Hindi pack");
            }
            String fatiha = ContentStore.asset(context, "fatiha-hindi.json");
            if (!ReadingAlignment.sha256(fatiha.getBytes(StandardCharsets.UTF_8))
                    .equals(manifest.getString("fatihaSha256"))) {
                throw new IllegalArgumentException("Fatiha checksum differs from easy Hindi manifest");
            }
            for (int i = 0; i < surahs.length(); i++) {
                JSONObject row = surahs.getJSONObject(i);
                int surah = row.getInt("surah");
                String hash = row.getString("sha256");
                if (surah != i + 2 || row.getInt("ayahCount") != COUNTS[surah]
                        || !hash.matches("[a-f0-9]{64}")) {
                    throw new IllegalArgumentException("Invalid easy Hindi manifest row");
                }
                hashes.put(surah, hash);
            }
            version = manifestVersion;
            available = true;
        } catch (Exception error) {
            hashes.clear();
            Log.e("EasyHindiStore", "Easy Hindi pack unavailable; keeping source translations available", error);
        }
    }

    boolean available() { return available; }
    String version() { return version; }
    boolean covers(int surah) { return available && surah >= 1 && surah <= LAST_SURAH; }

    synchronized ReadingAlignment surah(int number) {
        if (!covers(number)) return null;
        ReadingAlignment data = cache.get(number);
        if (data == null) {
            data = ReadingAlignment.loadSurah(context, number, COUNTS[number], hashes.get(number));
            cache.put(number, data);
        }
        return data;
    }

    List<ReadingAlignment.Clause> clauses(int surah, int ayah) {
        ReadingAlignment data = surah(surah);
        return data == null ? Collections.emptyList() : data.verse(ayah);
    }

    ReadingAlignment.WordMeaning wordMeaning(String wordId, String ayahId, int position) {
        if (wordId == null || ayahId == null) return null;
        try {
            int opening = wordId.lastIndexOf(":B:");
            if (opening >= 0) {
                ReadingAlignment data = surah(1);
                return data == null ? null : data.wordMeaning(1, Integer.parseInt(wordId.substring(opening + 3)));
            }
            String[] coordinates = ayahId.split(":");
            if (coordinates.length != 3 || !"Q".equals(coordinates[0]) || position < 1) return null;
            ReadingAlignment data = surah(Integer.parseInt(coordinates[1]));
            return data == null ? null : data.wordMeaning(Integer.parseInt(coordinates[2]), position);
        } catch (NumberFormatException invalid) { return null; }
    }

    String text(String ayahId) {
        if (ayahId == null || !ayahId.matches("Q:[0-9]+:[0-9]+")) return null;
        String[] parts = ayahId.split(":");
        try {
            ReadingAlignment data = surah(Integer.parseInt(parts[1]));
            return data == null ? null : data.text(Integer.parseInt(parts[2]));
        } catch (NumberFormatException invalid) { return null; }
    }

    Map<String, String> searchText() {
        Map<String, String> result = new HashMap<>();
        if (!available) return result;
        for (int number = 1; number <= LAST_SURAH; number++) {
            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
            ReadingAlignment data = surah(number);
            for (Map.Entry<Integer, String> row : data.texts().entrySet()) {
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                result.put("Q:" + number + ":" + row.getKey(), row.getValue());
            }
        }
        return result;
    }
}
