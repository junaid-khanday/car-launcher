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

    private LinearLayout content;

    private void buildUi() {
        pal = ThemePalette.of(this);
        LinearLayout outer = pal.screen(this, "Car dashboard");
        content = outer;
        CarPresets.Preset preset = CarPresets.get(Prefs.str(this, Prefs.CAR_MODEL, "swift"));
        addSection("Car");
        addValueRow("Car name", CarPresets.displayName(this), "Set your car name/model", () -> editName());
        addValueRow("Preset", preset.name, "Change preset in Settings", null);

        addValueRow("Customise car", "Open", "Body type, colour, roof and number plate",
                () -> startActivity(new android.content.Intent(this, CarLookActivity.class)));

        addSection("Odometer / Trip");
        addValueRow("Odometer (total km)", fmtKm(trip.odoKm()), "Set exact ODO from your car", () -> CarEdit.odometer(this, this::rebuild));
        addValueRow("Trip A", fmtKm(trip.tripAKm()), "Set / reset Trip A", () -> CarEdit.trip(this, false, this::rebuild));
        addValueRow("Trip B", fmtKm(trip.tripBKm()), "Set / reset Trip B", () -> CarEdit.trip(this, true, this::rebuild));

        addSection("Fuel / Range");
        float tank = Prefs.flt(this, Prefs.CAR_TANK_L, preset.tankL);
        float fuel = Prefs.flt(this, Prefs.CAR_FUEL_L, 0f);
        float mileage = Prefs.flt(this, Prefs.CAR_MILEAGE, preset.mileageKmpl);
        float range = (mileage > 0 && fuel > 0) ? mileage * fuel : 0f;
        addValueRow("Fuel left", fuel > 0 ? String.format(Locale.US, "%.1f L", fuel) : "Not set", "Current fuel in tank (max tank capacity)", () -> CarEdit.fuelLeft(this, this::rebuild));
        addValueRow("Tank capacity", tank > 0 ? String.format(Locale.US, "%.1f L", tank) : "Not set", "Car tank capacity", () -> CarEdit.tankCapacity(this, this::rebuild));
        addValueRow("Mileage (avg)", mileage > 0 ? String.format(Locale.US, "%.1f km/l", mileage) : "Not set", "From your car / manual", () -> CarEdit.mileage(this, this::rebuild));
        addValueRow("Range (calculated)", range > 0 ? String.format(Locale.US, "%.0f km", range) : "--", "Calculated: mileage × fuel left", null);

        addSection("Averages / Refuel");
        float avg = Prefs.flt(this, Prefs.CAR_AVG_MANUAL, 0f);
        float rangeNow = (mileage > 0 && fuel > 0) ? (mileage * fuel) : 0f;
        addValueRow("Average speed", avg > 0 ? String.format(Locale.US, "%.1f km/h", avg) : "Auto (GPS)", "0 = auto from GPS", () -> CarEdit.averageSpeed(this, this::rebuild));
        addValueRow("Next refuel (range)", rangeNow > 0 ? (String.format(Locale.US, "%.0f km", rangeNow) + String.format(Locale.US, "  (%.1f L left)", fuel)) : "--", "Total petrol range = mileage × fuel left", null);
        addValueRow("Refuel", "Add fuel", "Adds litres to fuel left and updates range", () -> CarEdit.refuel(this, this::rebuild));

    }

    private void addSection(String title) {
        content.addView(pal.groupLabel(this, title));
        card = pal.newCard(this);
        content.addView(card);
    }

    private void addValueRow(String label, String value, String hint, final Runnable onClick) {
        pal.addRow(card, pal.row(this, label, hint, value, onClick == null ? null : v -> onClick.run()));
    }

    private void editName() {
        final EditText et = new EditText(this);
        et.setText(Prefs.str(this, Prefs.CAR_NAME, CarPresets.displayName(this)));
        et.setSelection(et.getText().length());
        et.setTextSize(18);
        new TeslaDialog(this).setTitle("Car name").setView(pad(et))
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