package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Search only. Compare a short run of speech against source-aligned word
 * transliterations. The service may join two words, attach the next article,
 * or spell different parts of the phrase in different scripts. Native Arabic
 * tokens are fixed anchors. A sound match never certifies a quotation.
 */
final class SpokenPhrase {
    private static final Pattern NON_LATIN = Pattern.compile("[^a-z]");
    private static final Pattern REPEAT = Pattern.compile("(.)\\1+");
    private static final int MAX_WORDS = 10;
    private final String[] nativeWords, sounds;
    private final int count;
    private final boolean mixed;

    /** Reject incomplete alignments. A missing word must never shift all subsequent anchors. */
    static String[] source(String transliteration, int expected, Map<String,String> pool) {
        if (transliteration.isEmpty() || expected < 2) return null;
        String[] words = transliteration.trim().split("\\s+");
        if (words.length != expected) return null;
        for (int i = 0; i < words.length; i++) {
            words[i] = pool.computeIfAbsent(words[i], SpokenPhrase::sound);
            if (words[i].isEmpty()) return null;
        }
        return words;
    }

    private static String sound(String input) {
        String word = NON_LATIN.matcher(Normalizer.normalize(input.toLowerCase(Locale.ROOT),
                Normalizer.Form.NFD)).replaceAll("");
        word = word.replace("kh","k").replace("gh","g").replace("dh","z")
                .replace("th","s").replace("sh","s").replace('q','k').replace('w','v')
                .replace("ee","i").replace("oo","u");
        return REPEAT.matcher(word).replaceAll("$1");
    }

    static SpokenPhrase plan(List<String> query) {
        if (query.size() < 2 || query.size() > MAX_WORDS || new HashSet<>(query).size() != query.size())
            return null;
        String[] literal = new String[query.size()], roman = new String[query.size()];
        int letters = 0, nativeCount = 0;
        for (int i = 0; i < query.size(); i++) {
            String word = query.get(i);
            if (word.length() > 32 || VoiceTranscript.preserveBoundaryWord(word)
                    || WordSpacing.possibleJoinedNegative(word) || word.codePoints().anyMatch(Character::isDigit)) return null;
            if (Arabic.hasArabic(word)) {
                if (!word.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC))
                    return null;
                literal[i] = word.replace('ہ','ه');
                nativeCount++;
                letters += word.length();
            } else {
                if (!word.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
                        || Character.UnicodeScript.of(cp) == Character.UnicodeScript.DEVANAGARI)) return null;
                String value = sound(MeaningSearch.romanizeHindi(word));
                if (value.isEmpty() || TextMatch.negative(value) || VoiceTranscript.preserveBoundaryWord(value)) return null;
                roman[i] = value;
                letters += value.length();
            }
        }
        // Two unanchored words often form an ordinary translation query.
        // Leave those to lexical search and the existing word-level phonetics.
        if (nativeCount == query.size() || nativeCount == 0 && query.size() < 3
                || letters < 8 || letters > 96) return null;
        return new SpokenPhrase(literal, roman, nativeCount > 0);
    }

    private SpokenPhrase(String[] literal, String[] roman, boolean mixed) {
        count = literal.length;
        this.mixed = mixed;
        nativeWords = literal;
        sounds = roman;
        // Join each romanized run once. Its boundaries with Arabic remain fixed.
        for (int i = 0; i < count;) {
            if (roman[i] == null) { i++; continue; }
            int start = i;
            StringBuilder joined = new StringBuilder();
            while (i < count && roman[i] != null) joined.append(roman[i++]);
            sounds[start] = REPEAT.matcher(joined).replaceAll("$1");
        }
    }

    TextMatch match(List<String> words, String[] expanded, String[] source) {
        if (source == null) return null;
        int best = 4;
        for (int start = 0; start < words.size(); start++) {
            int pos = start, edits = 0;
            for (int i = 0; i < count;) {
                if (pos >= source.length || ArabicPassage.protectedWord(words.get(pos))) { edits = 4; break; }
                if (nativeWords[i] != null) {
                    String word = nativeWords[i++];
                    if (!word.equals(words.get(pos)) && (expanded == null || !word.equals(expanded[pos]))) {
                        edits = 4; break;
                    }
                    pos++;
                    continue;
                }
                int from = i;
                while (i < count && sounds[i] != null) i++;
                String target = sounds[from];
                // A short run between native words must be nearly literal.
                int budget = Math.min(3 - edits, target.length() / 6);
                if (mixed && target.length() >= 4) budget = Math.min(3 - edits, Math.max(1, budget));
                String first = source[pos];
                if (target.charAt(0) != first.charAt(0) && !(first.startsWith("l") && target.startsWith("al"))) {
                    edits = 4; break;
                }
                StringBuilder run = new StringBuilder();
                int end = -1, cost = budget + 1;
                int longest = 0;
                for (int j = pos; j < Math.min(source.length, pos + i - from + 2); j++) {
                    if (ArabicPassage.protectedWord(words.get(j)) || WordSpacing.possibleJoinedNegative(words.get(j))) break;
                    String part = source[j];
                    if (run.length() > 0 && run.charAt(run.length()-1) == part.charAt(0)) run.append(part,1,part.length());
                    else run.append(part);
                    longest = Math.max(longest, part.length());
                    boolean gapAllowed = !mixed && count >= 3 && target.length() >= 12;
                    if (run.length() > target.length() + budget + 2 + (gapAllowed ? longest : 0)) break;
                    if (run.length() < target.length() - budget || j == start && i == count) continue;
                    if (i < count && (j+1 >= source.length || !nativeWords[i].equals(words.get(j+1))
                            && (expanded == null || !nativeWords[i].equals(expanded[j+1])))) continue;
                    String actual = run.toString();
                    int distance = pauseDistance(target, actual, budget);
                    // Initial l- in a source transliteration often follows a
                    // separately pronounced Arabic word in the same utterance.
                    if (mixed && distance > 0 && target.startsWith("al") && actual.startsWith("l"))
                        distance = Math.min(distance, pauseDistance(target.substring(1),actual,budget));
                    // One interior source word may be missing. Require both
                    // sides in the same source run and charge a full edit.
                    if (gapAllowed && distance > 1 && j >= pos + count && actual.length() > target.length()) {
                        for (int gap = pos + 1; gap < j; gap++) {
                            StringBuilder shorter = new StringBuilder();
                            for (int k = pos; k <= j; k++) if (k != gap) shorter.append(source[k]);
                            distance = Math.min(distance, 1 + pauseDistance(target,shorter.toString(),budget-1));
                        }
                    }
                    if (distance < cost) { cost = distance; end = j+1; }
                    if (cost == 0) break;
                }
                if (end < 0) { edits = 4; break; }
                pos = end;
                edits += cost;
            }
            if (edits < best && pos - start >= count - 1) best = edits;
            if (best == 0) break;
        }
        return best > 3 ? null : TextMatch.pronunciation(count, count, .995 - .022 * best, 1, 1);
    }

    private static int pauseDistance(String target, String actual, int budget) {
        int distance = TextMatch.distance(target, actual, budget);
        // Common pause forms can lose a final short vowel or tanwin.
        int n = actual.length();
        if (distance > 0 && n >= 4 && "aiu".indexOf(actual.charAt(n-1)) >= 0)
            distance = Math.min(distance, TextMatch.distance(target,actual.substring(0,n-1),budget));
        if (distance > 0 && n >= 5 && actual.endsWith("n") && "aiu".indexOf(actual.charAt(n-2)) >= 0)
            distance = Math.min(distance, TextMatch.distance(target,actual.substring(0,n-2),budget));
        return distance;
    }
}
