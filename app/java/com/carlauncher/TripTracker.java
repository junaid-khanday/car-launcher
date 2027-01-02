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
    private Location anchor;          // last position that was counted as driven
    private Location turnFrom;        // for working out the direction when the GPS gives none
    private long anchorMs, lastFixMs, gpsFixMs, movedMs;
    private double lat, lon;          // position shown on the map; does not wander while standing
    private double pendingM;          // driven but not saved yet
    private long flushedMs;
    private boolean dopplerSeen;      // this GPS reports speed
    private int steadySteps;          // steps in one direction while the GPS says "standing"
    private float stepCourse;
    private boolean speedGone;        // the GPS did give a speed before
    private double skippedM;
    private long skippedMs;
    private long lastUpdateMs;
    private float speedMps;
    private double tripMeters;
    private float maxSpeedMps;
    private long driveMs;
    private long pauseStartMs;
    private float smoothSpeedMps;
    private long lastSmoothMs;
    private float bearingDeg = -1f;
    private long fixElapsedMs;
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

    // ---- Fuel used while standing with the engine on ----
    private static final long IDLE_TICK_MS = 5_000, IDLE_MAX_MS = 20 * 60_000L;
    private long idleTickMs, idleRunMs;
    private double idleL; // used but not saved yet
    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            countIdle();
            simHandler.postDelayed(this, IDLE_TICK_MS);
        }
    };

    /** Typical petrol engine at idle: a little over half a litre an hour per litre of engine size. */
    static float idleLph(Context c) {
        float size = Prefs.flt(c, Prefs.OBD_CC, 0f);
        return 0.58f * (size > 0f ? size : 1.2f);
    }

    private void countIdle() {
        long now = android.os.SystemClock.elapsedRealtime(), dt = idleTickMs > 0 ? now - idleTickMs : 0;
        idleTickMs = now;
        if (dt > 60_000) idleRunMs = 0; // the unit slept: a new trip
        boolean moving = speedKmh() >= 1f;
        if (moving) idleRunMs = 0;
        float rate = 0f;
        if (!moving && !simRunning && dt > 0 && dt <= 15_000 && Prefs.bool(appCtx, Prefs.IDLE_FUEL, false)) {
            ObdClient.Snapshot s = obdFresh() ? ObdClient.snapshot() : null;
            if (s != null && !Float.isNaN(s.rpm)) { // the car says whether its engine runs, and often how much it burns
                boolean tankSensor = !Float.isNaN(s.fuelPct) && s.fuelPct >= 0f;
                if (s.rpm > 300f && !tankSensor) rate = s.fuelLph > 0.1f && s.fuelLph < 4f ? s.fuelLph : idleLph(appCtx);
            } else if (idleRunMs < IDLE_MAX_MS) {
                // Without OBD the engine cannot be seen. The unit is on, so it probably runs; after 20 minutes it probably does not
                android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
                if (pm == null || pm.isInteractive()) rate = idleLph(appCtx);
            }
            idleRunMs += dt;
        }
        idleL += rate * dt / 3_600_000.0;
        if (idleL >= 0.005 || (moving && idleL > 0)) {
            float fuel = Prefs.flt(appCtx, Prefs.CAR_FUEL_L, 0f);
            if (fuel > 0f) Prefs.setFlt(appCtx, Prefs.CAR_FUEL_L, (float) Math.max(0.0, fuel - idleL));
            android.util.Log.d("Trip", String.format(Locale.US, "idle fuel %.4f L, %.3f L left", idleL, Math.max(0.0, fuel - idleL)));
            idleL = 0;
        }
    }

    void start() {
        activityActive = true;
        if (idleTickMs == 0) {
            idleTickMs = android.os.SystemClock.elapsedRealtime();
            simHandler.postDelayed(idleTick, IDLE_TICK_MS);
        }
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
                if (best != null) {
                    last = best;
                    lat = best.getLatitude();
                    lon = best.getLongitude();
                }
            }
        } catch (SecurityException ignored) {}
        // Ask even when a provider is switched off: updates then begin as soon as it is switched on
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                lm.requestLocationUpdates(p, LocationManager.GPS_PROVIDER.equals(p) ? 1000 : 2000, 0f, this);
                running = true;
            } catch (SecurityException | IllegalArgumentException ignored) {}
        }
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
        flush();
    }

    void reset() {
        tripMeters = 0; maxSpeedMps = 0; driveMs = 0; pauseStartMs = 0;
        speedMps = 0; smoothSpeedMps = 0; lastSmoothMs = 0;
    }

    void resetAllDistance() {
        flush();
        float odo = odoKm(); // the odometer is the car's own reading: keep it
        reset();
        Prefs.setFlt(appCtx, Prefs.DIST_TOTAL_M, 0f);
        Prefs.setFlt(appCtx, Prefs.TRIP_A_M, 0f);
        Prefs.setFlt(appCtx, Prefs.TRIP_B_M, 0f);
        setOdoKm(odo);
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
        flush();
        float base = Math.max(0f, km) * 1000f;
        Prefs.setFlt(appCtx, Prefs.ODO_OFFSET_M, base - Prefs.flt(appCtx, Prefs.DIST_TOTAL_M, 0f)); // may be negative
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
    double latitude() { return lat; }
    double longitude() { return lon; }
    boolean hasCoords() { return last != null; }
    float bearingDeg() { return bearingDeg; }

    private boolean reversing;
    /** In reverse the car moves one way and points the other. */
    void setReversing(boolean on) {
        if (on == reversing) return;
        reversing = on;
        turnFrom = null;
    }
    boolean reversing() { return reversing; }
    private float facing(float course) { return reversing ? (course + 180f) % 360f : course; }
    private static float distance(double la, double lo, Location b) {
        float[] r = new float[1];
        Location.distanceBetween(la, lo, b.getLatitude(), b.getLongitude(), r);
        return r[0];
    }

    /** Seconds since the GPS measured the current position, including the time it took to reach us. */
    float fixAgeS() { return Math.min(1.5f, Math.max(0f, (android.os.SystemClock.elapsedRealtime() - fixElapsedMs) / 1000f)); }

    /** Adds driven metres. Saved in steps, not at every GPS fix, to spare the flash memory. */
    private void drove(double metres, long ms, float kmh) {
        if (metres <= 0) return;
        tripMeters += metres;
        driveMs += ms;
        pendingM += metres;
        consumeFuelForDistance((float) metres, kmh);
        if (pendingM >= 25 || System.currentTimeMillis() - flushedMs > 10_000) flush();
    }

    private void flush() {
        flushedMs = System.currentTimeMillis();
        if (pendingM <= 0) return;
        float m = (float) pendingM;
        pendingM = 0;
        for (String key : new String[]{Prefs.DIST_DAY_PREFIX + dayKeyFmt.format(new Date()), Prefs.DIST_TOTAL_M, Prefs.TRIP_A_M, Prefs.TRIP_B_M}) {
            Prefs.setFlt(appCtx, key, Prefs.flt(appCtx, key, 0f) + m);
        }
        android.util.Log.d("Trip", "trip " + Math.round(tripMeters) + " m");
    }

    /** The GPS can stop giving a speed halfway. Drift wanders about; steady steps in one direction at driving pace are a drive. */
    private void speedLost(Location loc, float away, long since, float mean) {
        float course = anchor.bearingTo(loc);
        boolean pace = mean >= 3f && mean <= 60f;
        boolean straight = Math.abs(((course - stepCourse) % 360f + 540f) % 360f - 180f) < 50f;
        if (!pace || steadySteps == 0 || !straight) {
            steadySteps = 0;
            skippedM = 0;
            skippedMs = 0;
        }
        stepCourse = course;
        if (!pace) return;
        if (++steadySteps < 3) {
            skippedM += away;
            skippedMs += since;
            return;
        }
        drove(skippedM, skippedMs, mean * 3.6f);
        skippedM = 0;
        skippedMs = 0;
        steadySteps = 0;
        speedGone = true;
        movedMs = android.os.SystemClock.elapsedRealtime();
        dopplerSeen = false; // from here on measure by position, until a speed comes again
    }

    @Override public void onLocationChanged(Location loc) {
        if (loc == null) return;
        long el = android.os.SystemClock.elapsedRealtime(), at = loc.getElapsedRealtimeNanos() / 1_000_000L;
        if (at > el || el - at > 2000) at = el; // some head units stamp fixes wrongly
        float acc = loc.hasAccuracy() ? loc.getAccuracy() : 10f;
        boolean gps = LocationManager.GPS_PROVIDER.equals(loc.getProvider());
        // Network positions can be hundreds of metres out: only a stand-in while there is no GPS
        if (!gps && ((gpsFixMs > 0 && el - gpsFixMs < 30_000) || (last != null && acc > 500f))) return;
        // A frozen GPS repeats its last fix, speed included, but a moving car never reports the very same spot twice.
        // That is no fix at all: once real ones return, the distance driven meanwhile is added like after a tunnel.
        if (last != null && loc.hasSpeed() && loc.getSpeed() >= 0.6f && last.getLatitude() == loc.getLatitude()
                && last.getLongitude() == loc.getLongitude()) return;
        if (gps) gpsFixMs = el;

        boolean obd = obdFresh(), exact = gps || acc <= 30f;
        long now = System.currentTimeMillis(), dt = lastFixMs > 0 ? at - lastFixMs : 0;
        float v = obd ? obdSpeedMps : loc.hasSpeed() ? loc.getSpeed() : 0f;
        boolean moving = v >= (obd ? 0.3f : 0.6f);
        if (loc.hasSpeed() && v > 0.6f && !obd) {
            dopplerSeen = true;
            steadySteps = 0;
        }
        // Standing again after driving without GPS speed: believe "speed 0" again, so drift cannot count
        if (speedGone && !dopplerSeen && el - movedMs > 12_000) {
            dopplerSeen = true;
            steadySteps = 0;
        }
        float away = anchor == null ? 0f : anchor.distanceTo(loc);
        boolean reanchor = false;
        if (anchor == null || obd) { // with OBD the distance comes from the car itself
            reanchor = true;
        } else if (!exact) {
            moving = false; // too rough to measure anything
        } else if (moving && dt <= 3000) {
            drove((speedMps + v) / 2f * (dt / 1000f), dt, v * 3.6f); // GPS speed is far steadier than positions
            reanchor = true;
        } else if (away > Math.max(20f, 2.5f * acc)) {
            long since = at - anchorMs;
            float mean = since > 0 ? away / (since / 1000f) : 999f;
            if (dopplerSeen && !moving && dt <= 3000) speedLost(loc, away, since, mean);
            // Out of a tunnel, or a GPS that reports no speed: count the straight distance. Otherwise it is drift.
            boolean byPosition = dt <= 3000 && !moving && !dopplerSeen;
            boolean back = false;
            if (byPosition) { // a car keeps its direction from step to step, drift jumps back and forth
                float course = anchor.bearingTo(loc);
                back = Math.abs(((course - stepCourse) % 360f + 540f) % 360f - 180f) > 80f;
                stepCourse = course;
            }
            if (!back && mean <= 60f && since < 45 * 60_000L && (dt > 3000 || !dopplerSeen)) {
                if (!moving && dt <= 3000) {
                    v = mean;
                    moving = true;
                }
                drove(away, since, mean * 3.6f);
            }
            reanchor = true;
        } else if (moving) {
            reanchor = true;
        } else if (!dopplerSeen && el - movedMs < 4000) { // no-speed GPS, between two countable steps
            v = speedMps;
            moving = v > 0f;
        }
        if (reanchor && exact) {
            anchor = loc;
            anchorMs = at;
            if (moving) movedMs = el;
        }
        if (!moving && pendingM > 0) flush();

        if (last == null || moving || distance(lat, lon, loc) > Math.max(15f, 2f * acc)) {
            lat = loc.getLatitude();
            lon = loc.getLongitude();
        }
        // Direction only while moving: a standing car has none, and the map must not turn by itself.
        // Some GPS chips report exactly 0 when they do not know it: work it out from the movement instead.
        if (moving && v > 1f) {
            if (loc.hasBearing() && loc.getBearing() != 0f) {
                bearingDeg = facing(loc.getBearing());
                turnFrom = loc;
            } else if (turnFrom == null || turnFrom.distanceTo(loc) > 200f) {
                turnFrom = loc;
            } else if (turnFrom.distanceTo(loc) > 7f) {
                bearingDeg = facing((turnFrom.bearingTo(loc) + 360f) % 360f);
                turnFrom = loc;
            }
        }
        last = loc;
        lastFixMs = at;
        fixElapsedMs = at;
        if (obd) return;
        lastUpdateMs = now;
        speedMps = moving ? Math.min(80f, v) : 0f;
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