package com.carlauncher;

/**
 * Reads the road from a small camera picture: lane lines, road edges and the nearest vehicles, in metres from the car.
 * Plain arithmetic on a 320 x 180 picture, no libraries and no allocation per frame, so it runs on weak head units.
 *
 * Geometry: everything on a flat road lies on lines through the vanishing point (vx, vy). A spot at (x, y) is
 * (x - vx) / (y - vy) * camera height to the side, and focal length * camera height / (y - vy) ahead.
 */
final class RoadVision {
    static final int W = 320, H = 180;
    static final int MAX_LINES = 6, MAX_CARS = 6;
    private static final float LANE_M = 3.5f;

    static final class Line {
        float x;          // metres right of the camera, at the car
        boolean solid, yellow;
        int seen, missed;
        private float fill, yel;
        boolean sure() { return seen >= 4; }
    }

    static final class Car {
        float x, z, w;    // metres right, ahead, wide
        float vz;         // speed relative to us, m/s, below 0 = coming closer
        int seen, missed;
        boolean sure() { return seen >= 3; }
    }

    final Line[] lines = new Line[MAX_LINES];
    final Car[] cars = new Car[MAX_CARS];
    float bend;                         // sideways metres at distance z = bend * z * z
    float leftEdge = Float.NaN, rightEdge = Float.NaN; // road edges, metres
    float vx = W / 2f, vy = H * 0.47f, camH = 1.3f, focal = 265f;
    float light;                        // average brightness of the road, 0..255
    boolean usable;                     // our own lane is measured well enough to draw
    private int good;
    int quality;                        // 0..100, how well lines are followed

    private static final int BINS = 241;
    private static final float BIN_PX = 4f; // at the bottom row
    private static final int MAX_PTS = 1400;
    private final float[] px = new float[MAX_PTS], py = new float[MAX_PTS], pw = new float[MAX_PTS];
    private final boolean[] pYel = new boolean[MAX_PTS];
    private final float[] hist = new float[BINS], best = new float[BINS];
    private final int[] sum = new int[W + 1];
    private final int[] floor = new int[W];
    private final int[] lum = new int[256];
    private int n, bottom = (int) (H * 0.80f);
    private float curve, leftS = Float.NaN, rightS = Float.NaN;
    private int leftSeen, rightSeen;

    // ---- Mounting: cameras sit at any height and angle, so try places for the horizon until lanes fit ----
    private static final float[] TRY_Y = {0.47f, 0.72f, 0.60f, 0.33f, 0.22f}, TRY_BOTTOM = {0.80f, 0.97f, 0.95f, 0.85f, 0.95f};
    private int place, waited, fitted;
    boolean proven;
    private float startY = H * 0.47f;

    private void mount(int i) {
        place = i % TRY_Y.length;
        startY = vy = H * TRY_Y[place];
        bottom = (int) (H * TRY_BOTTOM[place]);
        vx = W / 2f;
        homeX = -1;
        camH = 1.3f;
        curve = light = waited = fitted = quality = good = 0;
        java.util.Arrays.fill(vote, 0f);
        java.util.Arrays.fill(voteX, 0f);
        for (Line l : lines) l.seen = 0;
        for (Car c : cars) c.seen = 0;
    }

    /** What was learned about the camera's place, for the next drive; null until it is proven. */
    String learned() { return proven ? place + "," + vy + "," + homeX + "," + camH : null; }

    void recall(String s) {
        try {
            String[] p = s.split(",");
            mount(Integer.parseInt(p[0]));
            startY = vy = clamp(Float.parseFloat(p[1]), H * 0.1f, H * 0.85f);
            vx = homeX = clamp(Float.parseFloat(p[2]), 20, W - 20);
            camH = clamp(Float.parseFloat(p[3]), 0.5f, 2.6f);
            proven = true;
        } catch (RuntimeException ignored) {}
    }

    private void checkMount() {
        if (usable) {
            waited = 0;
            if (++fitted > 60) proven = true;
        } else {
            waited += quality > 45 ? 1 : 3; // patient while lines begin to fit
            if (waited > (proven ? 4500 : 210)) { proven = false; mount(place + 1); }
        }
    }

