package com.gymy.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.KeyEvent;
import com.getcapacitor.JSObject;
import java.io.ByteArrayOutputStream;
import java.util.List;

/* what is playing on the phone, and the previous / play / next buttons */
public class GymyMedia {
    private static final String SPOTIFY = "com.spotify.music";

    private static boolean allowed(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return list != null && list.contains(c.getPackageName() + "/");
    }

    private static MediaController current(Context c) {
        try {
            if (!allowed(c)) return null;
            MediaSessionManager m = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> all = m.getActiveSessions(new ComponentName(c, GymyMediaListener.class));
            MediaController first = null;
            for (MediaController k : all) {
                if (k.getPackageName().equals(c.getPackageName()) || k.getMetadata() == null) continue;
                if (k.getPlaybackState() != null && k.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) return k;
                if (first == null) first = k;
            }
            return first;
        } catch (Exception e) {
            return null;
        }
    }

    private static String png(Bitmap b, Bitmap.CompressFormat f) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(f, 80, out);
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    /* known = the song the screen already has a cover for, so the picture is sent only when it changes */
    static JSObject info(Context c, String known) {
        JSObject r = new JSObject();
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        r.put("access", allowed(c));
        r.put("playing", am != null && am.isMusicActive());
        MediaController k = current(c);
        if (k == null) return r;
        try {
            MediaMetadata m = k.getMetadata();
            PlaybackState s = k.getPlaybackState();
            String title = m.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            String key = k.getPackageName() + "|" + title + "|" + artist;
            r.put("pkg", k.getPackageName());
            r.put("title", title == null ? "" : title);
            r.put("artist", artist == null ? "" : artist);
            r.put("key", key);
            r.put("dur", m.getLong(MediaMetadata.METADATA_KEY_DURATION));
            if (s != null) {
                boolean playing = s.getState() == PlaybackState.STATE_PLAYING;
                long pos = s.getPosition();
                if (playing) pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                r.put("playing", playing);
                r.put("pos", Math.max(0, pos));
            }
            if (!key.equals(known)) {
                Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (art != null) r.put("art", png(Bitmap.createScaledBitmap(art, 128, 128, true), Bitmap.CompressFormat.JPEG));
                try {
                    Drawable d = c.getPackageManager().getApplicationIcon(k.getPackageName());
                    Bitmap icon = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(icon);
                    d.setBounds(0, 0, 64, 64);
                    d.draw(canvas);
                    r.put("icon", png(icon, Bitmap.CompressFormat.PNG));
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return r;
    }

    static void command(Context c, String cmd) {
        MediaController k = current(c);
        if (k != null) {
            MediaController.TransportControls t = k.getTransportControls();
            if ("next".equals(cmd)) t.skipToNext();
            else if ("prev".equals(cmd)) t.skipToPrevious();
            else if (k.getPlaybackState() != null && k.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) t.pause();
            else t.play();
            return;
        }
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if (!"next".equals(cmd) && !"prev".equals(cmd) && !am.isMusicActive()) { wake(c, am); return; }
        int code = "next".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_NEXT : "prev".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    static String artist(Context c) {
        MediaController k = current(c);
        String t = k == null || k.getMetadata() == null ? null : k.getMetadata().getString(MediaMetadata.METADATA_KEY_ARTIST);
        return t == null ? "" : t;
    }

    /* Spotify's own icon, as installed on this phone */
    static Drawable appIcon(Context c) {
        try { return c.getPackageManager().getApplicationIcon(SPOTIFY); } catch (Exception e) { return null; }
    }

    /* the song now playing, for the small floating window */
    static String title(Context c) {
        MediaController k = current(c);
        if (k == null || k.getMetadata() == null) return "\u266B";
        String t = k.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE);
        return t == null || t.length() == 0 ? "\u266B" : t;
    }

    /* like command(), but never brings Spotify to the front */
    static void quiet(Context c, String cmd) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (current(c) == null && am != null && !am.isMusicActive() && "toggle".equals(cmd)) { play(c); return; }
        command(c, cmd);
    }

    private static void playKey(Context c, int action) {
        Intent it = new Intent(Intent.ACTION_MEDIA_BUTTON);
        it.setPackage(SPOTIFY);
        it.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY));
        try { c.sendOrderedBroadcast(it, null); } catch (Exception ignored) {}
    }

    private static void play(Context c) { playKey(c, KeyEvent.ACTION_DOWN); playKey(c, KeyEvent.ACTION_UP); }

    /* Spotify is not running: first try to wake it behind the screen; if nothing plays, open it and press play */
    private static void wake(final Context c, final AudioManager am) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        play(c);
        h.postDelayed(() -> {
            if (am.isMusicActive()) return;
            open(c, false);
            h.postDelayed(() -> { if (!am.isMusicActive()) play(c); }, 2500);
        }, 1500);
    }

    static void open(Context c, boolean settings) {
        Intent it = settings ? new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                : c.getPackageManager().getLaunchIntentForPackage(SPOTIFY);
        if (it == null) return;
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(it); } catch (Exception ignored) {}
    }
}
