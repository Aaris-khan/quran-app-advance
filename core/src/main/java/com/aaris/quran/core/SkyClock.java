package com.aaris.quran.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** No clock or location queries here. All inputs describe a single instant on the device. */
public final class SkyClock {
    private SkyClock() {}

    /**
     * Approximate lunar elongation in radians, new = 0, first quarter = pi/2.
     * Meeus, Astronomical Algorithms, ch. 48 (short series). Use UTC independent
     * of the chosen calendar, time zone, and any local sighting correction.
     */
    public static double phase(Instant instant) {
        double t = (instant.toEpochMilli() / 86400000.0 - 10957.5) / 36525.0;
        double d = Math.toRadians(297.8501921 + t * (445267.1114034 - .0018819 * t));
        double sun = Math.toRadians(357.5291092 + t * (35999.0502909 - .0001536 * t));
        double moon = Math.toRadians(134.9633964 + t * (477198.8675055 + .0087414 * t));
        double correction = 6.289 * Math.sin(moon) - 2.1 * Math.sin(sun)
                + 1.274 * Math.sin(2 * d - moon) + .658 * Math.sin(2 * d)
                + .214 * Math.sin(2 * moon) + .110 * Math.sin(d);
        double cycle = (d + Math.toRadians(correction)) / (2 * Math.PI);
        return (cycle - Math.floor(cycle)) * 2 * Math.PI;
    }

    public static final LocalTime DEFAULT_MAGHRIB = LocalTime.of(18, 0);

    public static final class SunTimes {
        public final LocalTime dawn, sunrise, sunset;
        public final boolean estimated;
        /** Actual estimated sunset, including the offset in a repeated hour. Null in fixed mode. */
        public final ZonedDateTime setAt;
        /** Date of the daylight ending at setAt. Local summer sunset can spill past midnight. */
        final LocalDate daylightDate;
        private final Morning before, after;

        private SunTimes(LocalTime fixed) {
            estimated = false;
            setAt = null;
            daylightDate = null;
            before = after = null;
            dawn = LocalTime.of(5, 0);
            sunrise = LocalTime.of(6, 0);
            sunset = validMaghrib(fixed) ? fixed : DEFAULT_MAGHRIB;
        }

        private SunTimes(LocalDate daylightDate, Morning before, ZonedDateTime setAt, Morning after) {
            this.daylightDate = daylightDate;
            estimated = true;
            this.before = before;
            this.after = after;
            this.setAt = setAt;
            dawn = before.dawn.toLocalTime();
            sunrise = before.rise.toLocalTime();
            sunset = setAt.toLocalTime();
        }

        private static boolean reached(ZonedDateTime now, LocalTime boundary) {
            // A clock jump past a missing minute crosses the boundary immediately. For a
            // repeated minute atZone chooses its first occurrence, even in the second hour.
            return !now.toLocalTime().isBefore(boundary)
                    || !now.isBefore(now.toLocalDate().atTime(boundary).atZone(now.getZone()));
        }

        boolean afterSunset(ZonedDateTime now) {
            return estimated ? !now.isBefore(setAt) : reached(now, sunset);
        }

        // Compare instants so travelling or repeating a wall-clock hour cannot undo a sunset.
        boolean night(ZonedDateTime now) {
            if (!estimated) return afterSunset(now) || !reached(now, sunrise);
            return now.isBefore((afterSunset(now) ? after : before).rise);
        }

        boolean nightUntilDawn(ZonedDateTime now) {
            if (!estimated) return afterSunset(now) || !reached(now, dawn);
            return now.isBefore((afterSunset(now) ? after : before).dawn);
        }
    }

    private static final class Morning {
        final ZonedDateTime dawn, rise;

        Morning(LocalDate base, ZoneId zone, double lat, double longitude) {
            rise = event(base, zone, lat, longitude, 90.833, false);
            ZonedDateTime twilight = event(base, zone, lat, longitude, 108, false);
            // Astronomical twilight may be absent at high latitudes.
            dawn = twilight == null ? rise : twilight;
        }
    }

    /** A fixed local Maghrib is an afternoon/evening clock time. Midnight has its own setting. */
    public static boolean validMaghrib(LocalTime time) {
        return time != null && !time.isBefore(LocalTime.NOON);
    }

    /** A user-set rollover time must never be presented as an astronomical iftar prediction. */
    public static SunTimes fixed(LocalTime sunset) {
        return new SunTimes(sunset);
    }

    /** NOAA solar events for the given phone date. East longitudes are positive. */
    public static SunTimes solar(LocalDate date, ZoneId zone, double latitude, double longitude,
                                 LocalTime fallback) {
        if (!(Math.abs(latitude) < 90 && Math.abs(longitude) <= 180)) return fixed(fallback);
        double lat = Math.toRadians(latitude);
        LocalDate base = date;
        ZonedDateTime set = event(base, zone, lat, longitude, 90.833, true);
        if (set != null && !set.toLocalDate().equals(date)) {
            // In a distant time zone a neighbouring solar day's sunset falls on this phone date.
            base = date.plusDays(date.toEpochDay() - set.toLocalDate().toEpochDay());
            set = event(base, zone, lat, longitude, 90.833, true);
        }
        if (set == null || !set.toLocalDate().equals(date)) return fixed(fallback);
        // A distant sunset can cross phone midnight in either direction. Keep exactly
        // one rollover per phone date and never present an arbitrary sunset as iftar.
        for (int delta = -1; delta <= 1; delta += 2) {
            ZonedDateTime adjacent = event(base.plusDays(delta), zone, lat, longitude, 90.833, true);
            if (adjacent != null && adjacent.toLocalDate().equals(date)) return fixed(fallback);
        }
        return withMornings(date, base, set, lat, longitude, fallback);
    }

