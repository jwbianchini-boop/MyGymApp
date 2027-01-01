package com.gymy.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Runs the workout with the screen off: the clock, the notification, the voice and the alerts. */
public class GymyPilotService extends Service {
    static final String PREFS = "gymy_pilot";
    private static final String CHANNEL = "gymy_pilot";
    private static final int ID = 52990;

    private final PilotCore core = new PilotCore();
    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock lock;
    private TextToSpeech tts;
    private boolean ttsReady = false, hebrew = false, voice = true, vib = true, countdown = true;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private ToneGenerator tone;
    private String pendingSay = null;
    private long warnedFor = 0, beepedAt = 0;
    private String shown = "";

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "Auto-Pilot", NotificationManager.IMPORTANCE_LOW);
            c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        tts = new TextToSpeech(this, status -> {
            ttsReady = true;
            if (status != TextToSpeech.SUCCESS) return;
            int r = tts.setLanguage(new Locale("he", "IL"));
            hebrew = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
            tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { main.post(GymyPilotService.this::unduck); }
                @Override public void onError(String id) { main.post(GymyPilotService.this::unduck); }
            });
            if (hebrew && pendingSay != null) { say(pendingSay); pendingSay = null; }
        });
        try { tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 90); } catch (Exception ignored) {}
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gymy:pilot");
        lock.setReferenceCounted(false);
        load();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        foreground();
        String a = intent == null ? null : intent.getAction();
        long now = System.currentTimeMillis();
        String before = key();
        if ("start".equals(a) || "update".equals(a)) {
            voice = intent.getBooleanExtra("voice", true);
            vib = intent.getBooleanExtra("vib", true);
            countdown = intent.getBooleanExtra("countdown", true);
            List<PilotCore.Step> steps = parse(intent.getStringExtra("steps"));
            if ("start".equals(a)) { core.begin(steps, now); before = ""; } else core.update(steps, now);
        } else if ("stop".equals(a)) {
            core.status = "idle"; core.steps = new ArrayList<>(); core.events.clear();
            save(); finish(); return START_NOT_STICKY;
        } else if (a != null) {
            core.cmd(a, now);
        }
        if (!before.equals(key())) announce();
        save(); render(); overlay(); schedule();
        return START_STICKY;
    }

    private String key() { PilotCore.Step s = core.current(); return s == null ? core.status : s.key; }

    private void finish() {
        main.removeCallbacksAndMessages(null);
        GymyOverlay.pilotHide(this);
        if (lock != null && lock.isHeld()) lock.release();
        stopForeground(true);
        stopSelf();
    }

    private final Runnable loop = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            PilotCore.Step s = core.current();
            if ("run".equals(core.status) && s != null && s.sec > 0) {
                long left = core.end - now;
                if (s.rest && countdown && s.sec > 12 && left <= 10500 && left > 3500 && warnedFor != core.end) { warnedFor = core.end; say(s.warn); buzz(new long[]{0, 120}); }
                if (s.rest && left <= 3000 && left > 0) {
                    long sec = (left + 999) / 1000;
                    if (beepedAt != core.end + sec) { beepedAt = core.end + sec; beep(ToneGenerator.TONE_PROP_BEEP, 150); buzz(new long[]{0, 80}); }
                }
                if (core.tick(now)) {
                    beep(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 450);
                    buzz(new long[]{0, 400, 150, 400});
                    announce(); save();
                }
                render();
            }
            overlay();
            schedule();
        }
    };

    private void schedule() {
        main.removeCallbacks(loop);
        PilotCore.Step s = core.current();
        boolean timing = "run".equals(core.status) && s != null && s.sec > 0;
        if (timing) { if (!lock.isHeld()) lock.acquire(3 * 60 * 60 * 1000L); main.postDelayed(loop, 250); }
        else {
            if (lock.isHeld()) lock.release();
            if ("paused".equals(core.status)) main.postDelayed(loop, 500); // the small window stays alive
        }
    }

    /** the small window over other apps, only for Auto-Pilot */
    private void overlay() {
        PilotCore.Step s = core.current();
        if (s == null) { GymyOverlay.pilotHide(this); return; }
        boolean paused = "paused".equals(core.status);
        long left = paused ? core.rem : Math.max(0, core.end - System.currentTimeMillis());
        long t = (left + 999) / 1000;
        PilotCore.Step next = s;
        for (int i = core.idx; i < core.steps.size(); i++) if (!core.steps.get(i).rest) { next = core.steps.get(i); break; }
        String set = "";
        try { JSONObject o = new JSONObject(next.raw); set = o.optInt("setNumber") + "/" + o.optInt("totalSets"); } catch (Exception ignored) {}
        String state = paused ? "מושהה" : s.rest ? s.title : "זמן לסט";
        String line = (s.rest ? "הבא: " : "") + next.title;
        float part = s.sec > 0 ? Math.min(1f, left / (s.sec * 1000f)) : 0f;
        int bpm = System.currentTimeMillis() - GymyHrService.lastUpdateMs < 15000 ? GymyHrService.latestBpm : 0;
        GymyOverlay.pilot(this, state, String.format(Locale.US, "%d:%02d", t / 60, t % 60), bpm, line, set, paused, s.rest, part, next.text);
    }

    /** a new step began: say what it is */
    private void announce() {
        PilotCore.Step s = core.current();
        if (s == null) { if ("done".equals(core.status)) say("סיימנו את האימון. כל הכבוד."); return; }
        if (!s.rest && !s.say.isEmpty()) main.postDelayed(() -> say(s.say), 500);
    }

    private void say(String text) {
        if (!voice || text == null || text.isEmpty()) return;
        if (!hebrew) {
            // no Hebrew voice on this phone: a tone and a buzz of its own instead
            if (ttsReady) { beep(ToneGenerator.TONE_PROP_ACK, 200); buzz(new long[]{0, 60, 60, 60, 60, 60}); } else pendingSay = text;
            return;
        }
        duck();
        Bundle b = new Bundle();
        tts.speak(text, TextToSpeech.QUEUE_ADD, b, "p" + System.nanoTime());
    }

    private void beep(int kind, int ms) {
        if (tone == null) return;
        duck();
        tone.startTone(kind, ms);
        main.postDelayed(this::unduck, ms + 250);
    }

    /* music gets quieter for a moment and comes back; it is never paused */
    private void duck() {
        if (audio == null || Build.VERSION.SDK_INT < 26) return;
        if (focus == null) focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build();
        audio.requestAudioFocus(focus);
    }

    private void unduck() {
        if (audio == null || focus == null || Build.VERSION.SDK_INT < 26) return;
        if (tts != null && tts.isSpeaking()) return;
        audio.abandonAudioFocusRequest(focus);
    }

    @SuppressWarnings("deprecation")
    private void buzz(long[] pattern) {
        if (!vib) return;
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (v == null) return;
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1));
        else v.vibrate(pattern, -1);
    }

    private PendingIntent act(String action, int code) {
        Intent i = new Intent(this, GymyPilotService.class).setAction(action);
        int f = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(this, code, i, f) : PendingIntent.getService(this, code, i, f);
    }

    private Notification build() {
        PilotCore.Step s = core.current();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        b.setSmallIcon(getApplicationInfo().icon).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
         .setContentIntent(PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        if (s == null) return b.setContentTitle("Auto-Pilot").setContentText("done".equals(core.status) ? "האימון הסתיים" : "").build();
        String title = s.title;
        if (s.sec > 0) {
            long left = "paused".equals(core.status) ? core.rem : Math.max(0, core.end - System.currentTimeMillis());
            long t = (left + 999) / 1000;
            title = (s.rest ? s.title : s.title + " • זמן לסט") + " • " + (t / 60) + ":" + String.format(Locale.US, "%02d", t % 60);
        }
        b.setContentTitle(title).setContentText(s.text).setStyle(new Notification.BigTextStyle().bigText(s.text));
        if (s.rest) {
            b.addAction(new Notification.Action.Builder(null, "+30 ש׳", act("add30", 2)).build());
            b.addAction(new Notification.Action.Builder(null, "דלג", act("skip", 3)).build());
        } else {
            b.addAction(new Notification.Action.Builder(null, "✓ סיימתי", act("done", 4)).build());
            b.addAction(new Notification.Action.Builder(null, "+15 ש׳", act("add15", 5)).build());
        }
        boolean paused = "paused".equals(core.status);
        b.addAction(new Notification.Action.Builder(null, paused ? "▶ המשך" : "⏸ השהה", act(paused ? "resume" : "pause", 6)).build());
        return b.build();
    }

    private void foreground() {
        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) {
            try { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK); return; } catch (Exception ignored) {}
        }
        startForeground(ID, n);
    }

    private void render() {
        PilotCore.Step s = core.current();
        String now = key() + core.status + (s != null && s.sec > 0 ? String.valueOf((core.end - System.currentTimeMillis() + 999) / 1000) : "");
        if (now.equals(shown)) return;
        shown = now;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(ID, build());
    }

    private static List<PilotCore.Step> parse(String json) {
        List<PilotCore.Step> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                PilotCore.Step s = new PilotCore.Step();
                s.key = o.optString("key"); s.title = o.optString("title"); s.text = o.optString("text");
                s.say = o.optString("say"); s.warn = o.optString("warn");
                s.rest = o.optBoolean("rest"); s.sec = o.optInt("sec"); s.raw = o.toString();
                out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** everything is written down, so a closed app or a restart can pick the workout up */
    private void save() {
        try {
            JSONObject o = new JSONObject();
            o.put("status", core.status); o.put("idx", core.idx); o.put("start", core.start); o.put("end", core.end); o.put("rem", core.rem);
            o.put("voice", voice); o.put("vib", vib); o.put("countdown", countdown);
            JSONArray st = new JSONArray();
            for (PilotCore.Step s : core.steps) st.put(new JSONObject(s.raw)); // the whole step, so the screen gets back all it sent
            o.put("steps", st);
            JSONArray ev = new JSONArray();
            for (PilotCore.Event e : core.events) ev.put(new JSONObject().put("key", e.key).put("s", e.s).put("e", e.e).put("skipped", e.skipped));
            o.put("events", ev);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("state", o.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void load() {
        try {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            JSONObject o = new JSONObject(p.getString("state", "{}"));
            if (!o.has("status")) return;
            voice = o.optBoolean("voice", true); vib = o.optBoolean("vib", true); countdown = o.optBoolean("countdown", true);
            core.steps = parse(o.optString("steps", "[]"));
            core.status = o.optString("status", "idle"); core.idx = o.optInt("idx");
            core.start = o.optLong("start"); core.end = o.optLong("end"); core.rem = o.optLong("rem");
            JSONArray ev = o.optJSONArray("events");
            for (int i = 0; ev != null && i < ev.length(); i++) {
                JSONObject e = ev.getJSONObject(i);
                core.events.add(new PilotCore.Event(e.optString("key"), e.optLong("s"), e.optLong("e"), e.optBoolean("skipped")));
            }
        } catch (Exception ignored) {}
    }

    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        GymyOverlay.pilotHide(this);
        if (lock != null && lock.isHeld()) lock.release();
        if (tts != null) tts.shutdown();
        if (tone != null) tone.release();
        super.onDestroy();
    }
}
