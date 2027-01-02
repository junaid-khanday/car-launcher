package com.carlauncher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Driving route for the home map: place search (Nominatim) and routing (OSRM), both free
 * OpenStreetMap services. Start and destination are sent to them only when a route is asked for.
 * All state is touched on the main thread; only downloads and parsing run in the background.
 */
final class RouteClient {
    interface Done { void done(String error); }
    interface Found { void found(List<Place> places, String error); }

    static final class Place {
        final String name;
        final double lat, lon;
        Place(String name, double lat, double lon) { this.name = name; this.lat = lat; this.lon = lon; }
    }

    static final class Step {
        String type, modifier, road;
        int exit;
        double at; // metres from the start of the route
    }

    static final class Route {
        double[] lats, lons, cum;
        double seconds;
        Place dest;
        final List<Step> steps = new ArrayList<>();
        double length() { return cum[cum.length - 1]; }
    }

    private static final String TAG = "Route";
    private static final String PREF_DEST = "route_dest";
    private static final long RESUME_MS = 6L * 3600 * 1000;
    private static final String[] ROUTERS = {
            "https://router.project-osrm.org/route/v1/driving/",
            "https://routing.openstreetmap.de/routed-car/route/v1/driving/"
    };
    private static final Pattern COORDS = Pattern.compile("^(-?\\d{1,2}(?:\\.\\d+)?)\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)$");
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static Route route;
    private static int index;            // route segment the car is on
    private static double travelled;     // metres along the route
    private static long shownAtMs, fixAtMs;  // when the screen last moved the car; when GPS measured travelled
    private static float fixSpeedMs;
    private static double shownM;        // smooth position along the route that the screen shows
    private static int shownIndex;
    private static double offBy;         // metres from the route line
    private static long offSinceMs, lastRerouteMs, againstSinceMs;
    private static boolean wrongWay;     // driving along the route but away from the destination
    private static final Step U_TURN = new Step();
    static { U_TURN.type = "turn"; U_TURN.modifier = "uturn"; U_TURN.road = "You are driving away from the route"; }
    private static int request;          // newer requests and End make older answers void
    private static boolean loading, resumed;
    private static double lastLat, lastLon;
    private static final List<String> cues = new ArrayList<>(); // voice clips waiting to be spoken
    private static boolean arrived;
    private static Step cueStep;
    private static int cueMask;
    private static long uturnCueMs;

    private RouteClient() {}

