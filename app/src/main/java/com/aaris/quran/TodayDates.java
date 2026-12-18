package com.aaris.quran;

import android.app.AlertDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.aaris.quran.core.HijriCalendar;
import com.aaris.quran.core.HijriCalendar.Today;
import com.aaris.quran.core.SkyClock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import static com.aaris.quran.Glass.*;
import static com.aaris.quran.core.HijriCalendar.arabicDigits;
import static com.aaris.quran.core.HijriCalendar.formatPaired;

/** Owns only the date strip, conditional reader shortcuts and the existing bottom sheet. */
final class TodayDates extends LinearLayout {
    private static final DateTimeFormatter CIVIL_DATE = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final SharedPreferences prefs;
    private final DateStrip card;
    private final TextView juz, kahf;
    private final boolean contrast;
    private final Supplier<ZonedDateTime> clockSource;
    private final Runnable tick = this::refresh;
    private final BroadcastReceiver clockChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (watchingClock) refresh();
        }
    };
    private boolean watchingClock;
    private Today today;
    private Details details;

    TodayDates(Context context, boolean contrast, Supplier<LinearLayout> sheet, BiConsumer<Integer,Integer> open) {
        this(context, contrast, sheet, open, ZonedDateTime::now);
    }

    TodayDates(Context context, boolean contrast, Supplier<LinearLayout> sheet, BiConsumer<Integer,Integer> open,
               Supplier<ZonedDateTime> clockSource) {
        super(context);
        this.contrast = contrast;
        this.clockSource = clockSource;
        prefs = context.getSharedPreferences("today_dates", Context.MODE_PRIVATE);
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        card = new DateStrip(context, true, contrast);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            LinearLayout page = sheet.get();
            details = new Details();
            page.addView(details, new LayoutParams(-1, -2));
            refresh();
        });
        addView(Glass.cardMotion(card), new LayoutParams(-1, -2));
        LinearLayout shortcuts = row(context);
        shortcuts.setBaselineAligned(false);
        addView(shortcuts, new LayoutParams(-1, -2));
        juz = choice("", () -> {
            // A tap can reach the main thread before the minute tick or a time-change broadcast.
            refresh();
            int[] target = today.hijri.juzStart();
            if (target != null) open.accept(target[0], target[1]);
        });
        kahf = choice("Al-Kahf · 18 (١٨)", () -> {
            refresh();
            if (today.friday) open.accept(18, 1);
        });
        addChoice(shortcuts, juz, 6);
        addChoice(shortcuts, kahf, 6);
        setPadding(0, 0, 0, dp(context, 12));
        refresh();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        watchClock(getWindowVisibility() == VISIBLE);
    }

    @Override protected void onDetachedFromWindow() {
        watchClock(false);
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        watchClock(visibility == VISIBLE && isAttachedToWindow());
    }

    private void watchClock(boolean visible) {
        if (visible == watchingClock) return;
        if (visible) {
            IntentFilter changes = new IntentFilter(Intent.ACTION_TIME_CHANGED);
            changes.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            changes.addAction(Intent.ACTION_DATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                getContext().registerReceiver(clockChanges, changes, Context.RECEIVER_NOT_EXPORTED);
            } else {
                getContext().registerReceiver(clockChanges, changes);
            }
            watchingClock = true;
            refresh();
        } else {
            watchingClock = false;
            removeCallbacks(tick);
            getContext().unregisterReceiver(clockChanges);
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) refresh();
    }

    private City city() {
        String name = prefs.getString("city", "");
        for (City city : CITIES) if (city.name.equals(name)) return city;
        return null;
    }

    private LocalTime manual() {
        int minutes = prefs.getInt("minutes", -1);
        if (minutes < 0 || minutes >= 1440) return SkyClock.DEFAULT_MAGHRIB;
        LocalTime local = LocalTime.of(minutes / 60, minutes % 60);
        return SkyClock.validMaghrib(local) ? local : SkyClock.DEFAULT_MAGHRIB;
    }

    private String clock(LocalTime time) {
        String format = DateFormat.is24HourFormat(getContext()) ? "HH:mm" : "h:mm a";
        return time.format(DateTimeFormatter.ofPattern(format, Locale.ENGLISH));
    }

    private String sunsetClock(SkyClock.SunTimes sun) {
        String label = clock(sun.sunset);
        ZonedDateTime set = sun.setAt;
        if (set != null && set.getZone().getRules().getValidOffsets(set.toLocalDateTime()).size() > 1) {
            label += ZoneOffset.UTC.equals(set.getOffset()) ? " (UTC)" : " (UTC" + set.getOffset() + ")";
        }
        return label;
    }

    private String calendarNote(City city, LocalTime fixed) {
        String note = today.hijri.occasion();
        if (today.ramadanNight != 0) {
            note = (today.oddNight != 0 ? "Ramadan  ·  Odd night " : "Ramadan  ·  Night ")
                    + formatPaired(today.ramadanNight);
        } else if (today.ramadanFast != 0) {
            note = "Fast " + formatPaired(today.ramadanFast);
        }
        if (today.expectedFirstFast != null) {
            return (note.isEmpty() ? "" : note + "\n")
                    + "First fast expected on " + CIVIL_DATE.format(today.expectedFirstFast);
        }
        if (today.expectedEid != null) {
            return "Eid al-Fitr expected on " + CIVIL_DATE.format(today.expectedEid);
        }
        boolean upcomingToday = today.ramadanNight != 0 && !today.afterSunset;
        if (city == null || !today.sun.estimated || (today.ramadanFast == 0 && !upcomingToday)) return note;

        // The next fast can already have started in the city before the phone reaches
        // midnight. Use the following sunset, never the time of an iftar that has passed.
        SkyClock.SunTimes end = today.afterSunset
                ? SkyClock.solar(today.civil.plusDays(1), today.sun.setAt.getZone(), city.lat, city.lon, fixed)
                : today.sun;
        if (!end.estimated) return note;
        note += "  ·  " + city.name + " Iftar ≈ " + sunsetClock(end);
        if (today.afterSunset) note += " on " + CIVIL_DATE.format(end.setAt);
        if (!end.setAt.getOffset().equals(end.setAt.withZoneSameInstant(INDIA).getOffset())) {
            note += " (phone time)";
        }
        return note;
    }

    private void refresh() {
        removeCallbacks(tick);
        ZonedDateTime now = clockSource.get();
        City city = city();
        LocalTime fixed = manual();
        SkyClock.SunTimes sun = city == null ? SkyClock.fixed(fixed)
                : SkyClock.solar(now.toLocalDate(), now.getZone(), city.lat, city.lon, fixed);
        today = new Today(now, prefs.getInt("offset", 0), prefs.getBoolean("maghrib", true), sun);
        HijriCalendar h = today.hijri;
        String note = calendarNote(city, fixed);
        card.update(today, note);
        juz.setVisibility(h.month == 9 ? VISIBLE : GONE);
        if (h.month == 9) juz.setText("Juz " + formatPaired(h.day));
        kahf.setVisibility(today.friday ? VISIBLE : GONE);
        if (details != null) details.update(note, city);
        // The selected boundary, midnight, dawn and solar estimates all have minute precision.
        // An open sheet shares the same clock. Never schedule an alarm or run in the background.
        if (watchingClock) {
            postDelayed(tick, 60020L - now.getSecond() * 1000L - now.getNano() / 1000000L);
        }
    }

    private TextView choice(String title, Runnable action) {
        TextView v = text(getContext(), title, 14, INK);
        v.setGravity(Gravity.CENTER);
        v.setTextDirection(TEXT_DIRECTION_LTR);
        v.setMinimumHeight(dp(getContext(), 48));
        v.setFocusable(true);
        v.setOnClickListener(b -> {
            b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        select(v, false);
        return v;
    }

    private void select(TextView v, boolean selected) {
        int surface = appearance.effectiveSurface();
        int fill = Appearance.mix(surface, MINT, selected ? .16f : .035f);
        v.setSelected(selected);
        v.setTextColor(Appearance.readable(selected ? MINT : INK, fill));
        int stroke = selected ? MINT : Appearance.mix(surface, INK, .13f);
        v.setBackground(Glass.roundedTouch(getContext(), fill, stroke, Math.min(appearance.corners, 12)));
    }

    private void addChoice(LinearLayout group, TextView v, int top) {
        LayoutParams size = new LayoutParams(0, -2, 1);
        int margin = dp(getContext(), 2);
        size.setMargins(margin, dp(getContext(), top), margin, 0);
        group.addView(v, size);
    }

    private final class Details extends LinearLayout {
        private Dialog picker;
        private final DateStrip preview;
        private final TextView info, events, location, time, sunset, midnight;
        private final TextView[] offsets = new TextView[5], digits = new TextView[10];

        Details() {
            super(TodayDates.this.getContext());
            Context c = getContext();
            setOrientation(VERTICAL);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            preview = new DateStrip(c, false, contrast);
            addView(preview, new LayoutParams(-1, -2));
            info = text(c, "", 13, MUTED);
            pad(info, 2, 5);
            info.setTextDirection(TEXT_DIRECTION_LTR);
            addView(info);
            events = text(c, "", 13, MINT);
            addView(events);

            heading("Arabic digits");
            // Two rows preserve a comfortable reading size on narrow phones.
            LinearLayout numbers = null;
            int across = getResources().getConfiguration().screenWidthDp >= 540 ? 10 : 5;
            for (int i = 0; i < digits.length; i++) {
                if (i % across == 0) numbers = group();
                String latin = Integer.toString(i);
                TextView digit = text(c, arabicDigits(latin) + "\n" + latin, 16, INK);
                digit.setGravity(Gravity.CENTER);
                digit.setTextDirection(TEXT_DIRECTION_LTR);
                digit.setContentDescription(latin + " in Arabic and Western digits");
                pad(digit, 0, 3);
                addChoice(numbers, digit, 4);
                digits[i] = digit;
            }
            heading("Moon adjustment · days");
            LinearLayout days = group();
            for (int i = 0; i < offsets.length; i++) {
                int value = i - 2;
                offsets[i] = choice(value > 0 ? "+" + value : String.valueOf(value), () -> {
                    prefs.edit().putInt("offset", value).apply();
                    refresh();
                });
                addChoice(days, offsets[i], 4);
            }
            heading("Change the Hijri date at");
            LinearLayout switches = group();
            sunset = choice("Maghrib", () -> switchDay(true));
            midnight = choice(clock(LocalTime.MIDNIGHT), () -> switchDay(false));
            addChoice(switches, sunset, 4);
            addChoice(switches, midnight, 4);
            LinearLayout source = group();
            location = choice("", this::chooseCity);
            time = choice("", this::chooseTime);
            addChoice(source, location, 6);
            addChoice(source, time, 6);
            TextView advice = text(c, "Dates are calculated offline. Adjust for your local moon sighting. "
                    + "For iftar, confirm the time with your local mosque.", 12, MUTED);
            pad(advice, 2, 8);
            addView(advice);
        }

        @Override protected void onDetachedFromWindow() {
            if (picker != null) picker.dismiss();
            if (details == this) details = null;
            super.onDetachedFromWindow();
        }

        private void heading(String title) {
            TextView label = text(getContext(), title, 14, INK);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setPadding(0, dp(getContext(), 10), 0, 0);
            addView(label);
        }

        private LinearLayout group() {
            LinearLayout group = row(getContext());
            group.setBaselineAligned(false);
            addView(group, new LayoutParams(-1, -2));
            return group;
        }

        private void switchDay(boolean maghrib) {
            prefs.edit().putBoolean("maghrib", maghrib).apply();
            refresh();
        }

        private void chooseCity() {
            String[] names = new String[CITIES.length + 1];
            names[0] = "Use fixed time · " + clock(manual());
            int selected = 0;
            for (int i = 0; i < CITIES.length; i++) {
                names[i + 1] = CITIES[i].name;
                if (CITIES[i] == city()) selected = i + 1;
            }
            picker = new AlertDialog.Builder(getContext()).setTitle("Sunset city · India")
                    .setSingleChoiceItems(names, selected, (dialog, index) -> {
                        prefs.edit().putString("city", index == 0 ? "" : CITIES[index - 1].name).apply();
                        dialog.dismiss();
                        refresh();
                    }).setNegativeButton("Cancel", null).show();
        }

        private void chooseTime() {
            LocalTime initial = today.sun.sunset;
            if (!SkyClock.validMaghrib(initial)) initial = manual();
            TimePickerDialog dialog = new TimePickerDialog(getContext(), (picker, hour, minute) -> {
                if (!SkyClock.validMaghrib(LocalTime.of(hour, minute))) {
                    Toast.makeText(getContext(), "Choose a Maghrib time from noon to 11:59 PM.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                prefs.edit().remove("city").putInt("minutes", hour * 60 + minute).apply();
                refresh();
            }, initial.getHour(), initial.getMinute(), DateFormat.is24HourFormat(getContext()));
            dialog.setTitle("Set fixed Maghrib time");
            picker = dialog;
            dialog.show();
        }

        private void update(String note, City chosen) {
            HijriCalendar h = today.hijri;
            preview.update(today, note);
            info.setText(h.monthName + " · " + formatPaired(h.month) + " / 12  ·  "
                    + today.civil.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
                    + " · " + formatPaired(today.civil.getMonthValue()) + " / 12"
                    + "\n" + (today.sun.estimated ? "Estimated sunset · phone time" : "Fixed Maghrib")
                    + (chosen != null && !today.sun.estimated ? " · City estimate unavailable" : "")
                    + " · " + sunsetClock(today.sun) + (today.rolledOver ? " · New Hijri day" : ""));
            String hints = h.sacredMonth() ? "Sacred month" : "";
            if (h.whiteDays()) hints += (hints.isEmpty() ? "" : " · ") +
                    (h.month == 9 ? "Ayyam al-Bid" : "Ayyam al-Bid · White days");
            if (today.sightingEvening) hints += (hints.isEmpty() ? "" : "\n")
                    + "Crescent sighting evening. Check the new month locally before adjusting.";
            events.setVisibility(hints.isEmpty() ? GONE : VISIBLE);
            events.setText(hints);
            String marked = Integer.toString(h.day);
            for (int i = 0; i < digits.length; i++) select(digits[i], marked.indexOf('0' + i) >= 0);
            int offset = HijriCalendar.clampOffset(prefs.getInt("offset", 0));
            for (int i = 0; i < offsets.length; i++) select(offsets[i], i - 2 == offset);
            boolean atSunset = prefs.getBoolean("maghrib", true);
            midnight.setText(clock(LocalTime.MIDNIGHT));
            select(sunset, atSunset);
            select(midnight, !atSunset);
            location.setText(chosen == null ? "Choose city" : chosen.name);
            time.setText(today.sun.estimated ? "Set fixed time" : "Fixed · " + clock(manual()));
            select(location, today.sun.estimated);
            select(time, !today.sun.estimated);
        }
    }

    private static final class City {
        final String name;
        final double lat, lon;
        City(String name, double lat, double lon) {
            this.name = name;
            this.lat = lat;
            this.lon = lon;
        }
    }

    // Approximate city centres. Choosing a city never requests or transmits a device location.
    private static final City[] CITIES = {
        new City("Agra", 27.18, 78.01), new City("Ahmedabad", 23.02, 72.57),
        new City("Aligarh", 27.90, 78.09), new City("Bengaluru", 12.97, 77.59),
        new City("Bhopal", 23.26, 77.41), new City("Chennai", 13.08, 80.27),
        new City("Delhi", 28.61, 77.21), new City("Guwahati", 26.14, 91.74),
        new City("Hyderabad", 17.39, 78.49), new City("Jaipur", 26.91, 75.79),
        new City("Kanpur", 26.45, 80.33), new City("Kochi", 9.93, 76.27),
        new City("Kolkata", 22.57, 88.36), new City("Kozhikode", 11.26, 75.78),
        new City("Lucknow", 26.85, 80.95), new City("Mumbai", 19.08, 72.88),
        new City("Nagpur", 21.15, 79.09), new City("Patna", 25.59, 85.14),
        new City("Pune", 18.52, 73.86), new City("Srinagar", 34.08, 74.80),
        new City("Surat", 21.17, 72.83), new City("Varanasi", 25.32, 82.97)
    };
}
