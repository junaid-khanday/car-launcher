package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** First-run / on-demand setup checklist styled identically to the launcher. */
public final class SetupActivity extends Activity {
    private static final int STEPS = 6;
    private int step;
    private LinearLayout card;
    private ThemePalette pal;

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        pal = ThemePalette.of(this);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(pal.bg);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) dp(12);
        outer.setPadding(pad, pad, pad, pad);

        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pal.cardBg(this, 14));
        card.setClipToOutline(true);

        card.addView(pal.header(this, "Set up (" + (step + 1) + "/" + STEPS + ")", v -> finish()));
        card.addView(pal.dividerLine(this));

        String title, desc;
        switch (step) {
            case 0:
                title = "Day and night";
                desc = "Choose how the launcher switches between Light and Dark mode, and how dim it gets at night.";
                break;
            case 1:
                title = "GPS & speed";
                desc = "Allow location for live speed, trip distance, local weather and air quality.";
                break;
            case 2:
                title = "Music controls";
                desc = "Allow notification access so the media card shows song names and controls whichever app is playing.";
                break;
            case 3:
                title = "Your car";
                desc = "Pick your car shape, colour, or your own photo, and toggle the start-up animation.";
                break;
            case 4:
                title = "Shortcuts & boot";
                desc = "Save Home/Work addresses, pick Android Auto, and keep GPS trip counting behind other apps.";
                break;
            default:
                title = "Welcome sound & engine";
                desc = "Choose a start-up chime, display voice or custom recording, and optionally link an OBD-II plug.";
                break;
        }

        LinearLayout intro = new LinearLayout(this);
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setPadding((int) dp(22), (int) dp(16), (int) dp(22), (int) dp(16));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(22);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        intro.addView(t);
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(14);
        d.setTextColor(pal.sub);
        d.setPadding(0, (int) dp(6), 0, 0);
        intro.addView(d);
        card.addView(intro);

        switch (step) {
            case 0:
                row("Theme", Prefs.str(this, Prefs.THEME, "auto"), () -> {
                    String now = Prefs.str(this, Prefs.THEME, "auto");
                    Prefs.setStr(this, Prefs.THEME, "auto".equals(now) ? "day" : "day".equals(now) ? "night" : "auto");
                });
                row("Night brightness", Math.round(Prefs.flt(this, Prefs.NIGHT_BRIGHTNESS, 0.65f) * 100) + "%", () -> {
                    float[] vals = {1f, 0.8f, 0.65f, 0.5f, 0.35f};
                    float cur = Prefs.flt(this, Prefs.NIGHT_BRIGHTNESS, 0.65f);
                    int idx = 0;
                    for (int i = 0; i < vals.length; i++) if (Math.abs(vals[i] - cur) < 0.02f) idx = i;
                    Prefs.setFlt(this, Prefs.NIGHT_BRIGHTNESS, vals[(idx + 1) % vals.length]);
                });
                break;
            case 1:
                row("GPS permission", hasLoc() ? "Granted" : "Allow", () -> requestPermissions(
                        new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION}, 12));
                row("Speed units", "kmh".equals(Prefs.str(this, Prefs.UNITS, "kmh")) ? "km/h" : "mph", () ->
                        Prefs.setStr(this, Prefs.UNITS, "kmh".equals(Prefs.str(this, Prefs.UNITS, "kmh")) ? "mph" : "kmh"));
                row("Speed limit warning", Prefs.integer(this, Prefs.SPEED_LIMIT, 0) == 0
                        ? "Off" : Prefs.integer(this, Prefs.SPEED_LIMIT, 0) + " km/h", () -> {
                    int[] limits = {0, 30, 40, 50, 60, 80, 100, 120, 140};
                    int cur = Prefs.integer(this, Prefs.SPEED_LIMIT, 0), next = limits[0];
                    for (int i = 0; i < limits.length; i++) if (limits[i] == cur) next = limits[(i + 1) % limits.length];
                    Prefs.setInt(this, Prefs.SPEED_LIMIT, next);
                });
                break;
            case 2:
                row("Song names access", MediaHub.hasPermission(this) ? "Granted" : "Enable", () -> {
                    try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
                    catch (Exception ignored) { Toast.makeText(this, "Grant via ADB: see README", Toast.LENGTH_LONG).show(); }
                });
                row("Mute audio", Prefs.bool(this, Prefs.MUTE, false) ? "Muted" : "On", () ->
                        Prefs.setBool(this, Prefs.MUTE, !Prefs.bool(this, Prefs.MUTE, false)));
                break;
            case 3:
                row("Car shape", niceShape(), () -> {
                    String[] shapes = CarArt.SHAPES;
                    String cur = Prefs.str(this, Prefs.CAR_SHAPE, "hatch");
                    int idx = 0;
                    for (int i = 0; i < shapes.length; i++) if (shapeKey(shapes[i]).equals(cur)) idx = i;
                    Prefs.setStr(this, Prefs.CAR_SHAPE, shapeKey(shapes[(idx + 1) % shapes.length]));
                });
                row("Car colour", "Cycle", () -> {
                    int[] colors = CarArt.COLORS;
                    int cur = Prefs.integer(this, Prefs.CAR_COLOR, colors[0]);
                    int idx = 0;
                    for (int i = 0; i < colors.length; i++) if (colors[i] == cur) idx = i;
                    Prefs.setInt(this, Prefs.CAR_COLOR, colors[(idx + 1) % colors.length]);
                });
                row("Custom car photo", "Choose", this::pickCarPhoto);
                row("Start-up animation", onOff(Prefs.bool(this, Prefs.INTRO, true)), () ->
                        Prefs.setBool(this, Prefs.INTRO, !Prefs.bool(this, Prefs.INTRO, true)));
                break;
            case 4:
                row("Home address", shortGeo(Prefs.HOME_GEO), () -> promptGeo(Prefs.HOME_GEO, "Home address"));
                row("Work address", shortGeo(Prefs.WORK_GEO), () -> promptGeo(Prefs.WORK_GEO, "Work address"));
                row("Android Auto", autoLabel(), this::chooseAuto);
                row("Track trip in background", onOff(Prefs.bool(this, Prefs.DRIVE_SERVICE, false)), () -> {
                    boolean v = !Prefs.bool(this, Prefs.DRIVE_SERVICE, false);
                    Prefs.setBool(this, Prefs.DRIVE_SERVICE, v);
                    DriveService.sync(this);
                });
                row("Open at every start", onOff(Prefs.bool(this, Prefs.OPEN_AT_START, false)), () -> {
                    boolean v = !Prefs.bool(this, Prefs.OPEN_AT_START, false);
                    Prefs.setBool(this, Prefs.OPEN_AT_START, v);
                    if (v && !Settings.canDrawOverlays(this)) {
                        try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()))); }
                        catch (Exception ignored) {}
                    }
                });
                break;
            default:
                row("Welcome sound", Welcome.label(Welcome.choice(this)), this::chooseVoice);
                row("Preview welcome sound", "Play", () -> Welcome.preview(this));
                row("Engine data (OBD-II)", Prefs.str(this, Prefs.OBD_PLUG, "").isEmpty()
                        ? "Not set" : Prefs.str(this, Prefs.OBD_NAME, "Configured"),
                        () -> startActivity(new Intent(this, EngineActivity.class)));
                row("Diagnostics", "Open", () -> startActivity(new Intent(this, DiagnosticsActivity.class)));
                break;
        }

        // Bottom nav row
        card.addView(pal.dividerLine(this));
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) dp(58)));

        TextView prev = navBtn(step == 0 ? "Skip" : "Back", pal.sub, v -> {
            if (step == 0) finish(); else { step--; render(); }
        });
        View sep = new View(this);
        sep.setBackgroundColor(pal.divider);
        TextView next = navBtn(step == STEPS - 1 ? "Finish" : "Next", pal.accent, v -> {
            if (step == STEPS - 1) {
                Prefs.setBool(this, Prefs.SETUP_DONE, true);
                Toast.makeText(this, "Setup complete", Toast.LENGTH_SHORT).show();
                finish();
            } else { step++; render(); }
        });
        nav.addView(prev, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        nav.addView(sep, new LinearLayout.LayoutParams(Math.max(1, (int) dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));
        nav.addView(next, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        card.addView(nav);

        outer.addView(card);
        sv.addView(outer);
        setContentView(sv);

        if (Prefs.bool(this, Prefs.IMMERSIVE, true)) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    private TextView navBtn(String label, int color, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(17);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(click);
        return tv;
    }

    private void row(String label, String value, Runnable tap) {
        card.addView(pal.dividerLine(this));
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding((int) dp(22), (int) dp(16), (int) dp(22), (int) dp(16));
        line.setOnClickListener(v -> { tap.run(); render(); });

        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(17);
        k.setTextColor(pal.fg);
        k.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        line.addView(k, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextSize(15);
        val.setTextColor(pal.accent);
        val.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        line.addView(val);
        card.addView(line);
    }

    private void pickCarPhoto() {
        try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 21); }
        catch (Exception ignored) { Toast.makeText(this, "No photo picker available", Toast.LENGTH_SHORT).show(); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 21 && res == RESULT_OK && data != null && data.getData() != null) {
            try {
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(
                        getContentResolver().openInputStream(data.getData()));
                if (b == null) return;
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 85, bos);
                java.io.FileOutputStream fos = new java.io.FileOutputStream(new java.io.File(getFilesDir(), "car.png"));
                fos.write(bos.toByteArray());
                fos.close();
                b.recycle();
                Prefs.setStr(this, Prefs.CAR_SHAPE, "custom");
            } catch (Exception e) {
                Toast.makeText(this, "Could not load photo", Toast.LENGTH_SHORT).show();
            }
        } else if (req == 22 && res == RESULT_OK && data != null) {
            Prefs.setStr(this, Prefs.AUTO_APP, "other:" + data.getStringExtra("id"));
        }
        render();
    }

    private void promptGeo(String key, String title) {
        final EditText et = new EditText(this);
        et.setHint("Address, or geo:lat,lon?q=...");
        et.setText(Prefs.str(this, key, ""));
        new AlertDialog.Builder(this).setTitle(title).setView(et)
                .setPositiveButton("Save", (d, w) -> { Prefs.setStr(this, key, et.getText().toString().trim()); render(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseAuto() {
        final String[] items = {"Auto-detect", "Open Headunit (Android Auto)", "Off", "Choose installed app..."};
        new AlertDialog.Builder(this).setTitle("Android Auto")
                .setItems(items, (d, which) -> {
                    if (which == 0) Prefs.setStr(this, Prefs.AUTO_APP, "");
                    else if (which == 1) Prefs.setStr(this, Prefs.AUTO_APP, "openheadunit");
                    else if (which == 2) Prefs.setStr(this, Prefs.AUTO_APP, "off");
                    else startActivityForResult(new Intent(this, AppPickerActivity.class)
                            .putExtra("slot", 0).putExtra("button", true), 22);
                    render();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseVoice() {
        final String[] items = {Welcome.OFF_TEXT, Welcome.CHIME_TEXT, Welcome.TTS_TEXT, Welcome.CUSTOM_TEXT};
        final int[] modes = {Welcome.OFF, Welcome.CHIME, Welcome.TTS, Welcome.CUSTOM};
        new AlertDialog.Builder(this).setTitle("Welcome sound")
                .setItems(items, (d, which) -> {
                    Prefs.setInt(this, Prefs.VOICE, modes[which]);
                    render();
                }).setNegativeButton("Close", null).show();
    }

    private boolean hasLoc() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private String shortGeo(String key) {
        String s = Prefs.str(this, key, "");
        return s.isEmpty() ? "Not set" : (s.length() > 22 ? s.substring(0, 22) + "…" : s);
    }

    private String niceShape() {
        String s = Prefs.str(this, Prefs.CAR_SHAPE, "hatch");
        if ("hatch".equals(s)) return "Hatchback";
        for (String n : CarArt.SHAPES) if (shapeKey(n).equals(s)) return n;
        return "Hatchback";
    }

    static String shapeKey(String display) { return display.toLowerCase().replace(" ", "").replace("photo", ""); }

    private String autoLabel() {
        String a = Prefs.str(this, Prefs.AUTO_APP, "");
        return "off".equals(a) ? "Off" : "openheadunit".equals(a) ? "Open Headunit" : a.startsWith("other:") ? "Selected app" : "Auto-detect";
    }

    private static String onOff(boolean v) { return v ? "On" : "Off"; }
}
