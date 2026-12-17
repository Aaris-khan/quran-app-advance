package com.aaris.quran.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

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

    public static final class SunTimes {
        public final LocalTime dawn, sunrise, sunset;
        public final boolean estimated;

        private SunTimes(LocalTime dawn, LocalTime sunrise, LocalTime sunset, boolean estimated) {
            this.dawn = dawn;
            this.sunrise = sunrise;
            this.sunset = sunset;
            this.estimated = estimated;
        }
    }

    /** A user-set rollover time must never be presented as an astronomical iftar prediction. */
    public static SunTimes fixed(LocalTime sunset) {
        return new SunTimes(LocalTime.of(5, 0), LocalTime.of(6, 0), sunset, false);
    }

    /** NOAA fractional-year solar approximation. East longitudes are positive. */
    public static SunTimes solar(LocalDate date, ZoneId zone, double latitude, double longitude,
                                 LocalTime fallback) {
        if (!(Math.abs(latitude) < 90 && Math.abs(longitude) <= 180)) return fixed(fallback);
        double g = 2 * Math.PI * (date.getDayOfYear() - 1) / date.lengthOfYear();
        double equation = 229.18 * (.000075 + .001868 * Math.cos(g) - .032077 * Math.sin(g)
                - .014615 * Math.cos(2 * g) - .040849 * Math.sin(2 * g));
        double decl = .006918 - .399912 * Math.cos(g) + .070257 * Math.sin(g)
                - .006758 * Math.cos(2 * g) + .000907 * Math.sin(2 * g)
                - .002697 * Math.cos(3 * g) + .00148 * Math.sin(3 * g);
        double noon = 720 - 4 * longitude - equation;
        double lat = Math.toRadians(latitude);
        double halfDay = hourMinutes(lat, decl, 90.833);
        if (!Double.isFinite(halfDay)) return fixed(fallback);
        LocalTime rise = clock(date, zone, noon - halfDay);
        LocalTime set = clock(date, zone, noon + halfDay);
        if (rise == null || set == null || !rise.isBefore(set)) return fixed(fallback);
        // Astronomical twilight bounds the odd-night hint. This is not a prayer timetable.
        double twilight = hourMinutes(lat, decl, 108);
        LocalTime dawn = Double.isFinite(twilight) ? clock(date, zone, noon - twilight) : null;
        if (dawn == null || dawn.isAfter(rise)) dawn = rise;
        return new SunTimes(dawn, rise, set, true);
    }

    private static double hourMinutes(double latitude, double decl, double zenith) {
        return 4 * Math.toDegrees(Math.acos((Math.cos(Math.toRadians(zenith))
                - Math.sin(latitude) * Math.sin(decl)) / (Math.cos(latitude) * Math.cos(decl))));
    }

    private static LocalTime clock(LocalDate date, ZoneId zone, double utcMinutes) {
        // Evaluate the offset at the event itself, including a DST transition on this date.
        java.time.ZonedDateTime local = date.atStartOfDay(ZoneOffset.UTC)
                .plusMinutes(Math.round(utcMinutes)).withZoneSameInstant(zone);
        return local.toLocalDate().equals(date) ? local.toLocalTime() : null;
    }
}
