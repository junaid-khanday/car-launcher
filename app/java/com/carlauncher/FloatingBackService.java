package com.carlauncher;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Small "< BACK" chip layered over other apps so you can always return to the launcher
 * even on head units with no navigation bar. Hidden while a CarLauncher screen is in front.
 */
public final class FloatingBackService extends Service {
    private static final String CHANNEL = "carlauncher_back";
    private static final int FOREGROUND_ID = 2;

    private WindowManager wm;
    private View chip;
    private WindowManager.LayoutParams params;
    private static volatile int ownActivities;
    private static volatile FloatingBackService instance;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable applyVis = this::updateNow;

    static boolean isOwnActivityActive() { return ownActivities > 0; }

    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(act)
                    || Intent.ACTION_POWER_DISCONNECTED.equals(act)
                    || "com.tw.acc.off".equals(act)
                    || "com.ts.main.ACC_OFF".equals(act)
                    || "com.ts.MainUI.ACC_OFF".equals(act)
                    || "com.tw.service.ACC_OFF".equals(act)
                    || "com.autochips.acc.off".equals(act)
                    || "com.xyauto.acc.off".equals(act)) {
                Welcome.resetHeard();
                return;
            }
            boolean explicitAccOn = "com.tw.acc.on".equals(act)
                    || "com.ts.main.ACC_ON".equals(act)
                    || "com.ts.MainUI.ACC_ON".equals(act)
                    || "com.tw.service.ACC_ON".equals(act)
                    || "com.autochips.acc.on".equals(act)
                    || "com.xyauto.acc.on".equals(act);
            if (Intent.ACTION_SCREEN_ON.equals(act)
                    || Intent.ACTION_USER_PRESENT.equals(act)
                    || Intent.ACTION_POWER_CONNECTED.equals(act)
                    || explicitAccOn) {
                if (explicitAccOn || Welcome.everyStart(c)) Welcome.resetHeard();
                if (Prefs.bool(c, Prefs.OPEN_AT_START, true)) {
                    BootReceiver.scheduleBringHome(c);
                }
                Welcome.maybe(c);
            }
        }
    };

    static void notifyActivity(boolean resumed) {
        FloatingBackService s = instance;
        if (resumed) {
            ownActivities = 1;
            if (s != null) s.updateNow();
        } else {
            ownActivities = 0;
            if (s != null) s.update();
        }
    }

    static boolean overlayAllowed(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    static boolean enabled(Context c) {
        return (Prefs.bool(c, Prefs.FLOAT_BACK, true) && overlayAllowed(c))
                || Prefs.bool(c, Prefs.OPEN_AT_START, true);
    }

    static void sync(Context c) {
        if (enabled(c)) {
            Intent i = new Intent(c, FloatingBackService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                try { c.startForegroundService(i); } catch (Exception ignored) {}
            } else {
                try { c.startService(i); } catch (Exception ignored) {}
            }
        } else {
            c.stopService(new Intent(c, FloatingBackService.class));
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        ((Application) getApplicationContext()).registerActivityLifecycleCallbacks(callbacks);
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        f.addAction("com.tw.acc.on");
        f.addAction("com.tw.acc.off");
        f.addAction("com.ts.main.ACC_ON");
        f.addAction("com.ts.main.ACC_OFF");
        f.addAction("com.ts.MainUI.ACC_ON");
        f.addAction("com.ts.MainUI.ACC_OFF");
        f.addAction("com.tw.service.ACC_ON");
        f.addAction("com.tw.service.ACC_OFF");
        f.addAction("com.autochips.acc.on");
        f.addAction("com.autochips.acc.off");
        f.addAction("com.xyauto.acc.on");
        f.addAction("com.xyauto.acc.off");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(wakeReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(wakeReceiver, f);
            }
        } catch (Throwable ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!enabled(this)) { stopSelf(); return START_NOT_STICKY; }
        startForeground(FOREGROUND_ID, notification());
        if (chip == null && Prefs.bool(this, Prefs.FLOAT_BACK, true) && overlayAllowed(this)) install();
        updateNow();
        return START_STICKY;
    }

    private Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Back button",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setContentTitle("CarLauncher Lite")
                .setContentText("Floating BACK button active")
                .setSmallIcon(android.R.drawable.ic_menu_revert)
                .setOngoing(true).build();
    }

    private void install() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        final DisplayMetrics dm = getResources().getDisplayMetrics();
        final float d = dm.density;
        final int w = (int) (104 * d), h = (int) (46 * d);

        TextView v = new TextView(this);
        ThemePalette pal = ThemePalette.of(this);
        v.setText("‹  Back");
        v.setTextColor(pal.fg);
        v.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
        v.setTextSize(15);
        v.setGravity(Gravity.CENTER);
        v.setBackground(pal.floatingBg(this, pal.divider));

        params = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = Math.max(0, dm.widthPixels - w - (int) (12 * d));
        params.y = (int) (52 * d); // below the status bar
        v.setOnClickListener(view -> goHome());

        v.setVisibility(ownActivities > 0 ? View.GONE : View.VISIBLE);
        try {
            wm.addView(v, params);
            chip = v;
            updateNow();
        } catch (Exception ignored) {
            chip = null;
        }
    }

    private void goHome() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { startActivity(i); } catch (Exception ignored) {}
    }

    private final Application.ActivityLifecycleCallbacks callbacks =
            new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) {}
                @Override public void onActivityStarted(android.app.Activity a) {}
                @Override public void onActivityResumed(android.app.Activity a) {
                    ownActivities = Math.max(1, ownActivities + 1);
                    updateNow();
                }
                @Override public void onActivityPaused(android.app.Activity a) {
                    ownActivities = Math.max(0, ownActivities - 1);
                    update();
                }
                @Override public void onActivityStopped(android.app.Activity a) {}
                @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) {}
                @Override public void onActivityDestroyed(android.app.Activity a) {}
            };

    private void update() {
        h.removeCallbacks(applyVis);
        // Short debounce when pausing so switching between our own screens never flashes < BACK
        h.postDelayed(applyVis, ownActivities <= 0 ? 150 : 0);
    }

    private void updateNow() {
        if (chip == null) return;
        int next = ownActivities <= 0 ? View.VISIBLE : View.GONE;
        if (chip.getVisibility() != next) {
            try { chip.setVisibility(next); } catch (Exception ignored) {}
        }
    }

    @Override public void onDestroy() {
        h.removeCallbacks(applyVis);
        instance = null;
        try { unregisterReceiver(wakeReceiver); } catch (Throwable ignored) {}
        try {
            ((Application) getApplicationContext()).unregisterActivityLifecycleCallbacks(callbacks);
        } catch (Exception ignored) {}
        if (chip != null && wm != null) {
            try { wm.removeView(chip); } catch (Exception ignored) {}
        }
        chip = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
