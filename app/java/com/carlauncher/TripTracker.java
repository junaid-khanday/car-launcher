package com.carlauncher;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** GPS speed and trip computer. Resets automatically when the head unit has been off >30 min. */
final class TripTracker implements LocationListener {
    private static final long RESET_AFTER_MS = 30L * 60 * 1000;

    private static TripTracker shared;
    private final Context appCtx;
    private final LocationManager lm;
    private boolean running, activityActive, serviceActive;
    private long lastPersistMs;
    private final SimpleDateFormat dayKeyFmt = new SimpleDateFormat("yyyyMMdd", Locale.US);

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
    private float smoothSpeedMps;
    private long lastSmoothMs;
    private float bearingDeg = -1f;
    private float liveAvgMileage = 0f;
    private float lastBaseMileage = -1f;
    private long lastObdMs = 0L;
    private float obdSpeedMps = 0f;
    private float obdInstMileage = 0f;
    private long lastObdDistMs = 0L;

    // Demo/simulation
    private final Handler simHandler = new Handler(Looper.getMainLooper());
    private Runnable simRunnable;
    private boolean simRunning;
    private float simRemainingKm;
    private float simMinKmh = 40f;
    private float simMaxKmh = 80f;
    private float simPhase = 0f;

    TripTracker(Context c) {
        appCtx = c.getApplicationContext();
        lm = (LocationManager) appCtx.getSystemService(Context.LOCATION_SERVICE);
    }

