package com.aaris.quran;

import android.location.Location;
import com.aaris.quran.SunsetPlaces.Place;
import com.aaris.quran.core.SkyClock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** One render's clock, solar inputs and source. Never retained by the views or saved to disk. */
final class SunsetSchedule {
    final ZonedDateTime now;
    final Place place, near;
    final boolean automatic, zoneOnly, cityClock, mismatch, checkClock;
    private final LocalTime fixed;
    private final boolean local;

    SunsetSchedule(SunsetPlaces places, ZonedDateTime phone, LocalTime fixed, boolean automatic,
                   Location fix, Place near, Place manual, boolean manualCityTime, Boolean travelCityTime) {
        this.fixed = fixed;
        this.automatic = automatic;
        ZoneId phoneZone = phone.getZone();
        zoneOnly = automatic && fix == null;
        this.near = near;
        Place city = automatic ? near : manual;
        ZoneId cityZone = city == null ? phoneZone : city.localZone(phoneZone);
        ZonedDateTime there = phone.withZoneSameInstant(cityZone);
        int gap = Math.abs(there.getOffset().getTotalSeconds() - phone.getOffset().getTotalSeconds());
        mismatch = automatic && near != null && gap != 0;
        // A nearby point alone cannot distinguish two sides of a border. Correct a clearly
        // distant phone clock near a single city centre, and always expose both clocks.
        boolean infer = mismatch && gap >= 3 * 3600 && places.closeToCentre(fix, near);
        boolean travel = travelCityTime != null ? travelCityTime : infer;
        cityClock = automatic ? mismatch && travel : manual != null && manualCityTime;
        checkClock = mismatch && travelCityTime == null && !infer;
        now = cityClock ? there : phone;
        if (!automatic) place = manual;
        else if (zoneOnly) place = places.reference(phoneZone);
        else place = new Place("Local", cityZone.getId(), fix.getLatitude(), fix.getLongitude());
        // If the user keeps a distant phone clock, use the sunset on that phone date.
        local = cityClock || cityZone.equals(phoneZone) || cityZone.getRules().equals(phoneZone.getRules());
    }

    private SkyClock.SunTimes at(ZonedDateTime time) {
        if (place == null) return SkyClock.fixed(fixed);
        if (local) return SkyClock.localSolar(time, place.lat, place.lon, fixed);
        return SkyClock.solar(time.toLocalDate(), time.getZone(), place.lat, place.lon, fixed);
    }

    SkyClock.SunTimes current() { return at(now); }

    SkyClock.SunTimes forDay(LocalDate date) {
        return at(date.atTime(LocalTime.NOON).atZone(now.getZone()));
    }
}
