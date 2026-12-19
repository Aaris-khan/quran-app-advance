package com.aaris.quran;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.VoiceBiasHints;
import com.aaris.quran.core.VoiceGlideMotion;
import java.util.List;

/**
 * One in-flow opening for the live reader. Prefer the actual next card whenever both
 * lines can fit. An intervening translation or a page break can make that impossible.
 * In that case the opening sits below the Arabic, above the unchanged translation.
 * It is never a second reading target, a search result or a source of alignment.
 */
final class ReaderLookAhead {
    private QuranText current, next;
    private Ayah source;
    private LinearLayout opening;
    private TextView excerpt;
    private double neededBelow, nextLineBelow;
    private final int[] here = new int[2], there = new int[2];

    /** Window position of the visible first line before the preview is removed. */
    int openingTopFor(QuranText confirmed) {
        if (confirmed == null || confirmed != next || excerpt == null || !excerpt.isShown()
                || excerpt.getLayout() == null || excerpt.getHeight() <= 0) return Integer.MIN_VALUE;
        excerpt.getLocationInWindow(there);
        return there[1] + excerpt.getTotalPaddingTop() - excerpt.getScrollY();
    }

    boolean bind(QuranText verse, QuranText following, Ayah ayah) {
        if (current == verse && next == following && (source == ayah
                || source != null && ayah != null && source.id.equals(ayah.id))) return false;
        boolean removed = opening != null && opening.getVisibility() == View.VISIBLE && opening.getHeight() > 0;
        clear();
        current = verse;
        next = following;
        source = ayah;
        return removed;
    }

    void clear() {
        if (opening != null && opening.getParent() instanceof LinearLayout)
            ((LinearLayout) opening.getParent()).removeView(opening);
        opening = null;
        excerpt = null;
        current = next = null;
        source = null;
        neededBelow = nextLineBelow = 0;
    }

