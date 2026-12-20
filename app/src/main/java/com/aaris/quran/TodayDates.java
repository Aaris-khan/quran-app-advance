package com.aaris.quran;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.aaris.quran.SunsetPlaces.Place;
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
    static final int LOCATION_PERMISSION = 706;
    private static final String AUTO = "@auto";
    private final SunsetPlaces places;
    private final SunsetLocation device;
    private final TextView locate;
    private boolean foreground = true;
    private ZoneId phoneZone;
    private Place travelHint;
    private Boolean travelCityTime;
    private final SharedPreferences prefs;
    private final DateStrip card;
    private final TextView juz, kahf;
    private final boolean contrast;
    private final Supplier<ZonedDateTime> clockSource;
    private final Runnable tick = this::refresh;
    private final BroadcastReceiver clockChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!watchingClock) return;
            if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(intent.getAction())
                    || LocationManager.MODE_CHANGED_ACTION.equals(intent.getAction())) device.stop();
            refresh();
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
        places = SunsetPlaces.get(context);
        device = new SunsetLocation(context, this::refresh);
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
        locate = choice("", this::useLocation);
        addAction(this, locate);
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

    void setForeground(boolean active) {
        foreground = active;
        watchClock(active && isAttachedToWindow() && getWindowVisibility() == VISIBLE);
    }

    private void watchClock(boolean visible) {
        visible &= foreground;
        if (visible == watchingClock) return;
        if (visible) {
            IntentFilter changes = new IntentFilter(Intent.ACTION_TIME_CHANGED);
            changes.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            changes.addAction(Intent.ACTION_DATE_CHANGED);
            changes.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
            changes.addAction(LocationManager.MODE_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT >= 33) {
                getContext().registerReceiver(clockChanges, changes, Context.RECEIVER_NOT_EXPORTED);
            } else {
                getContext().registerReceiver(clockChanges, changes);
            }
            watchingClock = true;
            refresh();
        } else {
            watchingClock = false;
            travelHint = null;
            travelCityTime = null;
            device.stop();
            removeCallbacks(tick);
            getContext().unregisterReceiver(clockChanges);
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && watchingClock) refresh();
    }

    // Existing users could explicitly choose an empty city or just store minutes. Both mean fixed.
    private String selection() {
        return prefs.getString("city", prefs.contains("minutes") ? "" : AUTO);
    }

    private boolean needsSettings(Activity host) {
        return prefs.getBoolean("location_denied", false)
                && !host.shouldShowRequestPermissionRationale(SunsetLocation.PERMISSION);
    }

    private void useLocation() {
        if (!watchingClock || !(getContext() instanceof Activity)) return;
        Activity host = (Activity) getContext();
        if (host.isFinishing() || host.isDestroyed()) return;
        try {
            if (!device.allowed()) {
                if (needsSettings(host)) {
                    host.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", host.getPackageName(), null)));
                } else {
                    host.requestPermissions(new String[]{SunsetLocation.PERMISSION}, LOCATION_PERMISSION);
                }
            } else if (!device.enabled()) {
                host.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } else {
                device.stop();
                refresh();
            }
        } catch (RuntimeException noSettings) {
            Toast.makeText(host, "Location unavailable. Choose a city or a fixed time.", Toast.LENGTH_LONG).show();
        }
    }

    void permissionResult(boolean answered) {
        if (answered) prefs.edit().putBoolean("location_denied", !device.allowed()).apply();
        if (watchingClock) refresh();
    }

    private void showLocate(TextView action, boolean needed) {
        action.setVisibility(needed ? VISIBLE : GONE);
        if (!needed) return;
        boolean locating = device.searching();
        action.setEnabled(!locating);
        if (!device.allowed()) {
            boolean settings = getContext() instanceof Activity && needsSettings((Activity) getContext());
            action.setText(settings ? "Allow location in app settings" : "Use my location for sunset");
        } else if (!device.enabled()) action.setText("Turn on device location");
        else action.setText(locating ? "Finding local sunset…" : "Retry location");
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

    private String calendarNote(SunsetSchedule schedule) {
        Place city = schedule.zoneOnly || schedule.checkClock ? null : schedule.place;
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
                ? schedule.forDay(today.civil.plusDays(1))
                : today.sun;
        if (!end.estimated) return note;
        note += "  ·  " + city.name + " Iftar ≈ " + sunsetClock(end);
        if (!end.setAt.toLocalDate().equals(today.civil)) note += " on " + CIVIL_DATE.format(end.setAt);
        if (!end.setAt.getOffset().equals(end.setAt.withZoneSameInstant(city.localZone(phoneZone)).getOffset())) {
            note += " (phone time)";
        }
        return note;
    }

    private void refresh() {
        removeCallbacks(tick);
        ZonedDateTime phone = clockSource.get();
        if (phoneZone != null && !phoneZone.equals(phone.getZone())) device.zoneChanged();
        phoneZone = phone.getZone();
        String selection = selection();
        boolean auto = AUTO.equals(selection);
        if (!auto) device.stop();
        Location fix = auto && watchingClock ? device.current() : null;
        Place near = fix == null ? null : places.nearby(fix);
        if (near != travelHint) travelCityTime = null;
        // Use the actual coordinates even if a city name is available as a clock hint.
        SunsetSchedule schedule = new SunsetSchedule(places, phone, manual(), auto, fix, near,
                places.city(selection), prefs.getBoolean("city_time", false), travelCityTime);
        travelHint = schedule.mismatch ? near : null;
        if (travelHint == null) travelCityTime = null;
        Place city = schedule.place;
        ZonedDateTime now = schedule.now;
        SkyClock.SunTimes sun = schedule.current();
        today = new Today(now, prefs.getInt("offset", 0), prefs.getBoolean("maghrib", true), sun);
        HijriCalendar h = today.hijri;
        // A time zone can span thousands of kilometres. Never offer its reference sunset as iftar.
        String event = calendarNote(schedule);
        String source;
        if (!sun.estimated) source = "Fixed Maghrib · " + clock(sun.sunset)
                + (auto || city != null ? "\nSunset unavailable" : "");
        else {
            String when = sunsetClock(sun);
            if (!sun.setAt.toLocalDate().equals(today.civil)) when += " on " + CIVIL_DATE.format(sun.setAt);
            if (schedule.zoneOnly) source = "Sunset ≈ " + when + "\nTime zone estimate · " + city.name;
            else source = city.name + " sunset ≈ " + when;
        }
        if (near != null) {
            source += "\nNear " + near.name;
            if (schedule.mismatch) source += (schedule.cityClock ? " · City time" : " · Phone time")
                    + (schedule.checkClock ? " · Check time zone" : "");
        }
        String note = clock(now.toLocalTime()) + "  ·  " + source + (event.isEmpty() ? "" : "\n" + event);
        showLocate(locate, schedule.zoneOnly);
        card.update(today, note);
        juz.setVisibility(h.month == 9 ? VISIBLE : GONE);
        if (h.month == 9) juz.setText("Juz " + formatPaired(h.day));
        kahf.setVisibility(today.friday ? VISIBLE : GONE);
        if (details != null) details.update(note, schedule);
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

    private void addAction(LinearLayout group, TextView view) {
        LayoutParams size = new LayoutParams(-1, -2);
        size.topMargin = dp(getContext(), 5);
        group.addView(view, size);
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
        private final LinearLayout settings;
        private final TextView settingsTab, monthTab;
        private DateMonth month;
        private final TextView info, events, location, time, sunset, midnight, automatic, useLocal, cityTime, phoneTime;
        private final LinearLayout clockChoices;
        private final TextView[] offsets = new TextView[5], digits = new TextView[10];

        Details() {
            super(TodayDates.this.getContext());
            Context c = getContext();
            setOrientation(VERTICAL);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            LinearLayout tabs = row(c);
            tabs.setBaselineAligned(false);
            settingsTab = choice("Date settings", () -> browse(false));
            monthTab = choice("Month calendar", () -> browse(true));
            addChoice(tabs, settingsTab, 0);
            addChoice(tabs, monthTab, 0);
            addView(tabs, new LayoutParams(-1, -2));
            select(settingsTab, true);
            settings = column(c);
            settings.setPadding(0, dp(c, 8), 0, 0);
            addView(settings, new LayoutParams(-1, -2));
            preview = new DateStrip(c, false, contrast);
            settings.addView(preview, new LayoutParams(-1, -2));
            info = text(c, "", 13, MUTED);
            pad(info, 2, 5);
            info.setTextDirection(TEXT_DIRECTION_LTR);
            settings.addView(info);
            events = text(c, "", 13, MINT);
            settings.addView(events);

            heading("Sunset location");
            LinearLayout source = group();
            automatic = choice("Automatic", () -> {
                travelCityTime = null;
                prefs.edit().putString("city", AUTO).apply();
                refresh();
            });
            location = choice("Choose city", this::chooseCity);
            addChoice(source, automatic, 4);
            addChoice(source, location, 4);
            useLocal = choice("", TodayDates.this::useLocation);
            addAction(settings, useLocal);
            clockChoices = group();
            cityTime = choice("City time", () -> cityClock(true));
            phoneTime = choice("Phone time", () -> cityClock(false));
            addChoice(clockChoices, cityTime, 4);
            addChoice(clockChoices, phoneTime, 4);
            time = choice("", this::chooseTime);
            addAction(settings, time);
            TextView privacy = text(c, "Approximate location is optional. The app uses it only while Today is open "
                    + "and never saves or sends your coordinates. Sunset can vary within a time zone.", 12, MUTED);
            pad(privacy, 2, 6);
            settings.addView(privacy);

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
            TextView advice = text(c, "Dates are calculated offline. Adjust for your local moon sighting. "
                    + "For iftar, confirm the time with your local mosque.", 12, MUTED);
            pad(advice, 2, 8);
            settings.addView(advice);
        }

        @Override protected void onDetachedFromWindow() {
            if (picker != null) picker.dismiss();
            if (details == this) details = null;
            super.onDetachedFromWindow();
        }

        private void browse(boolean visible) {
            if (visible && month == null) {
                month = new DateMonth(getContext(), TodayDates.this::refresh, TodayDates.this::sunsetClock);
                addView(month, new LayoutParams(-1, -2));
            }
            select(settingsTab, !visible);
            select(monthTab, visible);
            settings.setVisibility(visible ? GONE : VISIBLE);
            if (month != null) month.setVisibility(visible ? VISIBLE : GONE);
            refresh();
        }

        private void heading(String title) {
            TextView label = text(getContext(), title, 14, INK);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setPadding(0, dp(getContext(), 10), 0, 0);
            settings.addView(label);
        }

        private LinearLayout group() {
            LinearLayout group = row(getContext());
            group.setBaselineAligned(false);
            settings.addView(group, new LayoutParams(-1, -2));
            return group;
        }

        private void switchDay(boolean maghrib) {
            prefs.edit().putBoolean("maghrib", maghrib).apply();
            refresh();
        }

        private void cityClock(boolean local) {
            if (travelHint != null) travelCityTime = local;
            else prefs.edit().putBoolean("city_time", local).apply();
            refresh();
        }

        private void chooseCity() {
            Context context = getContext();
            ArrayAdapter<Place> options = new ArrayAdapter<>(context, android.R.layout.simple_list_item_1,
                    places.search(context, "", phoneZone));
            LinearLayout header = column(context);
            EditText search = new EditText(context);
            search.setSingleLine(true);
            search.setHint("City · शहर · شہر");
            header.addView(search);
            TextView empty = new TextView(context);
            empty.setText("No match. Try another spelling or a nearby city.");
            pad(empty, 12, 10);
            empty.setVisibility(GONE);
            header.addView(empty);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    options.setNotifyOnChange(false);
                    options.clear();
                    options.addAll(places.search(context, s.toString(), phoneZone));
                    options.notifyDataSetChanged();
                    empty.setVisibility(options.isEmpty() ? VISIBLE : GONE);
                }
                @Override public void afterTextChanged(Editable s) {}
            });
            picker = new AlertDialog.Builder(context).setCustomTitle(header)
                    .setAdapter(options, (dialog, index) -> {
                        Place place = options.getItem(index);
                        if (place == null) return;
                        prefs.edit().putString("city", place.name).putBoolean("city_time", true).apply();
                        refresh();
                    }).setNegativeButton("Cancel", null).show();
            // The search field lives in the title, outside AlertDialog's editor detection panel.
            if (picker.getWindow() != null) {
                picker.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            }
        }

        private void chooseTime() {
            LocalTime initial = today.sun.setAt != null && !phoneZone.equals(today.sun.setAt.getZone())
                    ? manual() : today.sun.sunset;
            if (!SkyClock.validMaghrib(initial)) initial = manual();
            TimePickerDialog dialog = new TimePickerDialog(getContext(), (picker, hour, minute) -> {
                if (!SkyClock.validMaghrib(LocalTime.of(hour, minute))) {
                    Toast.makeText(getContext(), "Choose a Maghrib time from noon to 11:59 PM.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                prefs.edit().remove("city").remove("city_time").putInt("minutes", hour * 60 + minute).apply();
                refresh();
            }, initial.getHour(), initial.getMinute(), DateFormat.is24HourFormat(getContext()));
            dialog.setTitle("Fixed Maghrib · phone time");
            picker = dialog;
            dialog.show();
        }

        private String compareClocks(ZonedDateTime now, Place near) {
            ZonedDateTime phone = now.withZoneSameInstant(phoneZone);
            ZonedDateTime city = now.withZoneSameInstant(near.localZone(phoneZone));
            boolean differentDay = !phone.toLocalDate().equals(city.toLocalDate());
            return "\nPhone · " + (differentDay ? CIVIL_DATE.format(phone) + " · " : "")
                    + clock(phone.toLocalTime()) + "\n" + near.name + " · "
                    + (differentDay ? CIVIL_DATE.format(city) + " · " : "") + clock(city.toLocalTime())
                    + "\nChoose the clock to use while travelling.";
        }

        private void update(String note, SunsetSchedule schedule) {
            int offset = HijriCalendar.clampOffset(prefs.getInt("offset", 0));
            boolean atSunset = prefs.getBoolean("maghrib", true);
            if (month != null && month.getVisibility() == VISIBLE) {
                month.update(schedule, offset, atSunset);
                return;
            }
            Place chosen = schedule.place, near = schedule.near;
            ZonedDateTime now = schedule.now;
            boolean auto = schedule.automatic, zoneOnly = schedule.zoneOnly;
            HijriCalendar h = today.hijri;
            preview.update(today, note);
            info.setText(h.monthName + " · " + formatPaired(h.month) + " / 12  ·  "
                    + today.civil.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
                    + " · " + formatPaired(today.civil.getMonthValue()) + " / 12"
                    + "\n" + (now.getZone().equals(phoneZone) ? "Phone time" : "City time")
                    + " · " + now.getZone().getId().replace('_', ' ')
                    + (today.rolledOver ? " · New Hijri day" : "")
                    + (schedule.mismatch ? compareClocks(now, near) : "")
                    + (zoneOnly ? "\nUsing the phone time zone only." : "")
                    + (!today.sun.estimated && (auto || chosen != null) ? "\nSunset unavailable. Using fixed time." : ""));
            String hints = h.sacredMonth() ? "Sacred month" : "";
            if (h.whiteDays()) hints += (hints.isEmpty() ? "" : " · ") +
                    (h.month == 9 ? "Ayyam al-Bid" : "Ayyam al-Bid · White days");
            if (today.sightingEvening) hints += (hints.isEmpty() ? "" : "\n")
                    + "Crescent sighting evening. Check the new month locally before adjusting.";
            events.setVisibility(hints.isEmpty() ? GONE : VISIBLE);
            events.setText(hints);
            String marked = Integer.toString(h.day);
            for (int i = 0; i < digits.length; i++) select(digits[i], marked.indexOf('0' + i) >= 0);
            for (int i = 0; i < offsets.length; i++) select(offsets[i], i - 2 == offset);
            midnight.setText(clock(LocalTime.MIDNIGHT));
            select(sunset, atSunset);
            select(midnight, !atSunset);
            boolean manualCity = !auto && chosen != null;
            location.setText(manualCity ? chosen.name : "Choose city");
            select(automatic, auto);
            showLocate(useLocal, zoneOnly);
            select(location, manualCity);
            time.setText(today.sun.estimated ? "Set fixed time" : "Fixed · " + clock(manual()));
            select(time, !auto && !manualCity);
            clockChoices.setVisibility(schedule.mismatch || (manualCity
                    && !chosen.localZone(phoneZone).equals(phoneZone)) ? VISIBLE : GONE);
            select(cityTime, schedule.cityClock);
            select(phoneTime, !schedule.cityClock && !schedule.checkClock);
        }
    }
}
