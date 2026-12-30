package com.carlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Curved multi-ring dot-matrix gauge card:
 * - Parked: displays the car silhouette inside the dot arc, big clock + date below, and today / 7-day / total km row.
 * - Driving: smoothly replaces the car with the live speed readout (red above limit) and trip stats row.
 */
final class CarGauge {
    private static final long INTRO_MS = 2800;
    private final Context c;
    private final CarArt art;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface boldFace = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface medFace = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    private final SimpleDateFormat time24 = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat time12 = new SimpleDateFormat("h:mm", Locale.getDefault());
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault());
    private final Date now = new Date();
    private final RectF carDst = new RectF();
    private final String[] vals = new String[3];
    private final String[] lbls = new String[3];
    private Bitmap arcCache;
    private String arcCacheKey = "";
    private long introStart;

    void release() {
        if (arcCache != null) { arcCache.recycle(); arcCache = null; arcCacheKey = ""; }
    }

    CarGauge(Context c) {
        this.c = c.getApplicationContext();
        this.art = new CarArt(c);
    }

    void startIntro(boolean enabled) {
        introStart = enabled ? System.currentTimeMillis() : 0;
    }

    void skipIntro() { introStart = 0; }
    boolean inIntro() { return introStart > 0 && System.currentTimeMillis() - introStart < INTRO_MS; }

    private float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }

    boolean draw(Canvas cv, RectF r, float speedKmh, int limit, boolean mph,
                 boolean night, TripTracker trip, String shape, int carColor,
                 int card, int divider, int fg, int sub, int accent, int litDot, int unlitDot, int warn) {
        boolean overspeed = limit > 0 && speedKmh > limit;
        float rad = dp(14);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(card);
        cv.drawRoundRect(r, rad, rad, paint);
        if (overspeed) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setColor(warn);
            cv.drawRoundRect(r, rad, rad, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        float t = inIntro() ? Math.min(1f, (System.currentTimeMillis() - introStart) / (float) INTRO_MS) : 1f;
        float ease = 1f - (1f - t) * (1f - t) * (1f - t);
        boolean driving = speedKmh > 2f;

        // Bottom 3-column stats area
        float statsH = Math.max(dp(56), r.height() * 0.16f);
        float divY = r.bottom - statsH;
        paint.setColor(divider);
        paint.setStrokeWidth(dp(1));
        cv.drawLine(r.left + dp(18), divY, r.right - dp(18), divY, paint);

        // Big clock / date area between arc and stats row
        float clockH = Math.max(dp(64), r.height() * 0.21f);
        float clockTop = divY - clockH;

        // Arc gauge center & radius in upper space
        float arcAreaTop = r.top + dp(18);
        float arcAreaH = clockTop - arcAreaTop;
        float outerR = Math.min((r.width() - dp(32)) * 0.49f, arcAreaH * 0.72f);
        float cx = r.centerX();
        float cy = arcAreaTop + arcAreaH * 0.62f;
        if (outerR < dp(48)) outerR = dp(48);

        // Progress ratio along arc: speed fraction while driving, subtle sweep on intro
        float maxSpeed = mph ? 100f : 160f;
        float shownSpeed = mph ? speedKmh * 0.621371f : speedKmh;
        float fillFrac;
        if (driving) {
            fillFrac = Math.max(0.06f, Math.min(1f, shownSpeed / maxSpeed));
        } else if (inIntro()) {
            fillFrac = ease * 0.62f;
        } else {
            // Parked in clock mode: all unlit in light mode, subtle lit arc in dark mode
            fillFrac = night ? 0.58f : -0.01f;
        }

        // Cache the 260-dot matrix arc into a small offscreen bitmap so onDraw does 1 blit instead of 260 circles
        int rings = 5;
        int cols = 52;
        float startDeg = 160f;
        float sweepDeg = 220f;
        float ringGap = Math.max(dp(4.2f), outerR * 0.052f);
        float dotR = Math.max(dp(1.25f), outerR * 0.0145f);
        int litCols = Math.round(fillFrac * (cols - 1));
        int arcW = Math.max(16, (int) Math.ceil((outerR + dotR + 2) * 2));
        int arcH = Math.max(16, (int) Math.ceil(outerR + dotR + outerR * 0.42f + 2));
        int activeDotColor = overspeed ? warn : litDot;
        String key = arcW + "|" + arcH + "|" + litCols + "|" + activeDotColor + "|" + unlitDot;
        if (arcCache == null || !key.equals(arcCacheKey)) {
            if (arcCache != null && (arcCache.getWidth() != arcW || arcCache.getHeight() != arcH)) {
                arcCache.recycle();
                arcCache = null;
            }
            if (arcCache == null) arcCache = Bitmap.createBitmap(arcW, arcH, Bitmap.Config.ARGB_8888);
            else arcCache.eraseColor(0);
            arcCacheKey = key;
            Canvas acv = new Canvas(arcCache);
            float acx = arcW / 2f;
            float acy = outerR + dotR + 1;
            for (int col = 0; col < cols; col++) {
                float frac = col / (float) (cols - 1);
                double ang = Math.toRadians(startDeg + sweepDeg * frac);
                float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
                boolean lit = frac <= fillFrac;
                paint.setColor(lit ? activeDotColor : unlitDot);
                for (int ring = 0; ring < rings; ring++) {
                    float rr = outerR - ring * ringGap;
                    acv.drawCircle(acx + cos * rr, acy + sin * rr, dotR, paint);
                }
            }
        }
        cv.drawBitmap(arcCache, cx - arcW / 2f, cy - (outerR + dotR + 1), paint);

        // Inner content: car silhouette when parked, big speed readout when driving
        float innerR = outerR - rings * ringGap;
        if (!driving || inIntro()) {
            float carAlpha = driving ? (1f - ease) : 1f;
            if (carAlpha > 0.02f) {
                Bitmap b = art.get(shape, carColor, night);
                float maxW = innerR * 1.92f;
                float maxH = innerR * 1.16f;
                float scale = Math.min(maxW / b.getWidth(), maxH / b.getHeight());
                float dw = b.getWidth() * scale, dh = b.getHeight() * scale;
                float slide = inIntro() ? (1f - ease) * (r.width() * 0.7f) : 0f;
                float bx = cx - dw / 2f + slide;
                float by = cy - dh * 0.54f;
                carDst.set(bx, by, bx + dw, by + dh);
                paint.setAlpha((int) (255 * carAlpha));
                cv.drawBitmap(b, null, carDst, paint);
                paint.setAlpha(255);
            }
        }

        if (driving) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(Math.min(dp(82), innerR * 1.05f));
            text.setColor(overspeed ? warn : fg);
            cv.drawText(String.valueOf(Math.round(shownSpeed)), cx, cy + innerR * 0.14f, text);
            text.setTypeface(medFace);
            text.setTextSize(Math.max(dp(13), innerR * 0.21f));
            text.setColor(fg);
            cv.drawText(mph ? "mph" : "km/h", cx, cy + innerR * 0.44f, text);
        }

        // Clock & date readout below arc (matches 5-no-fuel-log.png)
        long clockMs = System.currentTimeMillis();
        boolean gpsClock = Prefs.bool(c, Prefs.GPS_CLOCK, false) && trip.hasFix() && trip.locationTime() > 0;
        if (gpsClock) clockMs = trip.locationTime();
        now.setTime(clockMs);
        String tStr = (Prefs.bool(c, Prefs.CLOCK_24, true) ? time24 : time12).format(now);
        String dStr = dateFmt.format(now);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(Math.min(dp(56), clockH * 0.56f));
        text.setColor(fg);
        cv.drawText(tStr, cx, clockTop + clockH * 0.54f, text);
        text.setTypeface(medFace);
        text.setTextSize(Math.max(dp(13), clockH * 0.20f));
        text.setColor(sub);
        cv.drawText(dStr, cx, clockTop + clockH * 0.84f, text);

        // Bottom 3-column stats row
        float colW = (r.width() - dp(24)) / 3f;
        float valY = divY + statsH * 0.48f;
        float lblY = divY + statsH * 0.78f;
        float valSize = Math.max(dp(16), Math.min(dp(22), statsH * 0.34f));
        float lblSize = Math.max(dp(11), Math.min(dp(12.5f), statsH * 0.19f));

        if (driving) {
            float unit = mph ? 0.621371f : 1f;
            String uDist = mph ? "mi" : "km";
            String uSpd = mph ? "mph" : "km/h";
            vals[0] = String.format(Locale.US, "%.1f %s", trip.tripKm() * unit, uDist);
            vals[1] = trip.driveMinutes() + " min";
            vals[2] = Math.round(trip.avgKmh() * unit) + " " + uSpd;
            lbls[0] = "this trip";
            lbls[1] = "time";
            lbls[2] = "avg speed";
        } else {
            float unit = mph ? 0.621371f : 1f;
            String uDist = mph ? "mi" : "km";
            vals[0] = fmtKm(trip.todayKm() * unit, uDist);
            vals[1] = fmtKm(trip.last7DaysKm() * unit, uDist);
            vals[2] = fmtKm(trip.totalKm() * unit, uDist);
            lbls[0] = "today";
            lbls[1] = "last 7 days";
            lbls[2] = "since installed";
        }

        for (int i = 0; i < 3; i++) {
            float x = r.left + dp(12) + colW * (i + 0.5f);
            text.setTypeface(boldFace);
            text.setTextSize(valSize);
            text.setColor(fg);
            cv.drawText(vals[i], x, valY, text);
            text.setTypeface(medFace);
            text.setTextSize(lblSize);
            text.setColor(sub);
            cv.drawText(lbls[i], x, lblY, text);
        }

        return inIntro();
    }

    private static String fmtKm(float val, String unit) {
        if (val < 0.05f) return "0 " + unit;
        if (val < 10f) return String.format(Locale.US, "%.1f %s", val, unit);
        return Math.round(val) + " " + unit;
    }
}
