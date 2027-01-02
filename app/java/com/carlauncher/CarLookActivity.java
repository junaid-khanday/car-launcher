package com.carlauncher;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/** Customise the car on the home screen, with a live preview that stays in view. */
public class CarLookActivity extends Activity {
    private static final String[] SHAPES = {"hatch", "sedan", "suv", "van", "pickup"};
    private static final String[] SHAPE_NAMES = {"Hatchback", "Sedan", "SUV", "Van / MPV", "Pickup"};
    private static final int[] COLORS = {0xFFFBFBFD, 0xFFB9BEC6, 0xFF6F757E, 0xFF24272C, 0xFFC62828, 0xFF7A1822,
            0xFF2F6FD6, 0xFF1C2F5C, 0xFFE8762B, 0xFFF0C02E, 0xFF2F7D4F, 0xFF7A5A43};
    private static final String[] COLOR_NAMES = {"White", "Silver", "Grey", "Black", "Red", "Maroon",
            "Blue", "Navy", "Orange", "Yellow", "Green", "Brown"};
    private static final String[] ROOFS = {"body", "black", "white"}, ROOF_NAMES = {"Same as body", "Black", "White"};
    private static final String[] PLATES = {"white", "yellow", "green", "black"},
            PLATE_NAMES = {"White", "Yellow", "Green", "Black"};

    private ThemePalette pal;
    private ScrollView options;

    /** Draws the same car as the home screen, larger. */
    private static final class Preview extends View {
        private final CarGauge gauge;
        private final boolean night;
        Preview(Context c, boolean night) { super(c); gauge = new CarGauge(c); this.night = night; }
        @Override protected void onDraw(Canvas cv) { gauge.drawPreview(cv, new RectF(0, 0, getWidth(), getHeight()), night); }
    }

    private int dp(float v) { return (int) ThemePalette.dp(this, v); }

    @Override protected void onCreate(Bundle b) { super.onCreate(b); build(); }
    @Override public void onConfigurationChanged(android.content.res.Configuration cfg) { super.onConfigurationChanged(cfg); build(); }
    @Override protected void onResume() { super.onResume(); ThemePalette.immersive(this); }

