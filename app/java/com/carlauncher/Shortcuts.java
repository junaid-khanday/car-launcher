package com.carlauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Maps / Home / Work / Android Auto shortcuts and four user-defined app buttons. */
final class Shortcuts {
    static final int BUTTON_COUNT = 4;
    static final String[] BUTTON_NAMES = {"Button 1", "Button 2", "Button 3", "Button 4"};
    static final String AUTO_OPENHEADUNIT = "com.andrerinas.headunitrevived";
    private static final String AUTO_ACTIVITY = "com.andrerinas.openheadunit.aap.AapProjectionActivity";

    private Shortcuts() {}

    static Intent maps(Context c) {
        String id = Prefs.str(c, Prefs.MAPS_APP, "");
        if (!id.isEmpty()) {
            Apps.Resolved r = Apps.fromComponent(c, id.substring(0, id.indexOf('/')), id.substring(id.indexOf('/') + 1));
            if (r != null) return r.intent;
        }
        // Prefer Google Maps Go (ultra-lightweight) if installed
        Intent go = c.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.mapslite");
        if (go != null) return go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent place(String geo) {
        if (geo == null || geo.trim().isEmpty()) return null;
        String q = geo.trim();
        if (!q.startsWith("geo:") && !q.startsWith("http")) q = "geo:0,0?q=" + Uri.encode(q);
        return new Intent(Intent.ACTION_VIEW, Uri.parse(q)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent androidAuto(Context c) {
        String choice = Prefs.str(c, Prefs.AUTO_APP, "");
        if ("openheadunit".equals(choice)) {
            try {
                return new Intent().setClassName(AUTO_OPENHEADUNIT, AUTO_ACTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            } catch (Exception ignored) {
            }
        }
        if (choice.startsWith("other:")) {
            String id = choice.substring(6);
            int slash = id.indexOf('/');
            if (slash > 0) {
                Apps.Resolved r = Apps.fromComponent(c, id.substring(0, slash), id.substring(slash + 1));
                if (r != null) return r.intent;
            }
        }
        // Auto-detect Open Headunit / ZLink / AutoKit
        String[] known = {AUTO_OPENHEADUNIT, "com.zlink", "com.autokit", "com.carplay"};
        for (String pkg : known) {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return null;
    }

    static Intent fuelLog(Context c) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage("fuellog.mileage");
        return i == null ? null : i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static boolean autoEnabled(Context c) { return !"off".equals(Prefs.str(c, Prefs.AUTO_APP, "off")); }

    static Intent button(Context c, int slot) {
        String id = Prefs.str(c, Prefs.BUTTON + slot, "");
        if (id.isEmpty() || id.startsWith("auto:")) {
            if ("auto:maps".equals(id)) return maps(c);
            if ("auto:home".equals(id)) return place(Prefs.str(c, Prefs.HOME_GEO, ""));
            if ("auto:work".equals(id)) return place(Prefs.str(c, Prefs.WORK_GEO, ""));
            if ("auto:aa".equals(id)) return androidAuto(c);
            if ("auto:fuel".equals(id)) return fuelLog(c);
            return null;
        }
        int slash = id.indexOf('/');
        Apps.Resolved r = slash > 0
                ? Apps.fromComponent(c, id.substring(0, slash), id.substring(slash + 1))
                : Apps.fromPackage(c, id);
        return r == null ? null : r.intent;
    }

    static String buttonLabel(Context c, int slot) {
        String id = Prefs.str(c, Prefs.BUTTON + slot, "");
        if ("auto:maps".equals(id)) return "Maps";
        if ("auto:home".equals(id)) return "Home";
        if ("auto:work".equals(id)) return "Work";
        if ("auto:aa".equals(id)) return "Android Auto";
        if ("auto:fuel".equals(id)) return "Fuel Log";
        if (id.isEmpty() || id.startsWith("auto:")) return BUTTON_NAMES[slot];
        int slash = id.indexOf('/');
        Apps.Resolved r = slash > 0
                ? Apps.fromComponent(c, id.substring(0, slash), id.substring(slash + 1))
                : Apps.fromPackage(c, id);
        return r == null ? BUTTON_NAMES[slot] : r.label;
    }

    static Set<String> hidden(Context c) {
        return new HashSet<>(Prefs.str(c, Prefs.HIDDEN, "").length() == 0
                ? java.util.Collections.<String>emptySet()
                : java.util.Arrays.asList(Prefs.str(c, Prefs.HIDDEN, "").split("\\|")));
    }

    static void toggleHidden(Context c, String id) {
        Set<String> h = hidden(c);
        if (!h.add(id)) h.remove(id);
        StringBuilder sb = new StringBuilder();
        for (String s : h) { if (sb.length() > 0) sb.append('|'); sb.append(s); }
        Prefs.setStr(c, Prefs.HIDDEN, sb.toString());
    }
}
