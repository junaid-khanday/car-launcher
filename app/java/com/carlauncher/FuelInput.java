package com.carlauncher;

import android.text.InputFilter;
import android.text.Spanned;

/** Keeps fuel/capacity numeric fields to positive decimals within the tank limit. */
final class FuelInput {
    private FuelInput() {}

    static float value(String s) {
        try {
            float v = Float.parseFloat(s.trim());
            return (Float.isNaN(v) || Float.isInfinite(v) || v < 0f) ? -1f : v;
        } catch (Throwable ignored) { return -1f; }
    }

    /**
     * Blocks negative/positive signs, letters, zero (unless allowZero or a "0"/"0." prefix
     * so decimals like 0.5 can still be typed), and any value above maxValue.
     * Pass a negative maxValue for no upper limit.
     */
    static InputFilter decimal(final float maxValue, final boolean allowZero, final boolean allowZeroPrefix) {
        return new InputFilter() {
            @Override public CharSequence filter(CharSequence source, int start, int end,
                                                 Spanned dest, int dstart, int dend) {
                String next = dest.toString().substring(0, dstart)
                        + source.subSequence(start, end).toString()
                        + dest.toString().substring(dend);
                if (next.isEmpty()) return null;
                if (next.length() > 10 || !next.matches("[0-9]*\\.?[0-9]*")) return "";
                float v = value(next);
                if (v < 0f) return "";
                if (!allowZero && v <= 0f) {
                    if (allowZeroPrefix && (next.equals("0") || next.equals("0."))) return null;
                    return "";
                }
                if (maxValue >= 0f && v > maxValue + 0.001f) return "";
                return null;
            }
        };
    }
}
