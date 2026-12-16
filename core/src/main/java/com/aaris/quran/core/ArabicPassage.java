package com.aaris.quran.core;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/**
 * Short Arabic fragments only. A candidate is a contiguous run of whole source words.
 * Nothing here changes the words used by the renderer, the exact index or the recognizer.
 */
public final class ArabicPassage {
    private static final int MIN_LETTERS = 9, MAX_SEEDS = 6;
    private final String compact;
    // At each supplied word start, store its end. A split or merged word is never literal.
    private final int[] ends;
    private final BitSet protectedLetters = new BitSet();
    private final boolean possibleCompound;

    private ArabicPassage(List<String> words, String compact) {
        this.compact = compact;
        possibleCompound = words.stream().anyMatch(word -> word.length() >= 7 || word.length() == 1);
        ends = new int[compact.length()];
        int start = 0;
        for (String word : words) {
            int end = start + word.length();
            ends[start] = end;
            if (protectedWord(word)) protectedLetters.set(start, end);
            start = end;
        }
    }

    /** Inputs are the existing normalized search tokens. Mixed scripts, digits and long texts abstain. */
    public static ArabicPassage plan(List<String> words) {
        return plan(words, MIN_LETTERS);
    }

    private static ArabicPassage plan(List<String> words, int minimum) {
        if (words.isEmpty() || words.size() > WordSpacing.MAX_WORDS) return null;
        int length = 0;
        for (String word : words) {
            length += word.length();
            if (word.isEmpty() || length > WordSpacing.MAX_CHARACTERS) return null;
            for (int i = 0; i < word.length(); i++) {
                char c = word.charAt(i);
                if (!Character.isLetter(c) || Character.UnicodeScript.of(c) != Character.UnicodeScript.ARABIC)
                    return null;
            }
        }
        return length < minimum ? null : new ArabicPassage(words, String.join("", words));
    }

    static boolean protectedWord(String word) {
        return TextMatch.negative(word) || word.equals("ما") || word.equals("وما") || word.equals("فما");
    }

    /**
     * A tie-break for already retrieved short voice results. Two adjacent
     * literal words must agree at their original positions. Every other word
     * must stay close, with the same order, count and protected particles.
     * This cannot supply exact evidence, repair the transcript or drive following.
     */
    public static boolean closeWholeAyah(List<String> spoken, Ayah ayah) {
        int n = spoken.size();
        if (n < 3 || n > 10) return false;
        List<String> source = Arabic.tokens(Arabic.tolerant(ayah.arabic));
        int start = source.size() - n;
        if (start != 0 && !(start == 4 && ayah.number == 1 && ayah.surah != 1 && ayah.surah != 9
                && String.join(" ", source.subList(0, 4)).equals("بسم الله الرحمن الرحيم"))) return false;
        int changes = 0, edits = 0, letters = 0, previous = 0;
        boolean adjacent = false;
        for (int i = 0; i < n; i++) {
            String a = spoken.get(i), b = source.get(start + i);
            if (a.length() > 32 || !a.codePoints().allMatch(c -> Character.isLetter(c)
                    && Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC)) return false;
            letters += Math.min(a.length(), b.length());
            if (a.equals(b)) {
                int length = protectedWord(b) ? 0 : b.length();
                if (previous >= 2 && length >= 2 && previous + length >= 5) adjacent = true;
                previous = length;
                continue;
            }
            previous = 0;
            if (++changes > 2 || Math.min(a.length(), b.length()) < 3
                    || protectedWord(a) || protectedWord(b)
                    || WordSpacing.possibleJoinedNegative(a) || WordSpacing.possibleJoinedNegative(b)) return false;
            int limit = Math.min(3, Math.max(a.length(), b.length()) / 2);
            int cost = TextMatch.distance(a, b, limit);
            if (cost > limit) return false;
            edits += cost;
            if (edits > 3) return false;
        }
        return adjacent && letters >= 10 && edits > 0 && 4 * edits <= letters;
    }

    /** The entire input token must be the particle and its immediate source neighbor. */
    private boolean attachedUnit(int at, String particle, String next) {
        return TextMatch.negative(particle) && next.length() >= 3 && !protectedWord(next)
                && ends[at] == at + particle.length() + next.length()
                && compact.startsWith(particle, at) && compact.startsWith(next, at + particle.length());
    }

