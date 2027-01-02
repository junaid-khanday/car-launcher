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

        String title = "Assign " + (isButton
                ? (slot >= 0 && slot < Shortcuts.BUTTON_COUNT ? Shortcuts.BUTTON_NAMES[slot] : "button")
                : (slot >= 0 && slot < Apps.SLOT_COUNT ? Apps.SLOT_NAMES[slot] : "tile"));
        LinearLayout outer = pal.screen(this, title);
        LinearLayout card = pal.newCard(this);
        outer.addView(card);

        final List<String> labels = new ArrayList<>();
        final List<String> subs = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        if (isButton) {
            String[][] presets = {
                    {"auto:maps", "Maps", "Shortcut"},
                    {"auto:home", "Home address", "Shortcut"},
                    {"auto:work", "Work address", "Shortcut"},
                    {"auto:aa", "Android Auto", "Shortcut"}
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
            LinearLayout row = pal.row(this, labels.get(i), subs.get(i), "", v -> {
                setResult(RESULT_OK, new Intent().putExtra("id", chosen));
                finish();
            });

            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            int appIndex = i - (labels.size() - apps.size());
            android.widget.ImageView icon = new android.widget.ImageView(this);
            if (appIndex >= 0) icon.setImageDrawable(apps.get(appIndex).icon(getPackageManager()));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams((int) dp(36), (int) dp(36));
            ilp.leftMargin = (int) dp(16);
            line.addView(icon, ilp);
            if (appIndex < 0) icon.setVisibility(View.GONE);
            line.addView(row, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pal.addRow(card, line);
        }

    }
}
