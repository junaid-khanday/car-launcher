package com.carlauncher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Queue;
import java.util.zip.GZIPInputStream;

/**
 * Plays bundled spoken WAV announcements from compressed assets/v/*.wav through MediaPlayer
 * on STREAM_MUSIC. Works on Topway T5 even without Android TTS while keeping the APK ultra-lite.
 */
final class VoiceClips {
    private static final String TAG = "VoiceClips";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Queue<String> queue = new ArrayDeque<>();
    private static MediaPlayer active;
    private static final AudioManager.OnAudioFocusChangeListener focusListener = fc -> {};

    private VoiceClips() {}

    /** Returns a matching asset filename under assets/v/, or null if dynamic text. */
    static String matchAsset(String text) {
        if (text == null) return null;
        String s = text.toLowerCase(Locale.US);
        if (s.contains("low fuel")) return "v_low_fuel.wav";
        if (s.contains("reverse")) return "v_reverse.wav";
        if (s.contains("speed limit")) return "v_speed.wav";
        if (s.contains("shift up to gear 1")) return "v_up_1.wav";
        if (s.contains("shift up to gear 2")) return "v_up_2.wav";
        if (s.contains("shift up to gear 3")) return "v_up_3.wav";
        if (s.contains("shift up to gear 4")) return "v_up_4.wav";
        if (s.contains("shift up to gear 5")) return "v_up_5.wav";
        if (s.contains("shift down to gear 1")) return "v_dn_1.wav";
        if (s.contains("shift down to gear 2")) return "v_dn_2.wav";
        if (s.contains("shift down to gear 3")) return "v_dn_3.wav";
        if (s.contains("shift down to gear 4")) return "v_dn_4.wav";
        if (s.contains("thunderstorm")) return "v_wx_storm.wav";
        if (s.contains("avalanche")) return "v_wx_avalanche.wav";
        if (s.contains("snow")) return "v_wx_snow.wav";
        if (s.contains("fog")) return "v_wx_fog.wav";
        if (s.contains("freezing rain")) return "v_wx_ice.wav";
        if (s.contains("rain")) return "v_wx_rain.wav";
        if (s.contains("welcome") || s.contains("good morning")
                || s.contains("good afternoon") || s.contains("good evening")) {
            return "v_welcome.wav";
        }
        return null;
    }

    static boolean enqueue(Context c, String assetName) {
        if (c == null || assetName == null) return false;
        final Context app = c.getApplicationContext();
        main.post(() -> {
            queue.offer(assetName);
            if (active == null) playNext(app);
        });
        return true;
    }

    /** Turn directions go first, and replace any older direction that has not been spoken yet. */
    static void enqueueNav(Context c, java.util.List<String> clips) {
        if (clips.isEmpty()) return;
        final Context app = c.getApplicationContext();
        main.post(() -> {
            java.util.List<String> others = new java.util.ArrayList<>();
            for (String s : queue) if (!s.startsWith("n_")) others.add(s);
            queue.clear();
            queue.addAll(clips);
            queue.addAll(others);
            if (active == null) playNext(app);
        });
    }

    private static File ensureExtracted(Context app, String assetName) {
        File old = new File(app.getCacheDir(), assetName);
        if (old.exists()) try { old.delete(); } catch (Throwable ignored) {}
        File out = new File(app.getCacheDir(), "v2_" + assetName);
        if (out.exists() && out.length() > 100) return out;
        String gzName = assetName.endsWith(".wav")
                ? assetName.substring(0, assetName.length() - 4) + ".gz"
                : assetName + ".gz";
        InputStream raw = null;
        try {
            try {
                raw = app.getAssets().open("v/" + gzName);
            } catch (Throwable first) {
                raw = app.getAssets().open("v\\" + gzName);
            }
            try (GZIPInputStream in = new GZIPInputStream(raw);
                 FileOutputStream fos = new FileOutputStream(out)) {
                raw = null; // closed by GZIPInputStream
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            return out;
        } catch (Throwable e) {
            Log.w(TAG, "Failed to extract " + gzName, e);
            try { out.delete(); } catch (Throwable ignored) {}
            return null;
        } finally {
            if (raw != null) try { raw.close(); } catch (Throwable ignored) {}
        }
    }

    private static void abandonFocus(Context app) {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {}
    }

    private static void playNext(Context app) {
        String next = queue.poll();
        if (next == null) {
            abandonFocus(app);
            return;
        }
        File f = ensureExtracted(app, next);
        if (f == null) {
            playNext(app);
            return;
        }
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
            MediaPlayer mp = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= 21) {
                try {
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build());
                } catch (Throwable ignored) {}
            }
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnCompletionListener(p -> {
                try { p.release(); } catch (Throwable ignored) {}
                if (active == p) active = null;
                playNext(app);
            });
            mp.setOnErrorListener((p, what, extra) -> {
                Log.w(TAG, "MediaPlayer error " + what + "/" + extra + " for " + next);
                try { p.release(); } catch (Throwable ignored) {}
                if (active == p) active = null;
                playNext(app);
                return true;
            });
            active = mp;
            mp.prepare();
            mp.start();
            Log.d(TAG, "Playing " + next);
        } catch (Throwable e) {
            Log.w(TAG, "Playback failed for " + next, e);
            active = null;
            playNext(app);
        }
    }
}