    private static void check(Runnable cancel) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (cancel != null) cancel.run();
    }

    /**
     * An unknown compound may contain the only intact index key. Prefer long, non-overlapping
     * vocabulary words. These are retrieval seeds only, never evidence for the returned record.
     */
    public List<String> seeds(Predicate<String> known, Runnable cancel) {
        Set<String> seeds = new LinkedHashSet<>();
        BitSet taken = new BitSet();
        for (int size = Math.min(WordSpacing.MAX_WORD_CHARACTERS, compact.length()); size >= 3; size--) {
            check(cancel);
            for (int start = 0; start + size <= compact.length(); start++) {
                int next = taken.nextSetBit(start);
                if (next >= 0 && next < start + size) continue;
                String word = compact.substring(start, start + size);
                if (!known.test(word) || protectedWord(word)) continue;
                seeds.add(word);
                taken.set(start, start + size);
                if (seeds.size() == MAX_SEEDS) return new ArrayList<>(seeds);
            }
        }
        return new ArrayList<>(seeds);
    }

    /** A closed, non-transitive list. Never fold a letter across the entire vocabulary. */
    static boolean similar(char a, char b) {
        char first = (char)Math.min(a, b), second = (char)Math.max(a, b);
        switch (first) {
            case 'ا': return second == 'ع';
            case 'ت': return second == 'ط' || second == 'ث';
            case 'ث': return second == 'س';
            case 'ح': return second == 'ه' || second == 'ہ';
            case 'ذ': return second == 'ز';
            case 'ز': return second == 'ض' || second == 'ظ';
            case 'س': return second == 'ص';
            case 'ض': return second == 'ظ';
            case 'ق': return second == 'ك';
            case 'ه': return second == 'ہ';
            default: return false;
        }
    }

    private boolean soundAt(int at, String source) {
        if (source.length() < 2 || at + source.length() > compact.length()) return false;
        int differences = 0;
        for (int i = 0; i < source.length(); i++) {
            char a = compact.charAt(at + i), b = source.charAt(i);
            if (a != b && (++differences > 1 || !similar(a, b))) return false;
        }
        return differences == 1;
    }

    public static final class Span {
        /** Half-open source-token indices, independent of the number of supplied spaces. */
        public final int start, end, literal, sounds, ordinary;
        public final boolean spacing;
        // A sound change and a lost space together need stronger evidence in an open reader.
        final boolean anchoredSound;
        private Span(int start, int end, int literal, int sounds, int ordinary, boolean spacing, boolean anchoredSound) {
            this.start = start;
            this.end = end;
            this.literal = literal;
            this.sounds = sounds;
            this.ordinary = ordinary;
            this.spacing = spacing;
            this.anchoredSound = anchoredSound;
        }
        public TextMatch asMatch() {
            int count = end - start;
            return TextMatch.arabicPassage(count, literal, sounds, ordinary, spacing);
        }
    }

    /**
     * Verify the entire input in order, including the last consonant. Ordinary alif must be
     * licensed by this position of the Uthmani source. Sound substitutions need independent
     * anchors and can never introduce, remove or absorb a protected particle.
     */
    public Span ordered(List<String> source, String[] withAlif, Runnable cancel) {
        return ordered(source, withAlif, cancel, false);
    }

    Span forReading(String[] source, String[] withAlif) {
        return ordered(Arrays.asList(source), withAlif, null, true);
    }

    /**
     * A short primary can mark two words in the source already open. Spacing must
     * preserve every character. A changed consonant needs both original boundaries
     * and an independent word of four letters. Never break ties by screen position.
     */
    static Span openPair(List<String> words, String[] source, String[] withAlif) {
        if (source.length < 2 || words.size() > 3) return null;
        ArabicPassage query = plan(words, 7);
        if (query == null || !query.protectedLetters.isEmpty()) return null;
        String text = query.compact;
        Span found = null;
        for (int i = 0; i < source.length; i++) {
            if ((i & 63) == 0) check(null);
            if (text.equals(source[i]) || text.equals(withAlif[i])) return null;
            if (i + 1 == source.length) break;
            String a = source[i], b = source[i + 1];
            if (a.length() < 2 || b.length() < 2 || protectedWord(a) || protectedWord(b)) continue;
            boolean first = text.startsWith(a), last = text.endsWith(b);
            int ordinary = 0, sounds = 0, literal = 0;
            boolean spacing = true;
            if (first && last && text.length() == a.length() + b.length()) {
                if (query.ends[0] == a.length() && words.size() == 2) return null;
                if (query.ends[0] == a.length()) literal++;
                if (query.ends[a.length()] == text.length()) literal++;
            } else if (words.size() == 2 && words.get(0).equals(a) != words.get(1).equals(b)
                    && text.length() == a.length() + b.length()) {
                boolean changeLast = words.get(0).equals(a);
                String fixed = changeLast ? a : b, changed = changeLast ? b : a;
                if (fixed.length() < 4 || changed.length() < 3
                        || !query.soundAt(changeLast ? a.length() : 0, changed)) continue;
                sounds = literal = 1;
                spacing = false;
            } else {
                String left = withAlif[i], right = withAlif[i + 1];
                if (left != null && last && text.length() == left.length() + b.length() && text.startsWith(left)
                        || right != null && first && text.length() == a.length() + right.length() && text.endsWith(right))
                    ordinary = 1;
                else if (left != null && right != null && text.length() == left.length() + right.length()
                        && text.startsWith(left) && text.endsWith(right)) ordinary = 2;
                else continue;
                spacing = words.size() != 2 || !(words.get(0).equals(a) || words.get(0).equals(left));
                if (!spacing) literal = 2 - ordinary;
            }
            if (found != null) return null;
            found = new Span(i, i + 2, literal, sounds, ordinary, spacing, false);
        }
        return found;
    }

    private Span ordered(List<String> source, String[] withAlif, Runnable cancel, boolean reading) {
        Span best = null;
        boolean tied = false;
        for (int start = 0; start + 2 < source.size(); start++) {
            if ((start & 63) == 0) check(cancel);
            int at = 0, literal = 0, sounds = 0, ordinary = 0, anchors = 0, letters = 0;
            boolean spacing = false, shortChange = false, joinedParticle = false, literalAnchor = false;
            for (int i = start; i < source.size() && i - start < WordSpacing.MAX_WORDS; i++) {
                String word = source.get(i), expanded = withAlif == null ? null : withAlif[i];
                boolean plain = compact.startsWith(word, at);
                boolean alif = !plain && expanded != null && compact.startsWith(expanded, at);
                boolean sound = !plain && !alif;
                if (sound) {
                    if (++sounds > 2) break;
                    if (!soundAt(at, word)) {
                        if (expanded == null || !soundAt(at, expanded)) break;
                        alif = true;
                    }
                    shortChange |= word.length() < 3;
                }
                int end = at + (alif ? expanded.length() : word.length());
                boolean sameBoundary = ends[at] == end;
                int guarded = protectedLetters.nextSetBit(at);
                if (guarded >= 0 && guarded < end) {
                    if (!plain || !sameBoundary || !protectedLetters.get(at)) break;
                } else if (protectedWord(word)) {
                    // A reader needs the intact unit and two independent literal words.
                    if (!plain || reading && (i + 1 == source.size() || !attachedUnit(at, word, source.get(i + 1)))) break;
                    joinedParticle = true;
                } else if (!sound && word.length() >= 2) {
                    anchors++;
                    letters += word.length();
                    literalAnchor |= plain && sameBoundary && word.length() >= 3;
                }
                spacing |= !sameBoundary;
                if (plain && sameBoundary) literal++;
                if (alif) ordinary++;
                at = end;
                if (at != compact.length()) continue;
                int count = i + 1 - start;
                if (count < 3 || !spacing && sounds == 0 && ordinary == 0) break;
                if (reading && joinedParticle && (literal < 2 || anchors < 3 || ordinary != 0)) break;
                if (sounds > 0 && (joinedParticle || letters < 4 || anchors < (shortChange || sounds > 1 ? 2 : 1))) break;
                boolean anchoredSound = spacing && sounds > 0 && !shortChange && literalAnchor
                        && count >= 4 && compact.length() >= 15 && anchors >= 2 && letters >= 7;
                Span span = new Span(start, i + 1, literal, sounds, ordinary, spacing, anchoredSound);
                if (best == null || span.sounds < best.sounds
                        || span.sounds == best.sounds && span.literal > best.literal) {
                    best = span;
                    tied = false;
                } else if (span.sounds == best.sounds && span.literal == best.literal) tied = true;
                break;
            }
        }
        return reading && tied ? null : best;
    }

    /** Search can also recover a single edit in a compound. Never used to position the reader. */
    public TextMatch search(List<String> source, String[] withAlif, Runnable cancel) {
        Span span = ordered(source, withAlif, cancel);
        if (span != null && (span.sounds > 0 || span.ordinary > 0)) return span.asMatch();
        if (!possibleCompound || !protectedLetters.isEmpty() || compact.length() < 12) return null;
        // Compare only complete windows within one character of the supplied length.
        // Two intact neighbors of at least three letters must survive the edit.
        for (int start = 0; start + 2 < source.size(); start++) {
            if ((start & 63) == 0) check(cancel);
            int length = 0;
            for (int end = start; end < source.size() && end - start < WordSpacing.MAX_WORDS; end++) {
                String word = source.get(end);
                length += word.length();
                if (length > compact.length() + 1 || protectedWord(word)) break;
                if (length < compact.length() - 1 || end < start + 2) continue;
                TextMatch hit = compoundEdit(source.subList(start, end + 1), compact.length() - length);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private TextMatch compoundEdit(List<String> window, int delta) {
        int from = 0, to = compact.length(), anchors = 0;
        boolean changedSpacing = false;
        int left = 0, right = window.size() - 1;
        while (left < right && compact.startsWith(window.get(left), from)) {
            int length = window.get(left++).length();
            if (length >= 3) anchors++;
            changedSpacing |= ends[from] != from + length;
            from += length;
        }
        while (right > left) {
            String word = window.get(right--);
            if (!compact.startsWith(word, to - word.length())) return null;
            to -= word.length();
            if (word.length() >= 3) anchors++;
            changedSpacing |= ends[to] != to + word.length();
        }
        String original = window.get(left);
        if (anchors < 2 || !changedSpacing || original.length() < 4 || to - from < 4
                || to - from != original.length() + delta) return null;
        String typed = compact.substring(from, to);
        if (typed.equals(original) || protectedWord(typed) || TextMatch.distance(typed, original, 1) != 1) return null;
        List<String> split = new ArrayList<>(window);
        split.set(left, typed);
        TextMatch hit = TextMatch.compare(split, window, Collections.singletonMap(typed, Collections.singletonList(original)),
                Collections.emptyMap());
        return hit.accepted && hit.coverage == 1 ? hit.withSpacingRepair() : null;
    }

    /**
     * A dictionary split is only a hypothesis. Require each of its words once per occurrence,
     * inside one window of the same size. No sound or spelling edits while changing order.
     */
    public TextMatch reordered(List<String> split, List<String> source, String[] withAlif, Runnable cancel) {
        int n = split.size();
        if (!protectedLetters.isEmpty() || n < 3 || n > WordSpacing.MAX_WORDS || source.size() < n
                || !compact.equals(String.join("", split))) return null;
        // A negative may move with the verb it was attached to, never on its own.
        // Require that entire two-word unit and two other words in one source span.
        int locked = -1, offset = 0;
        for (int j = 0; j < n; j++) {
            String word = split.get(j);
            if (protectedWord(word)) {
                if (n < 4 || locked >= 0 || j + 1 == n || !attachedUnit(offset, word, split.get(j + 1))) return null;
                locked = j;
            }
            offset += word.length();
        }
        for (int start = 0; start + n <= source.size(); start++) {
            if ((start & 63) == 0) check(cancel);
            int used = 0, ordered = 0, previous = -1, expanded = 0;
            for (int i = start; i < start + n; i++) {
                String word = source.get(i);
                int found = -1;
                for (int j = 0; j < n; j++) {
                    if ((used & 1 << j) != 0) continue;
                    if (split.get(j).equals(word)) { found = j; break; }
                    if (withAlif != null && split.get(j).equals(withAlif[i])) found = j;
                }
                if (found < 0) break;
                if (found == locked && (i + 1 == start + n || !split.get(locked).equals(word)
                        || !split.get(locked + 1).equals(source.get(i + 1)))) break;
                if (!split.get(found).equals(word)) expanded++;
                used |= 1 << found;
                if (found > previous) ordered++;
                previous = found;
            }
            if (used == (1 << n) - 1 && ordered < n)
                return TextMatch.reorderedSpacing(n, ordered, expanded);
        }
        return null;
    }
}
