package com.carlauncher;

import android.graphics.Bitmap;
import android.media.Image;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * The real surroundings from the four views of a 360 camera, seen from above and behind the car.
 * The live pictures are laid over the ground and a wall around the car on the graphics chip. All calls on the camera thread.
 */
final class RealView {
    private static final int NX = 48, NY = 44;
    private static final float SIDE = 9f, AHEAD = 22f, BEHIND = 12f; // metres to where the ground bends up
    private static final float[][] CAM = {{0, 0.72f, 2.2f, 0}, {0, 0.85f, -2.0f, 180}, {-0.95f, 1f, 1f, -90}, {0.95f, 1f, 1f, 90}}; // right, up, ahead, direction

    private EGLDisplay dpy;
    private EGLContext ctx;
    private EGLSurface surf;
    private EGLConfig cfg;
    private int prog, texY, texU, texV, w, h, yW, yH, cW, cH, cFmt;
    private final int[] vbo = new int[4], ibo = new int[4], count = new int[4];
    private ByteBuffer pixels;
    private Bitmap back, front; // swapped under the lock
    private final Object lock;
    boolean failed;
    private String meshKey = "";

    RealView(Object lock) { this.lock = lock; }

    /** Call under the lock. */
    Bitmap picture() { return front; }

    /** scene: width, height, focal length, horizon, eye height, distance from the eye to the car's tail. */
    boolean draw(Image im, float[] scene, int rotate, int[] parts, boolean rearMirrored, float pitch, float height, float sidePitch) {
        if (failed) return false;
        try {
            size(Math.round(scene[0]), Math.round(scene[1]));
            Image.Plane[] p = im.getPlanes();
            int ih = im.getHeight(), ys = p[0].getRowStride(), cs = p[1].getRowStride(), cp = p[1].getPixelStride();
            int fmt = cp == 2 ? GLES20.GL_LUMINANCE_ALPHA : GLES20.GL_LUMINANCE;
            if (ys != yW || ih - 1 != yH || cs / cp != cW || fmt != cFmt) { // the last row may be cut short, so it is left out
                yW = ys; yH = ih - 1; cW = cs / cp; cH = ih / 2 - 1; cFmt = fmt;
                alloc(texY, GLES20.GL_LUMINANCE, yW, yH);
                alloc(texU, fmt, cW, cH);
                alloc(texV, fmt, cW, cH);
                meshKey = "";
            }
            load(0, texY, GLES20.GL_LUMINANCE, yW, yH, p[0].getBuffer());
            load(1, texU, fmt, cW, cH, p[1].getBuffer());
            load(2, texV, fmt, cW, cH, p[2].getBuffer());
            String key = java.util.Arrays.toString(scene) + rotate + java.util.Arrays.toString(parts) + rearMirrored
                    + Math.round(pitch / 1.5f) + "/" + Math.round(height / 0.1f) + "/" + sidePitch;
            if (!key.equals(meshKey)) {
                long t = System.nanoTime();
                for (int k = 0; k < 4; k++) count[k] = 0;
                mesh(scene, im.getWidth(), ih, rotate, parts, rearMirrored, new float[]{pitch, pitch, sidePitch, sidePitch}, height);
                meshKey = key;
                android.util.Log.i("CarLauncher", "360 view laid out in " + (System.nanoTime() - t) / 1000000 + " ms");
            }
            GLES20.glViewport(0, 0, w, h);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(prog);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "cs"), yW / (2f * cW));
            for (int k = 0; k < 4; k++) {
                if (count[k] == 0) continue;
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[k]);
                GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo[k]);
                GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 20, 0);
                GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, 20, 8);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, count[k], GLES20.GL_UNSIGNED_SHORT, 0);
            }
            pixels.rewind();
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) throw new IllegalStateException("gl");
            pixels.rewind();
            if (back == null || back.getWidth() != w || back.getHeight() != h) back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            back.copyPixelsFromBuffer(pixels);
            synchronized (lock) {
                Bitmap t = front;
                front = back;
                back = t;
            }
            return true;
        } catch (RuntimeException | OutOfMemoryError e) { // this unit's graphics cannot do it: the drawn road stays
            android.util.Log.w("CarLauncher", "360 view off: " + e);
            failed = true;
            release();
            return false;
        }
    }

    void release() {
        if (dpy != null) {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surf != null) EGL14.eglDestroySurface(dpy, surf);
            if (ctx != null) EGL14.eglDestroyContext(dpy, ctx);
            EGL14.eglReleaseThread();
        }
        dpy = null;
        ctx = null;
        surf = null;
        pixels = null;
        mine[0] = mine[1] = mine[2] = null;
        back = null;
        prog = yW = 0;
        synchronized (lock) { front = null; }
    }

    private void size(int nw, int nh) {
        if (surf != null && nw == w && nh == h) return;
        if (dpy == null) {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] v = new int[2];
            if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw new IllegalStateException("egl");
            EGLConfig[] cs = new EGLConfig[1];
            EGL14.eglChooseConfig(dpy, new int[]{EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE}, 0, cs, 0, 1, v, 0);
            cfg = cs[0];
            if (v[0] == 0 || cfg == null) throw new IllegalStateException("no config");
            ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        }
        EGLSurface old = surf;
        surf = EGL14.eglCreatePbufferSurface(dpy, cfg, new int[]{EGL14.EGL_WIDTH, nw, EGL14.EGL_HEIGHT, nh, EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new IllegalStateException("current");
        if (old != null) EGL14.eglDestroySurface(dpy, old);
        w = nw;
        h = nh;
        pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        if (prog == 0) program();
    }

    private void program() {
        prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 p;attribute vec3 t;varying vec3 q;void main(){q=t;gl_Position=vec4(p,0.0,1.0);}"));
        GLES20.glAttachShader(prog, shader(GLES20.GL_FRAGMENT_SHADER,
                "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
                + "varying vec3 q;uniform sampler2D y,u,v;uniform float cs;void main(){vec2 c=vec2(q.x*cs,q.y);float l=texture2D(y,q.xy).r,b=texture2D(u,c).r-0.5,r=texture2D(v,c).r-0.5;"
                + "gl_FragColor=vec4(clamp(vec3(l+1.402*r,l-0.344*b-0.714*r,l+1.772*b),0.0,1.0)*q.z,q.z);}"));
        GLES20.glBindAttribLocation(prog, 0, "p");
        GLES20.glBindAttribLocation(prog, 1, "t");
        GLES20.glLinkProgram(prog);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("link");
        GLES20.glUseProgram(prog);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "y"), 0);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "u"), 1);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "v"), 2);
        int[] t = new int[3];
        GLES20.glGenTextures(3, t, 0);
        texY = t[0];
        texU = t[1];
        texV = t[2];
        GLES20.glGenBuffers(4, vbo, 0);
        GLES20.glGenBuffers(4, ibo, 0);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glEnableVertexAttribArray(1);
        GLES20.glEnable(GLES20.GL_BLEND); // the shares of the views add up to one
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }

    private static void alloc(int tex, int fmt, int tw, int th) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, fmt, tw, th, 0, fmt, GLES20.GL_UNSIGNED_BYTE, null);
    }

    private final ByteBuffer[] mine = new ByteBuffer[3];

    /** Copies first: some graphics drivers hang on memory that belongs to the camera. */
    private void load(int unit, int tex, int fmt, int tw, int th, ByteBuffer b) {
        int n = tw * th * (fmt == GLES20.GL_LUMINANCE ? 1 : 2);
        if (mine[unit] == null || mine[unit].capacity() != n) mine[unit] = ByteBuffer.allocateDirect(n);
        ByteBuffer to = mine[unit];
        to.clear();
        b.rewind();
        b.limit(Math.min(b.capacity(), n));
        to.put(b);
        b.clear();
        to.rewind();
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, tw, th, fmt, GLES20.GL_UNSIGNED_BYTE, to);
    }

    private void mesh(float[] scene, int iw, int ih, int rotate, int[] parts, boolean mirrored, float[] pitch, float height) {
        int n = (NX + 1) * (NY + 1);
        float[][] v = new float[4][n * 5];
        float[] at = new float[3], uv = new float[3];
        for (int j = 0, i = 0; j <= NY; j++) for (int q = 0; q <= NX; q++, i++) {
            ground(scene, scene[0] * q / NX, scene[1] * j / NY, at);
            float sum = 0;
            for (int k = 0; k < 4; k++) {
                look(k, at, iw, ih, rotate, parts[k], k == 1 && mirrored, pitch[k], k == 0 ? height : CAM[k][1], uv);
                int o = i * 5;
                v[k][o] = 2f * q / NX - 1f;
                v[k][o + 1] = 2f * j / NY - 1f; // upside down, so the picture is read out the right way up
                v[k][o + 2] = uv[0] / yW;
                v[k][o + 3] = uv[1] / yH;
                v[k][o + 4] = uv[2];
                sum += uv[2];
            }
            if (sum > 0) for (int k = 0; k < 4; k++) v[k][i * 5 + 4] /= sum;
        }
        for (int k = 0; k < 4; k++) {
            short[] e = new short[NX * NY * 6];
            int m = 0;
            for (int j = 0; j < NY; j++) for (int q = 0; q < NX; q++) {
                int a = j * (NX + 1) + q, b = a + 1, c = a + NX + 1, d = c + 1;
                if (v[k][a * 5 + 4] + v[k][b * 5 + 4] + v[k][c * 5 + 4] + v[k][d * 5 + 4] <= 0) continue;
                e[m++] = (short) a; e[m++] = (short) b; e[m++] = (short) c;
                e[m++] = (short) b; e[m++] = (short) d; e[m++] = (short) c;
            }
            count[k] = m;
            FloatBuffer fb = ByteBuffer.allocateDirect(v[k].length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(v[k]).rewind();
            ShortBuffer sb = ByteBuffer.allocateDirect(Math.max(1, m) * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            sb.put(e, 0, m).rewind();
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[k]);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, v[k].length * 4, fb, GLES20.GL_STATIC_DRAW);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo[k]);
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, m * 2, sb, GLES20.GL_STATIC_DRAW);
        }
    }

    /** Height of the ground at a place: flat around the car, rising further out. */
    private static double wall(double x, double z) {
        double a = x / SIDE, b = (z - 1) / (z > 1 ? AHEAD : BEHIND), d = Math.sqrt(a * a + b * b) - 1;
        return d <= 0 ? 0 : d * d * 12;
    }

    /** Where the look through a point of the pane meets the ground or the wall: metres right, up and ahead of the car's middle. */
    static void ground(float[] s, float px, float py, float[] out) {
        double rx = (px - s[0] / 2) / s[2], ry = -(py - s[3]) / s[2];
        double hit = ry < 0 ? -s[4] / ry : 1e9; // where it meets flat ground
        if (hit > 500 || wall(rx * hit, hit - s[5] - 2) > 0) { // it meets the wall before
            double lo = 1, hi = 1;
            while (hi < 500 && s[4] + ry * hi > wall(rx * hi, hi - s[5] - 2)) { lo = hi; hi *= 1.12; }
            for (int i = 0; i < 9; i++) {
                double m = (lo + hi) / 2;
                if (s[4] + ry * m > wall(rx * m, m - s[5] - 2)) lo = m; else hi = m;
            }
            hit = hi;
        }
        double x = rx * hit, y = Math.max(0, s[4] + ry * hit), z = hit - s[5] - 2;
        if (y < 0.3 && Math.abs(x) < 1 && z > -2.3 && z < 2.5) z = z > 0.1 ? 2.5 : -2.3; // no camera sees under the car
        out[0] = (float) x;
        out[1] = (float) y;
        out[2] = (float) z;
    }

    /** The place of that point in view k of the camera picture, and how much this view counts there. */
    static void look(int k, float[] at, int w, int h, int rotate, int part, boolean mirrored, float pitch, float height, float[] out) {
        double dx = at[0] - CAM[k][0], dy = at[1] - height, dz = at[2] - CAM[k][2], yaw = Math.toRadians(CAM[k][3]), p = Math.toRadians(pitch);
        double x = dx * Math.cos(yaw) - dz * Math.sin(yaw), z = dx * Math.sin(yaw) + dz * Math.cos(yaw);
        double y = dy * Math.cos(p) + z * Math.sin(p), q = -dy * Math.sin(p) + z * Math.cos(p);
        boolean side = rotate % 180 != 0;
        float uw = side ? h : w, uh = side ? w : h, pw = part == 0 ? uw : uw / 2, ph = part >= 3 ? uh / 2 : uh;
        float ox = part == 2 || part == 4 || part == 6 ? uw / 2 : 0, oy = part >= 5 ? uh / 2 : 0;
        double m = Math.max(1e-6, Math.hypot(x, y)), r = Math.atan2(m, q) * pw / Math.toRadians(170);
        double a = x / m * r, b = -y / m * r;
        if (mirrored) a = -a;
        double edge = Math.min(pw / 2 - Math.abs(a), ph / 2 - Math.abs(b)) - 3, ahead = z / Math.hypot(Math.hypot(x, z), 0.3);
        double share = edge <= 0 || ahead <= 0.02 || r > pw * 0.52 ? 0 : Math.pow(ahead, 6) * Math.min(1, edge / (pw * 0.03));
        float u = ox + (float) Math.max(1, Math.min(pw - 2, pw / 2 + a)), v = oy + (float) Math.max(1, Math.min(ph - 2, ph / 2 + b));
        switch (rotate) {
            case 90: out[0] = v; out[1] = h - 1 - u; break;
            case 180: out[0] = w - 1 - u; out[1] = h - 1 - v; break;
            case 270: out[0] = w - 1 - v; out[1] = u; break;
            default: out[0] = u; out[1] = v;
        }
        out[2] = (float) share;
    }
}
