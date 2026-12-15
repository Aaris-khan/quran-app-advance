package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Recover an indexed phrase when the only recognizable words are very common.
 * Every suggestion needs both a vocabulary lookup and the normal passage verifier.
 * A suggestion supplies no display text, citation, highlight or reader position.
 */
public final class ArabicSoundProbes {
    private static final int MAX_SPLITS = 12, MAX_KEYS = 256, MAX_PHRASES = 16, MAX_STEPS = 512;
    private static final String SOUND_LETTERS = "اتثحذزسصضطظعقكهہ";

    private ArabicSoundProbes() {}

    private static void check(Runnable cancel) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (cancel != null) cancel.run();
    }

    /** Caller provides the already loaded vocabulary for substrings of the input. */
    public static List<String> phrases(ArabicPassage passage, List<String> terms, Predicate<String> known,
                                       Function<Collection<String>, Set<String>> lookup, Runnable cancel) {
        if (passage == null || terms.size() < 2 || terms.size() > 8 || String.join("", terms).length() > 48)
            return Collections.emptyList();
        List<List<String>> paths = new ArrayList<>();
        if (terms.size() >= 3) paths.add(terms);
        // Split at most one unknown word. One side must already be in this corpus.
        for (int i = 0; i < terms.size() && paths.size() < MAX_SPLITS; i++) {
            check(cancel);
            String term = terms.get(i);
            if (known.test(term) || ArabicPassage.protectedWord(term)) continue;
            for (int at = 2; at <= term.length() - 2 && paths.size() < MAX_SPLITS; at++) {
                String a = term.substring(0, at), b = term.substring(at);
                if (!known.test(a) && !known.test(b) || ArabicPassage.protectedWord(a)
                        || ArabicPassage.protectedWord(b)) continue;
                List<String> split = new ArrayList<>(terms);
                split.set(i, a);
                split.add(i + 1, b);
                paths.add(split);
            }
        }
        Map<String, List<String>> choices = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>();
        for (List<String> path : paths) for (String term : path) {
            if (choices.containsKey(term)) continue;
            check(cancel);
            List<String> variants = new ArrayList<>();
            choices.put(term, variants);
            if (known.test(term)) variants.add(term);
            if (term.length() < 3 || term.length() > 16 || ArabicPassage.protectedWord(term)) continue;
            for (int i = 0; i < term.length() && keys.size() < MAX_KEYS; i++) {
                for (int j = 0; j < SOUND_LETTERS.length() && keys.size() < MAX_KEYS; j++) {
                    char replacement = SOUND_LETTERS.charAt(j);
                    if (!ArabicPassage.similar(term.charAt(i), replacement)) continue;
                    String variant = term.substring(0, i) + replacement + term.substring(i + 1);
                    if (ArabicPassage.protectedWord(variant)) continue;
                    variants.add(variant);
                    keys.add(variant);
                }
            }
        }
        if (keys.isEmpty()) return Collections.emptyList();
        check(cancel);
        Set<String> attested = lookup.apply(keys);
        for (Map.Entry<String,List<String>> entry : choices.entrySet())
            entry.getValue().removeIf(word -> !word.equals(entry.getKey()) && !attested.contains(word));

        // Prefer fewer changed sounds and bound the entire traversal, including
        // partial combinations that never produce a valid phrase.
        Set<String> phrases = new LinkedHashSet<>();
        int[] budget = {MAX_STEPS};
        for (int edits = 1; edits <= 2; edits++) for (List<String> path : paths) {
            if (budget[0] <= 0 || phrases.size() >= MAX_PHRASES) break;
            if (path.stream().anyMatch(word -> choices.get(word).isEmpty())) continue;
            expand(passage, path, choices, new ArrayList<>(), edits, phrases, budget, cancel);
        }
        return new ArrayList<>(phrases);
    }

    private static void expand(ArabicPassage passage, List<String> path, Map<String,List<String>> choices,
                               List<String> words, int edits, Set<String> phrases, int[] budget, Runnable cancel) {
        if ((budget[0]-- & 31) == 0) check(cancel);
        int i = words.size();
        if (i == path.size()) {
            if (edits != 0) return;
            ArabicPassage.Span span = passage.ordered(words, null, cancel);
            if (span != null && span.start == 0 && span.end == i && span.sounds > 0)
                phrases.add(String.join(" ", words));
            return;
        }
        String term = path.get(i);
        for (String word : choices.get(term)) {
            if (budget[0] <= 0 || phrases.size() >= MAX_PHRASES) break;
            int cost = word.equals(term) ? 0 : 1;
            if (cost > edits) continue;
            words.add(word);
            expand(passage, path, choices, words, edits - cost, phrases, budget, cancel);
            words.remove(i);
        }
    }
}