    RoadVision() {
        for (int i = 0; i < MAX_LINES; i++) lines[i] = new Line();
        for (int i = 0; i < MAX_CARS; i++) cars[i] = new Car();
    }

    /** y: W x H brightness. cb, cr: W/2 x H/2 colour, signed around 128. dt: seconds since the last picture. */
    void process(byte[] y, byte[] cb, byte[] cr, float dt) {
        ground(y, cb, cr);
        markings(y, cb);
        horizon();
        fitLines();
        trackLines(dt);
        findCars(y, dt);
        checkMount();
    }

    // ---- Lane markings: narrow strips brighter than the road on both sides ----
    private void markings(byte[] y, byte[] cb) {
        n = 0;
        int top = Math.round(vy) + 9;
        for (int r = bottom; r >= top && n < MAX_PTS - 40; r -= r > top + 30 ? 2 : 1) {
            int o = r * W;
            for (int x = 0; x < W; x++) sum[x + 1] = sum[x] + (y[o + x] & 255);
            int m = Math.max(1, Math.round((r - vy) * 0.055f)), gap = m + 1, side = Math.max(3, m * 2);
            int lo = gap + side, hi = W - gap - side - 1;
            for (int x = lo; x < hi; x++) {
                int mid = (sum[x + m + 1] - sum[x - m]) / (2 * m + 1);
                int left = (sum[x - gap] - sum[x - gap - side]) / side, right = (sum[x + gap + side + 1] - sum[x + gap + 1]) / side;
                int lift = mid - Math.max(left, right);
                if (lift < 14 || r < floor[x] - 1 || Math.abs(left - right) > 12 + lift * 0.7f) continue;
                // keep only the crest
                int nx = x, nl = lift;
                while (nx + 1 < hi && nx < x + 2 * m + 2) {
                    int q = nx + 1, mi = (sum[q + m + 1] - sum[q - m]) / (2 * m + 1);
                    int l2 = (sum[q - gap] - sum[q - gap - side]) / side, r2 = (sum[q + gap + side + 1] - sum[q + gap + 1]) / side;
                    int li = mi - Math.max(l2, r2);
                    if (li < nl) break;
                    nl = li;
                    nx = q;
                }
                if (n < MAX_PTS) {
                    px[n] = nx;
                    py[n] = r;
                    pw[n] = Math.min(40, nl) / 40f;
                    pYel[n] = (cb[(r >> 1) * (W / 2) + (nx >> 1)] & 255) < roadB - 9;
                    n++;
                }
                x = nx + m + 1;
            }
        }
    }

    // ---- Horizon: the camera does not move in the car, so it is where long lines have met over the last minute ----
    private static final int TRIES = 220, MEET = 4;
    private final float[] vote = new float[H], la = new float[MEET], lb = new float[MEET]; // x = la + lb * y
    private int rnd = 12345;
    private float meetX, meetW, homeX = -1;
    private final float[] voteX = new float[W];
    private int next(int max) { rnd = rnd * 1103515245 + 12345; return ((rnd >>> 16) & 0x7fff) % max; }

