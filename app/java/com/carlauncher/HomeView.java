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
import android.widget.PopupMenu;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Clean Canvas car dashboard UI matching a warm dark/light 3-column automotive layout
 * (dot-matrix car/speed/clock gauge, Map + Work/Home, AQI + Weather, Parking timer / Fuel station,
 * Media controls, Mute bar, and 3x2 quick icons grid). Adapts cleanly to upright screens.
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
            HIT_DATETIME = 19, HIT_AQI_WX = 20,
            HIT_UTIL_TOP = 30, HIT_UTIL_BOT = 31,
            HIT_MEDIA_CARD = 40, HIT_MEDIA_PREV = 41, HIT_MEDIA_PLAY = 42, HIT_MEDIA_NEXT = 43,
            HIT_MEDIA_VIDEO = 44,
            HIT_MUTE = 50, HIT_GEAR_VOICE = 51,
            HIT_ICON_BASE = 60, // 0..5 -> 60..65
            HIT_DRAWER_CAR = 80, HIT_DRAWER_ENGINE = 81, HIT_DRAWER_SETTINGS = 82,
            HIT_DRAWER_HOME = 83, HIT_DRAWER_CLOSE = 84, HIT_DRAWER_APP = 85,
            HIT_CAR_CLOSE = 90, HIT_CAR_SHAPE_BASE = 91, HIT_CAR_COLOR_BASE = 100, HIT_CAR_PHOTO = 120,
            HIT_CAR_PRESET_BASE = 130;

    private static final int QUICK_COUNT = 6; // Videos, Music, Radio, Bluetooth, Light/Dark, All apps
    private static final String[] SHAPE_KEYS = {"hatch", "suv", "sedan", "coupe"};
    private static final String[] SHAPE_LABELS = {"Hatchback", "SUV", "Sedan", "Coupe"};
    private static final String[] COLOR_LABELS = {"White", "Silver", "Grey", "Black", "Red", "Blue", "Green", "Orange"};

    private final Context c;
    private final Actions actions;
    final MediaHub media;
    final TripTracker trip;
    final VehicleBridge vehicle;
    private final WeatherClient weather;
    private final CarGauge gauge;
    private final CarArt pickerArt;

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
    private final RectF gearVoiceRect = new RectF();
    private final RectF iconsCardRect = new RectF();
    private final RectF[] iconRects = new RectF[QUICK_COUNT];

    // Overlay rects (All Apps drawer & Your Car picker)
    private final RectF[] drawerBtns = new RectF[5];
    private final List<RectF> drawerAppRects = new ArrayList<>();
    private final RectF carCloseRect = new RectF();
    private final RectF[] carShapeRects = new RectF[4];
    private final RectF[] carColorRects = new RectF[8];
    private final RectF[] carPresetRects = new RectF[4];
    private final RectF carPhotoRect = new RectF();

    private Apps.Resolved[] tiles = new Apps.Resolved[Apps.SLOT_COUNT];
    private List<Apps.AppItem> drawerApps;
    private boolean drawerOpen;
    private boolean carPickerOpen;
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
            invalidate();
            // Save CPU/battery on low-power head units: 33ms intro, 1s driving, 10s parked idle
            long delay = gauge.inIntro() ? 33 : (trip.speedKmh() > 2f ? 1000 : 10000);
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
        this.gauge = new CarGauge(c);
        this.pickerArt = new CarArt(c);
        this.vehicle = new VehicleBridge(c, new VehicleBridge.Listener() {
            @Override public void onVehicleState() { updateDayNight(); invalidate(); }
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
        for (int i = 0; i < 4; i++) carShapeRects[i] = new RectF();
        for (int i = 0; i < 8; i++) carColorRects[i] = new RectF();
        for (int i = 0; i < 4; i++) carPresetRects[i] = new RectF();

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
        trip.stop();
    }

    void onDestroy() {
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
        if (carPickerOpen) {
            carPickerOpen = false;
            actions.onOverlayVisibilityChanged();
            invalidate();
            return true;
        }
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
        try {
            drawInternal(canvas);
        } catch (Throwable t) {
            android.util.Log.e("CarLauncher", "onDraw failed", t);
        }
    }

    private void drawInternal(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w < 10 || h < 10) return;

        // iOS system palette (dark / light)
        int bg       = col(0xFFF2F2F7, 0xFF000000);
        int card     = col(0xFFFFFFFF, 0xFF1C1C1E);
        int pressBg  = col(0xFFE5E5EA, 0xFF2C2C2E);
        int divider  = col(0xFFC6C6C8, 0xFF38383A);
        int fg       = col(0xFF000000, 0xFFFFFFFF);
        int sub      = col(0xFF6E6E73, 0xFF8E8E93);
        int accent   = col(0xFF007AFF, 0xFF0A84FF);
        int litDot   = col(0xFFFF9500, 0xFFFF9F0A);
        int unlitDot = col(0xFFD1D1D6, 0xFF3A3A3C);
        int warn     = col(0xFFFF3B30, 0xFFFF453A);

        cv.drawColor(bg);

        float pad = dp(12);
        float gap = dp(10);
        boolean portrait = h > w * 1.15f;

        if (portrait) {
            float colW = (w - pad * 2 - gap) / 2f;
            float leftX = pad, rightX = pad + colW + gap;
            float topH = (h - pad * 2 - gap) * 0.62f;
            float botY = pad + topH + gap;
            float botH = h - pad - botY;

            // Top-left: Gauge card
            gaugeRect.set(leftX, pad, leftX + colW, pad + topH);
            drawGauge(cv, card, divider, fg, sub, accent, litDot, unlitDot, warn);

            // Top-right: Map + Weather + Utility
            drawMiddleColumn(cv, rightX, pad, colW, topH, gap, card, pressBg, divider, fg, sub, accent, warn);

            // Bottom-left: 3x2 Icons
            iconsCardRect.set(leftX, botY, leftX + colW, botY + botH);
            drawIconsCard(cv, iconsCardRect, card, pressBg, fg, accent);

            // Bottom-right: Media + Mute
            float muteH = Math.max(dp(58), botH * 0.28f);
            mediaCardRect.set(rightX, botY, rightX + colW, botY + botH - muteH - gap);
            muteRect.set(rightX, mediaCardRect.bottom + gap, rightX + colW, botY + botH);
            drawMediaCard(cv, mediaCardRect, card, pressBg, fg, sub, accent);
            drawMuteCard(cv, muteRect, card, pressBg, fg, accent, warn);
        } else {
            // Wide 3-column layout matching 1-home.png / 2-driving.png / 3-light.png / 5-no-fuel-log.png
            float availW = w - pad * 2 - gap * 2;
            float leftW = availW * 0.355f;
            float midW  = availW * 0.350f;
            float rightW = availW - leftW - midW;

            float x1 = pad;
            float x2 = x1 + leftW + gap;
            float x3 = x2 + midW + gap;
            float colH = h - pad * 2;

            // Column 1: Gauge + Car/Speed + Clock + Stats
            gaugeRect.set(x1, pad, x1 + leftW, pad + colH);
            drawGauge(cv, card, divider, fg, sub, accent, litDot, unlitDot, warn);

            // Column 2: Map/Work/Home + AQI/Weather + Utility rows
            drawMiddleColumn(cv, x2, pad, midW, colH, gap, card, pressBg, divider, fg, sub, accent, warn);

            // Column 3: Media + Mute + 3x2 Quick Icons
            float mediaH = (colH - gap * 2) * 0.40f;
            float muteH  = (colH - gap * 2) * 0.16f;

            mediaCardRect.set(x3, pad, x3 + rightW, pad + mediaH);
            muteRect.set(x3, mediaCardRect.bottom + gap, x3 + rightW, mediaCardRect.bottom + gap + muteH);
            iconsCardRect.set(x3, muteRect.bottom + gap, x3 + rightW, pad + colH);

            drawMediaCard(cv, mediaCardRect, card, pressBg, fg, sub, accent);
            drawMuteCard(cv, muteRect, card, pressBg, fg, accent, warn);
            drawIconsCard(cv, iconsCardRect, card, pressBg, fg, accent);
        }

        if (carPickerOpen) {
            drawCarPickerOverlay(cv, w, h, bg, card, pressBg, divider, fg, sub, accent);
        } else if (drawerOpen) {
            drawDrawerOverlay(cv, w, h, bg, card, pressBg, divider, fg, sub, accent);
        }
    }

    private void drawGauge(Canvas cv, int card, int divider, int fg, int sub, int accent,
                           int litDot, int unlitDot, int warn) {
        String shape = Prefs.str(c, Prefs.CAR_SHAPE, "suv");
        int carColor = Prefs.integer(c, Prefs.CAR_COLOR, night ? 0xFFBDC3C7 : 0xFFFF3B30);
        boolean mph = "mph".equals(Prefs.str(c, Prefs.UNITS, "kmh"));
        gauge.draw(cv, gaugeRect, trip.displaySpeedKmh(), Prefs.effectiveSpeedLimit(c),
                mph, night, trip, shape, carColor, card, divider, fg, sub, accent, litDot, unlitDot, warn,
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
        text.setTextSize(Math.max(dp(20), Math.min(dp(34), dtH * 0.42f)));
        text.setColor(fg);
        drawEllipsis(cv, timeStr, dateTimeCardRect.left + dp(18),
                dateTimeCardRect.centerY() + text.getTextSize() * 0.35f, dtMidX - dateTimeCardRect.left - dp(24));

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
        int sil = night ? 0x66B0BEC5 : 0x6637474F;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(sil);
        if (envType == WeatherClient.ENV_CITY) {
            float[][] blds = {{0.52f, 0.32f, 0.10f}, {0.63f, 0.42f, 0.09f}, {0.73f, 0.26f, 0.11f},
                    {0.85f, 0.38f, 0.10f}, {0.38f, 0.22f, 0.11f}};
            for (float[] bd : blds) {
                float bx = l + w * bd[0], bw = w * bd[2], bh = h * bd[1];
                cv.drawRect(bx, b - bh, bx + bw, b, paint);
            }
            drawTinyCar(cv, l + w * 0.68f, b - dp(5), dp(16), night ? 0x88FFD60A : 0x771C1C1E);
        } else if (envType == WeatherClient.ENV_HIGHWAY) {
            cv.drawRect(l, b - dp(6), r, b, paint);
            drawTinyTree(cv, l + w * 0.56f, b - dp(5), dp(18), sil);
            drawTinyTree(cv, l + w * 0.88f, b - dp(5), dp(22), sil);
            drawTinyCar(cv, l + w * 0.66f, b - dp(7), dp(17), night ? 0x88FF453A : 0x771C1C1E);
            drawTinyCar(cv, l + w * 0.80f, b - dp(7), dp(14), night ? 0x88FFFFFF : 0x661C1C1E);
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
        cv.drawRoundRect(new RectF(cx - cw * 0.5f, baseY - ch, cx + cw * 0.5f, baseY), dp(2), dp(2), paint);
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
    RectF mediaCardBounds() { return new RectF(mediaCardRect); }
    RectF mapCardBounds() { return new RectF(mapCardRect); }
    boolean isOverlayOpen() { return drawerOpen || carPickerOpen; }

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
                ctrlCol = col(0xFF007AFF, 0xFF0A84FF);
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
        float top = pad;
        cv.save();
        cv.clipRect(0, top, w, h);
        drawerCols = w >= dp(900) ? 5 : (w >= dp(640) ? 4 : 3);
        float cellW = (w - pad * 2 - gap * (drawerCols - 1)) / drawerCols;
        drawerRowH = dp(76);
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
            drawRound(cv, r, dp(22), card);
            Drawable d = app.icon(c.getPackageManager());
            if (d != null) {
                int s = (int) dp(34);
                int ix = (int) (x + dp(12));
                int iy = (int) (y + (drawerRowH - s) / 2f);
                d.setBounds(ix, iy, ix + s, iy + s);
                d.draw(cv);
            }
            text.setTextAlign(Paint.Align.LEFT);
            text.setTypeface(boldFace);
            text.setTextSize(dp(13));
            text.setColor(isHidden ? sub : fg);
            drawEllipsis(cv, (isHidden ? "(hidden) " : "") + app.label,
                    x + dp(56), y + drawerRowH * 0.57f, cellW - dp(66));
        }
        cv.restore();
    }

    // ---- Inline "Your car" picker matching 4-your-car.png ----
    private void drawCarPickerOverlay(Canvas cv, int w, int h, int bg, int card, int pressBg,
                                      int divider, int fg, int sub, int accent) {
        cv.drawColor(bg);
        float pad = dp(12);
        RectF panel = new RectF(pad, pad, w - pad, h - pad);
        drawRound(cv, panel, dp(18), card);

        float headH = dp(68);
        carCloseRect.set(panel.right - headH, panel.top, panel.right, panel.top + headH);
        paint.setColor(divider);
        paint.setStrokeWidth(dp(1));
        cv.drawLine(panel.left, panel.top + headH, panel.right, panel.top + headH, paint);
        cv.drawLine(carCloseRect.left, panel.top, carCloseRect.left, panel.top + headH, paint);

        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(30));
        text.setColor(fg);
        cv.drawText("Your car", panel.left + dp(24), panel.top + headH * 0.50f, text);
        CarPresets.Preset preset = CarPresets.get(Prefs.str(c, Prefs.CAR_MODEL, "swift"));
        text.setTypeface(medFace);
        text.setTextSize(dp(12));
        text.setColor(sub);
        cv.drawText(CarPresets.displayName(c) + "  |  " + String.format(java.util.Locale.US, "%.1f km/l", Prefs.flt(c, Prefs.CAR_MILEAGE, preset.mileageKmpl))
                + "  |  " + Prefs.integer(c, Prefs.CAR_MAX_SPEED, preset.maxSpeedKmh) + " km/h max", panel.left + dp(24), panel.top + headH * 0.82f, text);
        drawCloseIcon(cv, carCloseRect.centerX(), carCloseRect.centerY(), dp(24), accent);

        String curShape = Prefs.str(c, Prefs.CAR_SHAPE, "suv");
        int curColor = Prefs.integer(c, Prefs.CAR_COLOR, night ? 0xFFBDC3C7 : 0xFFFF3B30);

        float shapeTop = panel.top + headH;
        float shapeH = (panel.height() - headH) * 0.44f;
        float sw = panel.width() / 4f;
        for (int i = 0; i < 4; i++) {
            carShapeRects[i].set(panel.left + i * sw, shapeTop, panel.left + (i + 1) * sw, shapeTop + shapeH);
            if (pressed == HIT_CAR_SHAPE_BASE + i) drawRound(cv, carShapeRects[i], dp(10), pressBg);
            Bitmap b = pickerArt.get(SHAPE_KEYS[i], curColor, night);
            float maxW = sw - dp(24), maxH = shapeH - dp(46);
            float sc = Math.min(maxW / b.getWidth(), maxH / b.getHeight());
            float dw = b.getWidth() * sc, dh = b.getHeight() * sc;
            cv.drawBitmap(b, null, new RectF(carShapeRects[i].centerX() - dw / 2f,
                    carShapeRects[i].top + dp(14) + (maxH - dh) / 2f,
                    carShapeRects[i].centerX() + dw / 2f,
                    carShapeRects[i].top + dp(14) + (maxH + dh) / 2f), paint);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(dp(15));
            text.setColor(fg);
            cv.drawText(SHAPE_LABELS[i], carShapeRects[i].centerX(), carShapeRects[i].bottom - dp(18), text);
            if (SHAPE_KEYS[i].equals(curShape)
                    || (i == 0 && "hatchback".equals(curShape))) {
                paint.setColor(accent);
                cv.drawRect(carShapeRects[i].centerX() - dp(32), carShapeRects[i].bottom - dp(8),
                        carShapeRects[i].centerX() + dp(32), carShapeRects[i].bottom - dp(4), paint);
            }
        }

        float colorTop = shapeTop + shapeH;
        float colorH = (panel.height() - headH) * 0.24f;
        paint.setColor(divider);
        cv.drawLine(panel.left, colorTop, panel.right, colorTop, paint);
        float cw = panel.width() / 8f;
        for (int i = 0; i < 8; i++) {
            carColorRects[i].set(panel.left + i * cw, colorTop, panel.left + (i + 1) * cw, colorTop + colorH);
            float cr = Math.min(dp(18), Math.min(cw, colorH) * 0.28f);
            paint.setColor(CarArt.COLORS[i]);
            cv.drawCircle(carColorRects[i].centerX(), colorTop + colorH * 0.42f, cr, paint);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(medFace);
            text.setTextSize(dp(11));
            text.setColor(sub);
            cv.drawText(COLOR_LABELS[i], carColorRects[i].centerX(), colorTop + colorH * 0.80f, text);
            if (CarArt.COLORS[i] == curColor) {
                paint.setColor(accent);
                cv.drawRect(carColorRects[i].centerX() - dp(16), colorTop + colorH - dp(6),
                        carColorRects[i].centerX() + dp(16), colorTop + colorH - dp(2), paint);
            }
        }

        float presetTop = colorTop + colorH;
        float presetH = (panel.height() - headH) * 0.14f;
        paint.setColor(divider);
        cv.drawLine(panel.left, presetTop, panel.right, presetTop, paint);
        String[] presetIds = {"swift","baleno","brezza","custom"};
        String[] presetLabels = {"Swift","Baleno","Brezza","Custom"};
        String curModel = Prefs.str(c, Prefs.CAR_MODEL, "swift");
        float pw = panel.width() / 4f;
        for (int i = 0; i < 4; i++) {
            carPresetRects[i].set(panel.left + i * pw, presetTop, panel.left + (i + 1) * pw, presetTop + presetH);
            boolean sel = presetIds[i].equals(curModel);
            if (pressed == HIT_CAR_PRESET_BASE + i) drawRound(cv, carPresetRects[i], dp(8), pressBg);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(dp(14));
            text.setColor(sel ? accent : fg);
            cv.drawText(presetLabels[i], carPresetRects[i].centerX(), presetTop + presetH * 0.45f, text);
            CarPresets.Preset pp = CarPresets.get(presetIds[i]);
            text.setTypeface(medFace);
            text.setTextSize(dp(10));
            text.setColor(sub);
            String spec = pp.mileageKmpl > 0 ? String.format(java.util.Locale.US, "%.1f km/l | %d km/h", pp.mileageKmpl, pp.maxSpeedKmh) : "set your own";
            cv.drawText(spec, carPresetRects[i].centerX(), presetTop + presetH * 0.75f, text);
            if (sel) {
                paint.setColor(accent);
                cv.drawRect(carPresetRects[i].centerX() - dp(24), presetTop + presetH - dp(4),
                        carPresetRects[i].centerX() + dp(24), presetTop + presetH - dp(2), paint);
            }
        }

        float photoTop = presetTop + presetH;
        carPhotoRect.set(panel.left, photoTop, panel.right, panel.bottom);
        paint.setColor(divider);
        cv.drawLine(panel.left, photoTop, panel.right, photoTop, paint);
        if (pressed == HIT_CAR_PHOTO) drawRoundBottom(cv, carPhotoRect, dp(18), pressBg);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(boldFace);
        text.setTextSize(dp(20));
        text.setColor(fg);
        cv.drawText("Use your own picture", panel.left + dp(24), photoTop + carPhotoRect.height() * 0.44f, text);
        text.setTypeface(medFace);
        text.setTextSize(dp(13));
        text.setColor(sub);
        cv.drawText("Opens Settings to pick a photo (plain background removed)", panel.left + dp(24),
                photoTop + carPhotoRect.height() * 0.72f, text);
        // Plus icon
        stroke.setColor(accent);
        stroke.setStrokeWidth(dp(2.5f));
        float px = panel.right - dp(44), py = carPhotoRect.centerY(), ps = dp(12);
        cv.drawLine(px - ps, py, px + ps, py, stroke);
        cv.drawLine(px, py - ps, px, py + ps, stroke);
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

    private void drawCloseIcon(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setColor(color);
        stroke.setStrokeWidth(Math.max(dp(2.5f), sz * 0.10f));
        float r = sz * 0.4f;
        cv.drawLine(cx - r, cy - r, cx + r, cy + r, stroke);
        cv.drawLine(cx + r, cy - r, cx - r, cy + r, stroke);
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

    private void drawRoundBottom(Canvas cv, RectF r, float rad, int fill) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        float[] radii = {0, 0, 0, 0, rad, rad, rad, rad};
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

    private static String formatElapsed(long ms) {
        long mins = Math.max(0, ms / 60000);
        if (mins < 60) return mins + " min parked";
        return (mins / 60) + "h " + (mins % 60) + "m parked";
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
        if (carPickerOpen) {
            if (carCloseRect.contains(x, y)) return HIT_CAR_CLOSE;
            for (int i = 0; i < 4; i++) if (carShapeRects[i].contains(x, y)) return HIT_CAR_SHAPE_BASE + i;
            for (int i = 0; i < 8; i++) if (carColorRects[i].contains(x, y)) return HIT_CAR_COLOR_BASE + i;
            for (int i = 0; i < 4; i++) if (carPresetRects[i].contains(x, y)) return HIT_CAR_PRESET_BASE + i;
            if (carPhotoRect.contains(x, y)) return HIT_CAR_PHOTO;
            return -1;
        }
        if (drawerOpen) {
            for (int i = 0; i < 5; i++) if (drawerBtns[i].contains(x, y)) return HIT_DRAWER_CAR + i;
            for (RectF r : drawerAppRects) if (r.contains(x, y)) return HIT_DRAWER_APP;
            return -1;
        }
        if (gaugeRect.contains(x, y)) return HIT_GAUGE;
        if (mapTopRect.contains(x, y)) return HIT_MAP;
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
        for (int i = 0; i < QUICK_COUNT; i++) if (iconRects[i].contains(x, y)) return HIT_ICON_BASE + i;
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        float x = ev.getX(), y = ev.getY();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchX = x; downY = y; scrolling = false;
                pressed = hitTest(x, y);
                boolean canLong = pressed == HIT_GAUGE
                        || pressed == HIT_MAP
                        || pressed == HIT_MEDIA_CARD
                        || (pressed >= HIT_ICON_BASE && pressed < HIT_ICON_BASE + 4)
                        || pressed == HIT_DRAWER_APP;
                longPressTarget = canLong ? pressed : -1;
                handler.removeCallbacks(longPress);
                if (canLong) handler.postDelayed(longPress, 550);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (drawerOpen && !carPickerOpen && Math.abs(y - downY) > dp(10)) {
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
                boolean ok = target >= 0 && target == pressed && !scrolling;
                pressed = -1;
                longPressTarget = -1;
                if (ok) activate(target, x, y);
                else if (drawerOpen && !carPickerOpen && !scrolling && target == -1
                        && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                    closeDrawer();
                }
                invalidate();
                return true;
        }
        return true;
    }

    private void activate(int t, float x, float y) {
        if (t >= HIT_CAR_SHAPE_BASE && t < HIT_CAR_SHAPE_BASE + 4) {
            Prefs.setStr(c, Prefs.CAR_SHAPE, SHAPE_KEYS[t - HIT_CAR_SHAPE_BASE]);
            return;
        }
        if (t >= HIT_CAR_COLOR_BASE && t < HIT_CAR_COLOR_BASE + 8) {
            Prefs.setInt(c, Prefs.CAR_COLOR, CarArt.COLORS[t - HIT_CAR_COLOR_BASE]);
            return;
        }
        if (t >= HIT_CAR_PRESET_BASE && t < HIT_CAR_PRESET_BASE + 4) {
            String[] ids = {"swift","baleno","brezza","custom"};
            int idx = t - HIT_CAR_PRESET_BASE;
            if (idx >= 0 && idx < ids.length) {
                CarPresets.apply(c, CarPresets.get(ids[idx]));
                invalidate();
                carPickerOpen = false;
                actions.onOverlayVisibilityChanged();
                actions.openOdoEditor(); // after choosing car, set values one by one
            }
            return;
        }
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
                    showTripEditPopup(gauge.statsPage() == 1);
                    break;
                }
                if (gauge.fuelStatRect().contains(x, y)) {
                    showFuelEditPopup();
                    break;
                }
                if (gauge.gearVoiceRect().contains(x, y)) {
                    actions.toggleGearVoice();
                    Toast.makeText(c, actions.isGearVoiceEnabled() ? "Gear voice on" : "Gear voice off", Toast.LENGTH_SHORT).show();
                    break;
                }
                carPickerOpen = true; actions.onOverlayVisibilityChanged();
                break;
            case HIT_MAP:
                actions.openFullMap(null);
                break;
            case HIT_WORK: {
                String wk = Prefs.str(c, Prefs.WORK_GEO, "").trim();
                if (!wk.isEmpty()) actions.openInCardMap(wk); else showGeoPrompt(Prefs.WORK_GEO, "Work address");
                break;
            }
            case HIT_HOME: {
                String hm = Prefs.str(c, Prefs.HOME_GEO, "").trim();
                if (!hm.isEmpty()) actions.openInCardMap(hm); else showGeoPrompt(Prefs.HOME_GEO, "Home address");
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
            case HIT_DRAWER_CAR:    drawerOpen = false; carPickerOpen = true; actions.onOverlayVisibilityChanged(); break;
            case HIT_DRAWER_ENGINE: closeDrawer(); actions.openEngine(); break;
            case HIT_DRAWER_SETTINGS: closeDrawer(); actions.openSettings(); break;
            case HIT_DRAWER_HOME:   closeDrawer(); actions.stockHome(); break;
            case HIT_DRAWER_CLOSE:  closeDrawer(); break;
            case HIT_DRAWER_APP:    launchDrawerApp(x, y); break;
            case HIT_CAR_CLOSE:     carPickerOpen = false; actions.onOverlayVisibilityChanged(); break;
            case HIT_CAR_PHOTO:     carPickerOpen = false; actions.onOverlayVisibilityChanged(); actions.openSettings(); break;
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

    private static String buildInitialWeatherSummary(WeatherClient.Info info) {
        if (info.text == null || info.text.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("Current weather");
        if (!Float.isNaN(info.celsius)) sb.append(", ").append(Math.round(info.celsius)).append(" degrees");
        sb.append(", ").append(info.text).append('.');
        return sb.toString();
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

    private void toggleParkingTimer() {
        long start = Prefs.lng(c, Prefs.PARKING_START, 0);
        if (start > 0) {
            Prefs.setLng(c, Prefs.PARKING_START, 0);
            Toast.makeText(c, "Parking timer stopped", Toast.LENGTH_SHORT).show();
        } else {
            Prefs.setLng(c, Prefs.PARKING_START, System.currentTimeMillis());
            Toast.makeText(c, "Parking timer started", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchSearch(String query) {
        actions.openInCardMap("search:" + query);
    }

    private void showTripEditPopup(final boolean isTripB) {
        final String title = isTripB ? "Trip B" : "Trip A";
        final float cur = isTripB ? trip.tripBKm() : trip.tripAKm();
        showStyledValuePopup(title, "Distance in km", String.format(java.util.Locale.US, "%.1f", cur),
                null, "km", true, false, 0f, 0f, null, val -> {
                    if (isTripB) trip.setTripBKm(val);
                    else trip.setTripAKm(val);
                    invalidate();
                }, () -> {
                    if (isTripB) trip.resetTripB();
                    else trip.resetTripA();
                    invalidate();
                });
    }

    private void showFuelEditPopup() {
        float tank = Prefs.tankCapacity(c);
        final float maxTank = tank > 0f ? tank : 37f;
        final float cur = Math.min(maxTank, Math.max(0f, Prefs.flt(c, Prefs.CAR_FUEL_L, 0f)));
        String sub = String.format(java.util.Locale.US, "Current: %.1f / %.0f L  ·  Enter litres to refuel", cur, maxTank);
        String warning = cur >= maxTank - 0.05f
                ? String.format(java.util.Locale.US, "Tank is full (%.0f L) — cannot add fuel; current fuel is kept.", maxTank)
                : (cur > 0f ? String.format(java.util.Locale.US,
                        "Tank already has %.1f L — you can add up to %.1f L (capacity %.0f L).", cur, maxTank - cur, maxTank) : null);
        showStyledValuePopup("Refuel", sub, "", "0.0", "L", false, true, cur, maxTank, warning, val -> {
            float nextFuel = Math.max(0f, val);
            Prefs.setFlt(c, Prefs.CAR_FUEL_L, nextFuel);
            if (nextFuel > 5.0f && maxTank > 0f && (nextFuel / maxTank) > 0.16f) {
                Prefs.setLng(c, Prefs.LOW_FUEL_VOICE_AT, 0L);
            }
            float mileage = Prefs.flt(c, Prefs.CAR_MILEAGE,
                    CarPresets.get(Prefs.str(c, Prefs.CAR_MODEL, "swift")).mileageKmpl);
            float next = Prefs.flt(c, Prefs.CAR_NEXT_REFUEL_KM, 0f);
            if (next > 0f && next <= trip.odoKm() && mileage > 0f) {
                Prefs.setFlt(c, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (nextFuel * mileage));
            }
            invalidate();
        }, null);
    }

    private interface FloatConsumer { void accept(float v); }

    private static float parseLitres(String s) {
        try {
            float v = Float.parseFloat(s.trim());
            return (Float.isNaN(v) || Float.isInfinite(v) || v < 0f) ? -1f : v;
        } catch (Throwable ignored) { return -1f; }
    }

    private void showStyledValuePopup(String title, String subtitle, String initial, String hint, String unit,
                                      boolean showReset, boolean isAddFuel, final float currentFuel, final float maxTank,
                                      String warning, FloatConsumer onSave, Runnable onReset) {
        ThemePalette pal = ThemePalette.of(c);
        android.widget.LinearLayout card = new android.widget.LinearLayout(c);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setPadding((int) dp(20), (int) dp(18), (int) dp(20), (int) dp(16));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(pal.card);
        bg.setCornerRadius(dp(20));
        bg.setStroke((int) dp(1), pal.night ? 0x33FFFFFF : 0x1A000000);
        card.setBackground(bg);

        android.widget.TextView tvTitle = new android.widget.TextView(c);
        tvTitle.setText(title);
        tvTitle.setTextSize(19);
        tvTitle.setTextColor(pal.fg);
        tvTitle.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        card.addView(tvTitle);

        android.widget.TextView tvSub = new android.widget.TextView(c);
        tvSub.setText(subtitle);
        tvSub.setTextSize(12);
        tvSub.setTextColor(pal.sub);
        tvSub.setPadding(0, (int) dp(2), 0, (int) dp(8));
        card.addView(tvSub);

        if (warning != null) {
            android.widget.TextView warnTv = new android.widget.TextView(c);
            warnTv.setText(warning);
            warnTv.setTextSize(12);
            warnTv.setTextColor(0xFFFF9F0A);
            warnTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            warnTv.setPadding(0, 0, 0, (int) dp(10));
            card.addView(warnTv);
        }

        android.widget.LinearLayout inputRow = new android.widget.LinearLayout(c);
        inputRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        inputRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        inputRow.setPadding((int) dp(14), (int) dp(10), (int) dp(14), (int) dp(10));
        android.graphics.drawable.GradientDrawable inBg = new android.graphics.drawable.GradientDrawable();
        inBg.setColor(pal.night ? 0xFF1C1C1E : 0xFFF2F2F7);
        inBg.setCornerRadius(dp(14));
        inBg.setStroke((int) dp(1.2f), pal.accent);
        inputRow.setBackground(inBg);

        if (isAddFuel) {
            android.widget.TextView plusTv = new android.widget.TextView(c);
            plusTv.setText("+");
            plusTv.setTextSize(22);
            plusTv.setTextColor(pal.accent);
            plusTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            plusTv.setPadding(0, 0, (int) dp(6), 0);
            inputRow.addView(plusTv);
        }

        final android.widget.EditText et = new android.widget.EditText(c);
        et.setBackground(null);
        et.setTextColor(pal.fg);
        et.setHintTextColor(pal.sub);
        et.setTextSize(22);
        et.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        if (isAddFuel) {
            et.setFilters(new android.text.InputFilter[]{
                    FuelInput.decimal(Math.max(0f, maxTank - currentFuel), false, true)
            });
        }
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        et.setSingleLine(true);
        if (hint != null) et.setHint(hint);
        et.setText(initial);
        et.setSelection(et.getText().length());
        et.setPadding(0, 0, (int) dp(8), 0);
        inputRow.addView(et, new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.TextView tvUnit = new android.widget.TextView(c);
        tvUnit.setText(unit);
        tvUnit.setTextSize(15);
        tvUnit.setTextColor(pal.sub);
        tvUnit.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        inputRow.addView(tvUnit);
        card.addView(inputRow);

        final android.widget.TextView errTv = new android.widget.TextView(c);
        errTv.setTextSize(12);
        errTv.setTextColor(0xFFFF453A);
        errTv.setText("Wrong value — enter litres to add (e.g. 10). Fuel unchanged.");
        final String overCapacityErr = String.format(java.util.Locale.US,
                "Exceeds tank capacity (%.0f L) — no fuel added, current fuel kept.", maxTank);
        errTv.setPadding((int) dp(4), (int) dp(8), 0, 0);
        errTv.setVisibility(android.view.View.GONE);
        card.addView(errTv);

        final android.widget.TextView previewTv = isAddFuel ? new android.widget.TextView(c) : null;
        if (isAddFuel && previewTv != null) {
            previewTv.setText(String.format(java.util.Locale.US, "New total: %.1f / %.0f L", currentFuel, maxTank));
            previewTv.setTextSize(13);
            previewTv.setTextColor(pal.accent);
            previewTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            previewTv.setPadding((int) dp(4), (int) dp(8), 0, 0);
            card.addView(previewTv);
            et.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(android.text.Editable s) {
                    errTv.setVisibility(android.view.View.GONE);
                    float add = parseLitres(s.toString());
                    if (add < 0f) {
                        previewTv.setTextColor(pal.sub);
                        previewTv.setText("Enter litres to add (e.g. 10)");
                        return;
                    }
                    float sum = currentFuel + add;
                    if (maxTank > 0f && sum > maxTank) {
                        previewTv.setTextColor(0xFFFF453A);
                        previewTv.setText("Exceeds capacity — no fuel will be added");
                    } else {
                        previewTv.setTextColor(pal.accent);
                        previewTv.setText(String.format(java.util.Locale.US, "New total: %.1f / %.0f L", sum, maxTank));
                    }
                }
            });
        }

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(c);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        btnRow.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
        android.widget.LinearLayout.LayoutParams brLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = (int) dp(14);
        card.addView(btnRow, brLp);

        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(c).setView(card).create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        if (showReset && onReset != null) {
            android.widget.TextView rst = styledPopupBtn("Reset 0", 0xFFFF453A, pal.night ? 0x22FF453A : 0x18FF3B30);
            rst.setOnClickListener(v -> { onReset.run(); dlg.dismiss(); });
            android.widget.LinearLayout.LayoutParams rlp = new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.rightMargin = (int) dp(8);
            btnRow.addView(rst, rlp);
        }

        android.widget.TextView cancel = styledPopupBtn("Cancel", pal.sub, pal.night ? 0xFF2C2C2E : 0xFFE5E5EA);
        cancel.setOnClickListener(v -> dlg.dismiss());
        android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = (int) dp(8);
        btnRow.addView(cancel, clp);

        android.widget.TextView save = styledPopupBtn(isAddFuel ? "Refuel" : "Save", 0xFFFFFFFF, pal.accent);
        save.setOnClickListener(v -> {
            float val = parseLitres(et.getText().toString());
            if (val < 0f || (isAddFuel && val <= 0f)) {
                errTv.setVisibility(android.view.View.VISIBLE);
                return;
            }
            float next = isAddFuel ? (currentFuel + val) : val;
            if (isAddFuel && maxTank > 0f && next > maxTank + 0.001f) {
                errTv.setText(overCapacityErr);
                errTv.setVisibility(android.view.View.VISIBLE);
                return;
            }
            onSave.accept(next);
            dlg.dismiss();
        });
        btnRow.addView(save);
        dlg.show();
    }

    private android.widget.TextView styledPopupBtn(String label, int fgColor, int bgColor) {
        android.widget.TextView tv = new android.widget.TextView(c);
        tv.setText(label);
        tv.setTextSize(14);
        tv.setTextColor(fgColor);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        tv.setPadding((int) dp(16), (int) dp(9), (int) dp(16), (int) dp(9));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(12));
        tv.setBackground(bg);
        return tv;
    }

    private void showGeoPrompt(final String key, final String title) {
        final EditText et = new EditText(c);
        et.setHint("Address or lat,lon (or pick on map)");
        et.setText(Prefs.str(c, key, ""));
        new AlertDialog.Builder(c).setTitle(title).setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    Prefs.setStr(c, key, et.getText().toString().trim());
                    invalidate();
                })
                .setNeutralButton("Pick on map", (d, w) -> {
                    String manual = et.getText().toString().trim();
                    if (!manual.isEmpty()) Prefs.setStr(c, key, manual);
                    actions.beginPickGeo(key, title);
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
                    new android.app.AlertDialog.Builder(c)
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
        PopupMenu menu = new PopupMenu(c, this);
        menu.getMenu().add("Your car (shape & colour)");
        menu.getMenu().add("Engine data (OBD-II)");
        menu.getMenu().add("Switch to " + (night ? "Light" : "Dark") + " mode");
        menu.getMenu().add("Reset trip computer");
        menu.getMenu().add("Settings");
        menu.getMenu().add("Stock home");
        menu.setOnMenuItemClickListener(item -> {
            String s = item.getTitle().toString();
            if (s.startsWith("Your car")) { carPickerOpen = true; actions.onOverlayVisibilityChanged(); invalidate(); }
            else if (s.startsWith("Engine")) actions.openEngine();
            else if (s.startsWith("Switch")) toggleTheme();
            else if (s.startsWith("Reset")) { trip.reset(); invalidate(); }
            else if (s.startsWith("Stock")) actions.stockHome();
            else actions.openSettings();
            return true;
        });
        menu.show();
    }
}
