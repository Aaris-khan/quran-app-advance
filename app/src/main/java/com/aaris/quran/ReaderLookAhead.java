package com.aaris.quran;

import android.content.Context;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.VoiceGlideMotion;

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
    private final int[] here = new int[2], there = new int[2];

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
    }

    private void showOpening() {
        Context context = current.getContext();
        LinearLayout panel = (LinearLayout) current.getParent();
        opening = new LinearLayout(context);
        opening.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        opening.setGravity(Gravity.CENTER_VERTICAL);
        int gap = Glass.dp(context, 8);
        String reference = source.surah + ":" + source.number;
        TextView label = Glass.text(context, reference, 13, Glass.GOLD);
        label.setContentDescription("Next ayah " + reference);
        label.setPadding(0, 0, gap, 0);
        opening.addView(label, new LinearLayout.LayoutParams(-2, -2));
        excerpt = new ArabicText(context);
        excerpt.setTypeface(current.getTypeface());
        excerpt.setTextSize(TypedValue.COMPLEX_UNIT_PX, current.getTextSize());
        excerpt.setTextDirection(View.TEXT_DIRECTION_RTL);
        excerpt.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        excerpt.setGravity(Gravity.START);
        excerpt.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        excerpt.setMaxLines(2);
        excerpt.setText(source.arabic);
        opening.addView(excerpt, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(opening, panel.indexOfChild(current) + 1, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Called on a new word or after layout, never from the animation frame loop. */
    void prepare(int offset, int leadLines, float height) {
        if (current == null || source == null || current.getLayout() == null || offset < 0
                || !current.isAttachedToWindow() || height <= 1) return;
        Layout layout = current.getLayout();
        int last = layout.getLineCount() - 1;
        int line = layout.getLineForOffset(offset);
        // Retain an already visible opening when a quick reader slows down
        // on the same line. A real rewind still clears it.
        if (opening != null && opening.getVisibility() == View.VISIBLE) leadLines = Math.max(leadLines, 3);
        if (last - line >= leadLines) {
            if (opening != null) opening.setVisibility(View.GONE);
            return;
        }
        if (next != null && next.getLayout() == null) return;
        // Measure the natural gap even after insertion, so the preview cannot
        // cause itself to stay visible when the viewport grows.
        int inserted = opening == null || opening.getVisibility() == View.GONE ? 0 : opening.getHeight();
        int lastTop = current.getTotalPaddingTop() + layout.getLineTop(last);
        boolean blocked = next == null || openingBottom(next) - inserted - lastTop > height * .80;
        if (blocked && opening == null) showOpening();
        if (opening != null) opening.setVisibility(blocked ? View.VISIBLE : View.GONE);
    }

    private int openingBottom(TextView view) {
        current.getLocationInWindow(here);
        view.getLocationInWindow(there);
        // Reserve both visible lines of the compact excerpt when room allows.
        // For the regular next card only its first line needs to enter view.
        if (view == excerpt) return there[1] - here[1] + view.getHeight();
        return there[1] - here[1] + view.getTotalPaddingTop() - view.getScrollY()
                + view.getLayout().getLineBottom(0);
    }

    /** Distances are local to the same TextView. Scrolling never changes the answer. */
    double anchor(VoiceGlideMotion motion, int line, float height) {
        Layout layout = current.getLayout();
        int last = layout.getLineCount() - 1;
        int top = current.getTotalPaddingTop() - current.getScrollY();
        int start = top + layout.getLineTop(line), end = top + layout.getLineBottom(line);
        int ahead = top + layout.getLineBottom(Math.min(last, line + motion.leadLines()));
        boolean preview = opening != null && opening.getVisibility() == View.VISIBLE;
        if (preview || last - line < motion.leadLines()) {
            TextView following = preview ? excerpt : next;
            if (following != null && following.getLayout() != null && following.getHeight() > 0)
                ahead = Math.max(ahead, openingBottom(following));
        }
        return motion.readingAnchor(height, end - start, ahead - (start + end) / 2.);
    }
}
