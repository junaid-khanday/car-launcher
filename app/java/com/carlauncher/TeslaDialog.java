package com.carlauncher;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/** Drop-in AlertDialog.Builder that gives every pop-up the launcher's look in light and dark. */
final class TeslaDialog extends AlertDialog.Builder {
    private final Context c;
    private final ThemePalette pal;

    TeslaDialog(Context c) { this(c, ThemePalette.of(c)); }

    private TeslaDialog(Context c, ThemePalette pal) {
        super(c, pal.night ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert);
        this.c = c;
        this.pal = pal;
    }

    private int dp(float v) { return Math.round(ThemePalette.dp(c, v)); }

    /** Opens the keyboard with the pop-up, kept clear above it. */
    static void keyboard(AlertDialog d, EditText et) {
        et.requestFocus();
        et.postDelayed(() -> {
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                    et.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && d.isShowing()) imm.showSoftInput(et, 0);
        }, 120);
    }

    @Override public AlertDialog show() {
        AlertDialog d = create();
        Window w = d.getWindow();
        if (w != null) {
            GradientDrawable bg = pal.cardBg(c, 20);
            bg.setStroke(Math.max(1, dp(1)), pal.divider);
            w.setBackgroundDrawable(new InsetDrawable(bg, dp(16)));
            w.setDimAmount(0.55f);
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        d.show();
        if (w == null) return d;
        w.setLayout(Math.min(dp(560), c.getResources().getDisplayMetrics().widthPixels), ViewGroup.LayoutParams.WRAP_CONTENT);

        TextView title = d.findViewById(c.getResources().getIdentifier("alertTitle", "id", "android"));
        if (title != null) {
            title.setTextColor(pal.fg);
            title.setTextSize(20);
            title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        }
        TextView msg = d.findViewById(android.R.id.message);
        if (msg != null) {
            msg.setTextColor(pal.sub);
            msg.setTextSize(15);
        }
        styleInputs(w.getDecorView());
        for (int which : new int[]{DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL}) {
            Button b = d.getButton(which);
            if (b == null || b.getVisibility() != View.VISIBLE) continue;
            pal.pill(c, b, which == DialogInterface.BUTTON_POSITIVE);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) b.getLayoutParams();
            lp.height = dp(40);
            lp.leftMargin = dp(8);
            lp.topMargin = lp.bottomMargin = 0;
            b.setLayoutParams(lp);
            View bar = (View) b.getParent();
            bar.setPadding(bar.getPaddingLeft(), dp(8), bar.getPaddingRight(), dp(16));
        }
        return d;
    }

    private void styleInputs(View v) {
        if (v instanceof EditText) {
            EditText e = (EditText) v;
            pal.input(c, e);
            ViewGroup.LayoutParams p = e.getLayoutParams();
            if (p instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) p;
                // A bare input sits directly in the dialog frame and needs its own side margins
                if (((View) e.getParent()).getId() == android.R.id.custom) lp.leftMargin = lp.rightMargin = dp(24);
                lp.topMargin = lp.bottomMargin = dp(6);
                e.setLayoutParams(lp);
            }
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) styleInputs(g.getChildAt(i));
        }
    }
}
