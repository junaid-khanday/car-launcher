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
        // iOS system grouped colours (dark / light)
        this.bg      = night ? 0xFF000000 : 0xFFF2F2F7;
        this.card    = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        this.press   = night ? 0xFF2C2C2E : 0xFFE5E5EA;
        this.divider = night ? 0xFF38383A : 0xFFC6C6C8;
        this.fg      = night ? 0xFFFFFFFF : 0xFF000000;
        this.sub     = night ? 0xFF8E8E93 : 0xFF6E6E73;
        this.accent  = night ? 0xFF0A84FF : 0xFF007AFF;
        this.warn    = night ? 0xFFFF453A : 0xFFFF3B30;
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

    /** iOS-style navigation bar: "‹  BACK" on the left, centered bold title. */
    LinearLayout header(Context c, String title, View.OnClickListener onClose) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int h = (int) dp(c, 56);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));

        TextView back = new TextView(c);
        back.setText("‹  BACK");
        back.setTextSize(17);
        back.setTextColor(accent);
        back.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setPadding((int) dp(c, 16), 0, (int) dp(c, 10), 0);
        back.setOnClickListener(onClose);
        row.addView(back, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextSize(19);
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View spacer = new View(c);
        row.addView(spacer, new LinearLayout.LayoutParams((int) dp(c, 76), 1));

        return row;
    }
}
