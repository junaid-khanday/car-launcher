package com.carlauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Thin line icons for the Settings menu, drawn on a 24x24 grid. */
final class SectionIcon extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final String section;

    SectionIcon(Context c, String section, int color) {
        super(c);
        this.section = section;
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(1.7f);
    }

    private void lines(float... v) {
        path.moveTo(v[0], v[1]);
        for (int i = 2; i < v.length; i += 2) path.lineTo(v[i], v[i + 1]);
    }

    @Override protected void onDraw(Canvas cv) {
        cv.scale(getWidth() / 24f, getHeight() / 24f);
        path.reset();
        switch (section) {
            case "Software update":
                lines(12, 4, 12, 15); lines(7.5f, 10.5f, 12, 15, 16.5f, 10.5f); lines(5, 20, 19, 20);
                break;
            case "Display & look":
                path.addRoundRect(3, 5, 21, 17, 2, 2, Path.Direction.CW); lines(9, 20.5f, 15, 20.5f);
                break;
            case "Vehicle":
                lines(3, 12, 6, 6, 18, 6, 21, 12, 21, 18, 3, 18, 3, 12, 21, 12); lines(6.5f, 15, 8, 15); lines(16, 15, 17.5f, 15);
                break;
            case "Region & location":
                path.addCircle(12, 10, 2.5f, Path.Direction.CW);
                path.moveTo(12, 21); path.cubicTo(7, 15.5f, 5, 13, 5, 10); path.cubicTo(5, 1, 19, 1, 19, 10); path.cubicTo(19, 13, 17, 15.5f, 12, 21);
                break;
            case "360 view":
                path.addRoundRect(9.5f, 7.5f, 14.5f, 16.5f, 1.8f, 1.8f, Path.Direction.CW); path.addArc(3, 3, 21, 21, -60, 120); path.addArc(3, 3, 21, 21, 120, 120);
                break;
            case "Welcome sound":
                lines(4, 9.5f, 7.5f, 9.5f, 12, 5.5f, 12, 18.5f, 7.5f, 14.5f, 4, 14.5f, 4, 9.5f);
                path.addArc(9, 7, 18, 17, -50, 100); path.addArc(8, 4, 22, 20, -45, 90);
                break;
            case "Driving":
                path.addCircle(12, 12, 9, Path.Direction.CW); path.addCircle(12, 12, 2.3f, Path.Direction.CW);
                lines(3.3f, 11, 9.7f, 11.5f); lines(20.7f, 11, 14.3f, 11.5f); lines(12, 14.3f, 12, 21);
                break;
            case "Shortcuts":
                for (int i = 0; i < 4; i++) {
                    float x = i % 2 == 0 ? 4 : 13.5f, y = i < 2 ? 4 : 13.5f;
                    path.addRoundRect(x, y, x + 6.5f, y + 6.5f, 1.5f, 1.5f, Path.Direction.CW);
                }
                break;
            case "Engine & tools":
                lines(3, 12, 7, 12, 9.5f, 6, 13.5f, 18, 16, 12, 21, 12);
                break;
            case "Permissions":
                path.addRoundRect(5, 10.5f, 19, 20.5f, 2, 2, Path.Direction.CW);
                path.moveTo(8, 10.5f); path.lineTo(8, 8); path.cubicTo(8, 2.5f, 16, 2.5f, 16, 8); path.lineTo(16, 10.5f);
                break;
            case "Home & safety":
                lines(3.5f, 11.5f, 12, 4, 20.5f, 11.5f); lines(6, 9.5f, 6, 20, 18, 20, 18, 9.5f);
                break;
            case "About device":
                path.addCircle(12, 12, 9, Path.Direction.CW); lines(12, 11, 12, 16.5f); lines(12, 7.6f, 12, 7.7f);
                break;
            case "search":
                path.addCircle(10.5f, 10.5f, 6, Path.Direction.CW); lines(15, 15, 20, 20);
                break;
            default: // MCU / CAN chip
                path.addRoundRect(6.5f, 6.5f, 17.5f, 17.5f, 1.5f, 1.5f, Path.Direction.CW);
                for (float k = 9.5f; k <= 14.5f; k += 5) {
                    lines(k, 3, k, 6.5f); lines(k, 17.5f, k, 21); lines(3, k, 6.5f, k); lines(17.5f, k, 21, k);
                }
        }
        cv.drawPath(path, p);
    }
}
