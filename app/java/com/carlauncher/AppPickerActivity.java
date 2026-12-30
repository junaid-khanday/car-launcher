package com.carlauncher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** App & shortcut picker styled identically to the launcher. */
public final class AppPickerActivity extends Activity {
    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final ThemePalette pal = ThemePalette.of(this);
        final int slot = getIntent().getIntExtra("slot", -1);
        final boolean isButton = getIntent().getBooleanExtra("button", false);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(pal.bg);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) dp(12);
        outer.setPadding(pad, pad, pad, pad);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pal.cardBg(this, 14));
        card.setClipToOutline(true);

        String title = "Assign " + (isButton
                ? (slot >= 0 && slot < Shortcuts.BUTTON_COUNT ? Shortcuts.BUTTON_NAMES[slot] : "button")
                : (slot >= 0 && slot < Apps.SLOT_COUNT ? Apps.SLOT_NAMES[slot] : "tile"));
        card.addView(pal.header(this, title, v -> finish()));

        final List<String> labels = new ArrayList<>();
        final List<String> subs = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        if (isButton) {
            String[][] presets = {
                    {"auto:maps", "Maps", "Shortcut"},
                    {"auto:home", "Home address", "Shortcut"},
                    {"auto:work", "Work address", "Shortcut"},
                    {"auto:aa", "Android Auto", "Shortcut"},
                    {"auto:fuel", "Fuel Log", "Shortcut"}
            };
            for (String[] p : presets) { labels.add(p[1]); subs.add(p[2]); ids.add(p[0]); }
        }
        labels.add("Automatic"); subs.add("Detect default app"); ids.add("");
        final List<Apps.AppItem> apps = Apps.launchableApps(this);
        for (Apps.AppItem a : apps) {
            labels.add(a.label);
            subs.add(a.pkg);
            ids.add(a.id());
        }

        for (int i = 0; i < labels.size(); i++) {
            final String chosen = ids.get(i);
            card.addView(pal.dividerLine(this));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding((int) dp(22), (int) dp(13), (int) dp(22), (int) dp(13));
            row.setOnClickListener(v -> {
                setResult(RESULT_OK, new Intent().putExtra("id", chosen));
                finish();
            });

            TextView t = new TextView(this);
            t.setText(labels.get(i));
            t.setTextSize(16);
            t.setTextColor(pal.fg);
            t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            row.addView(t);

            TextView s = new TextView(this);
            s.setText(subs.get(i));
            s.setTextSize(12);
            s.setTextColor(pal.sub);
            row.addView(s);
            card.addView(row);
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
}
