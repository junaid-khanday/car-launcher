package com.carlauncher;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.KeyEvent;

import java.util.List;

/** Reads now-playing metadata and sends transport controls through Android's media sessions. */
final class MediaHub {
    interface Callback { void onChanged(); }

    private final Context c;
    private final Callback cb;
    private final MediaSessionManager msm;
    private final AudioManager audio;
    private final ComponentName listener;
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionListener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaController active;
    private boolean listenerRegistered;
    private boolean btRxRegistered;
    private String btTitle;
    private String btArtist;
    private boolean btPlaying;
    private boolean btSure; // the player itself said so, not just our play button
    private final BroadcastReceiver btMetaRx = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            String t = intent.getStringExtra("track");
            if (t == null) t = intent.getStringExtra("title");
            String a = intent.getStringExtra("artist");
            if (t != null && !t.trim().isEmpty()) btTitle = t.trim();
            if (a != null && !a.trim().isEmpty()) btArtist = a.trim();
            if (intent.hasExtra("playing")) { btPlaying = intent.getBooleanExtra("playing", btPlaying); btSure = true; }
            if ("com.android.music.playbackcomplete".equals(intent.getAction())) btPlaying = false;
            if (cb != null) main.post(() -> cb.onChanged());
        }
    };
    private final MediaController.Callback ctrlCallback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            if (cb != null) main.post(new Runnable() { @Override public void run() { cb.onChanged(); } });
        }
        @Override public void onMetadataChanged(android.media.MediaMetadata metadata) {
            if (cb != null) main.post(new Runnable() { @Override public void run() { cb.onChanged(); } });
        }
    };
    private Bitmap artSource;
    private Bitmap artScaled;

    MediaHub(Context c, Callback cb) {
        this.c = c.getApplicationContext();
        this.cb = cb;
        this.listener = new ComponentName(this.c, MediaListenerService.class);
        this.msm = (MediaSessionManager) this.c.getSystemService(Context.MEDIA_SESSION_SERVICE);
        this.audio = (AudioManager) this.c.getSystemService(Context.AUDIO_SERVICE);
        IntentFilter btFilter = new IntentFilter();
        btFilter.addAction("com.android.music.metachanged");
        btFilter.addAction("com.android.music.playstatechanged");
        btFilter.addAction("com.android.music.playbackcomplete");
        btFilter.addAction("android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT");
        btFilter.addAction("com.tw.bt.INFO");
        btFilter.addAction("com.ts.bt.INFO");
        try {
            if (Build.VERSION.SDK_INT >= 33) this.c.registerReceiver(btMetaRx, btFilter, Context.RECEIVER_EXPORTED);
            else this.c.registerReceiver(btMetaRx, btFilter);
            btRxRegistered = true;
        } catch (Throwable ignored) {}
        this.sessionListener = new MediaSessionManager.OnActiveSessionsChangedListener() {
            @Override public void onActiveSessionsChanged(List<MediaController> controllers) {
                main.post(new Runnable() { @Override public void run() { refresh(); } });
            }
        };
        if (msm != null && hasPermission()) {
            try {
                msm.addOnActiveSessionsChangedListener(sessionListener, listener);
                listenerRegistered = true;
            } catch (SecurityException ignored) {
            }
        }
        refresh();
    }

    static boolean hasPermission(Context c) {
        String enabled = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return enabled != null && enabled.contains(new ComponentName(c, MediaListenerService.class).flattenToString());
    }

    boolean hasPermission() { return hasPermission(c); }

    void refresh() {
        MediaController prev = active;
        active = null;
        if (msm != null && hasPermission()) {
            if (!listenerRegistered) {
                try {
                    msm.addOnActiveSessionsChangedListener(sessionListener, listener);
                    listenerRegistered = true;
                } catch (SecurityException ignored) {}
            }
            try {
                List<MediaController> list = msm.getActiveSessions(listener);
                long best = -1;
                for (MediaController mc : list) {
                    // Never hijack or pause CarLauncher's own embedded WebView media session
                    if (c.getPackageName().equals(mc.getPackageName())) continue;
                    PlaybackState st = mc.getPlaybackState();
                    long score = (st != null && st.getState() == PlaybackState.STATE_PLAYING) ? 1_000_000_000L : 0;
                    if (st != null) score += st.getLastPositionUpdateTime();
                    if (mc.getMetadata() != null) score += 1000;
                    if (score > best) { best = score; active = mc; }
                }
            } catch (SecurityException ignored) {
            }
        }
        if (prev != active) {
            if (prev != null) try { prev.unregisterCallback(ctrlCallback); } catch (Throwable ignored) {}
            if (active != null) try { active.registerCallback(ctrlCallback, main); } catch (Throwable ignored) {}
        }
        if (cb != null) cb.onChanged();
    }

    void close() {
        if (active != null) {
            try { active.unregisterCallback(ctrlCallback); } catch (Throwable ignored) {}
            active = null;
        }
        if (msm != null && listenerRegistered) {
            try { msm.removeOnActiveSessionsChangedListener(sessionListener); }
            catch (SecurityException ignored) {}
            listenerRegistered = false;
        }
        if (btRxRegistered) {
            try { c.unregisterReceiver(btMetaRx); } catch (Throwable ignored) {}
            btRxRegistered = false;
        }
    }

    /** Another app or phone is certainly playing, so the video should make way. */
    boolean otherPlaying() { return isPlaying() && (active != null || btSure); }

    boolean isPlaying() {
        if (active != null && active.getPlaybackState() != null) {
            return active.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
        }
        return btPlaying;
    }

    String title() {
        if (active != null && active.getMetadata() != null) {
            return active.getMetadata().getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
        }
        return btTitle;
    }

    String artist() {
        if (active != null && active.getMetadata() != null) {
            String a = active.getMetadata().getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            if (a == null) a = active.getMetadata().getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            return a;
        }
        return btArtist;
    }

    Bitmap art() {
        if (active == null || active.getMetadata() == null) { artSource = null; artScaled = null; return null; }
        Bitmap b = active.getMetadata().getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = active.getMetadata().getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = active.getMetadata().getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null || b.getWidth() < 1 || b.getHeight() < 1) { artSource = null; artScaled = null; return null; }
        if (b == artSource) return artScaled;
        int max = 240; // crisp inside the card while using < half the RAM on 500MB head units
        float scale = Math.min(1f, (float) max / Math.max(b.getWidth(), b.getHeight()));
        artScaled = scale < 1f
                ? Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * scale)),
                        Math.max(1, (int) (b.getHeight() * scale)), true)
                : b;
        artSource = b;
        return artScaled;
    }

    String packageName() { return active == null ? null : active.getPackageName(); }

    boolean isVideoApp() {
        String pkg = packageName();
        if (pkg == null) return false;
        String p = pkg.toLowerCase(java.util.Locale.US);
        if (p.contains("youtubemusic") || p.contains("apps.youtube.music")) return false;
        return p.contains("youtube") || p.contains("newpipe") || p.contains("vlc")
                || p.contains("mxtech") || p.contains("netflix") || p.contains("primevideo")
                || p.contains("hotstar") || p.contains("disney") || p.contains("plex")
                || p.contains("kodi") || p.contains("video");
    }

    long positionMs() {
        if (active == null || active.getPlaybackState() == null) return 0;
        PlaybackState st = active.getPlaybackState();
        long pos = st.getPosition();
        if (isPlaying() && st.getLastPositionUpdateTime() > 0) {
            pos += System.currentTimeMillis() - st.getLastPositionUpdateTime();
        }
        return Math.max(0, pos);
    }

    long durationMs() {
        if (active == null || active.getMetadata() == null) return 0;
        return active.getMetadata().getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
    }

    void playPause() {
        if (active != null) {
            if (isPlaying()) active.getTransportControls().pause();
            else active.getTransportControls().play();
            return;
        }
        btPlaying = !btPlaying;
        btSure = false;
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        if (cb != null) cb.onChanged();
    }

    void next() {
        if (active != null) active.getTransportControls().skipToNext();
        else dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    void prev() {
        if (active != null) active.getTransportControls().skipToPrevious();
        else dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    private void dispatchMediaKey(int keyCode) {
        if (audio == null) return;
        try {
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        } catch (Throwable ignored) {}
    }

    Intent openApp() {
        if (active == null) return null;
        String pkg = active.getPackageName();
        return c.getPackageManager().getLaunchIntentForPackage(pkg);
    }

    String appLabel() {
        if (active == null) return null;
        String pkg = active.getPackageName();
        try {
            CharSequence l = c.getPackageManager().getApplicationInfo(pkg, 0)
                    .loadLabel(c.getPackageManager());
            return l == null ? pkg : l.toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