    private void horizon() {
        meetW = 0;
        if (n < 20) return;
        for (int l = 0; l < MEET; l++) lb[l] = Float.NaN;
        for (int l = 0; l < MEET; l++) {
            float top = 0, ta = 0, tb = 0;
            for (int t = 0; t < TRIES; t++) {
                int i = next(n), j = next(n);
                float d = py[i] - py[j];
                if (Math.abs(d) < 14) continue;
                float b = (px[i] - px[j]) / d, a = px[i] - b * py[i], e = 0, rows = -1;
                boolean taken = false;
                for (int q = 0; q < l; q++) if (Math.abs(la[q] + lb[q] * bottom - a - b * bottom) < 22) taken = true;
                if (taken || Math.abs(b) > 5) continue;
                for (int k = 0; k < n; k++) if (Math.abs(a + b * py[k] - px[k]) < 1.6f && py[k] != rows) { e += 1; rows = py[k]; }
                if (e > top) { top = e; ta = a; tb = b; }
            }
            if (top < 11) break;
            la[l] = ta;
            lb[l] = tb;
            for (int q = 0; q < l; q++) {
                float db = lb[q] - tb;
                if (Math.abs(db) < 0.5f) continue;
                float my = (ta - la[q]) / db, mx = ta + tb * my;
                int k = Math.round(my);
                if (Math.abs(k - startY) > H * 0.20f || k > bottom - 24 || mx < W * 0.12f || mx > W * 0.88f) continue;
                float w = Math.min(3f, Math.abs(db)) * top / 20f;
                if (w > meetW) { meetW = w; meetX = mx; }
                int kx = Math.round(mx);
                for (int z = -6; z <= 6; z++) voteX[kx + z] += w * (7 - Math.abs(z)) * 0.5f;
                for (int z = -3; z <= 3; z++) if (k + z >= 0 && k + z < H) vote[k + z] += w * (4 - Math.abs(z));
            }
        }
        int m = -1;
        float most = 12f;
        for (int k = 0; k < H; k++) {
            vote[k] *= 0.995f;
            if (vote[k] > most) { most = vote[k]; m = k; }
        }
        if (m > 0) vy += (m - vy) * 0.08f;
        int mxAt = -1;
        most = 25f;
        for (int k = 0; k < W; k++) {
            voteX[k] *= 0.997f;
            if (voteX[k] > most) { most = voteX[k]; mxAt = k; }
        }
        if (mxAt > 0) homeX = homeX < 0 ? mxAt : homeX + (mxAt - homeX) * 0.05f;
    }

    /** The road cannot run far off the way the camera points. */
    private float trust(float x) {
        if (homeX < 0) return 1f;
        float d = Math.abs(x - homeX);
        return d < 18 ? 1f : Math.max(0.2f, 1f - (d - 18) * 0.02f);
    }

    private float fill(float[] h, float cx, float cy, float c) {
        java.util.Arrays.fill(h, 0f);
        float reach = bottom - cy;
        for (int i = 0; i < n; i++) {
            float d = py[i] - cy;
            if (d < 6f) continue;
            float s = (px[i] - cx - c / d) / d, b = s * reach / BIN_PX + (BINS - 1) / 2f;
            int k = (int) b;
            if (k < 1 || k >= BINS - 2) continue;
            float f = b - k, w = pw[i];
            h[k] += w * (1 - f);
            h[k + 1] += w * f;
        }
        float e = 0;
        for (int k = 1; k < BINS - 1; k++) {
            float v = h[k] + 0.5f * (h[k - 1] + h[k + 1]);
            e += v * v;
        }
        return e;
    }

    /** Moves vanishing point and bend to where the marking points line up best. */
    private void fitLines() {
        if (n < 12) { quality = Math.max(0, quality - 6); return; }
        float bx = vx, bc = curve, be = fill(hist, vx, vy, curve) * 1.02f * trust(vx);
        boolean lost = quality < 25;
        float[] sx = lost ? WIDE : NEAR;
        for (float dx : sx) for (float dc : CURVE) {
            float c = Math.max(-900f, Math.min(900f, curve * 0.9f + dc));
            float e = fill(hist, vx + dx, vy, c) * (1f - Math.abs(c) * 0.0003f) * trust(vx + dx);
            if (e > be) { be = e; bx = vx + dx; bc = c; }
        }
        if (lost && meetW > 0) for (float dc : CURVE) {
            float e = fill(hist, meetX, vy, dc) * trust(meetX);
            if (e > be) { be = e; bx = meetX; bc = dc; }
        }
        float k = lost ? 0.5f : 0.3f;
        vx = clamp(vx + (bx - vx) * k, W * 0.2f, W * 0.8f);
        curve += (bc - curve) * 0.25f;
        fill(hist, vx, vy, curve);
    }

    private static final float[] WIDE = {-36, -24, -16, -10, -5, 0, 5, 10, 16, 24, 36}, NEAR = {-7, -4, -2, 0, 2, 4, 7};
    private static final float[] CURVE = {-120, -50, 0, 50, 120};