    private void showOpening() {
        Context context = current.getContext();
        LinearLayout panel = (LinearLayout) current.getParent();
        opening = new LinearLayout(context);
        opening.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        opening.setGravity(Gravity.CENTER_VERTICAL);
        opening.setBaselineAligned(false);
        int gap = Glass.dp(context, 8);
        Appearance style = Glass.appearance;
        int surface = style.effectiveSurface();
        int fill = Appearance.mix(surface, style.accent, .07f);
        GradientDrawable band = new GradientDrawable();
        band.setColor(fill);
        band.setCornerRadius(Glass.dp(context, 12));
        band.setStroke(Glass.dp(context, 1), Appearance.mix(surface, style.accent, .32f));
        opening.setBackground(band);
        opening.setPadding(gap, 0, gap, 0);
        String reference = source.surah + ":" + source.number;
        TextView label = Glass.text(context, "Next\n" + reference, 12, Appearance.readable(style.accent, fill));
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setTextDirection(View.TEXT_DIRECTION_LTR);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setContentDescription("Next ayah " + reference);
        label.setPadding(0, 0, gap, 0);
        opening.addView(label, new LinearLayout.LayoutParams(-2, -2));
        excerpt = new TextView(context);
        excerpt.setTextColor(Appearance.readable(current.getCurrentTextColor(), fill));
        excerpt.setTypeface(current.getTypeface());
        excerpt.setTextSize(TypedValue.COMPLEX_UNIT_PX, current.getTextSize());
        excerpt.setTextDirection(View.TEXT_DIRECTION_RTL);
        excerpt.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        excerpt.setGravity(Gravity.START);
        excerpt.setBreakStrategy(current.getBreakStrategy());
        excerpt.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        excerpt.setMaxLines(2);
        excerpt.setText(source.arabic);
        opening.addView(excerpt, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(opening, panel.indexOfChild(current) + 1, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Return the real successor when a confirmed ending would otherwise leave it hidden. */
    QuranText prepare(int offset, VoiceGlideMotion motion, float height, boolean primaryEnding) {
        if (current == null || source == null || current.getLayout() == null || offset < 0
                || !current.isAttachedToWindow() || height <= 1) return null;
        Layout layout = current.getLayout();
        int last = layout.getLineCount() - 1;
        int line = layout.getLineForOffset(Math.min(offset, current.length()));
        int leadLines = motion.leadLines();
        // Retain an already visible opening when a quick reader slows down
        // on the same line. A real rewind still clears it.
        boolean retained = opening != null && opening.getVisibility() == View.VISIBLE;
        if (retained) leadLines = Math.max(leadLines, 3);
        // A rapid batch can consume a whole line. On tall screens prepare
        // the opening one line earlier if one complete line will fit.
        if (leadLines == 3 && last - line == 3) {
            int top = layout.getLineTop(line), bottom = layout.getLineBottom(line);
            double center = current.getTotalPaddingTop() - current.getScrollY() + (top + bottom) / 2.;
            if (current.getHeight() + bottom - top <= center + motion.readingRoom(height, bottom - top))
                leadLines++;
        }
        if (last - line >= leadLines) {
            if (opening != null) opening.setVisibility(View.GONE);
            return null;
        }
        if (next != null && (next.getLayout() == null || next.getHeight() == 0)) return null;
        // Measure the natural gap even after insertion, so the preview cannot
        // cause itself to stay visible when the viewport grows.
        int inserted = opening == null || opening.getVisibility() == View.GONE ? 0 : opening.getHeight();
        int start = layout.getLineTop(line), end = layout.getLineBottom(line);
        // Include every remaining Arabic line, even when a fast batch brought
        // the opening into range while the reader is still two lines above it.
        double center = current.getTotalPaddingTop() - current.getScrollY() + (start + end) / 2.;
        double limit = center + motion.readingRoom(height, end - start);
        int openingLines = primaryEnding ? 2 : 1;
        boolean blocked = next == null || openingBottom(next, openingLines) - inserted > limit;
        if (primaryEnding && blocked && next != null) return next;
        if (blocked && opening == null) showOpening();
        if (opening != null) opening.setVisibility(blocked ? View.VISIBLE : View.GONE);
        if (blocked && excerpt.getLayout() != null) {
            // Use the actual shaped font, including its vowel marks and padding.
            // Prefer complete lines. On very short screens keep the source first.
            Layout lines = excerpt.getLayout();
            int count = Math.min(motion.leadLines(), lines.getLineCount());
            double room = limit - current.getHeight() - excerpt.getCompoundPaddingTop()
                    - excerpt.getCompoundPaddingBottom();
            while (count > 1 && lines.getLineBottom(count - 1) > room) count--;
            // At the last line use spare space for more of the next ayah.
            // Grow only into space below the current reading anchor, so
            // expansion cannot push the marked word up or oscillate on layout.
            if (line == last && count > 0) {
                double used = current.getHeight() + excerpt.getCompoundPaddingTop()
                        + excerpt.getCompoundPaddingBottom() - center;
                double anchor = motion.readingAnchor(height, end - start, used + lines.getLineBottom(count - 1));
                double available = height - anchor - used - Glass.dp(current.getContext(), 12);
                int maximum = Math.min(lines.getLineCount(), motion.leadLines() + 2);
                while (count < maximum && lines.getLineBottom(count) <= available) count++;
            }
            if (count > 0 && count != excerpt.getMaxLines()) excerpt.setMaxLines(count);
        }
        return null;
    }

    private int openingBottom(TextView view, int lines) {
        current.getLocationInWindow(here);
        view.getLocationInWindow(there);
        // Reserve all visible lines of the compact excerpt when room allows.
        // After the last word, reserve a second real line when available.
        if (view == excerpt) {
            opening.getLocationInWindow(there);
            return there[1] - here[1] + opening.getHeight();
        }
        return there[1] - here[1] + view.getTotalPaddingTop() - view.getScrollY()
                + view.getLayout().getLineBottom(Math.min(lines, view.getLayout().getLineCount()) - 1);
    }

    /** Distances are local to the same TextView. Scrolling never changes the answer. */
    double anchor(VoiceGlideMotion motion, int line, float height, boolean primaryEnding) {
        Layout layout = current.getLayout();
        int last = layout.getLineCount() - 1;
        int top = current.getTotalPaddingTop() - current.getScrollY();
        int start = top + layout.getLineTop(line), end = top + layout.getLineBottom(line);
        int ahead = top + layout.getLineBottom(Math.min(last, line + motion.leadLines()));
        // Speech can arrive in batches. The reader needs the following line
        // before speaking it, even when the marked line is still fully visible.
        double center = (start + end) / 2.;
        double room = motion.readingRoom(height, end - start);
        nextLineBelow = 0;
        if (line < last) {
            double required = top + layout.getLineBottom(line + 1) - center;
            if (required <= room) nextLineBelow = required;
        }
        boolean preview = opening != null && opening.getVisibility() == View.VISIBLE;
        if (preview || last - line < motion.leadLines()) {
            TextView following = preview ? excerpt : next;
            if (following != null && following.getLayout() != null && following.getHeight() > 0) {
                int bottom = openingBottom(following, primaryEnding ? 2 : 1);
                if (line == last) {
                    // A whole opening is useful on the very next frame. The
                    // remaining preview lines can arrive during the normal glide.
                    int first = bottom;
                    if (preview) {
                        following.getLocationInWindow(there);
                        first = there[1] - here[1] + following.getTotalPaddingTop()
                                - following.getScrollY() + following.getLayout().getLineBottom(0);
                    }
                    double required = first - center;
                    if (required <= room) nextLineBelow = required;
                }
                // A natural next card needs no duplicate preview. Allow its
                // second line into the clear area for quick readers too.
                if (!preview && !primaryEnding && motion.leadLines() == 3 && following.getLayout().getLineCount() > 1) {
                    Layout lines = following.getLayout();
                    int second = bottom + lines.getLineBottom(1) - lines.getLineBottom(0);
                    if (second <= center + room) bottom = second;
                }
                ahead = Math.max(ahead, bottom);
            }
        }
        neededBelow = ahead - center;
        return motion.readingAnchor(height, end - start, neededBelow);
    }

    int revealNextLine(double lineCenter, float height) {
        return nextLineBelow > 0 ? Math.max(0, (int) Math.ceil(lineCenter + nextLineBelow - height)) : 0;
    }

    boolean clipped(double lineCenter, float height) {
        return lineCenter + neededBelow > height;
    }

    /** Only the visible opening can supply context for a subsequent recognition request. */
    void addVisibleHints(List<String> hints) {
        if (excerpt == null || !excerpt.isShown() || excerpt.getLayout() == null) return;
        Rect visible = new Rect();
        if (!excerpt.getLocalVisibleRect(visible) || visible.top > excerpt.getTotalPaddingTop()) return;
        Layout lines = excerpt.getLayout();
        int count = Math.min(lines.getLineCount(), excerpt.getMaxLines());
        while (count > 0 && excerpt.getTotalPaddingTop() + lines.getLineBottom(count - 1) > visible.bottom) count--;
        if (count == 0) return;
        int end = lines.getLineEnd(count - 1);
        // An oversized word can wrap without a space. Never bias the provider
        // with part of a word or a detached vowel mark.
        while (end > 0 && end < source.arabic.length() && !Character.isWhitespace(source.arabic.charAt(end - 1))
                && !Character.isWhitespace(source.arabic.charAt(end))) end--;
        if (end > 0) hints.addAll(VoiceBiasHints.passagePhrases(source.arabic.substring(0, end), 1));
    }
}
