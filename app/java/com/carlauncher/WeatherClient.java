package com.carlauncher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Weather, air quality and driving alerts from Open-Meteo (no API key, no ads, no telemetry).
 * Only instantiated when INTERNET permission is present and weather is enabled in settings.
 */
final class WeatherClient {
    static final int ENV_OPEN = 0, ENV_TREES = 1, ENV_CITY = 2, ENV_HIGHWAY = 3;

    static final class Info {
        String text = "";
        String temp = "";
        String aqi = "";
        String wind = "";
        String alert = "";
        String place = "";
        int code = -1;
        int aqiNum = -1;
        int envType = ENV_OPEN;
        float celsius = Float.NaN;
    }

    interface Callback { void onWeather(Info info); }

    private static final long CACHE_MS = 10L * 60 * 1000;
    private final Context c;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long lastRequest;
    private double lastLat = Double.NaN, lastLon = Double.NaN;

    WeatherClient(Context c, Callback cb) {
        this.c = c.getApplicationContext();
        this.cb = cb;
    }

    Info cached() {
        Info i = new Info();
        i.text = Prefs.str(c, Prefs.WX_TEXT, "");
        i.temp = cachedTemp();
        i.aqi = Prefs.str(c, Prefs.WX_AQI, "");
        i.wind = Prefs.str(c, Prefs.WX_WIND, "");
        String al = Prefs.str(c, Prefs.WX_ALERT, "");
        i.alert = al.toLowerCase(java.util.Locale.US).contains("unhealthy air") ? "" : al;
        String pl = Prefs.str(c, Prefs.WX_PLACE, "");
        i.place = pl.toLowerCase(java.util.Locale.US).contains("unnamed") ? "" : pl;
        i.code = Prefs.integer(c, Prefs.WX_CODE, -1);
        i.aqiNum = Prefs.integer(c, Prefs.WX_AQI_NUM, -1);
        i.envType = Prefs.integer(c, Prefs.WX_ENV, ENV_OPEN);
        float t = Prefs.flt(c, Prefs.WX_TEMP, Float.NaN);
        if (!Float.isNaN(t)) i.celsius = t;
        return i;
    }

    private String cachedTemp() {
        float t = Prefs.flt(c, Prefs.WX_TEMP, Float.NaN);
        return Float.isNaN(t) ? "" : Math.round(t) + "°";
    }