    private void trackLines(float dt) {
        // Peaks of the histogram are lines
        int used = 0;
        float spacing = LANE_M / camH;
        for (Line l : lines) l.missed++;
        System.arraycopy(hist, 0, best, 0, BINS);
        for (int p = 0; p < 7; p++) {
            int at = -1;
            float top = 2.6f;
            for (int k = 2; k < BINS - 2; k++) {
                float v = best[k] + 0.6f * (best[k - 1] + best[k + 1]);
                if (v > top) { top = v; at = k; }
            }
            if (at < 0) break;
            float w0 = best[at - 1], w1 = best[at], w2 = best[at + 1], pos = at + (w2 - w0) / Math.max(0.01f, w0 + w1 + w2);
            float s = (pos - (BINS - 1) / 2f) * BIN_PX / (bottom - vy);
            int wipe = Math.round(spacing * 0.35f * (bottom - vy) / BIN_PX);
            for (int k = Math.max(0, at - wipe); k <= Math.min(BINS - 1, at + wipe); k++) best[k] = 0;
            // How much of the height does it cover, and is it yellow?
            int rows = 0, hit = 0, yel = 0;
            float lowest = 0, highest = H, lastY = -1;
            for (int i = 0; i < n; i++) {
                float d = py[i] - vy;
                if (d < 9) continue;
                if (Math.abs((px[i] - vx - curve / d) / d - s) > 0.05f + 1.2f / d) continue;
                if (py[i] != lastY) { hit++; lastY = py[i]; }
                if (pYel[i]) yel++;
                rows++;
                lowest = Math.max(lowest, py[i]);
                highest = Math.min(highest, py[i]);
            }
            if (hit < 7 || lowest - highest < 14) continue;
            float x = s * camH;
            Line m = null;
            for (Line l : lines) if (l.seen > 0 && Math.abs(l.x - x) < 0.9f && l.missed > 0 && (m == null || Math.abs(l.x - x) < Math.abs(m.x - x))) m = l;
            if (m == null) {
                for (Line l : lines) if (l.seen == 0) { m = l; break; }
                if (m == null) continue;
                m.x = x;
                m.fill = 0;
                m.yel = 0;
            }
            m.x += (x - m.x) * 0.35f;
            m.seen = Math.min(30, m.seen + 1);
            m.missed = 0;
            m.fill += (Math.min(1f, hit * 1.6f / Math.max(10f, bottom - vy - 9)) - m.fill) * 0.1f;
            m.yel += ((float) yel / Math.max(1, rows) - m.yel) * 0.1f;
            m.solid = m.fill > (m.solid ? 0.55f : 0.65f);
            m.yellow = m.yel > 0.4f;
            used++;
        }
        for (Line l : lines) if (l.seen > 0 && l.missed > 0) {
            if (l.missed > (l.seen > 15 ? 14 : 4)) l.seen = 0;
        }
        // Two lines of our own lane tell the camera height: a lane is about 3.5 m wide
        Line a = null, b = null;
        for (Line l : lines) if (l.seen > 8) {
            if (l.x < 0 && (a == null || l.x > a.x)) a = l;
            if (l.x >= 0 && (b == null || l.x < b.x)) b = l;
        }
        boolean lane = false;
        if (a != null && b != null) {
            float width = b.x - a.x;
            lane = width > 2.4f && width < 5.3f;
            if (width > 2f && width < 6f) {
                float f = 1f + (LANE_M / width - 1f) * (proven ? 0.03f : 0.08f), old = camH;
                camH = clamp(camH * f, 0.5f, 2.6f);
                for (Line l : lines) l.x *= camH / old;
            }
        }
        quality = Math.max(0, Math.min(100, quality + (used >= 2 ? 6 : used == 1 ? 1 : -5)));
        boolean one = (a != null && a.x > -3.2f && a.x < -0.5f) || (b != null && b.x < 3.2f && b.x > 0.5f); // worn lines: one is enough once the camera is known
        boolean aimed = homeX >= 0 && Math.abs(vx - homeX) < 45;
        good = Math.max(0, Math.min(40, good + (lane && aimed ? 3 : one && aimed && proven ? 1 : one && aimed && usable ? 0 : -2)));
        usable = usable ? good > 0 : good >= 24;
        bend = curve / (focal * focal * camH); // x = c / d and z = f h / d give x_m = c z^2 / (f^2 h)
    }

