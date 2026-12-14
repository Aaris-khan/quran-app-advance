package com.aaris.quran.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Optional, bounded vocabulary hints. Never repairs or replaces recognized/source text. */
public final class VoiceBiasHints {
    public static final int MAX_HINTS = 24;
    public static final int MAX_CODE_POINTS = 80;
    public static final int MAX_UTF8_BYTES = 2048;
    private static final int MAX_INSPECTED = 128;
    private static final Set<String> NEGATIVES = normalizedNegatives(
        "لا", "لم", "لن", "ليس", "ليست", "ما", "ولا", "ولم", "ولن",
        "نہیں", "نہ", "नहीं", "मत", "ना", "न", "not", "no", "never", "without",
        "don't", "doesn't", "isn't", "aren't", "cannot", "can't", "فلا", "فلم", "فلن");
    private static final Set<String> ARABIC_PREFIX_BASES = normalizedNegatives("لا", "لم", "لن", "ليس", "ليست", "ما");

    private VoiceBiasHints() {}

    /** Rejects oversized phrases instead of clipping away qualifiers or splitting Unicode. */
    public static List<String> sanitize(List<String> phrases) {
        if (phrases == null || phrases.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> accepted = new LinkedHashSet<>();
        int inspected = 0, bytes = 0;
        for (String phrase : phrases) {
            if (++inspected > MAX_INSPECTED || accepted.size() == MAX_HINTS) break;
            if (phrase == null || phrase.length() > 1024) continue;
            String value = phrase.trim().replaceAll("[\\s\\p{Z}]+", " ");
            if (value.isEmpty() || value.codePointCount(0, value.length()) > MAX_CODE_POINTS
                    || value.codePoints().anyMatch(Character::isISOControl) || accepted.contains(value)) continue;
            int size = value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > MAX_UTF8_BYTES) continue;
            accepted.add(value); bytes += size;
        }
        return Collections.unmodifiableList(new ArrayList<>(accepted));
    }

    /**
     * Small contiguous phrases copied from an explicitly open passage. No stemming,
     * synonym substitution, or phrases from inferred search results are permitted.
     * An adjacent negative particle stays with the following word at a chunk boundary.
     */
    public static List<String> passagePhrases(String original, int limit) {
        return passagePhrases(original, -1, limit);
    }

    /** Use only the open source. A paint offset points into the original UTF-16 text. */
    public static List<String> passagePhrases(String original, int activeOffset, int limit) {
        if (original == null || original.isEmpty() || limit <= 0) return Collections.emptyList();
        int startOffset = 0;
        if (activeOffset > 0 && activeOffset < original.length()) {
            // Back up to a whole word. Keep its negation, even across a standalone pause mark.
            int floor = Math.max(0, activeOffset - 256);
            startOffset = activeOffset;
            while (startOffset > floor && !separator(original.charAt(startOffset - 1))) startOffset--;
            for (int cursor = startOffset; cursor > 0;) {
                while (cursor > floor && separator(original.charAt(cursor - 1))) cursor--;
                int end = cursor;
                while (cursor > floor && !separator(original.charAt(cursor - 1))) cursor--;
                if (cursor == floor && floor > 0) return Collections.emptyList();
                String prior = original.substring(cursor, end);
                if (!negative(prior) && !TextMatch.normalize(prior).isEmpty()) break;
                startOffset = cursor;
            }
        }
        int stop = startOffset + Math.min(4096, original.length() - startOffset);
        if (stop < original.length()) {
            while (stop > startOffset && !separator(original.charAt(stop))) stop--;
        }
        String bounded = original.substring(startOffset, stop);
        String[] words = bounded.trim().split("[\\s\\p{Z}]+");
        ArrayList<String> phrases = new ArrayList<>();
        int maximum = Math.min(limit, MAX_HINTS);
        for (int start = 0; start < words.length && phrases.size() < maximum;) {
            int end = Math.min(start + 6, words.length);
            while (end > start && codePoints(words, start, end) > MAX_CODE_POINTS) end--;
            // Move a terminal negative into the next contiguous phrase, with its predicate.
            while (end > start && negative(words[end - 1])) end--;
            if (end == start) {
                // Do not skip a negative and then emit its oversized predicate by itself.
                if (negative(words[start])) break;
                start++; continue;
            }
            phrases.add(String.join(" ", java.util.Arrays.copyOfRange(words, start, end)));
            start = end;
        }
        return sanitize(phrases);
    }

    private static boolean separator(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean negative(String token) {
        String key = TextMatch.normalize(token);
        if (NEGATIVES.contains(key)) return true;
        // Keep one explicit conjunction on these already protected particles. This
        // is only a phrase boundary rule; no generic stemming or word rewrite occurs.
        return key.length() > 1 && (key.charAt(0) == 'و' || key.charAt(0) == 'ف')
            && ARABIC_PREFIX_BASES.contains(key.substring(1));
    }

    private static Set<String> normalizedNegatives(String... words) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String word : words) result.add(TextMatch.normalize(word));
        return Collections.unmodifiableSet(result);
    }

    private static int codePoints(String[] words, int start, int end) {
        int count = Math.max(0, end - start - 1);
        for (int i = start; i < end; i++) count += words[i].codePointCount(0, words[i].length());
        return count;
    }
}
