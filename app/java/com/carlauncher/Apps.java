package com.carlauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Finds the head unit's built-in apps so the launcher delegates to them instead of reimplementing them. */
final class Apps {
    static final int SLOT_COUNT = 8;
    static final int RADIO = 0, MUSIC = 1, BLUETOOTH = 2, MAPS = 3,
                     CARPLAY = 4, EQ = 5, ALL_APPS = 6, SETTINGS = 7;

    static final String[] SLOT_NAMES = {
            "Radio", "Music", "Bluetooth", "Maps",
            "CarPlay / ZLink", "EQ / DSP", "All Apps", "Settings"
    };
    static final String[] SLOT_BADGES = {
            "FM", "MUS", "BT", "MAP", "CP", "EQ", "ALL", "CFG"
    };

    private static final String[][] KEYWORDS = {
            {"radio", "fmradio", "tuner", "com.tw.radio", "com.ts.radio", "com.syu.radio"}, // Radio
            {"music", "player", "media", "audiomusic"},        // Music
            {"bluetooth", "bt", "handsfree", "phone"},         // Bluetooth
            {"maps", "navigation", "navi", "amap", "baidu"},   // Maps
            {"zlink", "carplay", "androidauto", "carlife"},    // CarPlay / ZLink
            {"eq", "dsp", "sound", "audio", "equalizer"},      // EQ / DSP
            {},                                                // All Apps (internal)
            {"carsettings", "carsetting", "factory", "settings"} // Settings
    };

    /** Icons are loaded lazily only for rows actually visible in the drawer. */
    static final class AppItem {
        final String label;
        final String pkg;
        final String activity;
        private final ResolveInfo info;
        private Drawable cachedIcon;
        AppItem(String label, String pkg, String activity, ResolveInfo info) {
            this.label = label; this.pkg = pkg; this.activity = activity; this.info = info;
        }
        Drawable icon(PackageManager pm) {
            if (info == null) return null;
            if (cachedIcon == null) cachedIcon = info.loadIcon(pm);
            return cachedIcon;
        }
        void releaseIcon() { cachedIcon = null; }
        ComponentName component() { return new ComponentName(pkg, activity); }
        String id() { return pkg + "/" + activity; }
    }

    static final class Resolved {
        final Intent intent;
        final String label;
        Resolved(Intent intent, String label) {
            this.intent = intent; this.label = label;
        }
    }

    private Apps() {}

    static List<AppItem> launchableApps(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> ris = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        Set<String> seen = new HashSet<>();
        List<AppItem> out = new ArrayList<>(ris.size());
        for (ResolveInfo ri : ris) {
            ActivityInfo ai = ri.activityInfo;
            String id = ai.packageName + "/" + ai.name;
            if (!seen.add(id)) continue;
            CharSequence label = ri.loadLabel(pm);
            out.add(new AppItem(label == null ? ai.packageName : label.toString(),
                    ai.packageName, ai.name, ri));
        }
        Collections.sort(out, new Comparator<AppItem>() {
            @Override public int compare(AppItem a, AppItem b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    static Resolved fromComponent(Context c, String pkg, String activity) {
        try {
            PackageManager pm = c.getPackageManager();
            ActivityInfo ai = pm.getActivityInfo(new ComponentName(pkg, activity), 0);
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(new ComponentName(pkg, activity))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            CharSequence label = ai.loadLabel(pm);
            return new Resolved(i, label == null ? pkg : label.toString());
        } catch (Exception e) {
            return null;
        }
    }

    static Resolved fromPackage(Context c, String pkg) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return null;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            CharSequence label = c.getPackageManager().getApplicationInfo(pkg, 0)
                    .loadLabel(c.getPackageManager());
            return new Resolved(i, label == null ? pkg : label.toString());
        } catch (Exception e) {
            return new Resolved(i, pkg);
        }
    }

    static Resolved resolve(Context c, int slot, List<AppItem> apps) {
        if (slot == ALL_APPS) return null; // handled internally

        String override = Prefs.tileOverride(c, slot);
        if (!override.isEmpty()) {
            int slash = override.indexOf('/');
            Resolved r = slash > 0
                    ? fromComponent(c, override.substring(0, slash), override.substring(slash + 1))
                    : fromPackage(c, override);
            if (r != null) return r;
        }

        String[] pkgKeys = KEYWORDS[slot];
        // 1) package name keyword match (in priority order)
        for (String key : pkgKeys) {
            for (AppItem a : apps) {
                if (slot == RADIO && isCameraPkg(a)) continue;
                if (a.pkg.toLowerCase().contains(key)) return fromComponent(c, a.pkg, a.activity);
            }
        }
        // 2) app label keyword match
        for (String key : pkgKeys) {
            for (AppItem a : apps) {
                if (slot == RADIO && isCameraPkg(a)) continue;
                if (a.label.toLowerCase().contains(key)) return fromComponent(c, a.pkg, a.activity);
            }
        }
        // 3) standard Android fallbacks
        switch (slot) {
            case MUSIC: {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse("content://media/external/audio/media"), "audio/*");
                if (canResolve(c, i)) return new Resolved(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Music");
                break;
            }
            case BLUETOOTH:
                return new Resolved(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Bluetooth");
            case MAPS:
                return new Resolved(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Maps");
            case SETTINGS:
                return new Resolved(new Intent(Settings.ACTION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Settings");
            default: break;
        }
        return null;
    }

    private static boolean isCameraPkg(AppItem a) {
        String p = a.pkg.toLowerCase();
        String l = a.label.toLowerCase();
        return p.contains("camera") || l.contains("camera") || p.contains("dvr");
    }

    private static boolean canResolve(Context c, Intent i) {
        return c.getPackageManager().resolveActivity(i, 0) != null;
    }

    /** Opens the stock home app, so the user can always get back without uninstalling anything. */
    static Intent stockHome(Context c) {
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> homes = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        for (ResolveInfo ri : homes) {
            ActivityInfo ai = ri.activityInfo;
            if (ai.packageName.equals(c.getPackageName())) continue;
            if ("FallbackHome".equals(ai.name) || !ai.exported) continue; // protected system fallback
            Intent i = new Intent(Intent.ACTION_MAIN)
                    .setComponent(new ComponentName(ai.packageName, ai.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (pm.resolveActivity(i, 0) != null) return i;
            } catch (Exception ignored) {
            }
        }
        // Generic HOME chooser as last resort, only if an eligible non-self home exists
        Intent generic = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo ri : pm.queryIntentActivities(generic, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai.packageName.equals(c.getPackageName())) continue;
            if ("FallbackHome".equals(ai.name) || !ai.exported) continue;
            return generic.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return null;
    }
}
