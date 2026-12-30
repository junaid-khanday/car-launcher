package com.carlauncher;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;

/** GPS speed and trip computer. Resets automatically when the head unit has been off >30 min. */
final class TripTracker implements LocationListener {
    private static final long RESET_AFTER_MS = 30L * 60 * 1000;

    private static TripTracker shared;
    private final Context appCtx;
    private final LocationManager lm;
    private boolean running, activityActive, serviceActive;
    private long lastPersistMs;
    private final java.text.SimpleDateFormat dayKeyFmt = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US);

    static synchronized TripTracker shared(Context c) {
        if (shared == null) shared = new TripTracker(c.getApplicationContext());
        return shared;
    }

    void setServiceActive(boolean on) {
        serviceActive = on;
        if (on) start(); else if (!activityActive) stop();
    }
    private Location last;
    private long lastUpdateMs;
    private float speedMps;
    private double tripMeters;
    private float maxSpeedMps;
    private long driveMs;
    private long pauseStartMs;

    TripTracker(Context c) {
        appCtx = c.getApplicationContext();
        lm = (LocationManager) appCtx.getSystemService(Context.LOCATION_SERVICE);
    }

    void start() {
        activityActive = true;
        if (running || lm == null) return;
        long now = System.currentTimeMillis();
        if (pauseStartMs > 0 && now - pauseStartMs > RESET_AFTER_MS) reset();
        pauseStartMs = 0;
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 800, 0, this);
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1500, 0, this);
            }
            Location gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (gps != null) onLocationChanged(gps);
        } catch (SecurityException ignored) {
        }
        running = true;
    }

    void stop() {
        activityActive = false;
        if (serviceActive || !running) return;
        try { lm.removeUpdates(this); } catch (Exception ignored) {}
        running = false;
        pauseStartMs = System.currentTimeMillis();
    }

    void reset() {
        tripMeters = 0;
        maxSpeedMps = 0;
        driveMs = 0;
    }

    void resetAllDistance() {
        reset();
        Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, 0f);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        for (int i = 0; i < 14; i++) {
            Prefs.setFlt(appCtx, Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(cal.getTime()), 0f);
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
        }
    }

    boolean hasFix() { return lastUpdateMs > 0 && System.currentTimeMillis() - lastUpdateMs < 15000; }

    /** Speed in km/h (always stored internally in km/h for the speed limit comparison). */
    float speedKmh() { return speedMps * 3.6f; }
    float tripKm() { return (float) (tripMeters / 1000.0); }
    float todayKm() {
        return Prefs.flt(appCtx, Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new java.util.Date()), 0f) / 1000f;
    }
    float last7DaysKm() {
        float sumM = 0f;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        for (int i = 0; i < 7; i++) {
            sumM += Prefs.flt(appCtx, Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(cal.getTime()), 0f);
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
        }
        return sumM / 1000f;
    }
    float totalKm() { return Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f) / 1000f; }
    float maxKmh() { return maxSpeedMps * 3.6f; }
    float avgKmh() { return driveMs > 1000 ? (float) (tripMeters / (driveMs / 3600000.0)) : 0; }
    long driveMinutes() { return driveMs / 60000; }
    long locationTime() { return last == null ? 0 : last.getTime(); }
    double latitude() { return last == null ? 0 : last.getLatitude(); }
    double longitude() { return last == null ? 0 : last.getLongitude(); }
    boolean hasCoords() { return last != null; }

    @Override public void onLocationChanged(Location loc) {
        if (loc == null) return;
        long now = System.currentTimeMillis();
        if (last != null) {
            long dt = now - last.getTime();
            if (dt > 0 && dt < 10000) {
                float dist = last.distanceTo(loc);
                // Reject implausible GPS jumps
                if (dist < 500) {
                    tripMeters += dist;
                    driveMs += dt;
                    if (dist > 0.5f) {
                        String key = Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new java.util.Date(now));
                        Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + dist);
                        Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f) + dist);
                        lastPersistMs = now;
                    }
                }
            }
        }
        last = loc;
        lastUpdateMs = now;
        if (loc.hasSpeed()) {
            speedMps = Math.max(0, loc.getSpeed());
        } else if (last != null) {
            speedMps = 0;
        }
        if (speedMps > maxSpeedMps) maxSpeedMps = speedMps;
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}
}
