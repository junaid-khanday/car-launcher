package com.carlauncher;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared warm automotive Day/Night palette and card/header builders so every
 * screen (Settings, Engine data, Setup, Diagnostics, Pickers) matches the launcher.
 */
final class ThemePalette {
    final boolean night;
    final int bg;
    final int card;
    final int press;
    final int divider;
    final int fg;
    final int sub;
    final int accent;
    final int warn;

    private ThemePalette(boolean night) {
        this.night = night;
        // Tesla neutrals: near-black / pearl surfaces, one blue, one red
        this.bg      = night ? 0xFF101114 : 0xFFF1F2F5;
        this.card    = night ? 0xFF1B1D22 : 0xFFFFFFFF;
        this.press   = night ? 0xFF2B2E36 : 0xFFE7E9EE;
        this.divider = night ? 0xFF2B2D34 : 0xFFE4E6EB;
        this.fg      = night ? 0xFFFFFFFF : 0xFF171A20;
        this.sub     = night ? 0xFF9499A5 : 0xFF5F636B;
        this.accent  = night ? 0xFF5B86F5 : 0xFF3E6AE1;
        this.warn    = night ? 0xFFFF5A52 : 0xFFE82127;
    }

    static ThemePalette of(Context c) {
        String mode = Prefs.str(c, Prefs.THEME, "auto");
        boolean night;
        if ("day".equals(mode)) night = false;
        else if ("night".equals(mode)) night = true;
        else {
            int ui = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            night = ui == Configuration.UI_MODE_NIGHT_YES;
        }
        return new ThemePalette(night);
    }

    static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    GradientDrawable cardBg(Context c, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(card);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    View dividerLine(Context c) {
        View v = new View(c);
        v.setBackgroundColor(divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) dp(c, 0.5f)));
        lp.leftMargin = (int) dp(c, 16);
        v.setLayoutParams(lp);
        return v;
    }

    /** Hides the system bars when the user asked for fullscreen; call again from onResume. */
    static void immersive(android.app.Activity a) {
        a.getWindow().getDecorView().setSystemUiVisibility(!Prefs.bool(a, Prefs.IMMERSIVE, true) ? 0
                : View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    /** Filled blue (primary) or quiet grey pill button. */
    void pill(Context c, TextView tv, boolean primary) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primary ? 0xFF3E6AE1 : press);
        bg.setCornerRadius(dp(c, 21));
        tv.setBackground(bg);
        tv.setStateListAnimator(null);
        tv.setAllCaps(false);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(15);
        tv.setTextColor(primary ? 0xFFFFFFFF : fg);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        tv.setPadding((int) dp(c, 20), 0, (int) dp(c, 20), 0);
    }

    void input(Context c, android.widget.EditText e) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(night ? 0xFF25282F : 0xFFF1F2F5);
        bg.setCornerRadius(dp(c, 12));
        e.setBackground(bg);
        e.setTextColor(fg);
        e.setHintTextColor(sub);
        e.setTextSize(17);
        e.setPadding((int) dp(c, 14), (int) dp(c, 12), (int) dp(c, 14), (int) dp(c, 12));
    }

    /** Round-ended "‹ Back" button used at the top of every screen. */
    TextView backButton(Context c, View.OnClickListener onClose) {
        TextView back = new TextView(c);
        pill(c, back, false);
        back.setText("‹  Back");
        back.setOnClickListener(onClose);
        return back;
    }

    /** The one screen frame: page background, header on top, cards below. Returns the column to add cards to. */
    LinearLayout screen(android.app.Activity a, String title) {
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.setFillViewport(true);
        sv.setBackgroundColor(bg);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) dp(a, 16);
        col.setPadding(pad, (int) dp(a, 14), pad, (int) dp(a, 28));
        col.addView(header(a, title, v -> a.finish()));
        sv.addView(col);
        a.setContentView(sv);
        immersive(a);
        return col;
    }

    LinearLayout newCard(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardBg(c, 16));
        l.setClipToOutline(true);
        return l;
    }

    /** Adds a row with a separator above it, except at the top of the card. */
    void addRow(LinearLayout card, View row) {
        if (card.getChildCount() > 0) card.addView(dividerLine(card.getContext()));
        card.addView(row);
    }

    /** The one row style. "On"/"Off" on a tappable row becomes a switch; child 1 is otherwise the value TextView. */
    LinearLayout row(Context c, String label, String subtitle, String value, View.OnClickListener click) {
        android.graphics.Typeface bold = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD);
        LinearLayout line = new LinearLayout(c);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight((int) dp(c, 56));
        line.setPadding((int) dp(c, 16), (int) dp(c, 13), (int) dp(c, 16), (int) dp(c, 13));
        if (click != null) {
            line.setFocusable(true);
            line.setOnClickListener(click);
            android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
            s.addState(new int[]{android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(press));
            line.setBackground(s);
        }
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(16.5f);
        t.setTextColor(fg);
        t.setTypeface(bold);
        left.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(c);
            s.setText(subtitle);
            s.setTextSize(12.5f);
            s.setTextColor(sub);
            s.setPadding(0, (int) dp(c, 2), 0, 0);
            left.addView(s);
        }
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = (int) dp(c, 12);
        line.addView(left, llp);
        if (click != null && ("On".equals(value) || "Off".equals(value))) {
            line.addView(toggle(c, "On".equals(value)));
        } else {
            TextView v = new TextView(c);
            v.setText(value);
            v.setTextSize(15);
            v.setTextColor(sub);
            v.setMaxWidth((int) dp(c, 300));
            v.setGravity(Gravity.END);
            line.addView(v);
        }
        return line;
    }

    private View toggle(Context c, boolean on) {
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(dp(c, 15));
        track.setColor(on ? 0xFF3E6AE1 : (night ? 0xFF3A3D46 : 0xFFD5D8DE));
        LinearLayout shell = new LinearLayout(c);
        shell.setGravity((on ? Gravity.END : Gravity.START) | Gravity.CENTER_VERTICAL);
        shell.setBackground(track);
        shell.setPadding((int) dp(c, 2), 0, (int) dp(c, 2), 0);
        shell.setLayoutParams(new LinearLayout.LayoutParams((int) dp(c, 50), (int) dp(c, 30)));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setCornerRadius(dp(c, 13));
        thumb.setColor(0xFFFFFFFF);
        View knob = new View(c);
        knob.setBackground(thumb);
        shell.addView(knob, new LinearLayout.LayoutParams((int) dp(c, 26), (int) dp(c, 26)));
        return shell;
    }

    /** Small grey heading between groups of rows. */
    TextView groupLabel(Context c, String title) {
        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextSize(14);
        tv.setTextColor(sub);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        tv.setPadding((int) dp(c, 4), (int) dp(c, 18), 0, (int) dp(c, 8));
        return tv;
    }

    /** Background for pills that float over the home screen or other apps. */
    GradientDrawable floatingBg(Context c, int strokeColor) {
        GradientDrawable d = cardBg(c, 23);
        d.setStroke(Math.max(1, (int) dp(c, 1)), strokeColor);
        return d;
    }

    /** Screen header: back pill, then a large left-aligned title. */
    LinearLayout header(Context c, String title, View.OnClickListener onClose) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int h = (int) dp(c, 50);
        row.setPadding(0, 0, 0, (int) dp(c, 8));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));

        row.addView(backButton(c, onClose), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (int) dp(c, 42)));

        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextSize(22);
        tv.setTextColor(fg);
        tv.setPadding((int) dp(c, 16), 0, 0, 0);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        return row;
    }
}
