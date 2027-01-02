package com.carlauncher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.Collections;

/**
 * Feeds pictures of the car's camera to RoadVision, so the home screen can draw the road that is really ahead.
 * With all four views of a 360 camera it also builds the real view around the car. Pictures are never stored, never sent.
 */
final class RoadCamera {
    static final String[] PARTS = {"Whole picture", "Left half", "Right half", "Top left", "Top right", "Bottom left", "Bottom right"};
    static final String[] LENSES = {"Normal", "Wide (360 camera)", "Wide, looks down"};
    private static final int W = RoadVision.W, H = RoadVision.H, EVERY_MS = 115, REAL_MS = 60;

    /** What the home screen draws; filled by read(). */
    static final class View {
        final float[] x = new float[RoadVision.MAX_LINES];
        final boolean[] on = new boolean[RoadVision.MAX_LINES], solid = new boolean[RoadVision.MAX_LINES], yellow = new boolean[RoadVision.MAX_LINES];
        final float[] carX = new float[RoadVision.MAX_CARS], carZ = new float[RoadVision.MAX_CARS], carW = new float[RoadVision.MAX_CARS], carV = new float[RoadVision.MAX_CARS];
        final boolean[] carOn = new boolean[RoadVision.MAX_CARS];
        final float[] backX = new float[RoadVision.MAX_CARS], backZ = new float[RoadVision.MAX_CARS], backW = new float[RoadVision.MAX_CARS]; // behind us
        final boolean[] backOn = new boolean[RoadVision.MAX_CARS];
        float bend;
        long at;
    }

    interface Preview { void onPicture(byte[] grey, RoadVision seen); } // on the camera thread

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final View out = new View();
    private HandlerThread thread;
    private Handler work;
    private CameraDevice device;
    private ImageReader reader;
    private boolean wanted, opening;
    private int turn; // counts start/stop, so late callbacks of an old run are ignored
    private volatile boolean usable;
    private volatile long frameAt;
    private volatile String problem = "";
    Preview preview;

    private final RealView real = new RealView(lock);
    private volatile float[] scene;
    private volatile long realAt;

    /** All four views are known, so the surroundings can be shown as they are. */
    static boolean full(Context c) {
        return Prefs.integer(c, Prefs.ROAD_CAM_PART, 3) > 0 && Prefs.integer(c, Prefs.ROAD_CAM_REAR, 4) > 0
                && Prefs.integer(c, Prefs.ROAD_CAM_LEFT, 5) > 0 && Prefs.integer(c, Prefs.ROAD_CAM_RIGHT, 6) > 0;
    }

    void scene(float[] s) { if (!java.util.Arrays.equals(s, scene)) scene = s; }
    boolean realLive() { return wanted && SystemClock.elapsedRealtime() - realAt < 1500; }

    void drawReal(android.graphics.Canvas cv, android.graphics.RectF to, android.graphics.Paint p) {
        synchronized (lock) {
            android.graphics.Bitmap b = real.picture();
            if (b != null) cv.drawBitmap(b, null, to, p);
        }
    }

    // camera thread only
    private int[] parts;
    private float sideTilt, lensTilt;
    private long realMs;
    private float realMsCost;
    private int realCount;
    private RoadVision vision, rear;
    private int[] rearMap;
    private int rearPart;
    private boolean rearPlain;
    private long rearMs;
    private final byte[] y = new byte[W * H], cb = new byte[W * H / 4], cr = new byte[W * H / 4];
    private int[] map;
    private int mapW, mapH;
    private long lastMs, savedMs;
    private volatile String fitKey = "";
    private float costMs;

    RoadCamera(Context c) { this.c = c.getApplicationContext(); }

    static boolean chosen(Context c) { return Prefs.bool(c, Prefs.ROAD_CAM_ON, false) && !Prefs.str(c, Prefs.ROAD_CAM, "").isEmpty(); }
    static boolean allowed(Context c) { return c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }

