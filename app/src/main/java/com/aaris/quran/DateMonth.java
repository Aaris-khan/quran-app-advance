package com.aaris.quran;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.aaris.quran.core.HijriCalendar;
import com.aaris.quran.core.SkyClock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Function;
import static com.aaris.quran.Glass.*;

/** A read-only date browser. Only a chosen civil date survives between renders. */
final class DateMonth extends LinearLayout {
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM uuuu", Locale.ENGLISH);
    private final TextView title, range, summary;
    private final LinearLayout grid;
    private final TextView[] days = new TextView[32];
    private final Runnable refresh;
    private final Function<SkyClock.SunTimes, String> clock;
    private LocalDate selected, visibleDay, highlighted;
    private int drawnOffset;
    private boolean followToday = true;

    DateMonth(Context context, Runnable refresh, Function<SkyClock.SunTimes, String> clock) {
        super(context);
        this.refresh = refresh;
        this.clock = clock;
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setOrientation(VERTICAL);
        LinearLayout header = row(context);
        addView(header);
        arrow(header, -1);
        LinearLayout titles = column(context);
        title = centre(17, INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        range = centre(12, MINT);
        titles.addView(title);
        titles.addView(range);
        header.addView(titles, new LayoutParams(0, -2, 1));
        arrow(header, 1);
        LinearLayout days = row(context);
        addView(days);
        for (String name : new String[]{"Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"}) {
            TextView label = centre(12, MUTED);
            label.setText(name);
            pad(label, 0, 4);
            days.addView(label, new LayoutParams(0, -2, 1));
        }
        grid = column(context);
        addView(grid);
        TextView legend = centre(12, MUTED);
        legend.setText("Gregorian above · Daytime Hijri below");
        pad(legend, 2, 4);
        addView(legend);
        summary = centre(14, INK);
        summary.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        pad(summary, 4, 6);
        addView(summary);
        TextView today = centre(14, MINT);
        today.setText("Back to today");
        today.setMinimumHeight(dp(context, 48));
        today.setBackground(roundedTouch(context, Color.TRANSPARENT, MINT, 10));
        today.setFocusable(true);
        today.setOnClickListener(v -> {
            followToday = true;
            refresh.run();
        });
        addView(today, new LayoutParams(-1, -2));
    }

    private TextView centre(int size, int color) {
        TextView label = text(getContext(), "", size, color);
        label.setGravity(Gravity.CENTER);
        label.setTextDirection(TEXT_DIRECTION_LTR);
        label.setIncludeFontPadding(false);
        return label;
    }

    private void arrow(LinearLayout parent, int months) {
        Context c = getContext();
        FrameLayout button = new FrameLayout(c);
        boolean next = months > 0;
        button.setContentDescription(next ? "Next month" : "Previous month");
        button.setFocusable(true);
        button.setBackground(roundedTouch(c, Color.TRANSPARENT, Color.TRANSPARENT, 12));
        Icon arrow = new Icon(c, next ? "next" : "back");
        arrow.color = INK;
        button.addView(arrow, new FrameLayout.LayoutParams(dp(c, 22), dp(c, 22), Gravity.CENTER));
        button.setOnClickListener(v -> choose(selected.plusMonths(months)));
        parent.addView(button, new LayoutParams(dp(c, 48), dp(c, 48)));
    }

    private void choose(LocalDate day) {
        followToday = false;
        selected = day;
        refresh.run();
    }

    private static String full(HijriCalendar h) {
        return h.day + " " + h.monthName + " " + h.year;
    }

    private void drawMonth(LocalDate today, int offset) {
        YearMonth month = YearMonth.from(selected);
        LocalDate first = month.atDay(1);
        HijriCalendar start = HijriCalendar.from(first, offset);
        HijriCalendar end = HijriCalendar.from(month.atEndOfMonth(), offset);
        title.setText(MONTH.format(first));
        range.setText((start.month == end.month ? "" : start.monthName
                + (start.year == end.year ? "" : " " + start.year) + " – ") + end.monthName + " " + end.year);
        grid.removeAllViews();
        int lead = first.getDayOfWeek().getValue() - 1;
        for (int week = 0; week < lead + month.lengthOfMonth(); week += 7) {
            LinearLayout line = row(getContext());
            line.setBaselineAligned(false);
            grid.addView(line);
            for (int col = 0; col < 7; col++) {
                int day = week + col - lead + 1;
                View cell = day < 1 || day > month.lengthOfMonth() ? new View(getContext())
                        : dayCell(month.atDay(day), today, offset);
                line.addView(cell, new LayoutParams(0, -2, 1));
            }
        }
        visibleDay = today;
        highlighted = selected;
        drawnOffset = offset;
    }

    private View dayCell(LocalDate date, LocalDate today, int offset) {
        HijriCalendar h = HijriCalendar.from(date, offset);
        TextView cell = centre(15, INK);
        cell.setMinimumHeight(dp(getContext(), 48));
        cell.setFocusable(true);
        cell.setContentDescription(DAY.format(date) + ", " + full(h) + (date.equals(today) ? ", today" : ""));
        cell.setOnClickListener(v -> choose(date));
        days[date.getDayOfMonth()] = cell;
        highlight(date, today, h);
        return cell;
    }

    private void highlight(LocalDate date, LocalDate today, HijriCalendar h) {
        TextView cell = days[date.getDayOfMonth()];
        cell.setSelected(date.equals(selected));
        int surface = appearance.effectiveSurface();
        int fill = cell.isSelected() ? Appearance.mix(surface, MINT, .21f) : surface;
        int border = date.equals(today) ? MINT : Color.TRANSPARENT;
        cell.setBackground(roundedTouch(getContext(), fill, border, 9));
        cell.setTextColor(Appearance.readable(INK, fill));
        String primary = date.getDayOfMonth() + "\n";
        SpannableString both = new SpannableString(primary + h.day);
        both.setSpan(new RelativeSizeSpan(.78f), primary.length(), both.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        both.setSpan(new ForegroundColorSpan(Appearance.readable(MINT, fill)), primary.length(),
                both.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        cell.setText(both);
    }

    void update(SunsetSchedule schedule, int offset, boolean maghrib) {
        LocalDate today = schedule.now.toLocalDate();
        if (followToday) selected = today;
        if (!today.equals(visibleDay) || !YearMonth.from(selected).equals(YearMonth.from(highlighted))
                || offset != drawnOffset) {
            drawMonth(today, offset);
        } else if (!selected.equals(highlighted)) {
            // Keep the tapped cell and its accessibility focus when browsing the same month.
            highlight(highlighted, today, HijriCalendar.from(highlighted, offset));
            highlight(selected, today, HijriCalendar.from(selected, offset));
            highlighted = selected;
        }
        HijriCalendar day = HijriCalendar.from(selected, offset);
        HijriCalendar next = HijriCalendar.from(selected.plusDays(1), offset);
        SkyClock.SunTimes sun = schedule.forDay(selected);
        String where = schedule.place == null ? "" : schedule.place.name + " ";
        if (schedule.near != null) where = "Near " + schedule.near.name + " · ";
        if (schedule.zoneOnly) where = "Time zone estimate · " + where;
        String sunset = (sun.estimated ? where + "sunset ≈ "
                : (schedule.automatic || schedule.place != null ? "Sunset unavailable · " : "")
                + "Fixed Maghrib · ") + clock.apply(sun);
        if (sun.estimated && !sun.setAt.toLocalDate().equals(selected)) sunset += " on " + DAY.format(sun.setAt);
        String boundary = maghrib ? (sun.estimated ? "After sunset" : "After Maghrib") : "At midnight";
        String event = day.occasion();
        String note = DAY.format(selected) + " · " + full(day) + (event.isEmpty() ? "" : "\n" + event)
                + "\n" + sunset + "\n" + boundary + " · " + full(next);
        if (schedule.checkClock) note += "\nCheck your phone time zone.";
        else if (schedule.mismatch || (!schedule.automatic && schedule.place != null)) {
            note += schedule.cityClock ? "\nCity time" : "\nPhone time";
        }
        if (!note.contentEquals(summary.getText())) summary.setText(note);
    }
}
