package com.carlauncher;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Live OpenStreetMap geometry (roads, water, parks) for the driving pane and the map pane.
 * Uses public Overpass mirrors, zero external libs.
 */
final class RoadMapClient {
    static final class RoadSeg {
        final double[] lats;
        final double[] lons;
        final String kind;
        final String name;
        final int oneWay; // 1 = only in drawing order, -1 = only against it, 0 = both ways
        final int rank; // 3 = highway/primary, 2 = secondary/tertiary, 1 = residential/local

        RoadSeg(double[] lats, double[] lons, String kind, String name, int oneWay) {
            this.oneWay = oneWay;
            this.lats = lats;
            this.lons = lons;
            this.kind = kind == null ? "" : kind;
            this.name = name == null ? "" : name;
            if ("motorway".equals(this.kind) || "trunk".equals(this.kind) || "primary".equals(this.kind)
                    || "motorway_link".equals(this.kind) || "trunk_link".equals(this.kind) || "primary_link".equals(this.kind)) {
                this.rank = 3;
            } else if ("secondary".equals(this.kind) || "tertiary".equals(this.kind)
                    || "secondary_link".equals(this.kind) || "tertiary_link".equals(this.kind)) {
                this.rank = 2;
            } else {
                this.rank = 1;
            }
        }
    }

    /** Water / green background shape for the map pane. */
    static final class Area {
        static final int WATER = 0, STREAM = 1, GREEN = 2;
        final double[] lats;
        final double[] lons;
        final int type;
        Area(double[] lats, double[] lons, int type) { this.lats = lats; this.lons = lons; this.type = type; }
    }

    /** One immutable download: roads and areas always belong together. */
    static final class MapData {
        final List<RoadSeg> roads = new ArrayList<>();
        final List<Area> areas = new ArrayList<>();
    }

    /** Car position matched to the centre of the nearest road. */
    static final class Snap {
        RoadSeg road;
        int index;        // segment of the road the car is on
        boolean forward;  // car travels in the direction the road was drawn
        double lat, lon;
        float headingDeg;
    }

    private static final String TAG = "RoadMap";
    private static final int RADIUS_M = 1000;
    private static final double REFETCH_M = 600.0;
    private static final String CACHE_FILE = "osm_roads_v2.json";
    private static final String[] ENDPOINTS = {
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter?data=",
            "https://overpass.kumi.systems/api/interpreter?data=",
            "https://overpass-api.de/api/interpreter?data="
    };

    private static volatile MapData data = new MapData();
    private static volatile boolean diskLoaded = false;
    private static volatile boolean fetching = false;
    private static volatile long lastAttemptMs = 0L;
    private static volatile boolean loaded = false; // a live download succeeded around (okLat, okLon)
    private static volatile double okLat = 0.0, okLon = 0.0;
    private static volatile float autoRoadHeadingDeg = 0f;

    private RoadMapClient() {}

    static MapData data() { return data; }
    static List<RoadSeg> roads() { return data.roads; }
    static float fallbackHeadingDeg() { return autoRoadHeadingDeg; }

