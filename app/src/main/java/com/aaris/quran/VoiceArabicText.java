package com.aaris.quran;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import com.aaris.quran.core.VoiceBiasHints;
import java.util.List;
import java.util.Objects;

/** A source-preserving Hadith text view with an independent paint-only live-reading marker. */
final class VoiceArabicText extends ArabicText {
    private final String original;
    private final int codePointCount;
    private final RoundedTextHighlight voiceHighlight;
    private int voiceStart = -1, voiceEnd = -1, voiceInk;

    VoiceArabicText(Context context, String originalSource) {
        super(context);
        original = Objects.requireNonNull(originalSource);
        codePointCount = original.codePointCount(0, original.length());
        voiceHighlight = new RoundedTextHighlight(context);
        setText(original);
        setTextDirection(View.TEXT_DIRECTION_RTL);
        setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        setContentDescription(original);
    }

    int utf16OffsetForCodePoint(int offset) {
        return original.offsetByCodePoints(0, Math.max(0, Math.min(offset, codePointCount)));
    }

    void setVoiceRangeCodePoints(int start, int end, int background) {
        int from = utf16OffsetForCodePoint(start), to = utf16OffsetForCodePoint(end);
        if (to <= from) { clearVoiceRange(); return; }
        if (voiceStart == from && voiceEnd == to && voiceInk == background) return;
        voiceStart = from; voiceEnd = to; voiceInk = background;
        // No setText, metric span, typeface or text-size change during a speech update.
        invalidate();
    }

    List<String> voiceHints(int limit) {
        return VoiceBiasHints.passagePhrases(original, voiceStart, limit);
    }

    void clearVoiceRange() {
        if (voiceStart < 0 && voiceEnd < 0) return;
        voiceStart = voiceEnd = -1;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        voiceHighlight.draw(canvas, this, voiceStart, voiceEnd, voiceInk);
        super.onDraw(canvas);
    }
}