    // ---- Where the free road ends, for every column ----
    private void ground(byte[] y, byte[] cb, byte[] cr) {
        java.util.Arrays.fill(lum, 0);
        int cnt = 0, sb = 0, sr = 0;
        int r0 = Math.round(vy + (bottom - vy) * 0.62f);
        for (int r = r0; r <= bottom; r += 2) for (int x = 4; x < W - 4; x += 4) {
            lum[y[r * W + x] & 255]++;
            sb += cb[(r >> 1) * (W / 2) + (x >> 1)] & 255;
            sr += cr[(r >> 1) * (W / 2) + (x >> 1)] & 255;
            cnt++;
        }
        if (cnt == 0) return;
        int peak = 0;
        float most = 0;
        for (int v = 12; v < 244; v++) {
            int c = 0;
            for (int q = -12; q <= 12; q++) c += lum[v + q];
            float w = c * (light == 0 ? 1f : 1f / (1f + Math.abs(v - light) / 45f));
            if (w > most) { most = w; peak = v; }
        }
        light = light == 0 ? peak : light + (peak - light) * 0.12f;
        sb = sr = cnt = 0;
        for (int r = r0; r <= bottom; r += 2) for (int x = 4; x < W - 4; x += 4) {
            if (Math.abs((y[r * W + x] & 255) - light) > 16) continue;
            sb += cb[(r >> 1) * (W / 2) + (x >> 1)] & 255;
            sr += cr[(r >> 1) * (W / 2) + (x >> 1)] & 255;
            cnt++;
        }
        if (cnt < 40) return;
        roadB += ((float) sb / cnt - roadB) * 0.1f;
        roadR += ((float) sr / cnt - roadR) * 0.1f;
        int top = Math.round(vy) + 5;
        float tol = 20 + light * 0.16f;
        for (int x = 0; x < W; x++) {
            int bad = 0, r = bottom, start = bottom;
            for (; r >= top; r--) {
                int v = y[r * W + x] & 255, q = (r >> 1) * (W / 2) + (x >> 1);
                float df = v - light, col = Math.abs((cb[q] & 255) - roadB) + Math.abs((cr[q] & 255) - roadR);
                boolean off = df < -tol || df > tol * 1.9f || col > 19;
                if (off) {
                    if (bad == 0) start = r;
                    bad += v < light * 0.6f ? 2 : 1; // the shadow under a vehicle counts double
                } else bad = Math.max(0, bad - 2);
                if (bad > 3 + (start - vy) * 0.13f) break; // taller than a marking or a patch
            }
            floor[x] = r >= top ? start : top - 1;
        }
    }
    private float roadB = 128, roadR = 128;

