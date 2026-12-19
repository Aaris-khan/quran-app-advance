package com.aaris.quran.core;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;

/** Offline civil (tabular) Hijri dates. Local sightings can differ from the arithmetic calendar. */
public final class HijriCalendar {
    private static final long EPOCH = 1948440L; // 1 Muharram 1 AH, Julian day number at noon
    private static final String[] MONTHS = {"Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani",
            "Jumada al-Ula", "Jumada al-Akhirah", "Rajab", "Sha'ban", "Ramadan", "Shawwal",
            "Dhul-Qa'dah", "Dhul-Hijjah"};
    private static final String[] WEEKDAYS = {"पीर", "मंगल", "बुध", "जुमेरात", "जुमा", "सनीचर", "इतवार"};

    public final int year, month, day, length;
    public final String monthName;

    private HijriCalendar(int year, int month, int day) {
        this.year = year;
        this.month = month;
        this.day = day;
        this.length = length(year, month);
        this.monthName = MONTHS[month - 1];
    }

    public static int clampOffset(int days) {
        return Math.max(-2, Math.min(2, days));
    }

    public static HijriCalendar from(LocalDate date, int offset) {
        long days = date.toEpochDay() + 2440588L - EPOCH + clampOffset(offset);
        int year = (int) Math.floorDiv(30 * days + 10646, 10631L);
        long elapsed = 354L * (year - 1L) + Math.floorDiv(3L + 11L * year, 30L);
        int day = (int) (days - elapsed) + 1;
        int month = 1;
        while (month < 12 && day > length(year, month)) {
            day -= length(year, month++);
        }
        return new HijriCalendar(year, month, day);
    }

    private static int length(int year, int month) {
        if (month == 12) return Math.floorMod(11L * year + 14, 30L) < 11 ? 30 : 29;
        return month % 2 == 1 ? 30 : 29;
    }

    public boolean sacredMonth() {
        return month == 1 || month == 7 || month == 11 || month == 12;
    }

    public boolean whiteDays() {
        return day >= 13 && day <= 15 && !(month == 12 && day == 13);
    }

    public String occasion() {
        if (month == 1 && day == 1) return "1 Muharram";
        if (month == 1 && day == 10) return "Ashura";
        if (month == 10 && day == 1) return "Eid al-Fitr";
        if (month == 12 && day == 9) return "Day of Arafah";
        if (month == 12 && day == 10) return "Eid al-Adha";
        return "";
    }

    public int daysToRamadan() {
        return month == 8 && day >= 23 ? length - day + 1 : 0;
    }

    public static final class Today {
        public final LocalDate civil, expectedFirstFast, expectedEid;
        public final HijriCalendar hijri;
        public final String weekday;
        public final SkyClock.SunTimes sun;
        public final double phase;
        public final boolean afterSunset, night, rolledOver, friday, sightingEvening;
        public final int ramadanNight, ramadanFast, oddNight;

        public Today(ZonedDateTime now, int offset, boolean atMaghrib, SkyClock.SunTimes sun) {
            this.sun = sun;
            civil = now.toLocalDate();
            afterSunset = sun.afterSunset(now);
            night = sun.night(now);
            LocalDate daylight = sun.daylightDate == null ? civil : sun.daylightDate;
            LocalDate sunsetDay = afterSunset ? daylight.plusDays(1) : daylight;
            LocalDate shown = atMaghrib ? sunsetDay : civil;
            rolledOver = shown.isAfter(civil);
            hijri = from(shown, offset);
            weekday = WEEKDAYS[shown.getDayOfWeek().getValue() - 1];
            phase = SkyClock.phase(now.toInstant());

            // The weekday is local. Changing the sighting correction cannot move Friday.
            // A night and the fast that follows it belong to the same sunset interval.
            // In a distant phone zone the next dawn can precede phone midnight.
            friday = sunsetDay.getDayOfWeek() == DayOfWeek.FRIDAY;
            HijriCalendar evening = sunsetDay.equals(shown) ? hijri : from(sunsetDay, offset);
            boolean beforeDawn = sun.nightUntilDawn(now);
            int ramadanDay = evening.month == 9 ? evening.day : 0;
            ramadanNight = beforeDawn ? ramadanDay : 0;
            ramadanFast = beforeDawn ? 0 : ramadanDay;
            oddNight = ramadanNight >= 21 && ramadanNight % 2 == 1 ? ramadanNight : 0;

            // Keep the Gregorian date visible on the opening evening. The Gregorian
            // half of the card still shows the day before the first fast or Eid.
            int remaining = hijri.daysToRamadan();
            if (afterSunset && ramadanNight == 1) expectedFirstFast = sunsetDay;
            else expectedFirstFast = remaining > 0 && ramadanFast == 0 ? shown.plusDays(remaining) : null;
            expectedEid = afterSunset && evening.month == 10 && evening.day == 1 ? sunsetDay : null;
            // On the evening of the 29th the displayed date may already read 1 or 30.
            HijriCalendar daytime = daylight.equals(shown) ? hijri : from(daylight, offset);
            sightingEvening = afterSunset && beforeDawn && daytime.day == 29
                    && (daytime.month == 8 || daytime.month == 9);
        }
    }

    public static String arabicDigits(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            result.append(c >= '0' && c <= '9' ? (char) ('\u0660' + c - '0') : c);
        }
        return result.toString();
    }

    public static String formatPaired(int number) {
        return number + " (" + arabicDigits(Integer.toString(number)) + ")";
    }

    // Start coordinates from QuranData.Juz in source-vault/tanzil/quran-data.js.
    private static final int[][] JUZ = {
        {1,1}, {2,142}, {2,253}, {3,93}, {4,24}, {4,148}, {5,82}, {6,111}, {7,88}, {8,41},
        {9,93}, {11,6}, {12,53}, {15,1}, {17,1}, {18,75}, {21,1}, {23,1}, {25,21}, {27,56},
        {29,46}, {33,31}, {36,28}, {39,32}, {41,47}, {46,1}, {51,31}, {58,1}, {67,1}, {78,1}
    };

    /** Null outside Ramadan. The caller opens this exact ayah through the standard reader. */
    public int[] juzStart() {
        return month == 9 ? JUZ[day - 1].clone() : null;
    }
}
