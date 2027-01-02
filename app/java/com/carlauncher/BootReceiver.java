package com.carlauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.WindowManager;

/** Opens the launcher at head-unit start / ignition ACC-on when enabled, and plays the welcome voice. */
public final class BootReceiver extends BroadcastReceiver {
    private static final Handler H = new Handler(Looper.getMainLooper());

    @Override public void onReceive(final Context c, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        if (Prefs.bool(c, Prefs.OPEN_AT_START, true)) {
            scheduleBringHome(c);
        }
        Welcome.maybe(c);
        FloatingBackService.sync(c);
    }

    static void scheduleBringHome(final Context c) {
        final Context app = c.getApplicationContext();
        bringHome(app, 0);
        // Topway/T5 stock launchers often launch 2-10s after boot or ACC-on and cover the default launcher.
        int[] delays = {1500, 3500, 6500, 10000};
        for (int i = 0; i < delays.length; i++) {
            final int attempt = i + 1;
            H.postDelayed(() -> {
                if (!FloatingBackService.isOwnActivityActive()) {
                    bringHome(app, attempt);
                }
            }, delays[i]);
        }
    }

    private static void bringHome(Context c, int attempt) {
        Intent i = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            c.startActivity(i);
        } catch (Exception ignored) {
        }
        if (attempt == 0) return;
        if (android.os.Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) return;
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            android.view.View v = new android.view.View(c);
            v.setBackgroundColor(0x01000000);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT);
            wm.addView(v, lp);
            H.postDelayed(() -> {
                try { wm.removeView(v); } catch (Exception ignored) {}
            }, 1200);
        } catch (Exception ignored) {
        }
    }
}
