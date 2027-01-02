package com.carlauncher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/** Settings screen in Tesla's two-pane layout: menu on the left, options on the right (single pane when upright). */
public final class SettingsActivity extends Activity {
    private static final int REQ_BUTTON = 100,
            REQ_VOICE_RECORD = 201, REQ_VOICE_FILE = 203, REQ_AUTO_PICK = 202;
    private static final int TEXT = InputType.TYPE_CLASS_TEXT;
    private static final int NUMBER = InputType.TYPE_CLASS_NUMBER;
    private static final int DECIMAL = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;

    private LinearLayout root;
    private LinearLayout navRoot;
    private boolean wide;
    private String lastSection = "Display & look";
    private LinearLayout contentRoot;
    private LinearLayout currentCard;
    private int currentCardRows;
    private int searchHits;
    private String openSection = null;
    private String searchQuery = "";
    private boolean searchOpen;
    private EditText searchField;
    private String pendingSection = "";
    private ThemePalette pal;
    private Dialog sheet;

    private static final String[] SECTIONS = {
            "Display & look", "Vehicle", "Driving", "360 view", "Region & location", "Welcome sound",
            "Shortcuts", "Engine & tools", "Permissions", "Home & safety", "Topway T5 MCU & CAN", "About device", "Software update"
    };

    private boolean searching() { return searchQuery != null && !searchQuery.isEmpty(); }

