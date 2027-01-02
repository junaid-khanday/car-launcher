package com.carlauncher;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Live traffic speed on the road the car is on, for both directions, from TomTom Flow Segment Data with the user's own
 * key. TomTom answers for the side of the road nearest to the asked point, so each direction is asked beside the road
 * and then checked against the direction of the line it returns. Usually two small requests every two minutes, only
 * while driving. Without fresh, trustworthy data a lane's level is NONE and nothing is drawn: traffic is never made up.
 */
final class TrafficClient {
    static final int NONE = -1, CLEAR = 0, LIGHT = 1, HEAVY = 2, JAM = 3;
    private static final String TAG = "Traffic";
    private static final String BASE = "https://api.tomtom.com/traffic/services/4/flowSegmentData/absolute/18/json";
    private static final long EVERY_MS = 120_000, FRESH_MS = 270_000;
    // Metres right of the travel direction to ask at, until the wanted direction answers (traffic keeps left)
    private static final int[] OWN_AT = {-8, -2, -20}, OTHER_AT = {8, 22};

    /** One measured stretch of road in one direction. */
    private static final class Flow {
        double[] lat, lon;
        int level, kmh;
        long atMs;
    }

    private static volatile Flow[] flows = {};
    private static volatile String problem = "";
    private static volatile boolean busy;
    private static volatile int misses;
    private static long askedMs = -EVERY_MS, readMs;
    private static double askedLat, askedLon;
    private static float readHeading;
    private static Flow own, other;

    private TrafficClient() {}

    static boolean on(Context c) { return !Prefs.str(c, Prefs.TRAFFIC_KEY, "").isEmpty(); }

    static void setKey(Context c, String key) {
        Prefs.setStr(c, Prefs.TRAFFIC_KEY, key);
        flows = new Flow[0];
        own = other = null;
        problem = "";
        misses = 0;
        readMs = 0;
        askedMs = -EVERY_MS;
    }

    /** Finds the measured stretches the car is on right now, at most once a second. */
    static void read(double lat, double lon, float heading) {
        long now = SystemClock.elapsedRealtime();
        if (now - readMs < 1000 && turn(heading, readHeading) < 30) return;
        readMs = now;
        readHeading = heading;
        Flow a = null, b = null;
        double[] near = new double[2];
        for (Flow f : flows) {
            if (now - f.atMs > FRESH_MS) continue;
            nearest(f, lat, lon, near);
            double off = turn(near[1], heading);
            if (near[0] <= 30 && off < 50 && (a == null || f.atMs > a.atMs)) a = f;
            if (near[0] <= 45 && off > 130 && (b == null || f.atMs > b.atMs)) b = f;
        }
        own = a;
        other = b;
    }

    static int ownLevel() { return own == null ? NONE : own.level; }
    static int otherLevel() { return other == null ? NONE : other.level; }
    static int otherKmh() { return other == null ? 0 : other.kmh; }

    static String label(int level) {
        return level == JAM ? "Traffic jam" : level == HEAVY ? "Heavy traffic" : level == LIGHT ? "Light traffic" : level == CLEAR ? "Traffic clear" : "";
    }

    static String status(Context c) {
        if (!on(c)) return "Add key";
        if (!problem.isEmpty()) return problem;
        Flow f = own;
        return f != null && SystemClock.elapsedRealtime() - f.atMs < FRESH_MS ? label(f.level) + " · " + f.kmh + " km/h" : "Checks while driving";
    }

    static void maybeRefresh(Context c, final double lat, final double lon, final float heading, final boolean oneWay, float carKmh) {
        if (busy || carKmh < 3f) return;
        long now = SystemClock.elapsedRealtime(), since = now - askedMs;
        // A new road is asked about soon; roads without data are asked less and less often
        if (since < (own == null ? 30_000L << Math.min(2, misses) : EVERY_MS)
                && (since < 30_000 || metres(lat, lon, askedLat, askedLon) < 1000)) return;
        if (!on(c) || !Prefs.internetAvailable(c)) return;
        busy = true;
        askedMs = now;
        askedLat = lat;
        askedLon = lon;
        final String key = Prefs.str(c, Prefs.TRAFFIC_KEY, "");
        new Thread(() -> {
            try {
                Flow mine = find(OWN_AT, lat, lon, heading, heading, 30, key);
                Flow theirs = oneWay ? null : find(OTHER_AT, lat, lon, heading, heading + 180f, 45, key);
                misses = mine == null ? misses + 1 : 0;
                problem = mine == null ? "No data for this road" : "";
                // Keep a few stretches: after a U-turn or back on the last road they still count while fresh
                java.util.ArrayList<Flow> keep = new java.util.ArrayList<>();
                if (mine != null) keep.add(mine);
                if (theirs != null) keep.add(theirs);
                for (Flow f : flows) if (keep.size() < 6 && SystemClock.elapsedRealtime() - f.atMs < FRESH_MS) keep.add(f);
                flows = keep.toArray(new Flow[0]);
                readMs = 0;
                Log.i(TAG, "our way: " + text(mine) + ", other way: " + (oneWay ? "one-way road" : text(theirs)));
            } catch (Refused e) {
                problem = e.getMessage();
                Log.w(TAG, problem);
            } catch (Throwable e) {
                problem = "No connection";
                Log.w(TAG, "Failed: " + e.getClass().getSimpleName()); // never log the address: it holds the key
            } finally {
                busy = false;
            }
        }, "traffic").start();
    }

