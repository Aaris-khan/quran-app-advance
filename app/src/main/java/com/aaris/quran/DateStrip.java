package com.aaris.quran;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.text.LineBreaker;
import android.os.Build;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.aaris.quran.core.HijriCalendar;
import com.aaris.quran.core.HijriCalendar.Today;
import java.time.format.TextStyle;
import java.util.Locale;
import static com.aaris.quran.Glass.*;

/** The same compact, physically left-to-right date pair on Today and in its details sheet. */
final class DateStrip extends LinearLayout {
    private final Half lunar, solar;
    private final Progress progress;
    private final TextView status;
    private final int reservedWidth;

    DateStrip(Context context, boolean link, boolean contrast) {
        super(context);
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackground(link ? Glass.touch(context, Surface.Kind.PANEL, contrast)
                : new Surface(context, Surface.Kind.PANEL, contrast));
        pad(this, 8, 7);
        LinearLayout dates = row(context);
        dates.setBaselineAligned(false);
        addView(dates, new LayoutParams(-1, -2));
        lunar = new Half(context, true);
        solar = new Half(context, false);
        dates.addView(lunar, new LayoutParams(0, -2, 1));
        View rule = new View(context);
        rule.setBackgroundColor(Appearance.mix(appearance.effectiveSurface(), INK, .14f));
        LayoutParams divider = new LayoutParams(dp(context, 1), -1);
        divider.setMargins(dp(context, 7), dp(context, 4), dp(context, 7), dp(context, 4));
        reservedWidth = getPaddingLeft() + getPaddingRight() + divider.width
                + divider.leftMargin + divider.rightMargin + (link ? dp(context, 16) : 0);
        dates.addView(rule, divider);
        dates.addView(solar, new LayoutParams(0, -2, 1));
        if (link) {
            Icon arrow = new Icon(context, "next");
            arrow.color = MUTED;
            dates.addView(arrow, new LayoutParams(dp(context, 16), dp(context, 18)));
        }
        status = label(context, 12, MINT);
        status.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= 29) status.setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED);
        status.setPadding(0, dp(context, 3), 0, 0);
        addView(status, new LayoutParams(-1, -2));
        progress = new Progress(context);
        LayoutParams bars = new LayoutParams(-1, dp(context, 2));
        bars.setMargins(dp(context, 3), dp(context, 5), dp(context, link ? 19 : 3), 0);
        addView(progress, bars);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Align both years even for long names, large text and split-screen windows.
        int width = (MeasureSpec.getSize(widthSpec) - reservedWidth) / 2;
        boolean singleLine = lunar.fits(width) && solar.fits(width);
        lunar.layoutMonth(singleLine);
        solar.layoutMonth(singleLine);
        super.onMeasure(widthSpec, heightSpec);
    }

    void update(Today today, String note) {
        HijriCalendar h = today.hijri;
        String month = today.civil.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
        String weekday = today.civil.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
        lunar.update(today, h.day, h.monthName, h.year, today.weekday);
        solar.update(today, today.civil.getDayOfMonth(), month, today.civil.getYear(), weekday);
        progress.lunar = (float) h.day / h.length;
        progress.solar = (float) today.civil.getDayOfMonth() / today.civil.lengthOfMonth();
        progress.invalidate();
        status.setVisibility(note.isEmpty() ? GONE : VISIBLE);
        status.setText(note);
        setContentDescription("Hijri " + h.day + " " + h.monthName + " " + h.year + ", " + today.weekday
                + ". " + weekday + ", " + today.civil.getDayOfMonth() + " " + month + " " + today.civil.getYear()
                + ". " + note + (isClickable() ? ". Date settings and Arabic digits" : ""));
    }

    private static TextView label(Context c, int size, int color) {
        TextView view = text(c, "", size, color);
        view.setTextDirection(TEXT_DIRECTION_LTR);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(0, 1.06f);
        return view;
    }

    private static SpannableString pair(String prefix, int n, int color) {
        String value = prefix + HijriCalendar.formatPaired(n);
        SpannableString result = new SpannableString(value);
        int start = value.indexOf('(');
        result.setSpan(new RelativeSizeSpan(.84f), start, value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        result.setSpan(new ForegroundColorSpan(color), start, value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return result;
    }

    private static final class Half extends LinearLayout {
        private final LiveMoonView icon;
        private final TextView day, month, weekday;
        private SpannableString inline, stacked;

        Half(Context c, boolean moon) {
            super(c);
            int width = c.getResources().getConfiguration().screenWidthDp;
            float scale = c.getResources().getConfiguration().fontScale;
            boolean compact = width < 350 || width / scale < 332;
            setOrientation(compact ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            LinearLayout labels = column(c);
            LinearLayout heading = row(c);
            icon = new LiveMoonView(c, moon);
            int size = dp(c, compact ? 36 : width >= 390 ? 54 : 46);
            (compact ? heading : this).addView(icon, new LayoutParams(size, size));
            day = label(c, 21, moon ? MINT : INK);
            day.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            heading.addView(day, new LayoutParams(0, -2, 1));
            labels.addView(heading, new LayoutParams(-1, -2));
            month = label(c, 12, INK);
            weekday = label(c, 11, MUTED);
            labels.addView(month, new LayoutParams(-1, -2));
            labels.addView(weekday, new LayoutParams(-1, -2));
            addView(labels, compact ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
        }

        void update(Today today, int number, String name, int year, String dayName) {
            icon.update(today.phase, today.night, today.hijri.whiteDays());
            day.setText(pair("", number, MUTED));
            SpannableString next = pair(name + "\u2009·\u2009", year, MUTED);
            if (!TextUtils.equals(next, inline)) {
                inline = next;
                stacked = pair(name + "\n", year, MUTED);
                requestLayout();
            }
            weekday.setText(dayName);
        }

        boolean fits(int width) {
            int room = width - (getOrientation() == HORIZONTAL ? icon.getLayoutParams().width : 0);
            return inline != null && Layout.getDesiredWidth(inline, month.getPaint()) <= room;
        }

        void layoutMonth(boolean singleLine) {
            CharSequence title = singleLine ? inline : stacked;
            if (title != null && !TextUtils.equals(title, month.getText())) month.setText(title);
        }
    }

    private static final class Progress extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float lunar, solar;

        Progress(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float gap = dp(getContext(), 10);
            float w = getWidth() / 2f - gap;
            float radius = getHeight() / 2f;
            int surface = appearance.effectiveSurface();
            paint.setColor(Appearance.mix(surface, INK, .10f));
            canvas.drawRoundRect(0, 0, w, getHeight(), radius, radius, paint);
            canvas.drawRoundRect(w + 2 * gap, 0, getWidth(), getHeight(), radius, radius, paint);
            paint.setColor(Appearance.mix(surface, MINT, .66f));
            canvas.drawRoundRect(0, 0, w * lunar, getHeight(), radius, radius, paint);
            paint.setColor(Appearance.mix(surface, 0xffd99b30, .76f));
            canvas.drawRoundRect(w + 2 * gap, 0, w + 2 * gap + w * solar, getHeight(), radius, radius, paint);
        }
    }
}