    /**
     * Downloads the map around the car. Only refetches after the car has left the covered
     * area, and centres the download ahead of a moving car, so mobile data use stays low.
     */
    static void maybeRefresh(final Context c, final double lat, final double lon,
                             float bearingDeg, float speedKmh, final Runnable onReady) {
        if (c == null) return;
        if (lat == 0.0 && lon == 0.0) return;
        final Context app = c.getApplicationContext();
        if (!diskLoaded) {
            diskLoaded = true;
            loadDiskCache(app, lat, lon, onReady);
        }
        if (fetching || !Prefs.internetAvailable(app)) return;
        long now = System.currentTimeMillis();
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
        if (loaded && Math.hypot((lat - okLat) * 111000.0, (lon - okLon) * 111000.0 * cosLat) < REFETCH_M) return;
        if (now - lastAttemptMs < 15_000L) return;

        double ahead = speedKmh > 15f && bearingDeg >= 0f ? 350.0 : 0.0;
        double b = Math.toRadians(bearingDeg);
        final double qLat = lat + ahead * Math.cos(b) / 111000.0;
        final double qLon = lon + ahead * Math.sin(b) / (111000.0 * cosLat);
        fetching = true;
        lastAttemptMs = now;

        new Thread(() -> {
            try {
                String at = String.format(java.util.Locale.US, "(around:%d,%.6f,%.6f)", RADIUS_M, qLat, qLon);
                String q = "[out:json][timeout:10];("
                        + "way" + at + "[highway][highway!~\"^(footway|path|steps|cycleway|pedestrian|corridor|proposed|construction)$\"];"
                        + "way" + at + "[natural=water];"
                        + "way" + at + "[waterway~\"^(river|canal|stream)$\"];"
                        + "way" + at + "[leisure=park];"
                        + "way" + at + "[landuse~\"^(forest|grass|orchard)$\"];"
                        + ");out tags geom qt 1500;";
                String enc = URLEncoder.encode(q, "UTF-8");
                for (String ep : ENDPOINTS) {
                    try {
                        String body = httpGet(ep + enc);
                        MapData out = parse(body);
                        // An overloaded mirror answers 200 with an empty list plus a "remark"
                        if (out.roads.isEmpty() && body.contains("\"remark\"")) continue;
                        data = out;
                        okLat = qLat;
                        okLon = qLon;
                        loaded = true;
                        saveDiskCache(app, body);
                        updateNearestRoadAndHeading(app, out.roads, lat, lon);
                        Log.i(TAG, "Loaded " + out.roads.size() + " roads, " + out.areas.size() + " areas");
                        if (onReady != null) onReady.run();
                        return;
                    } catch (Throwable e) {
                        Log.w(TAG, "Mirror failed: " + Uri.parse(ep).getHost() + " " + e.getClass().getSimpleName());
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "Road fetch error", e);
            } finally {
                fetching = false;
            }
        }, "road-geom").start();
    }

    private static int oneWay(String hw, JSONObject tags) {
        String v = tags.optString("oneway", "");
        if ("-1".equals(v) || "reverse".equals(v)) return -1;
        if ("yes".equals(v) || "1".equals(v) || "true".equals(v)) return 1;
        if ("no".equals(v)) return 0;
        return hw.startsWith("motorway") || "roundabout".equals(tags.optString("junction", "")) ? 1 : 0;
    }

    private static MapData parse(String json) throws Exception {
        JSONArray els = new JSONObject(json).getJSONArray("elements");
        MapData out = new MapData();
        for (int i = 0; i < els.length(); i++) {
            JSONObject el = els.optJSONObject(i);
            if (el == null) continue;
            JSONArray geom = el.optJSONArray("geometry");
            JSONObject tags = el.optJSONObject("tags");
            if (geom == null || geom.length() < 2 || tags == null) continue;
            int n = geom.length();
            double[] lats = new double[n];
            double[] lons = new double[n];
            for (int k = 0; k < n; k++) {
                JSONObject pt = geom.getJSONObject(k);
                lats[k] = pt.getDouble("lat");
                lons[k] = pt.getDouble("lon");
            }
            String hw = tags.optString("highway", "");
            if (!hw.isEmpty()) {
                String name = tags.optString("name", "").trim();
                if (name.isEmpty()) name = tags.optString("ref", "").trim();
                out.roads.add(new RoadSeg(lats, lons, hw, name, oneWay(hw, tags)));
            } else if (tags.has("waterway")) {
                out.areas.add(new Area(lats, lons, Area.STREAM));
            } else {
                out.areas.add(new Area(lats, lons, "water".equals(tags.optString("natural")) ? Area.WATER : Area.GREEN));
            }
        }
        return out;
    }

    /**
     * Matches the car to the nearest road within 30 m, preferring roads that run the way the
     * car points. Returns null when it is off-road. headingDeg < 0 means unknown.
     */
    static Snap snap(List<RoadSeg> segs, double lat, double lon, float headingDeg, RoadSeg current) {
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
        double best = 30.0;
        Snap out = null;
        for (RoadSeg seg : segs) {
            for (int i = 0; i < seg.lats.length - 1; i++) {
                double ax = (seg.lons[i] - lon) * 111000.0 * cosLat;
                double ay = (seg.lats[i] - lat) * 111000.0;
                double bx = (seg.lons[i + 1] - lon) * 111000.0 * cosLat;
                double by = (seg.lats[i + 1] - lat) * 111000.0;
                double dx = bx - ax, dy = by - ay;
                double len2 = dx * dx + dy * dy;
                if (len2 < 0.01) continue;
                double t = Math.max(0.0, Math.min(1.0, -(ax * dx + ay * dy) / len2));
                double px = ax + t * dx, py = ay + t * dy;
                double score = Math.hypot(px, py);
                // Stay on the road we are on unless another one is clearly closer
                if (current != null && (seg == current || (!seg.name.isEmpty() && seg.name.equals(current.name)))) score = Math.max(0, score - 7);
                if (score >= best) continue;
                double ang = Math.toDegrees(Math.atan2(dx, dy));
                boolean forward = true;
                if (headingDeg >= 0f) {
                    double diff = Math.abs(((ang - headingDeg + 540.0) % 360.0) - 180.0);
                    if (diff > 90.0) { forward = false; ang += 180.0; diff = 180.0 - diff; }
                    if (seg.oneWay != 0 && forward != (seg.oneWay > 0)) score += 12; // the other carriageway
                    score += diff * 0.25; // a crossing road must be much closer to win
                    if (score >= best) continue;
                }
                best = score;
                if (out == null) out = new Snap();
                out.road = seg;
                out.index = i;
                out.forward = forward;
                out.lat = lat + py / 111000.0;
                out.lon = lon + px / (111000.0 * cosLat);
                out.headingDeg = (float) ((ang + 360.0) % 360.0);
            }
        }
        return out;
    }

    /**
     * Fills lats/lons with the way ahead of the car: along its road, then on through the
     * straightest connected road at each junction. Returns the number of points.
     */
    static int wayAhead(List<RoadSeg> segs, Snap s, double metres, double[] lats, double[] lons) {
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(s.lat)));
        lats[0] = s.lat;
        lons[0] = s.lon;
        int n = 1;
        RoadSeg road = s.road;
        boolean fwd = s.forward;
        int i = fwd ? s.index + 1 : s.index;
        double total = 0.0, dirE = Math.sin(Math.toRadians(s.headingDeg)), dirN = Math.cos(Math.toRadians(s.headingDeg));
        while (n < lats.length && total < metres) {
            if (i >= 0 && i < road.lats.length) {
                double e = (road.lons[i] - lons[n - 1]) * 111000.0 * cosLat, no = (road.lats[i] - lats[n - 1]) * 111000.0;
                double len = Math.hypot(e, no);
                if (len > 0.5) {
                    dirE = e / len;
                    dirN = no / len;
                    total += len;
                    lats[n] = road.lats[i];
                    lons[n++] = road.lons[i];
                }
                i += fwd ? 1 : -1;
                continue;
            }
            // End of this road: junction nodes share exact coordinates in OSM
            int end = fwd ? road.lats.length - 1 : 0;
            RoadSeg next = null;
            int nextI = 0;
            boolean nextFwd = true;
            double best = 0.6; // at most about a 50 degree turn
            for (RoadSeg r : segs) {
                if (r == road) continue;
                for (int k = 0; k < r.lats.length; k++) {
                    if (Math.abs(r.lats[k] - road.lats[end]) > 2e-7 || Math.abs(r.lons[k] - road.lons[end]) > 2e-7) continue;
                    for (int d = -1; d <= 1; d += 2) {
                        int j = k + d;
                        if (j < 0 || j >= r.lats.length) continue;
                        double e = (r.lons[j] - r.lons[k]) * 111000.0 * cosLat, no = (r.lats[j] - r.lats[k]) * 111000.0;
                        double len = Math.hypot(e, no);
                        double cos = len < 0.1 ? 0.0 : (e * dirE + no * dirN) / len;
                        if (cos > best) { best = cos; next = r; nextI = j; nextFwd = d > 0; }
                    }
                }
            }
            if (next == null) break;
            road = next;
            i = nextI;
            fwd = nextFwd;
        }
        return n;
    }

    private static void saveDiskCache(Context app, String json) {
        try (FileOutputStream fos = new FileOutputStream(new File(app.getCacheDir(), CACHE_FILE))) {
            fos.write(json.getBytes("UTF-8"));
        } catch (Throwable ignored) {}
    }

    private static void loadDiskCache(Context app, double lat, double lon, Runnable onReady) {
        File f = new File(app.getCacheDir(), CACHE_FILE);
        if (!f.exists() || f.length() < 32) return;
        new Thread(() -> {
            try (FileInputStream fis = new FileInputStream(f);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                MapData out = parse(bos.toString("UTF-8"));
                if (!out.roads.isEmpty() && data.roads.isEmpty()) {
                    data = out;
                    updateNearestRoadAndHeading(app, out.roads, lat, lon);
                    if (onReady != null) onReady.run();
                }
            } catch (Throwable ignored) {}
        }, "road-cache").start();
    }

    /** Finds the nearest road segment to align the view while parked and fill missing ROAD_NAME. */
    private static void updateNearestRoadAndHeading(Context c, List<RoadSeg> segs, double lat, double lon) {
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
        double bestDist = Double.MAX_VALUE;
        String bestName = "";
        float bestHeading = autoRoadHeadingDeg;

        for (RoadSeg seg : segs) {
            for (int i = 0; i < seg.lats.length - 1; i++) {
                double ax = (seg.lons[i] - lon) * 111000.0 * cosLat;
                double ay = (seg.lats[i] - lat) * 111000.0;
                double bx = (seg.lons[i + 1] - lon) * 111000.0 * cosLat;
                double by = (seg.lats[i + 1] - lat) * 111000.0;
                double dx = bx - ax, dy = by - ay;
                double len2 = dx * dx + dy * dy;
                double t = len2 > 0.01 ? Math.max(0.0, Math.min(1.0, -(ax * dx + ay * dy) / len2)) : 0.0;
                double px = ax + t * dx, py = ay + t * dy;
                double dist = Math.hypot(px, py);
                if (dist < bestDist) {
                    bestDist = dist;
                    if (!seg.name.isEmpty()) bestName = seg.name;
                    if (len2 > 1.0) {
                        double ang = Math.toDegrees(Math.atan2(dx, dy));
                        if (ang < 0) ang += 360.0;
                        bestHeading = (float) ang;
                    }
                }
            }
        }
        autoRoadHeadingDeg = bestHeading;
        if (!bestName.isEmpty() && Prefs.str(c, Prefs.ROAD_NAME, "").trim().isEmpty()) {
            Prefs.setStr(c, Prefs.ROAD_NAME, bestName.length() > 36 ? bestName.substring(0, 36).trim() : bestName);
        }
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "CarLauncher/1.0");
        try (InputStream in = conn.getInputStream();
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
