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
        LinearLayout outer = pal.screen(this, "Diagnostics");
        card = pal.newCard(this);
        outer.addView(card);

        long pss = Debug.getPss() / 1024;
        boolean loc = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        String plug = Prefs.str(this, Prefs.OBD_PLUG, "");
        String mcu = Prefs.str(this, Prefs.MCU_ACTION, "");

        row("Memory used", pss + " MB", null);
        row("Setup completed", Prefs.bool(this, Prefs.SETUP_DONE, false) ? "Done" : "Not done",
                () -> startActivity(new Intent(this, SetupActivity.class)));
        row("GPS location", yesNo(loc), null);
        row("Song names access", yesNo(MediaHub.hasPermission(this)), null);
        row("Weather / internet", Prefs.internetAvailable(this) ? yesNo(Prefs.weatherEnabled(this)) : "Offline build", null);
        row("Welcome sound", Welcome.label(Welcome.choice(this)), () -> Welcome.preview(this));
        row("Background trip service", yesNo(Prefs.bool(this, Prefs.DRIVE_SERVICE, true)), null);
        row("Open at start", yesNo(Prefs.bool(this, Prefs.OPEN_AT_START, true)), null);
        row("Floating Back chip", yesNo(FloatingBackService.enabled(this)), null);
        row("OBD-II plug", plug.isEmpty() ? "Not set" : ObdClient.status(),
                () -> startActivity(new Intent(this, EngineActivity.class)));
        row("MCU broadcast", mcu.isEmpty() ? "Not set" : mcu, null);

        String crash = Prefs.str(this, Prefs.CRASH, "");
        if (!crash.isEmpty()) {
            card.addView(pal.dividerLine(this));
            TextView ct = new TextView(this);
            ct.setText("Last crash:\n" + crash);
            ct.setTextSize(12);
            ct.setTextColor(pal.warn);
            ct.setPadding((int) dp(16), (int) dp(12), (int) dp(16), (int) dp(12));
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

    }

    private void row(String label, String val, Runnable tap) {
        pal.addRow(card, pal.row(this, label, null, val, tap == null ? null : v -> tap.run()));
    }

    private static String yesNo(boolean b) { return b ? "OK" : "Off"; }
}