    static Route route() { return route; }
    static boolean active() { return route != null; }
    static boolean loading() { return loading; }
    /** Route segment under the car as drawn, so the blue line starts exactly at the marker. */
    static boolean wrongWay() { return route != null && wrongWay; }
    static boolean onRoute() { return route != null && !wrongWay && offBy <= 35; }
    static int index() { return shownIndex; }
    /** Where the car is now. The same position the map and road view draw, so card, voice and picture agree. */
    private static double carM() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - shownAtMs < 400) return shownM;
        return Math.min(route.length(), travelled + fixSpeedMs * Math.min(1.5, Math.max(0, now - fixAtMs) / 1000.0));
    }

    static double remainingM() { return route == null ? 0 : Math.max(0, route.length() - carM()); }
    static double remainingS() { return route == null ? 0 : route.seconds * remainingM() / Math.max(1, route.length()); }

    static void end(Context c) {
        request++;
        wrongWay = false;
        againstSinceMs = 0;
        route = null;
        loading = false;
        Prefs.setStr(c, PREF_DEST, "");
    }

    /** Coordinates typed as "lat,lon" or stored as geo:lat,lon; null when the text is an address. */
    static Place coords(String text, String name) {
        String s = text.trim();
        if (s.startsWith("geo:")) {
            int q = s.indexOf('?');
            s = q >= 0 ? s.substring(4, q) : s.substring(4);
        }
        Matcher m = COORDS.matcher(s);
        if (!m.matches()) return null;
        double lat = Double.parseDouble(m.group(1)), lon = Double.parseDouble(m.group(2));
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return null;
        return new Place(name, lat, lon);
    }

    /** Finds places by name or address, nearest area first. */
    static void search(String text, final double nearLat, final double nearLon, final Found cb) {
        String t = text.trim();
        if (t.startsWith("geo:")) {
            int q = t.indexOf("q=");
            t = q >= 0 ? android.net.Uri.decode(t.substring(q + 2)) : t.substring(4);
        }
        final String query = t;
        new Thread(() -> {
            final List<Place> out = new ArrayList<>();
            String err = null;
            try {
                String url = "https://nominatim.openstreetmap.org/search?format=json&limit=6&accept-language=en&q=" + URLEncoder.encode(query, "UTF-8")
                        + String.format(Locale.US, "&viewbox=%.2f,%.2f,%.2f,%.2f", nearLon - 0.7, nearLat + 0.7, nearLon + 0.7, nearLat - 0.7);
                JSONArray a = new JSONArray(get(url));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    out.add(new Place(o.optString("display_name", query), o.getDouble("lat"), o.getDouble("lon")));
                }
                if (out.isEmpty()) err = "No place found for \"" + query + "\"";
            } catch (Throwable e) {
                Log.w(TAG, "Search failed: " + e.getClass().getSimpleName());
                err = "Place search needs internet";
            }
            final String error = err;
            UI.post(() -> cb.found(out, error));
        }, "place-search").start();
    }

    static void start(Context c, double lat, double lon, Place dest, Done cb) {
        start(c, lat, lon, -1f, dest, cb);
    }

    /** headingDeg >= 0 asks for a route that carries on the way the car is facing. */
    private static void start(final Context c, final double lat, final double lon, final float headingDeg, final Place dest, final Done cb) {
        final int mine = ++request;
        lastLat = lat;
        lastLon = lon;
        final boolean again = route != null && route.dest == dest;
        loading = true;
        new Thread(() -> {
            Route r = null;
            boolean none = false;
            String ask = String.format(Locale.US, "%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true", lon, lat, dest.lon, dest.lat);
            List<String> urls = new ArrayList<>();
            if (headingDeg >= 0) urls.add(ROUTERS[0] + ask + "&bearings=" + (Math.round(headingDeg) % 360) + ",70;");
            for (String base : ROUTERS) urls.add(base + ask);
            for (String url : urls) {
                try {
                    r = parse(get(url), dest);
                    none = false;
                    break;
                } catch (Throwable e) {
                    none |= e instanceof java.io.FileNotFoundException || e instanceof org.json.JSONException;
                    Log.w(TAG, "Router failed: " + e.getClass().getSimpleName());
                }
            }
            final Route got = r;
            final String err = r != null ? null : none ? "No road route found to this place" : "Route needs internet";
            UI.post(() -> {
                if (mine != request) return;
                loading = false;
                if (got != null) {
                    route = got;
                    // The car kept moving while the route was downloading: place it where it is now
                    index = shownIndex = 0;
                    travelled = 0;
                    offBy = Double.MAX_VALUE;
                    match(lastLat, lastLon, 0, got.lats.length - 2);
                    shownM = -1e6;
                    shownAtMs = 0;
                    offSinceMs = 0;
                    cueStep = null;
                    if (!again) cue("start");
                    Prefs.setStr(c, PREF_DEST, String.format(Locale.US, "%.6f,%.6f|%d|%s",
                            dest.lat, dest.lon, System.currentTimeMillis(), dest.name));
                    Log.i(TAG, "Route ready: " + got.lats.length + " points, " + got.steps.size() + " steps");
                }
                cb.done(err);
            });
        }, "route").start();
    }

    /** Follows the car along the route; cheap enough to call on every map frame. */
    static void update(Context c, double lat, double lon, float speedKmh, float bearingDeg, float fixAgeS, Done onChange) {
        fixSpeedMs = speedKmh / 3.6f;
        fixAtMs = android.os.SystemClock.elapsedRealtime() - Math.round(fixAgeS * 1000);
        lastLat = lat;
        lastLon = lon;
        if (route == null) {
            if (!resumed && !loading) { // the head unit restarted in the middle of a drive
                resumed = true;
                String[] p = Prefs.str(c, PREF_DEST, "").split("\\|", 3);
                if (p.length == 3) {
                    Place d = coords(p[0], p[2]);
                    long at = 0;
                    try { at = Long.parseLong(p[1]); } catch (NumberFormatException ignored) {}
                    if (d != null && Math.abs(System.currentTimeMillis() - at) < RESUME_MS) start(c, lat, lon, d, onChange);
                }
            }
            return;
        }
        resumed = true;
        int to = index;
        while (to < route.lats.length - 2 && route.cum[to] < travelled + 1200) to++;
        offBy = Double.MAX_VALUE;
        match(lat, lon, Math.max(0, index - 3), to);
        if (offBy > 50) match(lat, lon, 0, route.lats.length - 2);
        if (remainingM() < 30 && offBy < 60) {
            end(c);
            arrived = true;
            cue("arrived");
            return;
        }
        long now = System.currentTimeMillis();
        if (speedKmh > 8 && bearingDeg >= 0 && offBy < 60) {
            double[] a = new double[2], b = new double[2];
            at(travelled - 6, a);
            at(Math.max(travelled + 10, 12), b);
            double way = Math.toDegrees(Math.atan2((b[1] - a[1]) * Math.cos(Math.toRadians(lat)), b[0] - a[0]));
            boolean against = Math.abs(((way - bearingDeg + 900) % 360) - 180) > 115;
            if (!against) { againstSinceMs = 0; wrongWay = false; }
            else if (againstSinceMs == 0) againstSinceMs = now;
            else if (now - againstSinceMs > 1500) wrongWay = true;
        } else if (speedKmh > 8) {
            againstSinceMs = 0;
            wrongWay = false;
        }
        if ((offBy < 50 && !wrongWay) || speedKmh < 5) {
            offSinceMs = 0;
        } else if (offSinceMs == 0) {
            offSinceMs = now;
        } else if (now - offSinceMs > 5000 && now - lastRerouteMs > 15000 && !loading) {
            lastRerouteMs = now;
            if (!wrongWay) cue("reroute");
            start(c, lat, lon, bearingDeg, route.dest, onChange);
        }
    }

    /** True once after the destination was reached. */
    static boolean takeArrived() {
        boolean a = arrived;
        arrived = false;
        return a;
    }

    private static void cue(String... clips) {
        for (String s : clips) if (s != null) cues.add("n_" + s + ".wav");
    }

    /** Voice clips due now: early calls matched to the spoken distance, then the turn itself, finished just before the corner. */
    static List<String> takeCues(Context c, float speedKmh) {
        long now = System.currentTimeMillis();
        if (wrongWay() && now - uturnCueMs > 20000) {
            uturnCueMs = now;
            cue("uturn");
        } else if (onRoute() && speedKmh > 3) {
            Step s = nextStep();
            if (s != cueStep) {
                cueStep = s;
                cueMask = 0;
            }
            if (s != null) {
                double d = toStepM(s), v = speedKmh / 3.6;
                boolean round = s.type.startsWith("roundabout") || "rotary".equals(s.type);
                double near = Math.max(25, 6 + v * (round ? 3.4 : s.modifier.contains(" ") ? 2.4 : 2.0)); // clip length plus about a second
                boolean metric = "kmh".equals(Prefs.str(c, Prefs.UNITS, "kmh")), end = "arrive".equals(s.type);
                int stage = d <= near ? 8 : d > near + v * 4 && d <= 200 + v * 0.7 && d >= 165 ? 4
                        : d <= 500 + v && d >= 470 && speedKmh > 35 && metric ? 2
                        : d <= (metric ? 1000 : 805) + v && d >= (metric ? 900 : 720) && speedKmh > 50 ? 1 : 0;
                if (stage > 0 && (cueMask & stage) == 0) {
                    cueMask |= stage | (stage == 8 ? 7 : 0);
                    Log.i(TAG, "Say stage " + stage + " " + s.type + " " + s.modifier + " at " + Math.round(d) + " m, " + Math.round(speedKmh) + " km/h");
                    String lead = stage == 1 ? (metric ? "in_1000" : "in_half") : stage == 2 ? "in_500"
                            : stage == 4 ? (metric ? "in_200" : "in_600") : null;
                    if (end) {
                        if (lead != null) cue(lead, "arrive"); // the last metres are covered by "arrived"
                    } else if (round) {
                        cue(lead, "round", s.exit >= 1 && s.exit <= 5 ? "exit_" + s.exit : null);
                    } else {
                        cue(lead, turnClip(s));
                    }
                }
            }
        }
        List<String> out = new ArrayList<>(cues);
        cues.clear();
        return out;
    }

    private static String turnClip(Step s) {
        String m = s.modifier;
        if ("uturn".equals(m)) return "uturn";
        String side = m.contains("left") ? "left" : m.contains("right") ? "right" : null;
        if (side == null) return "straight";
        if ("fork".equals(s.type) || "merge".equals(s.type) || s.type.endsWith("ramp")) return "keep_" + side;
        return m.startsWith("slight") ? "slight_" + side : m.startsWith("sharp") ? "sharp_" + side : side;
    }

    /**
     * Glides the drawn car along the route at its real speed between GPS fixes (about one a second).
     * Fills out with lat, lon and heading. Returns false when the car is not on the route.
     */
    static boolean follow(float speedMs, float fixAge, float dt, double[] out) {
        if (route == null) return false;
        if (!onRoute()) {
            shownM = travelled;
            shownIndex = index;
            return false;
        }
        double target = Math.min(route.length(), travelled + speedMs * fixAge), err = target - shownM;
        if (Math.abs(err) > 80 || dt >= 1f) shownM = target;
        else shownM = Math.min(route.length(), shownM + Math.max(0, speedMs * dt + err * Math.min(1f, dt * 1.5f))); // never backwards
        shownAtMs = android.os.SystemClock.elapsedRealtime();
        while (shownIndex > 0 && route.cum[shownIndex] > shownM) shownIndex--;
        while (shownIndex < route.lats.length - 2 && route.cum[shownIndex + 1] <= shownM) shownIndex++;
        double[] a = new double[2], b = new double[2];
        at(shownM - 4, a);
        at(shownM + 8, b);
        double k = Math.max(0.2, Math.cos(Math.toRadians(a[0])));
        out[2] = (Math.toDegrees(Math.atan2((b[1] - a[1]) * k, b[0] - a[0])) + 360) % 360;
        at(shownM, a);
        out[0] = a[0];
        out[1] = a[1];
        return true;
    }

    private static void at(double m, double[] out) {
        int i = shownIndex;
        while (i > 0 && route.cum[i] > m) i--;
        while (i < route.lats.length - 2 && route.cum[i + 1] < m) i++;
        double t = Math.max(0, Math.min(1, (m - route.cum[i]) / Math.max(0.01, route.cum[i + 1] - route.cum[i])));
        out[0] = route.lats[i] + t * (route.lats[i + 1] - route.lats[i]);
        out[1] = route.lons[i] + t * (route.lons[i + 1] - route.lons[i]);
    }

    private static void match(double lat, double lon, int from, int to) {
        double k = 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(lat)));
        for (int i = from; i <= to; i++) {
            double ax = (route.lons[i] - lon) * k, ay = (route.lats[i] - lat) * 111000.0;
            double dx = (route.lons[i + 1] - route.lons[i]) * k, dy = (route.lats[i + 1] - route.lats[i]) * 111000.0;
            double len2 = dx * dx + dy * dy;
            double t = len2 < 0.01 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
            double d = Math.hypot(ax + t * dx, ay + t * dy);
            if (d < offBy) {
                offBy = d;
                index = i;
                travelled = route.cum[i] + t * (route.cum[i + 1] - route.cum[i]);
            }
        }
    }

    /** The route just ahead of the car, for the driving view. Returns 0 when the car is not following it. */
    static int ahead(double lat, double lon, float headingDeg, double metres, double[] lats, double[] lons) {
        if (!onRoute()) return 0;
        double k = 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(lat)));
        lats[0] = lat;
        lons[0] = lon;
        int n = 1;
        double total = 0;
        for (int i = shownIndex + 1; i < route.lats.length && n < lats.length && total < metres; i++) {
            double e = (route.lons[i] - lons[n - 1]) * k, no = (route.lats[i] - lats[n - 1]) * 111000.0, len = Math.hypot(e, no);
            if (len < 2) continue;
            if (n == 1 && e * Math.sin(Math.toRadians(headingDeg)) + no * Math.cos(Math.toRadians(headingDeg)) < 0) return 0;
            lats[n] = route.lats[i];
            lons[n++] = route.lons[i];
            total += len;
        }
        return n;
    }

    static Step nextStep() {
        if (route == null) return null;
        if (wrongWay) return U_TURN;
        for (Step s : route.steps) if (s.at > carM() + 3) return s;
        return route.steps.isEmpty() ? null : route.steps.get(route.steps.size() - 1);
    }

    static double toStepM(Step s) { return Math.max(0, s.at - carM()); }

    static String instruction(Step s) {
        String m = s.modifier;
        if ("arrive".equals(s.type)) return "Arrive";
        if (s.type.startsWith("roundabout") || "rotary".equals(s.type)) {
            return s.exit > 0 ? "Roundabout, exit " + s.exit : "Enter roundabout";
        }
        if ("uturn".equals(m)) return "Make a U-turn";
        if ("fork".equals(s.type) || "merge".equals(s.type) || s.type.endsWith("ramp")) {
            return m.contains("left") ? "Keep left" : m.contains("right") ? "Keep right" : "Go straight";
        }
        if (m.startsWith("slight") || m.startsWith("sharp")) return Character.toUpperCase(m.charAt(0)) + m.substring(1);
        return "left".equals(m) || "right".equals(m) ? "Turn " + m : "Go straight";
    }

    static String distance(Context c, double m) {
        if (!"kmh".equals(Prefs.str(c, Prefs.UNITS, "kmh"))) {
            double mi = m / 1609.344;
            return mi < 0.1 ? Math.round(m * 3.28084 / 50) * 50 + " ft" : String.format(Locale.US, "%.1f mi", mi);
        }
        return m < 950 ? Math.round(m / 10) * 10 + " m" : String.format(Locale.US, m < 99500 ? "%.1f km" : "%.0f km", m / 1000);
    }

    private static Route parse(String json, Place dest) throws Exception {
        JSONObject o = new JSONObject(json).getJSONArray("routes").getJSONObject(0);
        JSONArray g = o.getJSONObject("geometry").getJSONArray("coordinates");
        int n = g.length();
        if (n < 2) throw new org.json.JSONException("empty route");
        Route r = new Route();
        r.dest = dest;
        r.seconds = o.getDouble("duration");
        r.lats = new double[n];
        r.lons = new double[n];
        r.cum = new double[n];
        for (int i = 0; i < n; i++) {
            JSONArray p = g.getJSONArray(i);
            r.lons[i] = p.getDouble(0);
            r.lats[i] = p.getDouble(1);
            if (i > 0) {
                r.cum[i] = r.cum[i - 1] + Math.hypot((r.lats[i] - r.lats[i - 1]) * 111000.0,
                        (r.lons[i] - r.lons[i - 1]) * 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(r.lats[i]))));
            }
        }
        // Steps are measured by the server; stretch them onto our own metre scale
        double scale = r.length() / Math.max(1, o.getDouble("distance")), at = 0;
        JSONArray st = o.getJSONArray("legs").getJSONObject(0).getJSONArray("steps");
        for (int i = 0; i < st.length(); i++) {
            JSONObject s = st.getJSONObject(i), m = s.getJSONObject("maneuver");
            Step x = new Step();
            x.type = m.optString("type", "");
            x.modifier = m.optString("modifier", "straight");
            x.exit = m.optInt("exit", 0);
            x.road = s.optString("name", "");
            x.at = at * scale;
            at += s.getDouble("distance");
            // A road that only changes its name needs no instruction
            boolean silent = "depart".equals(x.type) || (x.type.startsWith("exit "))
                    || (("new name".equals(x.type) || "continue".equals(x.type)) && x.modifier.contains("straight"));
            if (!silent) r.steps.add(x);
        }
        return r;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "CarLauncher/1.0");
        try (InputStream in = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
