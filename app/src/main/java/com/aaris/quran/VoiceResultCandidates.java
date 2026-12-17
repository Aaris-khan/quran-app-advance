package com.aaris.quran;

import android.annotation.TargetApi;
import android.os.Build;
import android.os.Bundle;
import android.speech.SpeechRecognizer;

import com.aaris.quran.core.TextMatch;
import com.aaris.quran.core.VoiceTranscript;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Reads only alternatives actually supplied by the speech service. The primary
 * result is never replaced by a Quran/search winner. Optional word-span results
 * can recover a useful hypothesis that the service omitted from its whole-result
 * list, without constructing an exponential set of speculative combinations.
 */
final class VoiceResultCandidates {
    private static final int MAX_INSPECTED_RESULTS = 32;
    private static final int MAX_SPANS = 16;
    private static final int MAX_SPAN_ALTERNATIVES = 4;
    private static final int MAX_EXPANDED_CHARS = 8192;
    private static final int MAX_REPLACEMENT_CHARS = 256;

    private VoiceResultCandidates() { }

    static ArrayList<String> read(Bundle result) {
        LinkedHashMap<String,String> ordered = new LinkedHashMap<>();
        if (result == null) return new ArrayList<>();
        int primaryIndex = -1;
        String primary = null;
        try {
            List<?> raw = result.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (raw == null) return new ArrayList<>();
            for (int i = 0; i < Math.min(raw.size(), MAX_INSPECTED_RESULTS); i++) {
                Object value = raw.get(i);
                if (!(value instanceof String)) continue;
                String text = (String) value;
                String key = VoiceTranscript.boundedDisplayText(text);
                if (key.isEmpty()) continue;
                if (primary == null) { primary = text; primaryIndex = i; }
                ordered.putIfAbsent(key, text);
                if (ordered.size() == VoiceTranscript.MAX_ALTERNATIVES) break;
            }
        } catch (RuntimeException malformedResult) {
            // A malformed provider parcel must not crash the foreground reader.
            return new ArrayList<>(ordered.values());
        }
        if (Build.VERSION.SDK_INT >= 34 && primary != null
                && primary.length() <= MAX_EXPANDED_CHARS
                && ordered.size() < VoiceTranscript.MAX_ALTERNATIVES) {
            try { Api34.append(result, primaryIndex, primary, ordered); }
            catch (RuntimeException malformedOptionalData) {
                // Optional metadata never invalidates usable whole-result text.
            }
        }
        return new ArrayList<>(ordered.values());
    }

    /** Do not cut a surrogate pair or detach the next combining mark from its base. */
    private static boolean textBoundary(String value, int position) {
        if (position == 0 || position == value.length()) return true;
        if (Character.isHighSurrogate(value.charAt(position - 1))
                && Character.isLowSurrogate(value.charAt(position))) return false;
        int type = Character.getType(value.codePointAt(position));
        return type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK
                && type != Character.ENCLOSING_MARK;
    }

    private static boolean wellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }

    private static List<String> negatives(String value) {
        List<String> result = new ArrayList<>();
        for (String token : TextMatch.tokens(value)) {
            // Optional spans and rolling windows preserve the same heard boundary
            // words, including ambiguous attached particles, without classifying them globally.
            if (VoiceTranscript.preserveBoundaryWord(token))
                result.add(token);
        }
        return result;
    }

    /** Isolate API-34 classes from the Android 8+ basic recognition path. */
    @TargetApi(34)
    private static final class Api34 {
        static void append(Bundle bundle, int primaryIndex, String original, LinkedHashMap<String,String> ordered) {
            List<android.speech.AlternativeSpans> results = bundle.getParcelableArrayList(
                    SpeechRecognizer.RESULTS_ALTERNATIVES, android.speech.AlternativeSpans.class);
            if (results == null || primaryIndex >= results.size()) return;
            android.speech.AlternativeSpans result = results.get(primaryIndex);
            if (result == null) return;
            List<android.speech.AlternativeSpan> spans = result.getSpans();
            // Give each uncertain word its best provider alternative before
            // using the rest of the budget on lower-ranked variants of one word.
            for (int j = 0; j < MAX_SPAN_ALTERNATIVES; j++) {
                for (int i = 0; i < Math.min(spans.size(), MAX_SPANS); i++) {
                    android.speech.AlternativeSpan span = spans.get(i);
                    if (span == null) continue;
                    List<?> alternatives = span.getAlternatives();
                    if (j >= alternatives.size()) continue;
                    int from = span.getStartPosition(), to = span.getEndPosition();
                    if (from < 0 || to <= from || to > original.length()
                            || !textBoundary(original, from) || !textBoundary(original, to)) continue;
                    Object value = alternatives.get(j);
                    if (!(value instanceof String)) continue;
                    String replacement = (String) value;
                    if (replacement.trim().isEmpty() || replacement.length() > MAX_REPLACEMENT_CHARS
                            || !wellFormed(replacement)
                            || original.length() - (to - from) + replacement.length() > MAX_EXPANDED_CHARS) continue;
                    // Only the words touching a span can change. Include both
                    // edges in case a replacement joins or splits a negative.
                    // Avoid tokenizing the entire transcript for every variant.
                    int left = from, right = to;
                    while (left > 0 && !Character.isWhitespace(original.charAt(left-1))) left--;
                    while (right < original.length() && !Character.isWhitespace(original.charAt(right))) right++;
                    String changed = original.substring(left, from) + replacement + original.substring(to, right);
                    if (!negatives(original.substring(left, right)).equals(negatives(changed))) continue;
                    String candidate = original.substring(0, left) + changed + original.substring(right);
                    ordered.putIfAbsent(VoiceTranscript.boundedDisplayText(candidate), candidate);
                    if (ordered.size() == VoiceTranscript.MAX_ALTERNATIVES) return;
                }
            }
        }
    }
}
