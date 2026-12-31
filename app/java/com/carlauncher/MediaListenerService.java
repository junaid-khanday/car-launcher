package com.carlauncher;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Grants MediaSessionManager access and feeds live notifications to CarLauncher's
 * iPhone-style Notification Center. Notification contents stay strictly on-device.
 */
public final class MediaListenerService extends NotificationListenerService {
    static final String ACTION_NOTIF_UPDATE = "com.carlauncher.NOTIF_UPDATE";

    static final class NotifItem {
        final String key;
        final String pkg;
        final String appName;
        final Drawable icon;
        final String title;
        final String body;
        final long whenMs;
        final boolean clearable;
        final PendingIntent contentIntent;
        final Runnable localAction;

        NotifItem(String key, String pkg, String appName, Drawable icon,
                  String title, String body, long whenMs, boolean clearable,
                  PendingIntent contentIntent, Runnable localAction) {
            this.key = key;
            this.pkg = pkg;
            this.appName = appName;
            this.icon = icon;
            this.title = title;
            this.body = body;
            this.whenMs = whenMs;
            this.clearable = clearable;
            this.contentIntent = contentIntent;
            this.localAction = localAction;
        }
    }

    private static volatile MediaListenerService instance;
    private static final List<NotifItem> localItems = new ArrayList<>();

    static synchronized void postLocal(String key, String appName, String title, String body, Runnable action) {
        removeLocal(key);
        localItems.add(0, new NotifItem(key, "com.carlauncher", appName, null,
                title, body, System.currentTimeMillis(), true, null, action));
    }

    static synchronized void removeLocal(String key) {
        for (int i = localItems.size() - 1; i >= 0; i--) {
            if (key.equals(localItems.get(i).key)) localItems.remove(i);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        broadcastUpdate();
    }

    @Override public void onListenerDisconnected() {
        instance = null;
        super.onListenerDisconnected();
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        broadcastUpdate();
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        broadcastUpdate();
    }

    private void broadcastUpdate() {
        try { sendBroadcast(new Intent(ACTION_NOTIF_UPDATE)); } catch (Throwable ignored) {}
    }

    static List<NotifItem> active(Context c) {
        List<NotifItem> out = new ArrayList<>();
        synchronized (MediaListenerService.class) {
            out.addAll(localItems);
        }
        MediaListenerService s = instance;
        if (s == null) return out;
        try {
            StatusBarNotification[] sbns = s.getActiveNotifications();
            if (sbns == null) return out;
            PackageManager pm = c.getPackageManager();
            List<NotifItem> sys = new ArrayList<>();
            for (StatusBarNotification n : sbns) {
                if (n == null || n.getNotification() == null) continue;
                String pkg = n.getPackageName();
                Notification notif = n.getNotification();
                if ((notif.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                if ("com.carlauncher".equals(pkg) && !n.isClearable()) continue;
                Bundle ex = notif.extras;
                String title = ex != null ? str(ex.getCharSequence(Notification.EXTRA_TITLE)) : "";
                String body = ex != null ? str(ex.getCharSequence(Notification.EXTRA_TEXT)) : "";
                if (body.isEmpty() && ex != null) body = str(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
                if (title.isEmpty() && body.isEmpty()) continue;

                String appName = pkg;
                Drawable icon = null;
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence lbl = pm.getApplicationLabel(ai);
                    if (lbl != null) appName = lbl.toString();
                    icon = pm.getApplicationIcon(ai);
                } catch (Throwable ignored) {}

                sys.add(new NotifItem(n.getKey(), pkg, appName, icon, title, body,
                        n.getPostTime(), n.isClearable(), notif.contentIntent, null));
            }
            Collections.sort(sys, (a, b) -> Long.compare(b.whenMs, a.whenMs));
            out.addAll(sys);
        } catch (Throwable ignored) {}
        return out;
    }

    static void dismiss(String key) {
        if (key == null) return;
        removeLocal(key);
        MediaListenerService s = instance;
        if (s != null) {
            try { s.cancelNotification(key); } catch (Throwable ignored) {}
        }
    }

    static void dismissAll() {
        synchronized (MediaListenerService.class) {
            localItems.clear();
        }
        MediaListenerService s = instance;
        if (s != null) {
            try {
                StatusBarNotification[] sbns = s.getActiveNotifications();
                if (sbns != null) {
                    for (StatusBarNotification n : sbns) {
                        if (n != null && n.isClearable()) {
                            try { s.cancelNotification(n.getKey()); } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }
}