    // ---- Vehicles: a flat lower edge of the right width standing on the road, with a dark strip under it ----
    private void findCars(byte[] y, float dt) {
        for (Car c : cars) {
            c.missed++;
            if (c.seen > 0) c.z = Math.max(2f, c.z + c.vz * dt);
        }
        int top = Math.round(vy) + 5, x = 2;
        float from = -5.2f, to = 5.2f;
        boolean any = false;
        for (Line l : lines) if (l.sure()) {
            from = any ? Math.min(from, l.x - 3.2f) : Math.min(-1.8f, l.x - 3.2f);
            to = any ? Math.max(to, l.x + 3.2f) : Math.max(1.8f, l.x + 3.2f);
            any = true;
        }
        while (x < W - 6) {
            int f0 = floor[x];
            if (f0 <= top) { x++; continue; }
            // Follow the edge while it stays level
            int e = x, lo = f0, hi = f0;
            float slack = 2 + (f0 - vy) * 0.10f;
            while (e + 1 < W - 2) {
                int f = floor[e + 1];
                if (Math.max(hi, f) - Math.min(lo, f) > slack) {
                    if (e + 3 < W - 2 && Math.abs(floor[e + 3] - f0) <= slack) { e += 3; continue; } // a wheel or a gap
                    break;
                }
                lo = Math.min(lo, f);
                hi = Math.max(hi, f);
                e++;
            }
            float d = hi - vy, wide = (e - x + 1) / d * camH, z = focal * camH / d;
            boolean under = hi >= bottom - 1;
            if (wide >= (under ? 1.3f : 1.1f) && wide <= (under ? 2.6f : 3.2f) && z < 60f && e - x >= 6 && (!under || (x > 4 && e < W - 5))) {
                float mid = ((x + e) / 2f - vx - curve / d) / d * camH;
                if (mid > from && mid < to && (under || dark(y, x, e, hi)) && body(y, x, e, hi)) seeCar(mid, z, wide, dt);
            }
            x = e + 1;
        }
        for (Car c : cars) for (Car o : cars)
            if (c != o && c.seen > 0 && o.seen > 0 && c.seen <= o.seen && Math.abs(c.x - o.x) < 1.5f && Math.abs(c.z - o.z) < 3f + 0.25f * o.z) c.seen = 0;
        // Too close to see its lower edge: it stays as long as something fills its place
        float nearest = focal * camH / (bottom - vy);
        for (Car c : cars) if (c.seen > 5 && c.missed > 0 && c.z < nearest * 1.7f) {
            float d = focal * camH / Math.max(nearest, c.z), mid = vx + c.x / camH * d, half = c.w / camH * d / 2;
            int full = 0, all = 0;
            for (int q = Math.max(0, (int) (mid - half)); q < Math.min(W, mid + half); q++) { all++; if (floor[q] >= bottom - 1) full++; }
            if (all > 8 && full > all * 0.6f) {
                if (Math.abs(c.x) > 1.5f) c.seen--; // only a car right in front may stand there for long
                c.missed = 0; c.vz = 0; c.z += (nearest - c.z) * 0.3f; }
        }
        for (Car c : cars) if (c.seen > 0 && c.missed > (c.seen > 8 ? 9 : 3)) c.seen = 0;
    }

    /** The gap under a vehicle is darker than the road in any light. */
    private boolean dark(byte[] y, int a, int b, int r) {
        int from = Math.max(1, r - Math.max(2, Math.round((r - vy) * 0.16f))), ok = 0, all = 0;
        for (int x = a + 1; x < b; x++) {
            int m = 255;
            for (int q = from; q <= r; q++) m = Math.min(m, y[q * W + x] & 255);
            all++;
            if (m < light * 0.62f) ok++;
        }
        return ok > all * 0.55f;
    }

    /** A vehicle has level edges above its lower edge; a shadow on the road does not. */
    private boolean body(byte[] y, int a, int b, int r) {
        boolean under = r >= bottom - 1;
        int h = Math.round((b - a) * (under ? 0.45f : 0.75f)), levels = 0;
        for (int q = r - 2; q > Math.max(2, r - h); q--) {
            int d = 0;
            for (int x = a + 1; x < b; x++) d += (y[q * W + x] & 255) - (y[(q - 2) * W + x] & 255);
            if (Math.abs(d) > (b - a) * 11) levels++;
        }
        return levels >= (under ? 4 : 2);
    }

    private void seeCar(float x, float z, float w, float dt) {
        Car m = null;
        float near = 1f;
        for (Car c : cars) {
            if (c.seen == 0 || c.missed == 0) continue;
            float off = Math.abs(c.x - x) / 1.9f + Math.abs(c.z - z) / (3f + z * 0.25f);
            if (off < near) { near = off; m = c; }
        }
        if (m == null) {
            for (Car c : cars) if (c.seen == 0) { m = c; break; }
            if (m == null) return;
            m.x = x; m.z = z; m.w = w; m.vz = 0;
        } else {
            float err = z - m.z;
            m.z += err * 0.35f;
            m.vz = clamp(m.vz + err * 0.12f / Math.max(0.05f, dt), -40f, 40f);
            m.x += (x - m.x) * 0.35f;
            m.w += (w - m.w) * 0.2f;
        }
        m.seen = Math.min(30, m.seen + 1);
        m.missed = 0;
    }

    int floorAt(int x) { return floor[x]; } // for tests
    private static float clamp(float v, float a, float b) { return Math.max(a, Math.min(b, v)); }
}
