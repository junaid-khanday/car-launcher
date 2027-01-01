package com.carlauncher;

import android.content.Context;
import android.location.Location;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight in-card voice guidance and distance/time HUD. Google Maps' web/PWA has no
 * spoken turn-by-turn navigation (its Start button hands off to the native app, which leaves
 * a PiP window), so we announce the route from Maps and speak OSRM maneuver steps through
 * Android TTS while the small card shows the map plus a compact distance/time/next-turn strip.
 * Uses only system TTS + INTERNET (the offline build omits INTERNET and never loads Maps).
 */
final class NavVoice {
    interface Listener {
        /** Called on the UI thread with the card HUD's primary and secondary lines; empty hides it. */
        void onHud(String main, String sub);
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ttsReady;
    private String lastRouteKey = "";
    private final List<Step> steps = new ArrayList<>();
    private int stepIndex;
    private double destLat, destLon;
    private boolean haveDest;
    private boolean arrived;
    private int lastAnnouncedDist = -1;
    private long lastSpeakMs;
    private long lastFetchMs;
    private long lastHudMs;
    private String pendingUrgentText;
    private String destName = "";
    private String instruction = "";
    private int routeMeters;
    private int etaMinutes;
    private double traveledMeters;
    private double lastLat, lastLon;
    private boolean haveLastGps;

    private static final class Step {
        double lat, lon;
        String instruction;
        Step(double lat, double lon, String instruction) {
            this.lat = lat; this.lon = lon; this.instruction = instruction;
        }
    }

    NavVoice(Context c, Listener listener) {
        ctx = c.getApplicationContext();
        this.listener = listener;
    }

    private final java.util.Queue<java.io.File> wavQueue = new java.util.ArrayDeque<>();
    private android.media.MediaPlayer wavPlayer;
    private int wavSeq = 0;

    private synchronized void ensureTts() {
        if (tts != null || ttsReady) return;
        initTtsEngine(null, 0);
    }