    static String[] ids(Context c) {
        try {
            return ((CameraManager) c.getSystemService(Context.CAMERA_SERVICE)).getCameraIdList();
        } catch (Exception | AssertionError e) {
            return new String[0];
        }
    }

    static String label(Context c, String id) {
        String side = "";
        try {
            Integer f = ((CameraManager) c.getSystemService(Context.CAMERA_SERVICE)).getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (f != null) side = f == CameraCharacteristics.LENS_FACING_FRONT ? " · front" : f == CameraCharacteristics.LENS_FACING_BACK ? " · back" : " · external";
        } catch (Exception | AssertionError ignored) {}
        return "Camera " + id + side;
    }

    /** Our own lane is measured and the pictures are fresh. */
    boolean live() { return usable && SystemClock.elapsedRealtime() - frameAt < 1500; }
    boolean running() { return wanted; }
    String problem() { return problem; }
    float costMs() { return costMs; }

    void read(View v) {
        synchronized (lock) {
            System.arraycopy(out.x, 0, v.x, 0, v.x.length);
            System.arraycopy(out.on, 0, v.on, 0, v.on.length);
            System.arraycopy(out.solid, 0, v.solid, 0, v.solid.length);
            System.arraycopy(out.yellow, 0, v.yellow, 0, v.yellow.length);
            System.arraycopy(out.carX, 0, v.carX, 0, v.carX.length);
            System.arraycopy(out.carZ, 0, v.carZ, 0, v.carZ.length);
            System.arraycopy(out.carW, 0, v.carW, 0, v.carW.length);
            System.arraycopy(out.carV, 0, v.carV, 0, v.carV.length);
            System.arraycopy(out.carOn, 0, v.carOn, 0, v.carOn.length);
            System.arraycopy(out.backX, 0, v.backX, 0, v.backX.length);
            System.arraycopy(out.backZ, 0, v.backZ, 0, v.backZ.length);
            System.arraycopy(out.backW, 0, v.backW, 0, v.backW.length);
            System.arraycopy(out.backOn, 0, v.backOn, 0, v.backOn.length);
            v.bend = out.bend;
            v.at = out.at;
        }
    }

