package com.carlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Tesla-style full-bleed live map (pure Canvas, OSM vectors from RoadMapClient).
 * Geometry is built once per download in metres; each frame only changes the matrix.
 */
final class MapPane {
    private static final float[] ZOOMS = {0.22f, 0.34f, 0.52f, 0.85f, 1.4f, 2.3f}; // dp per metre
    private static final long AUTO_RECENTER_MS = 12_000L;
    private static final String PREF_ZOOM = "map_zoom", PREF_NORTH = "map_north_up";

    private final Context c;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final Path marker = new Path();
    private final Path water = new Path(), streams = new Path(), green = new Path();
    private final Path minor = new Path(), middle = new Path(), major = new Path();

    private final Path routePath = new Path();
    private final Matrix inverse = new Matrix();
    private RouteClient.Route routeBuilt;
    private int routeFrom = -1;
    private boolean routeWhole, originSet;
    private long overviewUntilMs;

    private RoadMapClient.MapData built;
    private double originLat, originLon, cosLat = 1.0;
    private int zoom;
    private boolean northUp;
    private float panE, panN; // metres away from the car
    private long lastPanMs;
    private float lastScale = 1f, lastHeading;

    MapPane(Context c) {
        this.c = c.getApplicationContext();
        zoom = Math.max(0, Math.min(ZOOMS.length - 1, Prefs.integer(this.c, PREF_ZOOM, 2)));
        northUp = Prefs.bool(this.c, PREF_NORTH, false);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setTextAlign(Paint.Align.CENTER);
    }

    private float dp(float v) { return v * c.getResources().getDisplayMetrics().density; }

    boolean isNorthUp() { return northUp; }
    boolean isPanned() { return panE != 0f || panN != 0f; }
    void recenter() { panE = 0f; panN = 0f; overviewUntilMs = 0L; }

    /** Shows the whole remaining route for a few seconds. */
    void showOverview() { recenter(); overviewUntilMs = System.currentTimeMillis() + 7000L; }
    boolean isOverview() { return RouteClient.active() && System.currentTimeMillis() < overviewUntilMs; }

    /** Map position under a screen point, or null before the map has a position. */
    double[] latLonAt(float x, float y) {
        if (!originSet || !matrix.invert(inverse)) return null;
        float[] p = {x, y};
        inverse.mapPoints(p);
        return new double[]{originLat - p[1] / 111000.0, originLon + p[0] / (111000.0 * cosLat)};
    }

    void toggleNorthUp() {
        northUp = !northUp;
        Prefs.setBool(c, PREF_NORTH, northUp);
    }
    void zoomBy(int d) {
        zoom = Math.max(0, Math.min(ZOOMS.length - 1, zoom + d));
        Prefs.setInt(c, PREF_ZOOM, zoom);
    }

    /** Drags the map by screen pixels, limited to roughly the downloaded area. */
    void pan(float dx, float dy) {
        overviewUntilMs = 0L;
        double h = Math.toRadians(lastHeading);
        float right = -dx / lastScale, up = dy / lastScale;
        panE += (float) (right * Math.cos(h) + up * Math.sin(h));
        panN += (float) (-right * Math.sin(h) + up * Math.cos(h));
        float d = (float) Math.hypot(panE, panN);
        if (d > 1200f) { panE *= 1200f / d; panN *= 1200f / d; }
        lastPanMs = System.currentTimeMillis();
    }

