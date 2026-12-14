package com.aaris.quran;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.security.MessageDigest;

/** Offline learning notes keyed by the positions of existing source words. */
final class ReadingAlignment {
    static final class Link {
        final int firstWord, lastWord;
        final String gloss, baseMeaning, teacherNote;

        Link(int firstWord, int lastWord, String gloss) {
            this(firstWord, lastWord, gloss, gloss, "");
        }

        Link(int firstWord, int lastWord, String gloss, String baseMeaning, String teacherNote) {
            this.firstWord = firstWord;
            this.lastWord = lastWord;
            this.gloss = gloss;
            this.baseMeaning = baseMeaning;
            this.teacherNote = teacherNote;
        }
    }

    static final class Segment {
        final Link link;
        final List<Link> owners;
        final String text;
        final String continuedFrom;

        Segment(Link link, String text, List<Link> owners) {
            this(link, text, owners, null);
        }

        Segment(Link link, String text, List<Link> owners, String continuedFrom) {
            this.continuedFrom = continuedFrom;
            this.link = link;
            this.text = text;
            this.owners = Collections.unmodifiableList(owners);
        }
    }

    static final class WordMeaning {
        final String baseMeaning, contextMeaning, teacherNote;

        WordMeaning(JSONObject row) {
            this(row.optString("baseMeaning"), row.optString("contextMeaning"), row.optString("teacherNote"));
        }

        WordMeaning(String baseMeaning, String contextMeaning, String teacherNote) {
            this.baseMeaning = baseMeaning;
            this.contextMeaning = contextMeaning;
            this.teacherNote = teacherNote;
        }
    }

    static final class Clause {
        final List<Link> links;
        final List<Segment> hindi;
        final String note, connector;
        final Map<Integer, WordMeaning> wordMeanings;

        Clause(List<Link> links, List<Segment> hindi, String note, String connector,
               Map<Integer, WordMeaning> wordMeanings) {
            this.links = Collections.unmodifiableList(links);
            this.hindi = Collections.unmodifiableList(hindi);
            this.note = note;
            this.connector = connector;
            this.wordMeanings = Collections.unmodifiableMap(wordMeanings);
        }
    }

    private final Map<Integer, List<Clause>> verses;
    private final Map<Integer, String> texts;

    private ReadingAlignment(Map<Integer, List<Clause>> verses) {
        this.verses = verses;
        this.texts = new HashMap<>();
        for (Map.Entry<Integer, List<Clause>> row : verses.entrySet()) {
            cancelled();
            StringBuilder text = new StringBuilder();
            for (Clause clause : row.getValue()) {
                if (text.length() > 0) text.append(' ');
                for (Segment segment : clause.hindi) text.append(segment.text);
            }
            texts.put(row.getKey(), text.toString());
        }
    }

    List<Clause> verse(int number) {
        return verses.getOrDefault(number, Collections.emptyList());
    }

    /** A phrase gloss is never substituted for an individual member's meaning. */
    WordMeaning wordMeaning(int number, int position) {
        for (Clause clause : verse(number)) {
            WordMeaning specific = clause.wordMeanings.get(position);
            if (specific != null) return specific;
            for (Link link : clause.links) {
                if (link.firstWord == position && link.lastWord == position) {
                    return new WordMeaning(link.baseMeaning, link.gloss, link.teacherNote);
                }
            }
        }
        return null;
    }

    String text(int number) { return texts.get(number); }

    Map<Integer, String> texts() { return Collections.unmodifiableMap(texts); }

