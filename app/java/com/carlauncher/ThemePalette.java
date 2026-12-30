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
        this.bg      = night ? 0xFF0A0808 : 0xFFC9C8C3;
        this.card    = night ? 0xFF171313 : 0xFFDCDCD6;
        this.press   = night ? 0xFF241E1E : 0xFFCFCFC7;
        this.divider = night ? 0xFF2A2422 : 0xFFB8B7B0;
        this.fg      = night ? 0xFFF2ECE4 : 0xFF181512;
        this.sub     = night ? 0xFFA69C91 : 0xFF47433B;
        this.accent  = night ? 0xFFD4BE82 : 0xFF5C5530;
        this.warn    = night ? 0xFFFF5252 : 0xFFC62828;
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
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) dp(c, 1))));
        return v;
    }

    /** Creates a rounded card header matching the launcher's "Title | ×" overlays. */
    LinearLayout header(Context c, String title, View.OnClickListener onClose) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int h = (int) dp(c, 64);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));

        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextSize(28);
        tv.setTextColor(fg);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        tv.setPadding((int) dp(c, 22), 0, (int) dp(c, 12), 0);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(tv, tlp);

        View sep = new View(c);
        sep.setBackgroundColor(divider);
        row.addView(sep, new LinearLayout.LayoutParams(Math.max(1, (int) dp(c, 1)), ViewGroup.LayoutParams.MATCH_PARENT));

        TextView close = new TextView(c);
        close.setText("×");
        close.setTextSize(34);
        close.setTextColor(accent);
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(onClose);
        row.addView(close, new LinearLayout.LayoutParams((int) dp(c, 72), ViewGroup.LayoutParams.MATCH_PARENT));

        return row;
    }
}
