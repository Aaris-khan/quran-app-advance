package com.aaris.quran.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;

/** Boundary checks independent of the host's clock, locale, lunar data and time zone. */
final class HijriCalendarChecks {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final LocalTime SIX = LocalTime.of(18, 0);
    private static int checks;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static HijriCalendar.Today at(LocalDate date, int hour, int minute, int offset, boolean maghrib) {
        return new HijriCalendar.Today(date.atTime(hour, minute).atZone(INDIA),
                offset, maghrib, SkyClock.fixed(SIX));
    }

    static int run() {
        checks = 0;
        LocalDate epoch = LocalDate.of(622, 7, 19);
        HijriCalendar first = HijriCalendar.from(epoch, 0);
        check(first.year == 1 && first.month == 1 && first.day == 1, "Civil epoch");
        HijriCalendar previous = first;
        int leaps = 0;
        for (int i = 1; i <= 10631; i++) {
            HijriCalendar current = HijriCalendar.from(epoch.plusDays(i), 0);
            boolean end = previous.day == previous.length;
            if (end && previous.month == 12 && previous.length == 30) leaps++;
            check(current.day == (end ? 1 : previous.day + 1)
                    && current.month == (end ? previous.month % 12 + 1 : previous.month)
                    && current.year == (end && previous.month == 12 ? previous.year + 1 : previous.year),
                    "Civil cycle must have no gaps or duplicate dates");
            previous = current;
        }
        check(leaps == 11 && previous.year == 31 && previous.month == 1 && previous.day == 1, "30-year cycle");
        check(HijriCalendar.formatPaired(1448).equals("1448 (١٤٤٨)")
                && HijriCalendar.arabicDigits("0123456789 / 01").equals("٠١٢٣٤٥٦٧٨٩ / ٠١"), "Mushaf digits");

        LocalDate thu = LocalDate.of(2026, 12, 17);
        HijriCalendar.Today before = at(thu, 17, 59, 0, true);
        HijriCalendar.Today after = at(thu, 18, 0, 0, true);
        HijriCalendar.Today late = at(thu, 18, 0, 0, false);
        HijriCalendar.Today next = at(thu.plusDays(1), 0, 0, 0, true);
        check(before.hijri.year == 1448 && before.hijri.month == 7 && before.hijri.day == 7
                && before.hijri.sacredMonth() && before.weekday.equals("जुमेरात"), "Rajab example");
        check(after.hijri.day == 8 && after.rolledOver && after.weekday.equals("जुमा")
                && after.civil.equals(thu) && after.night, "Only the lunar date advances at sunset");
        check(late.hijri.day == 7 && !late.rolledOver && late.night, "Midnight switch");
        check(next.hijri.day == 8 && !next.rolledOver && next.night && next.friday, "No second increment at midnight");
        check(!before.friday && after.friday && late.friday && !at(thu.plusDays(1), 18, 0, -1, true).friday,
                "Al-Kahf from Thursday to Friday sunset only");
        check(at(thu, 18, 0, -1, true).phase == after.phase && at(thu, 18, 0, 2, true).friday,
                "Sighting offsets never change the sky or weekday");
        check(HijriCalendar.from(thu, -3).day == 5 && HijriCalendar.from(thu, 99).day == 9, "Safe offset range");

        LocalDate ramadan = LocalDate.of(2027, 2, 8);
        check(at(ramadan.minusDays(7), 12, 0, 0, true).hijri.daysToRamadan() == 7
                && at(ramadan.minusDays(8), 12, 0, 0, true).hijri.daysToRamadan() == 0, "Last week of Sha'ban");
        HijriCalendar.Today sighting = at(ramadan.minusDays(1), 18, 0, 0, true);
        check(sighting.sightingEvening && sighting.hijri.month == 9 && sighting.hijri.day == 1, "Sighting at rollover");
        check(at(ramadan.minusDays(1), 18, 0, -1, true).hijri.juzStart() == null, "Correction delays Ramadan mode");
        for (int day = 1; day <= 30; day++) {
            LocalDate date = ramadan.plusDays(day - 1);
            HijriCalendar.Today noon = at(date, 12, 0, 0, true);
            int odd = day >= 21 && day % 2 == 1 ? day : 0;
            check(noon.hijri.day == day && noon.hijri.juzStart() != null, "Every Ramadan day has a Juz");
            check(at(date.minusDays(1), 18, 0, 0, true).oddNight == odd
                    && at(date, 1, 0, 0, true).oddNight == odd && noon.oddNight == 0,
                    "Night starts before the corresponding fast and ends by morning");
        }
        check(at(ramadan.plusDays(19), 18, 0, 0, false).oddNight == 21
                && at(ramadan.plusDays(19), 18, 0, -1, true).oddNight == 0, "Night uses adjusted sunset date");
        check(Arrays.equals(at(ramadan.plusDays(14), 12, 0, 0, true).hijri.juzStart(), new int[]{17,1})
                && Arrays.equals(at(ramadan.plusDays(29), 12, 0, 0, true).hijri.juzStart(), new int[]{78,1}),
                "Juz 15 and 30 open their exact starts");
        check(at(ramadan.plusDays(28), 18, 0, 0, true).sightingEvening, "Ramadan 29 evening");
        HijriCalendar eid = at(ramadan.plusDays(29), 18, 0, 0, true).hijri;
        check(eid.juzStart() == null && eid.occasion().equals("Eid al-Fitr"), "Eid clears Juz action");
        check(at(ramadan.plusDays(29), 18, 0, -1, true).hijri.month == 9, "Correction delays Eid");
        int sacred = 0, white = 0, occasions = 0;
        for (LocalDate d = LocalDate.of(2026, 6, 17); ; d = d.plusDays(1)) {
            HijriCalendar h = HijriCalendar.from(d, 0);
            if (h.year != 1448) break;
            if (h.sacredMonth() && h.day == 1) sacred++;
            if (h.whiteDays()) white++;
            if (!h.occasion().isEmpty()) occasions++;
            if (h.month == 12 && h.day == 13) check(!h.whiteDays(), "No voluntary fasting hint on 13 Dhul-Hijjah");
        }
        check(sacred == 4 && white == 35 && occasions == 5, "Year-round markers");
        SkyClock.SunTimes delhi = SkyClock.solar(thu, INDIA, 28.61, 77.21, SIX);
        check(delhi.estimated && delhi.sunset.isAfter(LocalTime.of(17, 21))
                && delhi.sunset.isBefore(LocalTime.of(17, 34)) && delhi.dawn.isBefore(delhi.sunrise), "Delhi winter sunset");
        check(!SkyClock.solar(thu, INDIA, 89, 22, SIX).estimated
                && SkyClock.solar(thu, INDIA, Double.NaN, 0, SIX).sunset.equals(SIX), "Missing or polar sunset fallback");
        ZonedDateTime utc = Instant.parse("2026-12-17T21:00:00Z").atZone(ZoneId.of("UTC"));
        HijriCalendar.Today local = new HijriCalendar.Today(utc.withZoneSameInstant(INDIA), 0, true, delhi);
        check(local.civil.equals(thu.plusDays(1)) && local.phase == SkyClock.phase(utc.toInstant()), "Local date, UTC phase");
        // https://aa.usno.navy.mil/calculated/moon/phases?year=2026
        String[] phases = {"09T00:52", "17T05:42", "24T01:28", "30T18:59"};
        for (int i = 0; i < phases.length; i++) {
            double angle = SkyClock.phase(Instant.parse("2026-12-" + phases[i] + ":00Z"));
            check(Math.cos(angle - Math.PI * i / 2) > Math.cos(Math.toRadians(1)), "December 2026 phase");
        }
        return checks;
    }
}
