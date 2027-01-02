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
    private final RectF gearVoiceRect = new RectF();
    private final RectF statsNavPrevRect = new RectF();
    private final RectF statsNavNextRect = new RectF();
    private final RectF tripStatRect = new RectF();
    private final RectF fuelStatRect = new RectF();
    private final RectF tmpRect = new RectF();
    private int statsPage;
    private long introStart;
    private float shownSpeedKmh;
    private long lastDrawMs;
    private float wheelPhase, roadPhase, bouncePhase, steerTilt, prevBearing = -1f;
    private float lastTrendSpeed = -1f, speedTrend, lastTrendMs;

    CarGauge(Context c) {
        this.c = c.getApplicationContext();
        this.art = new CarArt(c);
        this.statsPage = Math.max(0, Math.min(3, Prefs.integer(this.c, "odo_stats_page", 0)));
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

    RectF gearVoiceRect() { return gearVoiceRect; }
    RectF statsNavPrevRect() { return statsNavPrevRect; }
    RectF statsNavNextRect() { return statsNavNextRect; }
    RectF tripStatRect() { return tripStatRect; }
    RectF fuelStatRect() { return fuelStatRect; }
    int statsPage() { return statsPage; }
    void nextStatsPage(Context ctx) {
        statsPage = (statsPage + 1) % 4;
        Prefs.setInt(ctx, "odo_stats_page", statsPage);
    }
    void prevStatsPage(Context ctx) {
        statsPage = (statsPage + 3) % 4;
        Prefs.setInt(ctx, "odo_stats_page", statsPage);
    }

    private float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }

    boolean draw(Canvas cv, RectF r, float speedKmh, int limit, boolean mph,
                 boolean night, TripTracker trip, String shape, int carColor,
                 int card, int divider, int fg, int sub, int accent, int litDot, int unlitDot, int warn,
                 boolean routeActive, float bearingDeg, String mcuGear, boolean gearVoiceOn) {

        String model = Prefs.str(c, Prefs.CAR_MODEL, "swift");
        float mileage = Prefs.flt(c, Prefs.CAR_MILEAGE, 0f);
        int maxSpeedRef = Prefs.integer(c, Prefs.CAR_MAX_SPEED, 0);
        CarPresets.Preset preset = CarPresets.get(model);
        if (mileage <= 0f) mileage = preset.mileageKmpl;
        if (maxSpeedRef <= 0) maxSpeedRef = preset.maxSpeedKmh;

        boolean overspeed = limit > 0 && speedKmh > limit;
        float rad = dp(22);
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

        // Track whether speed is rising (upshift cue) or falling (downshift cue)
        if (Math.abs(speedKmh - lastTrendSpeed) > 0.05f && lastTrendMs > 0) {
            float dtS = Math.max(0.08f, (nowMs - lastTrendMs) / 1000f);
            speedTrend = Math.max(-45f, Math.min(45f, (speedKmh - lastTrendSpeed) / dtS));
            lastTrendMs = nowMs;
            lastTrendSpeed = speedKmh;
        } else if (nowMs - lastTrendMs > 1500) {
            speedTrend *= Math.max(0f, 1f - frameDt * 2f);
            lastTrendMs = nowMs;
            lastTrendSpeed = speedKmh;
        } else if (lastTrendMs == 0) {
            lastTrendMs = nowMs;
            lastTrendSpeed = speedKmh;
        }

        // Road/wheel motion driven by the same GPS speed and bearing as the map card
        if (driving) {
            wheelPhase = (wheelPhase + Math.min(28f, speedKmh * 0.45f) * frameDt) % (2f * (float) Math.PI);
            roadPhase = (roadPhase + Math.max(8f, speedKmh * 1.2f) * frameDt) % dp(28);
            bouncePhase += frameDt * (5f + speedKmh * 0.18f);
            if (bearingDeg >= 0f) {
                float diff = prevBearing < 0f ? 0f : (((bearingDeg - prevBearing + 540f) % 360f) - 180f);
                if (Math.abs(diff) < 60f) {
                    float steerTarget = Math.max(-3f, Math.min(3f, diff * 0.12f));
                    steerTilt += (steerTarget - steerTilt) * Math.min(1f, frameDt * 3f);
                }
                prevBearing = bearingDeg;
            }
        } else {
            roadPhase = 0f;
            bouncePhase = 0f;
            steerTilt *= Math.max(0f, 1f - frameDt * 4f);
        }

        // Layout: leave a dedicated band between the speedometer and the gear indicator
        // for the car silhouette/photo.
        float pad = dp(10);
        float topH = dp(58);
        float statsH = Math.max(dp(112), r.height() * 0.28f);
        float statsTop = r.bottom - statsH;
        float gearBandH = dp(44);
        float carBandH = dp(100);
        float midY = r.top + topH;
        float midBottom = statsTop - gearBandH - carBandH;
        float cx = r.centerX();
        float radius = Math.min((r.width() - pad * 2) * 0.46f, (midBottom - midY - dp(6)) / 2f);
        if (radius < dp(52)) radius = dp(52);
        float cy = midY + radius + dp(6);

        // Greeting + clock + prominent car name (drawn last so the dial never covers it)
        String greet = greeting();
        long clockMs = System.currentTimeMillis();
        boolean gpsClock = Prefs.bool(c, Prefs.GPS_CLOCK, false) && trip.hasFix() && trip.locationTime() > 0;
        if (gpsClock) clockMs = trip.locationTime();
        now.setTime(clockMs);
        String tStr = (Prefs.bool(c, Prefs.CLOCK_24, true) ? time24 : time12).format(now);
        String carName = CarPresets.displayName(c);
        text.setTypeface(boldFace);
        text.setTextSize(Math.min(dp(24), r.width() * 0.072f));
        float maxNameW = r.width() - pad * 2;
        String shownName = carName;
        if (text.measureText(carName) > maxNameW) {
            while (shownName.length() > 3 && text.measureText(shownName + "...") > maxNameW) {
                shownName = shownName.substring(0, shownName.length() - 1);
            }
            shownName = shownName + "...";
        }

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
        stroke.setColor(night ? 0xFF3A3A3C : 0xFFD1D1D6);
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
        paint.setColor(0xFFFF453A);
        cv.drawPath(needle, paint);
        paint.setColor(night ? 0xFF1C1C1E : 0xFFFFFFFF);
        cv.drawCircle(cx, cy, dp(8.5f), paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2));
        stroke.setColor(0xFF0A84FF);
        cv.drawCircle(cx, cy, dp(8.5f), stroke);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF0A84FF);
        cv.drawCircle(cx, cy, dp(2.5f), paint);

        // Digital speed, placed lower in the dial with a small masking window so the needle stays behind it
        String speedStr = String.valueOf(Math.round(shownDial));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        float speedFont = Math.min(dp(44), radius * 0.52f);
        text.setTextSize(speedFont);
        float speedBaseY = cy + radius * 0.50f;
        float speedW = text.measureText(speedStr);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(card);
        cv.drawRoundRect(cx - speedW / 2f - dp(8), speedBaseY - speedFont * 0.82f,
                cx + speedW / 2f + dp(8), speedBaseY + dp(4), dp(8), dp(8), paint);
        text.setColor(overspeed ? warn : fg);
        cv.drawText(speedStr, cx, speedBaseY, text);
        text.setTypeface(medFace);
        text.setTextSize(dp(10.5f));
        text.setColor(sub);
        cv.drawText(mph ? "mph" : "km/h", cx, cy + radius * 0.66f, text);

        // Big car silhouette/photo between speedometer and gear indicator (name stays on top only)
        float carBandTop = statsTop - gearBandH - carBandH;
        android.graphics.Bitmap b = art.get(shape, carColor, night);
        if (b != null) {
            // Crop the empty canvas padding around the drawn car so it fills the band properly
            android.graphics.Rect src = "custom".equals(shape)
                    ? new android.graphics.Rect(0, 0, b.getWidth(), b.getHeight())
                    : new android.graphics.Rect(24, 32, Math.min(336, b.getWidth()), Math.min(162, b.getHeight()));
            float maxW = r.width() - pad * 3;
            float maxH = carBandH - dp(10);
            float scale = Math.min(maxW / src.width(), maxH / src.height());
            float dw = src.width() * scale;
            float dh = src.height() * scale;
            float bounce = driving ? (float) Math.sin(bouncePhase) * dp(1.2f) : 0f;
            float carY = carBandTop + (carBandH - dh) / 2f + bounce;
            carDst.set(cx - dw / 2f, carY, cx + dw / 2f, carY + dh);

            // Scrolling road under the car while driving (blue route line when map/nav is active)
            if (driving && !"custom".equals(shape)) {
                float roadY = carBandTop + carBandH - dp(9);
                float roadL = carDst.left - dp(10), roadR = carDst.right + dp(10);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(night ? 0xFF2C2C2E : 0xFFD1D1D6);
                cv.drawRoundRect(roadL, roadY, roadR, roadY + dp(6), dp(3), dp(3), paint);
                float dash = dp(14), period = dp(28);
                float off = roadPhase % period;
                paint.setColor(routeActive ? 0xFF0A84FF : (night ? 0xFF8E8E93 : 0xFFFFFFFF));
                for (float dx = roadL - period + off; dx < roadR; dx += period) {
                    float a = Math.max(roadL, dx), z = Math.min(roadR, dx + dash);
                    if (z > a) cv.drawRoundRect(a, roadY + dp(2), z, roadY + dp(4), dp(1), dp(1), paint);
                }
            }

            cv.save();
            if (Math.abs(steerTilt) > 0.05f) cv.rotate(steerTilt, cx, carY + dh * 0.7f);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
            cv.drawBitmap(b, src, carDst, paint);
            if (driving && !"custom".equals(shape)) {
                // Spin the alloy wheels in step with real GPS speed
                float wheelScale = scale;
                float[] wx = {92f, 268f};
                float wy = 132f;
                for (float x0 : wx) {
                    float x = carDst.left + (x0 - src.left) * wheelScale;
                    float y = carDst.top + (wy - src.top) * wheelScale;
                    paint.setColor(0xFF232629);
                    cv.drawCircle(x, y, 26f * wheelScale, paint);
                    paint.setColor(0xFF8C9298);
                    cv.drawCircle(x, y, 17f * wheelScale, paint);
                    paint.setColor(0xFF3E4348);
                    cv.drawCircle(x, y, 14f * wheelScale, paint);
                    paint.setColor(0xFFC5C9CC);
                    for (int k = 0; k < 5; k++) {
                        cv.save();
                        cv.rotate((float) Math.toDegrees(wheelPhase + k * Math.PI * 2.0 / 5.0), x, y);
                        tmpRect.set(x - 2.6f * wheelScale, y - 15.5f * wheelScale,
                                x + 2.6f * wheelScale, y - 2f * wheelScale);
                        cv.drawRoundRect(tmpRect, 1.5f * wheelScale, 1.5f * wheelScale, paint);
                        cv.restore();
                    }
                    paint.setColor(0xFF7B8187);
                    cv.drawCircle(x, y, 4.5f * wheelScale, paint);
                }
            }
            cv.restore();
        }

        if (inWarning()) {
            // Real-cluster check lights inside the speedometer dial
            drawWarnings(cv, cx, cy, radius, fg, warn, introT);
        }

        // Gear indicator right above the odo/stats rows (Swift: R, N, 1-5)
        drawGearIndicator(cv, cx, midBottom, statsTop, shownSpeedKmh, driving, fg, sub, accent, warn, limit, overspeed, divider, mcuGear, gearVoiceOn);

        if (overspeed) {
            // red ring pulse on whole gauge card
            boolean blink = ((System.currentTimeMillis() / 500) % 2) == 0;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(2.5f));
            stroke.setColor((blink ? 0xCC : 0x66) << 24 | (warn & 0x00FFFFFF));
            cv.drawRoundRect(r.left + dp(6), r.top + dp(6), r.right - dp(6), r.bottom - dp(6), dp(18), dp(18), stroke);
        }

        // Divider above stats
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(divider);
        cv.drawRect(r.left + dp(10), r.bottom - statsH, r.right - dp(10), r.bottom - statsH + dp(1), paint);

        // Stats row 1 (3 columns between big < > buttons: ODO / TRIP / AVG, plus page 3 stats)
        float row1H = statsH * 0.5f;
        float row2H = statsH - row1H;
        float baseY = r.bottom - statsH;
        float navBtnW = dp(30);
        float navBtnH = Math.min(dp(36), row1H * 0.80f);
        float navY = baseY + (row1H - navBtnH) / 2f;
        statsNavPrevRect.set(r.left + dp(6), navY, r.left + dp(6) + navBtnW, navY + navBtnH);
        statsNavNextRect.set(r.right - dp(6) - navBtnW, navY, r.right - dp(6), navY + navBtnH);

        float statsLeft = statsNavPrevRect.right + dp(4);
        float statsRight = statsNavNextRect.left - dp(4);
        float colW = (statsRight - statsLeft) / 3f;
        float avgMileage = trip.avgMileageKmpl();
        if (avgMileage <= 0f) avgMileage = mileage;
        String avg = avgMileage > 0f ? String.format(Locale.US, "%.1f km/l", avgMileage) : "--";
        float tank = Prefs.flt(c, Prefs.CAR_TANK_L, 0f);
        if (tank <= 0f) tank = preset.tankL;
        float fuel = Prefs.flt(c, Prefs.CAR_FUEL_L, 0f);
        // Distance to empty uses all fuel left, including reserve, so low fuel still shows real km
        float rangeKm = (avgMileage > 0f && fuel > 0f) ? (avgMileage * fuel) : 0f;
        String range = rangeKm > 0f ? fmtKm(rangeKm, mph) : "--";

        if (statsPage == 3) {
            tripStatRect.setEmpty();
            drawStat(cv, statsLeft + colW * 0.5f, baseY, colW, row1H, "7 DAYS", fmtKm(trip.last7DaysKm(), mph), fg, sub);
            String maxTxt = trip.maxKmh() > 0f ? Math.round(mph ? trip.maxKmh() * 0.621371f : trip.maxKmh()) + (mph ? " mph" : " km/h") : "--";
            drawStat(cv, statsLeft + colW * 1.5f, baseY, colW, row1H, "MAX SPD", maxTxt, fg, sub);
            drawStat(cv, statsLeft + colW * 2.5f, baseY, colW, row1H, "DRIVE", trip.driveMinutes() + " min", fg, sub);
        } else {
            String tripLabel = statsPage == 1 ? "TRIP B" : (statsPage == 2 ? "DAILY" : "TRIP A");
            float tripVal = statsPage == 1 ? trip.tripBKm() : (statsPage == 2 ? trip.todayKm() : trip.tripAKm());
            drawStat(cv, statsLeft + colW * 0.5f, baseY, colW, row1H, "ODO", fmtKm(trip.odoKm(), mph), fg, sub);
            drawStat(cv, statsLeft + colW * 1.5f, baseY, colW, row1H, tripLabel, fmtKm(tripVal, mph), fg, sub);
            if (statsPage == 0 || statsPage == 1) {
                tripStatRect.set(statsLeft + colW, baseY, statsLeft + colW * 2f, baseY + row1H);
            } else {
                tripStatRect.setEmpty();
            }
            drawStat(cv, statsLeft + colW * 2.5f, baseY, colW, row1H, "AVG", avg, fg, sub);
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(night ? 0x33FFFFFF : 0x18000000);
        cv.drawRoundRect(statsNavPrevRect, dp(8), dp(8), paint);
        cv.drawRoundRect(statsNavNextRect, dp(8), dp(8), paint);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(16));
        text.setColor(accent);
        cv.drawText("\u2039", statsNavPrevRect.centerX(), statsNavPrevRect.centerY() + dp(5.5f), text);
        cv.drawText("\u203A", statsNavNextRect.centerX(), statsNavNextRect.centerY() + dp(5.5f), text);

        // Divider between stat rows
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(divider);
        cv.drawRect(r.left + dp(10), baseY + row1H, r.right - dp(10), baseY + row1H + dp(1), paint);

        // Stats row 2: MILEAGE | RANGE | FUEL
        float row2Top = baseY + row1H + dp(1);
        float col2W = (r.width() - dp(16)) / 3f;
        float instMileage = trip.instantMileageKmpl(speedKmh);
        String mileageTxt = instMileage > 0f
                ? String.format(Locale.US, "%.1f km/l", instMileage)
                : (avgMileage > 0f ? String.format(Locale.US, "%.1f km/l", avgMileage) : "-- km/l");
        drawStat(cv, r.left + dp(8) + col2W * 0.5f, row2Top, col2W, row2H, "MILEAGE", mileageTxt, fg, sub);
        drawStat(cv, r.left + dp(8) + col2W * 1.5f, row2Top, col2W, row2H, "RANGE", range, fg, sub);

        String fuelTxt = fuel > 0f
                ? String.format(Locale.US, "%.1f / %.0f L", fuel, tank > 0f ? tank : 0f)
                : (tank > 0f ? String.format(Locale.US, "-- / %.0f L", tank) : "-- L");
        float fuelCx = r.left + dp(8) + col2W * 2.5f;
        fuelStatRect.set(r.left + dp(8) + col2W * 2f, row2Top, r.right - dp(8), r.bottom);
        drawStat(cv, fuelCx, row2Top, col2W, row2H, "FUEL", fuelTxt, fg, sub);
        float barW = col2W - dp(16);
        float barH = dp(6);
        float barLeft = fuelCx - barW / 2f;
        float barTop = row2Top + row2H * 0.78f;
        tmpRect.set(barLeft, barTop, barLeft + barW, barTop + barH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(night ? 0xFF3A3A3C : 0xFFD1D1D6);
        cv.drawRoundRect(tmpRect, barH / 2f, barH / 2f, paint);
        float fuelFrac = (tank > 0f && fuel > 0f) ? Math.max(0f, Math.min(1f, fuel / tank)) : 0f;
        if (fuelFrac > 0f) {
            tmpRect.set(barLeft, barTop,
                    barLeft + Math.max(barH, barW * fuelFrac), barTop + barH);
            paint.setColor(fuelFrac <= 0.15f ? warn : accent);
            cv.drawRoundRect(tmpRect, barH / 2f, barH / 2f, paint);
        }

        // Top band drawn last: car name can never be hidden under the speedometer
        drawTopBand(cv, r, pad, greet, tStr, shownName, cx, fg, sub, accent);

        return inIntro();
    }

    private void drawTopBand(Canvas cv, RectF r, float pad, String greet, String clock,
                             String carName, float cx, int fg, int sub, int accent) {
        text.setTypeface(medFace);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(dp(11));
        text.setColor(sub);
        cv.drawText(greet, r.left + pad, r.top + dp(14), text);

        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(fg);
        text.setTypeface(boldFace);
        cv.drawText(clock, r.right - pad, r.top + dp(14), text);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(Math.min(dp(24), r.width() * 0.072f));
        text.setColor(accent);
        cv.drawText(carName, cx, r.top + dp(48), text);
    }

    private void drawGearIndicator(Canvas cv, float cx, float speedoBottom, float statsTop, float speedKmh, boolean driving,
                                   int fg, int sub, int accent, int warn, int speedLimit, boolean overspeed,
                                   int divider, String mcuGear, boolean gearVoiceOn) {
        float areaBottom = statsTop - dp(4);
        float areaTop = statsTop - dp(42);
        float boxH = Math.min(dp(36), Math.max(dp(30), areaBottom - areaTop));
        float boxW = dp(132);
        float by = areaBottom - boxH;
        gearBox.set(cx - boxW / 2f, by, cx + boxW / 2f, by + boxH);

        // Swift 5-speed manual: R, N, 1..5 (no 6th gear)
        String gear;
        int g = 0;
        float s = Math.max(0f, speedKmh);
        String mg = mcuGear == null ? "" : mcuGear.trim().toUpperCase(Locale.US);
        if ("R".equals(mg)) {
            gear = "R";
        } else if ("N".equals(mg) || "P".equals(mg)) {
            gear = "N";
        } else if (mg.length() == 1 && mg.charAt(0) >= '1' && mg.charAt(0) <= '5') {
            gear = mg;
            g = mg.charAt(0) - '0';
        } else if (!driving || s < 1f) {
            gear = "N";
        } else if (s < 12f) { gear = "1"; g = 1; }
        else if (s < 25f) { gear = "2"; g = 2; }
        else if (s < 42f) { gear = "3"; g = 3; }
        else if (s < 65f) { gear = "4"; g = 4; }
        else { gear = "5"; g = 5; }

        // Shift cues follow the direction of speed change (not absolute speed alone):
        // upshift arrow only while accelerating near the shift point, downshift only while braking.
        boolean up = g > 0 && g < 5 && speedTrend > 1.5f
                && s >= (g == 1 ? 10f : g == 2 ? 22f : g == 3 ? 38f : 60f);
        boolean down = g > 1 && speedTrend < -1.5f
                && s <= (g == 2 ? 13f : g == 3 ? 26f : g == 4 ? 43f : 66f);

        // background box
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(overspeed ? 0x33FF453A : 0x2A0A84FF);
        cv.drawRoundRect(gearBox, dp(8), dp(8), paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.8f));
        stroke.setColor(overspeed ? warn : ((up || down) ? accent : 0xFF8E8E93));
        cv.drawRoundRect(gearBox, dp(8), dp(8), stroke);

        // speed limit warning ON TOP of gear indicator
        if (overspeed && speedLimit > 0) {
            boolean blink = ((System.currentTimeMillis() / 500) % 2) == 0;
            int wc = blink ? warn : 0xFFFF6961;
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
        text.setColor(overspeed ? warn : ("R".equals(gear) ? warn : ("N".equals(gear) ? fg : accent)));
        cv.drawText(gear, gearBox.left + boxW * 0.33f, by + boxH * 0.72f, text);

        // Small gear-voice toggle inside the gear indicator (right side)
        float pillW = dp(42);
        float pillH = dp(18);
        float px = gearBox.right - pillW - dp(8);
        float py = gearBox.centerY() - pillH / 2f - dp(4);
        gearVoiceRect.set(px, py, px + pillW, py + pillH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(gearVoiceOn ? 0x6634C759 : 0x333C3C43);
        cv.drawRoundRect(gearVoiceRect, pillH / 2f, pillH / 2f, paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1f));
        stroke.setColor(gearVoiceOn ? 0xFF34C759 : 0xFF8E8E93);
        cv.drawRoundRect(gearVoiceRect, pillH / 2f, pillH / 2f, stroke);
        float knobR = pillH * 0.36f;
        float knobCx = gearVoiceOn ? (gearVoiceRect.right - knobR - dp(3)) : (gearVoiceRect.left + knobR + dp(3));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(gearVoiceOn ? 0xFF34C759 : 0xFFB0B0B5);
        cv.drawCircle(knobCx, gearVoiceRect.centerY(), knobR, paint);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(7f));
        text.setColor(gearVoiceOn ? 0xFF34C759 : sub);
        cv.drawText("VOICE", gearVoiceRect.centerX(), gearVoiceRect.bottom + dp(8), text);

        // Correct shift icons: green UP arrow on the right, red DOWN arrow on the left
        paint.setStyle(Paint.Style.FILL);
        float ay = gearBox.centerY();
        if (up) {
            float ax = gearBox.right + dp(16);
            paint.setColor(0xFF34C759);
            cv.drawRect(ax - dp(2.5f), ay + dp(1), ax + dp(2.5f), ay + dp(10), paint);
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(ax, ay - dp(11));
            tri.lineTo(ax - dp(8), ay + dp(1));
            tri.lineTo(ax + dp(8), ay + dp(1));
            tri.close();
            cv.drawPath(tri, paint);
        }
        if (down) {
            float ax = gearBox.left - dp(16);
            paint.setColor(warn);
            cv.drawRect(ax - dp(2.5f), ay - dp(10), ax + dp(2.5f), ay - dp(1), paint);
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(ax, ay + dp(11));
            tri.lineTo(ax - dp(8), ay - dp(1));
            tri.lineTo(ax + dp(8), ay - dp(1));
            tri.close();
            cv.drawPath(tri, paint);
        }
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

    private void drawWarnings(Canvas cv, float cx, float cy, float radius, int fg, int warn, float introT) {
        float alpha;
        float warnT = Math.min(1f, introT * (INTRO_MS / (float) WARNING_MS));
        if (warnT < 0.1f) alpha = warnT / 0.1f;
        else if (warnT > 0.82f) alpha = Math.max(0f, 1f - (warnT - 0.82f) / 0.18f);
        else alpha = 1f;
        int a = (int) (alpha * 255);

        // Telltale row inside the speedometer, below the digital speed and unit
        float y = cy + radius * 0.84f;
        float icon = Math.min(dp(10), radius * 0.09f);
        float gap = Math.min(dp(28), radius * 0.25f);
        float sx = cx - gap;

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        stroke.setStrokeWidth(dp(1.8f));
        cv.drawCircle(sx - gap, y, icon * 0.35f, stroke);
        cv.drawLine(sx - gap - icon * 0.7f, y + icon * 0.1f, sx - gap + icon * 0.7f, y - icon * 0.4f, stroke);
        cv.drawLine(sx - gap + icon * 0.2f, y - icon * 0.8f, sx - gap + icon * 0.2f, y + icon * 0.8f, stroke);

        stroke.setColor((a << 24) | (0xFF0A84FF));
        tmpRect.set(sx - icon * 0.7f, y - icon * 0.8f, sx + icon * 0.7f, y + icon * 0.8f);
        cv.drawRoundRect(tmpRect, dp(2), dp(2), stroke);
        cv.drawLine(sx + icon * 0.1f, y, sx + icon * 0.45f, y, stroke);

        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        tmpRect.set(sx + gap - icon * 0.55f, y - icon * 0.75f, sx + gap + icon * 0.25f, y + icon * 0.8f);
        cv.drawRoundRect(tmpRect, dp(1.5f), dp(1.5f), stroke);
        cv.drawLine(sx + gap + icon * 0.25f, y - icon * 0.35f, sx + gap + icon * 0.65f, y - icon * 0.05f, stroke);
        cv.drawLine(sx + gap + icon * 0.65f, y - icon * 0.05f, sx + gap + icon * 0.65f, y + icon * 0.55f, stroke);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(10));
        text.setColor((a << 24) | (fg & 0x00FFFFFF));
        cv.drawText("CHECK", cx, y + icon * 1.5f, text);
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

}
