package com.carlauncher;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Debug;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Diagnostics & health check styled identically to the launcher. */
public final class DiagnosticsActivity extends Activity {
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

        card.addView(pal.header(this, "Diagnostics", v -> finish()));

        long pss = Debug.getPss() / 1024;
        boolean loc = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        String plug = Prefs.str(this, Prefs.OBD_PLUG, "");
        String mcu = Prefs.str(this, Prefs.MCU_ACTION, "");

        row("Memory used", pss + " MB", null);
        row("Setup completed", yesNo(Prefs.bool(this, Prefs.SETUP_DONE, false)),
                () -> startActivity(new Intent(this, SetupActivity.class)));
        row("GPS location", yesNo(loc), null);
        row("Song names access", yesNo(MediaHub.hasPermission(this)), null);
        row("Weather / internet", Prefs.internetAvailable(this) ? yesNo(Prefs.weatherEnabled(this)) : "Offline build", null);
        row("Welcome sound", Welcome.label(Welcome.choice(this)), () -> Welcome.preview(this));
        row("Background trip service", yesNo(Prefs.bool(this, Prefs.DRIVE_SERVICE, false)), null);
        row("Open at start", yesNo(Prefs.bool(this, Prefs.OPEN_AT_START, false)), null);
        row("Floating Back chip", yesNo(FloatingBackService.enabled(this)), null);
        row("OBD-II plug", plug.isEmpty() ? "Not set" : ObdClient.status(),
                () -> startActivity(new Intent(this, EngineActivity.class)));
        row("MCU broadcast", mcu.isEmpty() ? "Not set" : mcu, null);
        row("Recommended apps", "Open", () -> startActivity(new Intent(this, AppStoreActivity.class)));

        String crash = Prefs.str(this, Prefs.CRASH, "");
        if (!crash.isEmpty()) {
            card.addView(pal.dividerLine(this));
            TextView ct = new TextView(this);
            ct.setText("Last crash:\n" + crash);
            ct.setTextSize(12);
            ct.setTextColor(pal.warn);
            ct.setPadding((int) dp(22), (int) dp(12), (int) dp(22), (int) dp(12));
            card.addView(ct);
            row("Clear crash report", "Clear", () -> {
                Prefs.setStr(this, Prefs.CRASH, "");
                Prefs.setLng(this, Prefs.CRASH_AT, 0);
                Toast.makeText(this, "Cleared", Toast.LENGTH_SHORT).show();
                render();
            });
        } else {
            row("Crash reports", "None", null);
        }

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

    private void row(String label, String val, Runnable tap) {
        card.addView(pal.dividerLine(this));
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding((int) dp(22), (int) dp(14), (int) dp(22), (int) dp(14));
        if (tap != null) line.setOnClickListener(v -> tap.run());

        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(16);
        k.setTextColor(pal.fg);
        k.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        line.addView(k, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(val);
        v.setTextSize(14);
        v.setTextColor("None".equals(val) || "Not set".equals(val) ? pal.sub : pal.accent);
        v.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        line.addView(v);
        card.addView(line);
    }

    private static String yesNo(boolean b) { return b ? "OK" : "Off"; }
}
