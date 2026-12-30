package com.carlauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;

import java.io.File;
import java.util.ArrayDeque;

/**
 * Clean Canvas side-profile car artwork (hatchback, SUV, sedan, coupe) facing left,
 * plus optional custom photo support with plain-background cutout.
 */
final class CarArt {
    static final String[] SHAPES = {"Hatchback", "SUV", "Sedan", "Coupe", "Custom photo"};
    static final int[] COLORS = {
            0xFFFFFFFF, 0xFFBDC3C7, 0xFF7B8187, 0xFF2D3338,
            0xFFC62828, 0xFF2C66A6, 0xFF5D6D2E, 0xFFD97824
    };
    private static final int ART_W = 360, ART_H = 180;

    private final Context c;
    private Bitmap cache;
    private String cacheKey = "";

    CarArt(Context c) { this.c = c.getApplicationContext(); }

    Bitmap get(String shape, int color, boolean night) {
        File custom = new File(c.getFilesDir(), "car.png");
        String norm = shape == null ? "suv" : shape.toLowerCase();
        String key = norm + "|" + color + "|" + night + "|" + ("custom".equals(norm) ? custom.lastModified() : 0);
        if (cache != null && key.equals(cacheKey)) return cache;
        if (cache != null) { cache.recycle(); cache = null; }
        cacheKey = key;
        Bitmap b = Bitmap.createBitmap(ART_W, ART_H, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        if ("custom".equals(norm) && custom.exists()) {
            Bitmap src = loadFile(custom);
            if (src != null) {
                Bitmap clean = removePlainBackground(src);
                float scale = Math.min((float) ART_W / clean.getWidth(), (float) ART_H / clean.getHeight());
                int dw = Math.max(1, (int) (clean.getWidth() * scale));
                int dh = Math.max(1, (int) (clean.getHeight() * scale));
                cv.drawBitmap(clean, null,
                        new RectF((ART_W - dw) / 2f, (ART_H - dh) / 2f, (ART_W + dw) / 2f, (ART_H + dh) / 2f), null);
                if (clean != src) clean.recycle();
                if (src != clean) src.recycle();
                cache = b;
                return cache;
            }
        }
        drawShape(cv, norm, color, night);
        cache = b;
        return cache;
    }

    private static Bitmap loadFile(File f) {
        try { return BitmapFactory.decodeFile(f.getAbsolutePath()); } catch (Exception e) { return null; }
    }

    private static Bitmap removePlainBackground(Bitmap src) {
        int max = 280;
        float scale = Math.min(1f, (float) max / Math.max(src.getWidth(), src.getHeight()));
        Bitmap b = scale < 1f
                ? Bitmap.createScaledBitmap(src, Math.max(1, (int) (src.getWidth() * scale)),
                        Math.max(1, (int) (src.getHeight() * scale)), true)
                : src;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        boolean[] bg = new boolean[px.length];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int corner = px[0];
        for (int i = 0; i < px.length; i++) {
            if (i < w || i >= px.length - w || i % w == 0 || i % w == w - 1) {
                if (close(px[i], corner, 52) && !bg[i]) { bg[i] = true; q.add(i); }
            }
        }
        while (!q.isEmpty()) {
            int i = q.poll();
            int x = i % w, y = i / w;
            int[] nb = {x > 0 ? i - 1 : -1, x < w - 1 ? i + 1 : -1, y > 0 ? i - w : -1, y < h - 1 ? i + w : -1};
            for (int n : nb) {
                if (n >= 0 && !bg[n] && close(px[n], corner, 52)) { bg[n] = true; q.add(n); }
            }
        }
        int kept = 0;
        for (int i = 0; i < px.length; i++) {
            if (bg[i]) px[i] = 0; else kept++;
        }
        if (kept < px.length / 25) return b;
        b.setPixels(px, 0, w, 0, 0, w, h);
        return b;
    }

    private static boolean close(int a, int b, int tol) {
        return Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) <= tol
                && Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)) <= tol
                && Math.abs((a & 255) - (b & 255)) <= tol;
    }

    private static int shade(int color, float factor) {
        int r = Math.min(255, Math.max(0, Math.round(Color.red(color) * factor)));
        int g = Math.min(255, Math.max(0, Math.round(Color.green(color) * factor)));
        int b = Math.min(255, Math.max(0, Math.round(Color.blue(color) * factor)));
        return Color.argb(255, r, g, b);
    }

    /** Side-profile car illustration facing left, matching clean minimalist dashboard style. */
    static void drawShape(Canvas cv, String shape, int color, boolean night) {
        cv.save();
        cv.scale(ART_W / 360f, ART_H / 180f);

        boolean suv = "suv".equals(shape);
        boolean hatch = "hatch".equals(shape) || "hatchback".equals(shape);
        boolean coupe = "coupe".equals(shape);

        int topCol = shade(color, 1.08f);
        int midCol = color;
        int lowCol = shade(color, 0.78f);
        int deepCol = shade(color, 0.62f);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);

        // Ground shadow (subtle)
        p.setColor(night ? 0x55000000 : 0x22000000);
        cv.drawOval(new RectF(32, 148, 328, 162), p);

        // Roof rails for SUV
        if (suv) {
            p.setColor(shade(color, 0.55f));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3.5f);
            cv.drawLine(158, 32, 286, 32, p);
            p.setStyle(Paint.Style.FILL);
            cv.drawRect(168, 32, 174, 42, p);
            cv.drawRect(272, 32, 278, 42, p);
        }

        // Main body path (facing left)
        Path body = new Path();
        if (suv) {
            body.moveTo(46, 128);
            body.quadTo(36, 120, 42, 92);
            body.quadTo(48, 78, 72, 74);
            body.lineTo(116, 68);
            body.quadTo(138, 40, 162, 38);
            body.lineTo(286, 38);
            body.quadTo(306, 40, 314, 72);
            body.quadTo(322, 98, 316, 124);
            body.quadTo(312, 134, 296, 135);
            body.lineTo(62, 135);
            body.close();
        } else if (hatch) {
            body.moveTo(44, 128);
            body.quadTo(34, 118, 42, 92);
            body.quadTo(52, 76, 86, 70);
            body.lineTo(124, 65);
            body.quadTo(154, 38, 188, 37);
            body.lineTo(272, 38);
            body.quadTo(298, 42, 310, 74);
            body.quadTo(320, 100, 312, 126);
            body.quadTo(308, 134, 292, 135);
            body.lineTo(60, 135);
            body.close();
        } else if (coupe) {
            body.moveTo(36, 128);
            body.quadTo(28, 118, 38, 94);
            body.quadTo(52, 80, 96, 75);
            body.lineTo(130, 71);
            body.quadTo(166, 44, 206, 44);
            body.quadTo(246, 44, 290, 72);
            body.lineTo(316, 78);
            body.quadTo(328, 94, 320, 124);
            body.quadTo(314, 134, 298, 135);
            body.lineTo(54, 135);
            body.close();
        } else { // sedan
            body.moveTo(36, 128);
            body.quadTo(28, 118, 38, 92);
            body.quadTo(50, 76, 90, 72);
            body.lineTo(126, 68);
            body.quadTo(156, 40, 188, 39);
            body.lineTo(242, 39);
            body.quadTo(272, 44, 292, 70);
            body.lineTo(318, 76);
            body.quadTo(328, 94, 320, 124);
            body.quadTo(314, 134, 298, 135);
            body.lineTo(54, 135);
            body.close();
        }

        p.setColor(0xFFFFFFFF);
        p.setShader(new LinearGradient(0, 36, 0, 136,
                new int[]{topCol, midCol, lowCol}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        cv.drawPath(body, p);
        p.setShader(null);

        // Lower body trim / skirt
        p.setColor(0xFF1F2326);
        Path skirt = new Path();
        skirt.moveTo(120, 128);
        skirt.lineTo(244, 128);
        skirt.lineTo(244, 137);
        skirt.lineTo(120, 137);
        skirt.close();
        cv.drawPath(skirt, p);
        cv.drawRoundRect(new RectF(34, 124, 62, 135), 4, 4, p);
        cv.drawRoundRect(new RectF(294, 123, 320, 134), 4, 4, p);

        // Subtle side crease highlight
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(shade(color, 1.12f));
        p.setAlpha(110);
        cv.drawLine(98, 96, 276, 90, p);
        p.setColor(deepCol);
        p.setAlpha(120);
        p.setStrokeWidth(1.4f);
        cv.drawLine(126, 108, 250, 104, p);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);

        // Windows (front & rear separated by B-pillar)
        int glassFill = night ? 0xFF28313A : 0xFF2E3740;
        p.setColor(glassFill);
        Path frontWin = new Path();
        Path rearWin = new Path();
        if (suv) {
            frontWin.moveTo(128, 72);
            frontWin.lineTo(158, 46);
            frontWin.lineTo(208, 46);
            frontWin.lineTo(208, 73);
            frontWin.close();
            rearWin.moveTo(217, 46);
            rearWin.lineTo(286, 46);
            rearWin.lineTo(300, 72);
            rearWin.lineTo(217, 73);
            rearWin.close();
        } else if (hatch) {
            frontWin.moveTo(132, 71);
            frontWin.lineTo(170, 45);
            frontWin.lineTo(214, 45);
            frontWin.lineTo(214, 72);
            frontWin.close();
            rearWin.moveTo(223, 45);
            rearWin.lineTo(268, 46);
            rearWin.lineTo(292, 71);
            rearWin.lineTo(223, 72);
            rearWin.close();
        } else {
            frontWin.moveTo(132, 71);
            frontWin.lineTo(172, 48);
            frontWin.lineTo(212, 48);
            frontWin.lineTo(212, 72);
            frontWin.close();
            rearWin.moveTo(221, 48);
            rearWin.lineTo(248, 49);
            rearWin.lineTo(276, 70);
            rearWin.lineTo(221, 72);
            rearWin.close();
        }
        cv.drawPath(frontWin, p);
        cv.drawPath(rearWin, p);

        // Door seam lines & handles
        p.setColor(deepCol);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        cv.drawLine(212, 74, 212, 127, p);
        p.setStyle(Paint.Style.FILL);
        cv.drawRoundRect(new RectF(192, 84, 206, 89), 2.5f, 2.5f, p);
        if (!coupe) cv.drawRoundRect(new RectF(260, 82, 274, 87), 2.5f, 2.5f, p);

        // Side mirror
        p.setColor(shade(color, 0.85f));
        cv.drawOval(new RectF(132, 66, 148, 76), p);

        // Headlight (left) & Taillight (right)
        p.setColor(0xFFF5F3E6);
        Path hl = new Path();
        hl.moveTo(40, 84);
        hl.quadTo(56, 78, 72, 82);
        hl.quadTo(62, 92, 42, 92);
        hl.close();
        cv.drawPath(hl, p);

        p.setColor(0xFFD32F2F);
        Path tl = new Path();
        tl.moveTo(314, 78);
        tl.lineTo(294, 76);
        tl.quadTo(290, 86, 298, 90);
        tl.lineTo(316, 90);
        tl.close();
        cv.drawPath(tl, p);

        // Wheel arches & wheels
        float[] wx = {92f, 268f};
        float wy = 132f;
        for (float cx : wx) {
            // Arch cutout
            p.setColor(0xFF151719);
            cv.drawCircle(cx, wy - 2, 31, p);
            // Tire
            p.setColor(0xFF232629);
            cv.drawCircle(cx, wy, 26, p);
            // Alloy rim outer
            p.setColor(0xFF8C9298);
            cv.drawCircle(cx, wy, 17, p);
            // Inner brake cavity
            p.setColor(0xFF3E4348);
            cv.drawCircle(cx, wy, 14, p);
            // 5 alloy spokes
            p.setColor(0xFFC5C9CC);
            for (int k = 0; k < 5; k++) {
                double ang = k * Math.PI * 2.0 / 5.0 - Math.PI / 2.0;
                cv.save();
                cv.rotate((float) Math.toDegrees(ang), cx, wy);
                cv.drawRoundRect(new RectF(cx - 2.6f, wy - 15.5f, cx + 2.6f, wy - 2f), 1.5f, 1.5f, p);
                cv.restore();
            }
            // Hub cap
            p.setColor(0xFF7B8187);
            cv.drawCircle(cx, wy, 4.5f, p);
        }

        cv.restore();
    }
}