    void start() {
        activityActive = true;
        if (running || lm == null) return;
        try {
            if (last == null) {
                android.location.Location best = null;
                for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
                    try {
                        android.location.Location loc = lm.getLastKnownLocation(p);
                        if (loc != null && (best == null || loc.getTime() > best.getTime())) best = loc;
                    } catch (Throwable ignored) {}
                }
                if (best != null) last = best;
            }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 2f, this);
                running = true;
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000, 5f, this);
                running = true;
            }
        } catch (SecurityException ignored) {}
    }

    void stop() {
        activityActive = false;
        // Keep GPS/trip running in background so odometer/fuel/avg stay real-time
        // while Settings/other apps are open. DriveService keeps process alive when enabled.
        boolean keepRunning = serviceActive || Prefs.bool(appCtx, Prefs.DRIVE_SERVICE, true);
        if (!running || keepRunning || lm == null) return;
        try { lm.removeUpdates(this); } catch (Exception ignored) {}
        running = false;
        pauseStartMs = System.currentTimeMillis();
        lastPersistMs = pauseStartMs;
    }

    void reset() {
        tripMeters = 0; maxSpeedMps = 0; driveMs = 0; pauseStartMs = 0;
        speedMps = 0; smoothSpeedMps = 0; lastSmoothMs = 0;
    }

    void resetAllDistance() {
        reset();
        Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, 0f);
        Prefs.setFlt(appCtx, Prefs.TRIP_A_M, 0f);
        Prefs.setFlt(appCtx, Prefs.TRIP_B_M, 0f);
        Prefs.setFlt(appCtx, Prefs.ODO_OFFSET_M, 0f);
        // clear day keys best-effort for recent window
        java.util.Calendar cal = java.util.Calendar.getInstance();
        for (int i = 0; i < 400; i++) {
            Prefs.setFlt(appCtx, Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(cal.getTime()), 0f);
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
        }
    }

    void resetTripA() { Prefs.setFlt(appCtx, Prefs.TRIP_A_M, 0f); }
    void resetTripB() { Prefs.setFlt(appCtx, Prefs.TRIP_B_M, 0f); }
    float tripAKm() { return Prefs.flt(appCtx, Prefs.TRIP_A_M, 0f) / 1000f; }
    float tripBKm() { return Prefs.flt(appCtx, Prefs.TRIP_B_M, 0f) / 1000f; }
    void setTripAKm(float km) { Prefs.setFlt(appCtx, Prefs.TRIP_A_M, Math.max(0f, km) * 1000f); }
    void setTripBKm(float km) { Prefs.setFlt(appCtx, Prefs.TRIP_B_M, Math.max(0f, km) * 1000f); }
    float odoKm() { return (Prefs.flt(appCtx, Prefs.ODO_OFFSET_M, 0f) + Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f)) / 1000f; }
    void setOdoKm(float km) {
        float base = Math.max(0f, km) * 1000f;
        Prefs.setFlt(appCtx, Prefs.ODO_OFFSET_M, Math.max(0f, base - Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f)));
    }

    private float baseMileage() {
        float m = Prefs.flt(appCtx, Prefs.CAR_MILEAGE, 0f);
        if (m <= 0f) {
            CarPresets.Preset p = CarPresets.get(Prefs.str(appCtx, Prefs.CAR_MODEL, "swift"));
            m = p.mileageKmpl > 0 ? p.mileageKmpl : 0f;
        }
        return m;
    }

    float instantMileageKmpl(float speedKmh) {
        if (obdFresh() && obdInstMileage > 0f && speedKmh > 1f) return obdInstMileage;
        float base = baseMileage();
        if (base <= 0f || speedKmh <= 1f) return 0f;
        float factor = speedKmh < 15f ? 0.60f
                : (speedKmh < 30f ? 0.78f
                : (speedKmh < 50f ? 0.92f
                : (speedKmh < 65f ? 1.10f
                : (speedKmh <= 85f ? 1.25f : 0.95f))));
        return base * factor;
    }

    float avgMileageKmpl() {
        float base = baseMileage();
        if (base <= 0f) return 0f;
        if (Math.abs(base - lastBaseMileage) > 0.05f || liveAvgMileage <= 0f) {
            liveAvgMileage = base;
            lastBaseMileage = base;
        }
        return liveAvgMileage;
    }

    private void consumeFuelForDistance(float distMeters, float speedKmh) {
        if (distMeters <= 0f) return;
        float base = baseMileage();
        if (base <= 0f) return;
        float inst = instantMileageKmpl(speedKmh);
        float eff = inst > 0f ? inst : base;
        float km = distMeters / 1000f;
        float avg = avgMileageKmpl();
        liveAvgMileage = (avg * 2.5f + eff * km) / (2.5f + km);
        float fuel = Prefs.flt(appCtx, Prefs.CAR_FUEL_L, 0f);
        if (fuel <= 0f) return;
        float used = km / eff;
        Prefs.setFlt(appCtx, Prefs.CAR_FUEL_L, Math.max(0f, fuel - used));
    }

    /** Debug/simulation: add driven distance/time as if GPS tracked it. */
    void addDrive(float km, float minutes, float speedKmh) {
        if (km <= 0f || minutes <= 0f) return;
        float dist = km * 1000f;
        long ms = (long) (minutes * 60000f);
        tripMeters += dist;
        driveMs += ms;
        String key = Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date());
        Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + dist);
        Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f) + dist);
        Prefs.setFlt(appCtx, Prefs.TRIP_A_M, Prefs.flt(appCtx, Prefs.TRIP_A_M, 0f) + dist);
        Prefs.setFlt(appCtx, Prefs.TRIP_B_M, Prefs.flt(appCtx, Prefs.TRIP_B_M, 0f) + dist);
        consumeFuelForDistance(dist, speedKmh);
        if (speedKmh > 0f) {
            speedMps = speedKmh / 3.6f;
            smoothSpeedMps = speedMps;
            maxSpeedMps = Math.max(maxSpeedMps, speedMps);
            lastUpdateMs = System.currentTimeMillis();
        }
    }

    private boolean obdFresh() {
        return ObdClient.connected() && lastObdMs > 0 && System.currentTimeMillis() - lastObdMs < 4000;
    }

    /** Called by ObdClient whenever a live ELM327 snapshot arrives. */
    void onObdSnapshot(ObdClient.Snapshot s) {
        if (s == null || simRunning) return;
        long now = System.currentTimeMillis();
        if (!Double.isNaN(s.odoKm) && s.odoKm > 0d) {
            setOdoKm((float) s.odoKm);
        }
        if (!Float.isNaN(s.fuelPct) && s.fuelPct >= 0f && s.fuelPct <= 100f) {
            CarPresets.Preset p = CarPresets.get(Prefs.str(appCtx, Prefs.CAR_MODEL, "swift"));
            float tank = Prefs.flt(appCtx, Prefs.CAR_TANK_L, p.tankL);
            if (tank > 0f) Prefs.setFlt(appCtx, Prefs.CAR_FUEL_L, tank * (s.fuelPct / 100f));
        }
        if (!Float.isNaN(s.speed) && s.speed >= 0f) {
            obdSpeedMps = s.speed / 3.6f;
            speedMps = obdSpeedMps;
            if (lastSmoothMs <= 0) smoothSpeedMps = speedMps;
            else smoothSpeedMps += (speedMps - smoothSpeedMps) * 0.65f;
            if (smoothSpeedMps < 0.2f && speedMps < 0.2f) smoothSpeedMps = 0f;
            lastSmoothMs = now;
            if (smoothSpeedMps > maxSpeedMps) maxSpeedMps = smoothSpeedMps;
            lastObdMs = now;
            lastUpdateMs = now;

            if (lastObdDistMs > 0 && (now - lastObdDistMs) < 5000 && obdSpeedMps > 0.2f) {
                long dt = now - lastObdDistMs;
                float dist = obdSpeedMps * (dt / 1000f);
                tripMeters += dist;
                driveMs += dt;
                if (Double.isNaN(s.odoKm) || s.odoKm <= 0d) {
                    String key = Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date(now));
                    Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + dist);
                    Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f) + dist);
                    Prefs.setFlt(appCtx, Prefs.TRIP_A_M, Prefs.flt(appCtx, Prefs.TRIP_A_M, 0f) + dist);
                    Prefs.setFlt(appCtx, Prefs.TRIP_B_M, Prefs.flt(appCtx, Prefs.TRIP_B_M, 0f) + dist);
                } else {
                    String key = Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date(now));
                    Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + dist);
                    Prefs.setFlt(appCtx, Prefs.TRIP_A_M, Prefs.flt(appCtx, Prefs.TRIP_A_M, 0f) + dist);
                    Prefs.setFlt(appCtx, Prefs.TRIP_B_M, Prefs.flt(appCtx, Prefs.TRIP_B_M, 0f) + dist);
                }
                if (Float.isNaN(s.fuelPct) || s.fuelPct < 0f) {
                    consumeFuelForDistance(dist, s.speed);
                }
            }
            lastObdDistMs = now;
        }
        if (!Float.isNaN(s.fuelLph) && s.fuelLph > 0.1f && !Float.isNaN(s.speed) && s.speed > 1f) {
            obdInstMileage = Math.max(1f, Math.min(45f, s.speed / s.fuelLph));
        } else {
            obdInstMileage = 0f;
        }
    }

    boolean hasFix() { return lastUpdateMs > 0 && System.currentTimeMillis() - lastUpdateMs < 15000; }
    private boolean speedFresh() { return lastUpdateMs > 0 && System.currentTimeMillis() - lastUpdateMs < 8000; }

    /** Speed in km/h (always stored internally in km/h for the speed limit comparison). */
    float speedKmh() { return speedFresh() ? speedMps * 3.6f : 0f; }
    float tripKm() { return (float) (tripMeters / 1000.0); }
    float todayKm() {
        return Prefs.flt(appCtx, Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date()), 0f) / 1000f;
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
    float avgKmh() {
        if (driveMs < 1000 || tripMeters < 1) return 0f;
        double kmh = (tripMeters / 1000.0) / (driveMs / 3600000.0);
        if (kmh < 0 || kmh > 240) return 0f;
        return (float) kmh;
    }
    long driveMinutes() { return driveMs / 60000; }
    long locationTime() { return last == null ? 0 : last.getTime(); }
    double latitude() { return last == null ? 0 : last.getLatitude(); }
    double longitude() { return last == null ? 0 : last.getLongitude(); }
    boolean hasCoords() { return last != null; }
    float bearingDeg() { return bearingDeg; }

    @Override public void onLocationChanged(Location loc) {
        if (loc == null) return;
        if (obdFresh()) { last = loc; return; }
        long now = System.currentTimeMillis();
        if (last != null) {
            long dtLoc = loc.getTime() - last.getTime();
            long dtWall = now - lastUpdateMs;
            long dt = (dtLoc > 200 && dtLoc < 120_000) ? dtLoc : (lastUpdateMs > 0 ? dtWall : 1000L);
            if (dt > 0 && dt < 120_000) {
                float dist = last.distanceTo(loc);
                // Reject implausible GPS jumps while still allowing batched background updates (Songs/Reverse/Settings)
                if (dist < 10_000f) {
                    float instMps = dist / (dt / 1000f);
                    if (instMps <= 80f) { // ignore impossible spikes
                        tripMeters += dist;
                        if (dist > 0.5f || instMps > 0.8f) driveMs += dt;
                        if (dist > 0.5f) {
                            String key = Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date(now));
                            Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + dist);
                            Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f) + dist);
                            Prefs.setFlt(appCtx, Prefs.TRIP_A_M, Prefs.flt(appCtx, Prefs.TRIP_A_M, 0f) + dist);
                            Prefs.setFlt(appCtx, Prefs.TRIP_B_M, Prefs.flt(appCtx, Prefs.TRIP_B_M, 0f) + dist);
                            consumeFuelForDistance(dist, instMps * 3.6f);
                            lastPersistMs = now;
                        }
                    }
                }
            }
        }
        long prevUpdateMs = lastUpdateMs;
        lastUpdateMs = now;
        if (loc.hasSpeed()) {
            speedMps = Math.max(0, loc.getSpeed());
        } else if (last != null) {
            float d = last.distanceTo(loc);
            long dtLoc = loc.getTime() - last.getTime();
            long dtWall = prevUpdateMs > 0 ? (now - prevUpdateMs) : 1000;
            long dt = (dtLoc > 200 && dtLoc < 120_000) ? dtLoc : dtWall;
            if (dt <= 0 || dt > 120_000) dt = 1000;
            speedMps = Math.max(0, Math.min(80f, d / (dt / 1000f)));
        } else {
            speedMps = 0;
        }
        // Some GPS chips report exactly 0 when they do not know the direction: work it out from the movement instead
        if (loc.hasBearing() && loc.getBearing() != 0f) bearingDeg = loc.getBearing();
        else if (last != null && last.distanceTo(loc) > 2f) bearingDeg = (last.bearingTo(loc) + 360f) % 360f; // bearingTo is -180..180; below 0 means unknown here
        last = loc;
        // Smooth displayed speed so the needle/number feels like a real cluster (no jumpy GPS noise).
        if (lastSmoothMs <= 0) {
            smoothSpeedMps = speedMps;
        } else {
            float dtSec = Math.max(0.2f, Math.min(2.5f, (now - lastSmoothMs) / 1000f));
            float alpha = Math.min(1f, dtSec / 0.7f); // ~0.7s response
            smoothSpeedMps += (speedMps - smoothSpeedMps) * alpha;
            if (smoothSpeedMps < 0.25f && speedMps < 0.25f) smoothSpeedMps = 0f;
        }
        lastSmoothMs = now;
        if (smoothSpeedMps > maxSpeedMps) maxSpeedMps = smoothSpeedMps;
    }

    /** Smoothed speed for UI (km/h). */
    float displaySpeedKmh() { return speedFresh() ? smoothSpeedMps * 3.6f : 0f; }
    float displayAvgKmh() { return avgKmh(); }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}

    // ---- Demo/simulation (for emulator/testing real-time cluster behavior) ----
    void startSimulation(float totalKm, float minKmh, float maxKmh) {
        float autoScale = totalKm <= 0f ? 15f : Math.min(60f, Math.max(12f, totalKm * 3f));
        startSimulation(totalKm, minKmh, maxKmh, autoScale);
    }
    void startSimulation(float totalKm, float minKmh, float maxKmh, float timeScale) {
        startSimulation(totalKm, minKmh, maxKmh, timeScale, false);
    }
    void startSimulation(float totalKm, float minKmh, float maxKmh, float timeScale, final boolean holdMax) {
        stopSimulation();
        simRemainingKm = Math.max(0f, totalKm);
        simMinKmh = Math.max(1f, minKmh);
        simMaxKmh = Math.max(simMinKmh, maxKmh);
        simPhase = simMinKmh; // start cleanly from low speed (e.g. 1 km/h) and ramp realistically
        simRunning = true;
        final float scale = Math.max(1f, timeScale);
        final boolean[] accel = {true};
        simRunnable = new Runnable() {
            @Override public void run() {
                if (!simRunning) return;
                if (simRemainingKm <= 0.01f) { stopSimulation(); return; }
                float mileage = Prefs.flt(appCtx, Prefs.CAR_MILEAGE, 0f);
                if (mileage <= 0f) { CarPresets.Preset p = CarPresets.get(Prefs.str(appCtx, Prefs.CAR_MODEL, "swift")); mileage = p.mileageKmpl; }
                float fuel = Prefs.flt(appCtx, Prefs.CAR_FUEL_L, 0f);
                if (fuel <= 0.01f || mileage <= 0f) { stopSimulation(); return; }
                float speed = simPhase;
                // Realistic Swift 5-speed acceleration/deceleration curve per gear
                float step = speed < 12f ? 3.0f : (speed < 25f ? 3.5f : (speed < 42f ? 4.0f : (speed < 65f ? 4.5f : 5.0f)));
                if (accel[0]) {
                    simPhase += step;
                    if (simPhase >= simMaxKmh) {
                        simPhase = simMaxKmh;
                        if (!holdMax) accel[0] = false;
                    }
                } else {
                    simPhase -= step;
                    if (simPhase <= simMinKmh) { simPhase = simMinKmh; accel[0] = true; }
                }
                float dtMinReal = 1f / 60f;
                float simMinutes = dtMinReal * scale;
                float km = speed * (simMinutes / 60f);
                float maxKmByFuel = fuel * mileage;
                if (km > maxKmByFuel) km = maxKmByFuel;
                if (km > simRemainingKm) km = simRemainingKm;
                if (km <= 0.0001f) { stopSimulation(); return; }
                float actualMinutes = (km / speed) * 60f;
                addDrive(km, actualMinutes, speed);
                bearingDeg = 90f + (float) Math.sin(speed * 0.08f) * 20f;
                simRemainingKm -= km;
                simHandler.postDelayed(this, 1000);
            }
        };
        simHandler.post(simRunnable);
    }

    void stopSimulation() {
        simRunning = false;
        if (simRunnable != null) simHandler.removeCallbacks(simRunnable);
        simRunnable = null;
        speedMps = 0f;
        smoothSpeedMps = 0f;
        lastUpdateMs = System.currentTimeMillis();
    }

    boolean isSimRunning() { return simRunning; }
}