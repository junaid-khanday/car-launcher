package com.carlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.List;
import java.util.Locale;

/**
 * Tesla-style left driving pane (pure Canvas, zero bitmaps/assets):
 * - Gear row (R N 1 2 3 4 5) + gear-voice toggle on top, like Tesla's PRND row.
 * - Giant digital speed, unit, speed limit sign and live road name.
 * - The real OSM road ahead in true perspective with a rear-view Swift driving on it.
 * - Energy row (range, fuel bar, refuel) + paged trip card.
 */
final class CarGauge {
    private static final long INTRO_MS = 3200;
    private static final long WARNING_MS = 2600;
    private static final String[] GEARS = {"R", "N", "1", "2", "3", "4", "5"};
    private static final int TESLA_RED = 0xFFE82127;
    private static final int TESLA_BLUE = 0xFF3E6AE1;
    private static final int TESLA_GREEN = 0xFF30D158;

    private final Context c;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface boldFace = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);
    private final Typeface medFace = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    private final Path tri = new Path();
    private final RectF gearBox = new RectF();
    private final RectF gearVoiceRect = new RectF();
    private final RectF limitRect = new RectF();
    private final RectF statsNavPrevRect = new RectF();
    private final RectF statsNavNextRect = new RectF();
    private final RectF tripStatRect = new RectF();
    private final RectF fuelStatRect = new RectF();
    private final RectF energyRect = new RectF();
    private boolean tripOpen;
    private final RectF tmpRect = new RectF();

    private Shader wayFade;
    private String wayFadeKey = "";
    private Shader horizonFade;
    private String horizonFadeKey = "";
    private final Path roadPath = new Path();
    private final Path carPath = new Path();
    // Perspective camera behind and above the car (metres -> pixels)
    private float near = -4.5f; // road shown behind the rear wheels
    private static final float FAR = 170f, CAR_W = 1.74f;
    private float camBack = 8f; // metres from the eye to the car: further back when a rear camera sees what is behind
    private float camF, camH, camX, horizonY;
    private float[] ptR = new float[64], ptA = new float[64];
    // Car pose smoothed between 1 Hz GPS fixes; shared with the map pane
    private double shownLat, shownLon;
    private boolean poseInit;
    private double rawLat, rawLon;
    private static final float NOSE_M = 4.6f; // blue way starts at the front bumper, not under the rear wheels
    private final double[] onRoute = new double[3];
    private RoadMapClient.Snap snap;
    // Blue way ahead of the car
    private static final int WAY_MAX = 48;
    private final double[] wayLat = new double[WAY_MAX], wayLon = new double[WAY_MAX];
    private final float[] wayR = new float[WAY_MAX], wayA = new float[WAY_MAX];
    private int statsPage;
    private long introStart;
    private float shownSpeedKmh;
    private long lastDrawMs;
    private float roadPhase;
    // The road as the camera sees it, eased between pictures
    private RoadCamera camera;
    private final RoadCamera.View seen = new RoadCamera.View();
    private final float[] otherX = new float[RoadVision.MAX_CARS], otherZ = new float[RoadVision.MAX_CARS];
    private final boolean[] hadCar = new boolean[RoadVision.MAX_CARS];
    private float seenBend, seenLeft, seenRight;
    private boolean real; // the live surroundings of a 360 camera in place of the drawn road
    private final RectF realTo = new RectF();
    private float baseHalf = 3.6f, baseLane = 1.7f; // the map road: half its width, and its middle right of the car
    private float moreL, moreR, liveS, lostS;       // seconds of proof for further lanes, of good and of missing pictures
    private boolean laneL, laneR;
    private static final float EYE = 3.6f;          // the camera looks from the nose, the drawn car starts at its rear wheels
    private boolean seeing;
    private float smoothHeadingDeg;
    private boolean headingInit;
    private float lastTrendSpeed = -1f, speedTrend, lastTrendMs;

    CarGauge(Context c) {
        this.c = c.getApplicationContext();
        this.statsPage = Math.max(0, Math.min(3, Prefs.integer(this.c, "odo_stats_page", 0)));
        this.tripOpen = Prefs.bool(this.c, "trip_card_open", false);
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
    void setCamera(RoadCamera cam) { camera = cam; }

    double shownLat() { return shownLat; }
    double shownLon() { return shownLon; }
    float headingDeg() { return smoothHeadingDeg; }

    RectF gearVoiceRect() { return gearVoiceRect; }
    RectF limitRect() { return limitRect; }
    RectF statsNavPrevRect() { return statsNavPrevRect; }
    RectF statsNavNextRect() { return statsNavNextRect; }
    RectF tripStatRect() { return tripStatRect; }
    RectF fuelStatRect() { return fuelStatRect; }
    RectF energyRect() { return energyRect; }
    void toggleTripCard() {
        tripOpen = !tripOpen;
        Prefs.setBool(c, "trip_card_open", tripOpen);
    }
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
                 boolean night, TripTracker trip,
                 int card, int divider, int fg, int sub, int accent, int litDot, int unlitDot, int warn,
                 boolean routeActive, float bearingDeg, String mcuGear, boolean gearVoiceOn) {

        String model = Prefs.str(c, Prefs.CAR_MODEL, "swift");
        float mileage = Prefs.flt(c, Prefs.CAR_MILEAGE, 0f);
        CarPresets.Preset preset = CarPresets.get(model);
        if (mileage <= 0f) mileage = preset.mileageKmpl;

        int panelBg = night ? 0xFF101114 : 0xFFFFFFFF;
        int softBg = night ? 0xFF1C1C20 : 0xFFF2F2F5;
        int redCol = TESLA_RED;
        int blueCol = TESLA_BLUE;

        // Seamless Tesla left driving pane + subtle hairline border on right
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(panelBg);
        cv.drawRect(r, paint);
        paint.setColor(divider);
        cv.drawRect(r.right - dp(1), r.top, r.right, r.bottom, paint);

        long nowMs = System.currentTimeMillis();
        float frameDt = lastDrawMs <= 0 ? 0.05f : Math.max(0.016f, Math.min(0.3f, (nowMs - lastDrawMs) / 1000f));
        lastDrawMs = nowMs;
        float introT = inIntro() ? Math.min(1f, (nowMs - introStart) / (float) INTRO_MS) : 1f;

        // Smooth speed needle/digit response (brief intro sweep when enabled)
        float target = speedKmh;
        if (inIntro()) {
            float sweep;
            if (introT < 0.45f) sweep = (introT / 0.45f) * 80f;
            else if (introT < 0.8f) sweep = 80f * (1f - ((introT - 0.45f) / 0.35f));
            else sweep = target * ((introT - 0.8f) / 0.2f);
            target = Math.max(target, sweep);
        }
        float maxStep = 160f * frameDt;
        float delta = target - shownSpeedKmh;
        if (Math.abs(delta) > maxStep) delta = Math.signum(delta) * maxStep;
        shownSpeedKmh += delta;
        if (Math.abs(target - shownSpeedKmh) < 0.3f) shownSpeedKmh = target;
        if (shownSpeedKmh < 0f) shownSpeedKmh = 0f;
        // Follows the number on screen, so digits and warning colour always agree
        boolean overspeed = limit > 0 && !inIntro() && Math.round(shownSpeedKmh) > limit;

        boolean driving = speedKmh > 1.5f || shownSpeedKmh > 2f;
        if (driving) {
            roadPhase = (roadPhase + speedKmh / 3.6f * frameDt) % 750f;
        }

        // Speed trend for subtle shift up/down cues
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

        // Determine active gear
        String gear;
        int g = 0;
        float s = Math.max(0f, shownSpeedKmh);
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

        boolean up = g > 0 && g < 5 && speedTrend > 1.5f
                && s >= (g == 1 ? 10f : g == 2 ? 22f : g == 3 ? 38f : 60f);
        boolean down = g > 1 && speedTrend < -1.5f
                && s <= (g == 2 ? 13f : g == 3 ? 26f : g == 4 ? 43f : 66f);

        float pad = dp(16);
        float cx = r.centerX();
        // Range + fuel always show; the odometer / trip card folds away underneath
        float statsH = tripOpen ? Math.max(dp(118), r.height() * 0.215f) : dp(50);
        float statsTop = r.bottom - statsH;
        float gearH = dp(36);

        // 1. Gear row + VOICE toggle
        drawGearStrip(cv, r, pad, r.top + dp(6), gearH, gear, up, down, overspeed, night, fg, sub, softBg, divider, redCol, blueCol, gearVoiceOn);

        // Car name + driving state
        String stateTxt = overspeed ? "OVER LIMIT" : ("R".equals(gear) ? "REVERSE" : (driving ? "DRIVE" : "PARK"));
        int stateCol = overspeed || "R".equals(gear) ? redCol : (driving ? blueCol : sub);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(medFace);
        text.setTextSize(dp(10.5f));
        text.setColor(sub);
        String carName = CarPresets.displayName(c);
        int fit = text.breakText(carName, true, dp(84), null);
        cv.drawText(fit < carName.length() ? carName.substring(0, Math.max(1, fit - 1)) + "…" : carName,
                r.left + pad, r.top + dp(64), text);
        text.setTypeface(boldFace);
        text.setTextSize(dp(11));
        text.setColor(stateCol);
        cv.drawText(stateTxt, r.left + pad, r.top + dp(80), text);

        // 2. Giant Tesla Digital Speed + Unit + Red-Ring Speed Limit Sign
        float shownDial = mph ? (shownSpeedKmh * 0.621371f) : shownSpeedKmh;
        String speedStr = String.valueOf(Math.round(shownDial));
        float speedFont = Math.min(dp(84), r.height() * 0.165f);
        float speedBaseY = r.top + dp(42) + speedFont * 0.86f;

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(speedFont);
        text.setColor(overspeed ? redCol : fg);
        cv.drawText(speedStr, cx, speedBaseY, text);

        // Red-ring Speed Limit Sign positioned cleanly in top-right next to speed
        // Always visible; tap switches the warnings on or off
        boolean limitOn = Prefs.bool(c, Prefs.SPEED_LIMIT_ON, true);
        int signLimit = Prefs.knownSpeedLimit(c);
        {
            float signR = dp(21);
            float signCx = r.right - pad - signR - dp(2);
            float signCy = speedBaseY - speedFont * 0.42f;
            limitRect.set(signCx - dp(28), signCy - dp(28), signCx + dp(28), signCy + dp(36));
            boolean blink = overspeed && ((nowMs / 500) % 2) == 0;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(!limitOn ? softBg : (blink ? 0xFFFFEBEC : 0xFFFFFFFF));
            cv.drawCircle(signCx, signCy, signR, paint);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(4.2f));
            int offCol = night ? 0xFF5A5D66 : 0xFFB4B7BF;
            stroke.setColor(limitOn ? redCol : offCol);
            cv.drawCircle(signCx, signCy, signR - dp(2.1f), stroke);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(boldFace);
            text.setTextSize(dp(15f));
            text.setColor(limitOn ? 0xFF111113 : sub);
            cv.drawText(signLimit > 0 ? String.valueOf(signLimit) : "--", signCx, signCy + dp(5.5f), text);
            if (!limitOn) {
                text.setTextSize(dp(9.5f));
                cv.drawText("OFF", signCx, signCy + signR + dp(12), text);
            }
        }

        // Unit label under speed
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(medFace);
        text.setTextSize(dp(12.5f));
        text.setColor(overspeed ? redCol : sub);
        cv.drawText(mph ? "mph" : "km/h", cx, speedBaseY + dp(16), text);

        // Live road name below km/h (highlighted in Tesla Red when overspeed!)
        float roadLabelY = speedBaseY + dp(34);
        String roadName = Prefs.bool(c, Prefs.AUTO_SPEED_LIMIT, true)
                ? Prefs.str(c, Prefs.ROAD_NAME, "").trim() : "";
        // The mapped road under the car beats the slower reverse-geocoded name
        if (snap != null && !snap.road.name.isEmpty() && Prefs.bool(c, Prefs.AUTO_SPEED_LIMIT, true)) roadName = snap.road.name;
        if (!roadName.isEmpty()) {
            if (roadName.length() > 30) roadName = roadName.substring(0, 29) + "…";
            if (trafficLevel >= 0) roadName += " · " + TrafficClient.label(trafficLevel);
            text.setTypeface(overspeed ? boldFace : medFace);
            text.setTextSize(dp(11.5f));
            text.setColor(overspeed ? redCol : sub);
            cv.drawText(roadName, cx, roadLabelY, text);
        }

        // 3. The real road ahead in perspective with the car on it
        float laneTop = roadLabelY + dp(8);
        float laneBot = statsTop - dp(10);
        updatePose(trip, bearingDeg, driving ? frameDt : 1f); // parked frames are rare: settle at once
        readCamera(driving ? frameDt : 1f, speedKmh, "R".equals(gear), routeActive);
        drawRoadScene(cv, r, cx, laneTop, laneBot, night, overspeed, routeActive, redCol, blueCol, panelBg, speedKmh > 1.5f && !"R".equals(gear) && !RouteClient.wrongWay()); // blue way only while moving, and never away from the destination
        float carBase = horizonY + camF * camH / camBack;
        boolean braking = speedTrend < -1.5f || !driving;
        drawSwiftRear(cv, real ? camX : cx, carBase, camF * CAR_W / camBack, night, braking, "R".equals(gear), redCol);
        if (seeing && !real) {
            cv.save();
            cv.clipRect(r.left, laneTop, r.right - dp(1), laneBot);
            drawBehind(cv, night, frameDt);
            cv.restore();
        }

        // Centered startup CHECK telltale lights
        if (inWarning()) {
            drawWarnings(cv, cx, (laneTop + laneBot) / 2f, fg, redCol, introT);
        }

        // 5. Fuel / Range Progress Bar above stats
        float tank = Prefs.flt(c, Prefs.CAR_TANK_L, 0f);
        if (tank <= 0f) tank = preset.tankL;
        float fuel = Prefs.flt(c, Prefs.CAR_FUEL_L, 0f);
        float fuelFrac = (tank > 0f && fuel > 0f) ? Math.max(0f, Math.min(1f, fuel / tank)) : 0f;
        boolean lowFuel = tank > 0f && fuel > 0f && (fuel <= 4.5f || fuelFrac <= 0.15f);

        float avgMileage = trip.avgMileageKmpl();
        if (avgMileage <= 0f) avgMileage = mileage;
        float rangeKm = (avgMileage > 0f && fuel > 0f) ? (avgMileage * fuel) : 0f;
        float instMileage = trip.instantMileageKmpl(speedKmh);
        if (instMileage <= 0f) instMileage = avgMileage;
        float left = r.left + pad, right = r.right - pad;

        // Energy row: pump + range on the left, litres and refuel button on the right (tap + = refuel, tap the row = show / hide trips)
        int energyCol = lowFuel ? redCol : TESLA_GREEN;
        float lineY = statsTop + dp(19);
        drawPump(cv, left + dp(6), lineY - dp(6), dp(14), lowFuel ? redCol : sub);
        text.setTextAlign(Paint.Align.LEFT);
        drawValue(cv, rangeKm > 0f ? fmtKm(rangeKm, mph) : "--", left + dp(20), lineY, dp(19), dp(120), lowFuel ? redCol : fg, sub);
        float plusR = dp(11), plusX = right - plusR, plusY = lineY - dp(6);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(blueCol);
        cv.drawCircle(plusX, plusY, plusR, paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2));
        stroke.setColor(0xFFFFFFFF);
        cv.drawLine(plusX - dp(5), plusY, plusX + dp(5), plusY, stroke);
        cv.drawLine(plusX, plusY - dp(5), plusX, plusY + dp(5), stroke);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTypeface(medFace);
        text.setTextSize(dp(12.5f));
        text.setColor(lowFuel ? redCol : sub);
        cv.drawText(String.format(Locale.US, fuel > 0f ? "%.1f / %.0f L" : "-- / %2$.0f L", fuel, tank),
                plusX - plusR - dp(9), lineY - dp(1), text);

        float barH = dp(6), barTop = statsTop + dp(31);
        tmpRect.set(left, barTop, right, barTop + barH);
        paint.setColor(night ? 0xFF2A2C32 : 0xFFE2E4E8);
        cv.drawRoundRect(tmpRect, barH / 2f, barH / 2f, paint);
        if (fuelFrac > 0f) {
            tmpRect.right = left + Math.max(barH, (right - left) * fuelFrac);
            paint.setColor(energyCol);
            cv.drawRoundRect(tmpRect, barH / 2f, barH / 2f, paint);
        }
        fuelStatRect.set(plusX - dp(26), statsTop - dp(8), r.right, barTop + barH + dp(6));
        energyRect.set(r.left, statsTop - dp(8), fuelStatRect.left, tripOpen ? barTop + barH + dp(4) : r.bottom);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(dp(2));
        stroke.setColor(sub);
        float foldY = lineY - dp(6), foldD = tripOpen ? dp(2.5f) : -dp(2.5f);
        cv.drawLine(cx - dp(6), foldY - foldD, cx, foldY + foldD, stroke);
        cv.drawLine(cx, foldY + foldD, cx + dp(6), foldY - foldD, stroke);
        if (tripOpen) {
            drawTripCard(cv, r, trip, mph, night, avgMileage, instMileage, left, right, cx, barTop + barH + dp(9), fg, sub, blueCol);
        } else {
            statsNavPrevRect.setEmpty();
            statsNavNextRect.setEmpty();
            tripStatRect.setEmpty();
        }

        // Subtle pulsing Tesla Red border around entire driving pane when overspeed
        if (overspeed) {
            boolean blink = ((nowMs / 500) % 2) == 0;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(dp(2.5f));
            stroke.setColor((blink ? 0xE0 : 0x60) << 24 | (redCol & 0x00FFFFFF));
            cv.drawRect(r.left + dp(1.5f), r.top + dp(1.5f), r.right - dp(1.5f), r.bottom - dp(1.5f), stroke);
        }

        return inIntro();
    }

    /** Smooths position/heading between GPS fixes and matches the car to its road. */
    /**
     * Where the car is drawn. GPS gives about one fix a second, so between fixes the car keeps moving at its
     * own speed along the route (or its road), and every correction is blended in instead of jumping.
     */
    private void updatePose(TripTracker trip, float bearingDeg, float dt) {
        if (!trip.hasCoords()) { snap = null; readTraffic(0f); return; }
        double la = trip.latitude(), lo = trip.longitude(), kLon = 111000.0 * Math.max(0.2, Math.cos(Math.toRadians(la)));
        float v = trip.speedKmh() / 3.6f * (trip.reversing() ? -1f : 1f), age = trip.fixAgeS();
        boolean first = !poseInit || dt >= 1f;
        boolean followed = RouteClient.follow(Math.max(0f, v), age, dt, onRoute);
        double baseLat, baseLon;
        float target;
        if (followed) {
            rawLat = baseLat = onRoute[0];
            rawLon = baseLon = onRoute[1];
            target = (float) onRoute[2];
            snap = RoadMapClient.snap(RoadMapClient.roads(), baseLat, baseLon, target, snap == null ? null : snap.road);
        } else {
            target = bearingDeg >= 0f ? bearingDeg : RoadMapClient.fallbackHeadingDeg();
            double b = Math.toRadians(snap != null ? snap.headingDeg : target); // follow the road through bends
            double vn = v * Math.cos(b) / 111000.0, ve = v * Math.sin(b) / kLon;
            double dLat = la + vn * age - rawLat, dLon = lo + ve * age - rawLon;
            boolean far = first || Math.hypot(dLat * 111000.0, dLon * kLon) > 120.0;
            float k = far ? 1f : Math.min(1f, dt * 2f);
            rawLat += (far ? 0 : vn * dt) + dLat * k;
            rawLon += (far ? 0 : ve * dt) + dLon * k;
            snap = RoadMapClient.snap(RoadMapClient.roads(), rawLat, rawLon, target, snap == null ? null : snap.road);
            baseLat = snap != null ? snap.lat : rawLat;
            baseLon = snap != null ? snap.lon : rawLon;
            if (snap != null) target = snap.headingDeg;
        }
        // Glide: move with the car, then close any remaining gap to the road smoothly
        double h = Math.toRadians(target), gLat = baseLat - shownLat, gLon = baseLon - shownLon;
        double gap = Math.hypot(gLat * 111000.0, gLon * kLon);
        if (first || gap > 120.0 || gap < 1.0) {
            shownLat = baseLat;
            shownLon = baseLon;
        } else {
            double mLat = v * dt * Math.cos(h) / 111000.0, mLon = v * dt * Math.sin(h) / kLon;
            float k = Math.min(1f, dt * 4f);
            shownLat += mLat + (gLat - mLat) * k;
            shownLon += mLon + (gLon - mLon) * k;
        }
        poseInit = true;
        readTraffic(trip.speedKmh());
        moveTraffic(Math.max(0f, v), dt);
        if (!headingInit) {
            smoothHeadingDeg = target;
            headingInit = !RoadMapClient.roads().isEmpty();
        } else {
            float diff = ((target - smoothHeadingDeg + 540f) % 360f) - 180f;
            smoothHeadingDeg = (smoothHeadingDeg + diff * Math.min(1f, dt * 4f) + 360f) % 360f;
        }
    }

    // Live traffic, each lane from its own measured speed: the busier it really is, the more cars. Lane 0 is ours,
    // lane 1 the one beside it: oncoming on two-way roads, same direction on one-way roads. No allocation per frame.
    private static final int TRAFFIC_MAX = 6;
    private static final int[] CARS = {0, 1, 3, 6};             // per TrafficClient level
    private static final int[] ONCOMING = {0, 3, 5, 6};
    private static final float[] SPACING = {0f, 40f, 19f, 8.5f}; // metres from car to car
    private final float[][] carD = new float[2][TRAFFIC_MAX];
    private final int[][] carType = new int[2][TRAFFIC_MAX]; // 0 car, 1 van / truck, 2 motorbike
    { java.util.Arrays.fill(carD[0], -99f); java.util.Arrays.fill(carD[1], -99f); }
    private final java.util.Random dice = new java.util.Random();
    private float trafficPhase;
    private int trafficLevel = TrafficClient.NONE, sideLevel = TrafficClient.NONE;
    private boolean sideOncoming;

    /** Oncoming cars keep rolling past while we stand still, so the picture must keep going. */
    boolean trafficMoving() { return sideOncoming && sideLevel > 0; }

    private int newType() { return dice.nextInt(6) < 4 ? 0 : 1 + dice.nextInt(2); }

    private void readTraffic(float kmh) {
        if (snap == null) {
            trafficLevel = sideLevel = TrafficClient.NONE;
            return;
        }
        boolean oneWay = snap.road.oneWay != 0;
        TrafficClient.maybeRefresh(c, snap.lat, snap.lon, snap.headingDeg, oneWay, kmh);
        TrafficClient.read(snap.lat, snap.lon, snap.headingDeg);
        trafficLevel = TrafficClient.ownLevel();
        boolean oncoming = !oneWay;
        if (oncoming != sideOncoming) java.util.Arrays.fill(carD[1], -99f);
        sideOncoming = oncoming;
        // No second lane on service roads and lanes
        sideLevel = halfWidth(snap.road) < 2.5f ? TrafficClient.NONE : oncoming ? TrafficClient.otherLevel() : trafficLevel;
    }

    private void moveTraffic(float v, float dt) {
        float t = Math.min(1f, dt);
        trafficPhase += t;
        follow(0, trafficLevel, v, t);
        if (sideOncoming) meet(sideLevel, v + TrafficClient.otherKmh() / 3.6f, t);
        else follow(1, sideLevel, v, t);
    }

    /** Cars ahead going our way. */
    private void follow(int lane, int level, float v, float dt) {
        float[] d = carD[lane];
        int n = level > 0 ? CARS[level] : 0;
        if (n == 0 && v < 1f) { // parked and nothing known: no leftovers
            java.util.Arrays.fill(d, -99f);
            return;
        }
        for (int i = 0; i < TRAFFIC_MAX; i++) {
            float space = n > 0 ? SPACING[level] : 0f;
            // First car keeps a safe gap; each one drifts a little so the queue looks alive
            float want = i < n ? 9f + Math.min(space, 4f + v * 1.1f) + (i + lane * 0.45f) * space
                    + (float) Math.sin(trafficPhase * 0.35f + i * 1.7f + lane * 2.3f) * space * 0.12f : 125f;
            if (d[i] == -99f) {
                if (i >= n) continue;
                d[i] = 115f + i * 4f;
                carType[lane][i] = newType();
            }
            d[i] += Math.max(-14f, Math.min(14f, (want - d[i]) * 0.6f)) * dt;
            if (i >= n && d[i] > 112f) d[i] = -99f;
        }
    }

    /** Oncoming cars: come closer at both speeds together, pass, and start again far ahead. */
    private void meet(int level, float closing, float dt) {
        float[] d = carD[1];
        int n = level > 0 ? ONCOMING[level] : 0;
        float far = 90f;
        for (int i = 0; i < TRAFFIC_MAX; i++) {
            if (d[i] == -99f) continue;
            d[i] -= closing * dt;
            if (d[i] < -12f) d[i] = -99f;
            else far = Math.max(far, d[i]);
        }
        for (int i = 0; i < n; i++) {
            if (d[i] != -99f) continue;
            far += SPACING[level] * (0.8f + dice.nextFloat() * 0.5f);
            d[i] = far;
            carType[1][i] = newType();
        }
    }

    /** Draws one lane of traffic along the loaded way of n points, far cars first. side = metres right of our lane. */
    private void drawTraffic(Canvas cv, int n, int lane, float side, boolean night) {
        if (n < 2) return;
        float[] d = carD[lane];
        float last = Float.MAX_VALUE;
        for (int k = 0; k < TRAFFIC_MAX; k++) {
            int pick = -1;
            for (int i = 0; i < TRAFFIC_MAX; i++) {
                if (d[i] != -99f && d[i] < last && (pick < 0 || d[i] > d[pick])) pick = i;
            }
            if (pick < 0) return;
            last = d[pick];
            if (last > 118f) continue;
            float left = last, r = 0f, a = 0f;
            for (int i = 0; i < n - 1; i++) {
                float dr = ptR[i + 1] - ptR[i], da = ptA[i + 1] - ptA[i], len = (float) Math.hypot(dr, da);
                if (len < 0.01f) continue;
                if (left <= len) { // below 0 = beside or behind us, straight back from the nose
                    r = ptR[i] + (dr * left + da * side) / len;
                    a = ptA[i] + (da * left - dr * side) / len;
                    left = -1e6f;
                    break;
                }
                left -= len;
            }
            if (left > -1e5f) continue; // beyond the known road
            float z = a + camBack;
            if (z > 3.2f) drawOther(cv, camX + camF * r / z, horizonY + camF * camH / z, camF / z, carType[lane][pick], night, lane == 1 && sideOncoming);
        }
    }

    /** Plain grey vehicle, m = pixels per metre at its distance. */
    private void drawOther(Canvas cv, float x, float y, float m, int type, boolean night, boolean facing) {
        float w = (type == 2 ? 0.75f : type == 1 ? 2.0f : 1.72f) * m, h = (type == 2 ? 1.55f : type == 1 ? 2.35f : 1.45f) * m;
        int body = night ? 0xFF6A707C : 0xFFB4B9C3, glass = night ? 0xFF23262D : 0xFF4A505C;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(night ? 0x70000000 : 0x30000000);
        cv.drawOval(x - w * 0.62f, y - w * 0.10f, x + w * 0.62f, y + w * 0.12f, paint);
        paint.setColor(0xFF17181C);
        if (type == 2) {
            cv.drawRoundRect(x - w * 0.14f, y - h * 0.42f, x + w * 0.14f, y, w * 0.12f, w * 0.12f, paint);
            paint.setColor(body);
            cv.drawRoundRect(x - w * 0.38f, y - h * 0.80f, x + w * 0.38f, y - h * 0.30f, w * 0.2f, w * 0.2f, paint);
            paint.setColor(glass);
            cv.drawCircle(x, y - h * 0.88f, w * 0.20f, paint);
        } else {
            cv.drawRect(x - w * 0.44f, y - h * 0.2f, x - w * 0.27f, y, paint);
            cv.drawRect(x + w * 0.27f, y - h * 0.2f, x + w * 0.44f, y, paint);
            paint.setColor(body);
            float top = type == 1 ? 0.06f : 0.13f, belt = type == 1 ? 0.48f : 0.55f;
            cv.drawRoundRect(x - w * (0.5f - top), y - h, x + w * (0.5f - top), y - h * 0.3f, w * 0.12f, w * 0.12f, paint);
            cv.drawRoundRect(x - w * 0.5f, y - h * belt, x + w * 0.5f, y - h * 0.10f, w * 0.10f, w * 0.10f, paint);
            paint.setColor(glass);
            cv.drawRoundRect(x - w * (0.44f - top), y - h * 0.91f, x + w * (0.44f - top), y - h * (belt + 0.03f), w * 0.06f, w * 0.06f, paint);
        }
        paint.setColor(facing ? 0xFFFFF6D6 : 0xFFD8262B); // headlights or tail lights
        if (type == 2) {
            cv.drawCircle(x, y - h * 0.52f, w * 0.13f, paint);
        } else {
            cv.drawRoundRect(x - w * 0.46f, y - h * 0.42f, x - w * 0.26f, y - h * 0.32f, w * 0.04f, w * 0.04f, paint);
            cv.drawRoundRect(x + w * 0.26f, y - h * 0.42f, x + w * 0.46f, y - h * 0.32f, w * 0.04f, w * 0.04f, paint);
        }
    }

    /**
     * The road keeps the size it has on the map. The camera only gives its bend, further lanes once they are
     * proven for some seconds, and the vehicles, each put into the lane it was seen in.
     */
    private void readCamera(float dt, float kmh, boolean reverse, boolean routeActive) {
        dt = Math.min(dt, 0.3f);
        boolean live = camera != null && camera.live();
        liveS = live ? liveS + dt : 0f;
        lostS = live ? 0f : lostS + dt;
        boolean now = camera != null && !reverse && (seeing ? lostS < 4f : liveS > 1.5f);
        if (now && routeActive && snap != null) { // a turn of the route is clearer on the map road
            int n = loadWay(RoadMapClient.roads(), 0f);
            for (int i = 0; i < n && ptA[i] < 60f; i++) if (Math.abs(ptR[i]) > (seeing ? 12f : 9f)) { now = false; break; }
        }
        if (snap != null) {
            baseHalf = halfWidth(snap.road);
            baseLane = baseHalf * (snap.road.rank >= 2 ? 0.48f : 0.25f);
        } else {
            baseHalf = 3.6f;
            baseLane = 1.7f;
        }
        if (!now) { seeing = false; return; }
        lastKmh = kmh;
        if (!seeing) { // starts from the map road, so nothing jumps
            seenBend = 0f;
            seenLeft = baseLane - baseHalf;
            seenRight = baseLane + baseHalf;
            moreL = moreR = 0f;
            laneL = laneR = false;
            java.util.Arrays.fill(hadCar, false);
        }
        seeing = true;
        float l = -99f, r = 99f;
        boolean l2 = false, r3 = false;
        if (live) {
            camera.read(seen);
            for (int i = 0; i < seen.x.length; i++) if (seen.on[i]) {
                if (seen.x[i] < 0 && seen.x[i] > l) l = seen.x[i];
                if (seen.x[i] >= 0 && seen.x[i] < r) r = seen.x[i];
            }
            if (l < -3.2f) l = r < 3.2f ? r - SEEN_LANE : -SEEN_LANE / 2f;
            for (int i = 0; i < seen.x.length; i++) if (seen.on[i]) {
                if (Math.abs(seen.x[i] - (l - SEEN_LANE)) < 1f) l2 = true;
                if (Math.abs(seen.x[i] - (l + 3f * SEEN_LANE)) < 1f) r3 = true;
            }
        }
        seenBend += ((live ? Math.max(-0.003f, Math.min(0.003f, seen.bend)) : 0f) - seenBend) * Math.min(1f, dt * 1.6f);
        float wide = Math.max(3.2f, baseLane * 2f), k = Math.min(1f, dt * 5f);
        float shift = l > -50f ? (l + SEEN_LANE / 2f) : 0f; // where the middle of our lane is
        for (int i = 0; i < otherX.length; i++) {
            boolean on = live && seen.carOn[i];
            if (on) {
                float x = seen.carX[i] - shift;
                int lane = Math.round(x / SEEN_LANE);
                if (lane == -1) l2 = true;
                if (lane == 2) r3 = true;
                if (lane < (laneL ? -1 : 0) || lane > (laneR ? 2 : 1)) on = false; // off our road
                else {
                    x = lane * wide + (x - lane * SEEN_LANE) * 0.6f;
                    float z = seen.carZ[i] + EYE;
                    otherX[i] = hadCar[i] ? otherX[i] + (x - otherX[i]) * k : x;
                    otherZ[i] = hadCar[i] ? otherZ[i] + (z - otherZ[i]) * k : z;
                }
            }
            hadCar[i] = on;
        }
        moreL = Math.max(0f, Math.min(8f, moreL + (l2 ? dt : -dt * 0.4f)));
        moreR = Math.max(0f, Math.min(8f, moreR + (r3 ? dt : -dt * 0.4f)));
        laneL = laneL ? moreL > 0f : moreL > 3f;
        laneR = laneR ? moreR > 0f : moreR > 3f;
        float slow = Math.min(1f, dt * 1.5f);
        seenLeft += (baseLane - baseHalf - (laneL ? wide : 0f) - seenLeft) * slow;
        seenRight += (baseLane + baseHalf + (laneR ? wide : 0f) - seenRight) * slow;
    }
    private static final float SEEN_LANE = 3.5f;

    /** Loads a line that keeps x metres right of the car, following the bend the camera sees. */
    private int bendLine(float x, float from) {
        int n = 0;
        for (float a = from; n < 16; a += a < 40f ? 8f : 16f) {
            ptR[n] = x + (a > 0 ? seenBend * Math.min(a, 70f) * Math.min(a, 70f) + (a > 70f ? 2f * seenBend * 70f * (a - 70f) : 0f) : 0f);
            ptA[n++] = a;
        }
        return n;
    }

    private void dashes(Canvas cv, float x) {
        int n = bendLine(x, -14f);
        roadPath.reset();
        float run = -14f;
        for (int s = 0; s < n - 1 && ptA[s] < 110f; s++) {
            float len = ptA[s + 1] - ptA[s];
            for (float d = (float) Math.floor((run + roadPhase) / 7.5f) * 7.5f - roadPhase; d < run + len; d += 7.5f) {
                float t0 = Math.max(0f, (d - run) / len), t1 = Math.min(1f, (d + 3f - run) / len);
                if (t1 > t0) quad(s, t0, t1, 0.09f);
            }
            run += len;
        }
        cv.drawPath(roadPath, paint);
    }

    /** The road, its lines and the vehicles on it as measured by the camera, in the same style as the map road. */
    private void drawSeenRoad(Canvas cv, int edge, int asphalt, boolean night, boolean showWay, float top, float h) {
        float mid = (seenLeft + seenRight) / 2f, half = (seenRight - seenLeft) / 2f;
        int n = bendLine(mid, -14f);
        roadPath.reset();
        ribbon(n, half + 0.22f);
        paint.setColor(edge);
        cv.drawPath(roadPath, paint);
        roadPath.reset();
        ribbon(n, half);
        paint.setColor(asphalt);
        cv.drawPath(roadPath, paint);
        paint.setColor(night ? 0xFFD5D8DF : 0xFFFFFFFF);
        if (half > 2.5f) dashes(cv, baseLane);
        if (laneL) dashes(cv, baseLane - baseHalf);
        if (laneR) dashes(cv, baseLane + baseHalf);
        if (showWay) drawWay(cv, bendLine(0f, NOSE_M), top, h);
        for (float last = Float.MAX_VALUE;;) { // far ones first
            int pick = -1;
            for (int i = 0; i < otherX.length; i++) if (hadCar[i] && otherZ[i] < last && (pick < 0 || otherZ[i] > otherZ[pick])) pick = i;
            if (pick < 0) break;
            last = otherZ[pick];
            float a = Math.max(2.5f, last), z = a + camBack, x = otherX[pick] + seenBend * a * a;
            boolean facing = lastKmh / 3.6f + seen.carV[pick] < -3f;
            drawOther(cv, camX + camF * x / z, horizonY + camF * camH / z, camF / z, seen.carW[pick] > 2.35f ? 1 : 0, night, facing);
        }
    }
    private float lastKmh;
    private final float[] behindX = new float[RoadVision.MAX_CARS], behindZ = new float[RoadVision.MAX_CARS];
    private final boolean[] hadBehind = new boolean[RoadVision.MAX_CARS];

    /** Vehicles the rear camera sees, far ones last because they are nearest to the eye. */
    private void drawBehind(Canvas cv, boolean night, float dt) {
        float k = Math.min(1f, dt * 5f);
        for (int i = 0; i < behindX.length; i++) {
            if (seen.backOn[i]) {
                behindX[i] = hadBehind[i] ? behindX[i] + (seen.backX[i] - behindX[i]) * k : seen.backX[i];
                behindZ[i] = hadBehind[i] ? behindZ[i] + (seen.backZ[i] - behindZ[i]) * k : seen.backZ[i];
            }
            hadBehind[i] = seen.backOn[i];
        }
        for (float last = -1f;;) {
            int pick = -1;
            for (int i = 0; i < behindX.length; i++) if (hadBehind[i] && behindZ[i] > last && (pick < 0 || behindZ[i] < behindZ[pick])) pick = i;
            if (pick < 0) return;
            last = behindZ[pick];
            float z = camBack - last - 3.9f; // measured to its front, drawn at its rear
            if (z > 4.5f) drawOther(cv, camX + camF * (behindX[pick] * Math.max(3.2f, baseLane * 2f) / SEEN_LANE) / z, horizonY + camF * camH / z, camF / z, seen.backW[pick] > 2.35f ? 1 : 0, night, false);
        }
    }

    private static float halfWidth(RoadMapClient.RoadSeg seg) {
        return seg.rank >= 3 ? 5.2f : (seg.rank == 2 ? 3.8f : ("service".equals(seg.kind) || "track".equals(seg.kind) ? 1.8f : 2.9f));
    }

    private void drawRoadScene(Canvas cv, RectF r, float cx, float top, float bot, boolean night,
                               boolean overspeed, boolean routeActive, int redCol, int blueCol, int panelBg, boolean showWay) {
        float h = Math.max(dp(40), bot - top);
        float carPx = Math.min(dp(96), Math.min(r.width() * 0.27f, h * 0.42f));
        camX = cx;
        horizonY = top;
        real = camera != null && camera.realLive();
        boolean wide = !real && RoadCamera.chosen(c) && Prefs.integer(c, Prefs.ROAD_CAM_REAR, 4) > 0;
        camBack = wide ? 15f : 8f;
        near = 3.5f - camBack;
        if (wide) carPx *= 0.72f;
        camF = carPx * camBack / CAR_W;
        camH = h * (wide ? 0.66f : 0.86f) * camBack / camF;
        if (camera != null && camera.running()) { // the eye of the real view: higher and further back
            float back = 11f, f = carPx / (wide ? 0.72f : 1f) * 0.72f * back / CAR_W, sky = h * 0.24f, eye = h * 0.58f * back / f;
            camera.scene(new float[]{Math.round(r.width() - dp(1)), Math.round(h), f, sky, eye, back});
            if (real) {
                camBack = back;
                near = 3.5f - back;
                camF = f;
                camH = eye;
                horizonY = top + sky;
                camX = r.left + Math.round(r.width() - dp(1)) / 2f;
            }
        }

        int edge = overspeed ? redCol : (night ? 0xFF8A8D96 : 0xFFA9ACB4);
        int asphalt = overspeed ? (night ? 0xFF2C1719 : 0xFFFBE6E7) : (night ? 0xFF25272D : 0xFFE3E5E9);
        int sideEdge = night ? 0xFF35383F : 0xFFD3D5DA;
        int sideFill = night ? 0xFF1B1D22 : 0xFFEFF0F2;

        cv.save();
        cv.clipRect(r.left, top, r.right - dp(1), bot);
        paint.setStyle(Paint.Style.FILL);
        if (real) {
            realTo.set(r.left, top, r.left + Math.round(r.width() - dp(1)), top + Math.round(h));
            paint.setColor(0xFF000000);
            paint.setFilterBitmap(true);
            camera.drawReal(cv, realTo, paint);
            if (showWay) {
                // Follows the road the cameras see, up to the vehicle ahead. Only a turn of the chosen route comes from the map.
                boolean turn = !seeing && routeActive && snap != null;
                float want = seeing ? 42f : turn ? 35f : 16f;
                if (seeing) for (int i = 0; i < otherX.length; i++) if (hadCar[i] && Math.abs(otherX[i]) < 1.3f) want = Math.min(want, otherZ[i] - 2f);
                realWay += (Math.max(NOSE_M + 2f, want) - realWay) * 0.15f;
                int n = turn ? loadWay(RoadMapClient.roads(), baseLane) : bendLine(0f, NOSE_M);
                if (!seeing && !turn) for (int i = 0; i < n; i++) ptR[i] = 0f;
                drawRealWay(cv, cutAt(n, realWay));
            }
        } else if (seeing) {
            drawSeenRoad(cv, edge, asphalt, night, showWay, top, h);
        } else if (snap != null) {
            RoadMapClient.RoadSeg active = snap.road;
            // Keep left: the car sits in the left half of two-way roads
            float lane = active.rank >= 2 ? halfWidth(active) * 0.48f : halfWidth(active) * 0.25f;
            List<RoadMapClient.RoadSeg> segs = RoadMapClient.roads();
            roadPath.reset();
            for (RoadMapClient.RoadSeg seg : segs) if (seg != active && load(seg, lane)) ribbon(seg.lats.length, halfWidth(seg) + 0.2f);
            paint.setColor(sideEdge);
            cv.drawPath(roadPath, paint);
            roadPath.reset();
            for (RoadMapClient.RoadSeg seg : segs) if (seg != active && load(seg, lane)) ribbon(seg.lats.length, halfWidth(seg));
            paint.setColor(sideFill);
            cv.drawPath(roadPath, paint);
            load(active, lane);
            drawActiveRoad(cv, active.lats.length, halfWidth(active), 0f, edge, asphalt, night);
            boolean cars = camera == null || !camera.running(); // with a camera only vehicles it really sees
            if (showWay || (cars && (trafficLevel > 0 || sideLevel > 0))) { // cars stay in view while standing in a jam
                int n = loadWay(segs, lane);
                if (showWay) drawWay(cv, n, top, h);
                if (cars) {
                    drawTraffic(cv, n, 1, Math.max(2.1f, lane * 2f), night);
                    drawTraffic(cv, n, 0, 0f, night);
                }
            }
        } else {
            ptR[0] = ptR[1] = 1.7f;
            ptA[0] = -10f;
            ptA[1] = FAR;
            drawActiveRoad(cv, 2, 3.6f, roadPhase, edge, asphalt, night);
            ptR[0] = ptR[1] = 0f;
            ptA[0] = NOSE_M;
            if (showWay) drawWay(cv, 2, top, h);
        }

        // Distance melts into the pane
        float melt = h * (real ? 0.10f : 0.36f);
        String hk = Math.round(top) + "|" + Math.round(bot) + "|" + night + real;
        if (horizonFade == null || !hk.equals(horizonFadeKey)) {
            horizonFadeKey = hk;
            horizonFade = new LinearGradient(0, top + (real ? 0f : h * 0.05f), 0, top + melt, panelBg, panelBg & 0x00FFFFFF, Shader.TileMode.CLAMP);
        }
        paint.setColor(0xFF000000);
        paint.setShader(horizonFade);
        cv.drawRect(r.left, top, r.right, top + melt, paint);
        paint.setShader(null);
        cv.restore();
    }

    /** Loads the centre line of the car's own lane ahead, in car-relative metres. */
    private int loadWay(List<RoadMapClient.RoadSeg> segs, float lane) {
        int n = RouteClient.ahead(snap.lat, snap.lon, snap.headingDeg, 110.0, wayLat, wayLon); // the chosen route first
        if (n < 2) n = RoadMapClient.wayAhead(segs, snap, 110.0, wayLat, wayLon);
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(snap.lat)));
        double rad = Math.toRadians(smoothHeadingDeg), sin = Math.sin(rad), cos = Math.cos(rad);
        for (int i = 0; i < n; i++) {
            double east = (wayLon[i] - snap.lon) * 111000.0 * cosLat, north = (wayLat[i] - snap.lat) * 111000.0;
            ptR[i] = (float) (east * cos - north * sin) + lane;
            ptA[i] = (float) (east * sin + north * cos);
        }
        // Shift from the road centre into the lane, staying parallel through bends
        for (int i = 0; i < n && n > 1; i++) {
            int s = Math.min(i, n - 2);
            normal(s, s + 1, 0);
            if (i > 0 && i < n - 1) miter(i - 1, 0);
            wayR[i] = ptR[i] - miterN[0] * lane;
            wayA[i] = ptA[i] - miterN[1] * lane;
        }
        System.arraycopy(wayR, 0, ptR, 0, n);
        System.arraycopy(wayA, 0, ptA, 0, n);
        return fromNose(n);
    }

    /** Cuts the stretch under the car off the loaded way. */
    private int fromNose(int n) {
        float left = NOSE_M;
        int i = 0;
        while (i < n - 1) {
            float dr = ptR[i + 1] - ptR[i], da = ptA[i + 1] - ptA[i], len = (float) Math.hypot(dr, da);
            if (len > left) {
                ptR[i] += dr * left / len;
                ptA[i] += da * left / len;
                break;
            }
            left -= len;
            i++;
        }
        if (i > 0) {
            System.arraycopy(ptR, i, ptR, 0, n - i);
            System.arraycopy(ptA, i, ptA, 0, n - i);
        }
        return n - i;
    }

    /** Tesla-blue path from the car's nose along the loaded polyline, with a soft glow. */
    private void drawWay(Canvas cv, int n, float top, float h) {
        if (n < 2) return;
        roadPath.reset();
        ribbon(n, 1.15f);
        paint.setColor(0x403E6AE1);
        cv.drawPath(roadPath, paint);
        roadPath.reset();
        ribbon(n, 0.8f);
        String key = Math.round(top) + "|" + Math.round(h);
        if (wayFade == null || !key.equals(wayFadeKey)) {
            wayFadeKey = key;
            wayFade = new LinearGradient(0, top + h * 0.10f, 0, top + h * 0.86f, 0xFF6F9BFF, 0xFF2F62F0, Shader.TileMode.CLAMP);
        }
        paint.setColor(0xFF000000);
        paint.setShader(wayFade);
        cv.drawPath(roadPath, paint);
        paint.setShader(null);
    }

    private float realWay = 16f;

    /** Ends the loaded way at a distance ahead. */
    private int cutAt(int n, float end) {
        for (int i = 1; i < n; i++) if (ptA[i] >= end) {
            float t = (end - ptA[i - 1]) / Math.max(0.01f, ptA[i] - ptA[i - 1]);
            ptR[i] = ptR[i - 1] + (ptR[i] - ptR[i - 1]) * Math.max(0f, Math.min(1f, t));
            ptA[i] = Math.max(ptA[i - 1], end);
            return i + 1;
        }
        return n;
    }

    /** The blue way on the live picture: see-through and melting away at its far end. */
    private void drawRealWay(Canvas cv, int n) {
        if (n < 2) return;
        float far = horizonY + camF * camH / (ptA[n - 1] + camBack), close = horizonY + camF * camH / (NOSE_M + camBack);
        roadPath.reset();
        ribbon(n, 0.85f);
        paint.setColor(0xFF000000);
        paint.setShader(new LinearGradient(0, far, 0, Math.max(far + 1f, close), new int[]{0x003E7BFF, 0xB03E7BFF, 0xE02F62F0}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        cv.drawPath(roadPath, paint);
        paint.setShader(null);
    }

    private void drawActiveRoad(Canvas cv, int n, float half, float phase, int edge, int asphalt, boolean night) {
        roadPath.reset();
        ribbon(n, half + 0.22f);
        paint.setColor(edge);
        cv.drawPath(roadPath, paint);
        roadPath.reset();
        ribbon(n, half);
        paint.setColor(asphalt);
        cv.drawPath(roadPath, paint);
        if (half < 2.5f) return;
        // Centre dashes are fixed to the ground, so they stream past as the car moves
        roadPath.reset();
        float run = -(phase % 7.5f);
        for (int i = 0; i < n - 1; i++) {
            float dr = ptR[i + 1] - ptR[i], da = ptA[i + 1] - ptA[i];
            float len = (float) Math.hypot(dr, da);
            if (len < 0.01f) continue;
            if (Math.max(ptA[i], ptA[i + 1]) > near && Math.min(ptA[i], ptA[i + 1]) < 110f) {
                for (float d = (float) Math.floor(run / 7.5f) * 7.5f; d < run + len; d += 7.5f) {
                    float t0 = Math.max(0f, (d - run) / len), t1 = Math.min(1f, (d + 3f - run) / len);
                    if (t1 > t0) quad(i, t0, t1, 0.09f);
                }
            }
            run += len;
        }
        paint.setColor(night ? 0xFFD5D8DF : 0xFFFFFFFF);
        cv.drawPath(roadPath, paint);
    }

    /** Converts a road to car-relative metres (right, ahead). False when it is out of view. */
    private boolean load(RoadMapClient.RoadSeg seg, float lane) {
        int n = seg.lats.length;
        if (ptR.length < n) {
            ptR = new float[n + 32];
            ptA = new float[n + 32];
        }
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(snap.lat)));
        double rad = Math.toRadians(smoothHeadingDeg), sin = Math.sin(rad), cos = Math.cos(rad);
        float minA = Float.MAX_VALUE, maxA = -Float.MAX_VALUE, minR = Float.MAX_VALUE, maxR = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double east = (seg.lons[i] - snap.lon) * 111000.0 * cosLat;
            double north = (seg.lats[i] - snap.lat) * 111000.0;
            float right = (float) (east * cos - north * sin) + lane;
            float ahead = (float) (east * sin + north * cos);
            ptR[i] = right;
            ptA[i] = ahead;
            minA = Math.min(minA, ahead); maxA = Math.max(maxA, ahead);
            minR = Math.min(minR, right); maxR = Math.max(maxR, right);
        }
        return maxA > near && minA < FAR && maxR > -130f && minR < 130f;
    }

    /** Adds the loaded polyline to roadPath as a projected strip with mitred corners. */
    private void ribbon(int n, float half) {
        for (int i = 0; i < n - 1; i++) {
            if (Math.max(ptA[i], ptA[i + 1]) > near && Math.min(ptA[i], ptA[i + 1]) < FAR) quad(i, 0f, 1f, half, n);
        }
    }

    private void quad(int i, float t0, float t1, float half) { quad(i, t0, t1, half, 0); }

    /** Projects part t0..t1 of segment i. n > 0 joins corners with the neighbouring segments. */
    private void quad(int i, float t0, float t1, float half, int n) {
        normal(i, i + 1, 0);
        normal(i, i + 1, 1);
        if (n > 0 && i > 0) miter(i - 1, 0);
        if (n > 0 && i < n - 2) miter(i + 1, 1);
        float a0 = ptA[i], a1 = ptA[i + 1], r0 = ptR[i], r1 = ptR[i + 1];
        float da = a1 - a0;
        if (Math.abs(da) > 1e-4f) {
            float tn = (near - a0) / da, tf = (FAR - a0) / da;
            t0 = Math.max(t0, Math.min(tn, tf));
            t1 = Math.min(t1, Math.max(tn, tf));
        }
        if (t1 <= t0) return;
        float[] m = miterN;
        float nr0 = (m[0] + (m[2] - m[0]) * t0) * half, na0 = (m[1] + (m[3] - m[1]) * t0) * half;
        float nr1 = (m[0] + (m[2] - m[0]) * t1) * half, na1 = (m[1] + (m[3] - m[1]) * t1) * half;
        float sr = r0 + (r1 - r0) * t0, sa = a0 + da * t0, er = r0 + (r1 - r0) * t1, ea = a0 + da * t1;
        point(sr - nr0, sa - na0, true);
        point(er - nr1, ea - na1, false);
        point(er + nr1, ea + na1, false);
        point(sr + nr0, sa + na0, false);
        roadPath.close();
    }

    private final float[] miterN = new float[4];

    private void normal(int a, int b, int end) {
        float dr = ptR[b] - ptR[a], da = ptA[b] - ptA[a];
        float len = Math.max(0.01f, (float) Math.hypot(dr, da));
        miterN[end * 2] = da / len;
        miterN[end * 2 + 1] = -dr / len;
    }

    private void miter(int seg, int end) {
        float dr = ptR[seg + 1] - ptR[seg], da = ptA[seg + 1] - ptA[seg];
        float len = (float) Math.hypot(dr, da);
        if (len < 0.01f) return;
        float ar = miterN[end * 2], aa = miterN[end * 2 + 1];
        float br = da / len, ba = -dr / len;
        float scale = 1f + ar * br + aa * ba;
        if (scale < 0.5f) return; // hairpin: a plain butt end looks better than a spike
        miterN[end * 2] = (ar + br) / scale;
        miterN[end * 2 + 1] = (aa + ba) / scale;
    }

    private void point(float right, float ahead, boolean move) {
        float z = Math.max(1.5f, ahead + camBack);
        float x = camX + camF * right / z, y = horizonY + camF * camH / z;
        if (move) roadPath.moveTo(x, y); else roadPath.lineTo(x, y);
    }

    /** Rear three-quarter-height view of the Swift hatchback. base = where the tyres touch the road. */
    /** The car alone on a soft floor, for the Customise screen. */
    void drawPreview(Canvas cv, RectF r, boolean night) {
        float w = Math.min(r.width() * 0.66f, r.height() * 0.62f);
        drawSwiftRear(cv, r.centerX(), r.centerY() + w * 0.5f, w, night, false, false, TESLA_RED);
    }

    // Body shape: everything above the belt line (0.53) is stretched and narrowed to make the other body types
    private float belt = 0.53f, roofTop = 0.955f, narrow = 0f;

    private void loadShape(String shape) {
        belt = 0.53f; roofTop = 0.955f; narrow = 0f;
        switch (shape) {
            case "sedan":  belt = 0.52f; roofTop = 0.85f; narrow = 0.12f; break;
            case "suv":    belt = 0.61f; roofTop = 1.06f; narrow = -0.05f; break;
            case "van":    belt = 0.58f; roofTop = 1.20f; narrow = -0.12f; break;
            case "pickup": belt = 0.60f; roofTop = 1.02f; narrow = 0.10f; break;
            default:
        }
    }
    private float ty(float y) { return y <= 0.53f ? y * belt / 0.53f : belt + (y - 0.53f) * (roofTop - belt) / 0.425f; }
    private float tx(float x, float y) { return y <= 0.53f ? x : x * (1f - narrow * Math.min(1f, (y - 0.53f) / 0.25f)); }

    private static int mix(int a, int b, float t) {
        int out = 0xFF;
        for (int s = 16; s >= 0; s -= 8) {
            int x = (a >> s) & 255, y = (b >> s) & 255;
            out = (out << 8) | Math.round(x + (y - x) * t);
        }
        return out;
    }

    private void drawPlate(Canvas cv, float cx, float base, float w) {
        String plate = Prefs.str(c, Prefs.CAR_PLATE, ""), style = Prefs.str(c, Prefs.CAR_PLATE_STYLE, "white");
        int back = "yellow".equals(style) ? 0xFFF7C325 : "green".equals(style) ? 0xFF1E8A4A : "black".equals(style) ? 0xFF17181B : 0xFFF6F6F6;
        int ink = "green".equals(style) ? 0xFFFFFFFF : "black".equals(style) ? 0xFFF7C325 : 0xFF15171A;
        float half = plate.isEmpty() ? 0.125f : 0.235f, bottom = plate.isEmpty() ? 0.295f : 0.275f, top = plate.isEmpty() ? 0.36f : 0.385f;
        box(cx, base, w, -half - 0.02f, bottom - 0.012f, half + 0.02f, top + 0.02f);
        paint.setColor(0xFF6C717B);
        cv.drawRoundRect(tmpRect, w * 0.02f, w * 0.02f, paint);
        box(cx, base, w, -half, bottom, half, top);
        paint.setColor(back);
        cv.drawRoundRect(tmpRect, w * 0.012f, w * 0.012f, paint);
        if (plate.isEmpty()) return;
        text.setTypeface(plateFace);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(ink);
        text.setTextSize(tmpRect.height() * 0.98f);
        float fit = tmpRect.width() * 0.94f / text.measureText(plate);
        if (fit < 1f) text.setTextSize(text.getTextSize() * fit);
        cv.drawText(plate, cx, tmpRect.centerY() + text.getTextSize() * 0.355f, text);
    }

    private final android.graphics.Typeface plateFace = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD);

    private void drawSwiftRear(Canvas cv, float cx, float base, float w, boolean night,
                               boolean braking, boolean reverse, int redCol) {
        String shape = CarPresets.shape(c), roofStyle = Prefs.str(c, Prefs.CAR_ROOF, "body");
        loadShape(shape);
        boolean suv = "suv".equals(shape), pickup = "pickup".equals(shape), sedan = "sedan".equals(shape);
        int chosen = Prefs.integer(c, Prefs.CAR_COLOR, 0xFFFBFBFD);
        boolean dark = ((chosen >> 16 & 255) * 3 + (chosen >> 8 & 255) * 6 + (chosen & 255)) / 10 < 70;
        int body = dark ? mix(chosen, 0xFFFFFFFF, 0.14f) : mix(chosen, 0xFF000000, night ? 0.07f : 0f);
        int shade = mix(chosen, 0xFF10131C, 0.22f);
        int roofCol = "black".equals(roofStyle) ? 0xFF2A2D33 : "white".equals(roofStyle) ? 0xFFF4F5F8 : body;
        int roofShade = mix(roofCol, 0xFF10131C, 0.22f);
        paint.setStyle(Paint.Style.FILL);

        // Contact shadow
        paint.setShader(new RadialGradient(cx, 0, w * 0.66f, night ? 0xE0000000 : 0x78000000, 0x00000000, Shader.TileMode.CLAMP));
        cv.save();
        cv.translate(0, base - w * 0.03f);
        cv.scale(1f, 0.24f);
        cv.drawCircle(cx, 0, w * 0.66f, paint);
        cv.restore();
        paint.setShader(null);

        // Tyres
        paint.setColor(0xFF121316);
        for (int k = -1; k <= 1; k += 2) {
            box(cx, base, w, k * 0.39f - 0.075f, 0f, k * 0.39f + 0.075f, 0.20f);
            cv.drawRoundRect(tmpRect, w * 0.03f, w * 0.03f, paint);
        }
        // Mirrors
        paint.setColor(shade);
        for (int k = -1; k <= 1; k += 2) {
            box(cx, base, w, k * 0.475f - 0.065f, 0.545f, k * 0.475f + 0.065f, 0.615f);
            cv.drawRoundRect(tmpRect, w * 0.025f, w * 0.025f, paint);
        }

        // Blacked-out glasshouse with the floating roof
        carPath.reset();
        mv(cx, base, w, -0.44f, 0.50f);
        cu(cx, base, w, -0.40f, 0.66f, -0.36f, 0.78f, -0.32f, 0.84f);
        ln(cx, base, w, 0.32f, 0.84f);
        cu(cx, base, w, 0.36f, 0.78f, 0.40f, 0.66f, 0.44f, 0.50f);
        carPath.close();
        paint.setColor(0xFF15171C);
        cv.drawPath(carPath, paint);

        // Roof seen from slightly above, ending in the spoiler lip
        carPath.reset();
        mv(cx, base, w, -0.345f, 0.795f);
        cu(cx, base, w, -0.34f, 0.87f, -0.30f, 0.92f, -0.24f, 0.935f);
        cu(cx, base, w, -0.10f, 0.955f, 0.10f, 0.955f, 0.24f, 0.935f);
        cu(cx, base, w, 0.30f, 0.92f, 0.34f, 0.87f, 0.345f, 0.795f);
        cu(cx, base, w, 0.18f, 0.825f, -0.18f, 0.825f, -0.345f, 0.795f);
        carPath.close();
        paint.setShader(new LinearGradient(0, base - w * ty(0.95f), 0, base - w * ty(0.79f), roofShade, roofCol, Shader.TileMode.CLAMP));
        cv.drawPath(carPath, paint);

        // Rear window
        carPath.reset();
        mv(cx, base, w, -0.335f, 0.555f);
        ln(cx, base, w, -0.285f, 0.765f);
        cu(cx, base, w, -0.14f, 0.79f, 0.14f, 0.79f, 0.285f, 0.765f);
        ln(cx, base, w, 0.335f, 0.555f);
        cu(cx, base, w, 0.16f, 0.535f, -0.16f, 0.535f, -0.335f, 0.555f);
        carPath.close();
        paint.setShader(new LinearGradient(0, base - w * ty(0.79f), 0, base - w * ty(0.54f), 0xFF4A5261, 0xFF23272F, Shader.TileMode.CLAMP));
        cv.drawPath(carPath, paint);

        paint.setShader(null);
        if (suv) { // roof rails
            paint.setColor(0xFF2A2D33);
            for (int k = -1; k <= 1; k += 2) {
                box(cx, base, w, k * 0.25f - 0.022f, 0.91f, k * 0.25f + 0.022f, 0.952f);
                cv.drawRoundRect(tmpRect, w * 0.015f, w * 0.015f, paint);
            }
        }
        if (sedan) { // boot lid seen from above, in front of the rear window
            carPath.reset();
            mv(cx, base, w, -0.42f, 0.54f);
            cu(cx, base, w, -0.40f, 0.60f, -0.37f, 0.64f, -0.33f, 0.65f);
            cu(cx, base, w, -0.14f, 0.67f, 0.14f, 0.67f, 0.33f, 0.65f);
            cu(cx, base, w, 0.37f, 0.64f, 0.40f, 0.60f, 0.42f, 0.54f);
            carPath.close();
            paint.setColor(mix(body, shade, 0.45f));
            cv.drawPath(carPath, paint);
        } else if (pickup) { // open load bed between cabin and tailgate
            carPath.reset();
            mv(cx, base, w, -0.45f, 0.54f);
            ln(cx, base, w, -0.43f, 0.62f);
            ln(cx, base, w, 0.43f, 0.62f);
            ln(cx, base, w, 0.45f, 0.54f);
            carPath.close();
            paint.setColor(0xFF23262C);
            cv.drawPath(carPath, paint);
            paint.setColor(shade);
            for (int k = -1; k <= 1; k += 2) {
                box(cx, base, w, k * 0.44f - 0.03f, 0.50f, k * 0.44f + 0.03f, 0.625f);
                cv.drawRoundRect(tmpRect, w * 0.015f, w * 0.015f, paint);
            }
        }

        // Tailgate, flared haunches and bumper
        carPath.reset();
        mv(cx, base, w, -0.43f, 0.08f);
        cu(cx, base, w, -0.49f, 0.12f, -0.505f, 0.24f, -0.50f, 0.34f);
        cu(cx, base, w, -0.50f, 0.45f, -0.47f, 0.52f, -0.42f, 0.555f);
        cu(cx, base, w, -0.20f, 0.53f, 0.20f, 0.53f, 0.42f, 0.555f);
        cu(cx, base, w, 0.47f, 0.52f, 0.50f, 0.45f, 0.50f, 0.34f);
        cu(cx, base, w, 0.505f, 0.24f, 0.49f, 0.12f, 0.43f, 0.08f);
        carPath.close();
        paint.setShader(new LinearGradient(0, base - w * ty(0.55f), 0, base - w * 0.08f, body, shade, Shader.TileMode.CLAMP));
        cv.drawPath(carPath, paint);
        paint.setShader(null);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, w * 0.008f));
        stroke.setColor(dark ? 0x50FFFFFF : (night ? 0x66000000 : 0x40202430));
        cv.drawPath(carPath, stroke);

        // Tailgate shut line and bumper crease
        carPath.reset();
        mv(cx, base, w, -0.31f, 0.535f);
        cu(cx, base, w, -0.31f, 0.36f, -0.29f, 0.27f, -0.26f, 0.255f);
        ln(cx, base, w, 0.26f, 0.255f);
        cu(cx, base, w, 0.29f, 0.27f, 0.31f, 0.36f, 0.31f, 0.535f);
        cv.drawPath(carPath, stroke);

        // Dark lower bumper, reflectors, plate recess
        paint.setColor(0xFF1D2026);
        box(cx, base, w, suv || pickup ? -0.45f : -0.37f, 0.075f, suv || pickup ? 0.45f : 0.37f, suv || pickup ? 0.19f : 0.155f);
        cv.drawRoundRect(tmpRect, w * 0.03f, w * 0.03f, paint);
        drawPlate(cv, cx, base, w);
        paint.setColor(0xFF8D919B);
        cv.drawCircle(cx, base - w * ty(0.45f), w * 0.022f, paint);

        // Wrap-around tail lamps with the bright C signature
        for (int k = -1; k <= 1; k += 2) {
            carPath.reset();
            mv(cx, base, w, k * 0.315f, 0.475f);
            cu(cx, base, w, k * 0.38f, 0.505f, k * 0.44f, 0.52f, k * 0.462f, 0.515f);
            cu(cx, base, w, k * 0.49f, 0.47f, k * 0.497f, 0.41f, k * 0.495f, 0.345f);
            cu(cx, base, w, k * 0.44f, 0.345f, k * 0.35f, 0.375f, k * 0.315f, 0.405f);
            carPath.close();
            paint.setColor(braking ? 0xFFB3151B : 0xFF7E1318);
            cv.drawPath(carPath, paint);
            carPath.reset();
            mv(cx, base, w, k * 0.345f, 0.462f);
            cu(cx, base, w, k * 0.40f, 0.485f, k * 0.45f, 0.495f, k * 0.462f, 0.47f);
            cu(cx, base, w, k * 0.478f, 0.43f, k * 0.475f, 0.39f, k * 0.45f, 0.378f);
            stroke.setStrokeWidth(w * 0.022f);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setColor(braking ? 0xFFFF4B43 : redCol);
            cv.drawPath(carPath, stroke);
            if (braking) {
                float gx = cx + k * w * 0.42f, gy = base - w * ty(0.43f), gr = w * 0.20f;
                paint.setShader(new RadialGradient(gx, gy, gr, 0x70FF2A22, 0x00FF2A22, Shader.TileMode.CLAMP));
                cv.drawCircle(gx, gy, gr, paint);
                paint.setShader(null);
            }
            if (reverse) {
                paint.setColor(0xFFFFFFFF);
                cv.drawCircle(cx + k * w * 0.36f, base - w * ty(0.425f), w * 0.022f, paint);
            }
            paint.setColor(0xFFA01D22);
            box(cx, base, w, k * 0.40f - 0.045f, 0.185f, k * 0.40f + 0.045f, 0.205f);
            cv.drawRect(tmpRect, paint);
        }
        if (braking) { // high-mounted stop lamp under the spoiler
            paint.setColor(0xFFFF3B30);
            box(cx, base, w, -0.09f, 0.785f, 0.09f, 0.80f);
            cv.drawRect(tmpRect, paint);
        }
    }

    private void box(float cx, float base, float w, float l, float b, float r, float t) {
        tmpRect.set(cx + tx(l, t) * w, base - ty(t) * w, cx + tx(r, t) * w, base - ty(b) * w);
    }
    private void mv(float cx, float base, float w, float x, float y) { carPath.moveTo(cx + tx(x, y) * w, base - ty(y) * w); }
    private void ln(float cx, float base, float w, float x, float y) { carPath.lineTo(cx + tx(x, y) * w, base - ty(y) * w); }
    private void cu(float cx, float base, float w, float x1, float y1, float x2, float y2, float x3, float y3) {
        carPath.cubicTo(cx + tx(x1, y1) * w, base - ty(y1) * w, cx + tx(x2, y2) * w, base - ty(y2) * w, cx + tx(x3, y3) * w, base - ty(y3) * w);
    }

    private void drawGearStrip(Canvas cv, RectF r, float pad, float gearTop, float gearH,
                               String activeGear, boolean up, boolean down, boolean overspeed,
                               boolean night, int fg, int sub, int softBg, int divider,
                               int redCol, int blueCol, boolean gearVoiceOn) {
        float voiceW = dp(54);
        float gap = dp(14);
        float stripW = r.width() - pad * 2 - voiceW - gap;
        gearBox.set(r.left + pad, gearTop, r.left + pad + stripW, gearTop + gearH);
        paint.setStyle(Paint.Style.FILL);
        float cellW = stripW / GEARS.length;
        for (int i = 0; i < GEARS.length; i++) {
            String g = GEARS[i];
            boolean act = g.equals(activeGear);
            float gx = gearBox.left + i * cellW;
            if (act) {
                tmpRect.set(gx + dp(3), gearBox.top + dp(3), gx + cellW - dp(3), gearBox.bottom - dp(3));
                paint.setColor(overspeed || "R".equals(g) ? redCol : ("N".equals(g) ? (night ? 0xFF3A3A40 : 0xFFD8D8DE) : blueCol));
                cv.drawRoundRect(tmpRect, dp(7), dp(7), paint);
            }
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(act ? boldFace : medFace);
            text.setTextSize(dp(act ? 15f : 13f));
            text.setColor(act ? ("N".equals(g) ? fg : 0xFFFFFFFF) : sub);
            cv.drawText(g, gx + cellW / 2f, gearBox.centerY() + dp(5), text);
        }

        // Shift arrow hints beside gear strip
        if (up) {
            float ax = gearBox.right + dp(2), ay = gearBox.centerY();
            paint.setColor(TESLA_GREEN);
            tri.reset();
            tri.moveTo(ax, ay - dp(5));
            tri.lineTo(ax - dp(5), ay + dp(2));
            tri.lineTo(ax + dp(5), ay + dp(2));
            tri.close();
            cv.drawPath(tri, paint);
        } else if (down) {
            float ax = gearBox.left - dp(5), ay = gearBox.centerY();
            paint.setColor(redCol);
            tri.reset();
            tri.moveTo(ax, ay + dp(2));
            tri.lineTo(ax - dp(5), ay - dp(5));
            tri.lineTo(ax + dp(5), ay - dp(5));
            tri.close();
            cv.drawPath(tri, paint);
        }

        // Compact gear-VOICE toggle pill on right
        gearVoiceRect.set(gearBox.right + gap, gearTop, r.right - pad, gearTop + gearH);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(gearVoiceOn ? 0x2630D158 : softBg);
        cv.drawRoundRect(gearVoiceRect, dp(10), dp(10), paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.2f));
        stroke.setColor(gearVoiceOn ? TESLA_GREEN : divider);
        cv.drawRoundRect(gearVoiceRect, dp(10), dp(10), stroke);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(9.5f));
        text.setColor(gearVoiceOn ? TESLA_GREEN : sub);
        cv.drawText("VOICE", gearVoiceRect.centerX(), gearVoiceRect.centerY() - dp(1), text);
        text.setTypeface(medFace);
        text.setTextSize(dp(8.5f));
        cv.drawText(gearVoiceOn ? "ON" : "OFF", gearVoiceRect.centerX(), gearVoiceRect.centerY() + dp(10), text);
    }

    private void drawTripCard(Canvas cv, RectF r, TripTracker trip, boolean mph, boolean night,
                              float avgMileage, float instMileage, float left, float right, float cx,
                              float cardTop, int fg, int sub, int blueCol) {
        // Trip card: four figures per page, arrows at the sides, page dots below
        float cardBot = r.bottom - dp(8);
        tmpRect.set(left - dp(6), cardTop, right + dp(6), cardBot);
        paint.setColor(night ? 0xFF1B1D22 : 0xFFF1F2F5);
        cv.drawRoundRect(tmpRect, dp(14), dp(14), paint);
        float arrowW = dp(24);
        statsNavPrevRect.set(tmpRect.left, cardTop, tmpRect.left + arrowW, cardBot);
        statsNavNextRect.set(tmpRect.right - arrowW, cardTop, tmpRect.right, cardBot);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(dp(1.8f));
        stroke.setColor(sub);
        for (int k = -1; k <= 1; k += 2) {
            float ax = (k < 0 ? statsNavPrevRect : statsNavNextRect).centerX(), ay = (cardTop + cardBot) / 2f;
            cv.drawLine(ax - k * dp(2), ay - dp(5), ax + k * dp(3), ay, stroke);
            cv.drawLine(ax + k * dp(3), ay, ax - k * dp(2), ay + dp(5), stroke);
        }

        String avg = avgMileage > 0f ? String.format(Locale.US, "%.1f km/l", avgMileage) : "--";
        String now = instMileage > 0f ? String.format(Locale.US, "%.1f km/l", instMileage) : "--";
        String[] labels, values;
        if (statsPage == 3) {
            String max = trip.maxKmh() > 0f ? Math.round(mph ? trip.maxKmh() * 0.621371f : trip.maxKmh()) + (mph ? " mph" : " km/h") : "--";
            labels = new String[]{"7 days", "Max speed", "Drive time", "Mileage"};
            values = new String[]{fmtKm(trip.last7DaysKm(), mph), max, trip.driveMinutes() + " min", now};
        } else {
            float km = statsPage == 1 ? trip.tripBKm() : (statsPage == 2 ? trip.todayKm() : trip.tripAKm());
            labels = new String[]{"Odometer", statsPage == 1 ? "Trip B" : (statsPage == 2 ? "Today" : "Trip A"), "Average", "Mileage"};
            values = new String[]{fmtKm(trip.odoKm(), mph), fmtKm(km, mph), avg, now};
        }
        float colLeft = statsNavPrevRect.right, colW = (statsNavNextRect.left - colLeft) / 4f;
        for (int i = 0; i < 4; i++) {
            float colX = colLeft + colW * (i + 0.5f);
            text.setTextAlign(Paint.Align.CENTER);
            drawValue(cv, values[i], colX, cardTop + dp(26), dp(17), colW - dp(6), fg, sub);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(medFace);
            text.setTextSize(dp(10));
            text.setColor(i == 1 && statsPage < 2 ? blueCol : sub); // blue = tap to edit / reset
            cv.drawText(labels[i], colX, cardTop + dp(41), text);
        }
        if (statsPage < 2) tripStatRect.set(colLeft + colW, cardTop, colLeft + colW * 2f, cardBot);
        else tripStatRect.setEmpty();
        for (int i = 0; i < 4; i++) {
            paint.setColor(i == statsPage ? blueCol : (night ? 0xFF4A4D55 : 0xFFC6C9D0));
            float dx = cx + (i - 1.5f) * dp(10), dy = cardBot - dp(7);
            float hw = i == statsPage ? dp(4) : dp(2);
            cv.drawRoundRect(dx - hw, dy - dp(2), dx + hw, dy + dp(2), dp(2), dp(2), paint);
        }
    }

    /** Big number with a small unit beside it ("1073 km"), shrunk to fit. Honours LEFT / CENTER align. */
    private void drawValue(Canvas cv, String v, float x, float y, float size, float maxW, int fg, int sub) {
        int sp = v.lastIndexOf(' ');
        String num = sp > 0 ? v.substring(0, sp) : v, unit = sp > 0 ? v.substring(sp + 1) : "";
        boolean center = text.getTextAlign() == Paint.Align.CENTER;
        float unitSize = Math.min(dp(11), size * 0.58f);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTypeface(medFace);
        text.setTextSize(unitSize);
        float unitW = unit.isEmpty() ? 0f : text.measureText(unit) + dp(2);
        text.setTypeface(boldFace);
        text.setTextSize(size);
        float numW = text.measureText(num);
        if (numW + unitW > maxW && numW > 0f) {
            text.setTextSize(size * Math.max(0.6f, (maxW - unitW) / numW));
            numW = text.measureText(num);
        }
        float start = center ? x - (numW + unitW) / 2f : x;
        text.setColor(fg);
        cv.drawText(num, start, y, text);
        text.setTypeface(medFace);
        text.setTextSize(unitSize);
        text.setColor(sub);
        cv.drawText(unit, start + numW + dp(2), y, text);
    }

    private void drawPump(Canvas cv, float cx, float cy, float sz, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(dp(1.6f));
        stroke.setColor(color);
        cv.drawRoundRect(cx - sz * 0.42f, cy - sz * 0.48f, cx + sz * 0.14f, cy + sz * 0.48f, dp(1.5f), dp(1.5f), stroke);
        cv.drawLine(cx - sz * 0.24f, cy - sz * 0.14f, cx - sz * 0.04f, cy - sz * 0.14f, stroke);
        cv.drawLine(cx + sz * 0.14f, cy - sz * 0.24f, cx + sz * 0.42f, cy - sz * 0.10f, stroke);
        cv.drawLine(cx + sz * 0.42f, cy - sz * 0.10f, cx + sz * 0.42f, cy + sz * 0.34f, stroke);
    }

    private void drawWarnings(Canvas cv, float cx, float y, int fg, int warn, float introT) {
        float warnT = Math.min(1f, introT * (INTRO_MS / (float) WARNING_MS));
        float alpha = warnT < 0.1f ? warnT / 0.1f : (warnT > 0.82f ? Math.max(0f, 1f - (warnT - 0.82f) / 0.18f) : 1f);
        int a = (int) (alpha * 255);
        float icon = dp(11);
        float gap = dp(32);

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        stroke.setStrokeWidth(dp(2f));
        cv.drawCircle(cx - gap, y, icon * 0.35f, stroke);
        cv.drawLine(cx - gap - icon * 0.7f, y + icon * 0.1f, cx - gap + icon * 0.7f, y - icon * 0.4f, stroke);
        cv.drawLine(cx - gap + icon * 0.2f, y - icon * 0.8f, cx - gap + icon * 0.2f, y + icon * 0.8f, stroke);

        stroke.setColor((a << 24) | (TESLA_BLUE & 0x00FFFFFF));
        tmpRect.set(cx - icon * 0.7f, y - icon * 0.8f, cx + icon * 0.7f, y + icon * 0.8f);
        cv.drawRoundRect(tmpRect, dp(2), dp(2), stroke);
        cv.drawLine(cx + icon * 0.1f, y, cx + icon * 0.45f, y, stroke);

        stroke.setColor((a << 24) | (warn & 0x00FFFFFF));
        tmpRect.set(cx + gap - icon * 0.55f, y - icon * 0.75f, cx + gap + icon * 0.25f, y + icon * 0.8f);
        cv.drawRoundRect(tmpRect, dp(1.5f), dp(1.5f), stroke);
        cv.drawLine(cx + gap + icon * 0.25f, y - icon * 0.35f, cx + gap + icon * 0.65f, y - icon * 0.05f, stroke);
        cv.drawLine(cx + gap + icon * 0.65f, y - icon * 0.05f, cx + gap + icon * 0.65f, y + icon * 0.55f, stroke);

        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(boldFace);
        text.setTextSize(dp(10));
        text.setColor((a << 24) | (fg & 0x00FFFFFF));
        cv.drawText("CHECK", cx, y + icon * 1.8f, text);
    }

    private static String fmtKm(float km, boolean mph) {
        float v = mph ? km * 0.621371f : km;
        String unit = mph ? " mi" : " km";
        if (v >= 100) return String.format(Locale.US, "%.0f%s", v, unit);
        return String.format(Locale.US, "%.1f%s", v, unit);
    }
}