    private synchronized void initTtsEngine(final java.util.List<TextToSpeech.EngineInfo> engines, final int idx) {
        final String enginePkg = (engines != null && idx < engines.size()) ? engines.get(idx).name : null;
        try {
            final TextToSpeech.OnInitListener onInit = status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    try {
                        Locale loc = Locale.getDefault();
                        if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) {
                            loc = Locale.US;
                            if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) loc = Locale.ENGLISH;
                        }
                        tts.setLanguage(loc);
                        tts.setSpeechRate(1.02f);
                        if (android.os.Build.VERSION.SDK_INT >= 21) {
                            tts.setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build());
                        }
                        tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                            @Override public void onStart(String utteranceId) {}
                            @Override public void onDone(String utteranceId) {
                                if (utteranceId != null && utteranceId.startsWith("nv_")) {
                                    java.io.File f = new java.io.File(ctx.getCacheDir(), utteranceId + ".wav");
                                    main.post(() -> enqueueWav(f));
                                }
                            }
                            @Override public void onError(String utteranceId) {}
                        });
                        ttsReady = true;
                        String q = pendingUrgentText;
                        pendingUrgentText = null;
                        if (q != null) speak(q, true);
                    } catch (Throwable ignored) {}
                } else {
                    try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
                    tts = null;
                    ttsReady = false;
                    if (engines != null && idx + 1 < engines.size()) {
                        initTtsEngine(engines, idx + 1);
                    }
                }
            };
            tts = enginePkg != null ? new TextToSpeech(ctx, onInit, enginePkg) : new TextToSpeech(ctx, onInit);
        } catch (Throwable ignored) {
            tts = null;
        }
    }

    private void enqueueWav(java.io.File f) {
        if (f == null || !f.exists() || f.length() < 64) return;
        wavQueue.offer(f);
        if (wavPlayer == null) playNextWav();
    }

    private void playNextWav() {
        java.io.File f = wavQueue.poll();
        if (f == null) return;
        try {
            requestDuckFocus();
            android.media.MediaPlayer mp = new android.media.MediaPlayer();
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());
            }
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnCompletionListener(p -> {
                try { p.release(); } catch (Throwable ignored) {}
                try { f.delete(); } catch (Throwable ignored) {}
                wavPlayer = null;
                playNextWav();
            });
            mp.setOnErrorListener((p, w, e) -> {
                try { p.release(); } catch (Throwable ignored) {}
                try { f.delete(); } catch (Throwable ignored) {}
                wavPlayer = null;
                playNextWav();
                return true;
            });
            wavPlayer = mp;
            mp.prepare();
            mp.start();
        } catch (Throwable ignored) {
            wavPlayer = null;
            playNextWav();
        }
    }

    /** Pre-initialize TTS so gear and speed alerts speak with zero delay. */
    synchronized void warmup() { ensureTts(); }

    /** Public alert for non-nav warnings (speed limit / gear). */
    synchronized void announce(String text, boolean urgent) {
        speak(text, urgent);
    }

    private void requestDuckFocus() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Throwable ignored) {}
    }

    /** Queues a short status announcement (e.g. gear change) without dropping it on the 3.5s nav throttle. */
    synchronized void announceQueued(String text) {
        if (text == null || text.trim().isEmpty()) return;
        android.util.Log.d("CarVoice", "announceQueued: " + text);
        ensureTts();
        if (!ttsReady || tts == null) {
            pendingUrgentText = text;
            return;
        }
        try {
            String id = "nv_" + (++wavSeq);
            java.io.File out = new java.io.File(ctx.getCacheDir(), id + ".wav");
            int res = tts.synthesizeToFile(text, new Bundle(), out, id);
            if (res != TextToSpeech.SUCCESS) {
                requestDuckFocus();
                Bundle b = new Bundle();
                b.putString(TextToSpeech.Engine.KEY_PARAM_STREAM,
                        String.valueOf(android.media.AudioManager.STREAM_MUSIC));
                tts.speak(text, TextToSpeech.QUEUE_ADD, b, "nav_" + System.currentTimeMillis());
            }
        } catch (Throwable ignored) {}
    }

    private synchronized void speak(String text, boolean urgent) {
        if (text == null || text.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (!urgent && now - lastSpeakMs < 3500) return;
        ensureTts();
        if (!ttsReady || tts == null) {
            if (urgent) pendingUrgentText = text;
            return;
        }
        lastSpeakMs = now;
        try {
            String id = "nv_" + (++wavSeq);
            java.io.File out = new java.io.File(ctx.getCacheDir(), id + ".wav");
            int res = tts.synthesizeToFile(text, new Bundle(), out, id);
            if (res != TextToSpeech.SUCCESS) {
                requestDuckFocus();
                Bundle b = new Bundle();
                b.putString(TextToSpeech.Engine.KEY_PARAM_STREAM,
                        String.valueOf(android.media.AudioManager.STREAM_MUSIC));
                tts.speak(text, urgent ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
                        b, "nav_" + now);
            }
        } catch (Throwable ignored) {}
    }

    private void hud(boolean force) {
        if (listener == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastHudMs < 450) return;
        lastHudMs = now;
        final String mainText;
        final String subText;
        synchronized (this) {
            if (lastRouteKey.isEmpty()) {
                mainText = "";
                subText = "";
            } else {
                int remain = routeMeters > 0 ? Math.max(0, routeMeters - (int) Math.round(traveledMeters)) : 0;
                int mins = routeMeters > 0 && etaMinutes > 0
                        ? Math.max(1, Math.round(etaMinutes * remain / (float) routeMeters))
                        : (etaMinutes > 0 ? etaMinutes : (remain > 0 ? Math.max(1, Math.round(remain / 650f)) : 0));
                String d = distancePhrase(remain);
                String t = timePhrase(mins);
                mainText = !d.isEmpty() && !t.isEmpty() ? (d + "  ·  " + t)
                        : !d.isEmpty() ? d : !t.isEmpty() ? t : (destName.isEmpty() ? "Route active" : destName);
                subText = arrived ? "You have arrived" : instruction.isEmpty() ? "To " + destName : instruction;
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener.onHud(mainText, subText);
        } else {
            main.post(() -> listener.onHud(mainText, subText));
        }
    }

    private static String distancePhrase(int m) {
        if (m <= 0) return "";
        if (m >= 1000) return String.format(Locale.US, "%.1f km", m / 1000f);
        return (Math.round(m / 10f) * 10) + " m";
    }

    private static String timePhrase(int minutes) {
        if (minutes <= 0) return "";
        if (minutes >= 60) return (minutes / 60) + " h " + (minutes % 60) + " min";
        return minutes + " min";
    }

    private static String metersPhrase(int m) {
        if (m >= 1000) return (Math.round(m / 100f) / 10f) + " kilometers";
        return (Math.round(m / 10f) * 10) + " meters";
    }

    /** Called when the map card detects a /maps/dir/ route with its destination and ETA summary. */
    void onRoute(String summary, String dest, String url) {
        String d = clean(dest);
        String s = clean(summary);
        String key = d + "|" + s + "|" + (url == null ? "" : url);
        if (key.equals(lastRouteKey)) return;
        lastRouteKey = key;
        synchronized (this) {
            steps.clear();
            stepIndex = 0;
            arrived = false;
            haveDest = false;
            lastAnnouncedDist = -1;
            destName = d;
            instruction = d.isEmpty() ? "" : "To " + d;
            traveledMeters = 0;
            haveLastGps = false;
            parseSummary(s);
        }
        hud(true);
        if (!d.isEmpty()) {
            speak("Directions to " + d + (s.isEmpty() ? "." : ". " + s + "."), true);
        } else if (!s.isEmpty()) {
            speak(s + ".", true);
        }
        fetchSteps(d, url);
    }

    /** Parses e.g. "6 min (1.5 miles) Via N Shoreline Blvd" or "1 d 5 h (1,200 mi)". */
    private void parseSummary(String s) {
        if (s == null || s.isEmpty()) return;
        try {
            int totalMin = 0;
            java.util.regex.Matcher tm = java.util.regex.Pattern
                    .compile("(\\d+)\\s*(d|day|days|h|hr|hrs|hour|hours|min)\\b", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(s);
            while (tm.find()) {
                int v = Integer.parseInt(tm.group(1));
                String u = tm.group(2).toLowerCase(Locale.US);
                if (u.startsWith("d")) totalMin += v * 24 * 60;
                else if (u.startsWith("h")) totalMin += v * 60;
                else totalMin += v;
            }
            if (totalMin > 0) etaMinutes = totalMin;
            java.util.regex.Matcher dist = java.util.regex.Pattern
                    .compile("([\\d,.]+)\\s*(km|mi(?:les)?|m|ft)\\b", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(s);
            if (dist.find()) {
                double v = Double.parseDouble(dist.group(1).replace(",", ""));
                String u = dist.group(2).toLowerCase(Locale.US);
                double meters = u.equals("km") ? v * 1000 : (u.startsWith("mi") ? v * 1609.344 : (u.equals("ft") ? v * 0.3048 : v));
                routeMeters = (int) Math.round(meters);
            }
        } catch (Throwable ignored) {}
    }

    /** Called on each GPS fix while the map card is open. */
    void onGps(double lat, double lon) {
        if (lat == 0 || lon == 0) return;
        Step next;
        double toDest = -1f;
        boolean changed = false;
        synchronized (this) {
            if (lastRouteKey.isEmpty()) return;
            if (haveLastGps) {
                float[] dd = new float[1];
                Location.distanceBetween(lastLat, lastLon, lat, lon, dd);
                if (dd[0] < 500) traveledMeters += dd[0];
            }
            lastLat = lat;
            lastLon = lon;
            haveLastGps = true;
            if (arrived || steps.isEmpty()) { hud(false); return; }
            if (haveDest) {
                float[] dd = new float[1];
                Location.distanceBetween(lat, lon, destLat, destLon, dd);
                toDest = dd[0];
                if (toDest < 55) {
                    arrived = true;
                    steps.clear();
                    instruction = "You have arrived";
                    speak("You have arrived" + (destName.isEmpty() ? "." : " at " + destName + "."), true);
                    hud(true);
                    return;
                }
            }
            while (stepIndex < steps.size()) {
                next = steps.get(stepIndex);
                float[] dm = new float[1];
                Location.distanceBetween(lat, lon, next.lat, next.lon, dm);
                if (dm[0] < 35 && stepIndex + 1 < steps.size()) {
                    stepIndex++;
                    lastAnnouncedDist = -1;
                    changed = true;
                    continue;
                }
                break;
            }
            if (stepIndex >= steps.size()) { hud(false); return; }
            next = steps.get(stepIndex);
            float[] dm = new float[1];
            Location.distanceBetween(lat, lon, next.lat, next.lon, dm);
            int dist = (int) Math.round(dm[0]);
            String prefix = dist <= 450 ? "In " + metersPhrase(dist) + ", " : "";
            String instr = prefix + next.instruction + ".";
            if (!instr.equals(instruction)) { instruction = instr; changed = true; }
            int bucket = dist <= 60 ? 50 : dist <= 120 ? 100 : dist <= 250 ? 200 : dist <= 450 ? 400 : -1;
            if (bucket > 0 && bucket != lastAnnouncedDist) {
                lastAnnouncedDist = bucket;
                speak("In " + bucket + " meters, " + next.instruction + ".", bucket <= 100);
            } else if (dist > 450 && lastAnnouncedDist == -1) {
                lastAnnouncedDist = 0;
                speak("Continue on route. " + next.instruction + " in " + metersPhrase(dist) + ".", false);
            }
        }
        hud(changed);
    }

    void stop() {
        synchronized (this) {
            steps.clear();
            stepIndex = 0;
            arrived = false;
            lastAnnouncedDist = -1;
            lastRouteKey = "";
            destName = "";
            instruction = "";
            routeMeters = 0;
            etaMinutes = 0;
            traveledMeters = 0;
            haveLastGps = false;
        }
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
        hud(true);
    }

    void release() {
        stop();
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
        tts = null;
        ttsReady = false;
    }

    private void fetchSteps(String dest, String url) {
        long now = System.currentTimeMillis();
        if (now - lastFetchMs < 4000) return;
        lastFetchMs = now;
        final String d = dest;
        final String u = url;
        Thread t = new Thread(() -> {
            try {
                TripTracker trip = TripTracker.shared(ctx);
                double lat = trip.latitude(), lon = trip.longitude();
                if (lat == 0 || lon == 0) {
                    lat = Prefs.flt(ctx, Prefs.WX_LAT, 0f);
                    lon = Prefs.flt(ctx, Prefs.WX_LON, 0f);
                }
                double[] dll = resolveDest(d, u);
                if ((lat == 0 && lon == 0) || dll == null) return;
                String path = "/route/v1/driving/" + lon + "," + lat + ";" + dll[1] + "," + dll[0]
                        + "?steps=true&overview=false";
                String json = get("https://router.project-osrm.org" + path, 5000);
                if (json == null) return;
                JSONObject root = new JSONObject(json);
                if (!root.optString("code", "").equals("Ok")) return;
                JSONArray routes = root.optJSONArray("routes");
                if (routes == null || routes.length() == 0) return;
                JSONObject route = routes.getJSONObject(0);
                JSONArray legs = route.optJSONArray("legs");
                if (legs == null || legs.length() == 0) return;
                JSONObject leg = legs.getJSONObject(0);
                JSONArray raw = leg.optJSONArray("steps");
                if (raw == null) return;
                List<Step> parsed = new ArrayList<>();
                for (int i = 0; i < raw.length(); i++) {
                    JSONObject st = raw.getJSONObject(i);
                    JSONObject man = st.optJSONObject("maneuver");
                    if (man == null) continue;
                    JSONArray loc = man.optJSONArray("location");
                    if (loc == null || loc.length() < 2) continue;
                    String text = instruction(man.optString("type", ""),
                            man.optString("modifier", ""), st.optString("name", ""), d);
                    if (text.isEmpty()) continue;
                    parsed.add(new Step(loc.getDouble(1), loc.getDouble(0), text));
                }
                int meters = (int) Math.round(leg.optDouble("distance", 0));
                int mins = (int) Math.round(leg.optDouble("duration", 0) / 60f);
                synchronized (this) {
                    if (!lastRouteKey.startsWith(d + "|")) return;
                    steps.clear();
                    steps.addAll(parsed);
                    stepIndex = 0;
                    destLat = dll[0];
                    destLon = dll[1];
                    haveDest = true;
                    arrived = false;
                    lastAnnouncedDist = -1;
                    if (meters > 0) routeMeters = meters;
                    if (mins > 0) etaMinutes = mins;
                }
                hud(true);
            } catch (Throwable ignored) {}
        }, "carlauncher-navvoice");
        t.setDaemon(true);
        t.start();
    }

    /** Returns {lat, lon} from coordinates in the destination text, Maps URL, or Nominatim. */
    private static double[] resolveDest(String dest, String url) {
        double[] fromText = parseLatLon(dest);
        if (fromText != null) return fromText;
        if (url != null) {
            // /maps/dir/A/B/@lat,lon,zzz -> coordinates of the shown route area
            int at = url.indexOf("/@");
            if (at >= 0) {
                String rest = url.substring(at + 2);
                int comma = rest.indexOf(',');
                if (comma > 0) {
                    try {
                        double la = Double.parseDouble(rest.substring(0, comma));
                        double lo = Double.parseDouble(rest.substring(comma + 1).replaceAll("[^0-9.\\-]", ""));
                        if (Math.abs(la) <= 90 && Math.abs(lo) <= 180) return new double[]{la, lo};
                    } catch (Throwable ignored) {}
                }
            }
            int qi = url.indexOf("destination=");
            if (qi >= 0) {
                double[] q = parseLatLon(url.substring(qi + 12));
                if (q != null) return q;
            }
        }
        if (dest == null || dest.trim().length() < 3) return null;
        try {
            String q = URLEncoder.encode(dest, "UTF-8");
            String json = get("https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" + q, 5000);
            if (json == null) return null;
            JSONArray a = new JSONArray(json);
            if (a.length() == 0) return null;
            JSONObject o = a.getJSONObject(0);
            return new double[]{o.getDouble("lat"), o.getDouble("lon")};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double[] parseLatLon(String s) {
        if (s == null) return null;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(-?\\d{1,2}\\.\\d+)\\s*,\\s*(-?\\d{1,3}\\.\\d+)")
                    .matcher(s);
            if (m.find()) {
                double la = Double.parseDouble(m.group(1)), lo = Double.parseDouble(m.group(2));
                if (Math.abs(la) <= 90 && Math.abs(lo) <= 180) return new double[]{la, lo};
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String get(String url, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "CarLauncherLite/0.2");
            c.setRequestProperty("Accept", "application/json");
            if (c.getResponseCode() != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < 120000) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private static String instruction(String type, String modifier, String name, String dest) {
        String road = clean(name);
        String mod = clean(modifier).replace('_', ' ');
        if ("depart".equals(type)) {
            return "Head " + (mod.isEmpty() ? "out" : mod) + (road.isEmpty() ? "" : " on " + road);
        }
        if ("arrive".equals(type)) {
            return "Arrive at " + (dest.isEmpty() ? "destination" : dest);
        }
        if ("roundabout".equals(type) || "rotary".equals(type)) {
            return "At the roundabout, take the " + (mod.isEmpty() ? "exit" : mod + " exit")
                    + (road.isEmpty() ? "" : " onto " + road);
        }
        if ("merge".equals(type)) return "Merge " + (mod.isEmpty() ? "ahead" : mod);
        if ("fork".equals(type)) return "Keep " + (mod.isEmpty() ? "ahead" : mod);
        if ("turn".equals(type) || "on ramp".equals(type) || "off ramp".equals(type)) {
            String verb = "off ramp".equals(type) ? "Take the ramp" : "Turn";
            return verb + (mod.isEmpty() ? "" : " " + mod) + (road.isEmpty() ? "" : " onto " + road);
        }
        if ("continue".equals(type) || "new name".equals(type)) {
            return road.isEmpty() ? "Continue" : "Continue onto " + road;
        }
        if ("uturn".equals(type)) return "Make a U-turn";
        return mod.isEmpty() ? (road.isEmpty() ? "Continue" : "Continue onto " + road)
                : "Keep " + mod + (road.isEmpty() ? "" : " onto " + road);
    }

    private static String clean(String s) {
        if (s == null) return "";
        String out = s.replaceAll("\\s+", " ").trim();
        if (out.startsWith("Get directions")) {
            int to = out.indexOf(" to ");
            if (to >= 0) out = out.substring(to + 4);
            int dash = out.lastIndexOf(" - Google Maps");
            if (dash >= 0) out = out.substring(0, dash);
        }
        return out.replaceAll("[\\ue000-\\uf8ff]", "")
                .replace(")Via", ") Via").replaceAll("\\s+", " ").trim();
    }
}