    static String sha256(byte[] raw) throws java.security.NoSuchAlgorithmException {
        StringBuilder digest = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(raw)) {
            digest.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        }
        return digest.toString();
    }

    static ReadingAlignment loadSurah(Context context, int surah, int expectedCount, String expectedHash) {
        cancelled();
        if (surah == 1) return loadFatiha(context);
        String path = String.format(java.util.Locale.ROOT, "easy-hindi/%03d.json", surah);
        try (InputStream stream = context.getAssets().open(path)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            for (int read; (read = stream.read(chunk)) != -1; ) { cancelled(); bytes.write(chunk, 0, read); }
            byte[] raw = bytes.toByteArray();
            if (!sha256(raw).equals(expectedHash)) throw new IOException("Easy Hindi checksum mismatch");
            JSONObject data = new JSONObject(new InterruptibleJsonTokener(new String(raw, StandardCharsets.UTF_8)));
            if (data.getInt("format") != 2 || data.getInt("surah") != surah) throw new JSONException("Invalid easy Hindi identity");
            JSONObject rows = data.getJSONObject("verses");
            if (rows.length() != expectedCount) throw new JSONException("Incomplete easy Hindi surah");
            Map<Integer, List<Clause>> verses = new HashMap<>();
            for (int number = 1; number <= expectedCount; number++) {
                cancelled();
                JSONObject row = rows.getJSONObject(Integer.toString(number));
                JSONArray passages = row.getJSONArray("clauses");
                List<Clause> clauses = new ArrayList<>();
                int nextWord = 1;
                StringBuilder text = new StringBuilder();
                for (int index = 0; index < passages.length(); index++) {
                    Clause clause = readClause(passages.getJSONObject(index));
                    for (Link link : clause.links) {
                        if (link.firstWord != nextWord) throw new JSONException("Non-contiguous easy Hindi source links");
                        nextWord = link.lastWord + 1;
                    }
                    if (text.length() > 0) text.append(' ');
                    for (Segment segment : clause.hindi) text.append(segment.text);
                    clauses.add(clause);
                }
                if (clauses.isEmpty() || nextWord - 1 != row.getInt("wordCount")
                        || !text.toString().equals(row.getString("fullAyahEasy"))) {
                    throw new JSONException("Easy Hindi text or word coverage mismatch");
                }
                verses.put(number, Collections.unmodifiableList(clauses));
            }
            cancelled();return new ReadingAlignment(verses);
        } catch (IOException | JSONException | java.security.NoSuchAlgorithmException error) {
            Log.e("ReadingAlignment", "Could not load offline easy Hindi surah " + surah, error);
            return new ReadingAlignment(Collections.emptyMap());
        }
    }

    static ReadingAlignment loadFatiha(Context context) {
        cancelled();
        try (InputStream stream = context.getAssets().open("fatiha-hindi.json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int read; (read = stream.read(chunk)) != -1; ) { cancelled(); bytes.write(chunk, 0, read); }
            JSONObject data = new JSONObject(new InterruptibleJsonTokener(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
            if (data.getInt("format") != 1) throw new JSONException("Unsupported Fatiha alignment format");
            JSONObject rows = data.getJSONObject("verses");
            Map<Integer, List<Clause>> verses = new HashMap<>();
            for (int number = 1; number <= 7; number++) {
                cancelled();
                JSONArray passages = rows.getJSONArray(Integer.toString(number));
                List<Clause> clauses = new ArrayList<>();
                int nextWord = 1;
                for (int index = 0; index < passages.length(); index++) {
                    Clause clause = readClause(passages.getJSONObject(index));
                    for (Link link : clause.links) {
                        if (link.firstWord != nextWord) throw new JSONException("Non-contiguous source words");
                        nextWord = link.lastWord + 1;
                    }
                    clauses.add(clause);
                }
                if (clauses.isEmpty()) throw new JSONException("Missing Fatiha clauses");
                verses.put(number, Collections.unmodifiableList(clauses));
            }
            cancelled();return new ReadingAlignment(verses);
        } catch (IOException | JSONException error) {
            Log.e("ReadingAlignment", "Could not load offline Fatiha notes", error);
            return new ReadingAlignment(Collections.emptyMap());
        }
    }

    private static Clause readClause(JSONObject row) throws JSONException {
        cancelled();
        JSONArray sources = row.getJSONArray("links");
        List<Link> links = new ArrayList<>();
        Map<Integer, Link> byFirstWord = new HashMap<>();
        JSONObject meanings = row.optJSONObject("wordMeanings");
        Map<Integer, WordMeaning> wordMeanings = new HashMap<>();
        for (int i = 0; i < sources.length(); i++) {
            if ((i & 127) == 0) cancelled();
            JSONArray source = sources.getJSONArray(i);
            Link link = new Link(source.getInt(0), source.getInt(1), source.getString(2),
                    source.optString(4, source.getString(2)), source.optString(3, ""));
            if (link.firstWord < 1 || link.lastWord < link.firstWord || link.gloss.trim().isEmpty()
                    || byFirstWord.put(link.firstWord, link) != null) {
                throw new JSONException("Invalid source link");
            }
            links.add(link);
            if (meanings != null && link.firstWord != link.lastWord) {
                for (int word = link.firstWord; word <= link.lastWord; word++) {
                    String key = Integer.toString(word);
                    if (meanings.has(key)) wordMeanings.put(word, new WordMeaning(meanings.getJSONObject(key)));
                }
            }
        }
        if (meanings != null && meanings.length() != wordMeanings.size()) throw new JSONException("Unknown word meaning position");
        JSONArray targets = row.getJSONArray("hindi");
        List<Segment> hindi = new ArrayList<>();
        List<Link> referenced = new ArrayList<>();
        for (int i = 0; i < targets.length(); i++) {
            if ((i & 127) == 0) cancelled();
            JSONArray target = targets.getJSONArray(i);
            if (target.length() != 2 && target.length() != 3) throw new JSONException("Invalid Hindi span shape");
            int start = target.getInt(0);
            Link link = byFirstWord.get(start);
            String text = target.getString(1);
            if (text.isEmpty() || (start != 0 && link == null)) throw new JSONException("Invalid Hindi link");
            List<Link> owners = new ArrayList<>();
            if (link != null) owners.add(link);
            String continuedFrom = null;
            if (start == 0 && target.length() == 3 && target.get(2) instanceof String) {
                continuedFrom = target.getString(2);
                if (!continuedFrom.matches("Q:[1-9][0-9]*:[1-9][0-9]*:W:[1-9][0-9]*") || text.trim().isEmpty())
                    throw new JSONException("Invalid continuation word");
            } else if (target.length() == 3) {
                JSONArray aliases = target.getJSONArray(2);
                if (link == null || aliases.length() == 0 || text.trim().isEmpty()) {
                    throw new JSONException("Invalid shared Hindi span");
                }
                for (int j = 0; j < aliases.length(); j++) {
                    Object position = aliases.get(j);
                    if (!(position instanceof Integer)) throw new JSONException("Invalid shared Hindi source position");
                    Link owner = byFirstWord.get((Integer) position);
                    if (owner == null || owners.contains(owner)) {
                        throw new JSONException("Unknown or duplicate shared Hindi owner");
                    }
                    owners.add(owner);
                }
            }
            hindi.add(new Segment(link, text, owners, continuedFrom));
            referenced.addAll(owners);
        }
        if (links.isEmpty() || !referenced.containsAll(links)) throw new JSONException("Incomplete clause alignment");
        String connector = row.isNull("connector") ? "" : row.optString("connector", "");
        return new Clause(links, hindi, row.getString("note"), connector, wordMeanings);
    }

    /** Keep Android's JSON parser, including its validation, but interrupt between nested values. */
    static class InterruptibleJsonTokener extends JSONTokener {
        InterruptibleJsonTokener(String source) { super(source); }
        @Override public Object nextValue() throws JSONException {
            cancelled();return super.nextValue();
        }
    }

    private static void cancelled() {
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
    }
}
