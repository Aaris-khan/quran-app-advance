package com.aaris.quran;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.TimeUnit;

/** One bounded, approximate fix while Today is in the foreground. All state lives on the main thread. */
final class SunsetLocation {
    static final String PERMISSION = Manifest.permission.ACCESS_COARSE_LOCATION;
    private static final long FRESH = TimeUnit.MINUTES.toNanos(5);
    private static final long MAX_AGE = TimeUnit.MINUTES.toNanos(15);
    private static final long RETRY = TimeUnit.MINUTES.toNanos(5);
    private final Context context;
    private final LocationManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh;
    private Request pending;
    private Location fix;
    private long nextCheck, zoneChangedAt;

    SunsetLocation(Context context, Runnable refresh) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(LocationManager.class);
        this.refresh = refresh;
    }

    boolean allowed() {
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    boolean searching() { return pending != null; }

    boolean enabled() {
        try {
            if (manager == null) return false;
            if (Build.VERSION.SDK_INT >= 28) return manager.isLocationEnabled();
            return manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    void stop() {
        if (pending != null) pending.cancel();
        nextCheck = 0;
        fix = null;
    }

    void zoneChanged() {
        stop();
        zoneChangedAt = SystemClock.elapsedRealtimeNanos();
    }

    private boolean usable(Location value, long now) {
        if (value == null || !value.hasAccuracy() || !(value.getAccuracy() > 0 && value.getAccuracy() <= 25000)
                || !(Math.abs(value.getLatitude()) < 90 && Math.abs(value.getLongitude()) <= 180)) return false;
        long time = value.getElapsedRealtimeNanos();
        return time > 0 && time >= zoneChangedAt && time <= now && now - time <= MAX_AGE;
    }

    private void consider(Location candidate, long now) {
        if (!usable(candidate, now)) return;
        if (fix == null || candidate.getElapsedRealtimeNanos() > fix.getElapsedRealtimeNanos()
                || (candidate.getElapsedRealtimeNanos() == fix.getElapsedRealtimeNanos()
                && candidate.getAccuracy() < fix.getAccuracy())) fix = new Location(candidate);
    }

    /** Called from the existing minute tick. No periodic background timer or stored coordinates. */
    Location current() {
        if (!allowed() || !enabled()) {
            stop();
            return null;
        }
        long now = SystemClock.elapsedRealtimeNanos();
        if (!usable(fix, now)) fix = null;
        if (pending != null || now < nextCheck) return fix;
        nextCheck = now + RETRY;
        String[] providers = Build.VERSION.SDK_INT >= 31
                ? new String[]{LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER,
                        LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER}
                : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
        String active = null;
        for (String provider : providers) {
            try {
                if (!manager.isProviderEnabled(provider)) continue;
                consider(manager.getLastKnownLocation(provider), SystemClock.elapsedRealtimeNanos());
                if (active == null && !LocationManager.PASSIVE_PROVIDER.equals(provider)) active = provider;
            } catch (SecurityException accessChanged) {
                if (!allowed()) {
                    stop();
                    return null;
                }
                // Some providers require precise permission on older phones. Try the next one.
            } catch (RuntimeException unavailable) {
                // Providers can disappear between two calls.
            }
        }
        if (active != null && (fix == null || now - fix.getElapsedRealtimeNanos() >= FRESH)) {
            pending = new Request();
            pending.start(active);
        }
        return fix;
    }

    private final class Request implements LocationListener {
        private final Runnable timeout = () -> finish(null);

        void start(String provider) {
            main.postDelayed(timeout, 12000);
            try {
                // A single-shot API may immediately redeliver a rejected pre-travel fix.
                // Listen only until the first usable result or the 12-second deadline.
                manager.requestLocationUpdates(provider, 1000, 0, this, Looper.getMainLooper());
            } catch (SecurityException accessChanged) {
                stop();
            } catch (RuntimeException unavailable) {
                cancel();
            }
        }

        void cancel() {
            pending = null;
            main.removeCallbacks(timeout);
            try {
                manager.removeUpdates(this);
            } catch (RuntimeException unavailable) {
                // Revocation or a disappearing provider still invalidates this request.
            }
        }

        @Override public void onLocationChanged(Location value) {
            if (usable(value, SystemClock.elapsedRealtimeNanos())) finish(value);
        }

        private void finish(Location value) {
            // A queued delivery can outlive its request after navigation or a manual override.
            if (pending != this) return;
            cancel();
            if (allowed() && enabled()) consider(value, SystemClock.elapsedRealtimeNanos());
            refresh.run();
        }

        // These callbacks are abstract on API 26–29.
        @Override public void onProviderDisabled(String provider) { finish(null); }
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    }
}
