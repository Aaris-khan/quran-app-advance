package com.aaris.quran;

import android.content.Context;
import android.location.Location;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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
    private final Map<Place, String> names = new HashMap<>();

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

    // Keep Hindi vowel signs. Fold the nukta and optional Arabic vocalization, and
    // match common Urdu keyboard variants without changing the name we save.
    private static String key(String label) {
        String value = Normalizer.normalize(label.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '़' || ch == 'ـ' || (ch >= 0x300 && ch <= 0x36f)
                    || (ch >= 0x64b && ch <= 0x65f)) continue;
            if (Character.isLetterOrDigit(ch) || Character.getType(ch) == Character.NON_SPACING_MARK
                    || Character.getType(ch) == Character.COMBINING_SPACING_MARK) {
                result.append(ch == 'ك' ? 'ک' : ch == 'ي' ? 'ی' : ch);
            }
        }
        return result.toString();
    }

    // Build only on opening the picker, not during the first Today frame.
    private void indexNames(Context context) {
        for (Place place : cities.values()) names.put(place, key(place.name));
        try (BufferedReader rows = new BufferedReader(new InputStreamReader(
                context.getResources().openRawResource(R.raw.sunset_names), StandardCharsets.UTF_8))) {
            String line;
            while ((line = rows.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] row = line.split("\t");
                Place place = city(row[0]);
                if (place == null) continue;
                StringBuilder keys = new StringBuilder(names.get(place));
                for (int i = 1; i < row.length; i++) keys.append('|').append(key(row[i]));
                names.put(place, keys.toString());
            }
        } catch (IOException unavailable) {
            // The canonical names are always searchable.
        }
    }

    List<Place> search(Context context, String query, ZoneId phone) {
        if (names.isEmpty()) indexNames(context);
        String needle = key(query);
        Place reference = reference(phone);
        List<Place> first = new ArrayList<>(), others = new ArrayList<>();
        for (Place place : cities.values()) {
            String value = names.get(place);
            if (!value.contains(needle)) continue;
            boolean preferred = needle.isEmpty() ? reference != null && place.zone.equals(reference.zone)
                    : value.startsWith(needle) || value.contains("|" + needle);
            (preferred ? first : others).add(place);
        }
        first.addAll(others);
        return first;
    }

    // A nearby name helps the reader check the area. Never snap a fix to the city centre.
    Place nearby(Location fix) {
        Place nearest = null;
        float best = 20000;
        float[] distance = new float[1];
        for (Place place : cities.values()) {
            if (Math.abs(place.lat - fix.getLatitude()) > 0.2) continue;
            Location.distanceBetween(fix.getLatitude(), fix.getLongitude(), place.lat, place.lon, distance);
            if (distance[0] < best) {
                nearest = place;
                best = distance[0];
            }
        }
        return nearest;
    }

    /** Conservative travel hint, not a time-zone boundary map. */
    boolean closeToCentre(Location fix, Place near) {
        float[] distance = new float[1];
        Location.distanceBetween(fix.getLatitude(), fix.getLongitude(), near.lat, near.lon, distance);
        if (distance[0] + fix.getAccuracy() > 12000) return false;
        for (Place place : cities.values()) {
            if (place.zone.equals(near.zone) || Math.abs(place.lat - fix.getLatitude()) > 0.5) continue;
            Location.distanceBetween(fix.getLatitude(), fix.getLongitude(), place.lat, place.lon, distance);
            if (distance[0] < 50000) return false;
        }
        return true;
    }

    Place city(String name) { return cities.get(name); }
    Place reference(ZoneId zone) { return byZone.get(zone.getId()); }
    Place[] choices() { return cities.values().toArray(new Place[0]); }
}