    private static String text(Flow f) { return f == null ? "no data" : f.kmh + " km/h level " + f.level; }

    private static final class Refused extends Exception {
        Refused(String why) { super(why); }
    }

    /** Asks at a few distances beside the road until the stretch running in the wanted direction answers. */
    private static Flow find(int[] at, double lat, double lon, float heading, float want, double within, String key) throws Exception {
        double h = Math.toRadians(heading), kLon = 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(lat)));
        double[] near = new double[2];
        for (int right : at) {
            Flow f = ask(lat - Math.sin(h) * right / 111000.0, lon + Math.cos(h) * right / kLon, key);
            if (f == null) continue;
            nearest(f, lat, lon, near);
            if (near[0] <= within && turn(near[1], want) < 50) return f.level == NONE ? null : f;
        }
        return null;
    }

    private static Flow ask(double lat, double lon, String key) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + String.format(Locale.US, "?point=%.6f,%.6f&unit=KMPH&key=", lat, lon)
                + java.net.URLEncoder.encode(key, "UTF-8")).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", "CarLauncher/1.0");
        try {
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) throw new Refused("Key not accepted");
            if (code == 429) throw new Refused("Daily limit reached");
            if (code != 200) return null; // no road near this point
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            }
            JSONObject o = new JSONObject(bos.toString("UTF-8")).getJSONObject("flowSegmentData");
            JSONArray a = o.getJSONObject("coordinates").getJSONArray("coordinate");
            double now = o.getDouble("currentSpeed"), free = o.getDouble("freeFlowSpeed");
            Flow f = new Flow();
            f.lat = new double[a.length()];
            f.lon = new double[a.length()];
            for (int i = 0; i < a.length(); i++) {
                f.lat[i] = a.getJSONObject(i).getDouble("latitude");
                f.lon[i] = a.getJSONObject(i).getDouble("longitude");
            }
            f.kmh = (int) Math.round(now);
            f.atMs = SystemClock.elapsedRealtime();
            double r = free < 5 ? 0 : now / free;
            // Low confidence means typical speeds, not what is on the road now
            f.level = free < 5 || o.optDouble("confidence", 0) < 0.6 || o.optBoolean("roadClosure") ? NONE
                    : r >= 0.85 ? CLEAR : r >= 0.6 ? LIGHT : r >= 0.3 ? HEAVY : JAM;
            return f;
        } finally {
            conn.disconnect();
        }
    }

    /** out = metres to the stretch, and its direction there. */
    private static void nearest(Flow f, double lat, double lon, double[] out) {
        double k = 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(lat)));
        out[0] = Double.MAX_VALUE;
        for (int i = 1; i < f.lat.length; i++) {
            double px = (f.lon[i - 1] - lon) * k, py = (f.lat[i - 1] - lat) * 111000.0;
            double dx = (f.lon[i] - f.lon[i - 1]) * k, dy = (f.lat[i] - f.lat[i - 1]) * 111000.0, len2 = dx * dx + dy * dy;
            if (len2 < 0.01) continue;
            double t = Math.max(0, Math.min(1, -(px * dx + py * dy) / len2)), d = Math.hypot(px + t * dx, py + t * dy);
            if (d < out[0]) {
                out[0] = d;
                out[1] = Math.toDegrees(Math.atan2(dx, dy));
            }
        }
    }

    /** Angle between two directions, 0 to 180. */
    private static double turn(double a, double b) { return Math.abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0); }

    private static double metres(double la, double lo, double la2, double lo2) {
        return Math.hypot((la - la2) * 111000.0, (lo - lo2) * 111000.0 * Math.cos(Math.toRadians(la)));
    }
}
