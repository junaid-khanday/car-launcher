package com.carlauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.view.KeyEvent;

/**
 * Hardware bridge for Topway MCU data (steering wheel keys, gear, RPM, ILL/headlight signal).
 *
 * Topway firmware exposes these through vendor-specific broadcasts/services that vary by board
 * and Android version. This class implements a configurable broadcast adapter: after running
 * tools/inspect-t5.ps1 and capturing your unit's real MCU broadcasts, enter the action and extra
 * keys in CarLauncher Settings. A native T5 adapter can then be added here without touching the UI.
 *
 * Steering wheel buttons that arrive as standard Android media/volume key events are handled
 * by MainActivity.dispatchKeyEvent() -> VehicleBridge.handleKey().
 */
final class VehicleBridge {
    interface Listener {
        void onVehicleState();
        void onSteeringKey(int keyCode);
    }

    static final class State {
        String gear = "";      // e.g. "P", "R", "N", "D", "1".."6"
        float rpm = -1;        // -1 = unavailable
        boolean illOn;         // headlights / dashboard illumination
        boolean accOn = true;  // ignition
        boolean reverse;
        String lastRaw = "";
        long lastMcuMs;
    }

    private final Context c;
    private final Listener listener;
    private final State state = new State();
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            parse(intent);
        }
    };
    private boolean registered;

    VehicleBridge(Context c, Listener listener) {
        this.c = c.getApplicationContext();
        this.listener = listener;
        register();
    }

    State state() { return state; }
    boolean hasMcuData() { return state.lastMcuMs > 0; }

    void register() {
        unregister();
        try {
            IntentFilter f = new IntentFilter();
            String action = Prefs.str(c, Prefs.MCU_ACTION, "");
            if (!action.trim().isEmpty()) f.addAction(action.trim());
            f.addAction("com.tw.action.REVERSE");
            f.addAction("com.tw.service.BACKCAR");
            f.addAction("com.ts.MainUI.BACKCAR");
            f.addAction("android.intent.action.REVERSE");
            if (android.os.Build.VERSION.SDK_INT >= 33) c.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
            else c.registerReceiver(receiver, f);
            registered = true;
        } catch (Exception ignored) {
            registered = false;
        }
    }

    void setSimulatedReverse(boolean rev) {
        state.reverse = rev;
        state.gear = rev ? "R" : "";
        state.lastMcuMs = rev ? System.currentTimeMillis() : 0;
        if (listener != null) listener.onVehicleState();
    }

    void unregister() {
        if (registered) {
            try { c.unregisterReceiver(receiver); } catch (Exception ignored) {}
            registered = false;
        }
    }

    private void parse(Intent intent) {
        StringBuilder raw = new StringBuilder();
        String act = intent.getAction() == null ? "" : intent.getAction();
        if ("com.tw.action.REVERSE".equals(act) || "com.tw.service.BACKCAR".equals(act)
                || "com.ts.MainUI.BACKCAR".equals(act) || "android.intent.action.REVERSE".equals(act)) {
            boolean rev = false;
            if (intent.getExtras() != null) {
                for (String k : new String[]{"reverse", "backcar", "status", "state", "enable"}) {
                    if (intent.hasExtra(k)) { rev = boolValue(intent.getExtras().get(k)); break; }
                }
            }
            state.reverse = rev;
            state.gear = rev ? "R" : "";
            state.lastMcuMs = System.currentTimeMillis();
            listener.onVehicleState();
            return;
        }
        String gKey = Prefs.str(c, Prefs.MCU_GEAR_EXTRA, "");
        String rKey = Prefs.str(c, Prefs.MCU_RPM_EXTRA, "");
        String iKey = Prefs.str(c, Prefs.MCU_ILL_EXTRA, "");
        String kKey = Prefs.str(c, Prefs.MCU_KEY_EXTRA, "");

        if (!gKey.isEmpty()) {
            Object v = intent.getExtras() == null ? null : intent.getExtras().get(gKey);
            if (v != null) {
                state.gear = asGear(v);
                state.reverse = "R".equalsIgnoreCase(state.gear);
                raw.append("gear=").append(state.gear).append(' ');
            }
        }
        if (!rKey.isEmpty()) {
            Object v = intent.getExtras() == null ? null : intent.getExtras().get(rKey);
            if (v != null) {
                try { state.rpm = Float.parseFloat(v.toString()); raw.append("rpm=").append(state.rpm).append(' '); }
                catch (NumberFormatException ignored) {}
            }
        }
        if (!iKey.isEmpty()) {
            Object v = intent.getExtras() == null ? null : intent.getExtras().get(iKey);
            if (v != null) {
                state.illOn = boolValue(v);
                raw.append("ill=").append(state.illOn).append(' ');
            }
        }
        if (!kKey.isEmpty()) {
            Object v = intent.getExtras() == null ? null : intent.getExtras().get(kKey);
            if (v != null) {
                int code = keyCode(v);
                if (code != 0) {
                    raw.append("key=").append(code).append(' ');
                    listener.onSteeringKey(code);
                }
            }
        }
        state.lastRaw = raw.toString().trim();
        state.lastMcuMs = System.currentTimeMillis();
        listener.onVehicleState();
    }

    private static String asGear(Object v) {
        String s = v.toString().trim();
        if (s.equalsIgnoreCase("0") || s.equalsIgnoreCase("N")) return "N";
        if (s.equalsIgnoreCase("-1") || s.equalsIgnoreCase("R")) return "R";
        if (s.length() > 8) return "";
        return s.toUpperCase();
    }

    private static boolean boolValue(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        String s = v.toString().trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s);
    }

    private static int keyCode(Object v) {
        try { return Integer.parseInt(v.toString().trim()); }
        catch (NumberFormatException e) {
            String s = v.toString().toLowerCase();
            if (s.contains("play") || s.contains("pause") || s.contains("mode")) return KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            if (s.contains("next") || s.contains("up")) return KeyEvent.KEYCODE_MEDIA_NEXT;
            if (s.contains("prev") || s.contains("down")) return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            return 0;
        }
    }

    /** Routes media / volume keys (including most steering wheel key injections) to the active player. */
    static boolean handleKey(int keyCode, MediaHub media, AudioManager audio) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                if (media != null) media.playPause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (media != null) media.next();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (media != null) media.prev();
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
                if (audio != null) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
                return true;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                if (audio != null) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
                return true;
            default:
                return false;
        }
    }
}