    /**
     * For a local observer use the solar day containing local noon. Around the summer solstice,
     * a sunset just after midnight still ends yesterday's daylight. A civil date with no sunset
     * (or two) need not be a polar day. Distant cities shown in phone time use solar() instead.
     */
    public static SunTimes localSolar(ZonedDateTime now, double latitude, double longitude, LocalTime fallback) {
        if (!(Math.abs(latitude) < 90 && Math.abs(longitude) <= 180)) return fixed(fallback);
        LocalDate day = now.toLocalDate();
        ZoneId zone = now.getZone();
        double lat = Math.toRadians(latitude);
        // Shift UTC by the observer's longitude to identify the mean solar date, including
        // islands across the date line. Do not assume that the day's UTC offset is constant.
        LocalDate base = day.atTime(LocalTime.NOON).atZone(zone).withZoneSameInstant(ZoneOffset.UTC)
                .plusMinutes(Math.round(4 * longitude)).toLocalDate();
        if (now.toLocalTime().isBefore(LocalTime.NOON)) {
            ZonedDateTime previous = event(base.minusDays(1), zone, lat, longitude, 90.833, true);
            if (previous != null && previous.toLocalDate().equals(day) && now.isBefore(previous)) {
                return withMornings(day.minusDays(1), base.minusDays(1), previous, lat, longitude, fallback);
            }
        }
        ZonedDateTime set = event(base, zone, lat, longitude, 90.833, true);
        if (set == null) return fixed(fallback);
        return withMornings(day, base, set, lat, longitude, fallback);
    }

    private static SunTimes withMornings(LocalDate day, LocalDate base, ZonedDateTime set,
                                         double lat, double longitude, LocalTime fallback) {
        ZoneId zone = set.getZone();
        // Keep the two mornings around this sunset. Zero or two sunrises can fall within a
        // single phone date, including on a clock change or when sunrise crosses midnight.
        Morning before = new Morning(base, zone, lat, longitude);
        Morning after = new Morning(base.plusDays(1), zone, lat, longitude);
        if (before.rise == null || after.rise == null) return fixed(fallback);
        return new SunTimes(day, before, set, after);
    }

    private static ZonedDateTime event(LocalDate date, ZoneId zone, double lat, double longitude,
                                       double zenith, boolean setting) {
        double minutes = solarMinutes(date, lat, longitude, zenith, setting);
        if (!Double.isFinite(minutes)) return null;
        return date.atStartOfDay(ZoneOffset.UTC).plusMinutes(Math.round(minutes)).withZoneSameInstant(zone);
    }

    // NOAA Solar Calculator (Meeus). Refine each event at its own UTC time instead of
    // using a single noon declination and equation of time for the entire day.
    private static double solarMinutes(LocalDate date, double lat, double longitude,
                                       double zenith, boolean setting) {
        double meanNoon = 720 - 4 * longitude;
        double minutes = meanNoon;
        for (int pass = 0; pass < 2; pass++) {
            double t = (date.toEpochDay() - 10957.5 + minutes / 1440.0) / 36525.0;
            double mean = Math.toRadians(280.46646 + t * (36000.76983 + .0003032 * t));
            double anomaly = Math.toRadians(357.52911 + t * (35999.05029 - .0001537 * t));
            double eccentricity = .016708634 - t * (.000042037 + .0000001267 * t);
            double centre = (1.914602 - t * (.004817 + .000014 * t)) * Math.sin(anomaly)
                    + (.019993 - .000101 * t) * Math.sin(2 * anomaly) + .000289 * Math.sin(3 * anomaly);
            double node = Math.toRadians(125.04 - 1934.136 * t);
            double apparent = mean + Math.toRadians(centre - .00569 - .00478 * Math.sin(node));
            double tilt = Math.toRadians(23 + (26 + (21.448 - t * (46.815 + t * (.00059 - .001813 * t)))
                    / 60) / 60 + .00256 * Math.cos(node));
            double decl = Math.asin(Math.sin(tilt) * Math.sin(apparent));
            double y = Math.tan(tilt / 2);
            y *= y;
            double equation = 4 * Math.toDegrees(y * Math.sin(2 * mean) - 2 * eccentricity * Math.sin(anomaly)
                    + 4 * eccentricity * y * Math.sin(anomaly) * Math.cos(2 * mean)
                    - .5 * y * y * Math.sin(4 * mean) - 1.25 * eccentricity * eccentricity * Math.sin(2 * anomaly));
            double halfDay = hourMinutes(lat, decl, zenith);
            if (!Double.isFinite(halfDay)) return Double.NaN;
            minutes = meanNoon - equation + (setting ? halfDay : -halfDay);
        }
        return minutes;
    }

    private static double hourMinutes(double latitude, double decl, double zenith) {
        return 4 * Math.toDegrees(Math.acos((Math.cos(Math.toRadians(zenith))
                - Math.sin(latitude) * Math.sin(decl)) / (Math.cos(latitude) * Math.cos(decl))));
    }
}
