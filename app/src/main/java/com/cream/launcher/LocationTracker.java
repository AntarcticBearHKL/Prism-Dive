package com.cream.launcher;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * Battery-aware movement recorder.
 *
 * <p>Passive updates are free; network updates are deliberately slow. A short
 * GPS burst starts only after a meaningful displacement, so the path is dense
 * while the user is actually moving and quiet while the phone is still.</p>
 */
final class LocationTracker implements LocationListener {

    private static final long NETWORK_INTERVAL = 10L * 60L * 1000L;
    private static final float NETWORK_DISTANCE = 250f;
    private static final long GPS_BURST_MS = 10L * 60L * 1000L;
    private static final long GPS_INTERVAL = 60L * 1000L;
    private static final float GPS_DISTANCE = 35f;
    private static final long GPS_COOLDOWN = 5L * 60L * 1000L;

    private static volatile LocationTracker instance;

    private final Context context;
    private final LocationManager manager;
    private final LocationArchive archive;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable stopGps = () -> stopGpsBurst();
    private boolean started;
    private boolean gpsRunning;
    private long lastGpsAt;

    private LocationTracker(Context context) {
        this.context = context.getApplicationContext();
        this.manager = (LocationManager) this.context.getSystemService(
                Context.LOCATION_SERVICE);
        this.archive = LocationArchive.get(this.context);
    }

    static synchronized LocationTracker get(Context context) {
        if (instance == null) {
            instance = new LocationTracker(context);
        }
        return instance;
    }

    synchronized void start() {
        if (started || manager == null || !hasForeground()) return;
        started = true;
        register(LocationManager.PASSIVE_PROVIDER, 0L, 0f);
        register(LocationManager.NETWORK_PROVIDER, NETWORK_INTERVAL, NETWORK_DISTANCE);
        captureNow();
    }

    synchronized void captureNow() {
        if (manager == null || !hasForeground()) return;
        Location best = null;
        long now = System.currentTimeMillis();
        try {
            for (String provider : manager.getProviders(true)) {
                Location candidate = manager.getLastKnownLocation(provider);
                if (candidate == null) continue;
                if (now - candidate.getTime() > 30L * 60L * 1000L) continue;
                if (best == null || candidate.getTime() > best.getTime()) best = candidate;
            }
        } catch (Throwable ignored) {
        }
        if (best != null) record(best, "snapshot");
    }

    synchronized boolean isStarted() {
        return started;
    }

    boolean hasForeground() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onLocationChanged(Location location) {
        if (location == null) return;
        record(location, location.getProvider() == null
                ? "update" : location.getProvider());
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    @Override
    public void onProviderEnabled(String provider) {
    }

    @Override
    public void onProviderDisabled(String provider) {
    }

    private synchronized void record(Location location, String source) {
        if (location == null) return;
        if (location.hasAccuracy() && location.getAccuracy() > 500f) return;
        LocationArchive.Point previous = archive.last();
        long time = location.getTime() > 0L
                ? location.getTime() : System.currentTimeMillis();
        double distance = -1d;
        long elapsed = 0L;
        if (previous != null) {
            float[] result = new float[1];
            Location.distanceBetween(previous.lat, previous.lng,
                    location.getLatitude(), location.getLongitude(), result);
            distance = result[0];
            elapsed = Math.max(0L, time - previous.time);
            if (distance < 20d && elapsed < 5L * 60L * 1000L) return;
            if (distance < 50d && elapsed < 30L * 60L * 1000L) return;
            if ("passive".equals(source) && distance < 100d
                    && elapsed < 15L * 60L * 1000L) return;
        }
        archive.insert(location, source);
        if (distance >= 350d && previous != null) {
            startGpsBurst();
        }
    }

    private void startGpsBurst() {
        if (gpsRunning) return;
        long now = System.currentTimeMillis();
        if (now - lastGpsAt < GPS_COOLDOWN) return;
        if (manager == null) return;
        try {
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return;
        } catch (Throwable ignored) {
            return;
        }
        gpsRunning = true;
        lastGpsAt = now;
        register(LocationManager.GPS_PROVIDER, GPS_INTERVAL, GPS_DISTANCE);
        main.removeCallbacks(stopGps);
        main.postDelayed(stopGps, GPS_BURST_MS);
    }

    private void stopGpsBurst() {
        if (!gpsRunning) return;
        gpsRunning = false;
        main.removeCallbacks(stopGps);
        try {
            if (manager != null) manager.removeUpdates(this);
        } catch (Throwable ignored) {
        }
        // removeUpdates also drops the low-power listeners, so restore them.
        register(LocationManager.PASSIVE_PROVIDER, 0L, 0f);
        register(LocationManager.NETWORK_PROVIDER, NETWORK_INTERVAL, NETWORK_DISTANCE);
    }

    private void register(String provider, long minTime, float minDistance) {
        if (manager == null) return;
        try {
            if (!manager.isProviderEnabled(provider)) return;
            manager.requestLocationUpdates(provider, minTime, minDistance,
                    this, Looper.getMainLooper());
        } catch (Throwable ignored) {
        }
    }
}
