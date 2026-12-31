package com.carlauncher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Weather, air quality and driving alerts from Open-Meteo (no API key, no ads, no telemetry).
 * Only instantiated when INTERNET permission is present and weather is enabled in settings.
 */
final class WeatherClient {
    static final class Info {
        String text = "";
        String temp = "";
        String aqi = "";
        String wind = "";
        String alert = "";
        int code = -1;
        int aqiNum = -1;
        float celsius = Float.NaN;
    }

    interface Callback { void onWeather(Info info); }

    private static final long CACHE_MS = 10L * 60 * 1000;
    private final Context c;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long lastRequest;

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
        i.alert = Prefs.str(c, Prefs.WX_ALERT, "");
        i.code = Prefs.integer(c, Prefs.WX_CODE, -1);
        i.aqiNum = Prefs.integer(c, Prefs.WX_AQI_NUM, -1);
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
        if (!force && now - Prefs.lng(c, Prefs.WX_TIME, 0) < CACHE_MS) return;
        if (now - lastRequest < 5 * 60 * 1000 && !force) return;
        lastRequest = now;
        final double la = Math.round(lat * 100) / 100.0; // ~1 km precision
        final double lo = Math.round(lon * 100) / 100.0;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String fx = get("https://api.open-meteo.com/v1/forecast?latitude=" + la
                            + "&longitude=" + lo + "&current=temperature_2m,weather_code,wind_speed_10m&timezone=auto");
                    String aq = get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + la
                            + "&longitude=" + lo + "&current=us_aqi,pm2_5,pm10&timezone=auto");
                    Info i = parse(new JSONObject(fx), new JSONObject(aq));
                    Prefs.setStr(c, Prefs.WX_TEXT, i.text);
                    Prefs.setFlt(c, Prefs.WX_TEMP, Float.isNaN(i.celsius) ? 0 : i.celsius);
                    Prefs.setStr(c, Prefs.WX_AQI, i.aqi);
                    Prefs.setStr(c, Prefs.WX_WIND, i.wind);
                    Prefs.setStr(c, Prefs.WX_ALERT, i.alert);
                    Prefs.setInt(c, Prefs.WX_CODE, i.code);
                    Prefs.setInt(c, Prefs.WX_AQI_NUM, i.aqiNum);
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
            if (aqi > 150 && i.alert.isEmpty()) i.alert = "Unhealthy air (AQI " + aqi + ")";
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
}
