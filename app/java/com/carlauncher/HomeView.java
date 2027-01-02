package com.carlauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tesla-style cockpit drawn on one Canvas: live driving pane on the left, a full-bleed live map
 * on the right with search / shortcuts / media / weather floating over it, and a bottom dock.
 * Adapts to upright screens.
 */
final class HomeView extends View {
    interface Actions {
        void launch(Intent intent);
        void pickTile(int slot);
        void pickButton(int slot);
        void openSettings();
        void openEngine();
        void stockHome();
        void goBack();
        void setBrightness(float brightness);
        void resetTrip();
        void toggleMute();
        boolean isMuted();
        void toggleGearVoice();
        boolean isGearVoiceEnabled();
        void openInCardVideo();
        boolean isInCardVideoOpen();
        void openInCardMap(String destOrQuery);
        void openFullMap(String destOrQuery);
        boolean isInCardMapOpen();
        boolean isRouteActive();
        float bearingDeg();
        void onOverlayVisibilityChanged();
        void openOdoEditor();
        void openAqiPage();
        void openWeatherPage();
        void openSettingsSection(String section);
        void beginPickGeo(String prefKey, String label);
        void speakWeather(String msg);
        boolean openBluetoothQuickAction();
    }

    private static final int HIT_GAUGE = 1,
            HIT_MAP = 10, HIT_WORK = 11, HIT_HOME = 12,
            HIT_MAP_SEARCH = 13, HIT_MAP_MODE = 14, HIT_MAP_ZOOM_IN = 15, HIT_MAP_ZOOM_OUT = 16, HIT_ROUTE_END = 17, HIT_ROUTE_VOICE = 18,
            HIT_DATETIME = 19, HIT_AQI_WX = 20,
            HIT_UTIL_TOP = 30, HIT_UTIL_BOT = 31,
            HIT_MEDIA_CARD = 40, HIT_MEDIA_PREV = 41, HIT_MEDIA_PLAY = 42, HIT_MEDIA_NEXT = 43,
            HIT_MEDIA_VIDEO = 44,
            HIT_MUTE = 50, HIT_GEAR_VOICE = 51,
            HIT_ICON_BASE = 60, // 0..5 -> 60..65 (Videos, Music, Radio, BT, Theme, All apps)
            HIT_DOCK_SETTINGS = 70, HIT_DOCK_MAPS = 71,
            HIT_DRAWER_CAR = 80, HIT_DRAWER_ENGINE = 81, HIT_DRAWER_SETTINGS = 82,
            HIT_DRAWER_HOME = 83, HIT_DRAWER_CLOSE = 84, HIT_DRAWER_APP = 85;

    private static final int QUICK_COUNT = 6; // Videos, Music, Radio, Bluetooth, Light/Dark, All apps
    private static final int DOCK_COUNT = 9;  // Settings, Maps, Videos, Music, Radio, BT, Theme, Mute, All apps

    private final Context c;
    private final Actions actions;
    final MediaHub media;
    final TripTracker trip;
    final VehicleBridge vehicle;
    private final WeatherClient weather;
    private final CarGauge gauge;
    private final MapPane map;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface boldFace = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface medFace = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    private final Path path = new Path();
    private final RectF tmp = new RectF();
    private final SimpleDateFormat midTime24 = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat midTime12 = new SimpleDateFormat("h:mm a", Locale.getDefault());
    private final SimpleDateFormat midDayFmt = new SimpleDateFormat("EEEE", Locale.getDefault());
    private final SimpleDateFormat midDateFmt = new SimpleDateFormat("d MMMM", Locale.getDefault());
    private final Date midNow = new Date();

    // Layout rects
    private final RectF gaugeRect = new RectF();
    private final RectF mapCardRect = new RectF();
    private final RectF mapTopRect = new RectF();
    private final RectF mapSearchRect = new RectF();
    private final RectF mapModeRect = new RectF();
    private final RectF mapInRect = new RectF();
    private final RectF mapOutRect = new RectF();
    private final RectF videoCardRect = new RectF();
    private Shader mapTopFade;
    private String mapTopFadeKey = "";
    private boolean mapDragging;
    private float dragX, dragY;
    private final RectF workRect = new RectF();
    private final RectF homeRect = new RectF();
    private final RectF dateTimeCardRect = new RectF();
    private final RectF wxCardRect = new RectF();
    private final RectF utilCardRect = new RectF();
    private final RectF utilTopRect = new RectF();
    private final RectF utilBotRect = new RectF();
    private final RectF mediaCardRect = new RectF();
    private final RectF mediaVideoBtnRect = new RectF();
    private final RectF[] mediaBtnRects = new RectF[3];
    private final RectF muteRect = new RectF();
    private final RectF iconsCardRect = new RectF();
    private final RectF dockRect = new RectF();
    private final RectF dockSettingsRect = new RectF();
    private final RectF dockMapsRect = new RectF();
    private final RectF[] iconRects = new RectF[QUICK_COUNT];

    // Overlay rects (All Apps drawer)
    private final RectF[] drawerBtns = new RectF[5];
    private final List<RectF> drawerAppRects = new ArrayList<>();

    private Apps.Resolved[] tiles = new Apps.Resolved[Apps.SLOT_COUNT];
    private List<Apps.AppItem> drawerApps;
    private boolean drawerOpen;
    private int drawerScroll;
    private int drawerCols = 5;
    private float drawerRowH;
    private boolean night;
    private boolean brightnessSet;
    private float brightness = 1f;
    private WeatherClient.Info wx = new WeatherClient.Info();
    private boolean introShown;
    private boolean wxFromTap = false;
    private boolean firstWxAnnounced = false;
    private boolean wxLiveGpsFetched = false;
    private boolean wxFreshFixFetched = false;
    private long lastWxWarnAtMs = 0L;
    private static final long WX_WARN_COOLDOWN_MS = 12L * 60_000L;
    private final Runnable firstWxFallback = () -> {
        if (firstWxAnnounced) return;
        if ((wx == null || wx.text == null || wx.text.isEmpty()) && HomeView.this.weather != null) {
            wx = HomeView.this.weather.cached();
        }
        if (wx != null && wx.text != null && !wx.text.isEmpty()) {
            wxFromTap = true; // 4.5s already elapsed; speak immediately
            maybeSpeakWeather(wx);
        }
    };

    void resetWeatherAnnouncement() {
        firstWxAnnounced = false;
        lastWxWarnAtMs = 0L;
    }
    private int pressed = -1;
    private int longPressTarget = -1;
    private final RoadCamera roadCam;
    private long droveAt;
    private final int minFrameMs; // 1 GB units get fewer frames so music and GPS keep their share
    private float drawMs = 20f; // average time one frame takes to record
    private final RectF routeEndRect = new RectF(), routeVoiceRect = new RectF();
    private String pickKey, pickTitle; // set while the next map tap chooses Home / Work
    private float touchX, downY;
    private boolean scrolling;

