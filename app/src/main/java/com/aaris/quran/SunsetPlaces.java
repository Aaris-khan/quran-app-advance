package com.aaris.quran;

import android.content.Context;
import android.location.Location;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** Offline place names. A zone's representative point is never a device fix. */
final class SunsetPlaces {
    static final class Place {
        final String name, zone;
        final double lat, lon;

        Place(String name, String zone, double lat, double lon) {
            this.name = name;
            this.zone = zone;
            this.lat = lat;
            this.lon = lon;
        }

        ZoneId localZone(ZoneId phone) {
            try {
                return ZoneId.of(zone);
            } catch (DateTimeException unknownOnOlderAndroid) {
                return phone;
            }
        }

        @Override public String toString() { return name; }
    }

    private static SunsetPlaces shared;
    private final Map<String, Place> byZone = new HashMap<>();
    private final Map<String, Place> cities = new TreeMap<>();

    static synchronized SunsetPlaces get(Context context) {
        if (shared == null) shared = new SunsetPlaces(context);
        return shared;
    }

    private SunsetPlaces(Context context) {
        try (BufferedReader rows = new BufferedReader(new InputStreamReader(
                context.getResources().openRawResource(R.raw.sunset_places), StandardCharsets.UTF_8))) {
            String line;
            while ((line = rows.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] row = line.split("\t");
                Place place = new Place(row[0], row[1], Double.parseDouble(row[2]), Double.parseDouble(row[3]));
                cities.put(place.name, place);
                byZone.putIfAbsent(place.zone, place);
                for (int i = 4; i < row.length; i++) byZone.putIfAbsent(row[i], place);
            }
        } catch (IOException unavailable) {
            // A partial index must not promote an extra city to the reference for an entire zone.
            cities.clear();
            byZone.clear();
        }
    }

    // A nearby name helps the reader check the area. Never snap a fix to the city centre.
    Place nearby(double latitude, double longitude) {
        Place nearest = null;
        float best = 20000;
        float[] distance = new float[1];
        for (Place place : cities.values()) {
            if (Math.abs(place.lat - latitude) > 0.2) continue;
            Location.distanceBetween(latitude, longitude, place.lat, place.lon, distance);
            if (distance[0] < best) {
                nearest = place;
                best = distance[0];
            }
        }
        return nearest;
    }

    Place city(String name) { return cities.get(name); }
    Place reference(ZoneId zone) { return byZone.get(zone.getId()); }
    Place[] choices() { return cities.values().toArray(new Place[0]); }
}
