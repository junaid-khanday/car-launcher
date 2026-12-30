package com.carlauncher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Optional companion apps list styled identically to the launcher. */
public final class AppStoreActivity extends Activity {
    private ThemePalette pal;
    private LinearLayout card;

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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

        card.addView(pal.header(this, "Recommended apps", v -> finish()));
        item("Open Headunit", "Wireless Android Auto receiver for Android head units", "com.andrerinas.headunitrevived");
        item("Fuel Log", "Optional mileage, fuel cost and service tracker", "fuellog.mileage");
        item("Google Maps", "Navigation app for Map, Work and Home shortcuts", "com.google.android.apps.maps");
        item("VLC", "Local video and music playback for offline media", "org.videolan.vlc");
        item("NewPipe", "Lightweight online video player while parked", "org.schabi.newpipe");
        item("LocalSend", "Transfer files from your phone over Wi-Fi", "org.localsend.localsend_app");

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

    private void item(String name, String desc, final String pkg) {
        card.addView(pal.dividerLine(this));
        boolean installed = getPackageManager().getLaunchIntentForPackage(pkg) != null;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding((int) dp(22), (int) dp(15), (int) dp(22), (int) dp(15));
        row.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg))); }
            catch (Exception e) {
                try { startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + pkg))); }
                catch (Exception ignored) {}
            }
        });

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(17);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        left.addView(t);

        TextView s = new TextView(this);
        s.setText(desc);
        s.setTextSize(12.5f);
        s.setTextColor(pal.sub);
        s.setPadding(0, (int) dp(2), 0, 0);
        left.addView(s);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView act = new TextView(this);
        act.setText(installed ? "Installed" : "Get");
        act.setTextSize(15);
        act.setTextColor(installed ? pal.sub : pal.accent);
        act.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        row.addView(act);
        card.addView(row);
    }
}