    /** Main thread. Safe to call again and again. */
    void start() {
        if (wanted) return;
        wanted = true;
        turn++;
        if (thread == null) {
            thread = new HandlerThread("road", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            work = new Handler(thread.getLooper());
        }
        main.post(watch);
    }

    void stop() {
        if (!wanted) return;
        wanted = false;
        turn++;
        main.removeCallbacks(watch);
        close();
        realAt = 0;
        if (work != null) work.post(real::release);
        if (thread != null) thread.quitSafely();
        thread = null;
        work = null;
    }

    private void close() {
        opening = false;
        usable = false;
        final CameraDevice d = device;
        final ImageReader r = reader;
        device = null;
        reader = null;
        try { if (d != null) d.close(); } catch (Exception ignored) {}
        if (r != null) {
            if (work != null) work.post(r::close); else r.close();
        }
    }

    /** Opens the camera, and again after another app used it or the pictures stopped. */
    private final Runnable watch = new Runnable() {
        private long openedAt;
        @Override public void run() {
            if (!wanted) return;
            long now = SystemClock.elapsedRealtime();
            if (device == null && !opening) {
                openedAt = now;
                open();
            } else if (now - Math.max(openedAt, frameAt) > 6000) {
                problem = "No picture from this camera";
                close();
            }
            main.postDelayed(this, 5000);
        }
    };

    @SuppressLint("MissingPermission")
    private void open() {
        String id = Prefs.str(c, Prefs.ROAD_CAM, "");
        if (id.isEmpty()) return;
        if (!allowed(c)) { problem = "Camera permission is off"; return; }
        final int run = turn;
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            StreamConfigurationMap sm = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] sizes = sm == null ? null : sm.getOutputSizes(ImageFormat.YUV_420_888);
            if (sizes == null || sizes.length == 0) { problem = "This camera gives no usable picture"; return; }
            // A part of the picture needs a larger one
            int want = Prefs.integer(c, Prefs.ROAD_CAM_PART, 3) == 0 && Prefs.integer(c, Prefs.ROAD_CAM_LENS, 2) == 0 ? 640 : 1280;
            Size best = sizes[0];
            for (Size s : sizes) if (score(s, want) < score(best, want)) best = s;
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION), facing = ch.get(CameraCharacteristics.LENS_FACING);
            int rot = so == null ? 0 : facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT ? so + screen(c) : so - screen(c);
            final int rotate = ((rot + Prefs.integer(c, Prefs.ROAD_CAM_TURN, 0)) % 360 + 360) % 360;
            final Range<Integer> fps = slowest(ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES));
            final int part = Prefs.integer(c, Prefs.ROAD_CAM_PART, 3), lens = Prefs.integer(c, Prefs.ROAD_CAM_LENS, 2);
            final String place = id + "/" + part + "/" + rotate + "/" + lens; // calibration belongs to this picture only
            fitKey = place;
            final ImageReader r = ImageReader.newInstance(best.getWidth(), best.getHeight(), ImageFormat.YUV_420_888, 2);
            work.post(() -> {
                vision = new RoadVision();
                String old = Prefs.str(c, Prefs.ROAD_CAM_FIT, "");
                if (old.startsWith(place + ";")) vision.recall(old.substring(place.length() + 1));
                rearPart = Prefs.integer(c, Prefs.ROAD_CAM_REAR, 4);
                rearPlain = Prefs.bool(c, Prefs.ROAD_CAM_REAR_PLAIN, false);
                rear = rearPart > 0 && preview == null ? new RoadVision() : null;
                rearMs = realMs = 0;
                parts = full(c) && preview == null && !Prefs.bool(c, Prefs.ROAD_CAM_DRAWN, false)
                        ? new int[]{part, rearPart, Prefs.integer(c, Prefs.ROAD_CAM_LEFT, 5), Prefs.integer(c, Prefs.ROAD_CAM_RIGHT, 6)} : null;
                sideTilt = Prefs.integer(c, Prefs.ROAD_CAM_SIDE_TILT, 40);
                lensTilt = lens == 2 ? 30f : 0f;
                map = null;
                lastMs = savedMs = 0;
            });
            r.setOnImageAvailableListener(ir -> picture(ir, rotate, part, lens), work);
            reader = r;
            opening = true;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (run != turn || reader != r) { d.close(); return; }
                    opening = false;
                    device = d;
                    session(d, r.getSurface(), fps);
                }
                @Override public void onDisconnected(CameraDevice d) { lost(d, "Another app is using the camera"); }
                @Override public void onError(CameraDevice d, int e) {
                    lost(d, e == ERROR_CAMERA_IN_USE || e == ERROR_MAX_CAMERAS_IN_USE ? "Another app is using the camera" : "The camera reported an error");
                }
                private void lost(CameraDevice d, String why) {
                    d.close();
                    if (run != turn || reader != r) return;
                    problem = why;
                    close();
                }
            }, main);
        } catch (CameraAccessException e) {
            problem = e.getReason() == CameraAccessException.CAMERA_IN_USE ? "Another app is using the camera" : "The camera is not available";
            close();
        } catch (Exception | AssertionError e) {
            problem = "This car unit does not share its camera";
            close();
        }
    }

    @SuppressWarnings("deprecation")
    private static int screen(Context c) { return ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRotation() * 90; }

    private static int score(Size s, int want) { return Math.abs(s.getWidth() - want) * 3 + s.getHeight() + (s.getWidth() < 320 ? 9000 : 0); }

    private static Range<Integer> slowest(Range<Integer>[] all) {
        Range<Integer> b = null;
        if (all != null) for (Range<Integer> r : all)
            if (r.getUpper() >= 10 && (b == null || r.getUpper() < b.getUpper() || (r.getUpper().equals(b.getUpper()) && r.getLower() < b.getLower()))) b = r;
        return b;
    }

    @SuppressWarnings("deprecation")
    private void session(CameraDevice d, final Surface s, Range<Integer> fps) {
        try {
            d.createCaptureSession(Collections.singletonList(s), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession cs) {
                    if (device != d) return;
                    try {
                        CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(s);
                        if (fps != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps);
                        cs.setRepeatingRequest(b.build(), null, main);
                    } catch (Exception e) { problem = "The camera did not start"; close(); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession cs) {
                    if (device != d) return;
                    problem = "The camera did not start";
                    close();
                }
            }, main);
        } catch (Exception e) {
            problem = "The camera did not start";
            close();
        }
    }

    // ---- Camera thread ----

    private void picture(ImageReader r, int rotate, int part, int lens) {
        try (Image im = r.acquireLatestImage()) {
            if (im == null) return;
            long now = SystemClock.elapsedRealtime();
            float[] s = scene;
            if (parts != null && s != null && now - realMs >= REAL_MS) {
                realMs = now;
                float down = 24f, high = 0.72f; // a usual place, until the lanes have shown the true one
                if (vision.proven) {
                    down = Math.max(5f, Math.min(50f, lensTilt + (float) Math.toDegrees(Math.atan((H / 2f - vision.vy) / 265f))));
                    high = vision.camH;
                }
                long t = System.nanoTime();
                boolean done = real.draw(im, s, rotate, parts, !rearPlain, down, high, sideTilt);
                realMsCost += ((System.nanoTime() - t) / 1e6f - realMsCost) * 0.1f;
                if (done) { realAt = now; problem = ""; }
                if (++realCount % 200 == 0) android.util.Log.i("CarLauncher", "360 view takes " + realMsCost + " ms, lanes " + costMs + " ms");
            }
            if (now - lastMs < EVERY_MS) return;
            float dt = lastMs == 0 ? 0.12f : Math.min(1f, (now - lastMs) / 1000f);
            lastMs = now;
            long t = System.nanoTime();
            if (map == null || mapW != im.getWidth() || mapH != im.getHeight()) {
                mapW = im.getWidth();
                mapH = im.getHeight();
                map = lookup(mapW, mapH, rotate, part, lens);
                rearMap = rear == null ? null : lookup(mapW, mapH, rotate, rearPart, lens);
            }
            shrink(im, map);
            vision.process(y, cb, cr, dt);
            if (rear != null && now - rearMs > 200) { // every second picture
                shrink(im, rearMap);
                rear.process(y, cb, cr, rearMs == 0 ? 0.23f : Math.min(1f, (now - rearMs) / 1000f));
                rearMs = now;
            }
            costMs += ((System.nanoTime() - t) / 1e6f - costMs) * 0.1f;
            publish(now);
            if (now - savedMs > 60_000) {
                String fit = vision.learned();
                if (fit != null) Prefs.setStr(c, Prefs.ROAD_CAM_FIT, fitKey + ";" + fit);
                savedMs = fit != null ? now : now - 50_000;
            }
            Preview p = preview;
            if (p != null) p.onPicture(y, vision);
        } catch (IllegalStateException | IndexOutOfBoundsException ignored) { // closed meanwhile
        }
    }

    /** For every pixel of the small picture, its place in the camera picture as y << 16 | x, or -1 outside. */
    static int[] lookup(int w, int h, int rotate, int part, int lens) {
        int[] m = new int[W * H];
        boolean side = rotate % 180 != 0;
        float uw = side ? h : w, uh = side ? w : h; // upright size
        float px = part == 2 || part == 4 || part == 6 ? uw / 2 : 0, py = part >= 5 ? uh / 2 : 0;
        float pw = part == 0 ? uw : uw / 2, ph = part >= 3 ? uh / 2 : uh;
        float fill = Math.min(pw / W, ph / H), fe = pw / (float) Math.toRadians(170), tilt = (float) Math.toRadians(lens == 2 ? 30 : 0);
        double sin = Math.sin(tilt), cos = Math.cos(tilt);
        for (int j = 0; j < H; j++) for (int i = 0; i < W; i++) {
            float a = i - W / 2f + 0.5f, b = j - H / 2f + 0.5f;
            if (lens == 0) {
                a *= fill;
                b *= fill;
            } else { // straightens the wide lens; the second kind also looks up again to the horizon
                double dx = a / 265.0, dy = b / 265.0, vy = dy * cos - sin, vz = dy * sin + cos;
                double r = Math.hypot(dx, vy), k = r < 1e-6 ? fe : Math.atan2(r, vz) / r * fe;
                a = (float) (dx * k);
                b = (float) (vy * k);
            }
            int u = (int) (px + pw / 2 + a), v = (int) (py + ph / 2 + b), x, z;
            if (u < px || v < py || u >= px + pw || v >= py + ph) { m[j * W + i] = -1; continue; }
            switch (rotate) {
                case 90: x = v; z = h - 1 - u; break;
                case 180: x = w - 1 - u; z = h - 1 - v; break;
                case 270: x = w - 1 - v; z = u; break;
                default: x = u; z = v;
            }
            m[j * W + i] = Math.max(0, Math.min(h - 2, z)) << 16 | Math.max(0, Math.min(w - 2, x));
        }
        return m;
    }

    private void shrink(Image im, int[] map) {
        Image.Plane[] p = im.getPlanes();
        ByteBuffer a = p[0].getBuffer(), b = p[1].getBuffer(), d = p[2].getBuffer();
        int ys = p[0].getRowStride(), yp = p[0].getPixelStride(), cs = p[1].getRowStride(), cp = p[1].getPixelStride();
        int i = 0;
        for (int j = 0; j < H; j++) for (int q = 0; q < W; q++, i++) {
            int m = map[i];
            boolean colour = (j & 1) == 0 && (q & 1) == 0;
            int k = (j >> 1) * (W / 2) + (q >> 1);
            if (m < 0) {
                y[i] = 0;
                if (colour) cb[k] = cr[k] = (byte) 128;
                continue;
            }
            int x = m & 0xFFFF, z = m >> 16, o = z * ys + x * yp;
            y[i] = (byte) (((a.get(o) & 255) + (a.get(o + yp) & 255) + (a.get(o + ys) & 255) + (a.get(o + ys + yp) & 255)) >> 2);
            if (colour) {
                int e = (z >> 1) * cs + (x >> 1) * cp;
                cb[k] = b.get(e);
                cr[k] = d.get(e);
            }
        }
    }

    private void publish(long now) {
        synchronized (lock) {
            for (int i = 0; i < out.x.length; i++) {
                RoadVision.Line l = vision.lines[i];
                out.on[i] = l.sure();
                out.x[i] = l.x;
                out.solid[i] = l.solid;
                out.yellow[i] = l.yellow;
            }
            for (int i = 0; i < out.carX.length; i++) {
                RoadVision.Car v = vision.cars[i];
                out.carOn[i] = v.sure();
                out.carX[i] = v.x;
                out.carZ[i] = v.z;
                out.carW[i] = v.w;
                out.carV[i] = v.vz;
            }
            for (int i = 0; i < out.backX.length; i++) {
                out.backOn[i] = rear != null && rear.usable && rear.cars[i].sure();
                if (!out.backOn[i]) continue;
                out.backX[i] = rearPlain ? -rear.cars[i].x : rear.cars[i].x;
                out.backZ[i] = rear.cars[i].z;
                out.backW[i] = rear.cars[i].w;
            }
            out.bend = vision.bend;
            out.at = now;
        }
        problem = "";
        usable = vision.usable;
        frameAt = now;
    }
}
