package com.carlauncher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.List;
import java.util.Locale;

/**
 * Lightweight car voice alert speaker.
 * Uses bundled spoken WAV clips (VoiceClips) through MediaPlayer for all built-in
 * driving/weather alerts so announcements work on Topway T5 even without a TTS engine,
 * and falls back to system TextToSpeech for any dynamic text.
 */
final class NavVoice {
    private final Context ctx;
    private TextToSpeech tts;
    private boolean ttsReady;
    private String pendingText;
    private long lastSpeakMs;

    NavVoice(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private synchronized void ensureTts() {
        if (tts != null || ttsReady) return;
        initTtsEngine(null, 0);
    }

    private synchronized void initTtsEngine(final List<TextToSpeech.EngineInfo> engines, final int idx) {
        final String enginePkg = (engines != null && idx < engines.size()) ? engines.get(idx).name : null;
        try {
            final TextToSpeech.OnInitListener onInit = status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    try {
                        Locale loc = Locale.getDefault();
                        if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) {
                            loc = Locale.US;
                            if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) loc = Locale.ENGLISH;
                        }
                        if (tts.setLanguage(loc) < 0) {
                            shutdownTts();
                            tryNextEngine(engines, idx);
                            return;
                        }
                        tts.setSpeechRate(1.02f);
                        if (Build.VERSION.SDK_INT >= 21) {
                            tts.setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build());
                        }
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override public void onStart(String utteranceId) {}
                            @Override public void onDone(String utteranceId) {}
                            @Override public void onError(String utteranceId) {}
                        });
                        ttsReady = true;
                        String q = pendingText;
                        pendingText = null;
                        if (q != null) announceQueued(q);
                    } catch (Throwable ignored) {}
                } else {
                    shutdownTts();
                    tryNextEngine(engines, idx);
                }
            };
            tts = enginePkg != null ? new TextToSpeech(ctx, onInit, enginePkg) : new TextToSpeech(ctx, onInit);
        } catch (Throwable ignored) {
            tts = null;
        }
    }

    private void tryNextEngine(List<TextToSpeech.EngineInfo> engines, int idx) {
        if (engines == null) {
            try {
                TextToSpeech probe = new TextToSpeech(ctx, s -> {});
                List<TextToSpeech.EngineInfo> list = probe.getEngines();
                try { probe.shutdown(); } catch (Throwable ignored) {}
                if (list != null && !list.isEmpty()) {
                    initTtsEngine(list, 0);
                }
            } catch (Throwable ignored) {}
        } else if (idx + 1 < engines.size()) {
            initTtsEngine(engines, idx + 1);
        }
    }

    private void shutdownTts() {
        try { if (tts != null) tts.shutdown(); } catch (Throwable ignored) {}
        tts = null;
        ttsReady = false;
    }

    /** Pre-initialize TTS so dynamic speech has minimal delay. */
    synchronized void warmup() { ensureTts(); }

    private void requestDuckFocus() {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Throwable ignored) {}
    }

    /** Queues a short alert (gear change, speed limit, reverse, low fuel, weather). */
    synchronized void announceQueued(String text) {
        speak(text, false, false);
    }

    synchronized void announce(String text, boolean urgent) {
        speak(text, urgent, !urgent);
    }

    private synchronized void speak(String text, boolean urgent, boolean throttle) {
        if (text == null || text.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        if (throttle && now - lastSpeakMs < 3500) return;
        lastSpeakMs = now;
        String clip = VoiceClips.matchAsset(text);
        if (clip != null) {
            VoiceClips.enqueue(ctx, clip);
            return;
        }
        ensureTts();
        if (!ttsReady || tts == null) {
            if (urgent) pendingText = text;
            return;
        }
        try {
            requestDuckFocus();
            Bundle b = new Bundle();
            b.putString(TextToSpeech.Engine.KEY_PARAM_STREAM, String.valueOf(AudioManager.STREAM_MUSIC));
            tts.speak(text, urgent ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, b, "car_" + now);
        } catch (Throwable ignored) {}
    }

    synchronized void release() {
        pendingText = null;
        shutdownTts();
    }
}
