package com.carlauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** Dashboard-style ODO editor: tap a value to edit it individually (real car values). */
public final class OdoEditorActivity extends Activity {
    private ThemePalette pal;
    private LinearLayout card;
    private TripTracker trip;

    private float dp(float v) { return ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        trip = TripTracker.shared(this);
        applyIntent(getIntent());
        buildUi();
    }

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        applyIntent(intent);
        buildUi();
    }

    /** Debug/simulation helper: adb can set individual values. */
    private void applyIntent(android.content.Intent i) {
        if (i == null) return;
        if (i.hasExtra("set_odo_km")) trip.setOdoKm(i.getFloatExtra("set_odo_km", trip.odoKm()));
        if (i.hasExtra("set_trip_a_km")) trip.setTripAKm(i.getFloatExtra("set_trip_a_km", trip.tripAKm()));
        if (i.hasExtra("set_trip_b_km")) trip.setTripBKm(i.getFloatExtra("set_trip_b_km", trip.tripBKm()));
        if (i.hasExtra("reset_trip_a")) trip.resetTripA();
        if (i.hasExtra("reset_trip_b")) trip.resetTripB();
        setF(i, "set_fuel_l", Prefs.CAR_FUEL_L);
        setF(i, "set_tank_l", Prefs.CAR_TANK_L);
        setF(i, "set_mileage", Prefs.CAR_MILEAGE);
        setF(i, "set_avg", Prefs.CAR_AVG_MANUAL);
        setF(i, "set_next_refuel_km", Prefs.CAR_NEXT_REFUEL_KM);
        if (i.hasExtra("set_name")) {
            String n = i.getStringExtra("set_name");
            if (n != null && !n.trim().isEmpty()) {
                Prefs.setStr(this, Prefs.CAR_NAME, n.trim());
                Prefs.setStr(this, Prefs.CAR_MODEL, "custom");
            }
        }
        if (i.hasExtra("set_model")) {
            String m = i.getStringExtra("set_model");
            if (m != null) CarPresets.apply(this, CarPresets.get(m));
        }
        if (i.hasExtra("add_drive_km")) {
            float km = i.getFloatExtra("add_drive_km", 0f);
            float mins = i.getFloatExtra("drive_minutes", km > 0 ? (km / 40f) * 60f : 0f);
            float speed = i.getFloatExtra("drive_speed_kmh", mins > 0 ? (km / (mins / 60f)) : 0f);
            trip.addDrive(km, mins, speed);
        }
    }
    private void setF(android.content.Intent i, String extra, String key) {
        if (i.hasExtra(extra)) Prefs.setFlt(this, key, i.getFloatExtra(extra, 0f));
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

        CarPresets.Preset preset = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        card.addView(pal.header(this, "Car dashboard", v -> finish()));
        card.addView(pal.dividerLine(this));

        TextView sub = new TextView(this);
        sub.setText(CarPresets.displayName(this) + "  •  tap any value to change it");
        sub.setTextSize(14);
        sub.setTextColor(pal.sub);
        sub.setPadding((int) dp(22), (int) dp(12), (int) dp(22), (int) dp(12));
        card.addView(sub);
        card.addView(pal.dividerLine(this));

        addSection("Car");
        addValueRow("Car name", CarPresets.displayName(this), "Set your car name/model", () -> editName());
        addValueRow("Preset", preset.name, "Change preset from Your car picker", null);

        addSection("Odometer / Trip");
        addValueRow("Odometer (total km)", fmtKm(trip.odoKm()), "Set exact ODO from your car", () -> editOdo());
        addValueRow("Trip A", fmtKm(trip.tripAKm()), "Set / reset Trip A", () -> editTripA());
        addValueRow("Trip B", fmtKm(trip.tripBKm()), "Set / reset Trip B", () -> editTripB());

        addSection("Fuel / Range");
        float tank = Prefs.flt(this, Prefs.CAR_TANK_L, preset.tankL);
        float fuel = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
        float mileage = Prefs.flt(this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
        float range = (mileage > 0 && fuel > 0) ? mileage * fuel : 0f;
        addValueRow("Fuel left", fuel > 0 ? String.format(Locale.US, "%.1f L", fuel) : "Not set", "Current fuel in tank (max tank capacity)", () -> editFuelLeft());
        addValueRow("Tank capacity", tank > 0 ? String.format(Locale.US, "%.1f L", tank) : "Not set", "Car tank capacity", () -> editTankCapacity());
        addValueRow("Mileage (avg)", mileage > 0 ? String.format(Locale.US, "%.1f km/l", mileage) : "Not set", "From your car / manual", () -> editPrefFloat("Mileage (km/l)", Prefs.CAR_MILEAGE, preset.mileageKmpl));
        addValueRow("Range (calculated)", range > 0 ? String.format(Locale.US, "%.0f km", range) : "--", "Calculated: mileage × fuel left", null);

        addSection("Averages / Refuel");
        float avg = Prefs.flt(this, Prefs.CAR_AVG_MANUAL, 0f);
        float rangeNow = (mileage > 0 && fuel > 0) ? (mileage * fuel) : 0f;
        addValueRow("Average speed", avg > 0 ? String.format(Locale.US, "%.1f km/h", avg) : "Auto (GPS)", "0 = auto from GPS", () -> editPrefFloat("Average speed (km/h, 0=auto)", Prefs.CAR_AVG_MANUAL, 0f));
        addValueRow("Next refuel (range)", rangeNow > 0 ? (String.format(Locale.US, "%.0f km", rangeNow) + String.format(Locale.US, "  (%.1f L left)", fuel)) : "--", "Total petrol range = mileage × fuel left", null);
        addValueRow("Add fuel (liters)", "+ Add", "Fill/refuel: adds liters to fuel left and updates range", () -> addFuel());

        outer.addView(card);
        sv.addView(outer);
        setContentView(sv);
    }

    private void addSection(String title) {
        TextView tv = new TextView(this);
        tv.setText(title.toUpperCase(Locale.US));
        tv.setTextSize(12);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(pal.accent);
        tv.setPadding((int) dp(22), (int) dp(14), (int) dp(22), (int) dp(6));
        card.addView(tv);
    }

    private void addValueRow(String label, String value, String hint, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding((int) dp(22), (int) dp(12), (int) dp(22), (int) dp(12));
        if (onClick != null) {
            row.setClickable(true);
            row.setOnClickListener(v -> onClick.run());
            row.setBackground(makePressBg());
        }

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(left, lp);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(16);
        l.setTextColor(pal.fg);
        left.addView(l);

        TextView h = new TextView(this);
        h.setText(hint + (onClick != null ? "  (tap to edit)" : ""));
        h.setTextSize(12);
        h.setTextColor(pal.sub);
        left.addView(h);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(18);
        v.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        v.setTextColor(onClick != null ? pal.accent : pal.fg);
        v.setGravity(Gravity.END);
        row.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(row);
        card.addView(pal.dividerLine(this));
    }

    private android.graphics.drawable.StateListDrawable makePressBg() {
        android.graphics.drawable.GradientDrawable p = new android.graphics.drawable.GradientDrawable();
        p.setColor(pal.press);
        android.graphics.drawable.GradientDrawable n = new android.graphics.drawable.GradientDrawable();
        n.setColor(0x00000000);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, p);
        s.addState(new int[]{}, n);
        return s;
    }

    private void editName() {
        final EditText et = new EditText(this);
        et.setText(Prefs.str(this, Prefs.CAR_NAME, CarPresets.displayName(this)));
        et.setSelection(et.getText().length());
        et.setTextSize(18);
        new AlertDialog.Builder(this).setTitle("Car name").setView(pad(et))
                .setPositiveButton("Save", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (!name.isEmpty()) {
                        Prefs.setStr(OdoEditorActivity.this, Prefs.CAR_NAME, name);
                        Prefs.setStr(OdoEditorActivity.this, Prefs.CAR_MODEL, "custom");
                    }
                    rebuild();
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void editNextRefuelLiters() {
        CarPresets.Preset preset = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        float mileage = Prefs.flt(this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
        float next = Prefs.flt(this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
        float curL = (next > trip.odoKm() && mileage > 0f) ? ((next - trip.odoKm()) / mileage) : 0f;
        final EditText et = numField(curL > 0 ? String.format(Locale.US, "%.1f", curL) : "");
        et.setHint("Liters to refuel next (e.g. 10)");
        new AlertDialog.Builder(this).setTitle("Next refuel (liters)").setView(pad(et))
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        float liters = Float.parseFloat(et.getText().toString().trim());
                        if (liters <= 0f) {
                            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
                        } else if (mileage > 0f) {
                            float tank = Prefs.flt(OdoEditorActivity.this, Prefs.CAR_TANK_L, preset.tankL);
                            float fuel = liters;
                            if (tank > 0f) fuel = Math.min(tank, fuel);
                            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_FUEL_L, Math.max(0f, fuel));
                            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (fuel * mileage));
                        }
                        rebuild();
                    } catch (Exception ignored) {}
                })
                .setNeutralButton("Clear", (d, w) -> { Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, 0f); rebuild(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void editFuelLeft() {
        float cur = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
        final float cap = Prefs.tankCapacity(this);
        editFloat("Fuel left (L)", cur, FuelInput.decimal(cap > 0f ? cap : -1f, true, false), v -> {
            if (cap > 0f && v > cap) {
                v = cap;
                Toast.makeText(this, String.format(Locale.US,
                        "Fuel left cannot exceed tank capacity (%.1f L)", cap), Toast.LENGTH_LONG).show();
            }
            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_FUEL_L, Math.max(0f, v));
            rebuild();
        });
    }

    private void editTankCapacity() {
        float cur = Prefs.flt(this, Prefs.CAR_TANK_L, 0f);
        editFloat("Tank capacity (L)", cur, FuelInput.decimal(-1f, false, false), v -> {
            if (v <= 0f) return;
            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_TANK_L, v);
            float fuel = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
            if (fuel > v) {
                Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_FUEL_L, v);
                Toast.makeText(this, String.format(Locale.US,
                        "Fuel left reduced to tank capacity (%.1f L)", v), Toast.LENGTH_LONG).show();
            }
            rebuild();
        });
    }

    private void addFuel() {
        final EditText et = numField("");
        et.setHint("Liters to add (e.g. 10)");
        et.setFilters(new android.text.InputFilter[]{
                FuelInput.decimal(Math.max(0f, Prefs.tankCapacity(this) - Prefs.flt(this, Prefs.CAR_FUEL_L, 0f)),
                        false, true)
        });
        new AlertDialog.Builder(this).setTitle("Add fuel (L)").setView(pad(et))
                .setPositiveButton("Add", (d, w) -> {
                    try {
                        float add = Float.parseFloat(et.getText().toString().trim());
                        if (add <= 0f) return;
                        CarPresets.Preset preset = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
                        float tank = Prefs.flt(this, Prefs.CAR_TANK_L, preset.tankL);
                        float cur = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
                        float nf = cur + add;
                        if (tank > 0f && nf > tank) {
                            Toast.makeText(this, String.format(Locale.US,
                                    "Cannot add %.1f L — exceeds tank capacity (%.0f L). Fuel unchanged.",
                                    add, tank), Toast.LENGTH_LONG).show();
                            return;
                        }
                        Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_FUEL_L, Math.max(0f, nf));
                        // if next refuel target was set/ reached, push it forward based on new range
                        float mileage = Prefs.flt(OdoEditorActivity.this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
                        float next = Prefs.flt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
                        if (next > 0f && next <= trip.odoKm() && mileage > 0f) {
                            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (nf * mileage));
                        }
                        rebuild();
                    } catch (Exception ignored) {}
                })
                .setNeutralButton("Fill full tank", (d, w) -> {
                    CarPresets.Preset preset = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
                    float tank = Prefs.flt(this, Prefs.CAR_TANK_L, preset.tankL);
                    if (tank > 0f) {
                        Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_FUEL_L, tank);
                        float mileage = Prefs.flt(OdoEditorActivity.this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
                        float next = Prefs.flt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, 0f);
                        if (next > 0f && next <= trip.odoKm() && mileage > 0f) {
                            Prefs.setFlt(OdoEditorActivity.this, Prefs.CAR_NEXT_REFUEL_KM, trip.odoKm() + (tank * mileage));
                        }
                        rebuild();
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void editOdo() {
        editFloat("Odometer (km)", trip.odoKm(), v -> { trip.setOdoKm(v); rebuild(); });
    }
    private void editTripA() {
        final EditText et = numField(String.format(Locale.US, "%.1f", trip.tripAKm()));
        new AlertDialog.Builder(this).setTitle("Trip A (km)").setView(pad(et))
                .setPositiveButton("Save", (d, w) -> { try { trip.setTripAKm(Float.parseFloat(et.getText().toString().trim())); } catch (Exception ignored) {} rebuild(); })
                .setNeutralButton("Reset", (d, w) -> { trip.resetTripA(); rebuild(); })
                .setNegativeButton("Cancel", null).show();
    }
    private void editTripB() {
        final EditText et = numField(String.format(Locale.US, "%.1f", trip.tripBKm()));
        new AlertDialog.Builder(this).setTitle("Trip B (km)").setView(pad(et))
                .setPositiveButton("Save", (d, w) -> { try { trip.setTripBKm(Float.parseFloat(et.getText().toString().trim())); } catch (Exception ignored) {} rebuild(); })
                .setNeutralButton("Reset", (d, w) -> { trip.resetTripB(); rebuild(); })
                .setNegativeButton("Cancel", null).show();
    }
    private void editPrefFloat(String title, final String key, float def) {
        float cur = Prefs.flt(this, key, def);
        editFloat(title, cur, v -> { Prefs.setFlt(OdoEditorActivity.this, key, Math.max(0f, v)); rebuild(); });
    }

    private interface FloatCb { void onVal(float v); }
    private void editFloat(String title, float current, final FloatCb cb) {
        editFloat(title, current, null, cb);
    }
    private void editFloat(String title, float current, android.text.InputFilter filter, final FloatCb cb) {
        final EditText et = numField(current > 0 ? String.format(Locale.US, "%.1f", current) : "");
        if (filter != null) et.setFilters(new android.text.InputFilter[]{filter});
        new AlertDialog.Builder(this).setTitle(title).setView(pad(et))
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        String s = et.getText().toString().trim();
                        if (!s.isEmpty()) cb.onVal(Float.parseFloat(s));
                    } catch (Exception ignored) {}
                })
                .setNegativeButton("Cancel", null).show();
    }

    private EditText numField(String value) {
        EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(value);
        et.setSelection(et.getText().length());
        et.setTextSize(18);
        return et;
    }

    private View pad(EditText et) {
        FrameLayout f = new FrameLayout(this);
        int p = (int) dp(16);
        f.setPadding(p, p / 2, p, 0);
        f.addView(et);
        return f;
    }

    private void rebuild() { buildUi(); }

    private static String fmtKm(float km) { return String.format(Locale.US, "%.1f km", km); }
}