    private final String[] quickLabels = new String[QUICK_COUNT];
    private android.graphics.LinearGradient mediaScrim;
    private String mediaScrimKey = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateDayNight();
            if (!wxFreshFixFetched && trip.hasFix()) {
                wxFreshFixFetched = true;
                wxLiveGpsFetched = true;
                maybeFetchWeather(true);
            } else if (!wxLiveGpsFetched && trip.hasCoords()) {
                wxLiveGpsFetched = true;
                maybeFetchWeather(true);
            } else {
                maybeFetchWeather(false);
            }
            if (trip.hasCoords() && Prefs.internetAvailable(c)) {
                RouteClient.update(c, trip.latitude(), trip.longitude(), trip.speedKmh(), trip.bearingDeg(), trip.fixAgeS(), err -> invalidate());
            }
            if (trip.hasCoords()) {
                RoadMapClient.maybeRefresh(c, trip.latitude(), trip.longitude(), trip.bearingDeg(), trip.speedKmh(), () -> postInvalidate());
            }
            roadCamera();
            invalidate();
            // Save CPU/battery on low-power head units: 33ms intro, 7-15fps driving depending on how fast this unit draws, 10s parked idle
            long delay = gauge.inIntro() ? 33 : (trip.speedKmh() > 2f || trip.displaySpeedKmh() > 0.5f ? Math.max(minFrameMs, Math.min(140, Math.round(drawMs * 5f)))
                    : gauge.trafficMoving() || roadCam.running() ? 2L * minFrameMs : 10000);
            handler.postDelayed(this, delay);
        }
    };
    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            int t = longPressTarget;
            longPressTarget = -1;
            if (t < 0) return;
            pressed = -1;
            try { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); } catch (Throwable ignored) {}
            if (t == HIT_GAUGE) {
                actions.openOdoEditor();
            } else if (t == HIT_MAP) {
                showMapPointOptions(touchX, downY);
            } else if (t == HIT_MAP_SEARCH) {
                Intent m = Shortcuts.maps(c);
                if (m != null) actions.launch(m);
            } else if (t == HIT_MEDIA_CARD) {
                Intent mi = media.openApp();
                if (mi != null) actions.launch(mi);
            } else if (t >= HIT_ICON_BASE && t < HIT_ICON_BASE + 4) {
                actions.pickButton(t - HIT_ICON_BASE);
            } else if (t == HIT_DRAWER_APP) {
                showDrawerAppOptions(touchX, downY);
            }
        }
    };

    HomeView(Context c, Actions actions, MediaHub media, TripTracker trip) {
        super(c);
        this.c = c;
        this.actions = actions;
        this.media = media;
        this.trip = trip;
        android.app.ActivityManager.MemoryInfo mem = new android.app.ActivityManager.MemoryInfo();
        ((android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mem);
        this.minFrameMs = mem.totalMem < 1600L * 1024 * 1024 ? 90 : 66;
        this.gauge = new CarGauge(c);
        this.roadCam = new RoadCamera(c);
        gauge.setCamera(roadCam);
        this.map = new MapPane(c);
        this.vehicle = new VehicleBridge(c, new VehicleBridge.Listener() {
            @Override public void onVehicleState() {
                trip.setReversing(HomeView.this.vehicle.state().reverse || "R".equalsIgnoreCase(HomeView.this.vehicle.state().gear));
                if (trip.reversing()) roadCam.stop(); // leaves the camera to the unit's own reverse view at once
                updateDayNight();
                invalidate();
            }
            @Override public void onSteeringKey(int keyCode) {
                VehicleBridge.handleKey(keyCode, HomeView.this.media, null);
            }
        });
        this.weather = Prefs.internetAvailable(c) ? new WeatherClient(c, new WeatherClient.Callback() {
            @Override public void onWeather(WeatherClient.Info info) {
                wx = info;
                invalidate();
                maybeSpeakWeather(info);
            }
        }) : null;

        for (int i = 0; i < 3; i++) mediaBtnRects[i] = new RectF();
        for (int i = 0; i < QUICK_COUNT; i++) iconRects[i] = new RectF();
        for (int i = 0; i < 5; i++) drawerBtns[i] = new RectF();

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);

        setFocusable(true);
        setWillNotDraw(false);
        wx = weather == null ? new WeatherClient.Info() : weather.cached();
        updateDayNight();
    }

    void onResume() {
        vehicle.register();
        refreshTiles();
        media.refresh();
        trip.start();
        if (!introShown) {
            introShown = true;
            gauge.startIntro(Prefs.bool(c, Prefs.INTRO, true));
        }
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        maybeFetchWeather(true);
        if (!firstWxAnnounced) {
            handler.removeCallbacks(firstWxFallback);
            handler.postDelayed(firstWxFallback, 4500);
        }
    }

    void onPause() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(longPress);
        handler.removeCallbacks(firstWxFallback);
        roadCam.stop();
        trip.stop();
    }

    /** The camera reads the road only while driving; short stops at lights keep it on. */
    private void roadCamera() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (trip.speedKmh() > 4f) droveAt = now;
        boolean want = droveAt > 0 && now - droveAt < 60_000 && !trip.reversing() && RoadCamera.chosen(c) && RoadCamera.allowed(c);
        if (want) roadCam.start(); else roadCam.stop();
    }

    void onDestroy() {
        roadCam.stop();
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(longPress);
        vehicle.unregister();
        gauge.release();
        releaseDrawerApps();
    }

    void onLowMemory() {
        if (!drawerOpen) releaseDrawerApps();
        gauge.release();
    }

    private void releaseDrawerApps() {
        if (drawerApps != null) {
            for (Apps.AppItem a : drawerApps) a.releaseIcon();
            drawerApps = null;
        }
        drawerAppRects.clear();
    }

    void refreshTiles() {
        List<Apps.AppItem> apps = Apps.launchableApps(c);
        for (int i = 0; i < Apps.SLOT_COUNT; i++) tiles[i] = Apps.resolve(c, i, apps);
        releaseDrawerApps();
        invalidate();
    }

    void refreshVehicleConfig() { vehicle.register(); invalidate(); }

    boolean closeDrawer() {
        if (!drawerOpen) return false;
        drawerOpen = false;
        drawerScroll = 0;
        releaseDrawerApps();
        actions.onOverlayVisibilityChanged();
        invalidate();
        return true;
    }

    private void maybeFetchWeather(boolean force) {
        if (weather == null || !Prefs.weatherEnabled(c)) return;
        boolean hasGps = trip.hasCoords();
        double lat = hasGps ? trip.latitude() : Prefs.flt(c, Prefs.WX_LAT, 0f);
        double lon = hasGps ? trip.longitude() : Prefs.flt(c, Prefs.WX_LON, 0f);
        if (Math.abs(lat) < 0.001 && Math.abs(lon) < 0.001) return;
        if (hasGps) wxLiveGpsFetched = true;
        weather.refresh(lat, lon, force);
    }

    private void updateDayNight() {
        boolean n = computeNight();
        if (n != night || !brightnessSet) {
            night = n;
            brightnessSet = true;
            if (!night) {
                actions.setBrightness(-1f); // follow device system brightness
            } else {
                float nightPref = Prefs.flt(c, Prefs.NIGHT_BRIGHTNESS, 0.72f);
                float sys = 1f;
                try {
                    sys = android.provider.Settings.System.getInt(
                            c.getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS, 255) / 255f;
                } catch (Throwable ignored) {}
                // Never override device brightness brighter than the user's current system setting
                actions.setBrightness(nightPref >= 0.99f || sys <= nightPref ? -1f : nightPref);
            }
        }
    }

    private boolean computeNight() {
        String mode = Prefs.str(c, Prefs.THEME, "auto");
        if ("day".equals(mode)) return false;
        if ("night".equals(mode)) return true;
        if (vehicle.state().illOn) return true;
        int ui = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return ui == Configuration.UI_MODE_NIGHT_YES;
    }

    private void toggleTheme() {
        String next = night ? "day" : "night";
        Prefs.setStr(c, Prefs.THEME, next);
        updateDayNight();
        invalidate();
    }

    private int col(int day, int dark) { return night ? dark : day; }
    private float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }

    @Override protected void onDraw(Canvas canvas) {
        long t0 = System.nanoTime();
        try {
            drawInternal(canvas);
            drawMs += ((System.nanoTime() - t0) / 1e6f - drawMs) * 0.1f;
        } catch (Throwable t) {
            android.util.Log.e("CarLauncher", "onDraw failed", t);
        }
    }

    private void drawInternal(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w < 10 || h < 10) return;

        // Pure Tesla monochrome palette (obsidian dark / pearl white light)
        int bg       = col(0xFFF1F2F5, 0xFF101114);
        int card     = col(0xFFFFFFFF, 0xFF1B1D22);
        int pressBg  = col(0xFFE7E9EE, 0xFF2B2E36);
        int divider  = col(0xFFE4E6EB, 0xFF2B2D34);
        int fg       = col(0xFF171A20, 0xFFFFFFFF);
        int sub      = col(0xFF5F636B, 0xFF9499A5);
        int accent   = 0xFF3E6AE1; // Tesla Blue
        int litDot   = col(0xFFFF9500, 0xFFFF9F0A);
        int unlitDot = col(0xFFD1D1D6, 0xFF3A3A3C);
        int warn     = 0xFFE82127; // Tesla Red

        cv.drawColor(bg);

        float pad = dp(12);
        float gap = dp(10);
        float dockH = dp(60);
        boolean portrait = h > w * 1.15f;

        if (portrait) {
            float bodyH = h - dockH;
            float topH = (bodyH - pad * 2 - gap) * 0.56f;
            gaugeRect.set(0, 0, w, topH);
            drawGauge(cv, card, divider, fg, sub, accent, litDot, unlitDot, warn);
            drawTeslaRightWorkspace(cv, 0, topH, w, bodyH - topH, gap, card, pressBg, divider, fg, sub, accent, warn);
            dockRect.set(0, bodyH, w, h);
            drawTeslaDock(cv, dockRect, bg, card, pressBg, divider, fg, sub, accent, warn);
        } else {
            // Classic Tesla Split Cockpit: left live driving pane + right workspace + bottom dock
            float bodyH = h - dockH;
            float leftW = Math.round(w * 0.35f);
            float rightX = leftW;
            float rightW = w - rightX;

            // Left: seamless Tesla driving visualization pane
            gaugeRect.set(0, 0, leftW, bodyH);
            drawGauge(cv, card, divider, fg, sub, accent, litDot, unlitDot, warn);

            // Right: live map with everything else floating on it
            drawTeslaRightWorkspace(cv, rightX, 0, rightW, bodyH, gap, card, pressBg, divider, fg, sub, accent, warn);

            // Full-width Tesla bottom dock bar
            dockRect.set(0, bodyH, w, h);
            drawTeslaDock(cv, dockRect, bg, card, pressBg, divider, fg, sub, accent, warn);
        }

        if (drawerOpen) {
            drawDrawerOverlay(cv, w, h, bg, card, pressBg, divider, fg, sub, accent);
        }
    }

    private void drawTeslaRightWorkspace(Canvas cv, float rx, float ry, float rw, float rh, float gap,
                                         int card, int pressBg, int divider, int fg, int sub, int accent, int warn) {
        float pad = dp(12), rad = dp(14);
        float right = rx + rw, bottom = ry + rh;
        boolean video = actions.isInCardVideoOpen();
        card = col(card, 0xFF26282E); // lift floating controls off the dark map
        pressBg = col(pressBg, 0xFF3A3D45);

        // 1. Live map fills the whole workspace
        mapCardRect.set(rx, ry, right, bottom);
        mapTopRect.set(mapCardRect);
        map.draw(cv, mapCardRect, trip.hasCoords(), gauge.shownLat(), gauge.shownLon(), gauge.headingDeg(), night, sub, accent,
                mapSearchRect, homeRect, workRect, utilBotRect, mapModeRect, mapInRect, mapOutRect, mediaCardRect, wxCardRect);

        // 2. Status line over a soft fade (clock + date left, AQI + weather right)
        float statusH = dp(40);
        dateTimeCardRect.set(rx, ry, rx + rw * 0.5f, ry + statusH);
        String fk = Math.round(ry) + "|" + night;
        if (mapTopFade == null || !fk.equals(mapTopFadeKey)) {
            mapTopFadeKey = fk;
            int top = col(0xF2FFFFFF, 0xF2101114);
            mapTopFade = new LinearGradient(0, ry, 0, ry + dp(64), new int[]{top, top, top & 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF000000);
        paint.setShader(mapTopFade);
        cv.drawRect(rx, ry, right, ry + dp(64), paint);
        paint.setShader(null);

        long clockMs = System.currentTimeMillis();
        if (Prefs.bool(c, Prefs.GPS_CLOCK, false) && trip.hasFix() && trip.locationTime() > 0) {
            clockMs = trip.locationTime();
        }
        midNow.setTime(clockMs);
        String timeStr = (Prefs.bool(c, Prefs.CLOCK_24, true) ? midTime24 : midTime12).format(midNow);
        String dateLine = midDayFmt.format(midNow) + " · " + midDateFmt.format(midNow);
        float statusY = ry + dp(26);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(17));
        text.setColor(pressed == HIT_DATETIME ? accent : fg);
        cv.drawText(timeStr, rx + dp(16), statusY, text);
        float dateX = rx + dp(16) + text.measureText(timeStr) + dp(12);
        text.setTypeface(medFace);
        text.setTextSize(dp(12));
        text.setColor(sub);
        drawEllipsis(cv, dateLine, dateX, statusY, rw * 0.40f);

        String place = (wx.place == null) ? "" : wx.place.trim();
        String tempChip = (wx.temp.isEmpty() ? "--°" : wx.temp) + (place.isEmpty() ? "" : " · " + place);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(13));
        text.setColor(fg);
        drawEllipsisRight(cv, tempChip, right - dp(16), statusY, rw * 0.3f);

        boolean onRoute = RouteClient.active() || RouteClient.loading();
        // 3. Search pill + Home / Work / Fuel shortcuts
        float sx = rx + pad, sy = ry + dp(48);
        float searchW = Math.min(dp(276), rw - pad * 3 - dp(44)), searchH = dp(46);
        mapSearchRect.set(sx, sy, sx + searchW, sy + searchH);
        routeEndRect.setEmpty();
        routeVoiceRect.setEmpty();
        if (onRoute) {
            mapSearchRect.bottom = sy + dp(94);
            drawRouteCard(cv, mapSearchRect, rad, pressed == HIT_MAP_SEARCH ? pressBg : card, pressBg, fg, sub, accent);
        } else {
        drawFloating(cv, mapSearchRect, searchH / 2f, pressed == HIT_MAP_SEARCH ? pressBg : card);
        float mgx = sx + dp(24), mgy = mapSearchRect.centerY() - dp(1);
        stroke.setColor(fg);
        stroke.setStrokeWidth(dp(2));
        cv.drawCircle(mgx, mgy, dp(6), stroke);
        cv.drawLine(mgx + dp(4.5f), mgy + dp(4.5f), mgx + dp(9), mgy + dp(9), stroke);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(16));
        text.setColor(fg);
        cv.drawText(pickKey != null ? "Tap the map to set" : "Navigate", sx + dp(44), mapSearchRect.centerY() + dp(6), text);
        drawNavArrow(cv, mapSearchRect.right - dp(24), mapSearchRect.centerY(), dp(18), accent);
        }

        float chipGap = dp(8), chipW = (searchW - chipGap * 2) / 3f, chipH = dp(40), chipY = mapSearchRect.bottom + chipGap;
        homeRect.set(sx, chipY, sx + chipW, chipY + chipH);
        workRect.set(homeRect.right + chipGap, chipY, homeRect.right + chipGap + chipW, chipY + chipH);
        utilBotRect.set(workRect.right + chipGap, chipY, mapSearchRect.right, chipY + chipH);
        utilCardRect.set(utilBotRect);
        utilTopRect.setEmpty();
        if (onRoute) {
            homeRect.setEmpty();
            workRect.setEmpty();
            utilBotRect.setEmpty();
        } else {
        drawShortcutChip(cv, homeRect, "Home", 0, pressed == HIT_HOME ? pressBg : card, fg, accent);
        drawShortcutChip(cv, workRect, "Work", 1, pressed == HIT_WORK ? pressBg : card, fg, accent);
        drawShortcutChip(cv, utilBotRect, "Fuel", 2, pressed == HIT_UTIL_BOT ? pressBg : card, fg, accent);
        }

        // 4. Map controls: heading-up / north-up (or recenter after dragging), zoom
        float bs = dp(46), bx = right - pad - bs;
        mapModeRect.set(bx, sy, bx + bs, sy + bs);
        mapInRect.set(bx, mapModeRect.bottom + chipGap, bx + bs, mapModeRect.bottom + chipGap + bs);
        mapOutRect.set(bx, mapInRect.bottom, bx + bs, mapInRect.bottom + bs);
        drawFloating(cv, mapModeRect, bs / 2f, pressed == HIT_MAP_MODE ? pressBg : card);
        if (map.isPanned()) {
            drawNavArrow(cv, mapModeRect.centerX(), mapModeRect.centerY(), dp(20), accent);
        } else {
            drawCompass(cv, mapModeRect.centerX(), mapModeRect.centerY(), map.isNorthUp() ? 0f : -gauge.headingDeg(), fg, warn);
        }
        tmp.set(mapInRect.left, mapInRect.top, mapOutRect.right, mapOutRect.bottom);
        drawFloating(cv, tmp, bs / 2f, card);
        stroke.setColor(pressed == HIT_MAP_ZOOM_IN ? accent : fg);
        stroke.setStrokeWidth(dp(2.2f));
        float zx = mapInRect.centerX(), zy = mapInRect.centerY();
        cv.drawLine(zx - dp(8), zy, zx + dp(8), zy, stroke);
        cv.drawLine(zx, zy - dp(8), zx, zy + dp(8), stroke);
        stroke.setColor(pressed == HIT_MAP_ZOOM_OUT ? accent : fg);
        cv.drawLine(zx - dp(8), mapOutRect.centerY(), zx + dp(8), mapOutRect.centerY(), stroke);

        // 5. Floating media player (grows to 16:9 while a video plays) and AQI / weather card
        float cardH = dp(86), cardY = bottom - dp(20) - cardH;
        float vh = Math.min(rh * 0.50f, (rw - pad * 2) * 9f / 16f);
        videoCardRect.set(sx, bottom - dp(20) - vh, sx + vh * 16f / 9f, bottom - dp(20));
        if (video) {
            mediaCardRect.set(videoCardRect);
            wxCardRect.setEmpty();
        } else {
            float cardsW = rw - pad * 2 - gap;
            mediaCardRect.set(sx, cardY, sx + cardsW * 0.58f, cardY + cardH);
            wxCardRect.set(mediaCardRect.right + gap, cardY, right - pad, cardY + cardH);
            drawWeatherCard(cv, wxCardRect, rad, pressed == HIT_AQI_WX ? pressBg : card, divider, fg, sub, accent, warn);
        }
        drawShadow(cv, mediaCardRect, rad);
        drawTeslaMediaBar(cv, mediaCardRect, rad, card, pressBg, divider, fg, sub, accent);
        iconsCardRect.setEmpty();

        text.setTextAlign(Paint.Align.RIGHT);
        text.setTypeface(medFace);
        text.setTextSize(dp(9));
        text.setColor(sub);
        cv.drawText("© OpenStreetMap", right - dp(12), bottom - dp(6), text);
    }

    private void drawWeatherCard(Canvas cv, RectF r, float rad, int card, int divider, int fg, int sub, int accent, int warn) {
        drawFloating(cv, r, rad, card);
        float h = r.height();
        int aqiVal = wx.aqiNum, aqiColor = aqiColor(aqiVal);
        float midX = r.left + r.width() * 0.47f;
        cv.save();
        path.reset();
        path.addRoundRect(r, rad, rad, Path.Direction.CW);
        cv.clipPath(path);
        drawAqiBackdrop(cv, r.left, r.top, midX, r.bottom, aqiVal, aqiColor);
        drawWeatherBackdrop(cv, midX, r.top, r.right, r.bottom, wx.code, wx.envType);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(aqiColor);
        cv.drawRect(r.left, r.top, r.left + dp(4), r.bottom, paint);
        cv.restore();

        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(26));
        text.setColor(fg);
        cv.drawText(aqiVal >= 0 ? String.valueOf(aqiVal) : "--", r.left + dp(16), r.top + h * 0.52f, text);
        boolean hideIcon = wx.code == 45 || wx.code == 48;
        float tempX = midX + dp(12);
        if (!hideIcon) {
            drawWeatherIcon(cv, wx.code, tempX + dp(11), r.top + h * 0.40f, dp(22), accent);
            tempX += dp(30);
        }
        cv.drawText(wx.temp.isEmpty() ? "--°" : wx.temp, tempX, r.top + h * 0.52f, text);
        text.setTypeface(medFace);
        text.setTextSize(dp(11.5f));
        text.setColor(sub);
        drawEllipsis(cv, aqiLabel(aqiVal), r.left + dp(16), r.top + h * 0.77f, midX - r.left - dp(20));
        text.setColor(wx.alert.isEmpty() ? sub : warn);
        drawEllipsis(cv, !wx.alert.isEmpty() ? wx.alert : (wx.text.isEmpty() ? "No weather" : wx.text),
                midX + dp(12), r.top + h * 0.77f, r.right - midX - dp(20));
    }

    /** Cheap soft shadow: two translucent rounded rects, no blur layers. */
    private void drawShadow(Canvas cv, RectF r, float rad) {
        paint.setStyle(Paint.Style.FILL);
        for (int i = 3; i >= 1; i--) {
            paint.setColor(night ? 0x26000000 : 0x0D000000);
            cv.drawRoundRect(r.left - dp(i), r.top - dp(i) + dp(1.5f), r.right + dp(i), r.bottom + dp(i) + dp(1.5f), rad + dp(i), rad + dp(i), paint);
        }
    }

    private void drawFloating(Canvas cv, RectF r, float rad, int fill) {
        drawShadow(cv, r, rad);
        drawRound(cv, r, rad, fill);
    }

    private void drawShortcutChip(Canvas cv, RectF r, String label, int icon, int fill, int fg, int accent) {
        drawFloating(cv, r, r.height() / 2f, fill);
        text.setTypeface(boldFace);
        text.setTextSize(dp(13));
        text.setTextAlign(Paint.Align.LEFT);
        float sz = dp(16), x = r.centerX() - (sz + dp(6) + text.measureText(label)) / 2f;
        float ix = x + sz / 2f, iy = r.centerY();
        if (icon == 2) {
            drawPumpIcon(cv, ix, iy, sz, accent);
        } else {
            stroke.setColor(accent);
            stroke.setStrokeWidth(dp(1.8f));
            path.reset();
            if (icon == 0) {
                path.moveTo(ix - sz * 0.48f, iy);
                path.lineTo(ix, iy - sz * 0.44f);
                path.lineTo(ix + sz * 0.48f, iy);
                path.moveTo(ix - sz * 0.32f, iy - sz * 0.08f);
                path.lineTo(ix - sz * 0.32f, iy + sz * 0.42f);
                path.lineTo(ix + sz * 0.32f, iy + sz * 0.42f);
                path.lineTo(ix + sz * 0.32f, iy - sz * 0.08f);
            } else {
                path.addRoundRect(ix - sz * 0.46f, iy - sz * 0.20f, ix + sz * 0.46f, iy + sz * 0.42f, dp(2), dp(2), Path.Direction.CW);
                path.moveTo(ix - sz * 0.18f, iy - sz * 0.20f);
                path.lineTo(ix - sz * 0.18f, iy - sz * 0.42f);
                path.lineTo(ix + sz * 0.18f, iy - sz * 0.42f);
                path.lineTo(ix + sz * 0.18f, iy - sz * 0.20f);
            }
            cv.drawPath(path, stroke);
        }
        text.setColor(fg);
        cv.drawText(label, x + sz + dp(6), iy + dp(4.5f), text);
    }

    /** Next turn, distance and arrival time while a route is running. */
    private void drawRouteCard(Canvas cv, RectF r, float rad, int fill, int pill, int fg, int sub, int accent) {
        drawFloating(cv, r, rad, fill);
        RouteClient.Step s = RouteClient.nextStep();
        float x = r.left + dp(60), maxW = r.right - dp(12) - x, y1 = r.top + dp(26), y2 = r.top + dp(46), y3 = r.bottom - dp(18);
        drawTurnIcon(cv, r.left + dp(30), r.top + dp(32), s, accent);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(19));
        text.setColor(fg);
        if (s == null) {
            drawEllipsis(cv, "Finding route…", x, r.top + dp(38), maxW);
        } else {
            drawEllipsis(cv, (RouteClient.wrongWay() ? "" : RouteClient.distance(c, RouteClient.toStepM(s)) + "  ") + RouteClient.instruction(s), x, y1, maxW);
            text.setTypeface(medFace);
            text.setTextSize(dp(13));
            text.setColor(sub);
            drawEllipsis(cv, "arrive".equals(s.type) ? RouteClient.route().dest.name : s.road, x, y2, maxW);
        }
        routeEndRect.set(r.right - dp(70), r.bottom - dp(38), r.right - dp(8), r.bottom - dp(8));
        drawRound(cv, routeEndRect, dp(15), pressed == HIT_ROUTE_END ? accent : pill);
        text.setTypeface(boldFace);
        text.setTextSize(dp(13));
        text.setColor(fg);
        text.setTextAlign(Paint.Align.CENTER);
        cv.drawText("End", routeEndRect.centerX(), routeEndRect.centerY() + dp(4.5f), text);
        routeVoiceRect.set(routeEndRect.left - dp(44), routeEndRect.top - dp(4), routeEndRect.left - dp(4), r.bottom);
        boolean voice = Prefs.bool(c, Prefs.NAV_VOICE, true);
        float vx = routeVoiceRect.centerX() - dp(3), vy = routeEndRect.centerY();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(voice ? accent : sub);
        path.reset();
        path.moveTo(vx - dp(8), vy - dp(3.5f));
        path.lineTo(vx - dp(4), vy - dp(3.5f));
        path.lineTo(vx + dp(1.5f), vy - dp(8));
        path.lineTo(vx + dp(1.5f), vy + dp(8));
        path.lineTo(vx - dp(4), vy + dp(3.5f));
        path.lineTo(vx - dp(8), vy + dp(3.5f));
        path.close();
        cv.drawPath(path, paint);
        stroke.setColor(voice ? accent : sub);
        stroke.setStrokeWidth(dp(2));
        if (voice) {
            tmp.set(vx - dp(3), vy - dp(5), vx + dp(7), vy + dp(5));
            cv.drawArc(tmp, -50, 100, false, stroke);
            tmp.set(vx - dp(6), vy - dp(9), vx + dp(12), vy + dp(9));
            cv.drawArc(tmp, -48, 96, false, stroke);
        } else {
            cv.drawLine(vx + dp(5), vy - dp(4), vx + dp(12), vy + dp(4), stroke);
            cv.drawLine(vx + dp(12), vy - dp(4), vx + dp(5), vy + dp(4), stroke);
        }
        if (s == null) return;
        long min = Math.max(1, Math.round(RouteClient.remainingS() / 60));
        midNow.setTime(System.currentTimeMillis() + min * 60000L);
        text.setTextAlign(Paint.Align.LEFT);
        drawEllipsis(cv, (min >= 60 ? min / 60 + " h " + min % 60 + " min" : min + " min") + " · " + RouteClient.distance(c, RouteClient.remainingM())
                + " · " + (Prefs.bool(c, Prefs.CLOCK_24, true) ? midTime24 : midTime12).format(midNow), r.left + dp(16), y3, routeVoiceRect.left - r.left - dp(16));
    }

    private void drawTurnIcon(Canvas cv, float cx, float cy, RouteClient.Step s, int color) {
        String m = s == null ? "straight" : s.modifier;
        if (s == null || "arrive".equals(s.type)) {
            drawNavArrow(cv, cx, cy, dp(26), color);
            return;
        }
        float a = m.contains("left") ? -90 : m.contains("right") ? 90 : 0;
        if (m.startsWith("slight")) a /= 2f; else if (m.startsWith("sharp")) a *= 1.5f; else if ("uturn".equals(m)) a = 180;
        stroke.setColor(color);
        stroke.setStrokeWidth(dp(4));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        float len = dp(13), bx = cx - (float) Math.sin(Math.toRadians(a)) * len / 2f, by = a == 0 ? cy : cy - dp(2);
        path.reset();
        path.moveTo(bx, cy + dp(14));
        path.lineTo(bx, by);
        if (a == 180) {
            path.lineTo(bx, cy - dp(8));
            path.lineTo(bx - dp(11), cy - dp(8));
            bx -= dp(11);
            by = cy - dp(8);
        }
        float ex = bx + (float) Math.sin(Math.toRadians(a)) * len, ey = by - (float) Math.cos(Math.toRadians(a)) * len;
        path.lineTo(ex, ey);
        for (int k = -1; k <= 1; k += 2) {
            double t = Math.toRadians(a + 180 + k * 40);
            path.moveTo(ex, ey);
            path.lineTo(ex + (float) Math.sin(t) * dp(8), ey - (float) Math.cos(t) * dp(8));
        }
        cv.drawPath(path, stroke);
    }

    private void drawCompass(Canvas cv, float cx, float cy, float rot, int fg, int warn) {
        cv.save();
        cv.rotate(rot, cx, cy);
        paint.setStyle(Paint.Style.FILL);
        for (int k = -1; k <= 1; k += 2) {
            paint.setColor(k < 0 ? warn : fg);
            path.reset();
            path.moveTo(cx, cy + k * dp(13));
            path.lineTo(cx - dp(5), cy);
            path.lineTo(cx + dp(5), cy);
            path.close();
            cv.drawPath(path, paint);
        }
        cv.restore();
    }

    private void drawTeslaMediaBar(Canvas cv, RectF r, float rad, int card, int pressBg, int divider,
                                   int fg, int sub, int accent) {
        drawRound(cv, r, rad, card);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1));
        stroke.setColor(divider);
        cv.drawRoundRect(r, rad, rad, stroke);

        String title = media.title();
        String app = media.appLabel();
        boolean hasTrack = title != null && !title.trim().isEmpty();
        boolean showArt = Prefs.bool(c, Prefs.MEDIA_ART, true);
        Bitmap art = showArt ? media.art() : null;
        boolean videoMode = media.isVideoApp() && art != null;

        int titleCol = fg, subCol = sub, ctrlCol = fg;
        if (art != null && hasTrack) {
            cv.save();
            path.reset();
            path.addRoundRect(r, rad, rad, Path.Direction.CW);
            cv.clipPath(path);
            float bw = art.getWidth(), bh = art.getHeight();
            float scale = Math.max(r.width() / bw, r.height() / bh);
            float dw = bw * scale, dh = bh * scale;
            paint.setAlpha(videoMode ? 200 : (night ? 85 : 65));
            cv.drawBitmap(art, null, new RectF(r.centerX() - dw / 2f, r.centerY() - dh / 2f,
                    r.centerX() + dw / 2f, r.centerY() + dh / 2f), paint);
            paint.setAlpha(255);
            paint.setColor(videoMode ? 0x99000000 : (night ? 0xBB161619 : 0xCCFFFFFF));
            cv.drawRect(r, paint);
            cv.restore();
            if (videoMode) { titleCol = 0xFFFFFFFF; subCol = 0xFFD1D1D6; ctrlCol = 0xFFFFFFFF; }
        }

        // Right-side controls: [|<] [> / ||] [>|] + [YT]
        float vbW = dp(38), vbH = dp(32);
        mediaVideoBtnRect.set(r.right - dp(14) - vbW, r.centerY() - vbH / 2f, r.right - dp(14), r.centerY() + vbH / 2f);
        drawRound(cv, mediaVideoBtnRect, dp(8), pressed == HIT_MEDIA_VIDEO ? accent : (night ? 0xFF383B43 : 0xFFEAEAEF));
        drawVideoIcon(cv, mediaVideoBtnRect.centerX(), mediaVideoBtnRect.centerY(), dp(17),
                pressed == HIT_MEDIA_VIDEO ? 0xFFFFFFFF : accent);

        float ctrlW = dp(46);
        float ctrlRight = mediaVideoBtnRect.left - dp(10);
        for (int i = 2; i >= 0; i--) {
            float bx = ctrlRight - (3 - i) * ctrlW;
            mediaBtnRects[i].set(bx, r.top + dp(8), bx + ctrlW, r.bottom - dp(8));
            if (pressed == HIT_MEDIA_PREV + i) {
                drawRound(cv, mediaBtnRects[i], dp(8), videoMode ? 0x55000000 : pressBg);
            }
        }
        drawPrevIcon(cv, mediaBtnRects[0].centerX(), mediaBtnRects[0].centerY(), dp(20), ctrlCol);
        if (media.isPlaying()) drawPauseIcon(cv, mediaBtnRects[1].centerX(), mediaBtnRects[1].centerY(), dp(26), ctrlCol);
        else drawPlayIcon(cv, mediaBtnRects[1].centerX(), mediaBtnRects[1].centerY(), dp(26), ctrlCol);
        drawNextIcon(cv, mediaBtnRects[2].centerX(), mediaBtnRects[2].centerY(), dp(20), ctrlCol);

        // Left-side title & subtitle
        float textMax = mediaBtnRects[0].left - (r.left + dp(20)) - dp(8);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(18));
        text.setColor(titleCol);
        drawEllipsis(cv, hasTrack ? title : (media.hasPermission() ? "Nothing playing" : "Media"),
                r.left + dp(20), r.centerY() - dp(3), textMax);
        text.setTypeface(medFace);
        text.setTextSize(dp(12));
        text.setColor(subCol);
        String subLine = hasTrack
                ? (app != null ? (videoMode ? "Video · " + app : app) : (media.artist() == null ? "" : media.artist()))
                : (media.hasPermission() ? "Tap play or video icon" : "Grant song access in Settings");
        drawEllipsis(cv, subLine, r.left + dp(20), r.centerY() + dp(16), textMax);
    }

    private void drawTeslaDock(Canvas cv, RectF r, int bg, int card, int pressBg, int divider,
                               int fg, int sub, int accent, int warn) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(col(0xFFF7F8FA, 0xFF101114));
        cv.drawRect(r, paint);
        paint.setColor(divider);
        cv.drawRect(r.left, r.top, r.right, r.top + dp(1), paint);

        float cellW = r.width() / DOCK_COUNT;
        float iconSz = dp(22);
        boolean muted = actions.isMuted();
        String[] labels = {"Settings", "Maps", "Videos", "Music", "Radio", "BT", night ? "Light" : "Dark", muted ? "Muted" : "Mute", "Apps"};

        for (int i = 0; i < DOCK_COUNT; i++) {
            float cx = r.left + i * cellW + cellW / 2f;
            float cy = r.top + r.height() * 0.40f;
            float x0 = r.left + i * cellW;
            RectF slot;
            int hitId;
            if (i == 0) { slot = dockSettingsRect; hitId = HIT_DOCK_SETTINGS; }
            else if (i == 1) { slot = dockMapsRect; hitId = HIT_DOCK_MAPS; }
            else if (i == 7) { slot = muteRect; hitId = HIT_MUTE; }
            else if (i == 8) { slot = iconRects[5]; hitId = HIT_ICON_BASE + 5; }
            else {
                int q = i - 2; // 2->0(Videos), 3->1(Music), 4->2(Radio), 5->3(BT), 6->4(Theme)
                slot = iconRects[q];
                hitId = HIT_ICON_BASE + q;
            }
            slot.set(x0, r.top, x0 + cellW, r.bottom);
            if (pressed == hitId) {
                tmp.set(x0 + dp(4), r.top + dp(5), x0 + cellW - dp(4), r.bottom - dp(5));
                drawRound(cv, tmp, dp(10), pressBg);
            }
            int icCol = (i == 7 && muted) ? warn : fg;
            int tile = i == 1 ? accent : (i == 2 ? 0xFFE82127 : (i == 3 ? 0xFF1DB954 : (i == 4 ? 0xFFF08A24 : (i == 5 ? 0xFF2F7BF6 : 0))));
            if (tile != 0) { // app shortcuts get a coloured tile, controls stay monochrome
                float half = dp(16);
                tmp.set(cx - half, cy - half, cx + half, cy + half);
                drawRound(cv, tmp, dp(8), tile);
                icCol = 0xFFFFFFFF;
            }
            float isz = tile != 0 ? dp(18) : iconSz;
            switch (i) {
                case 0: drawCarIcon(cv, cx, cy, dp(28), icCol); break;
                case 1: drawNavArrow(cv, cx, cy, isz, icCol); break;
                case 2: drawVideoIcon(cv, cx, cy, isz, icCol); break;
                case 3: drawMusicIcon(cv, cx, cy, isz, icCol); break;
                case 4: drawRadioIcon(cv, cx, cy, isz, icCol); break;
                case 5: drawBluetoothIcon(cv, cx, cy, isz, icCol); break;
                case 6: if (night) drawSunIcon(cv, cx, cy, isz, icCol); else drawMoonIcon(cv, cx, cy, isz, icCol); break;
                case 7: drawSpeakerIcon(cv, cx, cy, isz, icCol, muted); break;
                case 8: drawAppsGridIcon(cv, cx, cy, isz, icCol); break;
            }
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(medFace);
            text.setTextSize(dp(9.5f));
            text.setColor((i == 7 && muted) ? warn : sub);
            cv.drawText(labels[i], cx, r.bottom - dp(6), text);
        }
    }

    /** Tesla-style "car controls" glyph (front view). */
    private void drawCarIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(dp(1.9f));
        path.reset();
        path.moveTo(cx - sz * 0.42f, cy + sz * 0.02f);
        path.lineTo(cx - sz * 0.28f, cy - sz * 0.28f);
        path.lineTo(cx + sz * 0.28f, cy - sz * 0.28f);
        path.lineTo(cx + sz * 0.42f, cy + sz * 0.02f);
        path.lineTo(cx + sz * 0.42f, cy + sz * 0.32f);
        path.lineTo(cx - sz * 0.42f, cy + sz * 0.32f);
        path.close();
        path.moveTo(cx - sz * 0.42f, cy + sz * 0.02f);
        path.lineTo(cx + sz * 0.42f, cy + sz * 0.02f);
        cv.drawPath(path, stroke);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        cv.drawCircle(cx - sz * 0.26f, cy + sz * 0.17f, dp(1.8f), paint);
        cv.drawCircle(cx + sz * 0.26f, cy + sz * 0.17f, dp(1.8f), paint);
    }

    private void drawSlidersIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(dp(1.8f));
        float hw = sz * 0.44f;
        float[] ys = {cy - sz * 0.28f, cy, cy + sz * 0.28f};
        float[] xs = {cx - sz * 0.14f, cx + sz * 0.18f, cx - sz * 0.06f};
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        for (int i = 0; i < 3; i++) {
            cv.drawLine(cx - hw, ys[i], cx + hw, ys[i], stroke);
            cv.drawCircle(xs[i], ys[i], dp(2.8f), paint);
        }
    }

    private void drawGauge(Canvas cv, int card, int divider, int fg, int sub, int accent,
                           int litDot, int unlitDot, int warn) {
        boolean mph = "mph".equals(Prefs.str(c, Prefs.UNITS, "kmh"));
        gauge.draw(cv, gaugeRect, trip.displaySpeedKmh(), Prefs.effectiveSpeedLimit(c),
                mph, night, trip, card, divider, fg, sub, accent, litDot, unlitDot, warn,
                actions.isRouteActive(), actions.bearingDeg(), vehicle.state().gear, actions.isGearVoiceEnabled());
    }

    private void drawMiddleColumn(Canvas cv, float x, float y, float w, float h, float gap,
                                  int card, int pressBg, int divider, int fg, int sub, int accent, int warn) {
        float availH = h - gap * 3;
        float mapH = availH * 0.36f;
        float dtH  = availH * 0.17f;
        float wxH  = availH * 0.31f;
        float utilH = availH - mapH - dtH - wxH;

        // 1. Map / Work / Home
        mapCardRect.set(x, y, x + w, y + mapH);
        drawRound(cv, mapCardRect, dp(22), card);
        float splitY = mapCardRect.top + mapH * 0.64f;
        mapTopRect.set(x, y, x + w, splitY);
        workRect.set(x, splitY, x + w / 2f, mapCardRect.bottom);
        homeRect.set(x + w / 2f, splitY, x + w, mapCardRect.bottom);

        if (pressed == HIT_MAP) drawRoundTop(cv, mapTopRect, dp(22), pressBg);
        if (pressed == HIT_WORK) drawRoundBottomLeft(cv, workRect, dp(22), pressBg);
        if (pressed == HIT_HOME) drawRoundBottomRight(cv, homeRect, dp(22), pressBg);

        // Dividers
        paint.setColor(divider);
        paint.setStrokeWidth(dp(1));
        cv.drawLine(mapCardRect.left, splitY, mapCardRect.right, splitY, paint);
        cv.drawLine(mapCardRect.centerX(), splitY, mapCardRect.centerX(), mapCardRect.bottom, paint);

        // Map title + subtitle
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(28), Math.min(dp(50), mapTopRect.height() * 0.44f)));
        text.setColor(fg);
        cv.drawText("Map", mapTopRect.left + dp(20), mapTopRect.top + mapTopRect.height() * 0.56f, text);

        String mapsName = tiles[Apps.MAPS] != null ? tiles[Apps.MAPS].label : "Google Maps";
        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(12), Math.min(dp(16), mapTopRect.height() * 0.14f)));
        text.setColor(sub);
        drawEllipsis(cv, "Open " + mapsName, mapTopRect.left + dp(20),
                mapTopRect.top + mapTopRect.height() * 0.80f, mapTopRect.width() - dp(90));

        // Navigation arrow icon on right
        float navSz = Math.min(dp(44), mapTopRect.height() * 0.46f);
        drawNavArrow(cv, mapTopRect.right - dp(22) - navSz * 0.5f, mapTopRect.centerY() + dp(2), navSz, accent);

        // Work / Home labels
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(15), Math.min(dp(21), workRect.height() * 0.36f)));
        text.setColor(fg);
        cv.drawText("Work", workRect.centerX(), workRect.centerY() + text.getTextSize() * 0.34f, text);
        cv.drawText("Home", homeRect.centerX(), homeRect.centerY() + text.getTextSize() * 0.34f, text);

        // 2. Date & Time card (same height as AQI & Weather card)
        float dty = mapCardRect.bottom + gap;
        dateTimeCardRect.set(x, dty, x + w, dty + dtH);
        drawRound(cv, dateTimeCardRect, dp(22), pressed == HIT_DATETIME ? pressBg : card);

        long clockMs = System.currentTimeMillis();
        if (Prefs.bool(c, Prefs.GPS_CLOCK, false) && trip.hasFix() && trip.locationTime() > 0) {
            clockMs = trip.locationTime();
        }
        midNow.setTime(clockMs);
        String timeStr = (Prefs.bool(c, Prefs.CLOCK_24, true) ? midTime24 : midTime12).format(midNow);
        String dayStr = midDayFmt.format(midNow);
        String dateStr = midDateFmt.format(midNow);

        float dtMidX = dateTimeCardRect.left + dateTimeCardRect.width() * 0.48f;
        paint.setColor(divider);
        paint.setStrokeWidth(dp(1));
        cv.drawLine(dtMidX, dateTimeCardRect.top + dp(12), dtMidX, dateTimeCardRect.bottom - dp(12), paint);

        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        float maxTimeW = dtMidX - dateTimeCardRect.left - dp(28);
        float tSize = Math.max(dp(18), Math.min(dp(34), dtH * 0.42f));
        text.setTextSize(tSize);
        float tw = text.measureText(timeStr);
        if (tw > maxTimeW && tw > 0f) {
            tSize = Math.max(dp(14), tSize * (maxTimeW / tw));
            text.setTextSize(tSize);
        }
        text.setColor(fg);
        cv.drawText(timeStr, dateTimeCardRect.left + dp(18),
                dateTimeCardRect.centerY() + tSize * 0.35f, text);

        float dtRightX = dtMidX + dp(16);
        float dtRightMax = dateTimeCardRect.right - dp(14) - dtRightX;
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(13), Math.min(dp(18), dtH * 0.22f)));
        text.setColor(fg);
        drawEllipsis(cv, dayStr, dtRightX, dateTimeCardRect.top + dtH * 0.46f, dtRightMax);
        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(11), Math.min(dp(15), dtH * 0.17f)));
        text.setColor(sub);
        drawEllipsis(cv, dateStr, dtRightX, dateTimeCardRect.top + dtH * 0.74f, dtRightMax);

        // 3. AQI & Weather card (expanded, with real-world weather & AQI atmosphere scene)
        float wy = dateTimeCardRect.bottom + gap;
        wxCardRect.set(x, wy, x + w, wy + wxH);
        drawRound(cv, wxCardRect, dp(22), pressed == HIT_AQI_WX ? pressBg : card);

        int aqiVal = wx.aqiNum;
        int aqiColor = aqiColor(aqiVal);
        float wxMidX = wxCardRect.left + wxCardRect.width() * 0.48f;
        cv.save();
        path.reset();
        path.addRoundRect(wxCardRect, dp(22), dp(22), Path.Direction.CW);
        cv.clipPath(path);
        drawAqiBackdrop(cv, wxCardRect.left, wxCardRect.top, wxMidX, wxCardRect.bottom, aqiVal, aqiColor);
        drawWeatherBackdrop(cv, wxMidX, wxCardRect.top, wxCardRect.right, wxCardRect.bottom, wx.code, wx.envType);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(aqiColor);
        cv.drawRect(wxCardRect.left, wxCardRect.top, wxCardRect.left + dp(8), wxCardRect.bottom, paint);
        cv.restore();

        // Vertical divider
        paint.setColor(divider);
        paint.setStrokeWidth(dp(1));
        cv.drawLine(wxMidX, wxCardRect.top + dp(12), wxMidX, wxCardRect.bottom - dp(12), paint);

        // Left: AQI
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(24), Math.min(dp(40), wxH * 0.34f)));
        text.setColor(fg);
        String aqiStr = aqiVal >= 0 ? String.valueOf(aqiVal) : "--";
        cv.drawText(aqiStr, wxCardRect.left + dp(20), wxCardRect.top + wxH * 0.52f, text);
        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(11), Math.min(dp(14), wxH * 0.12f)));
        text.setColor(sub);
        drawEllipsis(cv, aqiLabel(aqiVal), wxCardRect.left + dp(20), wxCardRect.top + wxH * 0.74f,
                wxMidX - wxCardRect.left - dp(26));

        // Right: Weather icon (skip 3-bar fog icon) + Temp + Description
        boolean hideWxIcon = (wx.code == 45 || wx.code == 48);
        float wIconSz = Math.min(dp(34), wxH * 0.30f);
        float wIconCx = wxMidX + dp(28);
        if (!hideWxIcon) drawWeatherIcon(cv, wx.code, wIconCx, wxCardRect.centerY(), wIconSz, accent);
        float wTextX = hideWxIcon ? (wxMidX + dp(18)) : (wIconCx + wIconSz * 0.72f);
        float wTextMax = wxCardRect.right - dp(12) - wTextX;

        // Location name in top-right corner of weather card
        String place = (wx.place == null) ? "" : wx.place.trim();
        if (!place.isEmpty()) {
            text.setTextAlign(Paint.Align.RIGHT);
            text.setTypeface(medFace);
            text.setTextSize(Math.max(dp(9), Math.min(dp(12), wxH * 0.10f)));
            text.setColor(sub);
            drawEllipsisRight(cv, place, wxCardRect.right - dp(12), wxCardRect.top + dp(14), wxCardRect.right - wxMidX - dp(20));
            text.setTextAlign(Paint.Align.LEFT);
        }

        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(22), Math.min(dp(36), wxH * 0.32f)));
        text.setColor(fg);
        cv.drawText(wx.temp.isEmpty() ? "--°" : wx.temp, wTextX, wxCardRect.top + wxH * 0.51f, text);
        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(11), Math.min(dp(14), wxH * 0.12f)));
        text.setColor(wx.alert.isEmpty() ? sub : warn);
        String wxDesc = !wx.alert.isEmpty() ? wx.alert : (wx.text.isEmpty() ? "No weather" : wx.text);
        drawEllipsis(cv, wxDesc, wTextX, wxCardRect.top + wxH * 0.74f, wTextMax);

        // 4. Utility card (Fuel station only — Parking timer removed)
        float uy = wxCardRect.bottom + gap;
        utilCardRect.set(x, uy, x + w, uy + utilH);
        drawRound(cv, utilCardRect, dp(22), pressed == HIT_UTIL_BOT ? pressBg : card);
        utilTopRect.setEmpty();
        utilBotRect.set(utilCardRect);
        drawUtilRow(cv, utilBotRect, "Fuel station", "Nearest on the map", fg, sub, accent, 1);
    }

    private void drawAqiBackdrop(Canvas cv, float l, float t, float r, float b, int aqi, int aqiColor) {
        if (aqi < 0) return;
        float w = r - l, h = b - t;
        int rgb = aqiColor & 0x00FFFFFF;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(l, t, r, b,
                new int[]{(0x42 << 24) | rgb, (0x1A << 24) | rgb, (0x06 << 24) | rgb},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(l, t, r, b, paint);
        paint.setShader(null);
        if (aqi > 100) {
            // Soft radial smog plumes (no hard pill edges) + fine airborne dust specks
            int plumeA = aqi > 150 ? 0x3C : 0x24;
            float r1 = Math.max(w, h) * 0.55f;
            paint.setShader(new RadialGradient(l + w * 0.68f, t + h * 0.30f, r1,
                    (plumeA << 24) | rgb, 0x00000000, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.68f, t + h * 0.30f, r1, paint);
            paint.setShader(new RadialGradient(l + w * 0.35f, t + h * 0.85f, r1 * 0.85f,
                    (plumeA << 24) | rgb, 0x00000000, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.35f, t + h * 0.85f, r1 * 0.85f, paint);
            paint.setShader(null);
            if (aqi > 150) {
                paint.setColor((0x55 << 24) | rgb);
                float[][] pts = {{0.62f, 0.18f}, {0.78f, 0.28f}, {0.88f, 0.20f},
                        {0.70f, 0.48f}, {0.85f, 0.58f}, {0.66f, 0.78f}, {0.90f, 0.82f}};
                for (int i = 0; i < pts.length; i++) {
                    cv.drawCircle(l + w * pts[i][0], t + h * pts[i][1], dp((i % 2 == 0) ? 1.8f : 1.1f), paint);
                }
            }
        }
    }

    private void drawWeatherBackdrop(Canvas cv, float l, float t, float r, float b, int code, int envType) {
        float w = r - l, h = b - t;
        paint.setStyle(Paint.Style.FILL);
        if (code == 0 || code < 0) {
            int topC = night ? 0x44102040 : 0x384FC3F7;
            int botC = night ? 0x10182848 : 0x12FFE082;
            paint.setShader(new LinearGradient(l, t, r, b, topC, botC, Shader.TileMode.CLAMP));
            cv.drawRect(l, t, r, b, paint);
            float gr = Math.max(w, h) * 0.58f;
            float gx = r - w * 0.16f, gy = t + h * 0.24f;
            paint.setShader(new RadialGradient(gx, gy, gr,
                    night ? 0x4464D2FF : 0x55FFD60A, 0x00000000, Shader.TileMode.CLAMP));
            cv.drawCircle(gx, gy, gr, paint);
            paint.setShader(null);
            if (night) {
                paint.setColor(0x99FFFFFF);
                float[][] stars = {{0.28f, 0.18f}, {0.48f, 0.14f}, {0.64f, 0.28f}, {0.82f, 0.16f}, {0.72f, 0.44f}};
                for (float[] s : stars) cv.drawCircle(l + w * s[0], t + h * s[1], dp(1.2f), paint);
            }
            drawEnvHorizon(cv, l, t, r, b, envType);
        } else if (code == 45 || code == 48) {
            // Real outdoor fog: cool slate-grey misty sky + visible trees/city/cars + soft mist clouds in light & dark mode
            paint.setShader(new LinearGradient(l, t, l, b,
                    night ? new int[]{0x77263238, 0x99546E7A, 0xBB90A4AE}
                          : new int[]{0x7790A4AE, 0x88B0BEC5, 0x99CFD8DC},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(l, t, r, b, paint);
            paint.setShader(null);
            drawEnvHorizon(cv, l, t, r, b, envType);
            // Low-lying fog veil + soft radial mist plumes so dark mode clearly feels foggy too
            paint.setShader(new LinearGradient(l, t + h * 0.35f, l, b,
                    night ? 0x0078909C : 0x00ECEFF1,
                    night ? 0xCCB0BEC5 : 0xCCF5F7F8,
                    Shader.TileMode.CLAMP));
            cv.drawRect(l, t + h * 0.35f, r, b, paint);
            int mistPuff = night ? 0x55CFD8DC : 0x66FFFFFF;
            float mr = Math.max(w, h) * 0.45f;
            paint.setShader(new RadialGradient(l + w * 0.32f, t + h * 0.58f, mr, mistPuff, 0x00FFFFFF, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.32f, t + h * 0.58f, mr, paint);
            paint.setShader(new RadialGradient(l + w * 0.78f, t + h * 0.68f, mr, mistPuff, 0x00FFFFFF, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.78f, t + h * 0.68f, mr, paint);
            paint.setShader(null);
        } else if ((code >= 71 && code <= 77) || code == 85 || code == 86) {
            paint.setShader(new LinearGradient(l, t, l, b,
                    night ? 0x401E2A3A : 0x3A90CAF9, night ? 0x28455A64 : 0x55E3F2FD, Shader.TileMode.CLAMP));
            cv.drawRect(l, t, r, b, paint);
            paint.setShader(null);
            drawEnvHorizon(cv, l, t, r, b, envType);
            float dr = Math.max(w, h) * 0.65f;
            paint.setShader(new RadialGradient(l + w * 0.5f, b + h * 0.12f, dr,
                    night ? 0x40CFE8FC : 0x88FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.5f, b + h * 0.12f, dr, paint);
            paint.setShader(null);
            float[][] flakes = {{0.22f, 0.20f, 4.5f}, {0.42f, 0.14f, 3.2f}, {0.64f, 0.22f, 5.0f},
                    {0.84f, 0.16f, 3.8f}, {0.52f, 0.42f, 4.2f}, {0.78f, 0.48f, 5.2f},
                    {0.30f, 0.68f, 3.6f}, {0.68f, 0.74f, 4.4f}, {0.90f, 0.66f, 3.4f}};
            stroke.setColor(night ? 0xBBFFFFFF : 0xEEFFFFFF);
            stroke.setStrokeWidth(dp(1.2f));
            for (float[] f : flakes) {
                float fx = l + w * f[0], fy = t + h * f[1], fr = dp(f[2]);
                for (int k = 0; k < 3; k++) {
                    double a = k * Math.PI / 3.0;
                    float dx = (float) Math.cos(a) * fr, dy = (float) Math.sin(a) * fr;
                    cv.drawLine(fx - dx, fy - dy, fx + dx, fy + dy, stroke);
                }
            }
        } else if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82) || code >= 95) {
            paint.setShader(new LinearGradient(l, t, l, b,
                    code >= 95 ? (night ? 0x551A1E2E : 0x4837474F) : (night ? 0x44102A43 : 0x38546E7A),
                    night ? 0x18102030 : 0x1490CAF9, Shader.TileMode.CLAMP));
            cv.drawRect(l, t, r, b, paint);
            paint.setShader(null);
            drawEnvHorizon(cv, l, t, r, b, envType);
            float cr = Math.max(w, h) * 0.48f;
            paint.setShader(new RadialGradient(l + w * 0.62f, t + h * 0.05f, cr,
                    night ? 0x443A4252 : 0x48455A64, 0x00000000, Shader.TileMode.CLAMP));
            cv.drawCircle(l + w * 0.62f, t + h * 0.05f, cr, paint);
            paint.setShader(null);
            stroke.setColor(night ? 0x7764D2FF : 0x77007AFF);
            stroke.setStrokeWidth(dp(1.5f));
            float[][] drops = {{0.24f, 0.16f}, {0.38f, 0.28f}, {0.54f, 0.14f}, {0.68f, 0.26f},
                    {0.84f, 0.18f}, {0.46f, 0.54f}, {0.64f, 0.62f}, {0.80f, 0.52f}, {0.90f, 0.72f}};
            for (float[] d : drops) {
                float sx = l + w * d[0], sy = t + h * d[1];
                cv.drawLine(sx, sy, sx - dp(4.5f), sy + dp(13), stroke);
            }
            if (code >= 95) {
                paint.setColor(0x88FFD60A);
                path.reset();
                path.moveTo(r - w * 0.18f, t + h * 0.10f);
                path.lineTo(r - w * 0.25f, t + h * 0.34f);
                path.lineTo(r - w * 0.17f, t + h * 0.34f);
                path.lineTo(r - w * 0.23f, t + h * 0.58f);
                path.lineTo(r - w * 0.11f, t + h * 0.28f);
                path.lineTo(r - w * 0.19f, t + h * 0.28f);
                path.close();
                cv.drawPath(path, paint);
            }
        } else {
            paint.setShader(new LinearGradient(l, t, l, b,
                    night ? 0x34242C3A : 0x2E78909C, 0x08000000, Shader.TileMode.CLAMP));
            cv.drawRect(l, t, r, b, paint);
            paint.setShader(null);
            drawEnvHorizon(cv, l, t, r, b, envType);
            int cloudC = night ? 0x349EA7B3 : 0x66FFFFFF;
            float[][] puffs = {{0.68f, 0.22f, 0.32f}, {0.82f, 0.18f, 0.36f}, {0.92f, 0.28f, 0.28f}};
            for (float[] pf : puffs) {
                float pr = Math.max(w, h) * pf[2];
                paint.setShader(new RadialGradient(l + w * pf[0], t + h * pf[1], pr,
                        cloudC, 0x00FFFFFF, Shader.TileMode.CLAMP));
                cv.drawCircle(l + w * pf[0], t + h * pf[1], pr, paint);
            }
            paint.setShader(null);
        }
    }

    /** Renders real location-based environment silhouettes (trees, city buildings, highway + cars) along the horizon. */
    private void drawEnvHorizon(Canvas cv, float l, float t, float r, float b, int envType) {
        float w = r - l, h = b - t;
        int sil = night ? 0x38B0BEC5 : 0x3437474F;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(sil);
        if (envType == WeatherClient.ENV_CITY) {
            float[][] blds = {{0.52f, 0.30f, 0.10f}, {0.63f, 0.40f, 0.09f}, {0.73f, 0.24f, 0.11f},
                    {0.85f, 0.36f, 0.10f}, {0.38f, 0.20f, 0.11f}};
            for (float[] bd : blds) {
                float bx = l + w * bd[0], bw = w * bd[2], bh = h * bd[1];
                cv.drawRect(bx, b - bh, bx + bw, b, paint);
            }
            drawTinyCar(cv, l + w * 0.68f, b - dp(5), dp(16), night ? 0x55FFD60A : 0x551C1C1E);
        } else if (envType == WeatherClient.ENV_HIGHWAY) {
            cv.drawRect(l, b - dp(6), r, b, paint);
            drawTinyTree(cv, l + w * 0.56f, b - dp(5), dp(18), sil);
            drawTinyTree(cv, l + w * 0.88f, b - dp(5), dp(22), sil);
            drawTinyCar(cv, l + w * 0.66f, b - dp(7), dp(17), night ? 0x55FF453A : 0x551C1C1E);
            drawTinyCar(cv, l + w * 0.80f, b - dp(7), dp(14), night ? 0x55FFFFFF : 0x441C1C1E);
        } else {
            float[][] tr = {{0.46f, 22f}, {0.56f, 30f}, {0.67f, 20f}, {0.78f, 28f}, {0.89f, 24f}};
            for (float[] tree : tr) drawTinyTree(cv, l + w * tree[0], b - dp(2), dp(tree[1]), sil);
        }
    }

    private void drawTinyTree(Canvas cv, float cx, float baseY, float th, int color) {
        paint.setColor(color);
        cv.drawRect(cx - dp(1.2f), baseY - th * 0.3f, cx + dp(1.2f), baseY, paint);
        path.reset();
        path.moveTo(cx, baseY - th);
        path.lineTo(cx - th * 0.36f, baseY - th * 0.25f);
        path.lineTo(cx + th * 0.36f, baseY - th * 0.25f);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawTinyCar(Canvas cv, float cx, float baseY, float cw, int color) {
        paint.setColor(color);
        float ch = cw * 0.36f;
        tmp.set(cx - cw * 0.5f, baseY - ch, cx + cw * 0.5f, baseY);
        cv.drawRoundRect(tmp, dp(2), dp(2), paint);
        cv.drawRoundRect(new RectF(cx - cw * 0.28f, baseY - ch * 1.65f, cx + cw * 0.24f, baseY - ch * 0.7f), dp(2), dp(2), paint);
    }

    private void drawUtilRow(Canvas cv, RectF r, String title, String subtitle,
                             int fg, int sub, int accent, int iconType) {
        float iconSz = Math.min(dp(28), r.height() * 0.42f);
        float iconCx = r.right - dp(20) - iconSz * 0.5f;
        float textMax = iconCx - iconSz * 0.7f - (r.left + dp(18));

        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(14), Math.min(dp(20), r.height() * 0.27f)));
        text.setColor(fg);
        drawEllipsis(cv, title, r.left + dp(18), r.top + r.height() * 0.46f, textMax);

        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(10), Math.min(dp(13), r.height() * 0.17f)));
        text.setColor(sub);
        drawEllipsis(cv, subtitle, r.left + dp(18), r.top + r.height() * 0.74f, textMax);

        if (iconType == 0) drawClockIcon(cv, iconCx, r.centerY(), iconSz, accent);
        else if (iconType == 1) drawPumpIcon(cv, iconCx, r.centerY(), iconSz, accent);
        else drawParkIcon(cv, iconCx, r.centerY(), iconSz, accent);
    }

    private void notifyVideoBounds() {}
    RectF mediaCardBounds() { return new RectF(videoCardRect); }
    RectF mapCardBounds() { return new RectF(mapCardRect); }
    boolean isOverlayOpen() { return drawerOpen; }

    private void drawMediaCard(Canvas cv, RectF r, int card, int pressBg, int fg, int sub, int accent) {
        drawRound(cv, r, dp(22), card);
        String title = media.title();
        String app = media.appLabel();
        boolean hasTrack = title != null && !title.trim().isEmpty();
        boolean showArt = Prefs.bool(c, Prefs.MEDIA_ART, true);
        Bitmap art = showArt ? media.art() : null;
        boolean videoMode = media.isVideoApp() && art != null;
        boolean hasBackdrop = art != null && hasTrack;

        int titleCol = fg;
        int subCol = sub;
        int ctrlCol = accent;

        if (hasBackdrop) {
            // Draw video thumbnail / album artwork center-cropped inside the rounded media card
            cv.save();
            path.reset();
            path.addRoundRect(r, dp(22), dp(22), Path.Direction.CW);
            cv.clipPath(path);

            float bw = art.getWidth(), bh = art.getHeight();
            float scale = Math.max(r.width() / bw, r.height() / bh);
            float dw = bw * scale, dh = bh * scale;
            float left = r.centerX() - dw / 2f;
            float top = r.centerY() - dh / 2f;
            paint.setAlpha(videoMode ? 235 : (night ? 105 : 90));
            cv.drawBitmap(art, null, new RectF(left, top, left + dw, top + dh), paint);
            paint.setAlpha(255);

            // Cached scrim shader so title and controls remain crisp with zero per-frame allocation
            String sk = Math.round(r.top) + "|" + Math.round(r.bottom) + "|" + videoMode + "|" + night;
            if (mediaScrim == null || !sk.equals(mediaScrimKey)) {
                mediaScrimKey = sk;
                mediaScrim = new android.graphics.LinearGradient(
                        0, r.top, 0, r.bottom,
                        new int[]{videoMode ? 0xB8000000 : (night ? 0xCC1C1C1E : 0xD0FFFFFF),
                                videoMode ? 0x55000000 : (night ? 0xAA1C1C1E : 0xBBF2F2F7),
                                videoMode ? 0xD4000000 : (night ? 0xE61C1C1E : 0xE8FFFFFF)},
                        new float[]{0f, 0.45f, 1f}, android.graphics.Shader.TileMode.CLAMP);
            }
            paint.setShader(mediaScrim);
            cv.drawRect(r, paint);
            paint.setShader(null);
            cv.restore();

            if (videoMode) {
                titleCol = 0xFFFFFFFF;
                subCol = 0xFFD1D1D6;
                ctrlCol = col(0xFF3E6AE1, 0xFF5B86F5);
            }
        }

        // Small top-right button to launch live in-card YouTube player
        float vbW = dp(42), vbH = dp(28);
        mediaVideoBtnRect.set(r.right - dp(14) - vbW, r.top + dp(12), r.right - dp(14), r.top + dp(12) + vbH);
        drawRound(cv, mediaVideoBtnRect, dp(8), pressed == HIT_MEDIA_VIDEO ? ctrlCol : (videoMode ? 0x88000000 : pressBg));
        drawVideoIcon(cv, mediaVideoBtnRect.centerX(), mediaVideoBtnRect.centerY(), dp(18),
                pressed == HIT_MEDIA_VIDEO ? card : ctrlCol);

        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(17), Math.min(dp(24), r.height() * 0.14f)));
        text.setColor(titleCol);
        String topLine = hasTrack ? title : (media.hasPermission() ? "Nothing playing" : "Music player");
        drawEllipsis(cv, topLine, r.left + dp(18), r.top + dp(34), r.width() - dp(36) - vbW - dp(8));

        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(12), Math.min(dp(15), r.height() * 0.085f)));
        text.setColor(subCol);
        String subLine;
        if (hasTrack) {
            if (videoMode) {
                subLine = (app != null ? "Video · " + app : "Video");
            } else {
                subLine = app != null ? "Playing in " + app : (media.artist() == null ? "" : media.artist());
            }
        } else {
            subLine = media.hasPermission() ? "Tap play or video icon" : "Grant song access in Settings";
        }
        drawEllipsis(cv, subLine, r.left + dp(18), r.top + dp(56), r.width() - dp(36));

        // 3 large evenly spaced controls: Prev |<, Play/Pause, Next >|
        float ctrlTop = r.top + r.height() * 0.44f;
        float ctrlH = r.bottom - dp(12) - ctrlTop;
        float btnW = (r.width() - dp(24)) / 3f;
        for (int i = 0; i < 3; i++) {
            float bx = r.left + dp(12) + i * btnW;
            mediaBtnRects[i].set(bx, ctrlTop, bx + btnW, ctrlTop + ctrlH);
            if (pressed == HIT_MEDIA_PREV + i) {
                drawRound(cv, mediaBtnRects[i], dp(12), videoMode ? 0x55000000 : pressBg);
            }
        }

        float smallSz = Math.min(dp(30), Math.min(btnW * 0.34f, ctrlH * 0.36f));
        float playSz  = Math.min(dp(42), Math.min(btnW * 0.46f, ctrlH * 0.48f));

        drawPrevIcon(cv, mediaBtnRects[0].centerX(), mediaBtnRects[0].centerY(), smallSz, ctrlCol);
        if (media.isPlaying()) {
            drawPauseIcon(cv, mediaBtnRects[1].centerX(), mediaBtnRects[1].centerY(), playSz, ctrlCol);
        } else {
            drawPlayIcon(cv, mediaBtnRects[1].centerX(), mediaBtnRects[1].centerY(), playSz, ctrlCol);
        }
        drawNextIcon(cv, mediaBtnRects[2].centerX(), mediaBtnRects[2].centerY(), smallSz, ctrlCol);
    }

    private void drawMuteCard(Canvas cv, RectF r, int card, int pressBg, int fg, int accent, int warn) {
        boolean muted = actions.isMuted();
        drawRound(cv, r, dp(22), pressed == HIT_MUTE ? pressBg : card);
        float iconSz = Math.min(dp(28), r.height() * 0.38f);
        String label = muted ? "Muted" : "Mute";
        text.setTypeface(boldFace);
        text.setTextSize(Math.max(dp(16), Math.min(dp(24), r.height() * 0.28f)));
        float tw = text.measureText(label);
        float totalW = iconSz + dp(10) + tw;
        float startX = r.centerX() - totalW / 2f;

        drawSpeakerIcon(cv, startX + iconSz / 2f, r.centerY(), iconSz, muted ? warn : fg, muted);
        text.setTextAlign(Paint.Align.LEFT);
        text.setColor(muted ? warn : fg);
        cv.drawText(label, startX + iconSz + dp(10), r.centerY() + text.getTextSize() * 0.34f, text);
    }



    private void drawIconsCard(Canvas cv, RectF r, int card, int pressBg, int fg, int accent) {
        drawRound(cv, r, dp(22), card);
        float cw = r.width() / 3f;
        float ch = r.height() / 2f;
        float iconSz = Math.min(dp(28), Math.min(cw, ch) * 0.32f);

        quickLabels[0] = quickLabel(0, "Videos");
        quickLabels[1] = quickLabel(1, "Music");
        quickLabels[2] = quickLabel(2, "Radio");
        quickLabels[3] = quickLabel(3, "Bluetooth");
        quickLabels[4] = night ? "Light" : "Dark";
        quickLabels[5] = "All apps";
        String[] labels = quickLabels;

        for (int i = 0; i < QUICK_COUNT; i++) {
            int col = i % 3, row = i / 3;
            float cx = r.left + col * cw;
            float cy = r.top + row * ch;
            iconRects[i].set(cx, cy, cx + cw, cy + ch);
            if (pressed == HIT_ICON_BASE + i) {
                tmp.set(cx + dp(6), cy + dp(6), cx + cw - dp(6), cy + ch - dp(6));
                drawRound(cv, tmp, dp(12), pressBg);
            }
            float icX = iconRects[i].centerX();
            float icY = iconRects[i].centerY() - dp(10);
            switch (i) {
                case 0: drawVideoIcon(cv, icX, icY, iconSz, accent); break;
                case 1: drawMusicIcon(cv, icX, icY, iconSz, accent); break;
                case 2: drawRadioIcon(cv, icX, icY, iconSz, accent); break;
                case 3: drawBluetoothIcon(cv, icX, icY, iconSz, accent); break;
                case 4:
                    if (night) drawSunIcon(cv, icX, icY, iconSz, accent);
                    else drawMoonIcon(cv, icX, icY, iconSz, accent);
                    break;
                case 5: drawAppsGridIcon(cv, icX, icY, iconSz, accent); break;
            }
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(Math.max(dp(11), Math.min(dp(14), ch * 0.14f)));
            text.setColor(fg);
            drawEllipsisCentered(cv, labels[i], icX, icY + iconSz * 0.5f + dp(18), cw - dp(8));
        }
    }

    private String quickLabel(int slot, String fallback) {
        String id = Prefs.str(c, Prefs.BUTTON + slot, "");
        if (!id.isEmpty()) return Shortcuts.buttonLabel(c, slot);
        return fallback;
    }

    // ---- All Apps Drawer (iOS-style grouped cards) ----
    private void drawDrawerOverlay(Canvas cv, int w, int h, int bg, int card, int pressBg,
                                   int divider, int fg, int sub, int accent) {
        cv.drawColor(bg);
        float pad = dp(12), gap = dp(8);
        for (int i = 0; i < 5; i++) drawerBtns[i].setEmpty();

        if (drawerApps == null) drawerApps = Apps.launchableApps(c);
        float top = dp(70);
        drawerBtns[4].set(dp(14), dp(14), dp(106), dp(56)); // back
        drawRound(cv, drawerBtns[4], dp(21), pressed == HIT_DRAWER_CLOSE ? divider : pressBg);
        text.setTypeface(boldFace);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(dp(15));
        text.setColor(fg);
        cv.drawText("‹  Back", drawerBtns[4].centerX(), drawerBtns[4].centerY() + dp(5), text);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(dp(23));
        cv.drawText("Apps", dp(122), drawerBtns[4].centerY() + dp(8), text);
        cv.save();
        cv.clipRect(0, top, w, h);
        drawerCols = Math.max(3, Math.min(8, (int) (w / dp(140))));
        float cellW = (w - pad * 2 - gap * (drawerCols - 1)) / drawerCols;
        drawerRowH = dp(112);
        int startRow = Math.max(0, drawerScroll);
        int visRows = (int) Math.ceil((h - top) / (drawerRowH + gap)) + 1;
        drawerAppRects.clear();
        Set<String> hidden = Shortcuts.hidden(c);

        for (int idx = startRow * drawerCols;
             idx < drawerApps.size() && idx < (startRow + visRows + 1) * drawerCols; idx++) {
            int pos = idx - startRow * drawerCols;
            int col = pos % drawerCols, row = pos / drawerCols;
            float x = pad + col * (cellW + gap);
            float y = top + row * (drawerRowH + gap);
            RectF r = new RectF(x, y, x + cellW, y + drawerRowH);
            drawerAppRects.add(r);
            Apps.AppItem app = drawerApps.get(idx);
            boolean isHidden = hidden.contains(app.id());
            float tile = dp(64), tx = r.centerX() - tile / 2f, ty = y + dp(6);
            tmp.set(tx, ty, tx + tile, ty + tile);
            drawRound(cv, tmp, dp(16), card);
            Drawable d = app.icon(c.getPackageManager());
            if (d != null) {
                int s = (int) dp(42), ix = (int) (r.centerX() - s / 2f), iy = (int) (ty + (tile - s) / 2f);
                d.setBounds(ix, iy, ix + s, iy + s);
                d.draw(cv);
            }
            text.setTypeface(medFace);
            text.setTextSize(dp(13));
            text.setColor(isHidden ? sub : fg);
            drawEllipsisCentered(cv, (isHidden ? "(hidden) " : "") + app.label, r.centerX(), ty + tile + dp(20), cellW - dp(4));
        }
        cv.restore();
    }

    // ---- Crisp custom vector icons drawn with Canvas ----
    private void drawNavArrow(Canvas cv, float cx, float cy, float sz, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(cx, cy - sz * 0.56f);
        path.lineTo(cx + sz * 0.42f, cy + sz * 0.48f);
        path.lineTo(cx, cy + sz * 0.24f);
        path.lineTo(cx - sz * 0.42f, cy + sz * 0.48f);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawPrevIcon(Canvas cv, float cx, float cy, float sz, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float h = sz * 0.52f;
        cv.drawRect(cx - sz * 0.46f, cy - h, cx - sz * 0.30f, cy + h, paint);
        path.reset();
        path.moveTo(cx - sz * 0.26f, cy);
        path.lineTo(cx + sz * 0.46f, cy - h);
        path.lineTo(cx + sz * 0.46f, cy + h);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawNextIcon(Canvas cv, float cx, float cy, float sz, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float h = sz * 0.52f;
        cv.drawRect(cx + sz * 0.30f, cy - h, cx + sz * 0.46f, cy + h, paint);
        path.reset();
        path.moveTo(cx + sz * 0.26f, cy);
        path.lineTo(cx - sz * 0.46f, cy - h);
        path.lineTo(cx - sz * 0.46f, cy + h);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawPlayIcon(Canvas cv, float cx, float cy, float sz, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float h = sz * 0.54f;
        path.reset();
        path.moveTo(cx + sz * 0.44f, cy);
        path.lineTo(cx - sz * 0.36f, cy - h);
        path.lineTo(cx - sz * 0.36f, cy + h);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawPauseIcon(Canvas cv, float cx, float cy, float sz, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float h = sz * 0.52f, barW = sz * 0.26f, gap = sz * 0.14f;
        cv.drawRoundRect(new RectF(cx - gap - barW, cy - h, cx - gap, cy + h), dp(2), dp(2), paint);
        cv.drawRoundRect(new RectF(cx + gap, cy - h, cx + gap + barW, cy + h), dp(2), dp(2), paint);
    }

    private void drawSpeakerIcon(Canvas cv, float cx, float cy, float sz, int color, boolean muted) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(cx - sz * 0.45f, cy - sz * 0.18f);
        path.lineTo(cx - sz * 0.18f, cy - sz * 0.18f);
        path.lineTo(cx + sz * 0.08f, cy - sz * 0.42f);
        path.lineTo(cx + sz * 0.08f, cy + sz * 0.42f);
        path.lineTo(cx - sz * 0.18f, cy + sz * 0.18f);
        path.lineTo(cx - sz * 0.45f, cy + sz * 0.18f);
        path.close();
        cv.drawPath(path, paint);

        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.08f));
        if (muted) {
            float d = sz * 0.18f;
            cv.drawLine(cx + sz * 0.20f, cy - d, cx + sz * 0.48f, cy + d, stroke);
            cv.drawLine(cx + sz * 0.48f, cy - d, cx + sz * 0.20f, cy + d, stroke);
        } else {
            tmp.set(cx - sz * 0.06f, cy - sz * 0.22f, cx + sz * 0.28f, cy + sz * 0.22f);
            cv.drawArc(tmp, -50, 100, false, stroke);
            tmp.set(cx - sz * 0.12f, cy - sz * 0.38f, cx + sz * 0.46f, cy + sz * 0.38f);
            cv.drawArc(tmp, -50, 100, false, stroke);
        }
    }

    private void drawGearVoiceIcon(Canvas cv, float cx, float cy, float sz, int color, boolean on) {
        // Small gear badge + speech waves
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(1.8f), sz * 0.08f));
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);

        float gx = cx - sz * 0.18f;
        float gr = sz * 0.22f;
        cv.drawCircle(gx, cy, gr, stroke);
        cv.drawCircle(gx, cy, gr * 0.45f, stroke);
        for (int i = 0; i < 4; i++) {
            double a = i * Math.PI / 2.0;
            float x1 = gx + (float) Math.cos(a) * gr * 0.85f;
            float y1 = cy + (float) Math.sin(a) * gr * 0.85f;
            float x2 = gx + (float) Math.cos(a) * gr * 1.25f;
            float y2 = cy + (float) Math.sin(a) * gr * 1.25f;
            cv.drawLine(x1, y1, x2, y2, stroke);
        }

        if (on) {
            tmp.set(cx + sz * 0.02f, cy - sz * 0.20f, cx + sz * 0.34f, cy + sz * 0.20f);
            cv.drawArc(tmp, -45, 90, false, stroke);
            tmp.set(cx - sz * 0.04f, cy - sz * 0.34f, cx + sz * 0.50f, cy + sz * 0.34f);
            cv.drawArc(tmp, -45, 90, false, stroke);
        } else {
            float d = sz * 0.14f;
            float sx = cx + sz * 0.28f;
            cv.drawLine(sx - d, cy - d, sx + d, cy + d, stroke);
            cv.drawLine(sx + d, cy - d, sx - d, cy + d, stroke);
        }
    }

    private void drawWeatherIcon(Canvas cv, int code, float cx, float cy, float sz, int accent) {
        if (code == 0 || code < 0) {
            drawSunIcon(cv, cx, cy, sz, accent);
        } else if (code <= 3) {
            drawCloudIcon(cv, cx, cy, sz, accent);
        } else if (code == 45 || code == 48) {
            stroke.setColor(accent);
            stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.08f));
            for (int i = -1; i <= 1; i++) {
                float y = cy + i * sz * 0.20f;
                cv.drawLine(cx - sz * 0.36f, y, cx + sz * 0.36f, y, stroke);
            }
        } else if (code >= 95) {
            drawCloudIcon(cv, cx, cy - sz * 0.08f, sz * 0.88f, accent);
            paint.setColor(accent);
            path.reset();
            path.moveTo(cx + sz * 0.02f, cy + sz * 0.06f);
            path.lineTo(cx - sz * 0.14f, cy + sz * 0.26f);
            path.lineTo(cx, cy + sz * 0.26f);
            path.lineTo(cx - sz * 0.08f, cy + sz * 0.46f);
            path.lineTo(cx + sz * 0.16f, cy + sz * 0.18f);
            path.lineTo(cx + sz * 0.02f, cy + sz * 0.18f);
            path.close();
            cv.drawPath(path, paint);
        } else if ((code >= 71 && code <= 77) || code == 85 || code == 86) {
            drawCloudIcon(cv, cx, cy - sz * 0.08f, sz * 0.86f, accent);
            paint.setColor(accent);
            cv.drawCircle(cx - sz * 0.20f, cy + sz * 0.30f, dp(2f), paint);
            cv.drawCircle(cx + sz * 0.02f, cy + sz * 0.34f, dp(2f), paint);
            cv.drawCircle(cx + sz * 0.22f, cy + sz * 0.28f, dp(2f), paint);
        } else {
            drawCloudIcon(cv, cx, cy - sz * 0.08f, sz * 0.86f, accent);
            stroke.setColor(accent);
            stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.07f));
            cv.drawLine(cx - sz * 0.18f, cy + sz * 0.24f, cx - sz * 0.24f, cy + sz * 0.40f, stroke);
            cv.drawLine(cx + sz * 0.04f, cy + sz * 0.24f, cx - sz * 0.02f, cy + sz * 0.40f, stroke);
            cv.drawLine(cx + sz * 0.24f, cy + sz * 0.24f, cx + sz * 0.18f, cy + sz * 0.40f, stroke);
        }
    }

    private void drawCloudIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.08f));
        path.reset();
        path.moveTo(cx - sz * 0.28f, cy + sz * 0.18f);
        path.lineTo(cx + sz * 0.26f, cy + sz * 0.18f);
        path.quadTo(cx + sz * 0.42f, cy + sz * 0.16f, cx + sz * 0.36f, cy - sz * 0.02f);
        path.quadTo(cx + sz * 0.28f, cy - sz * 0.14f, cx + sz * 0.16f, cy - sz * 0.10f);
        path.quadTo(cx + sz * 0.08f, cy - sz * 0.30f, cx - sz * 0.12f, cy - sz * 0.22f);
        path.quadTo(cx - sz * 0.26f, cy - sz * 0.16f, cx - sz * 0.26f, cy - sz * 0.02f);
        path.quadTo(cx - sz * 0.42f, cy + sz * 0.02f, cx - sz * 0.28f, cy + sz * 0.18f);
        path.close();
        cv.drawPath(path, stroke);
    }

    private void drawSunIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        float r = sz * 0.22f;
        cv.drawCircle(cx, cy, r, stroke);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            float x1 = cx + (float) Math.cos(a) * sz * 0.34f;
            float y1 = cy + (float) Math.sin(a) * sz * 0.34f;
            float x2 = cx + (float) Math.cos(a) * sz * 0.48f;
            float y2 = cy + (float) Math.sin(a) * sz * 0.48f;
            cv.drawLine(x1, y1, x2, y2, stroke);
        }
    }

    private void drawMoonIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        float r = sz * 0.36f;
        path.reset();
        path.addArc(new RectF(cx - r, cy - r, cx + r, cy + r), 40, 260);
        // Inner crescent curve returning cleanly to the top tip
        path.quadTo(cx - r * 0.25f, cy - r * 0.05f,
                cx + (float) Math.cos(Math.toRadians(40)) * r,
                cy + (float) Math.sin(Math.toRadians(40)) * r);
        path.close();
        cv.drawPath(path, stroke);
    }

    private void drawClockIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.08f));
        cv.drawCircle(cx, cy, sz * 0.42f, stroke);
        cv.drawLine(cx, cy, cx, cy - sz * 0.24f, stroke);
        cv.drawLine(cx, cy, cx + sz * 0.18f, cy + sz * 0.10f, stroke);
    }

    private void drawPumpIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.075f));
        tmp.set(cx - sz * 0.34f, cy - sz * 0.36f, cx + sz * 0.14f, cy + sz * 0.38f);
        cv.drawRoundRect(tmp, dp(2), dp(2), stroke);
        tmp.set(cx - sz * 0.26f, cy - sz * 0.26f, cx + sz * 0.06f, cy - sz * 0.02f);
        cv.drawRect(tmp, stroke);
        cv.drawLine(cx - sz * 0.42f, cy + sz * 0.38f, cx + sz * 0.22f, cy + sz * 0.38f, stroke);
        // Nozzle hose
        path.reset();
        path.moveTo(cx + sz * 0.14f, cy - sz * 0.18f);
        path.lineTo(cx + sz * 0.34f, cy - sz * 0.18f);
        path.lineTo(cx + sz * 0.34f, cy + sz * 0.22f);
        path.quadTo(cx + sz * 0.34f, cy + sz * 0.30f, cx + sz * 0.24f, cy + sz * 0.30f);
        cv.drawPath(path, stroke);
    }

    private void drawParkIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.08f));
        tmp.set(cx - sz * 0.38f, cy - sz * 0.38f, cx + sz * 0.38f, cy + sz * 0.38f);
        cv.drawRoundRect(tmp, dp(5), dp(5), stroke);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(sz * 0.56f);
        text.setColor(color);
        cv.drawText("P", cx, cy + sz * 0.20f, text);
    }

    private void drawVideoIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        tmp.set(cx - sz * 0.42f, cy - sz * 0.30f, cx + sz * 0.42f, cy + sz * 0.30f);
        cv.drawRoundRect(tmp, dp(4), dp(4), stroke);
        paint.setColor(color);
        path.reset();
        path.moveTo(cx + sz * 0.16f, cy);
        path.lineTo(cx - sz * 0.12f, cy - sz * 0.16f);
        path.lineTo(cx - sz * 0.12f, cy + sz * 0.16f);
        path.close();
        cv.drawPath(path, paint);
    }

    private void drawMusicIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        cv.drawLine(cx - sz * 0.12f, cy + sz * 0.22f, cx - sz * 0.12f, cy - sz * 0.32f, stroke);
        cv.drawLine(cx + sz * 0.30f, cy + sz * 0.14f, cx + sz * 0.30f, cy - sz * 0.38f, stroke);
        cv.drawLine(cx - sz * 0.12f, cy - sz * 0.32f, cx + sz * 0.30f, cy - sz * 0.38f, stroke);
        cv.drawCircle(cx - sz * 0.22f, cy + sz * 0.24f, sz * 0.12f, stroke);
        cv.drawCircle(cx + sz * 0.20f, cy + sz * 0.16f, sz * 0.12f, stroke);
    }

    private void drawRadioIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        tmp.set(cx - sz * 0.42f, cy - sz * 0.16f, cx + sz * 0.42f, cy + sz * 0.36f);
        cv.drawRoundRect(tmp, dp(4), dp(4), stroke);
        cv.drawLine(cx - sz * 0.26f, cy - sz * 0.16f, cx + sz * 0.24f, cy - sz * 0.38f, stroke);
        cv.drawCircle(cx + sz * 0.18f, cy + sz * 0.10f, sz * 0.12f, stroke);
        cv.drawLine(cx - sz * 0.28f, cy + sz * 0.04f, cx - sz * 0.06f, cy + sz * 0.04f, stroke);
        cv.drawLine(cx - sz * 0.28f, cy + sz * 0.18f, cx - sz * 0.06f, cy + sz * 0.18f, stroke);
    }

    private void drawBluetoothIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        path.reset();
        path.moveTo(cx - sz * 0.24f, cy - sz * 0.20f);
        path.lineTo(cx + sz * 0.24f, cy + sz * 0.20f);
        path.lineTo(cx, cy + sz * 0.42f);
        path.lineTo(cx, cy - sz * 0.42f);
        path.lineTo(cx + sz * 0.24f, cy - sz * 0.20f);
        path.lineTo(cx - sz * 0.24f, cy + sz * 0.20f);
        cv.drawPath(path, stroke);
    }

    private void drawAppsGridIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2f), sz * 0.085f));
        float b = sz * 0.30f, g = sz * 0.10f;
        cv.drawRoundRect(new RectF(cx - g - b, cy - g - b, cx - g, cy - g), dp(2), dp(2), stroke);
        cv.drawRoundRect(new RectF(cx + g, cy - g - b, cx + g + b, cy - g), dp(2), dp(2), stroke);
        cv.drawRoundRect(new RectF(cx - g - b, cy + g, cx - g, cy + g + b), dp(2), dp(2), stroke);
        cv.drawRoundRect(new RectF(cx + g, cy + g, cx + g + b, cy + g + b), dp(2), dp(2), stroke);
    }

    private void drawRound(Canvas cv, RectF r, float rad, int fill) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        cv.drawRoundRect(r, rad, rad, paint);
    }

    private void drawRoundTop(Canvas cv, RectF r, float rad, int fill) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        float[] radii = {rad, rad, rad, rad, 0, 0, 0, 0};
        path.reset(); path.addRoundRect(r, radii, Path.Direction.CW);
        cv.drawPath(path, paint);
    }

    private void drawRoundBottomLeft(Canvas cv, RectF r, float rad, int fill) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        float[] radii = {0, 0, 0, 0, 0, 0, rad, rad};
        path.reset(); path.addRoundRect(r, radii, Path.Direction.CW);
        cv.drawPath(path, paint);
    }

    private void drawRoundBottomRight(Canvas cv, RectF r, float rad, int fill) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        float[] radii = {0, 0, 0, 0, rad, rad, 0, 0};
        path.reset(); path.addRoundRect(r, radii, Path.Direction.CW);
        cv.drawPath(path, paint);
    }

    private int aqiColor(int aqi) {
        if (aqi < 0) return col(0xFF9E9D96, 0xFF3E3634);
        if (aqi <= 50) return 0xFF7CB342;
        if (aqi <= 100) return 0xFF9CCC65;
        if (aqi <= 150) return 0xFFFFB300;
        if (aqi <= 200) return 0xFFF4511E;
        return col(0xFFFF3B30, 0xFFFF453A);
    }

    private static String aqiLabel(int aqi) {
        if (aqi < 0) return "AQI unavailable";
        if (aqi <= 50) return "AQI good";
        if (aqi <= 100) return "AQI moderate";
        if (aqi <= 150) return "AQI sensitive";
        if (aqi <= 200) return "AQI unhealthy";
        return "AQI hazardous";
    }

    private void drawEllipsis(Canvas cv, String s, float x, float y, float maxW) {
        if (s == null || s.isEmpty() || maxW <= 4) return;
        if (text.measureText(s) <= maxW) { cv.drawText(s, x, y, text); return; }
        float lim = maxW - text.measureText("…");
        int len = text.breakText(s, true, Math.max(0, lim), null);
        cv.drawText(s.substring(0, len) + "…", x, y, text);
    }

    private void drawEllipsisRight(Canvas cv, String s, float right, float y, float maxW) {
        if (s == null || s.isEmpty() || maxW <= 4) return;
        if (text.measureText(s) <= maxW) { cv.drawText(s, right, y, text); return; }
        float lim = maxW - text.measureText("…");
        int len = text.breakText(s, true, Math.max(0, lim), null);
        cv.drawText(s.substring(0, len) + "…", right, y, text);
    }

    private void drawEllipsisCentered(Canvas cv, String s, float cx, float y, float maxW) {
        if (s == null || s.isEmpty() || maxW <= 4) return;
        text.setTextAlign(Paint.Align.CENTER);
        if (text.measureText(s) <= maxW) { cv.drawText(s, cx, y, text); return; }
        float lim = maxW - text.measureText("…");
        int len = text.breakText(s, true, Math.max(0, lim), null);
        cv.drawText(s.substring(0, len) + "…", cx, y, text);
    }

    // ---- Touch handling ----
    private int hitTest(float x, float y) {
        if (drawerOpen) {
            for (int i = 0; i < 5; i++) if (drawerBtns[i].contains(x, y)) return HIT_DRAWER_CAR + i;
            for (RectF r : drawerAppRects) if (r.contains(x, y)) return HIT_DRAWER_APP;
            return -1;
        }
        if (gaugeRect.contains(x, y)) return HIT_GAUGE;
        if (routeEndRect.contains(x, y)) return HIT_ROUTE_END;
        if (routeVoiceRect.contains(x, y)) return HIT_ROUTE_VOICE;
        if (mapSearchRect.contains(x, y)) return HIT_MAP_SEARCH;
        if (mapModeRect.contains(x, y)) return HIT_MAP_MODE;
        if (mapInRect.contains(x, y)) return HIT_MAP_ZOOM_IN;
        if (mapOutRect.contains(x, y)) return HIT_MAP_ZOOM_OUT;
        if (workRect.contains(x, y)) return HIT_WORK;
        if (homeRect.contains(x, y)) return HIT_HOME;
        if (dateTimeCardRect.contains(x, y)) return HIT_DATETIME;
        if (wxCardRect.contains(x, y)) return HIT_AQI_WX;
        if (utilTopRect.contains(x, y)) return HIT_UTIL_TOP;
        if (utilBotRect.contains(x, y)) return HIT_UTIL_BOT;
        if (mediaCardRect.contains(x, y)) {
            if (mediaVideoBtnRect.contains(x, y)) return HIT_MEDIA_VIDEO;
            for (int i = 0; i < 3; i++) if (mediaBtnRects[i].contains(x, y)) return HIT_MEDIA_PREV + i;
            return HIT_MEDIA_CARD;
        }
        if (muteRect.contains(x, y)) return HIT_MUTE;
        if (dockSettingsRect.contains(x, y)) return HIT_DOCK_SETTINGS;
        if (dockMapsRect.contains(x, y)) return HIT_DOCK_MAPS;
        for (int i = 0; i < QUICK_COUNT; i++) if (iconRects[i].contains(x, y)) return HIT_ICON_BASE + i;
        if (mapTopRect.contains(x, y)) return HIT_MAP; // last: everything else floats on the map
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchX = x; downY = y; scrolling = false; mapDragging = false;
                pressed = hitTest(x, y);
                boolean canLong = pressed == HIT_GAUGE
                        || pressed == HIT_MAP || pressed == HIT_MAP_SEARCH
                        || pressed == HIT_MEDIA_CARD
                        || (pressed >= HIT_ICON_BASE && pressed < HIT_ICON_BASE + 4)
                        || pressed == HIT_DRAWER_APP;
                longPressTarget = canLong ? pressed : -1;
                handler.removeCallbacks(longPress);
                if (canLong) handler.postDelayed(longPress, 550);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (drawerOpen && Math.abs(y - downY) > dp(10)) {
                    int delta = (int) ((downY - y) / (drawerRowH + dp(8)));
                    if (delta != 0) {
                        int maxScroll = drawerApps == null ? 0
                                : Math.max(0, (int) Math.ceil(drawerApps.size() / (float) drawerCols) - 3);
                        drawerScroll = Math.max(0, Math.min(maxScroll, drawerScroll + delta));
                        downY = y;
                        scrolling = true;
                        handler.removeCallbacks(longPress);
                        pressed = -1;
                        invalidate();
                    }
                } else if (mapDragging) {
                    map.pan(x - dragX, y - dragY);
                    dragX = x; dragY = y;
                    invalidate();
                } else if (pressed == HIT_MAP && Math.hypot(x - touchX, y - downY) > dp(14)) {
                    handler.removeCallbacks(longPress);
                    mapDragging = true;
                    pressed = -1;
                    dragX = x; dragY = y;
                } else if (Math.abs(x - touchX) > dp(14) || Math.abs(y - downY) > dp(14)) {
                    handler.removeCallbacks(longPress);
                    pressed = -1;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPress);
                int target = ev.getActionMasked() == MotionEvent.ACTION_CANCEL ? -1 : hitTest(x, y);
                boolean ok = target >= 0 && target == pressed && !scrolling && !mapDragging;
                mapDragging = false;
                pressed = -1;
                longPressTarget = -1;
                if (ok) activate(target, x, y);
                else if (drawerOpen && !scrolling && target == -1
                        && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    closeDrawer();
                }
                invalidate();
                return true;
        }
        return true;
    }

    private void activate(int t, float x, float y) {
        switch (t) {
            case HIT_GAUGE:
                if (gauge.inIntro()) { gauge.skipIntro(); break; }
                if (gauge.statsNavPrevRect().contains(x, y)) {
                    gauge.prevStatsPage(c);
                    invalidate();
                    break;
                }
                if (gauge.statsNavNextRect().contains(x, y)) {
                    gauge.nextStatsPage(c);
                    invalidate();
                    break;
                }
                if (gauge.tripStatRect().contains(x, y)) {
                    CarEdit.trip(c, gauge.statsPage() == 1, this::invalidate);
                    break;
                }
                if (gauge.energyRect().contains(x, y)) {
                    gauge.toggleTripCard();
                    break;
                }
                if (gauge.fuelStatRect().contains(x, y)) {
                    CarEdit.refuel(c, this::invalidate);
                    break;
                }
                if (gauge.limitRect().contains(x, y)) {
                    boolean on = !Prefs.bool(c, Prefs.SPEED_LIMIT_ON, true);
                    Prefs.setBool(c, Prefs.SPEED_LIMIT_ON, on);
                    Toast.makeText(c, on ? "Speed limit warning on" : "Speed limit warning off", Toast.LENGTH_SHORT).show();
                    break;
                }
                if (gauge.gearVoiceRect().contains(x, y)) {
                    actions.toggleGearVoice();
                    Toast.makeText(c, actions.isGearVoiceEnabled() ? "Gear voice on" : "Gear voice off", Toast.LENGTH_SHORT).show();
                    break;
                }
                break;
            case HIT_MAP:
                if (pickKey != null) finishPick(x, y); else actions.openFullMap(null);
                break;
            case HIT_MAP_SEARCH:
                if (pickKey != null) pickKey = null;
                else if (!RouteClient.active() && !RouteClient.loading()) showNavigate();
                else if (map.isOverview()) map.recenter();
                else showWholeRoute();
                break;
            case HIT_ROUTE_VOICE: {
                boolean on = !Prefs.bool(c, Prefs.NAV_VOICE, true);
                Prefs.setBool(c, Prefs.NAV_VOICE, on);
                Toast.makeText(c, on ? "Voice directions on" : "Voice directions off", Toast.LENGTH_SHORT).show();
                break;
            }
            case HIT_ROUTE_END:
                RouteClient.end(c);
                map.recenter();
                break;
            case HIT_MAP_MODE:
                if (map.isPanned()) map.recenter(); else map.toggleNorthUp();
                break;
            case HIT_MAP_ZOOM_IN: map.zoomBy(1); break;
            case HIT_MAP_ZOOM_OUT: map.zoomBy(-1); break;
            case HIT_WORK: {
                String wk = Prefs.str(c, Prefs.WORK_GEO, "").trim();
                if (!wk.isEmpty()) navigateTo(wk, "Work"); else showGeoPrompt(Prefs.WORK_GEO, "Work address");
                break;
            }
            case HIT_HOME: {
                String hm = Prefs.str(c, Prefs.HOME_GEO, "").trim();
                if (!hm.isEmpty()) navigateTo(hm, "Home"); else showGeoPrompt(Prefs.HOME_GEO, "Home address");
                break;
            }
            case HIT_DATETIME:
                actions.openSettingsSection("Display & look");
                break;
            case HIT_AQI_WX: {
                wxFromTap = true;
                maybeFetchWeather(true);
                if (wx != null && !wx.text.isEmpty()) maybeSpeakWeather(wx);
                Toast.makeText(c, "Refreshing live AQI & weather", Toast.LENGTH_SHORT).show();
                break;
            }
            case HIT_UTIL_TOP:
            case HIT_UTIL_BOT:
                actions.openFullMap("search:petrol station");
                break;
            case HIT_MEDIA_PREV: media.prev(); break;
            case HIT_MEDIA_PLAY: media.playPause(); break;
            case HIT_MEDIA_NEXT: media.next(); break;
            case HIT_MEDIA_VIDEO:
                actions.openInCardVideo();
                break;
            case HIT_MEDIA_CARD: {
                // Single-tap plays/pauses in place so YouTube stays in PiP instead of jumping full screen.
                // Long-press the card to open the media app full screen.
                if (media.title() != null || media.isPlaying()) media.playPause();
                else if (!media.hasPermission()) actions.openSettings();
                else actions.openInCardVideo();
                break;
            }
            case HIT_MUTE: actions.toggleMute(); break;
            case HIT_ICON_BASE:
                // Open generic in-card media chooser unless the user explicitly pinned another app here
                if (Prefs.str(c, Prefs.BUTTON + 0, "").isEmpty()) actions.openInCardVideo();
                else launchQuickSlot(0, "video", Apps.CARPLAY);
                break;
            case HIT_ICON_BASE + 1: launchQuickSlot(1, null, Apps.MUSIC); break;
            case HIT_ICON_BASE + 2: launchQuickSlot(2, null, Apps.RADIO); break;
            case HIT_ICON_BASE + 3:
                if (Prefs.str(c, Prefs.BUTTON + 3, "").isEmpty() && actions.openBluetoothQuickAction()) break;
                launchQuickSlot(3, null, Apps.BLUETOOTH);
                break;
            case HIT_ICON_BASE + 4: toggleTheme(); break;
            case HIT_ICON_BASE + 5: drawerOpen = true; actions.onOverlayVisibilityChanged(); break;
            case HIT_DOCK_SETTINGS: actions.openSettings(); break;
            case HIT_DOCK_MAPS:     actions.openFullMap(null); break;
            case HIT_DRAWER_CAR:    closeDrawer(); actions.openSettingsSection("Vehicle"); break;
            case HIT_DRAWER_ENGINE: closeDrawer(); actions.openEngine(); break;
            case HIT_DRAWER_SETTINGS: closeDrawer(); actions.openSettings(); break;
            case HIT_DRAWER_HOME:   closeDrawer(); actions.stockHome(); break;
            case HIT_DRAWER_CLOSE:  closeDrawer(); break;
            case HIT_DRAWER_APP:    launchDrawerApp(x, y); break;
        }
    }

    private void launchQuickSlot(int btnSlot, String keyword, int tileFallback) {
        Intent bi = Shortcuts.button(c, btnSlot);
        if (bi != null) { actions.launch(bi); return; }
        if (keyword != null) {
            for (Apps.AppItem a : Apps.launchableApps(c)) {
                String p = a.pkg.toLowerCase(Locale.US), l = a.label.toLowerCase(Locale.US);
                if (p.contains(keyword) || l.contains(keyword) || p.contains("youtube") || p.contains("newpipe")) {
                    Apps.Resolved r = Apps.fromComponent(c, a.pkg, a.activity);
                    if (r != null) { actions.launch(r.intent); return; }
                }
            }
        }
        Apps.Resolved r = tiles[tileFallback];
        if (r != null) actions.launch(r.intent);
        else actions.pickButton(btnSlot);
    }

    private void maybeSpeakWeather(WeatherClient.Info info) {
        if (info == null) return;
        boolean immediate = wxFromTap;
        wxFromTap = false;
        long now = System.currentTimeMillis();

        if (!firstWxAnnounced) {
            firstWxAnnounced = true;
            String firstMsg = buildBadWeatherWarning(info);
            if (firstMsg == null) return;
            lastWxWarnAtMs = now;
            final String msg = firstMsg;
            if (immediate) actions.speakWeather(msg);
            else handler.postDelayed(() -> actions.speakWeather(msg), 4500);
            return;
        }

        String msg = buildBadWeatherWarning(info);
        if (msg == null) return; // After first entry, only announce bad weather warnings.

        if (!immediate && lastWxWarnAtMs > 0L && (now - lastWxWarnAtMs) < WX_WARN_COOLDOWN_MS) {
            return;
        }
        lastWxWarnAtMs = now;
        if (immediate) actions.speakWeather(msg);
        else handler.postDelayed(() -> actions.speakWeather(msg), 4500);
    }

    private static String buildBadWeatherWarning(WeatherClient.Info info) {
        int code = info.code;
        if (code >= 95) {
            return "Thunderstorm warning. Heavy rain and low visibility, drive carefully.";
        }
        if (code == 75 || code == 86) {
            return "Heavy snow and avalanche risk. Road may be slippery, drive carefully.";
        }
        if ((code >= 71 && code <= 77) || code == 85) {
            return "Snow warning. Road may be slippery, drive carefully.";
        }
        if (code == 45 || code == 48) {
            return "Fog warning. Low visibility, drive carefully.";
        }
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) {
            if (!Float.isNaN(info.celsius) && info.celsius <= 2f) {
                return "Freezing rain warning. Road may be icy and slippery, drive carefully.";
            }
            if (code == 65 || code == 67 || code == 82 || code == 55 || code == 57) {
                return "Heavy rain warning. Road may be slippery, drive carefully.";
            }
            return "Rain warning. Road may be slippery, drive carefully.";
        }
        if (info.alert != null) {
            String al = info.alert.toLowerCase(java.util.Locale.US);
            if (al.contains("avalanche") || al.contains("storm") || al.contains("snow")
                    || al.contains("fog") || al.contains("ice") || al.contains("flood")
                    || al.contains("wind")) {
                return "Weather warning: " + info.alert + ". Drive carefully.";
            }
        }
        return null;
    }

    private void showNavigate() {
        final EditText et = new EditText(c);
        et.setHint("Place, address or lat,lon");
        et.setSingleLine(true);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        TeslaDialog.keyboard(new TeslaDialog(c).setTitle("Navigate").setView(et)
                .setPositiveButton("Go", (d, w) -> {
                    String q = et.getText().toString().trim();
                    if (!q.isEmpty()) navigateTo(q, q);
                })
                .setNeutralButton("Maps app", (d, w) -> actions.openFullMap(null))
                .setNegativeButton("Cancel", null).show(), et);
    }

    /** Coordinates start straight away; an address is looked up first and may offer a choice. */
    private void navigateTo(final String text, final String name) {
        if (!Prefs.internetAvailable(c) || !trip.hasCoords()) { // nothing to route with here: hand over as before
            actions.openInCardMap(text);
            return;
        }
        RouteClient.Place p = RouteClient.coords(text, name);
        if (p != null) { startRoute(p, text); return; }
        Toast.makeText(c, "Searching…", Toast.LENGTH_SHORT).show();
        RouteClient.search(text, trip.latitude(), trip.longitude(), (places, err) -> {
            if (!isAttachedToWindow()) return;
            if (err != null) { offerMapsApp(err, text); return; }
            if (places.size() == 1) { startRoute(places.get(0), text); return; }
            String[] names = new String[places.size()];
            for (int i = 0; i < names.length; i++) { // distance first: results often share nearly the same name
                RouteClient.Place q = places.get(i);
                float[] d = new float[1];
                android.location.Location.distanceBetween(trip.latitude(), trip.longitude(), q.lat, q.lon, d);
                names[i] = RouteClient.distance(c, d[0]) + " away  ·  " + q.name;
            }
            new TeslaDialog(c).setTitle("Choose a place").setItems(names, (d, which) -> startRoute(places.get(which), text))
                    .setNegativeButton("Cancel", null).show();
        });
    }

    private void startRoute(final RouteClient.Place p, final String text) {
        RouteClient.start(c, trip.latitude(), trip.longitude(), p, err -> {
            if (!isAttachedToWindow()) return;
            if (err != null) offerMapsApp(err, text); else showWholeRoute();
            invalidate();
        });
        invalidate();
    }

    private void showWholeRoute() {
        map.showOverview();
        invalidate();
        postInvalidateDelayed(7100);
    }

    private void offerMapsApp(String err, final String text) {
        new TeslaDialog(c).setTitle("No route").setMessage(err + ".")
                .setPositiveButton("Open Maps app", (d, w) -> actions.openInCardMap(text))
                .setNegativeButton("Close", null).show();
    }

    private static String coordText(double[] p) { return String.format(java.util.Locale.US, "%.6f,%.6f", p[0], p[1]); }

    private void finishPick(float x, float y) {
        double[] p = map.latLonAt(x, y);
        if (p == null) return;
        final String where = coordText(p), key = pickKey;
        pickKey = null;
        Prefs.setStr(c, key, where);
        new TeslaDialog(c).setTitle(pickTitle + " saved").setMessage("Start driving there now?")
                .setPositiveButton("Start", (d, w) -> navigateTo(where, Prefs.HOME_GEO.equals(key) ? "Home" : "Work"))
                .setNegativeButton("Not now", null).show();
    }

    private void showMapPointOptions(float x, float y) {
        double[] p = map.latLonAt(x, y);
        if (p == null) return;
        final String where = coordText(p);
        new TeslaDialog(c).setTitle("This place").setItems(new String[]{"Drive here", "Save as Home", "Save as Work", "Open Maps app"}, (d, which) -> {
            if (which == 0) navigateTo(where, "Dropped pin");
            else if (which == 3) actions.openFullMap(null);
            else {
                Prefs.setStr(c, which == 1 ? Prefs.HOME_GEO : Prefs.WORK_GEO, where);
                Toast.makeText(c, which == 1 ? "Home saved" : "Work saved", Toast.LENGTH_SHORT).show();
            }
        }).setNegativeButton("Cancel", null).show();
    }

    private void showGeoPrompt(final String key, final String title) {
        final EditText et = new EditText(c);
        et.setHint("Address or lat,lon (or pick on map)");
        et.setText(Prefs.str(c, key, ""));
        new TeslaDialog(c).setTitle(title).setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    Prefs.setStr(c, key, et.getText().toString().trim());
                    invalidate();
                })
                .setNeutralButton("Pick on map", (d, w) -> {
                    String manual = et.getText().toString().trim();
                    if (!manual.isEmpty()) Prefs.setStr(c, key, manual);
                    pickKey = key;
                    pickTitle = title;
                    Toast.makeText(c, "Drag the map if needed, then tap the spot", Toast.LENGTH_LONG).show();
                    invalidate();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void showDrawerAppOptions(float x, float y) {
        int base = Math.max(0, drawerScroll) * drawerCols;
        for (int i = 0; i < drawerAppRects.size(); i++) {
            if (drawerAppRects.get(i).contains(x, y)) {
                int idx = base + i;
                if (drawerApps != null && idx < drawerApps.size()) {
                    final Apps.AppItem a = drawerApps.get(idx);
                    boolean canUninstall = !c.getPackageName().equals(a.pkg);
                    try {
                        android.content.pm.ApplicationInfo ai = c.getPackageManager().getApplicationInfo(a.pkg, 0);
                        boolean isSys = (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
                        boolean isUpdatedSys = (ai.flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                        if (isSys && !isUpdatedSys) canUninstall = false;
                    } catch (Throwable ignored) {}
                    final java.util.List<String> items = new java.util.ArrayList<>();
                    if (canUninstall) items.add("Uninstall");
                    items.add("App info");
                    items.add("Hide / show in drawer");
                    new TeslaDialog(c)
                            .setTitle(a.label)
                            .setItems(items.toArray(new String[0]), (d, which) -> {
                                String sel = items.get(which);
                                if ("Uninstall".equals(sel)) {
                                    uninstallApp(a.pkg);
                                } else if ("App info".equals(sel)) {
                                    openAppInfo(a.pkg);
                                } else {
                                    Shortcuts.toggleHidden(c, a.id());
                                    invalidate();
                                }
                            })
                            .show();
                }
                return;
            }
        }
    }

    private void uninstallApp(String pkg) {
        try {
            Intent del = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
            del.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(del);
            releaseDrawerApps();
        } catch (Throwable ignored) {
            openAppInfo(pkg);
        }
    }

    private void openAppInfo(String pkg) {
        try {
            Intent info = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + pkg));
            info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(info);
        } catch (Throwable ignored) {}
    }

    private void launchDrawerApp(float x, float y) {
        int base = Math.max(0, drawerScroll) * drawerCols;
        for (int i = 0; i < drawerAppRects.size(); i++) {
            if (drawerAppRects.get(i).contains(x, y)) {
                int idx = base + i;
                if (drawerApps != null && idx < drawerApps.size()) {
                    Apps.AppItem a = drawerApps.get(idx);
                    Apps.Resolved r = Apps.fromComponent(c, a.pkg, a.activity);
                    if (r != null) actions.launch(r.intent);
                }
                return;
            }
        }
    }

    private void showQuickMenu() {
        final String[] items = {"Engine data (OBD-II)", "Switch to " + (night ? "Light" : "Dark") + " mode",
                "Reset trip computer", "Settings", "Stock home"};
        new TeslaDialog(c).setTitle("Quick menu").setItems(items, (d, which) -> {
            if (which == 0) actions.openEngine();
            else if (which == 1) toggleTheme();
            else if (which == 2) { trip.reset(); invalidate(); }
            else if (which == 3) actions.openSettings();
            else actions.stockHome();
        }).setNegativeButton("Close", null).show();
    }
}
