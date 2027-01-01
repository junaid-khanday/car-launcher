package com.carlauncher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Queue;

/**
 * Plays bundled spoken WAV announcements through MediaPlayer on STREAM_MUSIC.
 * Works on Topway T5 and other car head units even when Android TextToSpeech
 * has no offline voice data or its speech stream is muted by the MCU mixer.
 */
final class VoiceClips {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Queue<Integer> queue = new ArrayDeque<>();
    private static MediaPlayer active;

    private VoiceClips() {}

    /** Returns a matching R.raw.* resource id for built-in car announcements, or 0 if dynamic text. */
    static int matchResId(String text) {
        if (text == null) return 0;
        String s = text.toLowerCase(Locale.US);
        if (s.contains("low fuel")) return R.raw.v_low_fuel;
        if (s.contains("reverse")) return R.raw.v_reverse;
        if (s.contains("speed limit")) return R.raw.v_speed;
        if (s.contains("shift up to gear 1")) return R.raw.v_up_1;
        if (s.contains("shift up to gear 2")) return R.raw.v_up_2;
        if (s.contains("shift up to gear 3")) return R.raw.v_up_3;
        if (s.contains("shift up to gear 4")) return R.raw.v_up_4;
        if (s.contains("shift up to gear 5")) return R.raw.v_up_5;
        if (s.contains("shift down to gear 1")) return R.raw.v_dn_1;
        if (s.contains("shift down to gear 2")) return R.raw.v_dn_2;
        if (s.contains("shift down to gear 3")) return R.raw.v_dn_3;
        if (s.contains("shift down to gear 4")) return R.raw.v_dn_4;
        if (s.contains("thunderstorm")) return R.raw.v_wx_storm;
        if (s.contains("avalanche")) return R.raw.v_wx_avalanche;
        if (s.contains("snow")) return R.raw.v_wx_snow;
        if (s.contains("fog")) return R.raw.v_wx_fog;
        if (s.contains("freezing rain")) return R.raw.v_wx_ice;
        if (s.contains("rain")) return R.raw.v_wx_rain;
        if (s.contains("welcome") || s.contains("good morning")
                || s.contains("good afternoon") || s.contains("good evening")) {
            return R.raw.v_welcome;
        }
        return 0;
    }

    static boolean enqueue(Context c, int resId) {
        if (c == null || resId == 0) return false;
        final Context app = c.getApplicationContext();
        main.post(() -> {
            queue.offer(resId);
            if (active == null) playNext(app);
        });
        return true;
    }

    private static void playNext(Context app) {
        Integer next = queue.poll();
        if (next == null) return;
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
            MediaPlayer mp = MediaPlayer.create(app, next);
            if (mp == null) {
                playNext(app);
                return;
            }
            if (Build.VERSION.SDK_INT >= 21) {
                try {
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build());
                } catch (Throwable ignored) {}
            }
            active = mp;
            mp.setOnCompletionListener(p -> {
                try { p.release(); } catch (Throwable ignored) {}
                if (active == p) active = null;
                playNext(app);
            });
            mp.setOnErrorListener((p, what, extra) -> {
                try { p.release(); } catch (Throwable ignored) {}
                if (active == p) active = null;
                playNext(app);
                return true;
            });
            mp.start();
        } catch (Throwable ignored) {
            active = null;
            playNext(app);
        }
    }
}
