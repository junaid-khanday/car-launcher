package com.carlauncher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;

/** Keeps GPS speed and trip distance updating while Maps or a music app is in front. */
public final class DriveService extends Service {
    private static final String CHANNEL = "carlauncher_drive";

    static void sync(Context c) {
        boolean want = Prefs.bool(c, Prefs.DRIVE_SERVICE, true);
        boolean hasLocation = c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || c.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!want || !hasLocation) {
            c.stopService(new Intent(c, DriveService.class));
            TripTracker.shared(c).setServiceActive(false);
            return;
        }
        Intent i = new Intent(c, DriveService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            try { c.startForegroundService(i); } catch (Exception ignored) {}
        } else {
            c.startService(i);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(1, notification());
        TripTracker.shared(this).setServiceActive(true);
        ObdClient.start(this);
        return START_STICKY;
    }

    private Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Driving trip",
                    NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setContentTitle("CarLauncher Lite")
                .setContentText("GPS trip tracking active")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true).build();
    }

    @Override public void onDestroy() {
        TripTracker.shared(this).setServiceActive(false);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
