package com.carlauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * The one place car values are edited. Home, Settings and Car dashboard all open these,
 * so each value has the same pop-up and the same rules everywhere.
 */
final class CarEdit {
    private CarEdit() {}

    interface Save { void save(float v); }
    interface Preview { String text(float v); }

    static void refuel(Context c, Runnable done) {
        final float tank = tank(c);
        final float cur = Math.min(tank, Math.max(0f, Prefs.flt(c, Prefs.CAR_FUEL_L, 0f)));
        final float room = Math.max(0f, tank - cur);
        boolean full = room < 0.05f;
        String sub = full ? f("Tank is full (%.0f L). Nothing can be added.", tank)
                : f("%.1f of %.0f L in the tank. You can add up to %.1f L.", cur, tank, room);
        number(c, "Refuel", sub, 0f, "Litres to add", "L", "Refuel",
                FuelInput.decimal(room, false, true), false,
                v -> f("New total: %.1f / %.0f L", Math.min(tank, cur + Math.max(0f, v)), tank),
                v -> { setFuel(c, Math.min(tank, cur + v)); done.run(); },
                full ? null : "Fill full tank", () -> { setFuel(c, tank); done.run(); });
    }

    static void fuelLeft(Context c, Runnable done) {
        final float tank = tank(c);
        number(c, "Fuel left", f("What is in the tank now, 0 to %.1f L.", tank), Prefs.flt(c, Prefs.CAR_FUEL_L, 0f),
                "0.0", "L", "Save", FuelInput.decimal(tank, true, false), true, null,
                v -> { setFuel(c, Math.min(tank, v)); done.run(); }, null, null);
    }

    static void tankCapacity(Context c, Runnable done) {
        number(c, "Tank capacity", "Used to work out range and the refuel limit.", tank(c), "0.0", "L", "Save",
                FuelInput.decimal(-1f, false, false), false, null, v -> {
                    Prefs.setFlt(c, Prefs.CAR_TANK_L, v);
                    if (Prefs.flt(c, Prefs.CAR_FUEL_L, 0f) > v) {
                        Prefs.setFlt(c, Prefs.CAR_FUEL_L, v);
                        Toast.makeText(c, f("Fuel left reduced to tank capacity (%.1f L)", v), Toast.LENGTH_LONG).show();
                    }
                    done.run();
                }, null, null);
    }

    static void mileage(Context c, Runnable done) {
        number(c, "Mileage", "How far the car goes on one litre.", Prefs.flt(c, Prefs.CAR_MILEAGE, preset(c).mileageKmpl),
                "0.0", "km/l", "Save", null, false, null,
                v -> { Prefs.setFlt(c, Prefs.CAR_MILEAGE, v); done.run(); }, null, null);
    }

    static void maxSpeed(Context c, Runnable done) {
        number(c, "Max speed", "Used for the dial and gear estimate.", Prefs.integer(c, Prefs.CAR_MAX_SPEED, preset(c).maxSpeedKmh),
                "0", "km/h", "Save", null, false, null,
                v -> { Prefs.setInt(c, Prefs.CAR_MAX_SPEED, Math.max(1, Math.round(v))); done.run(); }, null, null);
    }

    static void odometer(Context c, Runnable done) {
        final TripTracker t = TripTracker.shared(c);
        number(c, "Odometer", "Match the total on your car's own display.", t.odoKm(), "0.0", "km", "Save", null, true, null,
                v -> { t.setOdoKm(v); done.run(); }, null, null);
    }

    static void trip(Context c, final boolean b, Runnable done) {
        final TripTracker t = TripTracker.shared(c);
        number(c, b ? "Trip B" : "Trip A", "Set the distance, or reset it to zero.", b ? t.tripBKm() : t.tripAKm(),
                "0.0", "km", "Save", null, true, null,
                v -> { if (b) t.setTripBKm(v); else t.setTripAKm(v); done.run(); },
                "Reset", () -> { if (b) t.resetTripB(); else t.resetTripA(); done.run(); });
    }

    static void averageSpeed(Context c, Runnable done) {
        number(c, "Average speed", "Enter 0 to calculate it from GPS.", Prefs.flt(c, Prefs.CAR_AVG_MANUAL, 0f),
                "0", "km/h", "Save", null, true, null,
                v -> { Prefs.setFlt(c, Prefs.CAR_AVG_MANUAL, v); done.run(); }, null, null);
    }