    void draw(Canvas cv, RectF r, boolean hasCoords, double lat, double lon, float headingDeg,
              boolean night, int sub, int accent, RectF... covered) {
        cv.save();
        cv.clipRect(r);
        cv.drawColor(night ? 0xFF16181C : 0xFFE3E5E9);

        RoadMapClient.MapData d = RoadMapClient.data();
        if (d != built || (!originSet && hasCoords)) {
            build(d, lat, lon);
            originSet = hasCoords;
        }
        RouteClient.Route route = RouteClient.route();
        boolean overview = route != null && hasCoords && isOverview();
        if (isPanned() && System.currentTimeMillis() - lastPanMs > AUTO_RECENTER_MS) recenter();

        float heading = northUp || overview ? 0f : headingDeg;
        float s = dp(ZOOMS[zoom]);
        float cx = r.centerX(), cy = r.top + r.height() * (northUp ? 0.48f : 0.58f);
        if (!hasCoords || (d.roads.isEmpty() && route == null)) {
            label.setTextSize(dp(13));
            label.setColor(sub);
            cv.drawText(!hasCoords ? "Waiting for GPS…" : "Map appears when online", cx, cy + dp(44), label);
            if (hasCoords) drawMarker(cv, cx, cy, northUp ? headingDeg : 0f, accent);
            cv.restore();
            return;
        }

        float carE = (float) ((lon - originLon) * 111000.0 * cosLat);
        float carN = (float) ((lat - originLat) * 111000.0);
        float camE = carE + panE, camN = carN + panN;
        if (route != null) buildRoute(route, overview);
        if (overview) {
            RectF b = new RectF();
            routePath.computeBounds(b, true);
            b.union(carE, -carN);
            float top = r.top + dp(160), bot = r.bottom - dp(130);
            s = Math.min(s, Math.min((r.width() - dp(170)) / Math.max(1f, b.width()), Math.max(dp(60), bot - top) / Math.max(1f, b.height())));
            camE = b.centerX();
            camN = -b.centerY();
            cx = r.centerX();
            cy = (top + bot) / 2f;
        }
        lastScale = s;
        lastHeading = heading;
        matrix.reset();
        matrix.postTranslate(-camE, camN);   // paths are stored with y = -north
        matrix.postRotate(-heading);
        matrix.postScale(s, s);
        matrix.postTranslate(cx, cy);

        cv.save();
        cv.concat(matrix);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(night ? 0xFF18241D : 0xFFD9E8D6);
        cv.drawPath(green, fill);
        int waterCol = night ? 0xFF142B40 : 0xFFB5D5EC;
        fill.setColor(waterCol);
        cv.drawPath(water, fill);
        line.setColor(waterCol);
        line.setStrokeWidth(Math.max(5f, dp(2) / s));
        cv.drawPath(streams, line);

        // Widths stay readable when zoomed out and true-to-scale when zoomed in
        float w1 = Math.max(5f, dp(2.6f) / s), w2 = Math.max(8f, dp(5f) / s), w3 = Math.max(12f, dp(7.5f) / s);
        float edge = dp(1.6f) / s;
        int casing = night ? 0xFF0F1013 : 0xFFBFC3CB;
        boolean far = s < dp(0.12f); // zoomed right out: only the big roads
        if (!far) stroke(cv, minor, w1 + edge, casing);
        stroke(cv, middle, w2 + edge, casing);
        stroke(cv, major, w3 + edge, night ? casing : 0xFFE3BE62);
        if (!far) stroke(cv, minor, w1, night ? 0xFF30343B : 0xFFFFFFFF);
        stroke(cv, middle, w2, night ? 0xFF444952 : 0xFFFFFFFF);
        stroke(cv, major, w3, night ? 0xFF5D636E : 0xFFFBE3A2);
        if (route != null) {
            int i = Math.min(RouteClient.index() + 1, route.lats.length - 1);
            float e = east(route.lons[i]), n = north(route.lats[i]);
            float rw = Math.max(9f, dp(7f) / s);
            if (overview) rw = dp(6f) / s;
            for (int pass = 0; pass < 2; pass++) {
                line.setStrokeWidth(pass == 0 ? rw + dp(3f) / s : rw);
                line.setColor(pass == 0 ? (night ? 0xFF16306F : 0xFF1F46B0) : 0xFF4C7DF5);
                cv.drawPath(routePath, line);
                if (RouteClient.onRoute()) cv.drawLine(carE, -carN, e, -n, line);
            }
        }
        cv.restore();

        float[] car = {carE, -carN};
        matrix.mapPoints(car);
        List<RectF> taken = new ArrayList<>(java.util.Arrays.asList(covered));
        taken.add(new RectF(car[0] - dp(26), car[1] - dp(26), car[0] + dp(26), car[1] + dp(26)));
        if (!overview) drawLabels(cv, r, d, night, taken);
        if (route != null) {
            float[] end = {east(route.dest.lon), -north(route.dest.lat)};
            matrix.mapPoints(end);
            drawPin(cv, end[0], end[1]);
        }
        drawMarker(cv, car[0], car[1], headingDeg - heading, accent);
        cv.restore();
    }

    private float east(double lon) { return (float) ((lon - originLon) * 111000.0 * cosLat); }
    private float north(double lat) { return (float) ((lat - originLat) * 111000.0); }

    /** Rebuilt only when the car passes a route point. Long routes are cut to what can be on screen, or thinned for the overview. */
    private void buildRoute(RouteClient.Route r, boolean whole) {
        int from = Math.min(RouteClient.index() + 1, r.lats.length - 1);
        if (r == routeBuilt && from == routeFrom && whole == routeWhole) return;
        routeBuilt = r;
        routeFrom = from;
        routeWhole = whole;
        routePath.reset();
        routePath.moveTo(east(r.lons[from]), -north(r.lats[from]));
        int last = r.lats.length - 1, step = whole ? Math.max(1, (last - from) / 500) : 1;
        for (int i = from + step; i < last; i += step) {
            routePath.lineTo(east(r.lons[i]), -north(r.lats[i]));
            if (!whole && r.cum[i] - r.cum[from] > 6000) return;
        }
        routePath.lineTo(east(r.lons[last]), -north(r.lats[last]));
    }