    void refresh(double lat, double lon, boolean force) {
        long now = System.currentTimeMillis();
        boolean moved = !Double.isNaN(lastLat) && !Double.isNaN(lastLon)
                && (Math.abs(lat - lastLat) > 0.0015 || Math.abs(lon - lastLon) > 0.0015); // ~170m
        boolean hasCachedPlace = !Prefs.str(c, Prefs.WX_PLACE, "").isEmpty();
        if (!force && !moved && now - Prefs.lng(c, Prefs.WX_TIME, 0) < CACHE_MS) return;
        if (now - lastRequest < 5 * 60 * 1000 && !force && !moved) return;
        lastRequest = now;
        lastLat = lat;
        lastLon = lon;
        final double la = Math.round(lat * 100000.0) / 100000.0; // ~1 m precise GPS
        final double lo = Math.round(lon * 100000.0) / 100000.0;
        // Refresh place name whenever weather refreshes for a new/forced location.
        final boolean needPlace = force || moved || !hasCachedPlace;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String fx = get("https://api.open-meteo.com/v1/forecast?latitude=" + la
                            + "&longitude=" + lo + "&current=temperature_2m,weather_code,wind_speed_10m&timezone=auto");
                    String aq = get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + la
                            + "&longitude=" + lo + "&current=us_aqi,pm2_5,pm10&timezone=auto");
                    Info i = parse(new JSONObject(fx), new JSONObject(aq));
                    i.envType = fetchEnvType(la, lo, Prefs.integer(c, Prefs.WX_ENV, ENV_OPEN));
                    String place = Prefs.str(c, Prefs.WX_PLACE, "");
                    if (needPlace) {
                        String p = fetchPlaceName(c, la, lo);
                        if (p != null && !p.isEmpty()) place = p;
                    }
                    i.place = place;
                    Prefs.setFlt(c, Prefs.WX_LAT, (float) la);
                    Prefs.setFlt(c, Prefs.WX_LON, (float) lo);
                    Prefs.setStr(c, Prefs.WX_TEXT, i.text);
                    Prefs.setFlt(c, Prefs.WX_TEMP, Float.isNaN(i.celsius) ? 0 : i.celsius);
                    Prefs.setStr(c, Prefs.WX_AQI, i.aqi);
                    Prefs.setStr(c, Prefs.WX_WIND, i.wind);
                    Prefs.setStr(c, Prefs.WX_ALERT, i.alert);
                    Prefs.setStr(c, Prefs.WX_PLACE, i.place);
                    Prefs.setInt(c, Prefs.WX_CODE, i.code);
                    Prefs.setInt(c, Prefs.WX_AQI_NUM, i.aqiNum);
                    Prefs.setInt(c, Prefs.WX_ENV, i.envType);
                    Prefs.setLng(c, Prefs.WX_TIME, System.currentTimeMillis());
                    main.post(new Runnable() {
                        @Override public void run() { if (cb != null) cb.onWeather(i); }
                    });
                } catch (Exception ignored) {
                    // Offline: keep cached value, never block the UI
                }
            }
        }, "wx").start();
    }

    private static String get(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(4000);
        conn.setRequestProperty("User-Agent", "CarLauncher/1.0 (weather location; Android)");
        conn.setRequestProperty("Accept", "application/json");
        try {
            if (conn.getResponseCode() != 200) throw new IllegalStateException("HTTP " + conn.getResponseCode());
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static Info parse(JSONObject fx, JSONObject aq) {
        Info i = new Info();
        JSONObject cur = fx.optJSONObject("current");
        if (cur != null) {
            i.celsius = (float) cur.optDouble("temperature_2m", Double.NaN);
            i.temp = Float.isNaN(i.celsius) ? "" : Math.round(i.celsius) + "°";
            i.code = cur.optInt("weather_code", -1);
            i.text = describe(i.code);
            double wind = cur.optDouble("wind_speed_10m", Double.NaN);
            i.wind = Double.isNaN(wind) ? "" : Math.round(wind) + " km/h";
            i.alert = alert(i.code, i.celsius);
        }
        JSONObject a = aq.optJSONObject("current");
        if (a != null && !a.isNull("us_aqi")) {
            int aqi = (int) Math.round(a.optDouble("us_aqi", -1));
            i.aqiNum = aqi;
            if (aqi >= 0) i.aqi = "AQI " + aqi + " · PM2.5 " + Math.round(a.optDouble("pm2_5", 0));
        }
        return i;
    }

    private static String alert(int code, float temp) {
        if (code >= 95) return "Thunderstorm — take care";
        if (code >= 71 && code <= 77) return "Snow — slow down";
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) {
            return temp <= 2 ? "Ice risk — freezing rain" : "Rain — reduced grip";
        }
        if (code == 45 || code == 48) return "Fog — low visibility";
        return "";
    }

    private static String describe(int code) {
        if (code == 0) return "Clear";
        if (code <= 2) return "Partly cloudy";
        if (code == 3) return "Overcast";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 57) return "Drizzle";
        if (code >= 61 && code <= 67) return "Rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Showers";
        if (code >= 85 && code <= 86) return "Snow showers";
        if (code >= 95) return "Thunderstorm";
        return "Cloudy";
    }

    /** Reverse-geocodes coordinates to a short place name (Android Geocoder first, OSM Nominatim fallback). */
    private static String fetchPlaceName(Context c, double lat, double lon) {
        try {
            if (android.location.Geocoder.isPresent()) {
                android.location.Geocoder g = new android.location.Geocoder(c, java.util.Locale.ENGLISH);
                java.util.List<android.location.Address> list = g.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    android.location.Address a = list.get(0);
                    String road = a.getThoroughfare() == null ? "" : a.getThoroughfare().trim();
                    if (!road.isEmpty() && !road.toLowerCase(java.util.Locale.US).contains("unnamed")
                            && !road.contains("+") && !road.matches("^[0-9\\s-]+$")) {
                        Prefs.setStr(c, Prefs.ROAD_NAME, road.length() > 36 ? road.substring(0, 36).trim() : road);
                    }
                    String[] candidates = {a.getSubLocality(), a.getLocality(), a.getSubAdminArea(), a.getAdminArea()};
                    for (String cand : candidates) {
                        if (cand == null) continue;
                        String s = cand.trim();
                        if (s.isEmpty() || s.equalsIgnoreCase(road) || s.contains("+")
                                || s.matches("^[0-9\\s-]+$")
                                || s.toLowerCase(java.util.Locale.US).contains("unnamed")
                                || s.toLowerCase(java.util.Locale.US).endsWith(" road")
                                || s.toLowerCase(java.util.Locale.US).endsWith(" rd")) continue;
                        if (s.length() > 28) s = s.substring(0, 28).trim();
                        return s;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            String bdc = get("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=" + lat
                    + "&longitude=" + lon + "&localityLanguage=en");
            JSONObject broot = new JSONObject(bdc);
            String bname = firstNonEmpty(broot, "locality", "city", "principalSubdivision");
            if (bname != null && !bname.isEmpty()) {
                bname = bname.trim();
                if (bname.length() > 28) bname = bname.substring(0, 28).trim();
                return bname;
            }
        } catch (Throwable ignored) {}
        try {
            String url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=" + lat
                    + "&lon=" + lon + "&zoom=14&addressdetails=1&accept-language=en";
            String json = get(url);
            JSONObject root = new JSONObject(json);
            JSONObject addr = root.optJSONObject("address");
            if (addr != null) {
                String name = firstNonEmpty(addr,
                        "village", "town", "suburb", "city_district", "hamlet", "neighbourhood", "locality",
                        "city", "municipality", "county", "state_district", "state");
                if (name != null && !name.isEmpty()) {
                    name = name.trim();
                    if (name.length() > 28) name = name.substring(0, 28).trim();
                    return name;
                }
            }
            String dn = root.optString("display_name", "");
            if (!dn.isEmpty()) {
                int comma = dn.indexOf(',');
                String shortName = comma > 0 ? dn.substring(0, comma).trim() : dn.trim();
                if (shortName.length() > 28) shortName = shortName.substring(0, 28).trim();
                return shortName;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            if (o == null) return "";
            String v = o.optString(k, "").trim();
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    /** Queries OpenStreetMap Overpass around (lat, lon) to detect trees/forest, city buildings, or highway. */
    private static int fetchEnvType(double lat, double lon, int fallback) {
        try {
            String q = "[out:json][timeout:4];(way(around:240," + lat + "," + lon
                    + ")[\"highway\"];way(around:240," + lat + "," + lon
                    + ")[\"building\"];way(around:240," + lat + "," + lon
                    + ")[\"natural\"~\"wood|tree\"];way(around:240," + lat + "," + lon
                    + ")[\"landuse\"~\"forest|orchard|farmland|grass|meadow|park\"];);out tags 25;";
            String json = get("https://overpass-api.de/api/interpreter?data="
                    + java.net.URLEncoder.encode(q, "UTF-8"));
            JSONObject root = new JSONObject(json);
            org.json.JSONArray els = root.optJSONArray("elements");
            if (els == null || els.length() == 0) return fallback;
            int trees = 0, city = 0, hwy = 0;
            for (int k = 0; k < els.length(); k++) {
                JSONObject tags = els.getJSONObject(k).optJSONObject("tags");
                if (tags == null) continue;
                String hw = tags.optString("highway", "");
                if ("motorway".equals(hw) || "trunk".equals(hw) || "primary".equals(hw)) hwy += 2;
                else if ("residential".equals(hw) || "living_street".equals(hw)) city++;
                if (tags.has("building")) city += 2;
                String nat = tags.optString("natural", "");
                String lu = tags.optString("landuse", "");
                if ("wood".equals(nat) || "tree".equals(nat) || "forest".equals(lu)
                        || "orchard".equals(lu) || "farmland".equals(lu) || "meadow".equals(lu)) trees += 2;
            }
            if (trees >= city && trees >= hwy && trees > 0) return ENV_TREES;
            if (hwy >= city && hwy > 0) return ENV_HIGHWAY;
            if (city > 0) return ENV_CITY;
        } catch (Throwable ignored) {}
        return fallback;
    }

    interface RoadSpeedCallback { void onRoadLimit(int kmh); }
    private static long lastRoadReqMs = 0L;
    private static double lastRoadLat = 0.0, lastRoadLon = 0.0;

    /** Fetches the road speed limit & road name around (lat, lon) (throttled to 45s / 250m). */
    static void refreshRoadSpeedLimit(final Context c, double lat, double lon, final RoadSpeedCallback cb) {
        refreshRoadSpeedLimit(c, lat, lon, false, cb);
    }

    static void refreshRoadSpeedLimit(final Context c, double lat, double lon, boolean force, final RoadSpeedCallback cb) {
        if (!Prefs.internetAvailable(c) || !Prefs.bool(c, Prefs.AUTO_SPEED_LIMIT, true)) return;
        long now = System.currentTimeMillis();
        double dLat = Math.abs(lat - lastRoadLat) * 111000.0;
        double dLon = Math.abs(lon - lastRoadLon) * 85000.0;
        if (!force && now - lastRoadReqMs < 45000 && (dLat + dLon) < 250.0) return;
        lastRoadReqMs = now;
        lastRoadLat = lat;
        lastRoadLon = lon;
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            int limit = 0;
            String roadName = "";
            try {
                String q = "[out:json][timeout:4];way(around:45," + lat + "," + lon + ")[\"highway\"];out tags 6;";
                String json = null;
                try {
                    json = get("https://maps.mail.ru/osm/tools/overpass/api/interpreter?data=" + java.net.URLEncoder.encode(q, "UTF-8"));
                } catch (Throwable ignored) {}
                if (json == null || !json.contains("\"elements\"")) {
                    try {
                        json = get("https://overpass.kumi.systems/api/interpreter?data=" + java.net.URLEncoder.encode(q, "UTF-8"));
                    } catch (Throwable ignored) {}
                }
                if (json == null || !json.contains("\"elements\"")) {
                    json = get("https://overpass-api.de/api/interpreter?data=" + java.net.URLEncoder.encode(q, "UTF-8"));
                }
                JSONObject root = new JSONObject(json);
                org.json.JSONArray els = root.optJSONArray("elements");
                if (els != null && els.length() > 0) {
                    for (int k = 0; k < els.length(); k++) {
                        JSONObject tags = els.getJSONObject(k).optJSONObject("tags");
                        if (tags == null) continue;
                        String n = tags.optString("name", "").trim();
                        if (n.isEmpty()) n = tags.optString("ref", "").trim();
                        if (roadName.isEmpty() && !n.isEmpty()) roadName = n;
                        int parsed = parseMaxSpeed(tags.optString("maxspeed", ""));
                        if (parsed > 0) {
                            limit = parsed;
                            if (!n.isEmpty()) roadName = n;
                            break;
                        }
                        if (limit == 0) limit = defaultLimitForHighway(tags.optString("highway", ""));
                    }
                }
            } catch (Throwable ignored) {}

            // Fallback to Android Geocoder / Nominatim zoom=17 when Overpass times out or has no name tag
            if (roadName.isEmpty()) {
                roadName = fetchRoadName(c, lat, lon);
            }
            if (!roadName.isEmpty()) {
                if (roadName.length() > 36) roadName = roadName.substring(0, 36).trim();
                Prefs.setStr(c, Prefs.ROAD_NAME, roadName);
            }
            if (limit > 0) {
                Prefs.setInt(c, Prefs.ROAD_SPEED_LIMIT, limit);
            }
            if (cb != null && (limit > 0 || !roadName.isEmpty())) {
                final int finalLimit = limit > 0 ? limit : Prefs.integer(c, Prefs.ROAD_SPEED_LIMIT, 0);
                ui.post(() -> cb.onRoadLimit(finalLimit));
            }
        }, "road-speed").start();
    }

    /** Reverse-geocodes just the street/road name (Geocoder first, OSM Nominatim zoom=17 fallback). */
    private static String fetchRoadName(Context c, double lat, double lon) {
        try {
            if (android.location.Geocoder.isPresent()) {
                android.location.Geocoder g = new android.location.Geocoder(c, java.util.Locale.ENGLISH);
                java.util.List<android.location.Address> list = g.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    String th = list.get(0).getThoroughfare();
                    if (th != null) {
                        String s = th.trim();
                        if (!s.isEmpty() && !s.toLowerCase(java.util.Locale.US).contains("unnamed")
                                && !s.contains("+") && !s.matches("^[0-9\\s-]+$")) {
                            return s;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            String url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=" + lat
                    + "&lon=" + lon + "&zoom=17&addressdetails=1&accept-language=en";
            JSONObject root = new JSONObject(get(url));
            JSONObject addr = root.optJSONObject("address");
            if (addr != null) {
                String r = firstNonEmpty(addr, "road", "residential", "pedestrian", "path", "highway");
                if (!r.isEmpty() && !r.toLowerCase(java.util.Locale.US).contains("unnamed")) return r;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static int parseMaxSpeed(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            String digits = s.replaceAll("[^0-9]", "");
            if (digits.isEmpty()) return 0;
            int v = Integer.parseInt(digits);
            if (s.toLowerCase(java.util.Locale.US).contains("mph")) v = Math.round(v * 1.60934f);
            return (v >= 15 && v <= 160) ? v : 0;
        } catch (Throwable ignored) { return 0; }
    }

    private static int defaultLimitForHighway(String hw) {
        if ("motorway".equals(hw)) return 100;
        if ("trunk".equals(hw)) return 80;
        if ("primary".equals(hw)) return 60;
        if ("secondary".equals(hw)) return 50;
        if ("tertiary".equals(hw)) return 40;
        if ("residential".equals(hw) || "living_street".equals(hw) || "unclassified".equals(hw)) return 30;
        return 0;
    }
}
