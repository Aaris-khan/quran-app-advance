package com.aaris.quran.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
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

    private static void checkRamadan(LocalDate start, int year) {
        for (int correction = -2; correction <= 2; correction++) {
            LocalDate firstFast = start.minusDays(correction);
            LocalDate lastFast = firstFast.plusDays(29);
            for (boolean maghrib : new boolean[]{true, false}) {
                check(firstFast.equals(at(firstFast.minusDays(2), 18, 0, correction, maghrib).expectedFirstFast)
                        && firstFast.equals(at(firstFast.minusDays(1), 17, 59, correction, maghrib).expectedFirstFast),
                        "The first fast stays on the same civil date across sunset and midnight");
                HijriCalendar.Today eve = at(firstFast.minusDays(1), 18, 0, correction, maghrib);
                HijriCalendar.Today first = at(firstFast, 0, 0, correction, maghrib);
                check(eve.sightingEvening && eve.ramadanNight == 1 && firstFast.equals(eve.expectedFirstFast)
                        && eve.hijri.month == (maghrib ? 9 : 8)
                        && eve.hijri.day == (maghrib ? 1 : 29), "Start of Ramadan " + year);
                check(first.expectedFirstFast == null && first.hijri.year == year
                        && first.hijri.month == 9 && first.hijri.day == 1
                        && !first.sightingEvening && !first.rolledOver, "First fast " + year);
                for (int day = 1; day <= 30; day++) {
                    LocalDate fast = firstFast.plusDays(day - 1);
                    int odd = day >= 21 && day % 2 == 1 ? day : 0;
                    HijriCalendar.Today night = at(fast.minusDays(1), 18, 0, correction, maghrib);
                    HijriCalendar.Today predawn = at(fast, 4, 59, correction, maghrib);
                    HijriCalendar.Today dawn = at(fast, 5, 0, correction, maghrib);
                    check(night.ramadanNight == day && night.ramadanFast == 0
                            && predawn.ramadanNight == day && predawn.ramadanFast == 0
                            && dawn.ramadanNight == 0 && dawn.ramadanFast == day
                            && at(fast, 17, 59, correction, maghrib).ramadanFast == day,
                            "Night, dawn and fast " + day + " on " + fast);
                    check(at(fast.minusDays(1), 17, 59, correction, maghrib).oddNight == 0
                            && night.oddNight == odd && predawn.oddNight == odd && dawn.oddNight == 0,
                            "Odd-night boundaries on Ramadan " + day);
                }
                HijriCalendar.Today last = at(lastFast, 17, 59, correction, maghrib);
                HijriCalendar.Today end = at(lastFast, 18, 0, correction, maghrib);
                HijriCalendar.Today eid = at(lastFast.plusDays(1), 0, 0, correction, maghrib);
                check(at(lastFast.minusDays(1), 18, 0, correction, maghrib).sightingEvening
                        && !end.sightingEvening && last.hijri.day == 30, "Only Ramadan 29 gets the sighting reminder");
                check(last.expectedEid == null && eid.civil.equals(end.expectedEid) && eid.expectedEid == null
                        && end.ramadanNight == 0 && end.ramadanFast == 0 && eid.ramadanFast == 0
                        && (end.hijri.juzStart() == null) == maghrib && eid.hijri.juzStart() == null
                        && eid.hijri.occasion().equals("Eid al-Fitr"), "End of Ramadan " + year);
            }
        }
    }

    private static void checkSunset(String iso, double lat, double lon, String expected) {
        LocalDate date = LocalDate.parse(iso);
        SkyClock.SunTimes sun = SkyClock.solar(date, INDIA, lat, lon, SIX);
        check(sun.estimated && Math.abs(ChronoUnit.MINUTES.between(LocalTime.parse(expected), sun.sunset)) <= 1,
                "Sunset near " + expected + " on " + date + ", got " + sun.sunset);
        ZonedDateTime boundary = date.atTime(sun.sunset).atZone(INDIA);
        check(!new HijriCalendar.Today(boundary.minusNanos(1), 0, true, sun).rolledOver
                && new HijriCalendar.Today(boundary, 0, true, sun).rolledOver
                && !new HijriCalendar.Today(boundary, 0, false, sun).rolledOver, "Sunset minute on " + date);
    }

    private static void checkRepeatedEvening() {
        // Chile repeated 23:00 on 29 Sha'ban. Rewinding the clock must not undo night 1.
        ZoneId santiago = ZoneId.of("America/Santiago");
        LocalDate eve = LocalDate.of(2022, 4, 2);
        SkyClock.SunTimes fixed = SkyClock.fixed(LocalTime.of(23, 30));
        ZonedDateTime sunset = eve.atTime(23, 30).atZone(santiago).withEarlierOffsetAtOverlap();
        ZonedDateTime repeated = sunset.plusMinutes(30);
        check(repeated.toLocalTime().equals(LocalTime.of(23, 0)), "Santiago repeated-hour fixture");
        for (boolean maghrib : new boolean[]{true, false}) {
            HijriCalendar.Today before = new HijriCalendar.Today(sunset.minusNanos(1), 0, maghrib, fixed);
            check(before.hijri.month == 8 && before.hijri.day == 29 && !before.afterSunset,
                    "Before the first occurrence of fixed Maghrib");
            for (ZonedDateTime time : new ZonedDateTime[]{sunset, repeated, repeated.plusMinutes(30)}) {
                HijriCalendar.Today night = new HijriCalendar.Today(time, 0, maghrib, fixed);
                check(night.afterSunset && night.sightingEvening && night.ramadanNight == 1 && night.night
                        && night.hijri.month == (maghrib ? 9 : 8) && (night.hijri.juzStart() != null) == maghrib,
                        "The repeated hour cannot return to Sha'ban at " + time);
            }
        }
        // A skipped hour crosses a fixed boundary at the jump, not an hour later.
        ZoneId easter = ZoneId.of("Pacific/Easter");
        ZonedDateTime jump = LocalDate.of(2011, 8, 20).atTime(23, 0).atZone(easter);
        SkyClock.SunTimes gap = SkyClock.fixed(LocalTime.of(22, 30));
        check(!new HijriCalendar.Today(jump.minusNanos(1), 0, true, gap).afterSunset
                && new HijriCalendar.Today(jump, 0, true, gap).oddNight == 21, "Skipped Maghrib on night 21");
    }

    private static void checkDawnBeforeMidnight() {
        ZoneId phone = ZoneId.of("America/New_York");
        LocalDate date = LocalDate.of(2027, 2, 27);
        SkyClock.SunTimes delhi = SkyClock.solar(date, phone, 28.61, 77.21, SIX);
        // Delhi's next dawn, 05:29 on February 28, occurs at 18:59 on the phone.
        ZonedDateTime dawn = date.atTime(18, 59).atZone(phone);
        for (boolean maghrib : new boolean[]{true, false}) {
            HijriCalendar.Today night = new HijriCalendar.Today(dawn.minusNanos(1), 0, maghrib, delhi);
            HijriCalendar.Today fast = new HijriCalendar.Today(dawn, 0, maghrib, delhi);
            check(night.oddNight == 21 && night.ramadanFast == 0 && fast.ramadanNight == 0
                    && fast.ramadanFast == 21 && fast.night && fast.afterSunset
                    && fast.hijri.day == (maghrib ? 21 : 20), "Dawn starts fast 21 independently of the Juz");
            HijriCalendar.Today adjusted = new HijriCalendar.Today(dawn.minusNanos(1), -1, maghrib, delhi);
            check(adjusted.ramadanNight == 20 && adjusted.oddNight == 0, "Offset moves the night with the fast");
            LocalDate eve = LocalDate.of(2027, 2, 7);
            SkyClock.SunTimes start = SkyClock.solar(eve, phone, 28.61, 77.21, SIX);
            HijriCalendar.Today first = new HijriCalendar.Today(eve.atTime(19, 30).atZone(phone), 0, maghrib, start);
            check(first.ramadanFast == 1 && first.expectedFirstFast == null && !first.sightingEvening
                    && first.night, "Neither countdown nor sighting reminder survives the first dawn");
        }
    }

    private static void checkLateLocalEvening() {
        ZoneId zone = ZoneId.of("Atlantic/Reykjavik");
        LocalDate thursday = LocalDate.of(2028, 6, 22);
        ZonedDateTime evening = thursday.atTime(23, 59).atZone(zone);
        ZonedDateTime sunset = thursday.plusDays(1).atTime(0, 4).atZone(zone);
        SkyClock.SunTimes sun = SkyClock.localSolar(evening, 64.15, -21.85, SIX);
        check(sun.estimated && sunset.equals(sun.setAt), "Thursday sunset falls on Friday's clock");
        for (ZonedDateTime time : new ZonedDateTime[]{evening, evening.plusMinutes(1), sunset.minusNanos(1),
                sunset, sunset.plusMinutes(1), sunset.plusHours(12)}) {
            SkyClock.SunTimes local = SkyClock.localSolar(time, 64.15, -21.85, SIX);
            HijriCalendar.Today day = new HijriCalendar.Today(time, 0, true, local);
            HijriCalendar.Today midnight = new HijriCalendar.Today(time, 0, false, local);
            LocalDate expected = time.isBefore(sunset) ? thursday : thursday.plusDays(1);
            check(day.civil.equals(time.toLocalDate()) && day.hijri.day == HijriCalendar.from(expected, 0).day
                    && day.friday == !time.isBefore(sunset) && midnight.friday == day.friday
                    && midnight.hijri.day == HijriCalendar.from(time.toLocalDate(), 0).day,
                    "Friday and lunar day across a post-midnight sunset at " + time);
        }
        for (int day : new int[]{15, 28}) {
            ZonedDateTime noon = thursday.withDayOfMonth(day).atTime(12, 0).atZone(zone);
            SkyClock.SunTimes local = SkyClock.localSolar(noon, 64.15, -21.85, SIX);
            check(local.estimated && local.setAt.isAfter(noon), "A missing or double clock-date sunset still has a local evening");
        }
        check(!SkyClock.localSolar(evening, 89, 22, SIX).estimated, "Genuine polar day still needs a fixed time");
    }

    private static void checkDifferentLongitudes() {
        // One phone clock, three places. The Hijri date changes with sunset even without a zone change.
        LocalDate thursday = LocalDate.of(2026, 12, 17);
        ZonedDateTime now = thursday.atTime(17, 15).atZone(INDIA);
        SkyClock.SunTimes east = SkyClock.solar(thursday, INDIA, 26.14, 91.74, SIX);
        SkyClock.SunTimes west = SkyClock.solar(thursday, INDIA, 19.08, 72.88, SIX);
        SkyClock.SunTimes islands = SkyClock.solar(thursday, INDIA, 11.62, 92.73, SIX);
        HijriCalendar.Today guwahati = new HijriCalendar.Today(now, 0, true, east);
        HijriCalendar.Today mumbai = new HijriCalendar.Today(now, 0, true, west);
        check(east.estimated && west.estimated && islands.estimated && islands.sunset.isBefore(now.toLocalTime())
                && west.sunset.isAfter(now.toLocalTime()), "Andaman and Mumbai differ on the same clock");
        check(guwahati.friday && !mumbai.friday && guwahati.hijri.day == mumbai.hijri.day + 1
                && guwahati.civil.equals(mumbai.civil), "Only the east has crossed Thursday sunset");
        for (String id : new String[]{"Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Kathmandu",
                "America/New_York", "Australia/Adelaide"}) {
            ZoneId zone = ZoneId.of(id);
            double[] coords = switch (id) {
                case "Pacific/Kiritimati" -> new double[]{1.87, -157.43};
                case "Pacific/Pago_Pago" -> new double[]{-14.28, -170.70};
                case "Asia/Kathmandu" -> new double[]{27.72, 85.32};
                case "Australia/Adelaide" -> new double[]{-34.93, 138.60};
                default -> new double[]{40.71, -74.01};
            };
            for (LocalDate date : new LocalDate[]{LocalDate.of(2026, 3, 8), LocalDate.of(2026, 11, 1),
                    LocalDate.of(2026, 12, 31), LocalDate.of(2028, 2, 29)}) {
                SkyClock.SunTimes sun = SkyClock.localSolar(date.atTime(12, 0).atZone(zone), coords[0], coords[1], SIX);
                check(sun.estimated && sun.setAt.toLocalDate().equals(date) && sun.sunset.isAfter(LocalTime.NOON)
                        && !new HijriCalendar.Today(sun.setAt.minusSeconds(1), 0, true, sun).afterSunset
                        && new HijriCalendar.Today(sun.setAt, 0, true, sun).rolledOver,
                        "Exact local sunset in " + id + " on " + date);
            }
        }
    }

    private static void checkSolarClocks() {
        // USNO /api/rstt/oneday, city-centre coordinates, UTC+05:30. Times are approximate.
        checkSunset("2024-02-29", 28.61, 77.21, "18:21");
        checkSunset("2026-06-21", 9.93, 76.27, "18:48");
        checkSunset("2026-12-21", 26.14, 91.74, "16:36");
        checkSunset("2027-02-08", 28.61, 77.21, "18:06");
        checkSunset("2027-03-09", 19.08, 72.88, "18:46");
        checkSunset("2029-01-22", 34.08, 74.80, "17:51");
        checkSunset("2029-08-26", 34.08, 74.80, "19:05");

        LocalDate date = LocalDate.of(2027, 2, 27);
        SkyClock.SunTimes india = SkyClock.solar(date, INDIA, 28.61, 77.21, SIX);
        Instant sunset = date.atTime(india.sunset).atZone(INDIA).toInstant();
        for (String id : new String[]{"UTC", "Asia/Kathmandu", "America/New_York", "Pacific/Kiritimati"}) {
            ZoneId zone = ZoneId.of(id);
            ZonedDateTime local = sunset.atZone(zone);
            SkyClock.SunTimes city = SkyClock.solar(local.toLocalDate(), zone, 28.61, 77.21, SIX);
            check(city.estimated && city.sunset.equals(local.toLocalTime()), "Delhi sunset in " + zone);
            HijriCalendar.Today before = new HijriCalendar.Today(local.minusSeconds(1), 0, true, city);
            HijriCalendar.Today after = new HijriCalendar.Today(local, 0, true, city);
            check(!before.night && !before.rolledOver && after.night && after.rolledOver,
                    "Daylight can span local midnight in " + zone);
        }
        for (int hour : new int[]{0, 5, 6, 11}) {
            SkyClock.SunTimes invalid = SkyClock.fixed(LocalTime.of(hour, 0));
            HijriCalendar.Today noon = new HijriCalendar.Today(date.atTime(12, 0).atZone(INDIA), 0, true, invalid);
            check(!invalid.estimated && invalid.sunset.equals(SIX) && !noon.night && noon.oddNight == 0
                    && noon.hijri.day == 20, "An invalid AM setting cannot start an odd night at noon");
        }
        // The same wall time occurs twice. Guwahati's sunset is in the second 1 AM hour.
        ZoneId adak = ZoneId.of("America/Adak");
        LocalDate fold = LocalDate.of(2024, 11, 3);
        SkyClock.SunTimes guwahati = SkyClock.solar(fold, adak, 26.14, 91.74, SIX);
        ZonedDateTime repeated = fold.atTime(guwahati.sunset).atZone(adak);
        check(guwahati.estimated && !new HijriCalendar.Today(repeated.withEarlierOffsetAtOverlap(),
                0, true, guwahati).afterSunset && new HijriCalendar.Today(repeated.withLaterOffsetAtOverlap(),
                0, true, guwahati).afterSunset, "Use the instant of sunset in a repeated hour");

        ZoneId utc = ZoneId.of("UTC");
        SkyClock.SunTimes noRise = SkyClock.solar(LocalDate.of(2027, 7, 7), utc, 28.61, 77.21, SIX);
        check(noRise.estimated && noRise.sunset.equals(LocalTime.of(13, 53)),
                "A phone date without Delhi sunrise still has its own sunset");
        SkyClock.SunTimes twoDawns = SkyClock.solar(date, utc, 28.61, 77.21, SIX);
        check(new HijriCalendar.Today(date.atTime(23, 58).atZone(utc), 0, true, twoDawns).oddNight == 21
                && new HijriCalendar.Today(date.atTime(23, 59).atZone(utc), 0, true, twoDawns).oddNight == 0,
                "Second dawn on the same phone date ends the correct night");
        SkyClock.SunTimes absent = SkyClock.solar(LocalDate.of(2024, 3, 9), ZoneId.of("Australia/Sydney"),
                12.97, 77.59, LocalTime.of(18, 19));
        check(!absent.estimated && absent.sunset.equals(LocalTime.of(18, 19)),
                "A phone date with no sunset retains the chosen fixed time without an iftar prediction");
        // Delhi sunsets on April 3 and 4 are 00:10 and 23:11 on the same Sydney date.
        SkyClock.SunTimes duplicate = SkyClock.solar(LocalDate.of(2027, 4, 4), ZoneId.of("Australia/Sydney"),
                28.61, 77.21, LocalTime.of(18, 19));
        check(!duplicate.estimated && duplicate.sunset.equals(LocalTime.of(18, 19)),
                "A phone date with two sunsets must not silently choose one for iftar");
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
        // USNO tabular Islamic observances, including two Ramadan starts in one Gregorian year.
        checkRamadan(LocalDate.of(2026, 2, 18), 1447);
        checkRamadan(ramadan, 1448);
        checkRamadan(LocalDate.of(2028, 1, 28), 1449);
        checkRamadan(LocalDate.of(2029, 1, 16), 1450);
        checkRamadan(LocalDate.of(2030, 1, 6), 1451);
        checkRamadan(LocalDate.of(2030, 12, 26), 1452);
        checkRamadan(LocalDate.of(2100, 11, 3), 1524);
        checkRepeatedEvening();
        checkDawnBeforeMidnight();
        checkSolarClocks();
        checkDifferentLongitudes();
        checkLateLocalEvening();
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
        HijriCalendar.Today local = new HijriCalendar.Today(utc.withZoneSameInstant(INDIA), 0, true,
                SkyClock.solar(thu.plusDays(1), INDIA, 28.61, 77.21, SIX));
        check(local.civil.equals(thu.plusDays(1)) && !local.rolledOver
                && local.phase == SkyClock.phase(utc.toInstant()), "Local date, UTC phase");
        // https://aa.usno.navy.mil/calculated/moon/phases?year=2026
        String[] phases = {"09T00:52", "17T05:42", "24T01:28", "30T18:59"};
        for (int i = 0; i < phases.length; i++) {
            double angle = SkyClock.phase(Instant.parse("2026-12-" + phases[i] + ":00Z"));
            check(Math.cos(angle - Math.PI * i / 2) > Math.cos(Math.toRadians(1)), "December 2026 phase");
        }
        return checks;
    }
}