    private void build() {
        int scroll = options == null ? 0 : options.getScrollY();
        pal = ThemePalette.of(this);
        boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pal.bg);
        page.setPadding(dp(16), dp(14), dp(16), 0);
        page.addView(pal.header(this, "Customise car", v -> finish()));

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        page.addView(split, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout stage = pal.newCard(this);
        stage.addView(new Preview(this, pal.night), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams slp = wide ? new LinearLayout.LayoutParams(dp(360), ViewGroup.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        slp.bottomMargin = dp(16);
        split.addView(stage, slp);

        options = new ScrollView(this);
        options.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(wide ? dp(16) : 0, 0, 0, dp(24));
        options.addView(col);
        split.addView(options, new LinearLayout.LayoutParams(wide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
                wide ? ViewGroup.LayoutParams.MATCH_PARENT : 0, 1f));

        group(col, "Body type", 0);
        chips(col, SHAPE_NAMES, index(SHAPES, CarPresets.shape(this)), i -> Prefs.setStr(this, Prefs.CAR_SHAPE, SHAPES[i]));
        int color = Prefs.integer(this, Prefs.CAR_COLOR, COLORS[0]), ci = 0;
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == color) ci = i;
        group(col, "Colour · " + COLOR_NAMES[ci], 16);
        swatches(col, ci);
        group(col, "Roof", 16);
        chips(col, ROOF_NAMES, index(ROOFS, Prefs.str(this, Prefs.CAR_ROOF, "body")), i -> Prefs.setStr(this, Prefs.CAR_ROOF, ROOFS[i]));
        group(col, "Number plate", 16);
        LinearLayout card = pal.newCard(this);
        String plate = Prefs.str(this, Prefs.CAR_PLATE, "");
        pal.addRow(card, pal.row(this, "Plate number", "Shown on the home-screen car, never sent anywhere", plate.isEmpty() ? "Not set" : plate, v -> editPlate()));
        col.addView(card);
        space(col, 10);
        chips(col, PLATE_NAMES, index(PLATES, Prefs.str(this, Prefs.CAR_PLATE_STYLE, "white")), i -> Prefs.setStr(this, Prefs.CAR_PLATE_STYLE, PLATES[i]));
        space(col, 16);
        LinearLayout reset = pal.newCard(this);
        pal.addRow(reset, pal.row(this, "Reset look", "Back to the white car of your chosen model", "Reset", v -> {
            for (String k : new String[]{Prefs.CAR_SHAPE, Prefs.CAR_ROOF, Prefs.CAR_PLATE, Prefs.CAR_PLATE_STYLE}) Prefs.setStr(this, k, "");
            Prefs.setInt(this, Prefs.CAR_COLOR, COLORS[0]);
            build();
        }));
        col.addView(reset);

        setContentView(page);
        ThemePalette.immersive(this);
        final ScrollView now = options;
        now.post(() -> now.scrollTo(0, scroll));
    }

    private interface Pick { void pick(int i); }

    private static int index(String[] all, String v) {
        for (int i = 0; i < all.length; i++) if (all[i].equals(v)) return i;
        return 0;
    }

    private void space(LinearLayout col, int h) { col.addView(new View(this), new LinearLayout.LayoutParams(1, dp(h))); }

    private void group(LinearLayout col, String title, int top) {
        TextView t = pal.groupLabel(this, title);
        t.setPadding(dp(4), dp(top), 0, dp(8));
        col.addView(t);
    }

    private void chips(LinearLayout col, String[] names, int selected, final Pick pick) {
        LinearLayout row = null;
        for (int i = 0; i < names.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                col.addView(row);
            }
            final int which = i;
            TextView chip = new TextView(this);
            pal.pill(this, chip, i == selected);
            if (i != selected) ((GradientDrawable) chip.getBackground()).setColor(pal.card);
            chip.setPadding(dp(6), 0, dp(6), 0);
            chip.setSingleLine(true);
            chip.setText(names[i]);
            chip.setOnClickListener(v -> { pick.pick(which); build(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            lp.setMargins(i % 3 == 0 ? 0 : dp(8), 0, 0, dp(8));
            row.addView(chip, lp);
        }
        for (int i = names.length; i % 3 != 0; i++) { // keep the last row's chips the same width
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            lp.leftMargin = dp(8);
            row.addView(new View(this), lp);
        }
    }

    private void swatches(LinearLayout col, int selected) {
        LinearLayout card = pal.newCard(this);
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout row = null;
        for (int i = 0; i < COLORS.length; i++) {
            if (i % 6 == 0) {
                row = new LinearLayout(this);
                card.addView(row);
            }
            final int color = COLORS[i];
            LinearLayout cell = new LinearLayout(this);
            cell.setGravity(Gravity.CENTER);
            cell.setContentDescription(COLOR_NAMES[i]);
            cell.setOnClickListener(v -> { Prefs.setInt(this, Prefs.CAR_COLOR, color); build(); });
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(color);
            g.setStroke(dp(i == selected ? 3 : 1), i == selected ? pal.accent : pal.divider);
            dot.setBackground(g);
            cell.addView(dot, new LinearLayout.LayoutParams(dp(40), dp(40)));
            row.addView(cell, new LinearLayout.LayoutParams(0, dp(54), 1f));
        }
        col.addView(card);
    }

    private void editPlate() {
        final EditText et = new EditText(this);
        et.setHint("e.g. AB 12 CD 3456");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        et.setFilters(new InputFilter[]{new InputFilter.AllCaps(), new InputFilter.LengthFilter(13)});
        et.setText(Prefs.str(this, Prefs.CAR_PLATE, ""));
        et.setSelection(et.getText().length());
        TeslaDialog.keyboard(new TeslaDialog(this).setTitle("Plate number").setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    Prefs.setStr(this, Prefs.CAR_PLATE, et.getText().toString().trim().toUpperCase(Locale.US));
                    build();
                })
                .setNeutralButton("Clear", (d, w) -> { Prefs.setStr(this, Prefs.CAR_PLATE, ""); build(); })
                .setNegativeButton("Cancel", null).show(), et);
    }
}
