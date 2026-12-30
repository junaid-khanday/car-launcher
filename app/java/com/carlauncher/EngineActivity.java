package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import java.util.Locale;

/** Read-only OBD-II engine data screen styled identically to the launcher (matching 7-engine-data.png). */
public final class EngineActivity extends Activity {
    private ThemePalette pal;
    private LinearLayout card;
    private TextView statusTv, warnTv;
    private TextView[] metricVals = new TextView[6];
    private LinearLayout faultsWrap;
    private TextView plugValTv, sizeValTv;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refreshLive(); }
    };

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    private void buildUi() {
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

        // Header: "Engine data | ×"
        card.addView(pal.header(this, "Engine data", v -> finish()));
        card.addView(pal.dividerLine(this));

        // Status subtitle row
        statusTv = new TextView(this);
        statusTv.setTextSize(15);
        statusTv.setTextColor(pal.sub);
        statusTv.setPadding((int) dp(22), (int) dp(14), (int) dp(22), (int) dp(10));
        card.addView(statusTv);

        warnTv = new TextView(this);
        warnTv.setTextSize(13);
        warnTv.setTextColor(pal.warn);
        warnTv.setPadding((int) dp(22), 0, (int) dp(22), (int) dp(10));
        warnTv.setVisibility(View.GONE);
        card.addView(warnTv);
        card.addView(pal.dividerLine(this));

        // 3x2 live metrics grid
        String[] labels = {"Engine temperature", "Battery", "Engine speed", "Engine load", "Fuel use", "Speed"};
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                int idx = r * 3 + col;
                if (col > 0) {
                    View vsep = new View(this);
                    vsep.setBackgroundColor(pal.divider);
                    row.addView(vsep, new LinearLayout.LayoutParams(
                            Math.max(1, (int) dp(1)), ViewGroup.LayoutParams.MATCH_PARENT));
                }
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding((int) dp(10), (int) dp(20), (int) dp(10), (int) dp(20));

                TextView val = new TextView(this);
                val.setText("--");
                val.setTextSize(30);
                val.setTextColor(pal.fg);
                val.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
                val.setGravity(Gravity.CENTER);
                metricVals[idx] = val;
                cell.addView(val);

                TextView lbl = new TextView(this);
                lbl.setText(labels[idx]);
                lbl.setTextSize(13);
                lbl.setTextColor(pal.sub);
                lbl.setGravity(Gravity.CENTER);
                lbl.setPadding(0, (int) dp(4), 0, 0);
                cell.addView(lbl);

                row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            card.addView(row);
            card.addView(pal.dividerLine(this));
        }

        // Fault codes row + dynamic list
        faultsWrap = new LinearLayout(this);
        faultsWrap.setOrientation(LinearLayout.VERTICAL);
        card.addView(faultsWrap);

        // OBD-II plug chooser row
        card.addView(pal.dividerLine(this));
        LinearLayout plugRow = actionRow("OBD-II plug", "Wi-Fi or classic Bluetooth ELM327", "", v -> choosePlug());
        plugValTv = (TextView) plugRow.getChildAt(1);
        card.addView(plugRow);

        // Engine size row
        card.addView(pal.dividerLine(this));
        LinearLayout sizeRow = actionRow("Engine size", "To estimate fuel use on petrol engines", "", v -> chooseEngineSize());
        sizeValTv = (TextView) sizeRow.getChildAt(1);
        card.addView(sizeRow);

        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(outer);
        setContentView(sv);

        applyWindowMode();
        refreshLive();
    }

    private LinearLayout actionRow(String title, String subtitle, String action, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding((int) dp(22), (int) dp(16), (int) dp(22), (int) dp(16));
        row.setOnClickListener(click);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(18);
        t.setTextColor(pal.fg);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        left.addView(t);

        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextSize(13);
        s.setTextColor(pal.sub);
        s.setPadding(0, (int) dp(2), 0, 0);
        left.addView(s);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView act = new TextView(this);
        act.setText(action);
        act.setTextSize(16);
        act.setTextColor(pal.accent);
        act.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        row.addView(act);
        return row;
    }

    private void refreshLive() {
        ObdClient.Snapshot s = ObdClient.snapshot();
        String plug = Prefs.str(this, Prefs.OBD_PLUG, "");
        String st = ObdClient.status();
        statusTv.setText(plug.isEmpty() ? "No OBD-II plug chosen" : st);
        if (s.error != null && !s.error.isEmpty()) {
            warnTv.setText(s.error);
            warnTv.setVisibility(View.VISIBLE);
        } else {
            warnTv.setVisibility(View.GONE);
        }

        metricVals[0].setText(Float.isNaN(s.coolant) ? "--°" : Math.round(s.coolant) + "°");
        metricVals[1].setText(Float.isNaN(s.volts) ? "-- V" : String.format(Locale.US, "%.1f V", s.volts));
        metricVals[2].setText(Float.isNaN(s.rpm) ? "-- rpm" : Math.round(s.rpm) + " rpm");
        metricVals[3].setText(Float.isNaN(s.load) ? "--%" : Math.round(s.load) + "%");
        metricVals[4].setText(Float.isNaN(s.fuelLph) ? "-- L/h" : String.format(Locale.US, "%.1f L/h", s.fuelLph));
        metricVals[5].setText(Float.isNaN(s.speed) ? "-- km/h" : Math.round(s.speed) + " km/h");

        plugValTv.setText(plug.isEmpty() ? "Choose" : Prefs.str(this, Prefs.OBD_NAME, plug));
        float cc = Prefs.flt(this, Prefs.OBD_CC, 0);
        sizeValTv.setText(cc <= 0 ? "Not set" : String.format(Locale.US, "%.1f litres", cc));

        faultsWrap.removeAllViews();
        String faultSub = s.codes.isEmpty() ? "The car reports no faults" : s.codes.size() + " stored code(s) — tap to inspect";
        faultsWrap.addView(actionRow("Fault codes", faultSub, "Check", v -> refreshLive()));
        for (final String code : s.codes) {
            faultsWrap.addView(pal.dividerLine(this));
            Faults.Info info = Faults.explain(code);
            faultsWrap.addView(actionRow(code, info == null ? "Unknown code" : info.name, "Info", v -> {
                Faults.Info f = Faults.explain(code);
                if (f == null) return;
                new AlertDialog.Builder(EngineActivity.this).setTitle(code + ": " + f.name)
                        .setMessage("Likely cause: " + f.cause + "\n\n" + f.advice)
                        .setPositiveButton("Close", null).show();
            }));
        }
    }

    private void choosePlug() {
        final List<String> devices = ObdClient.pairedBluetoothPlugs();
        final List<String> items = new ArrayList<>();
        final List<String> values = new ArrayList<>();
        items.add("None (off)"); values.add("");
        items.add("Wi-Fi ELM327 (192.168.0.10:35000)"); values.add("wifi:192.168.0.10:35000");
        for (String d : devices) {
            String[] parts = d.split("\\|");
            items.add("Bluetooth: " + parts[0]); values.add("bt:" + parts[1]);
        }
        new AlertDialog.Builder(this).setTitle("Choose OBD-II plug")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    String v = values.get(which);
                    Prefs.setStr(this, Prefs.OBD_PLUG, v);
                    Prefs.setStr(this, Prefs.OBD_NAME, items.get(which));
                    if (!v.isEmpty()) ObdClient.start(this); else ObdClient.stop();
                    refreshLive();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseEngineSize() {
        final String[] choices = {"Off", "1.0 litres", "1.2 litres", "1.4 litres", "1.6 litres", "1.8 litres", "2.0 litres", "2.4 litres", "3.0 litres"};
        new AlertDialog.Builder(this).setTitle("Engine size")
                .setItems(choices, (d, which) -> {
                    float cc = which == 0 ? 0 : Float.parseFloat(choices[which].replace(" litres", ""));
                    Prefs.setFlt(this, Prefs.OBD_CC, cc);
                    refreshLive();
                }).setNegativeButton("Close", null).show();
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

    @Override protected void onResume() {
        super.onResume();
        applyWindowMode();
        registerReceiver(receiver, new IntentFilter("com.carlauncher.OBD_UPDATE"));
        ObdClient.start(this);
        refreshLive();
    }

    @Override protected void onPause() {
        try { unregisterReceiver(receiver); } catch (Exception ignored) {}
        super.onPause();
    }
}
