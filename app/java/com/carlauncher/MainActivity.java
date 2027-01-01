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
    private FrameLayout mapHost;
    private WebView mapWeb;
    private View mapCloseBtn;
    private TextView mapFullBtn;
    private TextView mapNavMain;
    private TextView mapNavSub;
    private android.view.View mapNavBox;
    private boolean mapOpen;
    private boolean mapFullscreen;
    private NavVoice navVoice;
    private final Runnable navVoiceTick = new Runnable() {
        @Override public void run() {
            if (mapOpen && navVoice != null && trip != null && trip.hasCoords()) {
                navVoice.onGps(trip.latitude(), trip.longitude());
                uiHandler.postDelayed(this, 1500);
            }
        }
    };
    // Drive alerts: overspeed warning + gear shift voice (works without map/nav)
    private int lastAnnouncedGear = -1;
    private long lastOverspeedVoiceMs = 0;
    private long lastGearVoiceMs = 0;
    private final android.content.BroadcastReceiver obdUpdateReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context ctx, Intent intent) {
            if (view != null) view.invalidate();
        }
    };
    private final android.content.BroadcastReceiver notifUpdateReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context ctx, Intent intent) {
            if (notifPanel != null) renderNotificationList();
        }
    };
    private final Runnable driveAlertTick = new Runnable() {
        @Override public void run() {
            checkDriveAlerts();
            uiHandler.postDelayed(this, (trip != null && trip.displaySpeedKmh() > 2f) ? 700 : 1200);
        }
    };    private long lastMapNavHandoff;
    private long lastMapUserTap;
    private String lastMapNavKey = "";
    private String pendingGeoSaveKey = null;
    private String pendingGeoSaveLabel = null;
    private android.widget.TextView mapSavePlaceBtn;
    private final Runnable hideMapControls = new Runnable() {
        @Override public void run() { setMapControlsVisible(false); }
    };
    private MediaHub media;
    private TripTracker trip;
    private AudioManager audio;
    private int pendingSlot = -1;
    private boolean pendingButton;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable videoBoundsSync = new Runnable() {
        @Override public void run() {
            if (videoOpen) syncVideoOverlay();
            if (mapOpen) syncMapOverlay();
            if (videoOpen || mapOpen) uiHandler.postDelayed(this, 2500);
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
                if (videoOpen && media != null && media.isPlaying()) closeInCardVideo();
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
        view.onResume();
        applyWindowMode();
        FloatingBackService.sync(this);
        ObdClient.start(this);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(obdUpdateReceiver, new android.content.IntentFilter("com.carlauncher.OBD_UPDATE"), RECEIVER_NOT_EXPORTED);
                registerReceiver(notifUpdateReceiver, new android.content.IntentFilter(MediaListenerService.ACTION_NOTIF_UPDATE), RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(obdUpdateReceiver, new android.content.IntentFilter("com.carlauncher.OBD_UPDATE"));
                registerReceiver(notifUpdateReceiver, new android.content.IntentFilter(MediaListenerService.ACTION_NOTIF_UPDATE));
            }
        } catch (Throwable ignored) {}
        if (media != null) media.refresh();
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.postDelayed(driveAlertTick, 1200);
        maybePromptDefaultHome();
        if (!updateBannerDismissed) {
            AppUpdater.checkSilently(this, (ver, ref) -> showUpdateBanner(ver));
        }
        if (videoOpen) {
            moveVideoToBgOverlay(false);
            if (videoWeb != null) videoWeb.onResume();
            syncVideoOverlay();
        }
        if (mapOpen) {
            if (mapWeb != null) mapWeb.onResume();
            syncMapOverlay();
        }
        if (videoOpen || mapOpen) {
            uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
            uiHandler.post(videoBoundsSync);
        }
    }

    @Override protected void onPause() {
        FloatingBackService.notifyActivity(false);
        try { unregisterReceiver(obdUpdateReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(notifUpdateReceiver); } catch (Throwable ignored) {}
        uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
        // Keep videoWeb playing across Camera, Navigation, Settings, etc. until user pauses or closes it.
        if (videoOpen && videoWeb != null && !videoIsLocal && !isFinishing()) {
            moveVideoToBgOverlay(true);
        }
        if (mapWeb != null) mapWeb.onPause();
        if (localVideo != null && localVideo.isPlaying()) localVideo.pause();
        view.onPause();
        super.onPause();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (view != null) view.onLowMemory();
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL || (level >= TRIM_MEMORY_BACKGROUND && !videoOpen)) {
            if (videoWeb != null && !videoOpen) closeInCardVideo();
        }
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL || (level >= TRIM_MEMORY_BACKGROUND && !mapOpen)) {
            if (mapWeb != null && !mapOpen) closeInCardMap();
        }
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.removeCallbacks(navVoiceTick);
        uiHandler.removeCallbacks(driveAlertTick);
        closeInCardVideo();
        closeInCardMap();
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
                if (tank > 0f) nf = Math.min(tank, nf);
                Prefs.setFlt(this, Prefs.CAR_FUEL_L, Math.max(0f, nf));
                float mileage = Prefs.flt(this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
                float next = Prefs.flt(this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
                if (next > 0f && next <= trip.odoKm() && mileage > 0f) {
                    Prefs.setFlt(this, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (nf * mileage));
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

        if (trip.hasCoords()) {
            WeatherClient.refreshRoadSpeedLimit(this, trip.latitude(), trip.longitude(), limitKmh -> {
                if (view != null) view.invalidate();
            });
        }
        int limit = Prefs.effectiveSpeedLimit(this);
        long now = System.currentTimeMillis();
        if (limit > 0 && speed > limit + 1f && speedTrend >= 0) {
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
        if (view != null && view.vehicle != null) {
            String mg = view.vehicle.state().gear;
            if ("1".equals(mg) || "2".equals(mg) || "3".equals(mg) || "4".equals(mg) || "5".equals(mg)) {
                gear = Integer.parseInt(mg);
            } else if ("R".equals(mg) || "N".equals(mg) || "P".equals(mg)) {
                gear = 0;
            }
        }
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
    private void ensureNavVoice() {
        if (navVoice == null) navVoice = new NavVoice(this, (main, sub) -> {
            if (mapNavMain != null) mapNavMain.setText(main == null ? "" : main);
            if (mapNavSub != null) mapNavSub.setText(sub == null ? "" : sub);
            if (mapNavBox != null) {
                boolean show = (main != null && !main.isEmpty()) || (sub != null && !sub.isEmpty());
                mapNavBox.setVisibility((mapOpen && show) ? View.VISIBLE : View.GONE);
                if (mapOpen && show) mapNavBox.bringToFront();
            }
        });
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        if (req == REQ_LOCATION) view.onResume();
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
            Toast.makeText(this, "Offline build ÃŽâ€œÃƒâ€¡ÃƒÂ¶ internet disabled", Toast.LENGTH_SHORT).show();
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
        new android.app.AlertDialog.Builder(this)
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
                if (videoFullBtn != null) videoFullBtn.setText("ÃŽâ€œÃƒÂ¥Ãƒâ€“");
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
            @Override public void onPageFinished(WebView v, String u) {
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
        tv.setTextColor(0xFF0A84FF);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(click);
        return tv;
    }

    private TextView floatChip(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(15);
        tv.setTextColor(0xFF0A84FF);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE61C1C1E);
        bg.setStroke(Math.max(1, (int) dp(1)), 0x550A84FF);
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
                + "if(!window.__clVisKeep){window.__clVisKeep=1;try{Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});}catch(e){}}"
                + "var id='cl-yt-css';var s=document.getElementById(id);"
                + "if(!s){s=document.createElement('style');s.id=id;document.head.appendChild(s);}"
                + "var isWatch=location.pathname.indexOf('/watch')>=0||location.search.indexOf('v=')>=0;"
                + "var css='*{-webkit-tap-highlight-color:transparent!important;outline:none!important}'"
                + "+'ytm-pivot-bar-renderer,ytm-guide-renderer,#guide,.ytmDrawerLayoutContainerDrawerLayout,[class*=\"DrawerLayout\"],a[aria-label*=\"Open App\"],button[aria-label*=\"Open App\"],.open-app-button{display:none!important}'"
                + "+'html,body{margin:0!important;padding:0!important;background:#000!important;overflow-x:hidden!important}';"
                + "if(" + fillCard + " && isWatch){"
                // Video fills the full card at z-index 2147483640; YouTube's OWN controls sit clickable ABOVE it at 2147483646.
                + "css+='video{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;object-fit:contain!important;background:#000!important;z-index:2147483640!important;margin:0!important;padding:0!important;}'"
                + "+'#player-control-overlay,.player-control-overlay,.player-controls-content{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;z-index:2147483646!important;pointer-events:auto!important;}'"
                + "+'ytm-mobile-topbar-renderer,.mobile-topbar-header,.watch-below-the-player,.ytm-single-column-watch-next-results-renderer{visibility:hidden!important;pointer-events:none!important;}';"
                + "}"
                + "if(s.textContent!==css)s.textContent=css;"
                + "var btns=document.querySelectorAll('a,button');for(var i=0;i<btns.length;i++){var tx=(btns[i].innerText||'').trim();if(tx==='Open App'||tx==='OPEN APP'){btns[i].style.display='none';}}"
                + "if(" + fillCard + " && isWatch){window.scrollTo(0,0);if(window.__clLastUrl!==location.href){window.__clLastUrl=location.href;return 'new-watch';}}"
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

    private void scheduleResumeBurst() {
        resumeWebVideoIfPaused();
        uiHandler.postDelayed(this::resumeWebVideoIfPaused, 250);
        uiHandler.postDelayed(this::resumeWebVideoIfPaused, 800);
        uiHandler.postDelayed(this::resumeWebVideoIfPaused, 1500);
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
        if (!videoFullscreen) {
            scheduleResumeBurst();
        }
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
        if (videoFullBtn != null) videoFullBtn.setText("ÃŽâ€œÃƒÂ¥ÃƒÂ¹");
        if (videoHost != null) {
            videoHost.invalidateOutline();
            videoHost.requestLayout();
        }
        syncVideoOverlay();
        applyVideoCardCss();
        uiHandler.postDelayed(this::notifyWebResize, 120);
        scheduleResumeBurst();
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
        tv.setTextColor(0xFF0A84FF);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2C2C2E);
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

    /**
     * Keep the map WebView at full display resolution whenever it is in fullscreen or showing
     * the clean route-only card, changing only its View scale to fit the card. Chromium never
     * resizes between those two states, so toggling fullscreen does not blank or re-buffer tiles.
     */
    private void applyMapWebLayout(int cardW, int cardH, boolean fullscreen, boolean routeCard) {
        if (mapWeb == null) return;
        int fullW = Math.max(1, root.getWidth());
        int fullH = Math.max(1, root.getHeight());
        mapWeb.setPivotX(0f);
        mapWeb.setPivotY(0f);
        FrameLayout.LayoutParams wlp = (FrameLayout.LayoutParams) mapWeb.getLayoutParams();
        wlp.gravity = Gravity.TOP | Gravity.START;
        if (fullscreen || routeCard) {
            if (wlp.width != fullW || wlp.height != fullH) {
                wlp.width = fullW;
                wlp.height = fullH;
                mapWeb.setLayoutParams(wlp);
            }
            float sx = fullscreen ? 1f : cardW / (float) fullW;
            float sy = fullscreen ? 1f : cardH / (float) fullH;
            if (mapWeb.getScaleX() != sx) mapWeb.setScaleX(sx);
            if (mapWeb.getScaleY() != sy) mapWeb.setScaleY(sy);
        } else {
            applyScaledWebLayout(mapWeb, cardW, cardH, false);
        }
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
        if (!mapOpen) uiHandler.removeCallbacks(videoBoundsSync);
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

    // ---- One-tap in-card Google Maps Go (ultra-lightweight PWA, scaled >= 540px, fullscreen toggle) ----
    private String buildMapUrl(String destOrQuery) {
        boolean hasGps = trip.hasCoords();
        double lat = hasGps ? trip.latitude() : Prefs.flt(this, Prefs.WX_LAT, 0f);
        double lon = hasGps ? trip.longitude() : Prefs.flt(this, Prefs.WX_LON, 0f);
        boolean hasLoc = hasGps || (Math.abs(lat) > 0.001 || Math.abs(lon) > 0.001);
        String ll = hasLoc ? String.format(java.util.Locale.US, "%.6f,%.6f", lat, lon) : "";

        if (destOrQuery != null && destOrQuery.startsWith("search:")) {
            String q = destOrQuery.substring("search:".length()).trim();
            if (hasLoc) {
                return "https://www.google.com/maps/search/" + android.net.Uri.encode(q)
                        + "/@" + ll + ",14z?force=pwa";
            }
            return "https://www.google.com/maps/search/?api=1&query="
                    + android.net.Uri.encode(q) + "&force=pwa";
        }
        if (destOrQuery != null && !destOrQuery.trim().isEmpty()) {
            String dest = destOrQuery.trim();
            if (dest.startsWith("geo:")) {
                int qi = dest.indexOf("q=");
                if (qi >= 0) dest = android.net.Uri.decode(dest.substring(qi + 2));
                else dest = dest.substring(4);
            }
            if (hasLoc) {
                return "https://www.google.com/maps/dir/?api=1&origin=My+Location"
                        + "&destination=" + android.net.Uri.encode(dest) + "&force=pwa";
            }
            return "https://www.google.com/maps/dir/?api=1&origin=My+Location&destination="
                    + android.net.Uri.encode(dest) + "&force=pwa";
        }
        if (hasLoc) {
            return "https://www.google.com/maps/@" + ll + ",15z?force=pwa";
        }
        return "https://www.google.com/maps?force=pwa";
    }

    private void loadMapEmbed(String url) {
        if (mapWeb == null) return;
        mapWeb.loadUrl(url);
    }

    /**
     * Google Maps web/PWA tries to hand Directions/Start off to the native app via intent://,
     * google.navigation: or geo: URLs. Keep every tap inside the card WebView (like the video
     * card) so directions/navigation info stays on the card and never leaves a PiP map behind.
     * Automatic app-handoff prompts are ignored; only a recent trusted tap navigates in-card.
     */
    private boolean handleMapSchemeUrl(WebView v, String u, boolean userGesture) {
        if (u == null || u.startsWith("http://") || u.startsWith("https://")) return false;
        String fallback = null;
        try {
            if (u.startsWith("intent:")) {
                Intent parsed = Intent.parseUri(u, Intent.URI_INTENT_SCHEME);
                fallback = parsed.getStringExtra("S.browser_fallback_url");
                // Dynamic-link intents (maps.app.goo.gl/?link=https://www.google.com/maps/dir/...)
                // carry the directions URL in the intent's data URI, not as an extra.
                String data = parsed.getData() != null ? parsed.getData().toString() : null;
                String link = parsed.getStringExtra("link");
                if (link == null && data != null) {
                    link = android.net.Uri.parse(data).getQueryParameter("link");
                    if (link == null) link = data;
                }
                if (link != null && link.startsWith("http")
                        && (fallback == null || !fallback.contains("/maps/dir/"))) fallback = link;
            } else if (u.startsWith("google.navigation:")) {
                String rest = u.substring("google.navigation:".length());
                int qi = rest.indexOf("q=");
                String dest = qi >= 0 ? rest.substring(qi + 2) : rest;
                int amp = dest.indexOf('&');
                if (amp >= 0) dest = dest.substring(0, amp);
                dest = android.net.Uri.decode(dest.replace('+', ' '));
                fallback = "https://www.google.com/maps/dir/?api=1&destination="
                        + android.net.Uri.encode(dest) + "&force=pwa";
            } else if (u.startsWith("geo:")) {
                String rest = u.substring(4);
                int qi = rest.indexOf("q=");
                String q = qi >= 0 ? rest.substring(qi + 2) : rest;
                int amp = q.indexOf('&');
                if (amp >= 0) q = q.substring(0, amp);
                q = android.net.Uri.decode(q.replace('+', ' '));
                fallback = "https://www.google.com/maps/search/?api=1&query="
                        + android.net.Uri.encode(q) + "&force=pwa";
            }
        } catch (Exception ignored) {}
        boolean realTap = userGesture || (System.currentTimeMillis() - lastMapUserTap < 4000);
        if (fallback == null || !fallback.startsWith("http")) return true;
        // Ensure directions start from current GPS when Maps handoff has no origin (common on longer routes).
        if (fallback.contains("/maps/dir/") && !fallback.contains("origin=") && trip != null && trip.hasCoords()) {
            String sep = fallback.contains("?") ? "&" : "?";
            fallback = fallback + sep + "origin=" + trip.latitude() + "," + trip.longitude();
            if (!fallback.contains("travelmode=")) fallback = fallback + "&travelmode=driving";
        }
        long now = System.currentTimeMillis();
        if (now - lastMapNavHandoff < 1200) return true;
        String rk = routeKey(fallback);
        String cur = v.getUrl() == null ? "" : v.getUrl();
        if (!rk.isEmpty() && rk.equals(routeKey(cur))) return true;
        // Allow real map intents (Directions/Start/search) even when WebView doesn't flag a gesture.
        boolean mapIntent = u.startsWith("intent:")
                || u.startsWith("google.navigation:")
                || u.startsWith("geo:")
                || fallback.contains("google.com/maps")
                || fallback.contains("/maps/");
        if (!realTap && !mapIntent) return true;
        lastMapNavHandoff = now;
        lastMapNavKey = rk;
        final String fb = fallback;
        v.post(() -> v.loadUrl(fb));
        return true;
    }

    /** Destination key of a /maps/dir/... URL, ignoring coordinates, zoom and tracking params. */
    private static String routeKey(String url) {
        int i = url.indexOf("/maps/dir/");
        if (i < 0) return "";
        String s = url.substring(i + 10);
        int at = s.indexOf("/@");
        if (at >= 0) s = s.substring(0, at);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override public void openFullMap(String destOrQuery) {
        openInCardMap(destOrQuery);
        if (mapOpen && !mapFullscreen) toggleMapFullscreen();
    }

    @Override public void openInCardMap(String destOrQuery) {
        if (!Prefs.internetAvailable(this)) {
            Toast.makeText(this, "Offline build ÃŽâ€œÃƒâ€¡ÃƒÂ¶ internet disabled", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = buildMapUrl(destOrQuery);
        if (mapOpen && mapWeb != null) {
            loadMapEmbed(url);
            showMapControlsTemporarily();
            syncMapOverlay();
            return;
        }
        closeInCardMap();

        final float rad = dp(14);
        mapHost = new FrameLayout(this);
        mapHost.setBackgroundColor(0xFFF2F2F7);
        mapHost.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), mapFullscreen ? 0f : rad);
            }
        });
        mapHost.setClipToOutline(true);

        if (navVoice == null) navVoice = new NavVoice(this, (main, sub) -> {
            if (mapNavMain != null) mapNavMain.setText(main);
            if (mapNavSub != null) mapNavSub.setText(sub);
            if (mapNavBox != null) { boolean show = main != null && !main.isEmpty(); mapNavBox.setVisibility(show ? View.VISIBLE : View.GONE); if (show) mapNavBox.bringToFront(); }
        });
        mapWeb = new WebView(this);
        // Window is already hardware accelerated; omit extra offscreen WebView FBO layer to save GPU RAM on 500MB devices
        mapWeb.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface public void onTap() {
                lastMapUserTap = System.currentTimeMillis();
            }
            @android.webkit.JavascriptInterface public void onRoute(String summary, String dest, String url) {
                if (navVoice != null) navVoice.onRoute(summary, dest, url);
            }
            @android.webkit.JavascriptInterface public void onRouteEnd() {
                if (navVoice != null) navVoice.stop();
            }
        }, "carTap");
        mapWeb.setBackgroundColor(0xFFF2F2F7);
        WebSettings ws = mapWeb.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setGeolocationEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (android.os.Build.VERSION.SDK_INT >= 23) ws.setOffscreenPreRaster(false);
        mapWeb.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog,
                                                     boolean isUserGesture, android.os.Message resultMsg) {
                // Google Maps sometimes opens Directions / Start in a new window.
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(mapWeb);
                resultMsg.sendToTarget();
                return true;
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, android.webkit.GeolocationPermissions.Callback cb) {
                boolean trusted = origin != null && (origin.contains("google.") || origin.contains("openstreetmap."));
                cb.invoke(origin, trusted, false);
            }
        });
        mapWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String u = req.getUrl() != null ? req.getUrl().toString() : "";
                boolean gesture = android.os.Build.VERSION.SDK_INT >= 24 && req.hasGesture();
                return handleMapSchemeUrl(v, u, gesture);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, String u) {
                return handleMapSchemeUrl(v, u, false);
            }
            @Override public void onPageFinished(WebView v, String u) {
                applyMapCardCss();
                syncMapOverlay();
                uiHandler.postDelayed(() -> applyMapCardCss(), 1000);
                uiHandler.postDelayed(() -> applyMapCardCss(), 2500);
            }
            @Override public void doUpdateVisitedHistory(WebView v, String u, boolean isReload) {
                applyMapCardCss();
                syncMapOverlay();
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req, android.webkit.WebResourceError err) {
                if (req.isForMainFrame()) {
                    String html = "<html><body style='margin:0;background:#171313;color:#F2ECE4;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;text-align:center;padding:12px;box-sizing:border-box'>"
                            + "<div><div style='color:#D4BE82;font-weight:bold;font-size:14px;margin-bottom:6px'>Map unavailable</div>"
                            + "<div style='font-size:11px;color:#A69C91'>Check Wi-Fi connection or tap &times; to close</div></div></body></html>";
                    v.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
                }
            }
        });
        mapWeb.setHorizontalScrollBarEnabled(false);
        mapWeb.setVerticalScrollBarEnabled(false);
        mapWeb.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) showMapControlsTemporarily();
            return false;
        });

        mapHost.addView(mapWeb, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView closeBtn = floatChip("\u00D7", v -> closeInCardMap());
        mapCloseBtn = closeBtn;
        closeBtn.setElevation(dp(12));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                (int) dp(30), (int) dp(30), Gravity.TOP | Gravity.END);
        clp.topMargin = (int) dp(5);
        clp.rightMargin = (int) dp(5);
        mapHost.addView(closeBtn, clp);

        mapFullBtn = floatChip("\u2197", v -> { showMapControlsTemporarily(); toggleMapFullscreen(); });
        mapFullBtn.setElevation(dp(12));
        mapFullBtn.setOnLongClickListener(v -> {
            Intent m = Shortcuts.maps(this);
            closeInCardMap();
            if (m != null) launchWithoutRecord(m);
            return true;
        });
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                (int) dp(30), (int) dp(30), Gravity.TOP | Gravity.START);
        flp.topMargin = (int) dp(5);
        flp.leftMargin = (int) dp(5);
        mapHost.addView(mapFullBtn, flp);

        mapSavePlaceBtn = floatChip("Save place", v -> savePickedMapPlace());
        mapSavePlaceBtn.setTextSize(12);
        mapSavePlaceBtn.setElevation(dp(12));
        FrameLayout.LayoutParams spl = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (int) dp(34), Gravity.BOTTOM | Gravity.START);
        spl.leftMargin = (int) dp(8);
        spl.bottomMargin = (int) dp(8);
        mapHost.addView(mapSavePlaceBtn, spl);
        mapSavePlaceBtn.setVisibility(pendingGeoSaveKey == null ? View.GONE : View.VISIBLE);

        android.widget.LinearLayout navBox = new android.widget.LinearLayout(this);
        navBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        navBox.setPadding((int) dp(10), (int) dp(5), (int) dp(10), (int) dp(5));
        GradientDrawable navBg = new GradientDrawable();
        navBg.setColor(0xEE141416);
        navBg.setStroke(Math.max(1, (int) dp(1)), 0x550A84FF);
        navBg.setCornerRadius(dp(9));
        navBox.setBackground(navBg);
        navBox.setElevation(dp(12));
        navBox.setVisibility(View.GONE);
        TextView navMain = new TextView(this);
        navMain.setTextColor(0xFFFFFFFF);
        navMain.setTextSize(12);
        navMain.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        navMain.setSingleLine(true);
        navMain.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView navSub = new TextView(this);
        navSub.setTextColor(0xFFD1D1D6);
        navSub.setTextSize(10);
        navSub.setSingleLine(true);
        navSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        navBox.addView(navMain);
        navBox.addView(navSub);
        mapNavBox = navBox;
        mapNavMain = navMain;
        mapNavSub = navSub;
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        nlp.leftMargin = (int) dp(6);
        nlp.rightMargin = (int) dp(6);
        nlp.bottomMargin = (int) dp(6);
        mapHost.addView(navBox, nlp);

        RectF b = view.mapCardBounds();
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                Math.max(100, Math.round(b.width())), Math.max(100, Math.round(b.height())));
        hlp.leftMargin = Math.round(b.left);
        hlp.topMargin = Math.round(b.top);
        root.addView(mapHost, hlp);
        applyScaledWebLayout(mapWeb, hlp.width, hlp.height, false);
        loadMapEmbed(url);
        mapOpen = true;
        mapFullscreen = false;
        showMapControlsTemporarily();
        uiHandler.removeCallbacks(videoBoundsSync);
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.postDelayed(videoBoundsSync, 1500);
        uiHandler.removeCallbacks(navVoiceTick);
        uiHandler.removeCallbacks(driveAlertTick);
        uiHandler.post(navVoiceTick);
        view.invalidate();
    }

    private void applyMapCardCss() {
        if (mapWeb == null) return;
        // Route-only mode is a single class on <html>; Google's own inline styles are never
        // overwritten, so fullscreen toggles never leave the map canvas blank or mis-sized.
        mapWeb.evaluateJavascript(
                "(function(){var fullscreen=" + (mapFullscreen ? "true" : "false") + ";"
                + "var id='cl-map-css';var s=document.getElementById(id);"
                + "if(!s){s=document.createElement('style');s.id=id;document.head.appendChild(s);}"
                + "var css='*{-webkit-tap-highlight-color:transparent!important;outline:none!important}"
                + "html,body{margin:0!important;padding:0!important;overflow:hidden!important}"
                + "html.cl-route-only body>*:not(#app):not(script):not(style){display:none!important}"
                + "html.cl-route-only #app{top:0!important;left:0!important;width:100%!important;height:100%!important}"
                + "html.cl-route-only #app>*{display:none!important}"
                + "html.cl-route-only #app>.cl-map-anc{display:block!important;position:absolute!important;"
                + "top:0!important;left:0!important;width:100%!important;height:100%!important;"
                + "max-width:none!important;max-height:none!important;transform:none!important}"
                + "html.cl-route-only [data-test-id=moc]{width:100%!important;height:100%!important;"
                + "max-width:none!important;max-height:none!important;transform:none!important}';"
                + "if(s.textContent!==css)s.textContent=css;"
                + "var btns=document.querySelectorAll('a,button,[role=\"button\"]');"
                + "for(var i=0;i<btns.length;i++){"
                + "var tx=(btns[i].innerText||'').trim().toLowerCase();"
                + "if(tx==='stay on web'||tx==='continue on web'||tx==='keep using web'){"
                + "try{btns[i].click();}catch(e){}"
                + "}else if(tx==='open app'||tx==='use the app'||tx==='get the app'||tx==='open in app'){"
                + "btns[i].style.setProperty('display','none','important');"
                + "}"
                + "if(!window.__carTapBound){window.__carTapBound=1;"
                + "var f=function(e){if(e.isTrusted){try{carTap.onTap();}catch(err){}}};"
                + "document.addEventListener('touchend',f,true);"
                + "document.addEventListener('click',f,true);}"
                + "var root=document.documentElement;"
                + "var route=!fullscreen&&location.pathname.indexOf('/maps/dir/')>=0;"
                + "var anc=document.querySelector('.cl-map-anc');"
                + "if(route){"
                + "var moc=document.querySelector('[data-test-id=moc]');"
                + "var app=document.getElementById('app');"
                + "if(moc&&app){"
                + "if(!anc){anc=moc;while(anc.parentElement&&anc.parentElement!==app)anc=anc.parentElement;"
                + "anc.classList.add('cl-map-anc');}"
                + "if(!root.classList.contains('cl-route-only')){"
                + "root.classList.add('cl-route-only');"
                + "try{window.dispatchEvent(new Event('resize'));}catch(e){}"
                + "setTimeout(function(){try{window.dispatchEvent(new Event('resize'));}catch(e){}},250);}"
                + "}}else{"
                + "root.classList.remove('cl-route-only');"
                + "if(anc)anc.classList.remove('cl-map-anc');}"
                // Announce destination + ETA and start in-card voice guidance when a route loads.
                + "var dest='',dm=(document.title||'').match(/Get directions[^]*?\\bto\\s+(.+?)\\s+-\\s+Google Maps/);"
                + "if(dm)dest=dm[1];"
                + "else{var di=document.querySelector('input[aria-label*=destination],input[placeholder*=destination]');"
                + "if(di)dest=di.value||'';}if(!dest&&location.pathname.indexOf('/maps/dir/')>=0){var pts=location.pathname.split('/maps/dir/')[1].split('/');if(pts.length>=2&&pts[1]&&!pts[1].startsWith('@')&&!pts[1].startsWith('data='))dest=decodeURIComponent(pts[1].replace(/\\+/g,' '));else{var qp=new URLSearchParams(location.search).get('destination');if(qp)dest=qp;}}"
                + "var summary='',els2=document.querySelectorAll('div,span,button');"
                + "for(var q=0;q<els2.length&&!summary;q++){"
                + "if(els2[q].children.length>4)continue;"
                + "var tx2=(els2[q].textContent||'').replace(/\\s+/g,' ').trim();if(tx2.length>140)continue;"
                + "var sm=tx2.match(/^(?:(?:\\d+\\s*(?:d|day|days))\\s*)?(?:(?:\\d+\\s*(?:h|hr|hrs|hour|hours))\\s*)?(?:\\d+\\s*min)\\b.*/i);"
                + "if(!sm)sm=tx2.match(/^(?:\\d+\\s*(?:h|hr|hrs|hour|hours))(?:\\s*\\d+\\s*min)?\\b.*/i);"
                + "if(sm){summary=sm[0].split(/\\b(?:Start|Details|Steps|Preview|Arrive)\\b/)[0].trim().slice(0,140);}}"
                + "var oi=document.querySelector('input[aria-label*=\"starting point\" i],input[placeholder*=\"starting point\" i]');"
                + "if(oi&&!oi.value&&!oi.dataset.clOriginSet&&document.activeElement!==oi){"
                + "oi.dataset.clOriginSet='1';"
                + "var pick=function(){var opts=document.querySelectorAll('[role=\"option\"],button,li,div');"
                + "for(var k=0;k<opts.length;k++){if(opts[k].children.length>3)continue;"
                + "var ot=(opts[k].textContent||'').trim().toLowerCase();"
                + "if(ot==='your location'||ot==='my location'||ot==='current location'){try{opts[k].click();return true;}catch(e){}}}"
                + "return false;};"
                + "if(!pick()){try{oi.focus();}catch(e){}setTimeout(pick,250);}}"
                + "var navKey=(location.pathname.indexOf('/maps/dir/')>=0)?((dest||'route')+'|'+(summary||location.pathname)):'';"
                + "if(navKey&&navKey!==window.__clNavKey){window.__clNavKey=navKey;"
                + "carTap.onRoute(summary,dest,location.href);}"
                + "else if(!navKey&&window.__clNavKey){window.__clNavKey='';try{carTap.onRouteEnd();}catch(e){}}"
                + "}})();", null);
    }

    private void showMapControlsTemporarily() {
        setMapControlsVisible(true);
        uiHandler.removeCallbacks(hideMapControls);
        if (mapFullscreen) uiHandler.postDelayed(hideMapControls, 3500);
    }

    private void setMapControlsVisible(boolean show) {
        int vis = show ? View.VISIBLE : View.GONE;
        if (mapCloseBtn != null) {
            mapCloseBtn.setVisibility(vis);
            if (show) mapCloseBtn.bringToFront();
        }
        if (mapFullBtn != null) {
            mapFullBtn.setVisibility(vis);
            if (show) mapFullBtn.bringToFront();
        }
        if (mapSavePlaceBtn != null) {
            boolean showSave = show && pendingGeoSaveKey != null;
            mapSavePlaceBtn.setVisibility(showSave ? View.VISIBLE : View.GONE);
            if (showSave) mapSavePlaceBtn.bringToFront();
        }
    }

    private void toggleMapFullscreen() {
        if (!mapOpen || mapHost == null) return;
        mapFullscreen = !mapFullscreen;
        if (mapFullBtn != null) mapFullBtn.setText(mapFullscreen ? "\u2199" : "\u2197");
        if (mapFullscreen) mapHost.bringToFront();
        mapHost.invalidateOutline();
        syncMapOverlay();
        mapHost.requestLayout();
        if (mapCloseBtn != null) mapCloseBtn.bringToFront();
        if (mapFullBtn != null) mapFullBtn.bringToFront();
        if (mapSavePlaceBtn != null && pendingGeoSaveKey != null) mapSavePlaceBtn.bringToFront();
        uiHandler.postDelayed(() -> {
            if (mapWeb == null || !mapOpen) return;
            applyMapCardCss();
            // Force Chromium/Maps to recompute its canvas for the new WebView size so
            // fullscreen never shows a stale, blank or half-sized map surface.
            mapWeb.evaluateJavascript("(function(){try{window.dispatchEvent(new Event('resize'));}catch(e){}})();", null);
        }, 180);
        uiHandler.postDelayed(() -> {
            if (mapWeb == null || !mapOpen) return;
            mapWeb.evaluateJavascript("(function(){try{window.dispatchEvent(new Event('resize'));}catch(e){}})();", null);
        }, 600);
    }

    private void syncMapOverlay() {
        if (!mapOpen || mapHost == null) return;
        if (view.isOverlayOpen()) {
            if (mapHost.getVisibility() != View.GONE) {
                mapHost.setVisibility(View.GONE);
                if (mapWeb != null) mapWeb.onPause();
            }
            return;
        }
        if (mapFullscreen) {
            if (mapHost.getVisibility() != View.VISIBLE) {
                mapHost.setVisibility(View.VISIBLE);
                if (mapWeb != null) mapWeb.onResume();
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mapHost.getLayoutParams();
            int w = root.getWidth(), h = root.getHeight();
            if (w > 20 && h > 20 && (lp.leftMargin != 0 || lp.topMargin != 0 || lp.width != w || lp.height != h)) {
                lp.leftMargin = 0;
                lp.topMargin = 0;
                lp.width = w;
                lp.height = h;
                mapHost.setLayoutParams(lp);
            }
            applyMapWebLayout(w, h, true, false);
            return;
        }
        RectF r = view.mapCardBounds();
        if (r.width() < 20 || r.height() < 20) return;
        if (mapHost.getVisibility() != View.VISIBLE) {
            mapHost.setVisibility(View.VISIBLE);
            if (mapWeb != null) mapWeb.onResume();
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mapHost.getLayoutParams();
        int l = Math.round(r.left), t = Math.round(r.top), w = Math.round(r.width()), h = Math.round(r.height());
        if (lp.leftMargin != l || lp.topMargin != t || lp.width != w || lp.height != h) {
            lp.leftMargin = l;
            lp.topMargin = t;
            lp.width = w;
            lp.height = h;
            mapHost.setLayoutParams(lp);
        }
        String url = mapWeb == null ? null : mapWeb.getUrl();
        boolean routeCard = url != null && url.contains("/maps/dir/");
        applyMapWebLayout(w, h, false, routeCard);
    }

    private void closeInCardMap() {
        pendingGeoSaveKey = null;
        pendingGeoSaveLabel = null;
        mapOpen = false;
        mapFullscreen = false;
        mapCloseBtn = null;
        mapFullBtn = null;
        uiHandler.removeCallbacks(hideMapControls);
        uiHandler.removeCallbacks(navVoiceTick);
        uiHandler.removeCallbacks(driveAlertTick);
        if (navVoice != null) navVoice.stop();
        mapNavBox = null;
        mapNavMain = null;
        mapNavSub = null;
        if (!videoOpen) uiHandler.removeCallbacks(videoBoundsSync);
        if (mapWeb != null) {
            try {
                // Keep Chromium's disk cache so reopening the card does not re-buffer every tile.
                mapWeb.loadUrl("about:blank");
                mapWeb.stopLoading();
                mapWeb.clearHistory();
                mapWeb.onPause();
                mapWeb.destroy();
            } catch (Throwable ignored) {}
            mapWeb = null;
        }
        if (mapHost != null) {
            try { root.removeView(mapHost); } catch (Throwable ignored) {}
            mapHost = null;
        }
        if (view != null) view.invalidate();
    }

    @Override public boolean isInCardMapOpen() { return mapOpen; }
    @Override public boolean isRouteActive() { return mapOpen && trip != null && trip.hasFix(); }
    @Override public float bearingDeg() { return trip == null ? -1f : trip.bearingDeg(); }

    @Override public void onOverlayVisibilityChanged() {
        syncVideoOverlay();
        syncMapOverlay();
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
        if (notifPanel != null) { closeNotificationPanel(); return; }
        if (mapFullscreen && mapOpen) { toggleMapFullscreen(); return; }
        if (videoOpen) {
            moveVideoToBgOverlay(false);
            if (videoCustomView != null) { exitCustomVideoView(); return; }
            if (videoFullscreen) { toggleVideoFullscreen(); return; }
            if (videoWeb != null && videoWeb.canGoBack()) { videoWeb.goBack(); return; }
            closeInCardVideo();
            return;
        }
        if (mapOpen) {
            if (mapWeb != null && mapWeb.canGoBack()) { mapWeb.goBack(); return; }
            closeInCardMap();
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
        openInCardMap(null);
        if (mapWeb != null) mapWeb.loadUrl(q);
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
        openInCardMap(null);
        if (mapWeb != null) mapWeb.loadUrl(q);
    }

    @Override public void beginPickGeo(final String prefKey, final String label) {
        pendingGeoSaveKey = prefKey;
        pendingGeoSaveLabel = label;
        String existing = Prefs.str(this, prefKey, "").trim();
        openInCardMap(existing.isEmpty() ? null : existing);
        if (mapSavePlaceBtn != null) mapSavePlaceBtn.setVisibility(View.VISIBLE);
        toast("Move/search place, then tap Save " + label);
    }

    private void savePickedMapPlace() {
        if (pendingGeoSaveKey == null) { toast("No place selected"); return; }
        String url = (mapWeb != null && mapWeb.getUrl() != null) ? mapWeb.getUrl() : "";
        String value = extractMapPlaceValue(url);
        if (value.isEmpty()) { toast("Open a place/directions on map first"); return; }
        Prefs.setStr(this, pendingGeoSaveKey, value);
        toast((pendingGeoSaveLabel == null ? "Place" : pendingGeoSaveLabel) + " saved");
        pendingGeoSaveKey = null; pendingGeoSaveLabel = null;
        if (mapSavePlaceBtn != null) mapSavePlaceBtn.setVisibility(View.GONE);
    }

    private String extractMapPlaceValue(String url) {
        if (url == null) return "";
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            String q = u.getQueryParameter("q");
            if (q != null && !q.trim().isEmpty()) return q.trim();
            String query = u.getQueryParameter("query");
            if (query != null && !query.trim().isEmpty()) return query.trim();
            String dest = u.getQueryParameter("destination");
            if (dest != null && !dest.trim().isEmpty()) return dest.trim();
            // /maps/place/<name>/...
            String path = u.getPath();
            if (path != null) {
                int p = path.indexOf("/maps/place/");
                if (p >= 0) {
                    String rest = path.substring(p + "/maps/place/".length());
                    int slash = rest.indexOf('/');
                    String name = slash >= 0 ? rest.substring(0, slash) : rest;
                    name = java.net.URLDecoder.decode(name, "UTF-8").replace('+', ' ').trim();
                    if (!name.isEmpty() && !name.startsWith("@")) return name;
                }
                // /maps/dir/.../.../<dest>
                int d = path.indexOf("/maps/dir/");
                if (d >= 0) {
                    String rest = path.substring(d + "/maps/dir/".length());
                    String[] parts = rest.split("/");
                    for (int i = parts.length - 1; i >= 0; i--) {
                        String part = java.net.URLDecoder.decode(parts[i], "UTF-8").replace('+',' ').trim();
                        if (part.isEmpty() || part.startsWith("@") || part.startsWith("data=")) continue;
                        // skip origin when it's coords-like and destination exists
                        return part;
                    }
                }
                // /@lat,lon
                int at = path.indexOf("/@");
                if (at >= 0) {
                    String rest = path.substring(at + 2);
                    String[] parts = rest.split(",");
                    if (parts.length >= 2) return parts[0] + "," + parts[1];
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    @Override public void openOdoEditor() {
        startActivity(new Intent(this, OdoEditorActivity.class));
    }

    private void editOneFloat(String title, float current, boolean allowZero, final FloatConsumer apply) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(java.util.Locale.US, "%.1f", current));
        et.setSelection(et.getText().length());
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(pad(et))
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        float v = Float.parseFloat(et.getText().toString().trim());
                        if (!allowZero && v < 0) v = 0;
                        apply.accept(v);
                        if (view != null) view.invalidate();
                        toast("Saved");
                    } catch (Exception ignored) { toast("Invalid value"); }
                    openOdoEditor();
                })
                .setNegativeButton("Cancel", (d,w) -> openOdoEditor())
                .show();
    }

    private void editOnePrefFloat(String title, final String key, float def) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        float cur = Prefs.flt(this, key, def);
        if (cur > 0 || def == 0f) et.setText(cur > 0 ? String.format(java.util.Locale.US, "%.1f", cur) : "");
        et.setSelection(et.getText().length());
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(pad(et))
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        String s = et.getText().toString().trim();
                        float v = s.isEmpty() ? 0f : Float.parseFloat(s);
                        Prefs.setFlt(this, key, Math.max(0f, v));
                        if (view != null) view.invalidate();
                        toast("Saved");
                    } catch (Exception ignored) { toast("Invalid value"); }
                    openOdoEditor();
                })
                .setNegativeButton("Cancel", (d,w) -> openOdoEditor())
                .show();
    }

    private android.view.View pad(android.widget.EditText et) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        int p = (int) dp(16);
        f.setPadding(p, p/2, p, 0);
        f.addView(et);
        return f;
    }
    private void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }
    private String fmtPrefLabel(String key, String fallback) {
        float v = Prefs.flt(this, key, 0f);
        return v > 0 ? String.format(java.util.Locale.US, "%.1f", v) : fallback;
    }

    private interface FloatConsumer { void accept(float v); }
    private android.widget.EditText addNumField(android.widget.LinearLayout box, String label, String value) {
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setPadding(0, (int) dp(6), 0, (int) dp(2));
        box.addView(tv);
        android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(value == null ? "" : value);
        box.addView(et);
        return et;
    }
    private String fmtPrefFloat(String key) {
        float v = Prefs.flt(this, key, 0f);
        return v > 0 ? String.format(java.util.Locale.US, "%.1f", v) : "";
    }
    private void saveFloatPref(String key, android.widget.EditText et) {
        try {
            String s = et.getText().toString().trim();
            if (s.isEmpty()) { Prefs.setFlt(this, key, 0f); return; }
            Prefs.setFlt(this, key, Math.max(0f, Float.parseFloat(s)));
        } catch (Exception ignored) {}
    }
    private void applyFloat(android.widget.EditText et, FloatConsumer c) {
        try {
            String s = et.getText().toString().trim();
            if (!s.isEmpty()) c.accept(Float.parseFloat(s));
        } catch (Exception ignored) {}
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
        new android.app.AlertDialog.Builder(this)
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
        new android.app.AlertDialog.Builder(this)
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

    @Override public void restartLauncher() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Restart system?")
                .setMessage("Reboots the head unit (or performs a full cold restart if system reboot is blocked).")
                .setPositiveButton("Restart", (d, w) -> performSystemRestart())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void performSystemRestart() {
        try { if (trip != null) trip.stopSimulation(); } catch (Throwable ignored) {}
        // Show immediate black "Restarting..." screen so the restart is visibly clear
        if (root != null) {
            android.widget.TextView splash = new android.widget.TextView(this);
            splash.setText("Restarting...");
            splash.setTextSize(20);
            splash.setTextColor(0xFFFFFFFF);
            splash.setBackgroundColor(0xFF000000);
            splash.setGravity(Gravity.CENTER);
            splash.setClickable(true);
            root.addView(splash, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            splash.bringToFront();
        }
        new Thread(() -> {
            // 1. Standard PowerManager reboot (system/privileged head units)
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) pm.reboot(null);
            } catch (Throwable ignored) {}
            // 2. Topway / Android reboot broadcasts
            try { sendBroadcast(new Intent("com.tw.action.REBOOT")); } catch (Throwable ignored) {}
            try { sendBroadcast(new Intent("com.ts.MainUI.REBOOT")); } catch (Throwable ignored) {}
            // 3. Root / shell reboot (T5 & rooted head units) with short timeout so it never hangs
            String[][] cmds = {
                    {"su", "-c", "reboot"},
                    {"su", "-c", "svc power reboot"}
            };
            for (String[] cmd : cmds) {
                try {
                    Process p = Runtime.getRuntime().exec(cmd);
                    if (p.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) && p.exitValue() == 0) return;
                    p.destroyForcibly();
                } catch (Throwable ignored) {}
            }
        }, "carlauncher-reboot").start();
        // 4. Guaranteed fallback on unrooted phones / emulator: recreate MainActivity cleanly
        uiHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            Toast.makeText(MainActivity.this,
                    "Phone OS blocks reboot without root — launcher restarted",
                    Toast.LENGTH_SHORT).show();
            Welcome.resetHeard();
            try { recreate(); } catch (Throwable ignored) {}
        }, 700);
    }

    @Override public void volumeUp() {
        if (audio != null) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
    }
    @Override public void volumeDown() {
        if (audio != null) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
    }

    private View updateBanner;
    private boolean updateBannerDismissed;
    private void showUpdateBanner(String versionName) {
        MediaListenerService.postLocal("carlauncher_update", "CarLauncher",
                "Update v" + versionName + " available",
                "Tap to download and install the latest version.",
                () -> AppUpdater.checkAndPrompt(MainActivity.this));
        if (notifPanel != null) renderNotificationList();
        if (root == null || updateBannerDismissed) return;
        if (updateBanner != null) {
            try { root.removeView(updateBanner); } catch (Throwable ignored) {}
        }
        android.widget.LinearLayout pill = new android.widget.LinearLayout(this);
        pill.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding((int) dp(14), (int) dp(8), (int) dp(10), (int) dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE1C1C1E);
        bg.setCornerRadius(dp(20));
        bg.setStroke((int) dp(1), 0xFF0A84FF);
        pill.setBackground(bg);

        TextView msg = new TextView(this);
        msg.setText("Update v" + versionName + " available  \u00B7  Tap to install");
        msg.setTextSize(13);
        msg.setTextColor(0xFFFFFFFF);
        msg.setOnClickListener(v -> AppUpdater.checkAndPrompt(MainActivity.this));
        pill.addView(msg);

        TextView close = new TextView(this);
        close.setText("\u00D7");
        close.setTextSize(16);
        close.setTextColor(0xFFAEAEB2);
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

    // ---- iPhone-style Notification Center ----
    private View notifPanel;
    private android.widget.LinearLayout notifListWrap;
    private TextView notifClearBtn;

    @Override public void speakWeather(String msg) {
        if (msg == null || msg.trim().isEmpty()) return;
        ensureNavVoice();
        if (navVoice != null) navVoice.announceQueued(msg);
    }

    @Override public void openNotificationPanel() {
        if (root == null) return;
        if (notifPanel != null) {
            renderNotificationList();
            notifPanel.bringToFront();
            return;
        }
        ThemePalette pal = ThemePalette.of(this);
        boolean night = pal.night;
        int backdropColor = night ? 0xEB0B0B0E : 0xEBEFEFF4;

        android.widget.LinearLayout overlay = new android.widget.LinearLayout(this);
        overlay.setOrientation(android.widget.LinearLayout.VERTICAL);
        overlay.setBackgroundColor(backdropColor);
        overlay.setClickable(true);
        overlay.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = (int) dp(18);
        overlay.setPadding(pad, (int) dp(14), pad, (int) dp(12));

        // Swipe up anywhere on backdrop or grabber to close
        final float[] swipeY = {0f};
        overlay.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) swipeY[0] = ev.getY();
            else if (ev.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                if (swipeY[0] - ev.getY() > dp(36)) { closeNotificationPanel(); return true; }
            }
            return false;
        });

        // iPhone Lock/Notification Center header: Date + Large Clock
        java.util.Date now = new java.util.Date();
        TextView dateTv = new TextView(this);
        dateTv.setText(new java.text.SimpleDateFormat("EEEE, d MMMM", java.util.Locale.getDefault()).format(now));
        dateTv.setTextSize(15);
        dateTv.setTextColor(pal.sub);
        dateTv.setGravity(Gravity.CENTER);
        overlay.addView(dateTv);

        TextView clockTv = new TextView(this);
        boolean h24 = android.text.format.DateFormat.is24HourFormat(this);
        clockTv.setText(new java.text.SimpleDateFormat(h24 ? "HH:mm" : "h:mm", java.util.Locale.getDefault()).format(now));
        clockTv.setTextSize(50);
        clockTv.setTextColor(pal.fg);
        clockTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        clockTv.setGravity(Gravity.CENTER);
        clockTv.setPadding(0, 0, 0, (int) dp(8));
        overlay.addView(clockTv);

        // iPhone Control Center quick card: Brightness slider + essential car toggles
        android.widget.LinearLayout ccCard = new android.widget.LinearLayout(this);
        ccCard.setOrientation(android.widget.LinearLayout.VERTICAL);
        ccCard.setPadding((int) dp(14), (int) dp(10), (int) dp(14), (int) dp(10));
        GradientDrawable ccBg = new GradientDrawable();
        ccBg.setColor(night ? 0xD8242426 : 0xF2FFFFFF);
        ccBg.setCornerRadius(dp(20));
        ccCard.setBackground(ccBg);

        // Brightness row (Sun icon + iOS slider + %)
        android.widget.LinearLayout bRow = new android.widget.LinearLayout(this);
        bRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sunTv = new TextView(this);
        sunTv.setText("\u2600");
        sunTv.setTextSize(16);
        sunTv.setTextColor(pal.accent);
        sunTv.setPadding(0, 0, (int) dp(10), 0);
        bRow.addView(sunTv);

        android.widget.SeekBar bSeek = new android.widget.SeekBar(this);
        bSeek.setMax(85); // 15% .. 100%
        float curBr = getWindow().getAttributes().screenBrightness;
        if (curBr <= 0f) {
            try {
                curBr = android.provider.Settings.System.getInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f;
            } catch (Throwable ignored) { curBr = 0.8f; }
        }
        int initPct = Math.max(15, Math.min(100, Math.round(curBr * 100f)));
        bSeek.setProgress(initPct - 15);
        final TextView bVal = new TextView(this);
        bVal.setText(initPct + "%");
        bVal.setTextSize(12);
        bVal.setTextColor(pal.sub);
        bVal.setPadding((int) dp(8), 0, 0, 0);
        bSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
                int pct = p + 15;
                bVal.setText(pct + "%");
                if (!fromUser) return;
                applyControlBrightness(pct / 100f, pal.night);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {}
        });
        bRow.addView(bSeek, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bRow.addView(bVal);
        ccCard.addView(bRow);

        // Quick-control pills: Wi-Fi, Bluetooth, Theme, Mute, Car Settings
        android.widget.LinearLayout qRow = new android.widget.LinearLayout(this);
        qRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        qRow.setPadding(0, (int) dp(8), 0, 0);
        qRow.addView(ccQuickBtn(night, pal, "Wi-Fi", false, v -> {
            closeNotificationPanel();
            try { startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
        }), ccBtnLp());
        qRow.addView(ccQuickBtn(night, pal, "Bluetooth", false, v -> {
            closeNotificationPanel();
            try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
        }), ccBtnLp());
        qRow.addView(ccQuickBtn(night, pal, night ? "Dark" : "Light", night, v -> {
            Prefs.setStr(this, Prefs.THEME, night ? "day" : "night");
            if (view != null) view.onResume();
            closeNotificationPanel();
            openNotificationPanel();
        }), ccBtnLp());
        qRow.addView(ccQuickBtn(night, pal, isMuted() ? "Muted" : "Sound", isMuted(), v -> {
            toggleMute();
            if (view != null) view.invalidate();
            closeNotificationPanel();
            openNotificationPanel();
        }), ccBtnLp());
        qRow.addView(ccQuickBtn(night, pal, "Settings", false, v -> {
            closeNotificationPanel();
            openSettings();
        }), ccBtnLp());
        ccCard.addView(qRow);

        android.widget.LinearLayout.LayoutParams ccLp = new android.widget.LinearLayout.LayoutParams(
                (int) Math.min(dp(640), root.getWidth() - dp(36)), ViewGroup.LayoutParams.WRAP_CONTENT);
        ccLp.bottomMargin = (int) dp(10);
        overlay.addView(ccCard, ccLp);

        // "Notification Center" + Clear pill row
        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) dp(4), 0, (int) dp(4), (int) dp(8));
        TextView titleTv = new TextView(this);
        titleTv.setText("Notification Center");
        titleTv.setTextSize(17);
        titleTv.setTextColor(pal.fg);
        titleTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        bar.addView(titleTv, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        notifClearBtn = new TextView(this);
        notifClearBtn.setText("Clear");
        notifClearBtn.setTextSize(13);
        notifClearBtn.setTextColor(pal.fg);
        notifClearBtn.setPadding((int) dp(14), (int) dp(5), (int) dp(14), (int) dp(5));
        GradientDrawable clrBg = new GradientDrawable();
        clrBg.setColor(night ? 0xCC2C2C2E : 0xCCD8D8DF);
        clrBg.setCornerRadius(dp(14));
        notifClearBtn.setBackground(clrBg);
        notifClearBtn.setOnClickListener(v -> {
            MediaListenerService.dismissAll();
            renderNotificationList();
        });
        bar.addView(notifClearBtn);

        TextView closeX = new TextView(this);
        closeX.setText("\u00D7");
        closeX.setTextSize(18);
        closeX.setTextColor(pal.sub);
        closeX.setPadding((int) dp(12), (int) dp(2), (int) dp(6), (int) dp(2));
        closeX.setOnClickListener(v -> closeNotificationPanel());
        bar.addView(closeX);

        android.widget.LinearLayout.LayoutParams barLp = new android.widget.LinearLayout.LayoutParams(
                (int) Math.min(dp(640), root.getWidth() - dp(36)), ViewGroup.LayoutParams.WRAP_CONTENT);
        overlay.addView(bar, barLp);

        // Scrollable stack of iPhone notification cards
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        notifListWrap = new android.widget.LinearLayout(this);
        notifListWrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        notifListWrap.setOnClickListener(v -> closeNotificationPanel());
        sv.addView(notifListWrap, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        android.widget.LinearLayout.LayoutParams svLp = new android.widget.LinearLayout.LayoutParams(
                (int) Math.min(dp(640), root.getWidth() - dp(36)), 0, 1f);
        overlay.addView(sv, svLp);

        // Bottom iPhone home-indicator grabber pill
        View grabber = new View(this);
        GradientDrawable gbg = new GradientDrawable();
        gbg.setColor(night ? 0x88FFFFFF : 0x66000000);
        gbg.setCornerRadius(dp(3));
        grabber.setBackground(gbg);
        grabber.setOnClickListener(v -> closeNotificationPanel());
        android.widget.LinearLayout.LayoutParams glp = new android.widget.LinearLayout.LayoutParams(
                (int) dp(130), (int) dp(5));
        glp.topMargin = (int) dp(10);
        overlay.addView(grabber, glp);

        notifPanel = overlay;
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        renderNotificationList();
    }

    private void closeNotificationPanel() {
        if (notifPanel == null) return;
        try { root.removeView(notifPanel); } catch (Throwable ignored) {}
        notifPanel = null;
        notifListWrap = null;
        notifClearBtn = null;
    }

    private View dimOverlay;
    private void applyControlBrightness(float frac, boolean isNight) {
        float clamped = Math.max(0.15f, Math.min(1f, frac));
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = clamped;
        getWindow().setAttributes(lp);
        if (isNight) Prefs.setFlt(this, Prefs.NIGHT_BRIGHTNESS, clamped);
        boolean wroteSystem = false;
        try {
            if (android.provider.Settings.System.canWrite(this)) {
                android.provider.Settings.System.putInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                android.provider.Settings.System.putInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS, Math.round(clamped * 255f));
                wroteSystem = true;
            }
        } catch (Throwable ignored) {}
        // Visual software-dimmer fallback when hardware/system write isn't permitted (or on emulators)
        if (root != null) {
            if (!wroteSystem && clamped < 0.99f) {
                if (dimOverlay == null) {
                    dimOverlay = new View(this);
                    dimOverlay.setClickable(false);
                    dimOverlay.setFocusable(false);
                    root.addView(dimOverlay, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                int alpha = Math.round((1f - clamped) * 0.72f * 255f);
                dimOverlay.setBackgroundColor(android.graphics.Color.argb(alpha, 0, 0, 0));
                dimOverlay.setVisibility(View.VISIBLE);
                dimOverlay.bringToFront();
                if (notifPanel != null) notifPanel.bringToFront();
            } else if (dimOverlay != null) {
                dimOverlay.setVisibility(View.GONE);
            }
        }
    }

    private android.widget.LinearLayout.LayoutParams ccBtnLp() {
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = (int) dp(4);
        lp.rightMargin = (int) dp(4);
        return lp;
    }

    private TextView ccQuickBtn(boolean night, ThemePalette pal, String label, boolean active, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setTextColor(active ? 0xFFFFFFFF : pal.fg);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding((int) dp(4), (int) dp(9), (int) dp(4), (int) dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? pal.accent : (night ? 0xFF3A3A3C : 0xFFE5E5EA));
        bg.setCornerRadius(dp(14));
        tv.setBackground(bg);
        tv.setOnClickListener(click);
        return tv;
    }

    private void renderNotificationList() {
        if (notifListWrap == null) return;
        notifListWrap.removeAllViews();
        ThemePalette pal = ThemePalette.of(this);
        boolean night = pal.night;
        int cardColor = night ? 0xD8242426 : 0xF2FFFFFF;

        if (!MediaHub.hasPermission(this)) {
            notifListWrap.addView(buildIosNotifCard(cardColor, pal, null, "CarLauncher", "now",
                    "Allow Notification Access",
                    "Tap here to show phone & app notifications in Notification Center.",
                    false, () -> {
                        closeNotificationPanel();
                        try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
                        catch (Throwable ignored) {}
                    }, null));
        }

        java.util.List<MediaListenerService.NotifItem> items = MediaListenerService.active(this);
        if (notifClearBtn != null) notifClearBtn.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);

        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No notifications");
            empty.setTextSize(15);
            empty.setTextColor(pal.sub);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, (int) dp(36), 0, (int) dp(36));
            empty.setOnClickListener(v -> closeNotificationPanel());
            notifListWrap.addView(empty);
            return;
        }

        for (final MediaListenerService.NotifItem it : items) {
            String ago = formatAgo(it.whenMs);
            Runnable onTap = () -> {
                closeNotificationPanel();
                if (it.localAction != null) {
                    it.localAction.run();
                } else if (it.contentIntent != null) {
                    try { it.contentIntent.send(); } catch (Throwable ignored) {}
                }
            };
            Runnable onClear = it.clearable ? () -> {
                MediaListenerService.dismiss(it.key);
                renderNotificationList();
            } : null;
            notifListWrap.addView(buildIosNotifCard(cardColor, pal, it.icon, it.appName, ago,
                    it.title, it.body, it.clearable, onTap, onClear));
        }
    }

    private View buildIosNotifCard(int cardColor, ThemePalette pal, android.graphics.drawable.Drawable icon,
                                   String appName, String timeText, String title, String body,
                                   boolean clearable, Runnable onTap, Runnable onClear) {
        android.widget.LinearLayout card = new android.widget.LinearLayout(this);
        card.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding((int) dp(14), (int) dp(12), (int) dp(14), (int) dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(cardColor);
        cbg.setCornerRadius(dp(20));
        card.setBackground(cbg);
        android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = (int) dp(10);
        card.setLayoutParams(clp);
        card.setOnClickListener(v -> { if (onTap != null) onTap.run(); });

        android.widget.ImageView iv = new android.widget.ImageView(this);
        if (icon != null) iv.setImageDrawable(icon);
        else iv.setImageResource(R.mipmap.ic_launcher);
        android.widget.LinearLayout.LayoutParams ilp = new android.widget.LinearLayout.LayoutParams(
                (int) dp(36), (int) dp(36));
        ilp.rightMargin = (int) dp(12);
        card.addView(iv, ilp);

        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);

        android.widget.LinearLayout top = new android.widget.LinearLayout(this);
        top.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView appTv = new TextView(this);
        appTv.setText(appName == null ? "" : appName);
        appTv.setTextSize(12);
        appTv.setTextColor(pal.sub);
        appTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        top.addView(appTv, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tmTv = new TextView(this);
        tmTv.setText(timeText);
        tmTv.setTextSize(11);
        tmTv.setTextColor(pal.sub);
        top.addView(tmTv);

        if (clearable && onClear != null) {
            TextView x = new TextView(this);
            x.setText("\u00D7");
            x.setTextSize(15);
            x.setTextColor(pal.sub);
            x.setPadding((int) dp(10), 0, (int) dp(2), 0);
            x.setOnClickListener(v -> onClear.run());
            top.addView(x);
        }
        col.addView(top);

        if (title != null && !title.isEmpty()) {
            TextView tTv = new TextView(this);
            tTv.setText(title);
            tTv.setTextSize(14.5f);
            tTv.setTextColor(pal.fg);
            tTv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            tTv.setMaxLines(1);
            tTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(tTv);
        }
        if (body != null && !body.isEmpty()) {
            TextView bTv = new TextView(this);
            bTv.setText(body);
            bTv.setTextSize(13f);
            bTv.setTextColor(pal.fg);
            bTv.setMaxLines(3);
            bTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(bTv);
        }

        card.addView(col, new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    private static String formatAgo(long whenMs) {
        if (whenMs <= 0) return "now";
        long diffS = Math.max(0, (System.currentTimeMillis() - whenMs) / 1000);
        if (diffS < 60) return "now";
        long diffM = diffS / 60;
        if (diffM < 60) return diffM + "m ago";
        long diffH = diffM / 60;
        if (diffH < 24) return diffH + "h ago";
        return (diffH / 24) + "d ago";
    }
}