    static void nextRefuel(Context c, Runnable done) {
        number(c, "Next refuel", "Odometer reading to refuel at. Enter 0 to clear.", Prefs.flt(c, Prefs.CAR_NEXT_REFUEL_KM, 0f),
                "0", "km", "Save", null, true, null,
                v -> { Prefs.setFlt(c, Prefs.CAR_NEXT_REFUEL_KM, v); done.run(); }, null, null);
    }

    // ---- helpers ----

    private static String f(String s, Object... a) { return String.format(Locale.US, s, a); }

    private static CarPresets.Preset preset(Context c) { return CarPresets.get(Prefs.str(c, Prefs.CAR_MODEL, "swift")); }

    private static float tank(Context c) {
        float t = Prefs.tankCapacity(c);
        return t > 0f ? t : 37f;
    }

    /** Stores the fuel level, re-arms the low-fuel voice and moves on a refuel target that has been reached. */
    private static void setFuel(Context c, float litres) {
        Prefs.setFlt(c, Prefs.CAR_FUEL_L, litres);
        if (litres > 5f && litres / tank(c) > 0.16f) Prefs.setLng(c, Prefs.LOW_FUEL_VOICE_AT, 0L);
        float mileage = Prefs.flt(c, Prefs.CAR_MILEAGE, preset(c).mileageKmpl);
        float next = Prefs.flt(c, Prefs.CAR_NEXT_REFUEL_KM, 0f), odo = TripTracker.shared(c).odoKm();
        if (next > 0f && next <= odo && mileage > 0f) Prefs.setFlt(c, Prefs.CAR_NEXT_REFUEL_KM, odo + litres * mileage);
    }

    /** Number pop-up. A wrong value keeps it open with a message instead of closing silently. */
    private static void number(Context c, String title, String subtitle, float initial, String hint, String unit, String ok,
                               InputFilter filter, final boolean zeroOk, final Preview preview, final Save onSave,
                               String neutral, Runnable onNeutral) {
        final ThemePalette pal = ThemePalette.of(c);
        int side = (int) ThemePalette.dp(c, 24), gap = (int) ThemePalette.dp(c, 4);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(side, gap, side, 0);

        TextView sub = new TextView(c);
        sub.setText(subtitle);
        sub.setTextSize(14);
        sub.setTextColor(pal.sub);
        body.addView(sub);

        FrameLayout box = new FrameLayout(c);
        final EditText et = new EditText(c);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        et.setSingleLine(true);
        et.setHint(hint);
        if (initial > 0f) et.setText(initial == Math.rint(initial) ? f("%.0f", initial) : f("%.1f", initial));
        et.setSelection(et.getText().length());
        if (filter != null) et.setFilters(new InputFilter[]{filter});
        box.addView(et);
        TextView u = new TextView(c);
        u.setText(unit);
        u.setTextSize(15);
        u.setTextColor(pal.sub);
        u.setPadding(0, 0, (int) ThemePalette.dp(c, 14), 0);
        box.addView(u, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = gap;
        body.addView(box, blp);

        final TextView note = new TextView(c);
        note.setTextSize(13);
        note.setTextColor(pal.sub);
        note.setText(preview == null ? "" : preview.text(0f));
        note.setVisibility(preview == null ? TextView.GONE : TextView.VISIBLE);
        body.addView(note);
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int n) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int n) {}
            @Override public void afterTextChanged(Editable s) {
                note.setTextColor(pal.sub);
                note.setVisibility(preview == null ? TextView.GONE : TextView.VISIBLE);
                if (preview != null) note.setText(preview.text(Math.max(0f, FuelInput.value(s.toString()))));
            }
        });

        AlertDialog.Builder b = new TeslaDialog(c).setTitle(title).setView(body)
                .setPositiveButton(ok, null).setNegativeButton("Cancel", null);
        if (neutral != null) b.setNeutralButton(neutral, (d, w) -> onNeutral.run());
        final AlertDialog d = b.show();
        final Runnable save = () -> {
            float v = FuelInput.value(et.getText().toString());
            if (v < 0f || (!zeroOk && v <= 0f)) {
                note.setText(zeroOk ? "Enter a number" : "Enter a number above 0");
                note.setTextColor(pal.warn);
                note.setVisibility(TextView.VISIBLE);
                return;
            }
            onSave.save(v);
            d.dismiss();
        };
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> save.run());
        et.setOnEditorActionListener((v, id, e) -> {
            if (id != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            save.run();
            return true;
        });
        TeslaDialog.keyboard(d, et);
    }
}