    private void drawPin(Canvas cv, float x, float y) {
        marker.reset();
        marker.moveTo(x, y);
        marker.cubicTo(x - dp(5), y - dp(9), x - dp(11), y - dp(14), x - dp(11), y - dp(21));
        marker.cubicTo(x - dp(11), y - dp(36), x + dp(11), y - dp(36), x + dp(11), y - dp(21));
        marker.cubicTo(x + dp(11), y - dp(14), x + dp(5), y - dp(9), x, y);
        marker.close();
        line.setColor(0xFFFFFFFF);
        line.setStrokeWidth(dp(3));
        cv.drawPath(marker, line);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFE82127);
        cv.drawPath(marker, fill);
        fill.setColor(0xFFFFFFFF);
        cv.drawCircle(x, y - dp(21), dp(4), fill);
    }

    private void stroke(Canvas cv, Path p, float w, int color) {
        line.setStrokeWidth(w);
        line.setColor(color);
        cv.drawPath(p, line);
    }

    private void build(RoadMapClient.MapData d, double lat, double lon) {
        built = d;
        routeBuilt = null;
        originLat = lat;
        originLon = lon;
        cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
        for (Path p : new Path[]{water, streams, green, minor, middle, major}) p.reset();
        for (RoadMapClient.Area a : d.areas) {
            add(a.type == RoadMapClient.Area.WATER ? water
                    : (a.type == RoadMapClient.Area.STREAM ? streams : green), a.lats, a.lons);
        }
        for (RoadMapClient.RoadSeg seg : d.roads) {
            add(seg.rank >= 3 ? major : (seg.rank == 2 ? middle : minor), seg.lats, seg.lons);
        }
    }

    private void add(Path p, double[] lats, double[] lons) {
        for (int i = 0; i < lats.length; i++) {
            float e = (float) ((lons[i] - originLon) * 111000.0 * cosLat);
            float n = (float) ((lats[i] - originLat) * 111000.0);
            if (i == 0) p.moveTo(e, -n); else p.lineTo(e, -n);
        }
    }

    /** One label per road name, along its longest visible straight; bigger roads first. */
    private void drawLabels(Canvas cv, RectF r, RoadMapClient.MapData d, boolean night, List<RectF> taken) {
        int limit = taken.size() + 9;
        Set<String> used = new HashSet<>();
        float[] p = new float[4];
        label.setTextSize(dp(11));
        for (int rank = 3; rank >= 1; rank--) {
            if (rank == 1 && zoom < 3) break; // side streets only when zoomed in
            for (RoadMapClient.RoadSeg seg : d.roads) {
                if (seg.rank != rank || seg.name.isEmpty() || used.contains(seg.name) || taken.size() >= limit) continue;
                float best = 0f, bx = 0f, by = 0f, ang = 0f;
                for (int i = 0; i < seg.lats.length - 1; i++) {
                    p[0] = (float) ((seg.lons[i] - originLon) * 111000.0 * cosLat);
                    p[1] = (float) (-(seg.lats[i] - originLat) * 111000.0);
                    p[2] = (float) ((seg.lons[i + 1] - originLon) * 111000.0 * cosLat);
                    p[3] = (float) (-(seg.lats[i + 1] - originLat) * 111000.0);
                    matrix.mapPoints(p);
                    float mx = (p[0] + p[2]) / 2f, my = (p[1] + p[3]) / 2f;
                    float len = (float) Math.hypot(p[2] - p[0], p[3] - p[1]);
                    if (len > best && r.contains(mx, my)) {
                        best = len;
                        bx = mx;
                        by = my;
                        ang = (float) Math.toDegrees(Math.atan2(p[3] - p[1], p[2] - p[0]));
                    }
                }
                if (best < dp(18)) continue;
                float half = label.measureText(seg.name) / 2f;
                float ca = (float) Math.abs(Math.cos(Math.toRadians(ang))), sa = (float) Math.abs(Math.sin(Math.toRadians(ang)));
                float hw = half * ca + dp(9), hh = half * sa + dp(9);
                RectF box = new RectF(bx - hw, by - hh, bx + hw, by + hh);
                boolean clash = false;
                for (RectF t : taken) if (RectF.intersects(t, box)) { clash = true; break; }
                if (clash) continue;
                taken.add(box);
                used.add(seg.name);
                if (ang > 90f) ang -= 180f; else if (ang < -90f) ang += 180f;
                cv.save();
                cv.rotate(ang, bx, by);
                label.setStyle(Paint.Style.STROKE);
                label.setStrokeWidth(dp(3));
                label.setColor(night ? 0xFF16181C : 0xFFFFFFFF);
                cv.drawText(seg.name, bx, by + dp(4), label);
                label.setStyle(Paint.Style.FILL);
                label.setColor(night ? 0xFFB4B9C2 : 0xFF565B64);
                cv.drawText(seg.name, bx, by + dp(4), label);
                cv.restore();
            }
        }
    }

    private void drawMarker(Canvas cv, float x, float y, float rot, int accent) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor((0x2E << 24) | (accent & 0x00FFFFFF));
        cv.drawCircle(x, y, dp(26), fill);
        cv.save();
        cv.rotate(rot, x, y);
        marker.reset();
        marker.moveTo(x, y - dp(15));
        marker.lineTo(x + dp(11), y + dp(12));
        marker.lineTo(x, y + dp(6));
        marker.lineTo(x - dp(11), y + dp(12));
        marker.close();
        line.setColor(0xFFFFFFFF);
        line.setStrokeWidth(dp(4));
        cv.drawPath(marker, line);
        fill.setColor(accent);
        cv.drawPath(marker, fill);
        cv.restore();
    }
}
