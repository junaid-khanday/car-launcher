package com.carlauncher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import java.io.File;
import java.util.Locale;

/**
 * Optional start-up greeting: Off, soft built-in chime, Display voice (TTS with custom text),
 * or a user-chosen/recorded local audio file. Everything stays strictly on the device.
 */
final class Welcome {
    static final int OFF = 0, TTS = 1, CUSTOM = 2, CHIME = 3;
    static final String OFF_TEXT = "Off";
    static final String TTS_TEXT = "Display voice";
    static final String CUSTOM_TEXT = "My sound / recording";
    static final String CHIME_TEXT = "Welcome chime";
    static final String DEFAULT_MSG = "Welcome. Drive safely.";
    static String defaultGreeting() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String g;
        if (h >= 5 && h < 12) g = "Good morning";
        else if (h >= 12 && h < 17) g = "Good afternoon";
        else if (h >= 17 && h < 21) g = "Good evening";
        else g = "Good night";
        return g + ". Drive safely.";
    }

    private static boolean heard;
    private static TextToSpeech tts;
    private static volatile boolean ttsReady;
    private static volatile String pendingTtsText;
    private static MediaPlayer player;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Welcome() {}

    static File file(Context c) { return new File(c.getFilesDir(), "welcome_audio"); }
    static int choice(Context c) { return Prefs.integer(c, Prefs.VOICE, TTS); }
    static int waitSeconds(Context c) { return Prefs.integer(c, Prefs.VOICE_WAIT, 4); }
    static boolean everyStart(Context c) { return Prefs.bool(c, Prefs.VOICE_EVERY, true); }
    static String message(Context c) {
        String m = Prefs.str(c, Prefs.VOICE_MSG, DEFAULT_MSG);
        if (m == null || m.trim().isEmpty() || m.trim().equals(DEFAULT_MSG)) return defaultGreeting();
        return m.trim();
    }
    static String label(int mode) {
        switch (mode) {
            case TTS: return TTS_TEXT;
            case CUSTOM: return CUSTOM_TEXT;
            case CHIME: return CHIME_TEXT;
            default: return OFF_TEXT;
        }
    }

    static void resetHeard() { heard = false; }

    static void maybe(final Context c) {
        if (heard || choice(c) == OFF) return;
        long now = System.currentTimeMillis();
        long last = Prefs.lng(c, "last_seen", 0);
        Prefs.setLng(c, "last_seen", now);
        if (last > 0 && now - last < 5 * 60 * 1000 && !everyStart(c)) return;
        heard = true;
        int delay = Math.max(0, Math.min(20, waitSeconds(c))) * 1000;
        main.postDelayed(() -> play(c, choice(c)), delay);
    }

    /** Plays the currently selected welcome sound immediately for testing. */
    static void preview(Context c) {
        int mode = choice(c);
        play(c, mode == OFF ? CHIME : mode);
    }

    private static void play(final Context c, int mode) {
        if (mode == CHIME) {
            playChime();
        } else if (mode == CUSTOM) {
            File f = file(c);
            if (!f.exists()) { playChime(); return; }
            try {
                if (player != null) { player.release(); player = null; }
                player = new MediaPlayer();
                player.setDataSource(f.getAbsolutePath());
                player.setOnCompletionListener(mp -> { mp.release(); player = null; });
                player.prepare();
                player.start();
            } catch (Exception ignored) {
                playChime();
            }
        } else if (mode == TTS) {
            final String rawPref = Prefs.str(c, Prefs.VOICE_MSG, DEFAULT_MSG);
            final boolean isDefault = rawPref == null || rawPref.trim().isEmpty() || rawPref.trim().equals(DEFAULT_MSG);
            if (isDefault) {
                VoiceClips.enqueue(c, R.raw.v_welcome);
                return;
            }
            final String text = message(c);
            try {
                if (tts == null) {
                    ttsReady = false;
                    pendingTtsText = text;
                    initTtsEngine(c.getApplicationContext(), null, 0);
                } else if (ttsReady) {
                    speakTts(c, text);
                } else {
                    pendingTtsText = text;
                }
            } catch (Exception ignored) {
                VoiceClips.enqueue(c, R.raw.v_welcome);
            }
        }
    }

    private static String statusSummary = "Initializing...";

    static String ttsStatusSummary() { return statusSummary; }

    private static void initTtsEngine(final Context appCtx, final java.util.List<TextToSpeech.EngineInfo> engines, final int idx) {
        final String enginePkg = (engines != null && idx < engines.size()) ? engines.get(idx).name : null;
        final TextToSpeech.OnInitListener onInit = status -> {
            if (status == TextToSpeech.SUCCESS && tts != null) {
                try {
                    Locale loc = Locale.getDefault();
                    if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) {
                        loc = Locale.US;
                        if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) loc = Locale.ENGLISH;
                    }
                    int lr = tts.setLanguage(loc);
                    if (lr < 0) {
                        statusSummary = "Missing voice data (" + loc + ")";
                        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
                        tts = null;
                        ttsReady = false;
                        if (engines != null && idx + 1 < engines.size()) {
                            initTtsEngine(appCtx, engines, idx + 1);
                            return;
                        }
                        playChime();
                        return;
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 21) {
                        tts.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build());
                    }
                    String eng = enginePkg != null ? enginePkg : tts.getDefaultEngine();
                    statusSummary = (eng != null ? eng : "System TTS") + " (" + loc + ") ready";
                    tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                        @Override public void onStart(String utteranceId) {}
                        @Override public void onDone(String utteranceId) {}
                        @Override public void onError(String utteranceId) {
                            statusSummary = "TTS speak error — check voice data";
                            playChime();
                        }
                    });
                    ttsReady = true;
                    String p = pendingTtsText;
                    pendingTtsText = null;
                    if (p != null) speakTts(appCtx, p);
                } catch (Throwable ignored) {
                    statusSummary = "TTS init error";
                    playChime();
                }
            } else {
                statusSummary = "TTS engine unavailable (code " + status + ")";
                try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
                tts = null;
                ttsReady = false;
                if (engines == null) {
                    try {
                        TextToSpeech probe = new TextToSpeech(appCtx, s -> {});
                        java.util.List<TextToSpeech.EngineInfo> list = probe.getEngines();
                        try { probe.shutdown(); } catch (Throwable ignored) {}
                        if (list != null && !list.isEmpty()) {
                            initTtsEngine(appCtx, list, 0);
                            return;
                        }
                    } catch (Throwable ignored) {}
                } else if (idx + 1 < engines.size()) {
                    initTtsEngine(appCtx, engines, idx + 1);
                    return;
                }
                playChime();
            }
        };
        tts = enginePkg != null ? new TextToSpeech(appCtx, onInit, enginePkg) : new TextToSpeech(appCtx, onInit);
    }

    private static void speakTts(Context c, String text) {
        if (tts == null || !ttsReady || text == null) { playChime(); return; }
        requestDuckFocus(c);
        android.os.Bundle b = new android.os.Bundle();
        b.putString(TextToSpeech.Engine.KEY_PARAM_STREAM, String.valueOf(android.media.AudioManager.STREAM_MUSIC));
        int res = tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "welcome_" + System.currentTimeMillis());
        if (res != TextToSpeech.SUCCESS) {
            statusSummary = "TTS speak failed (" + res + ")";
            VoiceClips.enqueue(c, R.raw.v_welcome);
        }
    }

    private static void requestDuckFocus(Context c) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) c.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Throwable ignored) {}
    }

    /** Synthesizes a gentle, warm two-note automotive start-up chime (no bundled copyrighted audio). */
    private static void playChime() {
        new Thread(() -> {
            try {
                int sr = 44100;
                int durMs = 950;
                int n = sr * durMs / 1000;
                short[] pcm = new short[n];
                for (int i = 0; i < n; i++) {
                    double t = i / (double) sr;
                    double s = 0;
                    // Soft warm E4 -> B4 chime with gentle exponential decay
                    if (t >= 0.0) {
                        double env1 = Math.min(1.0, t / 0.025) * Math.exp(-t * 4.2);
                        s += env1 * (0.65 * Math.sin(2 * Math.PI * 329.63 * t)
                                + 0.18 * Math.sin(2 * Math.PI * 659.25 * t));
                    }
                    if (t >= 0.16) {
                        double t2 = t - 0.16;
                        double env2 = Math.min(1.0, t2 / 0.025) * Math.exp(-t2 * 3.8);
                        s += env2 * (0.65 * Math.sin(2 * Math.PI * 493.88 * t2)
                                + 0.18 * Math.sin(2 * Math.PI * 987.77 * t2));
                    }
                    pcm[i] = (short) Math.max(-32767, Math.min(32767, s * 22000));
                }
                AudioTrack track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(pcm.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                track.write(pcm, 0, pcm.length);
                track.play();
                Thread.sleep(durMs + 150);
                track.release();
            } catch (Throwable ignored) {
            }
        }, "welcome-chime").start();
    }

    static void shutdown() {
        try { if (tts != null) tts.shutdown(); } catch (Exception ignored) {}
        tts = null;
        try { if (player != null) player.release(); } catch (Exception ignored) {}
        player = null;
    }
}
