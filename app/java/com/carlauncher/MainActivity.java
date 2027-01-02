package com.carlauncher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/** The home screen activity. Glue between UI, media, GPS, vehicle bridge, and optional in-card video WebView. */
public final class MainActivity extends android.app.Activity implements HomeView.Actions {
    private static final int REQ_LOCATION = 10;
    private static final int REQ_PICK_TILE = 42;
    private static final int REQ_PICK_BUTTON = 43;
    private static final int REQ_PICK_VIDEO = 44;
    private static final int REQ_HOME_ROLE = 45;
    private boolean defaultHomePrompted;

    private FrameLayout root;
    private HomeView view;
    private FrameLayout videoHost;
    private WebView videoWeb;
    private android.widget.VideoView localVideo;
    private View videoCustomView;
    private WebChromeClient.CustomViewCallback videoCustomCb;
    private View videoCloseBtn;
    private View videoCtrlPill;
    private TextView videoFullBtn;
    private boolean videoOpen;
    private boolean videoIsLocal;
    private boolean videoFullscreen;
    private boolean videoControlsVisible;
    private FrameLayout bgVideoOverlay;
    private final Runnable hideVideoControls = new Runnable() {
        @Override public void run() { setVideoControlsVisible(false); }
    };
    private NavVoice navVoice;
    private BtCallMonitor btMonitor;
    private View btCallBanner;
    // Drive alerts: overspeed warning + gear shift voice (works without map/nav)
    private int lastAnnouncedGear = -1;
    private long lastOverspeedVoiceMs = 0;
    private long lastGearVoiceMs = 0;
    private final android.content.BroadcastReceiver obdUpdateReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context ctx, Intent intent) {
            if (view != null) view.invalidate();
        }
    };
    /** Route progress and spoken directions. Keeps going behind other apps while a route is running. */
    private final Runnable routeTick = new Runnable() {
        @Override public void run() {
            if (trip != null && trip.hasCoords() && RouteClient.active()) {
                RouteClient.update(MainActivity.this, trip.latitude(), trip.longitude(), trip.speedKmh(), trip.bearingDeg(), trip.fixAgeS(),
                        err -> { if (view != null) view.invalidate(); });
            }
            java.util.List<String> cues = RouteClient.takeCues(MainActivity.this, trip == null ? 0f : trip.speedKmh());
            if (Prefs.bool(MainActivity.this, Prefs.NAV_VOICE, true)) {
                VoiceClips.enqueueNav(MainActivity.this, cues);
            }
            if (RouteClient.takeArrived()) Toast.makeText(MainActivity.this, "You have arrived", Toast.LENGTH_LONG).show();
            uiHandler.postDelayed(this, RouteClient.active() ? 200 : 1500);
        }
    };
    private final Runnable driveAlertTick = new Runnable() {
        @Override public void run() {
            checkDriveAlerts();
            uiHandler.postDelayed(this, (trip != null && trip.displaySpeedKmh() > 2f) ? 700 : 1200);
        }
    };
    private long lastPausedAtMs;
    private MediaHub media;
    private TripTracker trip;
    private AudioManager audio;
    private int pendingSlot = -1;
    private boolean pendingButton;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable videoBoundsSync = new Runnable() {
        @Override public void run() {
            if (videoOpen) {
                syncVideoOverlay();
                uiHandler.postDelayed(this, 2500);
            }
        }
    };

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashLogger();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        trip = TripTracker.shared(this);
        media = new MediaHub(this, new MediaHub.Callback() {
            @Override public void onChanged() {
                if (videoOpen && media != null && media.otherPlaying()) {
                    android.util.Log.i("CarLauncher", "Video closed: other media is playing");
                    closeInCardVideo();
                }
                if (view != null) view.invalidate();
            }
        });
        root = new FrameLayout(this);
        view = new HomeView(this, this, media, trip);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        if (Prefs.bool(this, Prefs.MUTE, false)) audio.setStreamMute(AudioManager.STREAM_MUSIC, true);
        if (!Prefs.bool(this, "parking_manual_v1", false)) {
            Prefs.setBool(this, "parking_manual_v1", true);
            Prefs.setLng(this, Prefs.PARKING_START, 0);
        }
        if (!Prefs.bool(this, "swift_real_mileage_v1", false)) {
            Prefs.setBool(this, "swift_real_mileage_v1", true);
            if ("swift".equals(Prefs.str(this, Prefs.CAR_MODEL, "swift"))
                    && Prefs.flt(this, Prefs.CAR_MILEAGE, 24.8f) >= 23f) {
                Prefs.setFlt(this, Prefs.CAR_MILEAGE, 16.5f);
            }
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
        }
        ObdClient.start(this);
        ensureBtMonitor();
        btMonitor.start();
        DriveService.sync(this);
        Welcome.maybe(this);
        handleSimIntent(getIntent());
        if (!Prefs.bool(this, Prefs.SETUP_SEEN, false)) {
            Prefs.setBool(this, Prefs.SETUP_SEEN, true);
            startActivity(new Intent(this, SetupActivity.class));
        }
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                error.printStackTrace(new java.io.PrintWriter(sw));
                String text = sw.toString();
                Prefs.setStr(this, Prefs.CRASH, text.length() > 3000 ? text.substring(0, 3000) : text);
                Prefs.setLng(this, Prefs.CRASH_AT, System.currentTimeMillis());
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    @Override protected void onResume() {
        super.onResume();
        FloatingBackService.notifyActivity(true);
        if (lastPausedAtMs > 0 && System.currentTimeMillis() - lastPausedAtMs >= 45_000L) {
            Welcome.resetHeard();
            Welcome.maybe(this);
            if (view != null) view.resetWeatherAnnouncement();
        }
        DriveService.sync(this);
        view.onResume();
        applyWindowMode();
        FloatingBackService.sync(this);
        ObdClient.start(this);
        ensureBtMonitor();
        btMonitor.start();
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(obdUpdateReceiver, new android.content.IntentFilter("com.carlauncher.OBD_UPDATE"), RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(obdUpdateReceiver, new android.content.IntentFilter("com.carlauncher.OBD_UPDATE"));
            }
        } catch (Throwable ignored) {}
        if (media != null) media.refresh();
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.postDelayed(driveAlertTick, 1200);
        uiHandler.removeCallbacks(routeTick);
        uiHandler.post(routeTick);
        maybePromptDefaultHome();
        if (!updateBannerDismissed) {
            AppUpdater.checkSilently(this, (ver, ref) -> showUpdateBanner(ver));
        }
        if (videoOpen) {
            if (videoWeb != null && !videoIsLocal) markVideoSystemTransition();
            moveVideoToBgOverlay(false);
            if (videoWeb != null) { videoWeb.onResume(); if (!videoIsLocal) { videoWeb.resumeTimers(); scheduleBgResumeBurst(); } }
            syncVideoOverlay();
            uiHandler.removeCallbacks(videoBoundsSync);
            uiHandler.post(videoBoundsSync);
        }
    }

    @Override protected void onPause() {
        FloatingBackService.notifyActivity(false);
        lastPausedAtMs = System.currentTimeMillis();
        if (btMonitor != null) btMonitor.stop();
        try { unregisterReceiver(obdUpdateReceiver); } catch (Throwable ignored) {}

        uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
        // Keep videoWeb playing across Camera, Navigation, Settings, etc. until user pauses or closes it.
        if (videoOpen && videoWeb != null && !videoIsLocal && !isFinishing()) {
            markVideoSystemTransition();
            if (!onYouTube()) {
                moveVideoToBgOverlay(true);
                videoWeb.resumeTimers();
                scheduleBgResumeBurst();
            }
        }
        if (localVideo != null && localVideo.isPlaying()) localVideo.pause();
        view.onPause();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (videoOpen && videoWeb != null && !videoIsLocal && !isFinishing()) {
            if (!hasFocus) {
                markVideoSystemTransition();
                videoWeb.resumeTimers();
                if (!onYouTube()) scheduleBgResumeBurst();
            } else {
                // Returning from reverse camera / system overlay: restore and resume playback.
                moveVideoToBgOverlay(false);
                videoWeb.onResume();
                videoWeb.resumeTimers();
                syncVideoOverlay();
                scheduleBgResumeBurst();
            }
        }
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (view != null) view.onLowMemory();
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL || (level >= TRIM_MEMORY_BACKGROUND && !videoOpen)) {
            if (videoWeb != null && !videoOpen) closeInCardVideo();
        }
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
        closeInCardVideo();
        uiHandler.removeCallbacks(routeTick);
        if (navVoice != null) { navVoice.release(); navVoice = null; }
        view.onDestroy();
        media.close();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSimIntent(intent);
        view.closeDrawer();
        view.onResume();
    }

    private void handleSimIntent(Intent i) {
        if (i == null || trip == null) return;
        boolean changed = false;
        if (i.hasExtra("set_odo_km")) { trip.setOdoKm(i.getFloatExtra("set_odo_km", trip.odoKm())); changed = true; }
        if (i.hasExtra("set_trip_a_km")) { trip.setTripAKm(i.getFloatExtra("set_trip_a_km", trip.tripAKm())); changed = true; }
        if (i.hasExtra("set_trip_b_km")) { trip.setTripBKm(i.getFloatExtra("set_trip_b_km", trip.tripBKm())); changed = true; }
        if (i.hasExtra("reset_trip_a")) { trip.resetTripA(); changed = true; }
        if (i.hasExtra("reset_trip_b")) { trip.resetTripB(); changed = true; }
        changed = setF(i, "set_fuel_l", Prefs.CAR_FUEL_L) || changed;
        changed = setF(i, "set_tank_l", Prefs.CAR_TANK_L) || changed;
        changed = setF(i, "set_mileage", Prefs.CAR_MILEAGE) || changed;
        changed = setF(i, "set_avg", Prefs.CAR_AVG_MANUAL) || changed;
        changed = setF(i, "set_next_refuel_km", Prefs.CAR_NEXT_REFUEL_KM) || changed;
        if (i.hasExtra("set_speed_limit")) { Prefs.setInt(this, Prefs.SPEED_LIMIT, i.getIntExtra("set_speed_limit", 0)); changed = true; }
        if (i.hasExtra("set_model")) { String m = i.getStringExtra("set_model"); if (m != null) { CarPresets.apply(this, CarPresets.get(m)); changed = true; } }
        if (i.hasExtra("add_drive_km")) {
            float km = i.getFloatExtra("add_drive_km", 0f);
            float mins = i.getFloatExtra("drive_minutes", km > 0 ? (km / 50f) * 60f : 0f);
            float speed = i.getFloatExtra("drive_speed_kmh", mins > 0 ? (km / (mins / 60f)) : 0f);
            trip.addDrive(km, mins, speed);
            changed = true;
        }
        if (i.hasExtra("add_fuel_l")) {
            float add = i.getFloatExtra("add_fuel_l", 0f);
            if (add > 0f) {
                com.carlauncher.CarPresets.Preset preset = com.carlauncher.CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
                float tank = Prefs.flt(this, Prefs.CAR_TANK_L, preset.tankL);
                float cur = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
                float nf = cur + add;
                if (tank > 0f && nf > tank) {
                    Toast.makeText(this, "Refuel exceeds tank capacity — fuel unchanged", Toast.LENGTH_SHORT).show();
                } else {
                    Prefs.setFlt(this, Prefs.CAR_FUEL_L, Math.max(0f, nf));
                    float mileage = Prefs.flt(this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
                    float next = Prefs.flt(this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
                    if (next > 0f && next <= trip.odoKm() && mileage > 0f) {
                        Prefs.setFlt(this, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (nf * mileage));
                    }
                }
                changed = true;
            }
        }
        if (i.hasExtra("start_sim_km")) {
            float km = i.getFloatExtra("start_sim_km", 0f);
            float min = i.getFloatExtra("sim_min_kmh", 40f);
            float max = i.getFloatExtra("sim_max_kmh", 80f);
            boolean holdMax = i.getBooleanExtra("sim_hold_max", false);
            if (i.hasExtra("sim_scale") || holdMax) {
                float scale = i.hasExtra("sim_scale") ? i.getFloatExtra("sim_scale", 1f) : 15f;
                trip.startSimulation(km, min, max, scale, holdMax);
            } else {
                trip.startSimulation(km, min, max);
            }
            Toast.makeText(this, "Simulation started", Toast.LENGTH_SHORT).show();
            changed = true;
        }
        if (i.hasExtra("stop_sim")) { trip.stopSimulation(); Toast.makeText(this, "Simulation stopped", Toast.LENGTH_SHORT).show(); changed = true; }
        if (i.hasExtra("sim_reverse") && view != null && view.vehicle != null) {
            boolean rev = i.getBooleanExtra("sim_reverse", false);
            view.vehicle.setSimulatedReverse(rev);
            checkDriveAlerts();
            changed = true;
        }
        if (changed && view != null) view.invalidate();
    }
    private boolean setF(Intent i, String extra, String key) {
        if (!i.hasExtra(extra)) return false;
        Prefs.setFlt(this, key, i.getFloatExtra(extra, 0f));
        return true;
    }

    // Swift 5-speed manual: R, N, 1..5 (no 6th gear)
    private int gearForSpeed(float kmh) {
        if (kmh < 1f) return 0; // N
        if (kmh < 12f) return 1;
        if (kmh < 25f) return 2;
        if (kmh < 42f) return 3;
        if (kmh < 65f) return 4;
        return 5;
    }
    private boolean shouldSuggestUp(float kmh, int gear) {
        switch (gear) {
            case 1: return kmh >= 9f;
            case 2: return kmh >= 21f;
            case 3: return kmh >= 37f;
            case 4: return kmh >= 59f;
            default: return false; // 5th is top gear
        }
    }
    private boolean shouldSuggestDown(float kmh, int gear) {
        switch (gear) {
            case 2: return kmh <= 17f;
            case 3: return kmh <= 31f;
            case 4: return kmh <= 48f;
            case 5: return kmh <= 71f;
            default: return false;
        }
    }
    private int lastUpTarget = -1;
    private int lastDownTarget = -1;
    private int lastCurrentGear = -1;
    private boolean lastReverse = false;
    private float lastAlertSpeed = 0f;
    private int speedTrend = 0; // +1 accelerating, -1 decelerating
    private void checkDriveAlerts() {
        if (trip == null) return;
        float speed = trip.displaySpeedKmh();
        if (speed > 2f) {
            ensureNavVoice();
            if (navVoice != null) navVoice.warmup();
        }
        if (speed > lastAlertSpeed + 0.3f) {
            speedTrend = 1;
        } else if (speed < lastAlertSpeed - 0.3f) {
            speedTrend = -1;
        }
        lastAlertSpeed = speed;

        // Low fuel warning announcement (<= 4.5 L or <= 15% of tank, 10-min cooldown, resets on refuel)
        boolean fuelSet = Prefs.has(this, Prefs.CAR_FUEL_L);
        float tank = Prefs.flt(this, Prefs.CAR_TANK_L, 0f);
        if (tank <= 0f) tank = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift")).tankL;
        float fuelNow = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
        boolean lowFuel = fuelSet && tank > 0f && (fuelNow <= 4.5f || (fuelNow / tank) <= 0.15f);
        if (lowFuel) {
            long nowMs = System.currentTimeMillis();
            long lastLowFuelVoiceMs = Prefs.lng(this, Prefs.LOW_FUEL_VOICE_AT, 0L);
            if (nowMs - lastLowFuelVoiceMs >= 10L * 60_000L) {
                Prefs.setLng(this, Prefs.LOW_FUEL_VOICE_AT, nowMs);
                ensureNavVoice();
                if (navVoice != null) navVoice.announceQueued("Low fuel warning. Please refuel soon.");
            }
        } else if (fuelSet && tank > 0f && fuelNow > 5.0f && (fuelNow / tank) > 0.16f) {
            Prefs.setLng(this, Prefs.LOW_FUEL_VOICE_AT, 0L);
        }

        if (trip.hasCoords()) {
            WeatherClient.refreshRoadSpeedLimit(this, trip.latitude(), trip.longitude(), limitKmh -> {
                if (view != null) view.invalidate();
            });
        }
        boolean gearVoice = Prefs.bool(this, Prefs.GEAR_VOICE, false);
        int limit = Prefs.effectiveSpeedLimit(this);
        long now = System.currentTimeMillis();
        if (gearVoice && limit > 0 && speed > limit + 1f && speedTrend >= 0) {
            if (now - lastOverspeedVoiceMs > 8000) {
                ensureNavVoice();
                if (navVoice != null) navVoice.announceQueued("Warning. Speed limit " + limit + " kilometers per hour. Slow down.");
                lastOverspeedVoiceMs = now;
            }
        } else if (limit > 0 && speed < limit - 3f) {
            // allow next warning after user slows down
            if (now - lastOverspeedVoiceMs > 4000) lastOverspeedVoiceMs = now - 5000;
        }

        int gear = -1;
        boolean isReverse = false;
        if (view != null && view.vehicle != null) {
            String mg = view.vehicle.state().gear;
            isReverse = view.vehicle.state().reverse || "R".equals(mg);
            if (isReverse) {
                gear = 0;
            } else if ("1".equals(mg) || "2".equals(mg) || "3".equals(mg) || "4".equals(mg) || "5".equals(mg)) {
                gear = Integer.parseInt(mg);
            } else if ("N".equals(mg) || "P".equals(mg)) {
                gear = 0;
            }
        }
        if (!gearVoice) {
            // Keep gear tracking in sync but don't suppress future prompts while disabled.
            lastReverse = isReverse;
            if (isReverse || gear < 0 && speed < 1f) {
                lastCurrentGear = 0;
            } else {
                if (gear < 0) gear = gearForSpeed(speed);
                lastCurrentGear = Math.max(0, gear);
            }
            lastUpTarget = -1;
            lastDownTarget = -1;
            return;
        }
        if (isReverse) {
            if (!lastReverse) {
                lastReverse = true;
                ensureNavVoice();
                if (navVoice != null) navVoice.announceQueued("Reverse gear engaged.");
            }
            lastCurrentGear = 0;
            lastUpTarget = -1;
            lastDownTarget = -1;
            return;
        }
        lastReverse = false;
        if (gear < 0) gear = gearForSpeed(speed);
        if (gear <= 0) {
            lastCurrentGear = 0;
            lastUpTarget = -1;
            lastDownTarget = -1;
            return;
        }
        int prevGear = lastCurrentGear;
        lastCurrentGear = gear;

        if (speedTrend >= 0) {
            lastDownTarget = -1;
            int target = -1;
            if (shouldSuggestUp(speed, gear)) {
                target = gear + 1;
            } else if (prevGear > 0 && gear > prevGear && lastUpTarget != gear) {
                target = gear;
            }
            if (target >= 2 && target <= 5 && target != lastUpTarget) {
                ensureNavVoice();
                if (navVoice != null) navVoice.announceQueued("Shift up to gear " + target + ".");
                lastUpTarget = target;
            }
        } else {
            lastUpTarget = -1;
            int target = -1;
            if (shouldSuggestDown(speed, gear)) {
                target = gear - 1;
            } else if (prevGear > gear && lastDownTarget != gear) {
                target = gear;
            }
            if (target >= 1 && target <= 4 && target != lastDownTarget) {
                ensureNavVoice();
                if (navVoice != null) navVoice.announceQueued("Shift down to gear " + target + ".");
                lastDownTarget = target;
            }
        }
    }
    private void ensureBtMonitor() {
        if (btMonitor != null) return;
        btMonitor = new BtCallMonitor(this, new BtCallMonitor.Listener() {
            @Override public void onCallStateChanged(int state, String numberOrName) {
                uiHandler.post(() -> updateBtCallBanner(state, numberOrName));
            }
            @Override public void onBtConnectionChanged(String deviceName) {
                uiHandler.post(() -> {
                    if (media != null) media.refresh();
                    if (view != null) view.invalidate();
                });
            }
        });
    }

    private void ensureNavVoice() {
        if (navVoice == null) navVoice = new NavVoice(this);
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        if (req == REQ_LOCATION) {
            DriveService.sync(this);
            view.onResume();
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent ev) {
        if (VehicleBridge.handleKey(ev.getKeyCode(), media, audio)) return true;
        return super.dispatchKeyEvent(ev);
    }

    @Override public void onBackPressed() {
        goBack();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_VIDEO) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                openLocalVideoInCard(data.getData());
            }
            return;
        }
        if (req == REQ_HOME_ROLE) {
            if (isDefaultHome()) {
                Prefs.setBool(this, Prefs.OPEN_AT_START, true);
                Prefs.setBool(this, Prefs.HOME_PROMPT_SKIP, false);
                Toast.makeText(this, "Set as default launcher", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (res == RESULT_OK && data != null && pendingSlot >= 0) {
            String id = data.getStringExtra("id");
            if (req == REQ_PICK_TILE) {
                Prefs.tileOverride(this, pendingSlot, id == null ? "" : id);
                view.refreshTiles();
            } else if (req == REQ_PICK_BUTTON) {
                Prefs.setStr(this, Prefs.BUTTON + pendingSlot, id == null ? "" : id);
                view.invalidate();
            }
            Toast.makeText(this, "Updated", Toast.LENGTH_SHORT).show();
        }
        pendingSlot = -1;
        pendingButton = false;
    }

    private void applyWindowMode() {
        if (Prefs.bool(this, Prefs.IMMERSIVE, true)) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(0);
        }
    }

    // ---- One-tap in-card YouTube player (no popup dialog) ----
    @Override public void openInCardVideo() {
        if (!Prefs.internetAvailable(this)) {
            Toast.makeText(this, "Offline build: internet is off", Toast.LENGTH_SHORT).show();
            return;
        }
        if (videoOpen) {
            moveVideoToBgOverlay(false);
            closeInCardVideo();
            return;
        }
        if (false && trip.speedKmh() > 2f) {
            Toast.makeText(this, "Video card available while parked", Toast.LENGTH_SHORT).show();
            return;
        }
        String q = media.title();
        String url = (q != null && !q.trim().isEmpty())
                ? "https://m.youtube.com/results?search_query=" + android.net.Uri.encode(q)
                : "https://m.youtube.com";
        openWebInCard(url);
    }

    private String defaultWebUrlForActiveApp() {
        String pkg = media.packageName();
        String p = pkg == null ? "" : pkg.toLowerCase(java.util.Locale.US);
        String q = media.title();
        String enc = (q != null && !q.trim().isEmpty()) ? android.net.Uri.encode(q) : null;
        if (p.contains("youtube.music") || p.contains("youtubemusic")) {
            return enc != null ? "https://music.youtube.com/search?q=" + enc : "https://music.youtube.com";
        }
        if (p.contains("twitch")) return "https://m.twitch.tv";
        if (p.contains("vimeo")) return enc != null ? "https://vimeo.com/search?q=" + enc : "https://vimeo.com";
        if (p.contains("spotify")) return "https://open.spotify.com";
        if (p.contains("soundcloud")) return "https://m.soundcloud.com";
        if (p.contains("dailymotion")) return "https://www.dailymotion.com";
        return enc != null ? "https://m.youtube.com/results?search_query=" + enc : "https://m.youtube.com";
    }

    private void promptWebUrl() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("https://...");
        et.setText("https://");
        new TeslaDialog(this)
                .setTitle("Open web video / audio URL")
                .setView(et)
                .setPositiveButton("Open", (d, w) -> {
                    String u = et.getText().toString().trim();
                    if (!u.isEmpty()) {
                        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
                        openWebInCard(u);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private FrameLayout buildVideoHost() {
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(0xFF0A0808);
        final float rad = dp(14);
        host.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), videoFullscreen ? 0f : rad);
            }
        });
        host.setClipToOutline(true);
        return host;
    }

    private void attachVideoOverlayControls(FrameLayout host) {
        TextView closeBtn = floatChip("\u00D7", v -> closeInCardVideo());
        videoCloseBtn = closeBtn;
        closeBtn.setElevation(dp(12));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                (int) dp(30), (int) dp(30), Gravity.TOP | Gravity.END);
        clp.topMargin = (int) dp(5);
        clp.rightMargin = (int) dp(5);
        host.addView(closeBtn, clp);

        videoFullBtn = floatChip("\u2197", v -> { showVideoControlsTemporarily(); toggleVideoFullscreen(); });
        videoFullBtn.setElevation(dp(12));
        videoFullBtn.setOnLongClickListener(v -> {
            Intent active = media.openApp();
            closeInCardVideo();
            if (active != null) launchWithoutRecord(active);
            return true;
        });
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                (int) dp(30), (int) dp(30), Gravity.TOP | Gravity.START);
        flp.topMargin = (int) dp(5);
        flp.leftMargin = (int) dp(5);
        host.addView(videoFullBtn, flp);

        videoCtrlPill = null;
        setVideoControlsVisible(true);
    }

    private void openLocalVideoInCard(android.net.Uri uri) {
        if (media.isPlaying()) media.playPause();
        closeInCardVideo();

        videoIsLocal = true;
        videoHost = buildVideoHost();
        localVideo = new android.widget.VideoView(this);
        localVideo.setVideoURI(uri);
        localVideo.setOnPreparedListener(mp -> {
            mp.setLooping(true);
            localVideo.start();
        });
        localVideo.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(this, "Cannot play this video file", Toast.LENGTH_SHORT).show();
            closeInCardVideo();
            return true;
        });
        localVideo.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) showVideoControlsTemporarily();
            return true;
        });

        videoHost.addView(localVideo, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        attachVideoOverlayControls(videoHost);

        RectF b = view.mediaCardBounds();
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                Math.max(100, Math.round(b.width())), Math.max(100, Math.round(b.height())));
        hlp.leftMargin = Math.round(b.left);
        hlp.topMargin = Math.round(b.top);
        root.addView(videoHost, hlp);
        videoOpen = true;
        videoFullscreen = false;
        showVideoControlsTemporarily();
        uiHandler.postDelayed(videoBoundsSync, 300);
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.postDelayed(driveAlertTick, 1200);
        view.invalidate();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openWebInCard(String url) {
        if (media.isPlaying()) media.playPause();
        closeInCardVideo();

        videoIsLocal = false;
        videoHost = buildVideoHost();

        videoWeb = new WebView(this);
        // Window is already hardware accelerated; omit extra offscreen WebView FBO layer to save GPU RAM on 500MB devices
        videoWeb.setBackgroundColor(0xFF0A0808);
        WebSettings ws = videoWeb.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (android.os.Build.VERSION.SDK_INT >= 23) ws.setOffscreenPreRaster(false);
        videoWeb.setWebChromeClient(new WebChromeClient() {
            @Override public android.graphics.Bitmap getDefaultVideoPoster() {
                android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
                b.eraseColor(0xFF0A0808);
                return b;
            }
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (videoCustomView != null) { callback.onCustomViewHidden(); return; }
                videoCustomView = view;
                videoCustomCb = callback;
                videoFullscreen = true;
                if (videoFullBtn != null) videoFullBtn.setText("\u2199");
                videoHost.invalidateOutline();
                root.addView(videoCustomView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                syncVideoOverlay();
            }
            @Override public void onHideCustomView() {
                exitCustomVideoView();
            }
        });
        videoWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return false;
            }
            @Override public boolean onRenderProcessGone(WebView v, android.webkit.RenderProcessGoneDetail d) {
                // Android closes the video engine when memory runs out. Without this the whole launcher would go with it.
                android.util.Log.w("CarLauncher", "Video engine gone, crashed=" + d.didCrash());
                if (v == videoWeb) {
                    closeInCardVideo();
                    Toast.makeText(MainActivity.this, "Video closed to free memory. Tap Videos to open it again", Toast.LENGTH_LONG).show();
                }
                return true;
            }
            @Override public void onPageFinished(WebView v, String u) {
                View wait = videoHost == null ? null : videoHost.findViewWithTag("wait");
                if (wait != null) videoHost.removeView(wait);
                applyVideoCardCss();
            }
            @Override public void doUpdateVisitedHistory(WebView v, String u, boolean isReload) {
                applyVideoCardCss();
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, android.webkit.WebResourceError err) {
                if (req.isForMainFrame()) {
                    String html = "<html><body style='margin:0;background:#171313;color:#F2ECE4;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;text-align:center;padding:12px;box-sizing:border-box'>"
                            + "<div><div style='color:#D4BE82;font-weight:bold;font-size:14px;margin-bottom:6px'>No internet / DNS</div>"
                            + "<div style='font-size:11px;color:#A69C91'>Check Wi-Fi connection or tap &times; to close</div></div></body></html>";
                    v.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
                }
            }
        });

        videoWeb.setHorizontalScrollBarEnabled(false);
        videoWeb.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        videoWeb.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) showVideoControlsTemporarily();
            return false;
        });

        videoHost.addView(videoWeb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final TextView wait = new TextView(this);
        wait.setText("Loading YouTube…".replace("YouTube", url.contains("youtube") ? "YouTube" : "page"));
        wait.setTextColor(0xFF9499A5);
        wait.setTextSize(15);
        wait.setGravity(Gravity.CENTER);
        wait.setTag("wait");
        videoHost.addView(wait, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        attachVideoOverlayControls(videoHost);

        RectF b = view.mediaCardBounds();
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                Math.max(100, Math.round(b.width())), Math.max(100, Math.round(b.height())));
        hlp.leftMargin = Math.round(b.left);
        hlp.topMargin = Math.round(b.top);
        root.addView(videoHost, hlp);
        applyWebCardScale(hlp.width, hlp.height, false);
        videoWeb.loadUrl(url);
        videoOpen = true;
        videoFullscreen = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showVideoControlsTemporarily();
        uiHandler.postDelayed(videoBoundsSync, 1500);
        view.invalidate();
    }

    private void showVideoControlsTemporarily() {
        setVideoControlsVisible(true);
        uiHandler.removeCallbacks(hideVideoControls);
        if (videoFullscreen) uiHandler.postDelayed(hideVideoControls, 3500);
    }

    private void setVideoControlsVisible(boolean show) {
        videoControlsVisible = show;
        int vis = show ? View.VISIBLE : View.GONE;
        if (videoCloseBtn != null) {
            videoCloseBtn.setVisibility(vis);
            if (show) videoCloseBtn.bringToFront();
        }
        if (videoFullBtn != null) {
            videoFullBtn.setVisibility(vis);
            if (show) videoFullBtn.bringToFront();
        }
        if (videoCtrlPill != null) {
            videoCtrlPill.setVisibility(vis);
            if (show) videoCtrlPill.bringToFront();
        }
    }

    private void videoPrev() {
        if (videoIsLocal && localVideo != null) {
            localVideo.seekTo(Math.max(0, localVideo.getCurrentPosition() - 10000));
            return;
        }
        if (videoWeb == null) return;
        videoWeb.evaluateJavascript(
                "(function(){var v=document.querySelector('video');"
                + "if(v&&v.currentTime>4){v.currentTime=0;return;}"
                + "var b=document.querySelector('button[aria-label*=\"Previous\"],button[aria-label*=\"previous\"]');"
                + "if(b){b.click();return;}"
                + "history.back();})();", null);
    }

    private void videoPlayPause() {
        if (videoIsLocal && localVideo != null) {
            if (localVideo.isPlaying()) localVideo.pause();
            else localVideo.start();
            return;
        }
        if (videoWeb == null) return;
        videoWeb.evaluateJavascript(
                "(function(){var v=document.querySelector('video');"
                + "if(!v){var a=document.querySelector('a[href*=\"/watch?v=\"],a[href*=\"video\"]');if(a)a.click();return;}"
                + "if(v.paused){try{v.play();}catch(e){}}else{v.pause();}})();", null);
    }

    private void videoNext() {
        if (videoIsLocal && localVideo != null) {
            localVideo.seekTo(localVideo.getCurrentPosition() + 10000);
            return;
        }
        if (videoWeb == null) return;
        videoWeb.evaluateJavascript(
                "(function(){var b=document.querySelector('button[aria-label*=\"Next\"],button[aria-label*=\"next\"],.ytp-next-button');"
                + "if(b){b.click();return;}"
                + "var links=document.querySelectorAll('a[href*=\"/watch?v=\"]');"
                + "var cur=location.search;"
                + "for(var i=0;i<links.length;i++){var h=links[i].getAttribute('href')||'';if(h.indexOf('/watch?v=')>=0&&(!cur||h.indexOf(cur.split('&')[0])<0)){links[i].click();return;}}})();", null);
    }

    private android.widget.LinearLayout.LayoutParams miniCtrlLp() {
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                (int) dp(34), ViewGroup.LayoutParams.MATCH_PARENT);
        lp.leftMargin = (int) dp(2);
        lp.rightMargin = (int) dp(2);
        return lp;
    }

    private TextView miniCtrlBtn(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(0xFF5B86F5);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(click);
        return tv;
    }

    private TextView floatChip(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(15);
        tv.setTextColor(0xFF5B86F5);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE61B1D22);
        bg.setStroke(Math.max(1, (int) dp(1)), 0xFF2B2D34);
        bg.setCornerRadius(dp(15));
        tv.setBackground(bg);
        tv.setOnClickListener(click);
        return tv;
    }

    private void notifyWebResize() {
        if (videoIsLocal || videoWeb == null || !videoOpen) return;
        videoWeb.evaluateJavascript(
                "(function(){try{window.dispatchEvent(new Event('resize'));}catch(e){}})();", null);
    }

    private void applyVideoCardCss() {
        if (videoIsLocal || videoWeb == null) return;
        final boolean fillCard = !videoFullscreen;
        String js = "(function(){"
                + "if(!window.__clVisKeep){window.__clVisKeep=1;"
                // YouTube decides itself about playing in the background. Hiding the change from it left the video stuck on return.
                + "var yt=/(^|\\.)youtube\\.com$/.test(location.hostname);"
                + "if(!yt){try{Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});"
                + "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});}catch(e){}"
                + "try{var stopEv=function(ev){ev.stopImmediatePropagation();};"
                + "document.addEventListener('visibilitychange',stopEv,true);"
                + "document.addEventListener('webkitvisibilitychange',stopEv,true);"
                + "window.addEventListener('pagehide',stopEv,true);"
                + "window.addEventListener('blur',stopEv,true);}catch(e){}}"
                + "document.addEventListener('play',function(ev){if(ev&&ev.target&&ev.target.tagName==='VIDEO'){window.__clWantPlay=true;}},true);"
                + "document.addEventListener('pause',function(ev){if(ev&&ev.target&&ev.target.tagName==='VIDEO'){"
                + "if(yt&&(document.hidden||Date.now()-(window.__clSysBgAt||0)<4000)){return;}" // not the user: carry on when back
                + "if(Date.now()-(window.__clSysBgAt||0)<4000){"
                + "if(window.__clWantPlay){setTimeout(function(){try{var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"
                + "if(mp&&typeof mp.playVideo==='function')mp.playVideo();else ev.target.play();}catch(e){}},80);}"
                + "}else{window.__clWantPlay=false;}}},true);"
                + "}"
                + "var id='cl-yt-css';var s=document.getElementById(id);"
                + "if(!s){s=document.createElement('style');s.id=id;document.head.appendChild(s);}"
                + "var isWatch=location.pathname.indexOf('/watch')>=0||location.search.indexOf('v=')>=0;"
                + "var css='*{-webkit-tap-highlight-color:transparent!important;outline:none!important}'"
                + "+'ytm-pivot-bar-renderer,ytm-guide-renderer,#guide,.ytmDrawerLayoutContainerDrawerLayout,[class*=\"DrawerLayout\"],a[aria-label*=\"Open App\"],button[aria-label*=\"Open App\"],.open-app-button{display:none!important}'"
                + "+'html,body{margin:0!important;padding:0!important;background:#000!important;overflow-x:hidden!important}';"
                + "if(isWatch){"
                // The player must lie above the playlist panel, and its buttons must stay clear of our close button
                + "css+='#player-container-id{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;padding:0!important;z-index:2147483600!important;background:#000!important}.player-controls-top{box-sizing:border-box!important;padding-right:48px!important}';"
                // Video fills the full card at z-index 2147483640; YouTube's OWN controls sit clickable ABOVE it at 2147483646.
                + "css+='video{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;object-fit:contain!important;background:#000!important;z-index:2147483640!important;margin:0!important;padding:0!important;}'"
                + "+'#player-control-overlay,.player-control-overlay,.player-controls-content{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;z-index:2147483646!important;pointer-events:auto!important;}'"
                + "+'ytm-mobile-topbar-renderer,.mobile-topbar-header,.watch-below-the-player,.ytm-single-column-watch-next-results-renderer{visibility:hidden!important;pointer-events:none!important;}';"
                + "}"
                + "if(s.textContent!==css)s.textContent=css;"
                + "var btns=document.querySelectorAll('a,button');for(var i=0;i<btns.length;i++){var tx=(btns[i].innerText||'').trim();if(tx==='Open App'||tx==='OPEN APP'){btns[i].style.display='none';}}"
                + "if(isWatch){window.scrollTo(0,0);if(" + fillCard + " && window.__clLastUrl!==location.href){window.__clLastUrl=location.href;return 'new-watch';}}"
                + "return 'ok';"
                + "})();";
        videoWeb.evaluateJavascript(js, res -> {
            if (res != null && res.contains("new-watch")) {
                uiHandler.postDelayed(this::resumeWebVideoIfPaused, 450);
                uiHandler.postDelayed(this::resumeWebVideoIfPaused, 1200);
            }
        });
    }

    private void resumeWebVideoIfPaused() {
        if (videoIsLocal || videoWeb == null || !videoOpen) return;
        // Prefer YouTube's own player API so its internal state stays PLAYING.
        videoWeb.evaluateJavascript(
                "(function(){"
                + "var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"
                + "if(mp&&typeof mp.playVideo==='function'){if(typeof mp.getPlayerState!=='function'||mp.getPlayerState()!==1){try{mp.playVideo();}catch(e){}}return;}"
                + "var v=document.querySelector('video');if(v&&v.paused){try{var pb=document.querySelector('button[aria-label*=\"Play\"],.ytm-play-pause-button,.player-control-play-pause-icon');if(pb)pb.click();else v.play();}catch(e){}}"
                + "})();", null);
    }

    private boolean onYouTube() {
        String host = videoWeb == null || videoWeb.getUrl() == null ? null : android.net.Uri.parse(videoWeb.getUrl()).getHost();
        return host != null && (host.equals("youtube.com") || host.endsWith(".youtube.com"));
    }

    private void markVideoSystemTransition() {
        if (videoIsLocal || videoWeb == null || !videoOpen) return;
        videoWeb.evaluateJavascript(
                "window.__clSysBgAt=Date.now();" +
                "try{var v=document.querySelector('video'); if(v && (!v.paused || window.__clWantPlay)) window.__clWantPlay=true;}catch(e){}",
                null);
    }

    private void resumeWebVideoIfWanted() {
        if (videoIsLocal || videoWeb == null || !videoOpen) return;
        videoWeb.resumeTimers();
        videoWeb.evaluateJavascript(
                "(function(){"
                + "if(!window.__clWantPlay)return;"
                + "var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"
                + "if(mp&&typeof mp.playVideo==='function'){if(typeof mp.getPlayerState!=='function'||mp.getPlayerState()!==1){try{mp.playVideo();}catch(e){}}return;}"
                + "var v=document.querySelector('video');if(v&&v.paused){try{v.play();}catch(e){}}"
                + "})();", null);
    }

    private void scheduleBgResumeBurst() {
        uiHandler.postDelayed(this::resumeWebVideoIfWanted, 80);
        uiHandler.postDelayed(this::resumeWebVideoIfWanted, 320);
        uiHandler.postDelayed(this::resumeWebVideoIfWanted, 850);
        uiHandler.postDelayed(this::resumeWebVideoIfWanted, 1700);
    }

    private void toggleVideoFullscreen() {
        if (!videoOpen || videoHost == null) return;
        if (videoCustomView != null) {
            exitCustomVideoView();
            return;
        }
        videoFullscreen = !videoFullscreen;
        if (videoFullBtn != null) videoFullBtn.setText(videoFullscreen ? "\u2199" : "\u2197");
        if (videoFullscreen) videoHost.bringToFront();
        videoHost.invalidateOutline();
        syncVideoOverlay();
        videoHost.requestLayout();
        if (videoCloseBtn != null) videoCloseBtn.bringToFront();
        if (videoFullBtn != null) videoFullBtn.bringToFront();
        applyVideoCardCss();
        uiHandler.postDelayed(this::notifyWebResize, 120);
        uiHandler.postDelayed(this::notifyWebResize, 400);
        if (!videoFullscreen) scheduleBgResumeBurst(); // only if it was playing
    }

    private void exitCustomVideoView() {
        if (videoCustomView != null) {
            try { root.removeView(videoCustomView); } catch (Throwable ignored) {}
            videoCustomView = null;
        }
        if (videoCustomCb != null) {
            try { videoCustomCb.onCustomViewHidden(); } catch (Throwable ignored) {}
            videoCustomCb = null;
        }
        videoFullscreen = false;
        if (videoFullBtn != null) videoFullBtn.setText("\u2197");
        if (videoHost != null) {
            videoHost.invalidateOutline();
            videoHost.requestLayout();
        }
        syncVideoOverlay();
        applyVideoCardCss();
        uiHandler.postDelayed(this::notifyWebResize, 120);
        scheduleBgResumeBurst();
    }

    private android.widget.LinearLayout.LayoutParams chipLp() {
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                (int) dp(28), (int) dp(22));
        lp.leftMargin = (int) dp(4);
        return lp;
    }

    private TextView chipBtn(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(14);
        tv.setTextColor(0xFF5B86F5);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2B2E36);
        bg.setCornerRadius(dp(6));
        tv.setBackground(bg);
        tv.setOnClickListener(click);
        return tv;
    }

    private void applyScaledWebLayout(WebView web, int cardW, int cardH, boolean fullscreen) {
        if (web == null) return;
        web.setPivotX(0f);
        web.setPivotY(0f);
        FrameLayout.LayoutParams wlp = (FrameLayout.LayoutParams) web.getLayoutParams();
        wlp.gravity = Gravity.TOP | Gravity.START;
        if (fullscreen) {
            if (wlp.width != ViewGroup.LayoutParams.MATCH_PARENT || wlp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                wlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                wlp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                web.setLayoutParams(wlp);
            }
            if (web.getScaleX() != 1f || web.getScaleY() != 1f) {
                web.setScaleX(1f);
                web.setScaleY(1f);
            }
        } else {
            // Render WebView at >= 540px wide and scale down so pages stay in normal landscape layout
            // (never triggers tiny-viewport pause guards and gives crisp, spacious controls).
            float minW = Math.max(540f, dp(440));
            float factor = Math.max(1f, minW / Math.max(1f, cardW));
            int webW = Math.round(cardW * factor);
            int webH = Math.round(cardH * factor);
            if (wlp.width != webW || wlp.height != webH) {
                wlp.width = webW;
                wlp.height = webH;
                web.setLayoutParams(wlp);
            }
            float sx = cardW / (float) webW;
            float sy = cardH / (float) webH;
            web.setScaleX(sx);
            web.setScaleY(sy);
        }
    }

    private void applyWebCardScale(int cardW, int cardH, boolean fullscreen) {
        if (videoIsLocal) return;
        applyScaledWebLayout(videoWeb, cardW, cardH, fullscreen);
    }

    private void syncVideoOverlay() {
        if (!videoOpen || videoHost == null) return;
        boolean movingFast = false; // Never auto-pause YouTube while driving or navigating
        if (movingFast) {
            videoHost.setVisibility(View.GONE);
            if (videoWeb != null) { try { videoWeb.onPause(); } catch (Throwable ignored) {} }
            if (localVideo != null && localVideo.isPlaying()) localVideo.pause();
            return;
        }
        // Keep video playing when other launcher overlays open; just hide it behind the overlay.
        if (view.isOverlayOpen()) {
            videoHost.setVisibility(View.GONE);
            return;
        }
        if (videoFullscreen) {
            videoHost.setVisibility(View.VISIBLE);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoHost.getLayoutParams();
            int w = root.getWidth(), h = root.getHeight();
            if (w > 20 && h > 20 && (lp.leftMargin != 0 || lp.topMargin != 0 || lp.width != w || lp.height != h)) {
                lp.leftMargin = 0;
                lp.topMargin = 0;
                lp.width = w;
                lp.height = h;
                videoHost.setLayoutParams(lp);
            }
            applyWebCardScale(w, h, true);
            return;
        }
        RectF r = view.mediaCardBounds();
        if (r.width() < 20 || r.height() < 20) return;
        if (videoHost.getVisibility() != View.VISIBLE) {
            videoHost.setVisibility(View.VISIBLE);
            if (videoWeb != null) { videoWeb.onResume(); videoWeb.resumeTimers(); }
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoHost.getLayoutParams();
        int l = Math.round(r.left), t = Math.round(r.top), w = Math.round(r.width()), h = Math.round(r.height());
        if (lp.leftMargin != l || lp.topMargin != t || lp.width != w || lp.height != h) {
            lp.leftMargin = l;
            lp.topMargin = t;
            lp.width = w;
            lp.height = h;
            videoHost.setLayoutParams(lp);
        }
        applyWebCardScale(w, h, false);
    }

    private void moveVideoToBgOverlay(boolean toBg) {
        if (videoWeb == null || videoIsLocal) return;
        WindowManager appWm = (WindowManager) getApplicationContext().getSystemService(WINDOW_SERVICE);
        if (toBg) {
            if (bgVideoOverlay != null || !android.provider.Settings.canDrawOverlays(this) || appWm == null) return;
            try {
                if (videoWeb.getParent() instanceof ViewGroup) {
                    ((ViewGroup) videoWeb.getParent()).removeView(videoWeb);
                }
                bgVideoOverlay = new FrameLayout(getApplicationContext());
                bgVideoOverlay.addView(videoWeb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        1, 1,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        android.graphics.PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = 0; lp.y = 0;
                appWm.addView(bgVideoOverlay, lp);
            } catch (Throwable ignored) {
                moveVideoToBgOverlay(false);
            }
        } else {
            if (bgVideoOverlay != null) {
                try { bgVideoOverlay.removeView(videoWeb); } catch (Throwable ignored) {}
                if (appWm != null) {
                    try { appWm.removeView(bgVideoOverlay); } catch (Throwable ignored) {}
                }
                bgVideoOverlay = null;
            }
            if (videoHost != null && videoWeb.getParent() != videoHost) {
                try {
                    if (videoWeb.getParent() instanceof ViewGroup) {
                        ((ViewGroup) videoWeb.getParent()).removeView(videoWeb);
                    }
                    videoHost.addView(videoWeb, 0, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } catch (Throwable ignored) {}
            }
        }
    }

    private void closeInCardVideo() {
        moveVideoToBgOverlay(false);
        videoOpen = false;
        exitCustomVideoView();
        videoIsLocal = false;
        videoFullscreen = false;
        videoCloseBtn = null;
        videoCtrlPill = null;
        videoFullBtn = null;
        uiHandler.removeCallbacks(hideVideoControls);
        uiHandler.removeCallbacks(videoBoundsSync);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (localVideo != null) {
            try { localVideo.stopPlayback(); } catch (Throwable ignored) {}
            localVideo = null;
        }
        if (videoWeb != null) {
            try {
                videoWeb.loadUrl("about:blank");
                videoWeb.stopLoading();
                videoWeb.clearCache(false);
                videoWeb.onPause();
                videoWeb.destroy();
            } catch (Throwable ignored) {}
            videoWeb = null;
        }
        if (videoHost != null) {
            try { root.removeView(videoHost); } catch (Throwable ignored) {}
            videoHost = null;
        }
        if (view != null) view.invalidate();
    }

    @Override public boolean isInCardVideoOpen() { return videoOpen; }

    @SuppressLint("SetJavaScriptEnabled")
    @Override public void openFullMap(String destOrQuery) {
        launchGoogleMapsApp(destOrQuery);
    }

    @Override public void openInCardMap(String destOrQuery) {
        launchGoogleMapsApp(destOrQuery);
    }

    private void launchGoogleMapsApp(String destOrQuery) {
        try {
            Intent intent;
            if (destOrQuery != null && destOrQuery.startsWith("search:")) {
                String q = destOrQuery.substring("search:".length()).trim();
                intent = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(q)));
                intent.setPackage("com.google.android.apps.maps");
            } else if (destOrQuery != null && !destOrQuery.trim().isEmpty()) {
                String dest = destOrQuery.trim();
                if (dest.startsWith("geo:")) {
                    int qi = dest.indexOf("q=");
                    dest = qi >= 0 ? android.net.Uri.decode(dest.substring(qi + 2)) : dest.substring(4);
                }
                intent = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("google.navigation:q=" + android.net.Uri.encode(dest)));
                intent.setPackage("com.google.android.apps.maps");
            } else {
                intent = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
                if (intent == null) {
                    intent = Shortcuts.maps(this);
                }
                if (intent == null) {
                    intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:0,0?q="));
                }
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable e) {
            try {
                Intent fallback = Shortcuts.maps(this);
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(fallback);
                    return;
                }
            } catch (Throwable ignored) {}
            Toast.makeText(this, "Google Maps app not found", Toast.LENGTH_SHORT).show();
        }
    }
    @Override public boolean isInCardMapOpen() { return false; }
    @Override public boolean isRouteActive() { return RouteClient.active(); }
    @Override public float bearingDeg() { return trip == null ? -1f : trip.bearingDeg(); }

    @Override public void onOverlayVisibilityChanged() {
        syncVideoOverlay();
    }

    // ---- HomeView.Actions ----
    @Override public void launch(Intent intent) { launchWithoutRecord(intent); }

    private void launchWithoutRecord(Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "App not available", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void goBack() {
        if (videoOpen) {
            moveVideoToBgOverlay(false);
            if (videoCustomView != null) { exitCustomVideoView(); return; }
            if (videoFullscreen) { toggleVideoFullscreen(); return; }
            if (videoWeb != null && videoWeb.canGoBack()) { videoWeb.goBack(); return; }
            closeInCardVideo();
            return;
        }
        if (view.closeDrawer()) return;
        stockHome();
    }

    @Override public void pickTile(int slot) {
        pendingSlot = slot; pendingButton = false;
        startActivityForResult(new Intent(this, AppPickerActivity.class)
                .putExtra("slot", slot).putExtra("button", false), REQ_PICK_TILE);
    }

    @Override public void pickButton(int slot) {
        pendingSlot = slot; pendingButton = true;
        startActivityForResult(new Intent(this, AppPickerActivity.class)
                .putExtra("slot", slot).putExtra("button", true), REQ_PICK_BUTTON);
    }

    @Override public void openSettings() { startActivity(new Intent(this, SettingsActivity.class)); }
    @Override public void openSettingsSection(String section) {
        startActivity(new Intent(this, SettingsActivity.class).putExtra("section", section));
    }
    @Override public void openEngine() { startActivity(new Intent(this, EngineActivity.class)); }

    @Override public void openAqiPage() {
        String region = Prefs.str(this, Prefs.REGION, "").trim();
        String q;
        if (trip != null && trip.hasCoords()) {
            String lat = String.format(java.util.Locale.US, "%.5f", trip.latitude());
            String lon = String.format(java.util.Locale.US, "%.5f", trip.longitude());
            q = "https://www.google.com/search?q=aqi+" + android.net.Uri.encode(lat + "," + lon);
        } else if (!region.isEmpty()) {
            q = "https://www.google.com/search?q=aqi+" + android.net.Uri.encode(region);
        } else {
            q = "https://www.google.com/search?q=air+quality+near+me";
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(q))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {}
    }
    @Override public void openWeatherPage() {
        String region = Prefs.str(this, Prefs.REGION, "").trim();
        String q;
        if (trip != null && trip.hasCoords()) {
            String lat = String.format(java.util.Locale.US, "%.5f", trip.latitude());
            String lon = String.format(java.util.Locale.US, "%.5f", trip.longitude());
            q = "https://www.google.com/search?q=weather+" + android.net.Uri.encode(lat + "," + lon);
        } else if (!region.isEmpty()) {
            q = "https://www.google.com/search?q=weather+" + android.net.Uri.encode(region);
        } else {
            q = "https://www.google.com/search?q=weather";
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(q))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {}
    }

    @Override public void beginPickGeo(final String prefKey, final String label) {
        String existing = Prefs.str(this, prefKey, "").trim();
        launchGoogleMapsApp(existing.isEmpty() ? null : existing);
    }


    @Override public void openOdoEditor() {
        startActivity(new Intent(this, OdoEditorActivity.class));
    }


    private boolean isDefaultHome() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager rm = (android.app.role.RoleManager) getSystemService(ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) {
                    return rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME);
                }
            } catch (Throwable ignored) {}
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null && getPackageName().equals(ri.activityInfo.packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void maybePromptDefaultHome() {
        if (isDefaultHome()) {
            Prefs.setBool(this, Prefs.HOME_PROMPT_SKIP, false);
            maybePromptOverlayForT5();
            return;
        }
        if (defaultHomePrompted || Prefs.bool(this, Prefs.HOME_PROMPT_SKIP, false)) return;
        defaultHomePrompted = true;
        new TeslaDialog(this)
                .setTitle("Set as default launcher?")
                .setMessage("Keep CarLauncher as your default Home screen so it stays active whenever you start or stop the car.")
                .setPositiveButton("Set default", (d, w) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        try {
                            android.app.role.RoleManager rm = (android.app.role.RoleManager) getSystemService(ROLE_SERVICE);
                            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) {
                                startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME), REQ_HOME_ROLE);
                                return;
                            }
                        } catch (Throwable ignored) {}
                    }
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_HOME_SETTINGS));
                    } catch (Exception e) {
                        Toast.makeText(this, "Open Android Settings > Default Home app", Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton("Don't ask again", (d, w) -> Prefs.setBool(this, Prefs.HOME_PROMPT_SKIP, true))
                .setNegativeButton("Later", null)
                .show();
    }

    private boolean overlayPrompted;
    private void maybePromptOverlayForT5() {
        if (android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this)) {
            Prefs.setBool(this, "overlay_prompt_skip", false);
            return;
        }
        if (overlayPrompted || Prefs.bool(this, "overlay_prompt_skip", false)) return;
        overlayPrompted = true;
        new TeslaDialog(this)
                .setTitle("Keep CarLauncher on car restart")
                .setMessage("Allow \"Display over other apps\" so CarLauncher automatically replaces the stock T5 home screen whenever you turn the car off and back on.")
                .setPositiveButton("Allow", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + getPackageName())));
                    } catch (Throwable ignored) {}
                })
                .setNeutralButton("Don't ask again", (d, w) -> Prefs.setBool(this, "overlay_prompt_skip", true))
                .setNegativeButton("Later", null)
                .show();
    }

    @Override public void stockHome() {
        Intent home = Apps.stockHome(this);
        if (home != null) launchWithoutRecord(home);
        else Toast.makeText(this, "No other home app found", Toast.LENGTH_SHORT).show();
    }

    @Override public void setBrightness(float brightness) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightness < 0f
                ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                : Math.max(0.05f, Math.min(1f, brightness));
        getWindow().setAttributes(lp);
    }

    @Override public void resetTrip() { trip.reset(); }

    @Override public void toggleMute() {
        boolean muted = !isMuted();
        Prefs.setBool(this, Prefs.MUTE, muted);
        audio.setStreamMute(AudioManager.STREAM_MUSIC, muted);
    }

    @Override public boolean isMuted() { return Prefs.bool(this, Prefs.MUTE, false); }

    @Override public void toggleGearVoice() {
        Prefs.setBool(this, Prefs.GEAR_VOICE, !Prefs.bool(this, Prefs.GEAR_VOICE, false));
    }

    @Override public boolean isGearVoiceEnabled() { return Prefs.bool(this, Prefs.GEAR_VOICE, false); }

    private View updateBanner;
    private boolean updateBannerDismissed;
    private void showUpdateBanner(String versionName) {
        if (root == null || updateBannerDismissed) return;
        if (updateBanner != null) {
            try { root.removeView(updateBanner); } catch (Throwable ignored) {}
        }
        android.widget.LinearLayout pill = new android.widget.LinearLayout(this);
        pill.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding((int) dp(14), (int) dp(8), (int) dp(10), (int) dp(8));
        ThemePalette pal = ThemePalette.of(this);
        pill.setBackground(pal.floatingBg(this, pal.accent));

        TextView msg = new TextView(this);
        msg.setText("Update v" + versionName + " available  \u00B7  Tap to install");
        msg.setTextSize(14);
        msg.setTextColor(pal.fg);
        msg.setOnClickListener(v -> AppUpdater.checkAndPrompt(MainActivity.this));
        pill.addView(msg);

        TextView close = new TextView(this);
        close.setText("\u00D7");
        close.setTextSize(16);
        close.setTextColor(pal.sub);
        close.setPadding((int) dp(12), 0, (int) dp(4), 0);
        close.setOnClickListener(v -> {
            updateBannerDismissed = true;
            try { root.removeView(pill); } catch (Throwable ignored) {}
            updateBanner = null;
        });
        pill.addView(close);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = (int) dp(10);
        updateBanner = pill;
        root.addView(pill, lp);
        pill.bringToFront();
    }

    @Override public void speakWeather(String msg) {
        if (msg == null || msg.trim().isEmpty()) return;
        ensureNavVoice();
        if (navVoice != null) navVoice.announceQueued(msg);
    }

    @Override public boolean openBluetoothQuickAction() {
        String dev = btMonitor != null ? btMonitor.connectedDeviceName() : "";
        if (dev == null || dev.isEmpty()) return false;
        String[] opts = {"Call / Dial number", "Play / Pause BT Music", "Bluetooth Settings / App"};
        new TeslaDialog(this)
                .setTitle("Bluetooth: " + dev)
                .setItems(opts, (d, which) -> {
                    if (which == 0) promptBtDial();
                    else if (which == 1 && media != null) media.playPause();
                    else {
                        Apps.Resolved r = Apps.resolve(this, Apps.BLUETOOTH, Apps.launchableApps(this));
                        if (r != null) launch(r.intent);
                    }
                })
                .show();
        return true;
    }

    private void promptBtDial() {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("Phone number");
        input.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        new TeslaDialog(this)
                .setTitle("Bluetooth Call")
                .setView(input)
                .setPositiveButton("Call", (d, w) -> {
                    String num = input.getText().toString().trim();
                    if (!num.isEmpty() && btMonitor != null && !btMonitor.dial(num)) {
                        Toast.makeText(this, "Could not place call", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateBtCallBanner(int state, String caller) {
        if (root == null) return;
        if (btCallBanner != null) {
            try { root.removeView(btCallBanner); } catch (Throwable ignored) {}
            btCallBanner = null;
        }
        if (state == BtCallMonitor.CALL_IDLE) return;

        android.widget.LinearLayout pill = new android.widget.LinearLayout(this);
        pill.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding((int) dp(14), (int) dp(8), (int) dp(10), (int) dp(8));
        ThemePalette pal = ThemePalette.of(this);
        pill.setBackground(pal.floatingBg(this, state == BtCallMonitor.CALL_RINGING ? 0xFF34C759 : pal.accent));

        TextView label = new TextView(this);
        label.setText((state == BtCallMonitor.CALL_RINGING ? "Incoming: " : "Call: ") + caller);
        label.setTextSize(14);
        label.setTextColor(pal.fg);
        label.setPadding(0, 0, (int) dp(12), 0);
        pill.addView(label);

        if (state == BtCallMonitor.CALL_RINGING) {
            TextView ans = new TextView(this);
            ans.setText("Answer");
            ans.setTextSize(13);
            ans.setTextColor(0xFFFFFFFF);
            ans.setPadding((int) dp(12), (int) dp(6), (int) dp(12), (int) dp(6));
            GradientDrawable abg = new GradientDrawable();
            abg.setColor(0xFF34C759);
            abg.setCornerRadius(dp(14));
            ans.setBackground(abg);
            ans.setOnClickListener(v -> { if (btMonitor != null) btMonitor.answerCall(); });
            pill.addView(ans);
        }

        TextView end = new TextView(this);
        end.setText(state == BtCallMonitor.CALL_RINGING ? "Reject" : "End");
        end.setTextSize(13);
        end.setTextColor(0xFFFFFFFF);
        end.setPadding((int) dp(12), (int) dp(6), (int) dp(12), (int) dp(6));
        GradientDrawable ebg = new GradientDrawable();
        ebg.setColor(0xFFE82127);
        ebg.setCornerRadius(dp(14));
        end.setBackground(ebg);
        android.widget.LinearLayout.LayoutParams elp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.leftMargin = (int) dp(8);
        end.setOnClickListener(v -> { if (btMonitor != null) btMonitor.endCall(); });
        pill.addView(end, elp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = (int) dp(12);
        btCallBanner = pill;
        root.addView(pill, lp);
        pill.bringToFront();
    }
}