    @Override public void onBackPressed() {
        if (sheet != null && sheet.isShowing()) { dismissSheet(); return; }
        if (searchOpen) { searchOpen = false; searchQuery = ""; rebuild(); return; }
        if (searching()) { searchQuery = ""; rebuild(); return; }
        if (!wide && openSection != null) { openSection = null; rebuild(); return; }
        super.onBackPressed();
    }

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.settings_title);

        buildPanes();

        String sec = getIntent().getStringExtra("section");
        if (java.util.Arrays.asList(SECTIONS).contains(sec)) openSection = lastSection = sec;
        applyWindowMode();
        rebuild();
    }

    @Override protected void onResume() {
        super.onResume();
        applyWindowMode();
        rebuild();
    }

    private void buildPanes() {
        wide = getResources().getConfiguration().screenWidthDp >= 720;
        LinearLayout panes = new LinearLayout(this);
        navRoot = null;
        if (wide) {
            navRoot = new LinearLayout(this);
            navRoot.setOrientation(LinearLayout.VERTICAL);
            navRoot.setPadding((int) dp(16), (int) dp(14), (int) dp(8), (int) dp(14));
            ScrollView ns = new ScrollView(this);
            ns.setVerticalScrollBarEnabled(false);
            ns.addView(navRoot);
            panes.addView(ns, new LinearLayout.LayoutParams((int) dp(290), ViewGroup.LayoutParams.MATCH_PARENT));
        }
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) dp(16);
        root.setPadding(pad, (int) dp(wide ? 14 : 6), pad, (int) dp(28));
        sv.addView(root);
        panes.addView(sv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        setContentView(panes);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        buildPanes();
        rebuild();
    }

    /** Left menu: back, search, then one entry per section with the open one highlighted. */
    private void buildNav() {
        navRoot.removeAllViews();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(pal.backButton(this, v -> finish()), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (int) dp(42)));
        TextView t = new TextView(this);
        t.setText("Settings");
        t.setTextSize(22);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setPadding((int) dp(14), 0, 0, 0);
        top.addView(t);
        navRoot.addView(top);
        View search = navItem("search", "Search", searchOpen || searching(), v -> promptSearch());
        ((LinearLayout.LayoutParams) search.getLayoutParams()).topMargin = (int) dp(12);
        navRoot.addView(search);
        for (final String s : SECTIONS) {
            navRoot.addView(navItem(s, s, !searchOpen && !searching() && s.equals(openSection), v -> {
                searchOpen = false;
                searchQuery = "";
                openSection = lastSection = s;
                rebuild();
                ((ScrollView) root.getParent()).scrollTo(0, 0);
            }));
        }
    }

    private View navItem(String icon, String label, boolean active, View.OnClickListener click) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding((int) dp(14), 0, (int) dp(10), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(active ? pal.press : 0x00000000);
        line.setBackground(bg);
        line.setOnClickListener(click);
        line.addView(new SectionIcon(this, icon, active ? pal.accent : pal.sub), new LinearLayout.LayoutParams((int) dp(22), (int) dp(22)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15.5f);
        t.setSingleLine(true);
        t.setTextColor(active ? pal.fg : pal.sub);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL));
        t.setPadding((int) dp(14), 0, 0, 0);
        line.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(46));
        lp.topMargin = (int) dp(2);
        line.setLayoutParams(lp);
        return line;
    }

    @Override protected void onDestroy() {
        dismissSheet();
        super.onDestroy();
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

    private void rebuild() {
        pal = ThemePalette.of(this);
        getWindow().getDecorView().setBackgroundColor(pal.bg);
        root.setBackgroundColor(pal.bg);
        root.removeAllViews();
        if (wide && openSection == null && !searching()) openSection = lastSection;
        if (wide) buildNav();

        // Top rounded header card with "< BACK" on every screen
        LinearLayout headerCard = makeCard(0);
        headerCard.addView(settingsHeader());
        root.addView(headerCard);

        if (searchOpen) root.addView(searchBar());

        contentRoot = new LinearLayout(this);
        contentRoot.setOrientation(LinearLayout.VERTICAL);
        root.addView(contentRoot);
        renderContent();
    }

    /** Re-renders only the settings list so inline search keeps focus while typing. */
    private void renderContent() {
        contentRoot.removeAllViews();
        currentCard = null;
        currentCardRows = 0;
        searchHits = 0;

        if (wide && openSection == null && !searching()) openSection = lastSection;
        if (openSection == null && !searching()) {
            drawSectionMenu();
            return;
        }

        // ---- Software update ----
        section("Software update");
        row("Software update", "Check & install latest CarLauncher update",
                AppUpdater.currentVersionLabel(this), v -> AppUpdater.checkAndPrompt(this));

        // ---- Display & look ----
        section("Display & look");
        String theme = Prefs.str(this, Prefs.THEME, "auto");
        row("Theme", "Follow system or force day/night",
                "day".equals(theme) ? "Light" : "night".equals(theme) ? "Dark" : "Auto", v -> {
            String now = Prefs.str(this, Prefs.THEME, "auto");
            Prefs.setStr(this, Prefs.THEME, "auto".equals(now) ? "day" : "day".equals(now) ? "night" : "auto");
            rebuild();
        });
        final float[] brightnessValues = {1f, 0.8f, 0.65f, 0.5f, 0.35f};
        row("Night brightness", "Screen dimming in Dark mode",
                Math.round(Prefs.flt(this, Prefs.NIGHT_BRIGHTNESS, 0.65f) * 100) + "%", v -> {
            float cur = Prefs.flt(this, Prefs.NIGHT_BRIGHTNESS, 0.65f);
            int idx = 0;
            for (int i = 0; i < brightnessValues.length; i++) {
                if (Math.abs(brightnessValues[i] - cur) < 0.02f) idx = i;
            }
            Prefs.setFlt(this, Prefs.NIGHT_BRIGHTNESS, brightnessValues[(idx + 1) % brightnessValues.length]);
            rebuild();
        });
        row("Fullscreen", "Hide Android status and navigation bars",
                onOff(Prefs.bool(this, Prefs.IMMERSIVE, true)), v -> {
            Prefs.setBool(this, Prefs.IMMERSIVE, !Prefs.bool(this, Prefs.IMMERSIVE, true));
            applyWindowMode();
            rebuild();
        });
        row("24-hour clock", null, onOff(Prefs.bool(this, Prefs.CLOCK_24, true)), v -> {
            Prefs.setBool(this, Prefs.CLOCK_24, !Prefs.bool(this, Prefs.CLOCK_24, true));
            rebuild();
        });
        row("Use GPS time on clock", "Handy if the head unit loses its clock",
                onOff(Prefs.bool(this, Prefs.GPS_CLOCK, false)), v -> {
            Prefs.setBool(this, Prefs.GPS_CLOCK, !Prefs.bool(this, Prefs.GPS_CLOCK, false));
            rebuild();
        });
        row("Start-up animation", "Car slides in on launch (tap to skip)",
                onOff(Prefs.bool(this, Prefs.INTRO, true)), v -> {
            Prefs.setBool(this, Prefs.INTRO, !Prefs.bool(this, Prefs.INTRO, true));
            rebuild();
        });
        row("Media card artwork", "Show video thumbnails & album art",
                onOff(Prefs.bool(this, Prefs.MEDIA_ART, true)), v -> {
            Prefs.setBool(this, Prefs.MEDIA_ART, !Prefs.bool(this, Prefs.MEDIA_ART, true));
            rebuild();
        });

        // ---- Vehicle ----
        section("Vehicle");
        row("Car model / preset", "Applies car name, mileage, max speed (Swift specs etc.)", carPresetLabel(), v -> chooseCarPreset());
        row("Customise car", "Body type, colour, roof and number plate", "Open",
                v -> startActivity(new Intent(this, CarLookActivity.class)));
        row("Mileage (km/l)", "Used on cluster display (real spec value)", mileageLabel(), v -> CarEdit.mileage(this, this::rebuild));
        row("Max speed (km/h)", "Used for dial/gear reference", maxSpeedLabel(), v -> CarEdit.maxSpeed(this, this::rebuild));
        row("Tank capacity (L)", "For real range calculation", tankLabel(), v -> CarEdit.tankCapacity(this, this::rebuild));
        row("Fuel left (L)", "Current fuel in tank (set from your car)", fuelLeftLabel(), v -> CarEdit.fuelLeft(this, this::rebuild));
        row("Refuel", "Adds litres to fuel left and updates range", "Add fuel", v -> CarEdit.refuel(this, this::rebuild));
        row("Odometer (km)", "Set total ODO to match your car", odoLabel(), v -> CarEdit.odometer(this, this::rebuild));
        row("Trip A (km)", "Manual Trip A value", tripALabel(), v -> CarEdit.trip(this, false, this::rebuild));
        row("Trip B (km)", "Manual Trip B value", tripBLabel(), v -> CarEdit.trip(this, true, this::rebuild));
        row("Manual avg speed (km/h)", "0 = auto calculate from GPS", avgLabel(), v -> CarEdit.averageSpeed(this, this::rebuild));
        row("Next refuel at ODO (km)", "0 = unset; shows km left to refuel", nextRefuelLabel(), v -> CarEdit.nextRefuel(this, this::rebuild));

        // ---- Welcome sound ----
        section("Welcome sound");
        row("Welcome sound", "Played each time the display starts", Welcome.label(Welcome.choice(this)), v -> chooseVoice());
        row("Preview / test sound", "Hear the selected greeting now", "Play", v -> {
            Welcome.preview(this);
            Toast.makeText(this, "TTS: " + Welcome.ttsStatusSummary(), Toast.LENGTH_LONG).show();
        });
        row("System TTS settings", "Select or download offline voice engine", Welcome.ttsStatusSummary(), v -> {
            try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }
            catch (Throwable ignored) {
                try { startActivity(new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); }
                catch (Throwable ignored2) {}
            }
        });
        row("Greeting text", "Spoken when set to Display voice", shortMsg(Welcome.message(this)), v -> promptVoiceMessage());
        row("Choose sound file", Welcome.file(this).exists() ? "Custom audio saved" : "Pick MP3 / WAV / M4A",
                Welcome.file(this).exists() ? "Replace" : "Choose", v -> pickVoiceFile());
        row("Record my own greeting", "Uses head unit microphone", "Record", v -> recordVoice());
        if (Welcome.file(this).exists()) {
            row("Clear saved sound", "Remove custom audio file", "Remove", v -> {
                Welcome.file(this).delete();
                if (Welcome.choice(this) == Welcome.CUSTOM) Prefs.setInt(this, Prefs.VOICE, Welcome.CHIME);
                Toast.makeText(this, "Saved sound removed", Toast.LENGTH_SHORT).show();
                rebuild();
            });
        }
        row("Greeting delay", "Wait after boot so audio is ready", Welcome.waitSeconds(this) + " s", v -> {
            int s = (Welcome.waitSeconds(this) + 2) % 13;
            Prefs.setInt(this, Prefs.VOICE_WAIT, s);
            rebuild();
        });
        row("Play on every start", "Off plays only after >5 min idle", onOff(Welcome.everyStart(this)), v -> {
            Prefs.setBool(this, Prefs.VOICE_EVERY, !Welcome.everyStart(this));
            rebuild();
        });

        // ---- 360 view ----
        section("360 view");
        boolean camOn = Prefs.bool(this, Prefs.ROAD_CAM_ON, false), camPicked = !Prefs.str(this, Prefs.ROAD_CAM, "").isEmpty();
        row("360 view", "Shows the real road around your car on the home screen while you drive", onOff(camOn), v -> {
            Prefs.setBool(this, Prefs.ROAD_CAM_ON, !camOn);
            rebuild();
            if (!camOn && (!camPicked || !RoadCamera.allowed(this))) pickCamera();
        });
        row("Camera", camPicked && !RoadCamera.allowed(this) ? "Camera permission is off. Tap to allow it" : "Nothing is recorded or sent",
                camPicked ? RoadCamera.label(this, Prefs.str(this, Prefs.ROAD_CAM, "")) : "Not picked", v -> pickCamera());
        int part = Prefs.integer(this, Prefs.ROAD_CAM_PART, 3), lens = Prefs.integer(this, Prefs.ROAD_CAM_LENS, 2), turn = Prefs.integer(this, Prefs.ROAD_CAM_TURN, 0);
        row("Front view", "Many 360 cameras put four views in one picture. Pick the one looking ahead", RoadCamera.PARTS[part], v -> iosChoice("Where is the front view?", RoadCamera.PARTS, part, i -> camSet(Prefs.ROAD_CAM_PART, i)));
        int rear = Prefs.integer(this, Prefs.ROAD_CAM_REAR, 4);
        String[] rears = RoadCamera.PARTS.clone();
        rears[0] = "None";
        row("Rear view", null, rears[rear], v -> iosChoice("Where is the rear view?", rears, rear, i -> camSet(Prefs.ROAD_CAM_REAR, i)));
        if (rear > 0) {
            boolean plain = Prefs.bool(this, Prefs.ROAD_CAM_REAR_PLAIN, false);
            row("Rear view is mirrored", "On when it looks like the inside mirror", onOff(!plain), v -> { Prefs.setBool(this, Prefs.ROAD_CAM_REAR_PLAIN, !plain); rebuild(); });
        }
        if (rear > 0) {
            int left = Prefs.integer(this, Prefs.ROAD_CAM_LEFT, 5), right = Prefs.integer(this, Prefs.ROAD_CAM_RIGHT, 6);
            row("Left view", null, rears[left], v -> iosChoice("Where is the left view?", rears, left, i -> camSet(Prefs.ROAD_CAM_LEFT, i)));
            row("Right view", null, rears[right], v -> iosChoice("Where is the right view?", rears, right, i -> camSet(Prefs.ROAD_CAM_RIGHT, i)));
        }
        if (RoadCamera.full(this)) {
            boolean drawn = Prefs.bool(this, Prefs.ROAD_CAM_DRAWN, false);
            row("Real surroundings", "Off draws the road and the cars the camera sees instead", onOff(!drawn), v -> { Prefs.setBool(this, Prefs.ROAD_CAM_DRAWN, !drawn); rebuild(); });
            int tilt = Prefs.integer(this, Prefs.ROAD_CAM_SIDE_TILT, 40);
            row("Side cameras look down", "Change it if lines beside the car do not meet", tilt + "°", v -> camSet(Prefs.ROAD_CAM_SIDE_TILT, tilt >= 70 ? 20 : tilt + 5));
        } else row("Real surroundings", "Needs the front, rear, left and right view", "Not set", null);
        row("Camera lens", null, RoadCamera.LENSES[lens], v -> iosChoice("Camera lens", RoadCamera.LENSES, lens, i -> camSet(Prefs.ROAD_CAM_LENS, i)));
        row("Turn picture", null, turn + "°", v -> camSet(Prefs.ROAD_CAM_TURN, (turn + 90) % 360));
        row("Check camera", "Shows what the launcher sees, with the lanes it found", "Open", v -> checkCamera());

        // ---- Region & location ----
        section("Region & location");
        row("Region / city", "Used for AQI/weather when GPS is unavailable", shortText(Prefs.REGION), v -> promptGeo(Prefs.REGION, "Region / city (e.g. Srinagar, J&K)"));
        row("Home address", null, shortText(Prefs.HOME_GEO), v -> promptGeo(Prefs.HOME_GEO, "Home address / geo"));
        row("Work address", null, shortText(Prefs.WORK_GEO), v -> promptGeo(Prefs.WORK_GEO, "Work address / geo"));

        // ---- Driving ----
        section("Driving");
        row("Speed units", null, "kmh".equals(Prefs.str(this, Prefs.UNITS, "kmh")) ? "km/h" : "mph", v -> {
            Prefs.setStr(this, Prefs.UNITS, "kmh".equals(Prefs.str(this, Prefs.UNITS, "kmh")) ? "mph" : "kmh");
            rebuild();
        });
        row("Voice directions", "Speaks turns while a route is running", onOff(Prefs.bool(this, Prefs.NAV_VOICE, true)), v -> {
            Prefs.setBool(this, Prefs.NAV_VOICE, !Prefs.bool(this, Prefs.NAV_VOICE, true));
            rebuild();
        });
        row("Fuel while idling", "Counts about " + String.format(java.util.Locale.US, "%.1f", TripTracker.idleLph(this)) + " L per hour while you stand with the engine on", onOff(Prefs.bool(this, Prefs.IDLE_FUEL, false)), v -> {
            Prefs.setBool(this, Prefs.IDLE_FUEL, !Prefs.bool(this, Prefs.IDLE_FUEL, false));
            rebuild();
        });
        row("Live traffic", "Shows more cars ahead when your road is busy. Uses TomTom", TrafficClient.status(this), v -> trafficKeyDialog());
        boolean autoLimit = Prefs.bool(this, Prefs.AUTO_SPEED_LIMIT, true);
        int roadLim = Prefs.integer(this, Prefs.ROAD_SPEED_LIMIT, 0);
        String roadName = Prefs.str(this, Prefs.ROAD_NAME, "").trim();
        if (autoLimit && roadName.isEmpty()) {
            try {
                android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
                android.location.Location loc = null;
                if (lm != null) {
                    for (String pr : new String[]{"gps", "network", "passive"}) {
                        try {
                            android.location.Location l = lm.getLastKnownLocation(pr);
                            if (l != null && (loc == null || l.getTime() > loc.getTime())) loc = l;
                        } catch (SecurityException ignored) {}
                    }
                }
                if (loc != null) {
                    WeatherClient.refreshRoadSpeedLimit(this, loc.getLatitude(), loc.getLongitude(), true, lim -> {
                        if (!isFinishing()) rebuild();
                    });
                }
            } catch (Throwable ignored) {}
        }
        String roadSub = autoLimit
                ? (!roadName.isEmpty()
                    ? ("Road: " + roadName + (roadLim > 0 ? " · " + roadLim + " km/h" : ""))
                    : "Detecting current road…")
                : "Fetch road name & speed limit from your current GPS road";
        row("Auto road speed limit", roadSub,
                autoLimit ? (roadLim > 0 ? "On (" + roadLim + " km/h)" : "On (auto)") : "Off", v -> {
            Prefs.setBool(this, Prefs.AUTO_SPEED_LIMIT, !autoLimit);
            rebuild();
        });
        final int[] limits = {0, 30, 40, 50, 60, 80, 100, 120, 140};
        int curLimit = Prefs.integer(this, Prefs.SPEED_LIMIT, 0);
        row("Manual speed limit", "Used when Auto is off or road data is unavailable",
                curLimit == 0 ? "None" : curLimit + " km/h", v -> {
            int next = limits[0];
            for (int i = 0; i < limits.length; i++) if (limits[i] == curLimit) next = limits[(i + 1) % limits.length];
            Prefs.setInt(this, Prefs.SPEED_LIMIT, next);
            rebuild();
        });
        row("Weather & air quality", "Open-Meteo, cached 45 min, no API key",
                !Prefs.internetAvailable(this) ? "Offline" : onOff(Prefs.weatherEnabled(this)), v -> {
            if (!Prefs.internetAvailable(this)) return;
            Prefs.setBool(this, Prefs.WEATHER, !Prefs.weatherEnabled(this));
            rebuild();
        });
        row("Track trip in background", "Keep counting km behind Maps or music",
                onOff(Prefs.bool(this, Prefs.DRIVE_SERVICE, true)), v -> {
            boolean on = !Prefs.bool(this, Prefs.DRIVE_SERVICE, true);
            Prefs.setBool(this, Prefs.DRIVE_SERVICE, on);
            DriveService.sync(this);
            rebuild();
        });
        row("Reset distance stats", "Clear today, 7-day and total km", "Reset", v ->
                iosConfirm("Reset distance stats?",
                        "This clears today, last 7 days, since installed and current trip distance.",
                        "Reset", () -> {
                            TripTracker.shared(this).resetAllDistance();
                            Toast.makeText(this, "Distance stats reset", Toast.LENGTH_SHORT).show();
                            rebuild();
                        }));
        row("Open at every start", "Launch automatically on head-unit boot",
                onOff(Prefs.bool(this, Prefs.OPEN_AT_START, false)), v -> {
            boolean on = !Prefs.bool(this, Prefs.OPEN_AT_START, false);
            Prefs.setBool(this, Prefs.OPEN_AT_START, on);
            if (on && !Settings.canDrawOverlays(this)) {
                iosConfirm("Boot assist (optional)",
                        "Grant \"Display over other apps\" so the launcher can re-appear if the stock home appears a few seconds after boot.",
                        "Open setting", () -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {}
                        });
            }
            rebuild();
        });
        row("Mute audio", "Toggles the main music stream",
                onOff(Prefs.bool(this, Prefs.MUTE, false)), v -> {
            Prefs.setBool(this, Prefs.MUTE, !Prefs.bool(this, Prefs.MUTE, false));
            rebuild();
        });

        // ---- Shortcuts ----
        section("Shortcuts");
        row("Android Auto", null, autoLabel(), v -> chooseAuto());
        row("Navigation app", "App opened by the Map card", mapsLabel(), v -> chooseMapsApp());
        row("Videos shortcut", "Icon 1 (long-press on home to change)", Shortcuts.buttonLabel(this, 0), v -> pickButton(0));
        row("Music shortcut", "Icon 2 (long-press on home to change)", Shortcuts.buttonLabel(this, 1), v -> pickButton(1));
        row("Radio shortcut", "Icon 3 (long-press on home to change)", Shortcuts.buttonLabel(this, 2), v -> pickButton(2));
        row("Bluetooth shortcut", "Icon 4 (long-press on home to change)", Shortcuts.buttonLabel(this, 3), v -> pickButton(3));
        row("Hidden apps", "Manage apps marked hidden in drawer",
                Shortcuts.hidden(this).isEmpty() ? "None" : Shortcuts.hidden(this).size() + " hidden",
                v -> manageHiddenApps());

        // ---- Engine & tools ----
        section("Engine & tools");
        String plug = Prefs.str(this, Prefs.OBD_NAME,
                Prefs.str(this, Prefs.OBD_PLUG, "").isEmpty() ? "Not set" : Prefs.str(this, Prefs.OBD_PLUG, ""));
        row("Engine data (OBD-II)", "Live readings & fault codes", plug,
                v -> startActivity(new Intent(this, EngineActivity.class)));
        row("Guided setup", "Step-by-step checklist", "Open",
                v -> startActivity(new Intent(this, SetupActivity.class)));
        row("Diagnostics", "Check permissions & last crash", "Open",
                v -> startActivity(new Intent(this, DiagnosticsActivity.class)));

        // ---- Permissions ----
        section("Permissions");
        boolean loc = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        row("GPS location", "For speed, distance and weather", onOff(loc), v -> requestPermissions(
                new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION}, 11));
        row("Song names access", "Notification listener for media control", onOff(MediaHub.hasPermission(this)), v -> {
            try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
            catch (Exception e) { Toast.makeText(this, "Grant via ADB: see README", Toast.LENGTH_LONG).show(); }
        });

        // ---- Home & safety ----
        section("Home & safety");
        row("Floating Back chip", "Shown only over other apps",
                onOff(FloatingBackService.enabled(this)), v -> {
            if (FloatingBackService.overlayAllowed(this)) {
                Prefs.setBool(this, Prefs.FLOAT_BACK, !Prefs.bool(this, Prefs.FLOAT_BACK, true));
                FloatingBackService.sync(this);
                rebuild();
            } else {
                iosConfirm("Allow display over other apps",
                        "Grant \"Display over other apps\" so a small < BACK chip appears over external apps.",
                        "Open setting", () -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {}
                        });
            }
        });
        row("Default Home app", "Switch between this launcher and stock", "Choose", v -> {
            try { startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)); }
            catch (Exception e) { showAdbHelp(); }
        });
        row("Reset tile assignments", "Restore automatic app detection", "Reset", v ->
                iosConfirm("Reset tile assignments?", "Reset all tile assignments to automatic detection?",
                        "Reset", () -> {
                            for (int i = 0; i < Apps.SLOT_COUNT; i++) Prefs.tileOverride(this, i, "");
                            Toast.makeText(this, "Tiles reset", Toast.LENGTH_SHORT).show();
                        }));
        row("ADB commands", "Install / undo reference", "Show", v -> showAdbHelp());

        // ---- Topway T5 MCU / CAN ----
        section("Topway T5 MCU & CAN");
        helpNote("Steering wheel media and volume keys work automatically. For vendor broadcasts (gear, RPM, ILL), capture them with .\\tools\\inspect-t5.ps1 -WatchMcu and enter the keys below.");
        field("Broadcast action", Prefs.MCU_ACTION, "e.g. com.tw.mcu.MCU_STATUS");
        field("Steering key extra", Prefs.MCU_KEY_EXTRA, "e.g. keycode");
        field("Gear extra", Prefs.MCU_GEAR_EXTRA, "e.g. gear");
        field("RPM extra", Prefs.MCU_RPM_EXTRA, "e.g. rpm");
        field("ILL / headlight extra", Prefs.MCU_ILL_EXTRA, "e.g. illumination");

        // ---- About device ----
        section("About device");
        if (searching() || "About device".equals(openSection)) aboutRows();

        if (searching() && searchHits == 0) {
            LinearLayout card = makeCard(10);
            TextView none = new TextView(this);
            none.setText("No settings found for \"" + searchQuery + "\". Try region, theme, brightness, speed limit.");
            none.setTextSize(14);
            none.setTextColor(pal.sub);
            none.setPadding((int) dp(20), (int) dp(18), (int) dp(20), (int) dp(18));
            card.addView(none);
            contentRoot.addView(card);
        }
    }

    /** Everything here is read on the device and only shown, never sent anywhere. */
    private void aboutRows() {
        String maker = android.os.Build.MANUFACTURER, model = android.os.Build.MODEL;
        row("Device", "Brand and model", model.toLowerCase(java.util.Locale.US).startsWith(maker.toLowerCase(java.util.Locale.US))
                ? model : maker + " " + model, null);
        row("Android version", "Security patch " + android.os.Build.VERSION.SECURITY_PATCH,
                android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")", null);
        row("CarLauncher version", "Installed launcher build", AppUpdater.currentVersionLabel(this), null);
        String chip = android.os.Build.VERSION.SDK_INT >= 31 ? android.os.Build.SOC_MODEL : "";
        if (chip.isEmpty() || "unknown".equalsIgnoreCase(chip)) chip = android.os.Build.HARDWARE;
        row("Processor", Runtime.getRuntime().availableProcessors() + " cores · " + android.os.Build.SUPPORTED_ABIS[0], chip, null);
        android.app.ActivityManager.MemoryInfo mem = new android.app.ActivityManager.MemoryInfo();
        ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mem);
        row("Memory (RAM)", "Free / usable by Android", gb(mem.availMem) + " / " + gb(mem.totalMem), null);
        android.os.StatFs disk = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
        row("Storage", "Free / total for apps and files", gb(disk.getAvailableBytes()) + " / " + gb(disk.getTotalBytes()), null);
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        row("Screen", "Resolution and density", dm.widthPixels + " × " + dm.heightPixels + " · " + dm.densityDpi + " dpi", null);
        long min = android.os.SystemClock.elapsedRealtime() / 60000;
        row("Running since start", "Time since the head unit last booted",
                min >= 1440 ? min / 1440 + " d " + min / 60 % 24 + " h" : min / 60 + " h " + min % 60 + " min", null);
        row("Build number", "Kernel " + System.getProperty("os.version", "?"), android.os.Build.DISPLAY, null);
        row("Android device info", "Open the system About page", "Open", v -> {
            try { startActivity(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)); }
            catch (Exception e) { Toast.makeText(this, "Not available on this head unit", Toast.LENGTH_SHORT).show(); }
        });
    }

    private static String gb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824f);
    }

    private LinearLayout makeCard(int topMarginDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pal.cardBg(this, 16));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) dp(topMarginDp);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout settingsHeader() {
        String title = searchOpen ? "Search settings"
                : (searching() ? "Search results" : (openSection == null ? "Car Settings" : openSection));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(pal.bg);

        if (wide) { // back and search live in the left menu
            TextView t = new TextView(this);
            t.setText(title);
            t.setTextSize(22);
            t.setTextColor(pal.fg);
            t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding((int) dp(4), 0, 0, (int) dp(10));
            wrap.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(50)));
            return wrap;
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(56)));
        row.addView(pal.backButton(this, v -> onBackPressed()), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (int) dp(42)));

        TextView spacer = new TextView(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView search = new TextView(this);
        search.setText("Search");
        search.setTextSize(15);
        search.setTextColor(pal.accent);
        search.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        search.setGravity(Gravity.CENTER);
        search.setPadding((int) dp(8), 0, (int) dp(4), 0);
        search.setOnClickListener(v -> promptSearch());
        row.addView(search, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.addView(row);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(openSection == null && !searchOpen && !searching() ? 30 : 24);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding((int) dp(4), 0, (int) dp(4), (int) dp(10));
        wrap.addView(t);
        return wrap;
    }

    private void drawSectionMenu() {
        if (!searchOpen) {
            LinearLayout searchCard = makeCard(2);
            LinearLayout sRow = new LinearLayout(this);
            sRow.setOrientation(LinearLayout.HORIZONTAL);
            sRow.setGravity(Gravity.CENTER_VERTICAL);
            sRow.setPadding((int) dp(12), (int) dp(10), (int) dp(12), (int) dp(10));
            sRow.setClickable(true);
            sRow.setBackground(rowRipple());
            sRow.setOnClickListener(v -> promptSearch());
            TextView magn = new TextView(this);
            magn.setText("\u2315");
            magn.setTextSize(19);
            magn.setTextColor(pal.sub);
            magn.setPadding(0, 0, (int) dp(10), 0);
            sRow.addView(magn);
            TextView sLabel = new TextView(this);
            sLabel.setText("Search");
            sLabel.setTextSize(16);
            sLabel.setTextColor(pal.sub);
            sRow.addView(sLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            searchCard.addView(sRow);
            contentRoot.addView(searchCard);
        }

        for (String title : SECTIONS) {
            LinearLayout card = makeCard(10);
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding((int) dp(20), (int) dp(16), (int) dp(20), (int) dp(16));
            line.setClickable(true);
            line.setFocusable(true);
            line.setBackground(rowRipple());
            line.setOnClickListener(v -> {
                if ("Software update".equals(title)) {
                    AppUpdater.checkAndPrompt(this);
                    return;
                }
                openSection = title;
                searchQuery = "";
                rebuild();
            });

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            TextView t = new TextView(this);
            t.setText(title);
            t.setTextSize(17);
            t.setTextColor(pal.fg);
            t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            left.addView(t);
            TextView sub = new TextView(this);
            sub.setTextSize(12.5f);
            sub.setTextColor(pal.sub);
            sub.setText(sectionSubtitle(title));
            sub.setPadding(0, (int) dp(2), 0, 0);
            left.addView(sub);
            line.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView chev = new TextView(this);
            chev.setText("\u203A");
            chev.setTextSize(22);
            chev.setTextColor(pal.sub);
            line.addView(chev);
            card.addView(line);
            contentRoot.addView(card);
        }
    }

    private String sectionSubtitle(String title) {
        if ("Software update".equals(title)) return "Installed: " + AppUpdater.currentVersionLabel(this) + " · Tap to update to latest";
        if ("Display & look".equals(title)) return "Theme, brightness, fullscreen, clock";
        if ("Vehicle".equals(title)) return "Car model, look, mileage, tank, fuel, trips";
        if ("Region & location".equals(title)) {
            String r = Prefs.str(this, Prefs.REGION, "").trim();
            return "Region / city: " + (r.isEmpty() ? "Not set" : r) + ", Home & Work address";
        }
        if ("Welcome sound".equals(title)) return "Greeting, sound file, record, delay";
        if ("Driving".equals(title)) return "Units, speed limit, weather, trip, boot";
        if ("360 view".equals(title)) return (Prefs.bool(this, Prefs.ROAD_CAM_ON, false) ? "On" : "Off") + " · For cars with a 360 camera";
        if ("Shortcuts".equals(title)) return "Android Auto, Maps, quick icons, hidden apps";
        if ("Engine & tools".equals(title)) return "OBD-II, setup & diagnostics";
        if ("Permissions".equals(title)) return "GPS and song access";
        if ("Home & safety".equals(title)) return "Software update, Floating Back, default Home";
        if ("About device".equals(title)) return "Model, Android version, memory, storage, screen";
        return "MCU broadcast keys for steering/gear/RPM";
    }

    /** Inline iOS-style search bar: typing filters settings immediately, no extra popup or button. */
    private View searchBar() {
        LinearLayout card = makeCard(8);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding((int) dp(12), (int) dp(6), (int) dp(8), (int) dp(6));

        TextView magn = new TextView(this);
        magn.setText("\u2315");
        magn.setTextSize(19);
        magn.setTextColor(pal.sub);
        magn.setPadding(0, 0, (int) dp(8), 0);
        bar.addView(magn);

        searchField = new EditText(this);
        searchField.setHint("Search settings, functions (e.g. region, theme)");
        searchField.setHintTextColor(pal.sub);
        searchField.setText(searchQuery);
        searchField.setTextSize(15);
        searchField.setTextColor(pal.fg);
        searchField.setSingleLine(true);
        searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchField.setBackgroundColor(0x00000000);
        searchField.setPadding(0, (int) dp(6), 0, (int) dp(6));
        searchField.setOnEditorActionListener((v, actionId, event) -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(searchField.getWindowToken(), 0);
            return true;
        });
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s.toString().trim().toLowerCase(java.util.Locale.US);
                openSection = null;
                renderContent();
            }
        });
        bar.addView(searchField, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clear = new TextView(this);
        clear.setText("✕");
        clear.setTextSize(16);
        clear.setTextColor(pal.sub);
        clear.setPadding((int) dp(10), (int) dp(6), (int) dp(10), (int) dp(6));
        clear.setOnClickListener(v -> { searchField.setText(""); searchField.requestFocus(); });
        bar.addView(clear);

        TextView done = new TextView(this);
        done.setText("Done");
        done.setTextSize(14);
        done.setTextColor(pal.accent);
        done.setPadding((int) dp(8), (int) dp(6), (int) dp(4), (int) dp(6));
        done.setOnClickListener(v -> onBackPressed());
        bar.addView(done);

        card.addView(bar);
        return card;
    }

    private void promptSearch() {
        searchOpen = true;
        rebuild();
        if (searchField != null) searchField.post(() -> {
            searchField.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(searchField, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private boolean matchesSearch(String label, String subtitle, String value) {
        if (!searching()) return true;
        String hay = ((label == null ? "" : label) + " " + (subtitle == null ? "" : subtitle)
                + " " + (value == null ? "" : value) + " " + pendingSection).toLowerCase(java.util.Locale.US);
        return hay.contains(searchQuery);
    }

    private void section(String title) {
        pendingSection = title;
        final boolean open = searching() || title.equals(openSection);
        currentCard = makeCard(searching() ? 8 : 0);
        currentCardRows = 0;
        currentCard.setVisibility(searching() ? View.GONE : (open ? View.VISIBLE : View.GONE));
        contentRoot.addView(currentCard);
    }

    private void ensureSectionLabel() {
        if (!searching() || currentCardRows != 0 || pendingSection.isEmpty()) return;
        TextView lbl = new TextView(this);
        lbl.setText(pendingSection.toUpperCase());
        lbl.setTextSize(11.5f);
        lbl.setLetterSpacing(0.06f);
        lbl.setTextColor(pal.sub);
        lbl.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        lbl.setPadding((int) dp(16), (int) dp(12), (int) dp(16), (int) dp(2));
        currentCard.addView(lbl);
        currentCard.setVisibility(View.VISIBLE);
    }

    private void row(String label, String subtitle, String value, View.OnClickListener click) {
        if (currentCard == null) return;
        if (searching()) {
            if (!matchesSearch(label, subtitle, value)) return;
            ensureSectionLabel();
        } else if (currentCard.getVisibility() != View.VISIBLE) return;
        searchHits++;
        if (currentCardRows > 0) currentCard.addView(pal.dividerLine(this));
        currentCardRows++;
        currentCard.addView(pal.row(this, label, subtitle, value, click));
    }

    private StateListDrawable rowRipple() {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable p = new GradientDrawable();
        p.setColor(pal.press);
        s.addState(new int[]{android.R.attr.state_pressed}, p);
        s.addState(new int[]{}, null);
        return s;
    }

    private void helpNote(String txt) {
        if (currentCard == null) return;
        if (searching()) {
            if (!matchesSearch(txt, "", "")) return;
            ensureSectionLabel();
        } else if (currentCard.getVisibility() != View.VISIBLE) return;
        searchHits++;
        if (currentCardRows > 0) currentCard.addView(pal.dividerLine(this));
        currentCardRows++;
        TextView t = new TextView(this);
        t.setText(txt);
        t.setTextSize(12.5f);
        t.setTextColor(pal.sub);
        t.setPadding((int) dp(20), (int) dp(12), (int) dp(20), (int) dp(12));
        currentCard.addView(t);
    }

    private void field(String label, final String prefKey, String hint) {
        if (currentCard == null) return;
        if (searching()) {
            if (!matchesSearch(label, hint, "")) return;
            ensureSectionLabel();
        } else if (currentCard.getVisibility() != View.VISIBLE) return;
        searchHits++;
        if (currentCardRows > 0) currentCard.addView(pal.dividerLine(this));
        currentCardRows++;

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding((int) dp(16), (int) dp(10), (int) dp(16), (int) dp(12));

        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(14);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setTextColor(pal.fg);
        wrap.addView(t);

        final EditText e = new EditText(this);
        e.setText(Prefs.str(this, prefKey, ""));
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        e.setTextSize(14);
        e.setTextColor(pal.accent);
        e.setHintTextColor(pal.sub);
        e.setBackgroundColor(0x00000000);
        e.setPadding(0, (int) dp(4), 0, (int) dp(2));
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                Prefs.setStr(SettingsActivity.this, prefKey, s.toString().trim());
            }
        });
        wrap.addView(e);
        currentCard.addView(wrap);
    }

    private void pickButton(int slot) {
        startActivityForResult(new Intent(this, AppPickerActivity.class)
                .putExtra("slot", slot).putExtra("button", true), REQ_BUTTON + slot);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res == RESULT_OK && data != null && req >= REQ_BUTTON && req < REQ_BUTTON + Shortcuts.BUTTON_COUNT) {
            Prefs.setStr(this, Prefs.BUTTON + (req - REQ_BUTTON),
                    data.getStringExtra("id") == null ? "" : data.getStringExtra("id"));
            rebuild();
        } else if (res == RESULT_OK && data != null && data.getData() != null) {
            if (req == REQ_VOICE_RECORD || req == REQ_VOICE_FILE) copyWelcome(data.getData());
            else if (req == REQ_AUTO_PICK) {
                Prefs.setStr(this, Prefs.AUTO_APP, "other:" + data.getStringExtra("id"));
                rebuild();
            }
        }
    }

    private String carPresetLabel() {
        CarPresets.Preset p = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        return p.name;
    }
    private String mileageLabel() {
        CarPresets.Preset p = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        float v = Prefs.flt(this, Prefs.CAR_MILEAGE, p.mileageKmpl);
        return v > 0 ? String.format(java.util.Locale.US, "%.1f km/l", v) : "Not set";
    }
    private String maxSpeedLabel() {
        CarPresets.Preset p = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        int v = Prefs.integer(this, Prefs.CAR_MAX_SPEED, p.maxSpeedKmh);
        return v > 0 ? (v + " km/h") : "Not set";
    }
    private void chooseCarPreset() {
        final CarPresets.Preset[] list = CarPresets.ALL;
        String[] labels = new String[list.length];
        int cur = 0; String curId = Prefs.str(this, Prefs.CAR_MODEL, "swift");
        for (int i = 0; i < list.length; i++) {
            CarPresets.Preset p = list[i];
            labels[i] = p.name + (p.mileageKmpl > 0 ? ("  (" + p.mileageKmpl + " km/l, " + p.maxSpeedKmh + " km/h)") : "");
            if (p.id.equals(curId)) cur = i;
        }
        iosChoice("Select car model", labels, cur, which -> {
            CarPresets.apply(SettingsActivity.this, list[which]);
            rebuild();
        });
    }
    private String tankLabel() { float v = Prefs.flt(this, Prefs.CAR_TANK_L, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f L", v) : "Not set"; }
    private String fuelLeftLabel() { float v = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f L", v) : "Not set"; }
    private String odoLabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).odoKm()); }
    private String tripALabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).tripAKm()); }
    private String tripBLabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).tripBKm()); }
    private String avgLabel() { float v = Prefs.flt(this, Prefs.CAR_AVG_MANUAL, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f km/h (manual)", v) : "Auto (GPS)"; }
    private String nextRefuelLabel() { float v = Prefs.flt(this, Prefs.CAR_NEXT_REFUEL_KM, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.0f km (ODO)", v) : "Not set"; }

    private void chooseMapsApp() {
        final List<Apps.AppItem> apps = Apps.launchableApps(this);
        final String[] names = new String[apps.size() + 1];
        names[0] = "Auto (geo: intent)";
        for (int i = 0; i < apps.size(); i++) names[i + 1] = apps.get(i).label;
        iosChoice("Choose Maps app", names, 0, which -> {
            Prefs.setStr(this, Prefs.MAPS_APP, which == 0 ? "" : apps.get(which - 1).id());
            rebuild();
        });
    }

    private void chooseVoice() {
        final String[] items = {Welcome.OFF_TEXT, Welcome.CHIME_TEXT, Welcome.TTS_TEXT, Welcome.CUSTOM_TEXT};
        final int[] modes = {Welcome.OFF, Welcome.CHIME, Welcome.TTS, Welcome.CUSTOM};
        iosChoice("Welcome sound", items, -1, which -> {
            int m = modes[which];
            if (m == Welcome.CUSTOM && !Welcome.file(this).exists()) {
                Toast.makeText(this, "Pick or record a sound file below", Toast.LENGTH_LONG).show();
            }
            Prefs.setInt(this, Prefs.VOICE, m);
            rebuild();
        });
    }

    private void pickVoiceFile() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), REQ_VOICE_FILE);
        } catch (Exception ignored) {
            Toast.makeText(this, "No audio file picker found", Toast.LENGTH_SHORT).show();
        }
    }

    private void promptVoiceMessage() {
        iosValue("Welcome greeting text", Welcome.DEFAULT_MSG, Welcome.message(this), TEXT, s -> {
            Prefs.setStr(this, Prefs.VOICE_MSG, s);
            rebuild();
        });
    }

    private void manageHiddenApps() {
        final java.util.Set<String> h = Shortcuts.hidden(this);
        if (h.isEmpty()) {
            Toast.makeText(this, "No hidden apps (long-press in All Apps to hide)", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] ids = h.toArray(new String[0]);
        iosChoice("Tap an app to unhide", ids, -1, which -> {
            Shortcuts.toggleHidden(this, ids[which]);
            Toast.makeText(this, "Unhidden", Toast.LENGTH_SHORT).show();
            rebuild();
        });
    }

    private void recordVoice() {
        iosConfirm("Record welcome greeting",
                "Record a short message. It plays locally on your head unit and is never uploaded.",
                "Record", () -> {
                    try {
                        Uri out = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                        startActivityForResult(new Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
                                .putExtra(MediaStore.EXTRA_OUTPUT, out), REQ_VOICE_RECORD);
                    } catch (Exception ignored) {
                        Toast.makeText(this, "No voice recorder found", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private void copyWelcome(Uri uri) {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return;
            FileOutputStream out = new FileOutputStream(Welcome.file(this));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.close();
            Prefs.setInt(this, Prefs.VOICE, Welcome.CUSTOM);
            Toast.makeText(this, "Greeting saved", Toast.LENGTH_SHORT).show();
            rebuild();
        } catch (Exception e) {
            Toast.makeText(this, "Could not save recording", Toast.LENGTH_SHORT).show();
        }
    }

    private void chooseAuto() {
        final String[] items = {"Auto-detect (Open Headunit / ZLink / AutoKit)", "Open Headunit (Android Auto)", "Off", "Choose installed app..."};
        iosChoice("Android Auto / projection app", items, -1, which -> {
            if (which == 0) Prefs.setStr(this, Prefs.AUTO_APP, "");
            else if (which == 1) Prefs.setStr(this, Prefs.AUTO_APP, "openheadunit");
            else if (which == 2) Prefs.setStr(this, Prefs.AUTO_APP, "off");
            else startActivityForResult(new Intent(this, AppPickerActivity.class)
                    .putExtra("slot", 0).putExtra("button", true), REQ_AUTO_PICK);
            rebuild();
        });
    }

    private void promptGeo(String key, String title) {
        iosValue(title, "Address, or geo:lat,lon?q=...", Prefs.str(this, key, ""), TEXT, s -> {
            Prefs.setStr(this, key, s);
            rebuild();
        });
    }

    private void showAdbHelp() {
        String txt = "adb connect <T5_IP>:5555\n"
                + "adb install -r car-launcher.apk\n"
                + "adb shell pm grant com.carlauncher android.permission.ACCESS_FINE_LOCATION\n"
                + "adb shell cmd notification allow_listener com.carlauncher/com.carlauncher.MediaListenerService\n"
                + "adb shell cmd package set-home-activity com.carlauncher/.MainActivity\n\n"
                + "Undo:\n"
                + "adb shell cmd package set-home-activity -\n"
                + "adb uninstall com.carlauncher";
        iosDialog("ADB commands", txt, null, new String[]{"‹  BACK"}, new Runnable[]{() -> {}}, false);
    }

    // ---- iOS-style in-app popups: appear on the first tap, no gray system scrim or second dialog ----
    private interface SaveAction { void save(String value); }
    private interface ChoiceAction { void pick(int which); }

    private void dismissSheet() {
        if (sheet != null) {
            try { sheet.dismiss(); } catch (Exception ignored) {}
            sheet = null;
        }
    }

    private EditText iosInput(String hint, String initial, int inputType) {
        final EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(pal.sub);
        et.setText(initial == null ? "" : initial);
        et.setInputType(inputType);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        et.setSingleLine(true);
        pal.input(this, et);
        return et;
    }

    private void iosValue(String title, String hint, String initial, int inputType, SaveAction onSave) {
        iosValue(title, hint, initial, inputType, null, onSave);
    }

    private void iosValue(String title, String hint, String initial, int inputType,
                          android.text.InputFilter filter, SaveAction onSave) {
        final EditText et = iosInput(hint, initial, inputType);
        if (filter != null) et.setFilters(new android.text.InputFilter[]{filter});
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(et);
        iosDialog(title, body, new String[]{"‹  BACK", "Save"}, new Runnable[]{
                () -> {},
                () -> onSave.save(et.getText().toString().trim())
        }, true);
    }

    private void camSet(String key, int v) {
        Prefs.setInt(this, key, v);
        rebuild();
    }

    private void pickCamera() {
        if (!Prefs.str(this, Prefs.ROAD_CAM, "").isEmpty() && !RoadCamera.allowed(this)) { requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 12); return; }
        String[] ids = RoadCamera.ids(this), names = new String[ids.length + 1];
        names[0] = "None";
        int sel = 0;
        for (int i = 0; i < ids.length; i++) {
            names[i + 1] = RoadCamera.label(this, ids[i]);
            if (ids[i].equals(Prefs.str(this, Prefs.ROAD_CAM, ""))) sel = i + 1;
        }
        iosChoice(ids.length == 0 ? "No camera found on this unit yet" : "Which camera?", names, sel, i -> {
            Prefs.setStr(this, Prefs.ROAD_CAM, i == 0 ? "" : ids[i - 1]);
            rebuild();
            if (i > 0 && !RoadCamera.allowed(this)) requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 12);
        });
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == 12) rebuild();
    }

    /** Standing still only: a small live picture to set the camera up. */
    private void checkCamera() {
        final int w = RoadVision.W, h = RoadVision.H;
        final android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        final int[] px = new int[w * h];
        final android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setImageBitmap(bmp);
        iv.setMinimumHeight(Math.round(dp(200)));
        final TextView note = new TextView(this);
        note.setTextColor(pal.sub);
        note.setPadding(0, Math.round(dp(10)), 0, 0);
        note.setText("Starting the camera…");
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Math.round(dp(20)), Math.round(dp(8)), Math.round(dp(20)), 0);
        body.addView(iv, new LinearLayout.LayoutParams(-1, Math.round(dp(200))));
        body.addView(note);
        final RoadCamera rc = new RoadCamera(this);
        rc.preview = (grey, s) -> {
            for (int i = 0; i < px.length; i++) px[i] = 0xFF000000 | (grey[i] & 255) * 0x010101;
            final float[] xs = new float[RoadVision.MAX_LINES * 4];
            int n = 0;
            for (RoadVision.Line l : s.lines) if (l.sure()) {
                float d0 = 8, d1 = h - s.vy;
                xs[n++] = s.vx + l.x / s.camH * d0; xs[n++] = s.vy + d0;
                xs[n++] = s.vx + l.x / s.camH * d1; xs[n++] = h;
            }
            final int count = n;
            final boolean ok = s.usable;
            runOnUiThread(() -> {
                bmp.setPixels(px, 0, w, 0, 0, w, h);
                p.setStrokeWidth(2);
                p.setColor(ok ? 0xFF2ECC71 : 0xFFF2B632);
                cv.drawLines(xs, 0, count, p);
                iv.invalidate();
            });
        };
        dismissSheet();
        final android.os.Handler hd = new android.os.Handler(getMainLooper());
        final Runnable tell = new Runnable() {
            @Override public void run() {
                note.setText(!rc.problem().isEmpty() ? rc.problem() : rc.live() ? "Lanes found. The home screen will draw this road"
                        : "The road should be upright and fill the lower half. Lanes are found while driving on a marked road");
                hd.postDelayed(this, 700);
            }
        };
        sheet = new TeslaDialog(this).setTitle("Check camera").setView(body).setNegativeButton("Close", null).show();
        sheet.setOnDismissListener(d -> { hd.removeCallbacks(tell); rc.stop(); });
        camCheck = rc;
        rc.start();
        hd.postDelayed(tell, 1500);
    }
    private RoadCamera camCheck;

    @Override protected void onPause() {
        if (camCheck != null) { camCheck.stop(); camCheck = null; dismissSheet(); }
        super.onPause();
    }

    private void iosChoice(String title, String[] items, int selected, ChoiceAction onPick) {
        String[] shown = items.clone();
        if (selected >= 0 && selected < shown.length) shown[selected] += "   ✓";
        dismissSheet();
        sheet = new TeslaDialog(this).setTitle(title).setItems(shown, (d, which) -> onPick.pick(which))
                .setNegativeButton("Close", null).show();
    }

    private void iosConfirm(String title, String message, String ok, Runnable action) {
        iosDialog(title, message, null, new String[]{"‹  BACK", ok},
                new Runnable[]{() -> {}, action}, false);
    }

    private void trafficKeyDialog() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("TomTom API key");
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        et.setText(Prefs.str(this, Prefs.TRAFFIC_KEY, ""));
        TeslaDialog.keyboard(new TeslaDialog(this).setTitle("Live traffic")
                .setMessage("Get a key at developer.tomtom.com. While you drive, your position is sent to TomTom every 2 minutes or so. Cars show how busy the road is, not where each car is.")
                .setView(et)
                .setPositiveButton("Save", (d, w) -> { TrafficClient.setKey(this, et.getText().toString().trim()); rebuild(); })
                .setNeutralButton("Turn off", (d, w) -> { TrafficClient.setKey(this, ""); rebuild(); })
                .setNegativeButton("Cancel", null).show(), et);
    }

    private void iosDialog(String title, View body, String[] labels, Runnable[] actions, boolean focusInput) {
        iosDialog(title, null, body, labels, actions, focusInput);
    }

    private void iosDialog(String title, String message, View body, String[] labels, Runnable[] actions, boolean focusInput) {
        android.app.AlertDialog.Builder b = new TeslaDialog(this).setTitle(title);
        if (message != null && !message.isEmpty()) b.setMessage(message);
        if (body != null) {
            body.setPadding((int) dp(24), (int) dp(4), (int) dp(24), 0);
            b.setView(body);
        }
        // First label backs out, the last one confirms
        int last = labels.length - 1;
        b.setNegativeButton(last == 0 ? "Close" : "Cancel", (d, w) -> actions[0].run());
        if (last > 0) b.setPositiveButton(labels[last], (d, w) -> actions[last].run());
        dismissSheet();
        android.app.AlertDialog d = b.show();
        sheet = d;
        EditText et = focusInput && body != null ? findEditText(body) : null;
        if (et != null) TeslaDialog.keyboard(d, et);
    }

    private EditText findEditText(View v) {
        if (v instanceof EditText) return (EditText) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                EditText r = findEditText(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private String voiceLabel() {
        int v = Welcome.choice(this);
        return v == Welcome.CUSTOM ? Welcome.CUSTOM_TEXT : v == Welcome.TTS ? Welcome.TTS_TEXT : Welcome.OFF_TEXT;
    }

    private String autoLabel() {
        String a = Prefs.str(this, Prefs.AUTO_APP, "");
        return "off".equals(a) ? "Turned off" : "openheadunit".equals(a) ? "Open Headunit" : a.startsWith("other:") ? "Selected app" : "Auto-detect";
    }

    private String mapsLabel() {
        String id = Prefs.str(this, Prefs.MAPS_APP, "");
        if (id.isEmpty()) return "Auto";
        int slash = id.indexOf('/');
        Apps.Resolved r = slash > 0
                ? Apps.fromComponent(this, id.substring(0, slash), id.substring(slash + 1))
                : Apps.fromPackage(this, id);
        return r == null ? "Auto" : r.label;
    }

    private String shortMsg(String s) {
        return s.length() > 22 ? s.substring(0, 22) + "…" : s;
    }

    private String shortText(String key) {
        String s = Prefs.str(this, key, "");
        return s.isEmpty() ? "Not set" : (s.length() > 22 ? s.substring(0, 22) + "…" : s);
    }

    private static String onOff(boolean v) { return v ? "On" : "Off"; }
}
