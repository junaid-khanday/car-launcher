package com.carlauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.WindowManager;

/** Opens the launcher at head-unit start when enabled, and plays the welcome voice. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context c, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (Prefs.bool(c, Prefs.OPEN_AT_START, false)) {
            bringHome(c, 0);
            // Some Topway stock launchers appear a few seconds after boot and cover ours.
            if (Settings.canDrawOverlays(c)) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> bringHome(c, 1), 3500);
                new Handler(Looper.getMainLooper()).postDelayed(() -> bringHome(c, 2), 8000);
            }
        }
        Welcome.maybe(c);
        FloatingBackService.sync(c);
    }

    private static void bringHome(Context c, int attempt) {
        Intent i = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            c.startActivity(i);
        } catch (Exception ignored) {
        }
        if (attempt == 0) return;
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            android.view.View v = new android.view.View(c);
            v.setBackgroundColor(0x01000000);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            wm.addView(v, lp);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try { wm.removeView(v); } catch (Exception ignored) {}
            }, 1200);
        } catch (Exception ignored) {
        }
    }
}
