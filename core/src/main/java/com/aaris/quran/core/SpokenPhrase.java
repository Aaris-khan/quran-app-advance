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
    private static final Pattern DIPHTHONG = Pattern.compile("ay(?=[^aeiouy])");
    private static final int MAX_WORDS = 10;
    private final String[] nativeWords, sounds;
    private final int count;
    private final boolean mixed;
    private final boolean devanagari;
    private final String connected;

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
                .replace("ee","i").replace("oo","u").replace("ph","f").replace('j','z');
        word = REPEAT.matcher(word).replaceAll("$1");
        return DIPHTHONG.matcher(word).replaceAll("ai");
    }

    static SpokenPhrase plan(List<String> query) {
        return plan(query, false);
    }

    static SpokenPhrase passagePlan(List<String> query) {
        return plan(query, true);
    }

    private static SpokenPhrase plan(List<String> query, boolean passage) {
        if (passage ? query.isEmpty() || query.size() > 24
                : query.isEmpty() || query.size() > MAX_WORDS || new HashSet<>(query).size() != query.size()) return null;
        String[] literal = new String[query.size()], roman = new String[query.size()];
        int letters = 0, nativeCount = 0;
        boolean hindi = false;
        for (int i = 0; i < query.size(); i++) {
            String word = query.get(i);
            if (word.length() > (passage ? 96 : 48)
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
                hindi |= word.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.DEVANAGARI);
                String value = sound(MeaningSearch.romanizeHindi(word));
                // A spoken negative is a mandatory whole source word. Never
                // allow an edit, omission or a joined sound to stand in for it.
                String particle = negativeAnchor(value);
                if (passage && value.equals("ma")) particle = "ما";
                if (passage && value.equals("vama")) particle = "وما";
                if (passage && value.equals("fama")) particle = "فما";
                if (particle != null) {
                    literal[i] = particle;
                    nativeCount++;
                } else {
                    if (value.isEmpty() || passage && value.length() < 2 || VoiceTranscript.preserveBoundaryWord(word)
                            || VoiceTranscript.preserveBoundaryWord(value)) return null;
                    roman[i] = value;
                }
                letters += value.length();
            }
        }
        if (nativeCount == query.size() || letters > (passage ? 160 : 96)) return null;
        // Dictation often writes "wa lam" separately. Bind both sounds to
        // one printed word and still require that word in the source.
        if (passage) for (int i = 1; i < literal.length; i++) {
            if ("va".equals(roman[i-1]) && ("لم".equals(literal[i]) || "لا".equals(literal[i])
                    || "لن".equals(literal[i]) || "ما".equals(literal[i]))) {
                literal[i-1] = "و" + literal[i];
                roman[i-1] = null;
                literal[i] = "";
            }
        }
        int minimum = passage ? 16 : query.size() == 1 ? 13 : 8;
        if (letters < minimum || passage && query.size() < 4 && (nativeCount > 0 || letters < 18)) return null;
        return new SpokenPhrase(literal, roman, nativeCount > 0, hindi, passage);
    }

    private static String negativeAnchor(String word) {
        switch (word) {
            case "la": return "لا";
            case "lam": return "لم";
            case "lan": return "لن";
            case "laisa": case "laysa": return "ليس";
            case "laysat": return "ليست";
            case "vala": return "ولا";
            case "valam": return "ولم";
            case "valan": return "ولن";
            default: return null;
        }
    }

    private SpokenPhrase(String[] literal, String[] roman, boolean mixed, boolean hindi, boolean passage) {
        this.devanagari = hindi;
        count = literal.length;
        this.mixed = mixed;
        nativeWords = literal;
        sounds = roman;
        connected = passage && !mixed ? REPEAT.matcher(String.join("", roman)).replaceAll("$1") : "";
        if (passage) return; // The source determines where each ayah ends.
        // Join each romanized run once. Its boundaries with Arabic remain fixed.
        for (int i = 0; i < count;) {
            if (roman[i] == null) { i++; continue; }
            int start = i;
            StringBuilder joined = new StringBuilder();
            while (i < count && roman[i] != null) joined.append(roman[i++]);
            sounds[start] = REPEAT.matcher(joined).replaceAll("$1");
        }
    }

    /**
     * Dictation can join the final sound of one ayah to the first of the next.
     * Advance by letters in this case. Require the complete aligned bodies,
     * without fuzzy edits. A short pause ending can lead to more than one
     * valid offset, so retain every offset until the next verse disambiguates.
     */
    BitSet connectedEnds(BitSet from, int start, List<String> words, String[] source) {
        if (connected.length() < 18 || source == null || source.length <= start
                || source.length - start > 24) return null;
        int first = from == null ? 0 : from.nextSetBit(0);
        if (first < 0 || first >= connected.length()) return null;
        if (from == null && connected.charAt(0) != source[start].charAt(0)) return null;
        StringBuilder written = new StringBuilder(), spoken = new StringBuilder();
        for (int i = start; i < source.length; i++) {
            String word = words.get(i), part = source[i];
            if (ArabicPassage.protectedWord(word) || WordSpacing.possibleJoinedNegative(word)) return null;
            int lam = assimilatedLam(part, word);
            append(written, part);
            append(spoken, lam < 0 ? part : part.substring(0,lam) + part.substring(lam + 1));
            if (spoken.length() > connected.length() - first + 2) return null;
            if (from == null && i == start && i + 1 < source.length
                    && !connected.startsWith(written.toString()) && !connected.startsWith(spoken.toString())) return null;
        }
        BitSet ends = new BitSet();
        String full = written.toString(), assimilated = spoken.toString();
        for (int offset = first; offset >= 0; offset = from == null ? -1 : from.nextSetBit(offset + 1)) {
            addEnd(ends, offset, full);
            if (!full.equals(assimilated)) addEnd(ends, offset, assimilated);
        }
        return ends.isEmpty() ? null : ends;
    }

    private void addEnd(BitSet ends, int offset, String actual) {
        int n = actual.length();
        if (n < 4) return;
        if (connected.startsWith(actual, offset)) ends.set(offset + n);
        int pause = "aiu".indexOf(actual.charAt(n - 1)) >= 0 ? 1
                : n >= 5 && actual.endsWith("n") && "aiu".indexOf(actual.charAt(n - 2)) >= 0 ? 2 : 0;
        if (pause > 0 && connected.regionMatches(offset, actual, 0, n - pause)) ends.set(offset + n - pause);
    }

    boolean complete(BitSet ends) { return ends != null && ends.get(connected.length()); }

    /**
     * Consume one complete ayah body in order. A Roman run may have
     * different spaces, but must stop at every native or negative anchor
     * and at the verse boundary. No omissions or truncated final words.
     */
    int consumeAyah(int from, int start, List<String> words, String[] expanded, String[] source) {
        if (source == null || source.length - start < 2 || source.length - start > 24 || from + 2 > count)
            return -1;
        int q = from, pos = start, edits = 0;
        while (pos < source.length) {
            if (q == count) return -1;
            if (nativeWords[q] != null) {
                if (!nativeWords[q].equals(words.get(pos))
                        && (expanded == null || !nativeWords[q].equals(expanded[pos]))) return -1;
                pos++;
                q++;
                if (q < count && "".equals(nativeWords[q])) q++;
                continue;
            }
            if (sounds[q].charAt(0) != source[pos].charAt(0)) return -1;
            int boundary = q + 1;
            while (boundary < count && nativeWords[boundary] == null) boundary++;
            StringBuilder written = new StringBuilder(), spoken = new StringBuilder();
            while (pos < source.length) {
                String word = words.get(pos);
                if (pos > start && boundary < count && (nativeWords[boundary].equals(word)
                        || expanded != null && nativeWords[boundary].equals(expanded[pos]))) break;
                if (ArabicPassage.protectedWord(word) || WordSpacing.possibleJoinedNegative(word)) return -1;
                String part = source[pos++];
                append(written, part);
                int lam = assimilatedLam(part, word);
                append(spoken, lam < 0 ? part : part.substring(0, lam) + part.substring(lam + 1));
            }
            if (written.length() == 0) return -1;
            String full = written.toString(), assimilated = spoken.toString();
            StringBuilder heard = new StringBuilder();
            int best = 2, next = -1;
            for (int end = q; end < boundary; end++) {
                append(heard, sounds[end]);
                if (heard.length() > full.length() + 1) break;
                if (heard.length() < assimilated.length() - 3 || pos < source.length && end + 1 != boundary) continue;
                String target = heard.toString();
                int budget = target.length() >= 10 && edits == 0 ? 1 : 0;
                int cost = pauseDistance(target, full, budget);
                if (cost > 0 && !full.equals(assimilated))
                    cost = Math.min(cost, pauseDistance(target, assimilated, budget));
                if (cost > budget) continue;
                if (cost < best) { best = cost; next = end + 1; }
                else if (cost == best) next = -1;
            }
            if (next < 0) return -1;
            q = next;
            edits += best;
        }
        return q - from >= 2 ? q : -1;
    }

    TextMatch match(List<String> words, String[] expanded, String[] source) {
        if (source == null) return null;
        int best = 4;
        for (int start = 0; start < words.size(); start++) {
            int pos = start, edits = 0;
            for (int i = 0; i < count;) {
                if (pos >= source.length) { edits = 4; break; }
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
                if (!mixed && count <= 2) budget = Math.min(budget, target.length() / 10);
                else if (devanagari && target.length() >= 12) budget = Math.min(3 - edits, target.length() / 5);
                String first = source[pos];
                if (target.charAt(0) != first.charAt(0) && !(first.startsWith("l") && target.startsWith("al"))) {
                    edits = 4; break;
                }
                StringBuilder run = new StringBuilder(), assimilated = null;
                int end = -1, cost = budget + 1;
                int longest = 0;
                int spanLimit = count <= 2 && !mixed ? 7 : i - from + 2;
                for (int j = pos; j < Math.min(source.length, pos + spanLimit); j++) {
                    if (ArabicPassage.protectedWord(words.get(j)) || WordSpacing.possibleJoinedNegative(words.get(j))) break;
                    String part = source[j];
                    int before = run.length();
                    int article = assimilatedLam(part, words.get(j));
                    if (article >= 0 && assimilated == null) assimilated = new StringBuilder(run);
                    if (assimilated != null) append(assimilated, article < 0 ? part :
                            part.substring(0, article) + part.substring(article + 1));
                    append(run, part);
                    longest = Math.max(longest, part.length());
                    boolean gapAllowed = !mixed && count >= 3 && target.length() >= 12;
                    boolean truncated = i == count && count >= 2 && j > pos && target.length() >= 10
                            && target.length() - before >= 3 && run.length() > target.length()
                            && run.length() <= target.length() + 6;
                    if (!truncated && (assimilated == null ? run.length() : assimilated.length())
                            > target.length() + budget + 2 + (gapAllowed ? longest : 0)) break;
                    if (run.length() < target.length() - budget || j == start && i == count) continue;
                    if (i < count && (j+1 >= source.length || !nativeWords[i].equals(words.get(j+1))
                            && (expanded == null || !nativeWords[i].equals(expanded[j+1])))) continue;
                    String actual = run.toString();
                    int distance = pauseDistance(target, actual, budget);
                    if (distance > 0 && assimilated != null)
                        distance = Math.min(distance, pauseDistance(target, assimilated.toString(), budget));
                    if (distance > 0 && truncated && actual.startsWith(target)) distance = 1;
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
            if (edits < best && pos - start >= Math.max(2, count - 1)) best = edits;
            if (best == 0) break;
        }
        return best > 3 ? null : TextMatch.pronunciation(count, count, .995 - .022 * best, 1, 1);
    }

    private static void append(StringBuilder run, String part) {
        int n = run.length();
        int start = n > 0 && run.charAt(n - 1) == part.charAt(0) ? 1 : 0;
        run.append(part, start, part.length());
    }

    // Sun letters assimilate only the lam of an attested definite article.
    // Keep the written reading in parallel, since speakers also spell it out.
    private static int assimilatedLam(String part, String arabic) {
        int al = arabic.indexOf("ال");
        if (al < 0 || al > 1 || al + 2 >= arabic.length()
                || "تثدذرزسشصضطظلن".indexOf(arabic.charAt(al + 2)) < 0) return -1;
        // The sound key already collapses doubled consonants. In e.g. الله
        // the one remaining l belongs to the stem as well as the article.
        if (arabic.charAt(al + 2) == 'ل') return -1;
        int lam = part.indexOf('l');
        return lam >= 0 && lam <= 2 && lam + 1 < part.length() ? lam : -1;
    }

    private static int pauseDistance(String target, String actual, int budget) {
        int distance = TextMatch.distance(target, actual, budget);
        // Common pause forms can lose a final short vowel or tanwin.
        int n = actual.length();
        if (distance > 0 && n >= 4 && "aiu".indexOf(actual.charAt(n-1)) >= 0)
            distance = Math.min(distance, TextMatch.distance(target,actual.substring(0,n-1),budget));
        if (distance > 0 && n >= 5 && actual.endsWith("an") && target.endsWith("a"))
            distance = Math.min(distance, TextMatch.distance(target,actual.substring(0,n-1),budget));
        if (distance > 0 && n >= 5 && actual.endsWith("n") && "aiu".indexOf(actual.charAt(n-2)) >= 0)
            distance = Math.min(distance, TextMatch.distance(target,actual.substring(0,n-2),budget));
        return distance;
    }

    /** Candidate generation only. A common consonant or vowel never
     * authorizes a result. Every candidate still passes match() in full. */
    static final class Index {
        private static final int RADIX = 26;
        private static final int MAX_EXTRA = 72;
        private final BitSet[] grams = new BitSet[RADIX * RADIX * RADIX];
        private final int documents;

        Index(List<String[]> aligned) {
            documents = aligned.size();
            for (int doc = 0; doc < documents; doc++) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                String[] parts = aligned.get(doc);
                if (parts == null) continue;
                StringBuilder value = new StringBuilder();
                for (String part : parts) append(value, part);
                for (int i = 2; i < value.length(); i++) {
                    int gram = key(value, i);
                    if (grams[gram] == null) grams[gram] = new BitSet();
                    grams[gram].set(doc);
                }
            }
        }

        private static int key(CharSequence word, int end) {
            return ((word.charAt(end - 2) - 'a') * RADIX + word.charAt(end - 1) - 'a') * RADIX
                    + word.charAt(end) - 'a';
        }

        void expand(SpokenPhrase plan, Set<Integer> pool) {
            // An Arabic or negative anchor already supplies lexical postings.
            // For a Latin/Indic run, even every space may be in the wrong place.
            if (documents == 0 || plan.mixed && plan.nativeWords.length < 3) return;
            String longest = "";
            for (String part : plan.sounds)
                if (part != null && part.length() > longest.length()) longest = part;
            if (longest.length() < 8) return;
            byte[] hits = new byte[documents];
            BitSet distinct = new BitSet();
            int maximum = 0;
            for (int i = 2; i < longest.length(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                int key = key(longest, i);
                if (distinct.get(key)) continue;
                distinct.set(key);
                BitSet docs = grams[key];
                if (docs == null) continue;
                for (int d = docs.nextSetBit(0); d >= 0; d = docs.nextSetBit(d + 1))
                    maximum = Math.max(maximum, ++hits[d]);
            }
            int minimum = Math.max(3, distinct.cardinality() / 3);
            int added = 0;
            for (int score = maximum; score >= minimum; score--) {
                for (int d = 0; d < documents; d++)
                    if (hits[d] == score && pool.add(d) && ++added == MAX_EXTRA) return;
            }
        }
    }
}
