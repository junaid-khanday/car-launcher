package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/** Settings screen styled identically to the launcher's warm Dark/Light rounded card dashboard. */
public final class SettingsActivity extends Activity {
    private static final int REQ_BUTTON = 100, REQ_CAR_PHOTO = 200,
            REQ_VOICE_RECORD = 201, REQ_VOICE_FILE = 203, REQ_AUTO_PICK = 202;
    private static final String[] COLOR_NAMES = {"White", "Silver", "Grey", "Black", "Red", "Blue", "Green", "Orange"};

    private LinearLayout root;
    private LinearLayout currentCard;
    private int currentCardRows;
    private int searchHits;
    private String openSection = null;
    private String searchQuery = "";
    private String pendingSection = "";
    private ThemePalette pal;

    private static final String[] SECTIONS = {
            "Display & look", "Region & location", "Welcome sound", "Driving",
            "Shortcuts", "Engine & tools", "Permissions", "Home & safety", "Topway T5 MCU & CAN"
    };

    private boolean searching() { return searchQuery != null && !searchQuery.isEmpty(); }

    @Override public void onBackPressed() {
        if (searching()) { searchQuery = ""; rebuild(); return; }
        if (openSection != null) { openSection = null; rebuild(); return; }
        super.onBackPressed();
    }

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.settings_title);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) dp(16);
        root.setPadding(pad, (int) dp(6), pad, (int) dp(28));
        sv.addView(root);
        setContentView(sv);

        applyWindowMode();
        rebuild();
    }

    @Override protected void onResume() {
        super.onResume();
        applyWindowMode();
        rebuild();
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
        currentCard = null;
        currentCardRows = 0;
        searchHits = 0;

        // Top rounded header card with "< BACK" on every screen
        LinearLayout headerCard = makeCard(0);
        headerCard.addView(settingsHeader());
        root.addView(headerCard);

        if (openSection == null && !searching()) {
            drawSectionMenu();
            return;
        }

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
        row("Car model / preset", "Applies car name, shape, mileage, max speed (Swift specs etc.)", carPresetLabel(), v -> chooseCarPreset());
        row("Car shape", null, niceShape(), v -> chooseShape());
        row("Car colour", null, colourName(), v -> chooseColour());
        row("Mileage (km/l)", "Used on cluster display (real spec value)", mileageLabel(), v -> editMileage());
        row("Max speed (km/h)", "Used for dial/gear reference", maxSpeedLabel(), v -> editMaxSpeed());
        row("Tank capacity (L)", "For real range calculation", tankLabel(), v -> editTank());
        row("Fuel left (L)", "Current fuel in tank (set from your car)", fuelLeftLabel(), v -> editFuelLeft());
        row("Odometer (km)", "Set total ODO to match your car", odoLabel(), v -> editOdo());
        row("Trip A (km)", "Manual Trip A value", tripALabel(), v -> editTripA());
        row("Trip B (km)", "Manual Trip B value", tripBLabel(), v -> editTripB());
        row("Manual avg speed (km/h)", "0 = auto calculate from GPS", avgLabel(), v -> editAvg());
        row("Next refuel at ODO (km)", "0 = unset; shows km left to refuel", nextRefuelLabel(), v -> editNextRefuel());
        row("Custom car photo", "Plain background removed automatically", "Choose / clear", v -> pickCarPhoto());

        // ---- Welcome sound ----
        section("Welcome sound");
        row("Welcome sound", "Played each time the display starts", Welcome.label(Welcome.choice(this)), v -> chooseVoice());
        row("Preview / test sound", "Hear the selected greeting now", "Play", v -> {
            Welcome.preview(this);
            Toast.makeText(this, "Playing " + Welcome.label(
                    Welcome.choice(this) == Welcome.OFF ? Welcome.CHIME : Welcome.choice(this)), Toast.LENGTH_SHORT).show();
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
        final int[] limits = {0, 30, 40, 50, 60, 80, 100, 120, 140};
        int curLimit = Prefs.integer(this, Prefs.SPEED_LIMIT, 0);
        row("Speed limit warning", "Speed turns red above this limit",
                curLimit == 0 ? "Off" : curLimit + " km/h", v -> {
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
                onOff(Prefs.bool(this, Prefs.DRIVE_SERVICE, false)), v -> {
            boolean on = !Prefs.bool(this, Prefs.DRIVE_SERVICE, false);
            Prefs.setBool(this, Prefs.DRIVE_SERVICE, on);
            DriveService.sync(this);
            rebuild();
        });
        row("Reset distance stats", "Clear today, 7-day and total km", "Reset", v ->
                new AlertDialog.Builder(this).setTitle("Reset distance stats?")
                        .setMessage("This clears today, last 7 days, since installed and current trip distance.")
                        .setPositiveButton("Reset", (d, w) -> {
                            TripTracker.shared(this).resetAllDistance();
                            Toast.makeText(this, "Distance stats reset", Toast.LENGTH_SHORT).show();
                            rebuild();
                        }).setNegativeButton("Cancel", null).show());
        row("Open at every start", "Launch automatically on head-unit boot",
                onOff(Prefs.bool(this, Prefs.OPEN_AT_START, false)), v -> {
            boolean on = !Prefs.bool(this, Prefs.OPEN_AT_START, false);
            Prefs.setBool(this, Prefs.OPEN_AT_START, on);
            if (on && !Settings.canDrawOverlays(this)) {
                new AlertDialog.Builder(this).setTitle("Boot assist (optional)")
                        .setMessage("Grant \"Display over other apps\" so the launcher can re-appear if the stock home appears a few seconds after boot.")
                        .setPositiveButton("Open setting", (d, w) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {}
                        }).setNegativeButton("Close", null).show();
            }
            rebuild();
        });
        row("Mute audio", "Toggles the main music stream",
                Prefs.bool(this, Prefs.MUTE, false) ? "Muted" : "On", v -> {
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
        row("Fuel Log", "Optional companion app", fuelLabel(), v -> {
            Intent i = Shortcuts.fuelLog(this);
            if (i == null) startActivity(new Intent(this, AppStoreActivity.class));
            else startActivity(i);
        });
        row("Guided setup", "Step-by-step checklist", "Open",
                v -> startActivity(new Intent(this, SetupActivity.class)));
        row("Diagnostics", "Check permissions & last crash", "Open",
                v -> startActivity(new Intent(this, DiagnosticsActivity.class)));
        row("Recommended apps", "Optional free apps", "Open",
                v -> startActivity(new Intent(this, AppStoreActivity.class)));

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
                new AlertDialog.Builder(this).setTitle("Allow display over other apps")
                        .setMessage("Grant \"Display over other apps\" so a small < BACK chip appears over external apps.")
                        .setPositiveButton("Open setting", (d, w) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignored) {}
                        }).setNegativeButton("Close", null).show();
            }
        });
        row("Default Home app", "Switch between this launcher and stock", "Choose", v -> {
            try { startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)); }
            catch (Exception e) { showAdbHelp(); }
        });
        row("Reset tile assignments", "Restore automatic app detection", "Reset", v ->
                new AlertDialog.Builder(this).setMessage("Reset all tile assignments to automatic detection?")
                        .setPositiveButton("Reset", (d, w) -> {
                            for (int i = 0; i < Apps.SLOT_COUNT; i++) Prefs.tileOverride(this, i, "");
                            Toast.makeText(this, "Tiles reset", Toast.LENGTH_SHORT).show();
                        }).setNegativeButton("Cancel", null).show());
        row("ADB commands", "Install / undo reference", "Show", v -> showAdbHelp());

        // ---- Topway T5 MCU / CAN ----
        section("Topway T5 MCU & CAN");
        helpNote("Steering wheel media and volume keys work automatically. For vendor broadcasts (gear, RPM, ILL), capture them with .\\tools\\inspect-t5.ps1 -WatchMcu and enter the keys below.");
        field("Broadcast action", Prefs.MCU_ACTION, "e.g. com.tw.mcu.MCU_STATUS");
        field("Steering key extra", Prefs.MCU_KEY_EXTRA, "e.g. keycode");
        field("Gear extra", Prefs.MCU_GEAR_EXTRA, "e.g. gear");
        field("RPM extra", Prefs.MCU_RPM_EXTRA, "e.g. rpm");
        field("ILL / headlight extra", Prefs.MCU_ILL_EXTRA, "e.g. illumination");

        if (searching() && searchHits == 0) {
            LinearLayout card = makeCard(10);
            TextView none = new TextView(this);
            none.setText("No settings found for \"" + searchQuery + "\". Try region, theme, brightness, speed limit.");
            none.setTextSize(14);
            none.setTextColor(pal.sub);
            none.setPadding((int) dp(20), (int) dp(18), (int) dp(20), (int) dp(18));
            card.addView(none);
            root.addView(card);
        }
    }

    private LinearLayout makeCard(int topMarginDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pal.cardBg(this, 12));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) dp(topMarginDp);
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout settingsHeader() {
        String title = searching() ? "Search results" : (openSection == null ? "Settings" : openSection);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(pal.bg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(48)));

        TextView back = new TextView(this);
        back.setText("‹  BACK");
        back.setTextSize(17);
        back.setTextColor(pal.accent);
        back.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setPadding((int) dp(4), 0, (int) dp(10), 0);
        back.setOnClickListener(v -> onBackPressed());
        row.addView(back, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        t.setTextSize(openSection == null && !searching() ? 30 : 24);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding((int) dp(4), 0, (int) dp(4), (int) dp(10));
        wrap.addView(t);
        return wrap;
    }

    private void drawSectionMenu() {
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
        root.addView(searchCard);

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
            root.addView(card);
        }
    }

    private String sectionSubtitle(String title) {
        if ("Display & look".equals(title)) return "Theme, brightness, fullscreen, clock, car look";
        if ("Region & location".equals(title)) {
            String r = Prefs.str(this, Prefs.REGION, "").trim();
            return "Region / city: " + (r.isEmpty() ? "Not set" : r) + ", Home & Work address";
        }
        if ("Welcome sound".equals(title)) return "Greeting, sound file, record, delay";
        if ("Driving".equals(title)) return "Units, speed limit, weather, trip, boot";
        if ("Shortcuts".equals(title)) return "Android Auto, Maps, quick icons, hidden apps";
        if ("Engine & tools".equals(title)) return "OBD-II, Fuel Log, setup & diagnostics";
        if ("Permissions".equals(title)) return "GPS and song access";
        if ("Home & safety".equals(title)) return "Floating Back, default Home, ADB";
        return "MCU broadcast keys for steering/gear/RPM";
    }

    private void promptSearch() {
        final EditText et = new EditText(this);
        et.setHint("Search e.g. region, theme, brightness, speed limit");
        et.setSingleLine(true);
        et.setText(searchQuery);
        new AlertDialog.Builder(this).setTitle("Search settings").setView(et)
                .setPositiveButton("Search", (d, w) -> {
                    searchQuery = et.getText().toString().trim().toLowerCase(java.util.Locale.US);
                    openSection = null;
                    rebuild();
                })
                .setNeutralButton("Clear", (d, w) -> { searchQuery = ""; rebuild(); })
                .setNegativeButton("<  BACK", null)
                .show();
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
        root.addView(currentCard);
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

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding((int) dp(16), (int) dp(13), (int) dp(16), (int) dp(13));
        line.setClickable(true);
        line.setFocusable(true);
        line.setBackground(rowRipple());
        line.setOnClickListener(click);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = (int) dp(12);

        TextView titleTv = new TextView(this);
        titleTv.setText(label);
        titleTv.setTextSize(16.5f);
        titleTv.setTextColor(pal.fg);
        titleTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        left.addView(titleTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(this);
            subTv.setText(subtitle);
            subTv.setTextSize(12.5f);
            subTv.setTextColor(pal.sub);
            subTv.setPadding(0, (int) dp(2), 0, 0);
            left.addView(subTv);
        }
        line.addView(left, llp);

        boolean isSwitch = "On".equals(value) || "Off".equals(value);
        if (isSwitch) {
            line.addView(iosSwitch("On".equals(value)));
        } else {
            TextView valTv = new TextView(this);
            valTv.setText(value);
            valTv.setTextSize(15);
            valTv.setTextColor(pal.sub);
            valTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC));
            valTv.setGravity(Gravity.END);
            line.addView(valTv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        currentCard.addView(line);
    }

    private View iosSwitch(boolean on) {
        int w = (int) dp(50), h = (int) dp(30);
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(h / 2f);
        track.setColor(on ? pal.accent : (pal.night ? 0xFF39393D : 0xFFE9E9EA));
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.HORIZONTAL);
        shell.setGravity(on ? Gravity.END : Gravity.START);
        shell.setPadding(on ? (int) dp(2) : 0, 0, on ? 0 : (int) dp(2), 0);
        shell.setBackground(track);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        shell.setLayoutParams(lp);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setCornerRadius(dp(13));
        thumb.setColor(0xFFFFFFFF);
        View knob = new View(this);
        knob.setBackground(thumb);
        knob.setLayoutParams(new LinearLayout.LayoutParams((int) dp(26), (int) dp(26)));
        shell.addView(knob);
        return shell;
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
        wrap.setPadding((int) dp(20), (int) dp(10), (int) dp(20), (int) dp(12));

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
            if (req == REQ_CAR_PHOTO) copyCarPhoto(data.getData());
            else if (req == REQ_VOICE_RECORD || req == REQ_VOICE_FILE) copyWelcome(data.getData());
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
        new android.app.AlertDialog.Builder(this).setTitle("Select car model").setSingleChoiceItems(labels, cur, (d, w) -> {
            CarPresets.apply(SettingsActivity.this, list[w]);
            d.dismiss(); rebuild();
        }).setNegativeButton("Cancel", null).show();
    }
    private void editMileage() {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        CarPresets.Preset p = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        float v = Prefs.flt(this, Prefs.CAR_MILEAGE, p.mileageKmpl);
        et.setText(v > 0 ? String.valueOf(v) : "");
        new android.app.AlertDialog.Builder(this).setTitle("Mileage (km/l)").setView(et)
            .setPositiveButton("Save", (d, w) -> {
                try { float nv = Float.parseFloat(et.getText().toString().trim()); if (nv > 0) Prefs.setFlt(SettingsActivity.this, Prefs.CAR_MILEAGE, nv); } catch (Exception ignored) {}
                rebuild();
            }).setNegativeButton("Cancel", null).show();
    }
    private void editMaxSpeed() {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        CarPresets.Preset p = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        int v = Prefs.integer(this, Prefs.CAR_MAX_SPEED, p.maxSpeedKmh);
        et.setText(v > 0 ? String.valueOf(v) : "");
        new android.app.AlertDialog.Builder(this).setTitle("Max speed (km/h)").setView(et)
            .setPositiveButton("Save", (d, w) -> {
                try { int nv = Integer.parseInt(et.getText().toString().trim()); if (nv > 0) Prefs.setInt(SettingsActivity.this, Prefs.CAR_MAX_SPEED, nv); } catch (Exception ignored) {}
                rebuild();
            }).setNegativeButton("Cancel", null).show();
    }

    private String tankLabel() { float v = Prefs.flt(this, Prefs.CAR_TANK_L, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f L", v) : "Not set"; }
    private String fuelLeftLabel() { float v = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f L", v) : "Not set"; }
    private String odoLabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).odoKm()); }
    private String tripALabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).tripAKm()); }
    private String tripBLabel() { return String.format(java.util.Locale.US, "%.1f km", TripTracker.shared(this).tripBKm()); }
    private String avgLabel() { float v = Prefs.flt(this, Prefs.CAR_AVG_MANUAL, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.1f km/h (manual)", v) : "Auto (GPS)"; }
    private String nextRefuelLabel() { float v = Prefs.flt(this, Prefs.CAR_NEXT_REFUEL_KM, 0f); return v > 0 ? String.format(java.util.Locale.US, "%.0f km (ODO)", v) : "Not set"; }

    private void editTank() { editFloatPref("Tank capacity (L)", Prefs.CAR_TANK_L, 0f); }
    private void editFuelLeft() { editFloatPref("Fuel left (L)", Prefs.CAR_FUEL_L, 0f); }
    private void editAvg() { editFloatPref("Manual avg speed (km/h, 0=auto)", Prefs.CAR_AVG_MANUAL, 0f); }
    private void editNextRefuel() { editFloatPref("Next refuel at ODO (km, 0=unset)", Prefs.CAR_NEXT_REFUEL_KM, 0f); }
    private void editOdo() {
        final EditText et = new EditText(this); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(java.util.Locale.US, "%.1f", TripTracker.shared(this).odoKm()));
        new android.app.AlertDialog.Builder(this).setTitle("Set odometer (km)").setView(et)
            .setPositiveButton("Save", (d,w)->{ try { TripTracker.shared(this).setOdoKm(Float.parseFloat(et.getText().toString().trim())); } catch(Exception ignored){} rebuild(); })
            .setNegativeButton("Cancel", null).show();
    }
    private void editTripA() {
        final EditText et = new EditText(this); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(java.util.Locale.US, "%.1f", TripTracker.shared(this).tripAKm()));
        new android.app.AlertDialog.Builder(this).setTitle("Set Trip A (km)").setView(et)
            .setPositiveButton("Save", (d,w)->{ try { TripTracker.shared(this).setTripAKm(Float.parseFloat(et.getText().toString().trim())); } catch(Exception ignored){} rebuild(); })
            .setNeutralButton("Reset", (d,w)->{ TripTracker.shared(this).resetTripA(); rebuild(); })
            .setNegativeButton("Cancel", null).show();
    }
    private void editTripB() {
        final EditText et = new EditText(this); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(java.util.Locale.US, "%.1f", TripTracker.shared(this).tripBKm()));
        new android.app.AlertDialog.Builder(this).setTitle("Set Trip B (km)").setView(et)
            .setPositiveButton("Save", (d,w)->{ try { TripTracker.shared(this).setTripBKm(Float.parseFloat(et.getText().toString().trim())); } catch(Exception ignored){} rebuild(); })
            .setNeutralButton("Reset", (d,w)->{ TripTracker.shared(this).resetTripB(); rebuild(); })
            .setNegativeButton("Cancel", null).show();
    }
    private void editFloatPref(String title, String key, float def) {
        final EditText et = new EditText(this); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        float v = Prefs.flt(this, key, def); et.setText(v > 0 ? String.valueOf(v) : "");
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("Save", (d,w)->{ try { float nv = Float.parseFloat(et.getText().toString().trim()); Prefs.setFlt(SettingsActivity.this, key, Math.max(0f, nv)); } catch(Exception ignored){} rebuild(); })
            .setNegativeButton("Cancel", null).show();
    }

    private void chooseMapsApp() {
        final List<Apps.AppItem> apps = Apps.launchableApps(this);
        final String[] names = new String[apps.size() + 1];
        names[0] = "Auto (geo: intent)";
        for (int i = 0; i < apps.size(); i++) names[i + 1] = apps.get(i).label;
        new AlertDialog.Builder(this).setTitle("Choose Maps app")
                .setItems(names, (d, which) -> {
                    Prefs.setStr(this, Prefs.MAPS_APP, which == 0 ? "" : apps.get(which - 1).id());
                    rebuild();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseShape() {
        new AlertDialog.Builder(this).setTitle("Car shape")
                .setItems(CarArt.SHAPES, (d, which) -> {
                    Prefs.setStr(this, Prefs.CAR_SHAPE, SetupActivity.shapeKey(CarArt.SHAPES[which]));
                    rebuild();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseColour() {
        new AlertDialog.Builder(this).setTitle("Car colour")
                .setItems(COLOR_NAMES, (d, which) -> {
                    Prefs.setInt(this, Prefs.CAR_COLOR, CarArt.COLORS[which]);
                    rebuild();
                }).setNegativeButton("Close", null).show();
    }

    private void pickCarPhoto() {
        new AlertDialog.Builder(this).setTitle("Custom car photo")
                .setMessage("Choose a photo with a plain background; the background is removed automatically.")
                .setPositiveButton("Choose photo", (d, w) -> {
                    try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_CAR_PHOTO); }
                    catch (Exception ignored) { Toast.makeText(this, "No photo picker", Toast.LENGTH_SHORT).show(); }
                })
                .setNeutralButton("Clear photo", (d, w) -> {
                    new File(getFilesDir(), "car.png").delete();
                    Prefs.setStr(this, Prefs.CAR_SHAPE, "hatch");
                    rebuild();
                })
                .setNegativeButton("Close", null).show();
    }

    private void copyCarPhoto(Uri uri) {
        try {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(getContentResolver().openInputStream(uri));
            if (b == null) return;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 85, bos);
            FileOutputStream fos = new FileOutputStream(new File(getFilesDir(), "car.png"));
            fos.write(bos.toByteArray());
            fos.close();
            b.recycle();
            Prefs.setStr(this, Prefs.CAR_SHAPE, "custom");
            rebuild();
        } catch (Exception e) {
            Toast.makeText(this, "Could not load photo", Toast.LENGTH_SHORT).show();
        }
    }

    private void chooseVoice() {
        final String[] items = {Welcome.OFF_TEXT, Welcome.CHIME_TEXT, Welcome.TTS_TEXT, Welcome.CUSTOM_TEXT};
        final int[] modes = {Welcome.OFF, Welcome.CHIME, Welcome.TTS, Welcome.CUSTOM};
        new AlertDialog.Builder(this).setTitle("Welcome sound")
                .setItems(items, (d, which) -> {
                    int m = modes[which];
                    if (m == Welcome.CUSTOM && !Welcome.file(this).exists()) {
                        Toast.makeText(this, "Pick or record a sound file below", Toast.LENGTH_LONG).show();
                    }
                    Prefs.setInt(this, Prefs.VOICE, m);
                    rebuild();
                }).setNegativeButton("Close", null).show();
    }

    private void pickVoiceFile() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), REQ_VOICE_FILE);
        } catch (Exception ignored) {
            Toast.makeText(this, "No audio file picker found", Toast.LENGTH_SHORT).show();
        }
    }

    private void promptVoiceMessage() {
        final EditText et = new EditText(this);
        et.setHint(Welcome.DEFAULT_MSG);
        et.setText(Welcome.message(this));
        new AlertDialog.Builder(this).setTitle("Welcome greeting text").setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    Prefs.setStr(this, Prefs.VOICE_MSG, et.getText().toString().trim());
                    rebuild();
                }).setNegativeButton("Cancel", null).show();
    }

    private void manageHiddenApps() {
        final java.util.Set<String> h = Shortcuts.hidden(this);
        if (h.isEmpty()) {
            Toast.makeText(this, "No hidden apps (long-press in All Apps to hide)", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] ids = h.toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Tap an app to unhide")
                .setItems(ids, (d, which) -> {
                    Shortcuts.toggleHidden(this, ids[which]);
                    Toast.makeText(this, "Unhidden", Toast.LENGTH_SHORT).show();
                    rebuild();
                })
                .setNeutralButton("Unhide all", (d, w) -> {
                    Prefs.setStr(this, Prefs.HIDDEN, "");
                    rebuild();
                })
                .setNegativeButton("Close", null).show();
    }

    private void recordVoice() {
        new AlertDialog.Builder(this).setTitle("Record welcome greeting")
                .setMessage("Record a short message. It plays locally on your head unit and is never uploaded.")
                .setPositiveButton("Record", (d, w) -> {
                    try {
                        Uri out = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                        startActivityForResult(new Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
                                .putExtra(MediaStore.EXTRA_OUTPUT, out), REQ_VOICE_RECORD);
                    } catch (Exception ignored) {
                        Toast.makeText(this, "No voice recorder found", Toast.LENGTH_SHORT).show();
                    }
                }).setNegativeButton("Close", null).show();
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
        new AlertDialog.Builder(this).setTitle("Android Auto / projection app")
                .setItems(items, (d, which) -> {
                    if (which == 0) Prefs.setStr(this, Prefs.AUTO_APP, "");
                    else if (which == 1) Prefs.setStr(this, Prefs.AUTO_APP, "openheadunit");
                    else if (which == 2) Prefs.setStr(this, Prefs.AUTO_APP, "off");
                    else startActivityForResult(new Intent(this, AppPickerActivity.class)
                            .putExtra("slot", 0).putExtra("button", true), REQ_AUTO_PICK);
                    rebuild();
                }).setNegativeButton("Close", null).show();
    }

    private void promptGeo(String key, String title) {
        final EditText et = new EditText(this);
        et.setHint("Address, or geo:lat,lon?q=...");
        et.setText(Prefs.str(this, key, ""));
        new AlertDialog.Builder(this).setTitle(title).setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    Prefs.setStr(this, key, et.getText().toString().trim());
                    rebuild();
                }).setNegativeButton("Cancel", null).show();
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
        new AlertDialog.Builder(this).setTitle("ADB commands").setMessage(txt)
                .setPositiveButton("Close", null).show();
    }

    private String niceShape() {
        String s = Prefs.str(this, Prefs.CAR_SHAPE, "hatch");
        if ("hatch".equals(s)) return "Hatchback";
        for (String n : CarArt.SHAPES) if (SetupActivity.shapeKey(n).equals(s)) return n;
        return "Hatchback";
    }

    private String colourName() {
        int cur = Prefs.integer(this, Prefs.CAR_COLOR, CarArt.COLORS[0]);
        for (int i = 0; i < CarArt.COLORS.length; i++) if (CarArt.COLORS[i] == cur) return COLOR_NAMES[i];
        return "Custom";
    }

    private String voiceLabel() {
        int v = Welcome.choice(this);
        return v == Welcome.CUSTOM ? Welcome.CUSTOM_TEXT : v == Welcome.TTS ? Welcome.TTS_TEXT : Welcome.OFF_TEXT;
    }

    private String autoLabel() {
        String a = Prefs.str(this, Prefs.AUTO_APP, "");
        return "off".equals(a) ? "Off" : "openheadunit".equals(a) ? "Open Headunit" : a.startsWith("other:") ? "Selected app" : "Auto-detect";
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

    private String fuelLabel() {
        return Shortcuts.fuelLog(this) == null ? "Not installed" : "Installed";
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
