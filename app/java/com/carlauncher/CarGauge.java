package com.carlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Swift-style instrument cluster (drawn in Canvas, no bitmaps/assets):
 * - Analog speedo arc with needle, tick marks, numeric labels.
 * - Digital speed + km/h.
 * - ODO / Trip A / Trip B / Avg info row.
 * - Gear position indicator (simulated, Swift-manual style shift suggestion).
 * - Startup warning/self-check overlay (seatbelt/door/fuel style icons + "CHECK").
 * - Time-based greeting.
 */
final class CarGauge {
    private static final long INTRO_MS = 3200;
    private static final long WARNING_MS = 2600;
    private final Context c;
    private final CarArt art;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface boldFace = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface medFace = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    private final SimpleDateFormat time24 = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat time12 = new SimpleDateFormat("h:mm", Locale.getDefault());
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());
    private final Date now = new Date();
    private final RectF arcRect = new RectF();
    private final RectF innerArc = new RectF();
    private final RectF redArc = new RectF();
    private final RectF progArc = new RectF();
    private final Path needle = new Path();
    private final RectF carDst = new RectF();
    private final RectF gearBox = new RectF();
    private long introStart;
    private float shownSpeedKmh;
    private long lastDrawMs;

    CarGauge(Context c) {
        this.c = c.getApplicationContext();
        this.art = new CarArt(c);
    }

    void startIntro(boolean enabled) {
        introStart = enabled ? System.currentTimeMillis() : 0;
        shownSpeedKmh = 0f;
        lastDrawMs = 0;
    }

    void skipIntro() { introStart = 0; }
    boolean inIntro() { return introStart > 0 && System.currentTimeMillis() - introStart < INTRO_MS; }
    boolean inWarning() { return introStart > 0 && System.currentTimeMillis() - introStart < WARNING_MS; }

    void release() {}

    private float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }

    boolean draw(Canvas cv, RectF r, float speedKmh, int limit, boolean mph,
                 boolean night, TripTracker trip, String shape, int carColor,
                 int card, int divider, int fg, int sub, int accent, int litDot, int unlitDot, int warn) {

        String model = Prefs.str(c, Prefs.CAR_MODEL, "swift");
        float mileage = Prefs.flt(c, Prefs.CAR_MILEAGE, 0f);
        int maxSpeedRef = Prefs.integer(c, Prefs.CAR_MAX_SPEED, 0);
        CarPresets.Preset preset = CarPresets.get(model);
        if (mileage <= 0f) mileage = preset.mileageKmpl;
        if (maxSpeedRef <= 0) maxSpeedRef = preset.maxSpeedKmh;

        boolean overspeed = limit > 0 && speedKmh > limit;
        float rad = dp(14);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(card);
        cv.drawRoundRect(r, rad, rad, paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.2f));
        stroke.setColor(divider);
        cv.drawRoundRect(r, rad, rad, stroke);
        if (overspeed) {
            stroke.setStrokeWidth(dp(2.2f));
            stroke.setColor(warn);
            cv.drawRoundRect(r, rad, rad, stroke);
        }

        long nowMs = System.currentTimeMillis();
        float frameDt = lastDrawMs <= 0 ? 0.05f : Math.max(0.016f, Math.min(0.12f, (nowMs - lastDrawMs) / 1000f));
        lastDrawMs = nowMs;
        float introT = inIntro() ? Math.min(1f, (nowMs - introStart) / (float) INTRO_MS) : 1f;

        // Simulated sweep on intro (like real cluster self-check), then settle to real speed.
        float target = speedKmh;
        if (inIntro()) {
            float sweep;
            if (introT < 0.45f) sweep = (introT / 0.45f) * Math.min(120f, maxSpeedRef * 0.75f);
            else if (introT < 0.8f) sweep = Math.min(120f, maxSpeedRef * 0.75f) * (1f - ((introT - 0.45f) / 0.35f));
            else sweep = target * ((introT - 0.8f) / 0.2f);
            target = Math.max(target, sweep);
        }
        // Smooth needle movement.
        float maxStep = 160f * frameDt;
        float delta = target - shownSpeedKmh;
        if (Math.abs(delta) > maxStep) delta = Math.signum(delta) * maxStep;
        shownSpeedKmh += delta;
        if (Math.abs(target - shownSpeedKmh) < 0.3f) shownSpeedKmh = target;
        if (shownSpeedKmh < 0f) shownSpeedKmh = 0f;

        boolean driving = speedKmh > 1.5f || shownSpeedKmh > 2f;

        // Layout
        float pad = dp(10);
        float topH = dp(24);
        float statsH = Math.max(dp(74), r.height() * 0.24f);
        float midY = r.top + topH;
        float midBottom = r.bottom - statsH - dp(10);
        float cx = r.centerX();
        float radius = Math.min((r.width() - pad * 2) * 0.46f, (midBottom - midY) * 0.80f);
        if (radius < dp(52)) radius = dp(52);
        float cy = midY + radius * 0.95f;
        if (cy > midBottom - dp(14)) cy = midBottom - dp(14);

        // Greeting + clock
        String greet = greeting();
        text.setTypeface(medFace);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(dp(11));
        text.setColor(sub);
        cv.drawText(greet, r.left + pad, r.top + dp(16), text);

        long clockMs = System.currentTimeMillis();
        boolean gpsClock = Prefs.bool(c, Prefs.GPS_CLOCK, false) && trip.hasFix() && trip.locationTime() > 0;
        if (gpsClock) clockMs = trip.locationTime();
        now.setTime(clockMs);
        String tStr = (Prefs.bool(c, Prefs.CLOCK_24, true) ? time24 : time12).format(now);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(fg);
        text.setTypeface(boldFace);
        cv.drawText(tStr, r.right - pad, r.top + dp(16), text);

        // Speedometer arc
        float startDeg = 150f;
        float sweepDeg = 240f;
        float maxDial = mph ? 100f : 180f;
        if (!mph && maxSpeedRef > 0) maxDial = Math.max(140f, Math.min(220f, (float) Math.ceil(maxSpeedRef / 20f) * 20f));
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);

        // Outer ring
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.BUTT);
        stroke.setStrokeWidth(dp(6));
        stroke.setColor(night ? 0xFF3A3432 : 0xFFB9B7B1);
        cv.drawArc(arcRect, startDeg, sweepDeg, false, stroke);
        stroke.setStrokeWidth(dp(1.2f));
        stroke.setColor(divider);
        innerArc.set(cx - radius * 0.78f, cy - radius * 0.78f, cx + radius * 0.78f, cy + radius * 0.78f);
        cv.drawArc(innerArc, startDeg, sweepDeg, false, stroke);

        // Ticks + labels
        int majorStep = 20;
        int minorStep = 10;
        for (int v = 0; v <= (int) maxDial; v += minorStep) {
            boolean major = (v % majorStep == 0);
            float frac = v / maxDial;
            double ang = Math.toRadians(startDeg + sweepDeg * frac);
            float cos = (float) Math.cos(ang);
            float sin = (float) Math.sin(ang);
            float outer = radius - dp(2);
            float innerTick = outer - (major ? dp(12) : dp(7));
            stroke.setColor(major ? fg : sub);
            stroke.setStrokeWidth(major ? dp(2.2f) : dp(1.2f));
            cv.drawLine(cx + cos * outer, cy + sin * outer, cx + cos * innerTick, cy + sin * innerTick, stroke);
            if (major) {
                text.setTypeface(boldFace);
                text.setTextSize(dp(10));
                text.setColor(fg);
                text.setTextAlign(Paint.Align.CENTER);
                float tx = cx + cos * (innerTick - dp(11));
                float ty = cy + sin * (innerTick - dp(11)) + dp(4);
                cv.drawText(String.valueOf(v), tx, ty, text);
            }
        }

        // Red zone
        float redStart = mph ? 85f : Math.max(120f, maxDial - 40f);
        float redFrac0 = Math.max(0f, Math.min(1f, redStart / maxDial));
        stroke.setColor(warn);
        stroke.setStrokeWidth(dp(4));
        redArc.set(cx - radius + dp(2), cy - radius + dp(2), cx + radius - dp(2), cy + radius - dp(2));
        cv.drawArc(redArc, startDeg + sweepDeg * redFrac0, sweepDeg * (1f - redFrac0), false, stroke);

        // Progress arc
        float shownDial = mph ? (shownSpeedKmh * 0.621371f) : shownSpeedKmh;
        float p = Math.max(0f, Math.min(1f, shownDial / maxDial));
        stroke.setColor(overspeed ? warn : accent);
        stroke.setStrokeWidth(dp(5));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        progArc.set(cx - radius + dp(5), cy - radius + dp(5), cx + radius - dp(5), cy + radius - dp(5));
        cv.drawArc(progArc, startDeg, sweepDeg * Math.max(0.01f, p), false, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);

        // Needle
        double needleAng = Math.toRadians(startDeg + sweepDeg * p);
        float nx = (float) Math.cos(needleAng);
        float ny = (float) Math.sin(needleAng);
        float pxn = -ny;
        float pyn = nx;
        float needleLen = radius * 0.72f;
        float tailLen = radius * 0.18f;
        float baseW = dp(4.5f);
        needle.reset();
        needle.moveTo(cx + nx * needleLen, cy + ny * needleLen);
        needle.lineTo(cx + pxn * baseW - nx * tailLen, cy + pyn * baseW - ny * tailLen);
        needle.lineTo(cx - pxn * baseW - nx * tailLen, cy - pyn * baseW - ny * tailLen);
        needle.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFE24A3B);
        cv.drawPath(needle, paint);
        paint.setColor(night ? 0xFF1A1717 : 0xFF2E2A28);
        cv.drawCircle(cx, cy, dp(8.5f), paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2));
        stroke.setColor(0xFFD8C27A);
        cv.drawCircle(cx, cy, dp(8.5f), stroke);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFD8C27A);
        cv.drawCircle(cx, cy, dp(2.5f), paint);

        // Digital speed
        String speedStr = String.valueOf(Math.round(shownDial));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(Math.min(dp(44), radius * 0.52f));
        text.setColor(overspeed ? warn : fg);
        cv.drawText(speedStr, cx, cy + radius * 0.30f, text);
        text.setTypeface(medFace);
        text.setTextSize(dp(11));
        text.setColor(sub);
        cv.drawText(mph ? "mph" : "km/h", cx, cy + radius * 0.44f, text);

        // Car silhouette when parked
        if (!driving && !inIntro()) {
            android.graphics.Bitmap b = art.get(shape, carColor, night);
            if (b != null) {
                float maxW = radius * 0.90f;
                float maxH = radius * 0.42f;
                float scale = Math.min(maxW / b.getWidth(), maxH / b.getHeight());
                float dw = b.getWidth() * scale;
                float dh = b.getHeight() * scale;
                carDst.set(cx - dw / 2f, cy - dh * 0.20f, cx + dw / 2f, cy - dh * 0.20f + dh);
                paint.setAlpha(180);
                cv.drawBitmap(b, null, carDst, paint);
                paint.setAlpha(255);
            }
        }

        if (inWarning()) {
            // place warning lights above gear indicator
            drawWarnings(cv, r, cx, r.bottom - statsH - dp(62), fg, warn, introT);
        }

        // Gear indicator in the space between speedometer and odo/stats row
        drawGearIndicator(cv, cx, midBottom, r.bottom - statsH, shownSpeedKmh, driving, fg, sub, accent, warn, limit, overspeed);

        if (overspeed) {
            // red ring pulse on whole gauge card
            boolean blink = ((System.currentTimeMillis() / 500) % 2) == 0;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(2.5f));
            stroke.setColor((blink ? 0xCC : 0x66) << 24 | (warn & 0x00FFFFFF));
            cv.drawRoundRect(r.left + dp(6), r.top + dp(6), r.right - dp(6), r.bottom - dp(6), dp(10), dp(10), stroke);
        }

        // Divider above stats
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(divider);
        cv.drawRect(r.left + dp(10), r.bottom - statsH, r.right - dp(10), r.bottom - statsH + dp(1), paint);

        // Stats row (real-car style: ODO / TRIP A / AVG / RANGE)
        float colW = (r.width() - dp(16)) / 4f;
        float baseY = r.bottom - statsH;
        drawStat(cv, r.left + dp(8) + colW * 0.5f, baseY, colW, statsH, "ODO", fmtKm(trip.odoKm(), mph), fg, sub);

        drawStat(cv, r.left + dp(8) + colW * 1.5f, baseY, colW, statsH, "TRIP A", fmtKm(trip.tripAKm(), mph), fg, sub);
        float manualAvg = Prefs.flt(c, Prefs.CAR_AVG_MANUAL, 0f);
        float avgKmh = manualAvg > 0 ? manualAvg : trip.avgKmh();
        String avg = Math.round(mph ? avgKmh * 0.621371f : avgKmh) + (mph ? " mph" : " km/h");
        drawStat(cv, r.left + dp(8) + colW * 2.5f, baseY, colW, statsH, "AVG", avg, fg, sub);
        float tank = Prefs.flt(c, Prefs.CAR_TANK_L, 0f);
        if (tank <= 0f) tank = preset.tankL;
        float fuel = Prefs.flt(c, Prefs.CAR_FUEL_L, 0f);
        float rangeKm = (mileage > 0 && fuel > 0) ? (mileage * fuel) : 0f;
        String range = rangeKm > 0 ? fmtKm(rangeKm, mph) : "--";
        drawStat(cv, r.left + dp(8) + colW * 3.5f, baseY, colW, statsH, "RANGE", range, fg, sub);

        // Bottom hint line (shows fuel/range context like real cluster)
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(medFace);
        text.setTextSize(dp(9.5f));
        text.setColor(sub);
        float tank2 = Prefs.flt(c, Prefs.CAR_TANK_L, 0f);
        if (tank2 <= 0f) tank2 = preset.tankL;
        float fuel2 = Prefs.flt(c, Prefs.CAR_FUEL_L, 0f);
        String fuelTxt = (fuel2 > 0 ? String.format(Locale.US, "Fuel %.1fL", fuel2) : "Fuel --");
        if (tank2 > 0 && fuel2 > 0) fuelTxt += String.format(Locale.US, "/%.0fL", tank2);
        else if (tank2 > 0) fuelTxt += String.format(Locale.US, "/%.0fL tank", tank2);
        // Next refuel = distance to empty (total petrol range) based on fuel left + mileage
        float rangeKm2 = (mileage > 0f && fuel2 > 0f) ? (mileage * fuel2) : 0f;
        String refuelTxt = "";
        if (rangeKm2 > 0f) {
            String kmTxt = String.format(Locale.US, "%.0f km", (mph ? rangeKm2 * 0.621371f : rangeKm2));
            refuelTxt = "  |  Next refuel " + kmTxt + String.format(Locale.US, " (%.1f L)", fuel2);
        } else {
            refuelTxt = "  |  Next refuel --";
        }
        String hint = CarPresets.displayName(c) + "  |  " + fmtMileage(mileage) + "  |  " + fuelTxt + refuelTxt;
        cv.drawText(hint, cx, r.bottom - dp(6), text);

        return inIntro();
    }

    private void drawGearIndicator(Canvas cv, float cx, float speedoBottom, float statsTop, float speedKmh, boolean driving,
                                   int fg, int sub, int accent, int warn, int speedLimit, boolean overspeed) {
        float areaBottom = statsTop - dp(4);
        float areaTop = Math.max(speedoBottom + dp(2), areaBottom - dp(42));
        if (areaBottom - areaTop < dp(20)) {
            areaTop = statsTop - dp(36);
            areaBottom = statsTop - dp(2);
        }
        float boxH = Math.min(dp(44), Math.max(dp(30), areaBottom - areaTop));
        float boxW = dp(100);
        float by = areaBottom - boxH;
        gearBox.set(cx - boxW / 2f, by, cx + boxW / 2f, by + boxH);

        String gear;
        boolean up = false;
        boolean down = false;
        float s = Math.max(0f, speedKmh);
        if (!driving || s < 1f) {
            gear = "N";
        } else if (s < 10f) { gear = "1"; up = s > 8f; }
        else if (s < 20f) { gear = "2"; up = s > 17f; down = s < 11f; }
        else if (s < 35f) { gear = "3"; up = s > 30f; down = s < 21f; }
        else if (s < 55f) { gear = "4"; up = s > 48f; down = s < 36f; }
        else if (s < 80f) { gear = "5"; up = s > 72f; down = s < 56f; }
        else { gear = "6"; down = s < 82f; }

        // background box
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(overspeed ? 0x33C62828 : 0x2AD8C27A);
        cv.drawRoundRect(gearBox, dp(8), dp(8), paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.8f));
        stroke.setColor(overspeed ? warn : ((up || down) ? accent : 0xFF8A877F));
        cv.drawRoundRect(gearBox, dp(8), dp(8), stroke);

        // speed limit warning ON TOP of gear indicator
        if (overspeed && speedLimit > 0) {
            boolean blink = ((System.currentTimeMillis() / 500) % 2) == 0;
            int wc = blink ? warn : 0xFFFF8A80;
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(dp(10f));
            text.setColor(wc);
            cv.drawText("LIMIT " + speedLimit, cx, by - dp(3), text);
        }

        // gear number (big) - no "GEAR" label
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(30));
        text.setColor(overspeed ? warn : ("N".equals(gear) ? fg : accent));
        cv.drawText(gear, cx, by + boxH * 0.72f, text);

        // shift arrows (up / down)
        stroke.setStrokeWidth(dp(2.6f));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        if (up) {
            stroke.setColor(0xFF55C86A);
            float ax = gearBox.right + dp(16);
            float ay = gearBox.centerY();
            cv.drawLine(ax, ay + dp(9), ax, ay - dp(9), stroke);
            cv.drawLine(ax - dp(5), ay - dp(3), ax, ay - dp(10), stroke);
            cv.drawLine(ax + dp(5), ay - dp(3), ax, ay - dp(10), stroke);
        }
        if (down) {
            stroke.setColor(warn);
            float ax = gearBox.left - dp(16);
            float ay = gearBox.centerY();
            cv.drawLine(ax, ay - dp(9), ax, ay + dp(9), stroke);
            cv.drawLine(ax - dp(5), ay + dp(3), ax, ay + dp(10), stroke);
            cv.drawLine(ax + dp(5), ay + dp(3), ax, ay + dp(10), stroke);
        }
        stroke.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawStat(Canvas cv, float cx, float top, float colW, float h, String label, String value, int fg, int sub) {
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(medFace);
        text.setTextSize(dp(9.5f));
        text.setColor(sub);
        cv.drawText(label, cx, top + h * 0.34f, text);
        text.setTypeface(boldFace);
        text.setTextSize(Math.min(dp(15), h * 0.24f));
        text.setColor(fg);
        cv.drawText(value, cx, top + h * 0.68f, text);
    }

    private void drawWarnings(Canvas cv, RectF r, float cx, float top, int fg, int warn, float introT) {
        float alpha;
        float warnT = Math.min(1f, introT * (INTRO_MS / (float) WARNING_MS));
        if (warnT < 0.1f) alpha = warnT / 0.1f;
        else if (warnT > 0.82f) alpha = Math.max(0f, 1f - (warnT - 0.82f) / 0.18f);
        else alpha = 1f;
        int a = (int) (alpha * 255);

        float y = top;
        float icon = dp(12);
        float gap = dp(30);
        float sx = cx - gap;

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        stroke.setStrokeWidth(dp(1.8f));
        cv.drawCircle(sx - gap, y, icon * 0.35f, stroke);
        cv.drawLine(sx - gap - icon * 0.7f, y + icon * 0.1f, sx - gap + icon * 0.7f, y - icon * 0.4f, stroke);
        cv.drawLine(sx - gap + icon * 0.2f, y - icon * 0.8f, sx - gap + icon * 0.2f, y + icon * 0.8f, stroke);

        stroke.setColor((a << 24) | (0xFFD8C27A));
        RectF door = new RectF(sx - icon * 0.7f, y - icon * 0.8f, sx + icon * 0.7f, y + icon * 0.8f);
        cv.drawRoundRect(door, dp(2), dp(2), stroke);
        cv.drawLine(sx + icon * 0.1f, y, sx + icon * 0.45f, y, stroke);

        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        RectF fuel = new RectF(sx + gap - icon * 0.55f, y - icon * 0.75f, sx + gap + icon * 0.25f, y + icon * 0.8f);
        cv.drawRoundRect(fuel, dp(1.5f), dp(1.5f), stroke);
        cv.drawLine(sx + gap + icon * 0.25f, y - icon * 0.35f, sx + gap + icon * 0.65f, y - icon * 0.05f, stroke);
        cv.drawLine(sx + gap + icon * 0.65f, y - icon * 0.05f, sx + gap + icon * 0.65f, y + icon * 0.55f, stroke);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(10));
        text.setColor((a << 24) | (fg & 0x00FFFFFF));
        cv.drawText("CHECK", cx, y + dp(24), text);
    }

    private String greeting() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (h >= 5 && h < 12) return "Good morning";
        if (h >= 12 && h < 17) return "Good afternoon";
        if (h >= 17 && h < 21) return "Good evening";
        return "Good night";
    }

    private static String fmtKm(float km, boolean mph) {
        float v = mph ? km * 0.621371f : km;
        String unit = mph ? " mi" : " km";
        if (v >= 100) return String.format(Locale.US, "%.0f%s", v, unit);
        return String.format(Locale.US, "%.1f%s", v, unit);
    }

    private static String fmtMileage(float kmpl) {
        if (kmpl <= 0f) return "Mileage --";
        return String.format(Locale.US, "Mileage %.1f km/l", kmpl);
    }
}
