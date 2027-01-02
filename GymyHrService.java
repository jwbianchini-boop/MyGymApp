package com.gymy.app;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.VibrationEffect;
import android.os.Vibrator;
import java.io.File;
import java.io.FileOutputStream;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import androidx.core.app.NotificationCompat;
import androidx.core.graphics.drawable.IconCompat;
import java.util.Calendar;
import java.util.UUID;

public class GymyHrService extends Service {
    public static final String CHANNEL_ID = "gymy_hr_fg_v1";
    public static final int NOTIF_ID = 49100;
    public static final String ACTION_START = "com.gymy.app.HR_START";
    public static final String ACTION_UPDATE = "com.gymy.app.HR_UPDATE";
    public static final String ACTION_STOP = "com.gymy.app.HR_STOP";
    public static final String ACTION_BACKGROUND = "com.gymy.app.HR_BACKGROUND";
    public static final String ACTION_FOREGROUND = "com.gymy.app.HR_FOREGROUND";
    /* two minutes after leaving the app outside a workout the link is dropped, even if the page is frozen */
    private static final long IDLE_MS = 120000L;
    private long idleStopAt = 0L;
    private final Runnable idleStop = new Runnable() { @Override public void run() { maybeIdleStop(); } };

    private void maybeIdleStop() {
        if (idleStopAt <= 0L) return;
        if (workoutTitle != null && !workoutTitle.trim().isEmpty()) { idleStopAt = 0L; return; }
        long left = idleStopAt - android.os.SystemClock.elapsedRealtime();
        if (left > 0L) return;
        idleStopAt = 0L;
        hrLog("שתי דקות מחוץ לאפליקציה בלי אימון: מתנתק");
        Intent stop = new Intent(getApplicationContext(), GymyHrService.class);
        stop.setAction(ACTION_STOP);
        onStartCommand(stop, 0, 0);
    }
    public static final String ACTION_LIVE_UPDATE = "com.gymy.app.HR_LIVE_UPDATE";
    public static final String ACTION_PING = "com.gymy.app.HR_PING";
    public static final String ACTION_VOL_DOWN_DOUBLE = "com.gymy.app.VOL_DOWN_DOUBLE";
    private MediaSession volMediaSession = null;
    private long lastVolDownMs = 0L;
    public static final String SUPP_CHANNEL_ID = "gymy_supp_rem_v1";
    public static final String ACTION_SUPP_REMINDER = "com.gymy.app.SUPP_REMINDER";
    public static final String EXTRA_SUPP_NAME = "suppName";
    public static final String EXTRA_SUPP_DOSE = "suppDose";
    public static final String EXTRA_SUPP_TIME = "suppTime";
    public static final String EXTRA_SUPP_CODE = "suppCode";
    public static final String EXTRA_CONN = "connected";
    public static final String EXTRA_TS = "ts";
    public static final String EXTRA_BPM = "bpm";
    public static final String EXTRA_NAME = "deviceName";
    public static final String EXTRA_ADDR = "deviceAddress";
    public static final String EXTRA_WORKOUT_TITLE = "workoutTitle";
    public static final String EXTRA_START_MS = "startEpochMs";
    public static final String EXTRA_KCAL = "kcal";
    public static final String EXTRA_RESET_SESSION = "resetSession";

    private static final String PREFS = "gymy_hr_fg_prefs";
    private static final String KEY_ADDR = "last_addr";
    private static final String KEY_NAME = "last_name";
    private static final String KEY_WORKOUT_TITLE = "active_workout_title";
    private static final String KEY_WORKOUT_START = "active_workout_start";
    private static final String KEY_WORKOUT_KCAL  = "active_workout_kcal";

    private static final UUID HR_SVC_UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HR_CHR_UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD_UUID   = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static volatile boolean isConnected = false;
    public static volatile int latestBpm = 0;
    public static volatile String latestDeviceName = "";
    public static volatile String latestDeviceAddress = "";
    public static volatile long lastUpdateMs = 0L;

    private static IconCompat cachedPenguinIcon = null;
    private static final String PENGUIN_STAT_B64 =
        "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" +
        "TkSuQmCC";

    private IconCompat getPenguinSmallIcon() {
        if (cachedPenguinIcon != null) return cachedPenguinIcon;
        try {
            byte[] raw = Base64.decode(PENGUIN_STAT_B64, Base64.DEFAULT);
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp != null) {
                cachedPenguinIcon = IconCompat.createWithBitmap(bmp);
                return cachedPenguinIcon;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private BluetoothGatt gatt = null;
    private volatile boolean isConnecting = false;
    private long lastNotifMs = 0L;
    private boolean shouldStayConnected = false;
    private volatile String workoutTitle = "";
    private volatile long workoutStartMs = 0L;
    private volatile int workoutKcal = 0;

    // Native persistent workout HR session (survives app swipe-away!)
    private long sessStartMs = 0L;
    private long sessSum = 0L;
    private int sessCount = 0;
    private int sessMin = 0;
    private int sessMax = 0;
    private long sessLastSampleMs = 0L;
    private long sessLastDiskMs = 0L;
    private final java.util.ArrayList<long[]> sessSamples = new java.util.ArrayList<>();

    private void resetWorkoutSession(long newStartMs) {
        sessStartMs = newStartMs;
        sessSum = 0L;
        sessCount = 0;
        sessMin = 0;
        sessMax = 0;
        sessLastSampleMs = 0L;
        sessLastDiskMs = 0L;
        sessSamples.clear();
        persistWorkoutSession(true);
    }

    private void recordWorkoutBpm(int bpm, long nowMs) {
        String wl = (workoutTitle != null) ? workoutTitle.trim() : "";
        if (wl.isEmpty() || wl.contains("מושהה") || workoutStartMs <= 0L) return;
        if (sessStartMs <= 0L) sessStartMs = workoutStartMs;
        sessSum += bpm;
        sessCount++;
        if (sessMin == 0 || bpm < sessMin) sessMin = bpm;
        if (bpm > sessMax) sessMax = bpm;
        if (sessSamples.isEmpty() || (nowMs - sessLastSampleMs) >= 5000L) {
            if (sessSamples.size() < 1440) {
                sessSamples.add(new long[]{nowMs, bpm});
            }
            sessLastSampleMs = nowMs;
        }
        persistWorkoutSession(false);
    }

    private void persistWorkoutSession(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - sessLastDiskMs) < 4000L) return;
        sessLastDiskMs = now;
        try {
            int avg = sessCount > 0 ? Math.round((float) sessSum / (float) sessCount) : 0;
            StringBuilder sb = new StringBuilder(1024);
            sb.append("{\"startMs\":").append(sessStartMs)
              .append(",\"sum\":").append(sessSum)
              .append(",\"count\":").append(sessCount)
              .append(",\"avg\":").append(avg)
              .append(",\"min\":").append(sessMin)
              .append(",\"max\":").append(sessMax)
              .append(",\"samples\":[");
            for (int i = 0; i < sessSamples.size(); i++) {
                long[] pt = sessSamples.get(i);
                if (i > 0) sb.append(',');
                sb.append('[').append(pt[0]).append(',').append(pt[1]).append(']');
            }
            sb.append("]}");
            File f = new File(getFilesDir(), "hr_workout_session.json");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }

    private void saveWorkoutMetaToPrefs() {
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_WORKOUT_TITLE, workoutTitle != null ? workoutTitle : "")
                .putLong(KEY_WORKOUT_START, workoutStartMs)
                .putInt(KEY_WORKOUT_KCAL, workoutKcal)
                .apply();
        } catch (Exception ignored) {}
    }

    private void restoreWorkoutStateIfNeeded() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            if ((workoutTitle == null || workoutTitle.trim().isEmpty()) && workoutStartMs <= 0L) {
                String savedTitle = prefs.getString(KEY_WORKOUT_TITLE, "");
                long savedStart = prefs.getLong(KEY_WORKOUT_START, 0L);
                int savedKcal = prefs.getInt(KEY_WORKOUT_KCAL, 0);
                if (!savedTitle.trim().isEmpty() && savedStart > 0L) {
                    workoutTitle = savedTitle.trim();
                    workoutStartMs = savedStart;
                    workoutKcal = savedKcal;
                }
            }
            if (sessStartMs <= 0L && sessSamples.isEmpty()) {
                File f = new File(getFilesDir(), "hr_workout_session.json");
                if (f.exists() && f.length() > 2 && f.length() < 262144) {
                    java.io.FileInputStream fis = new java.io.FileInputStream(f);
                    byte[] buf = new byte[(int) f.length()];
                    int n = fis.read(buf);
                    fis.close();
                    if (n > 0) {
                        org.json.JSONObject obj = new org.json.JSONObject(new String(buf, 0, n, "UTF-8"));
                        long fStart = obj.optLong("startMs", 0L);
                        if (fStart > 0L && (workoutStartMs <= 0L || Math.abs(fStart - workoutStartMs) < 60000L)) {
                            sessStartMs = fStart;
                            sessSum = obj.optLong("sum", 0L);
                            sessCount = obj.optInt("count", 0);
                            sessMin = obj.optInt("min", 0);
                            sessMax = obj.optInt("max", 0);
                            org.json.JSONArray arr = obj.optJSONArray("samples");
                            if (arr != null) {
                                sessSamples.clear();
                                for (int i = 0; i < arr.length(); i++) {
                                    org.json.JSONArray pt = arr.optJSONArray(i);
                                    if (pt != null && pt.length() >= 2) {
                                        long t = pt.optLong(0, 0L);
                                        long b = pt.optLong(1, 0L);
                                        if (t > 0L && b > 0L) {
                                            sessSamples.add(new long[]{t, b});
                                            sessLastSampleMs = t;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private int reconnectAttempts = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean notifTickRunning = false;
    private final Runnable notifTickRunnable = new Runnable() {
        @Override
        public void run() {
            String wl = (workoutTitle != null) ? workoutTitle.trim() : "";
            boolean active = !wl.isEmpty() && !wl.contains("מושהה") && workoutStartMs > 0L;
            if (!active) {
                notifTickRunning = false;
                return;
            }
            refreshNotif(true);
            handler.postDelayed(this, 1000L);
        }
    };

    private void syncNotifTicker() {
        String wl = (workoutTitle != null) ? workoutTitle.trim() : "";
        boolean active = !wl.isEmpty() && !wl.contains("מושהה") && workoutStartMs > 0L;
        if (active) {
            if (!notifTickRunning) {
                notifTickRunning = true;
                handler.removeCallbacks(notifTickRunnable);
                handler.postDelayed(notifTickRunnable, 1000L);
            }
        } else {
            notifTickRunning = false;
            handler.removeCallbacks(notifTickRunnable);
        }
    }

    private String formatElapsedBold(long elapsedMs) {
        long sec = Math.max(0L, elapsedMs / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0L) {
            return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(java.util.Locale.US, "%02d:%02d", m, s);
    }
    private final Runnable reconnectRunnable = new Runnable() {
        @Override
        public void run() {
            if (!shouldStayConnected) return;
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String addr = (latestDeviceAddress != null && !latestDeviceAddress.isEmpty())
                ? latestDeviceAddress
                : prefs.getString(KEY_ADDR, "");
            if (addr != null && !addr.trim().isEmpty()) {
                connectGattTo(addr.trim(), reconnectAttempts >= 3);
            }
        }
    };

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "דופק חי — ג'ימי",
                    NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("שומר על חיבור רציף לשעון דופק ברקע");
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    /* ---------- the live strength workout in its own notification, in the app design ---------- */
    public static final String ACTION_PLAYER_BTN = "com.gymy.app.PLAYER_BTN";
    private static GymyHrService self;
    private static org.json.JSONObject playerState;
    private static int playerBpm = 0;
    private static long playerDoneAt = 0L;
    private static final Handler playerHandler = new Handler(Looper.getMainLooper());
    private static Context playerCtx;
    private static final Runnable restOver = new Runnable() { @Override public void run() { showPlayer(); } };

    public static void updatePlayer(Context ctx, String json) {
        try {
            playerCtx = ctx.getApplicationContext();
            if (json == null || json.length() == 0) { clearPlayer(); return; }
            playerState = new org.json.JSONObject(json);
            showPlayer();
            playerHandler.removeCallbacks(bubbleTick);
            playerHandler.postDelayed(bubbleTick, 1000L);
        } catch (Exception ignored) {}
    }

    private static final Runnable bubbleTick = new Runnable() { @Override public void run() {
        if (playerState == null || playerCtx == null) return;
        drawBubble();
        playerHandler.postDelayed(this, 1000L);
    } };

    private static void clearPlayer() {
        playerHandler.removeCallbacks(restOver);
        boolean was = playerState != null;
        playerState = null;
        if (!was || playerCtx == null) return;
        NotificationManager nm = (NotificationManager) playerCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (self != null) nm.notify(NOTIF_ID, self.buildNotif(self.latestBpm, self.latestDeviceName, self.isConnected));
        else nm.cancel(NOTIF_ID);
    }

    private static boolean resting() {
        return playerState != null && "rest".equals(playerState.optString("mode")) && System.currentTimeMillis() < playerState.optLong("restEnd");
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(Math.round(v * 10) / 10.0);
    }

    private static void showPlayer() {
        try {
            if ((playerState == null && cardioState == null) || playerCtx == null) return;
            NotificationManager nm = (NotificationManager) playerCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            int bpm = self != null ? self.latestBpm : playerBpm;
            lastBpm = bpm;
            Notification n = playerState != null ? buildPlayer(playerCtx, bpm) : buildCardio(playerCtx, bpm);
            if (nm != null) nm.notify(NOTIF_ID, n);
            drawBubble();
        } catch (Exception ignored) {}
    }

    private static int res(Context ctx, String type, String name) {
        return ctx.getResources().getIdentifier(name, type, ctx.getPackageName());
    }

    private static int id(Context ctx, String name) { return res(ctx, "id", name); }

    private static void tap(Context ctx, android.widget.RemoteViews v, String view, int code, String cmd) {
        Intent it = new Intent(ctx, GymyHrService.class).setAction(ACTION_PLAYER_BTN).putExtra("cmd", cmd);
        PendingIntent pi = PendingIntent.getService(ctx, code, it, PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        v.setOnClickPendingIntent(id(ctx, view), pi);
    }

    private static Notification buildPlayer(Context ctx, int bpm) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "אימון פעיל", NotificationManager.IMPORTANCE_LOW));
        }
        playerBpm = bpm;
        boolean rest = resting();
        boolean all = "done".equals(playerState.optString("mode"));
        /* same zones and colors as the heart box in the live workout */
        int maxHr = Math.max(150, playerState.optInt("maxHr", 185));
        double pct = bpm > 0 ? bpm * 100.0 / maxHr : 0;
        int zone = bpm <= 0 ? 0 : pct < 60 ? 1 : pct < 70 ? 2 : pct < 80 ? 3 : pct < 90 ? 4 : 5;
        String hr = bpm > 0 ? "❤️ " + bpm + " BPM" : "❤️ --";

        String ex = playerState.optString("ex");
        int no = playerState.optInt("no"), of = playerState.optInt("of");
        String next = playerState.optString("next");
        String kg = playerState.optString("kg").length() == 0 ? "" : num(playerState.optDouble("kg", 0));
        String values = (kg.length() > 0 ? kg + " ק״ג × " : "") + playerState.optInt("reps");
        String count = "סט " + no + " מתוך " + of;
        if (playerState.optInt("total") > 0) count += " · " + playerState.optInt("done") + "/" + playerState.optInt("total") + " באימון";
        String title = all ? "כל הסטים בוצעו 💪" : rest ? "מנוחה" : ex;
        String sub = all ? "פתחו את ג׳ימי לסיום" : rest ? playerState.optString("saved") : count;
        String foot = all ? "" : rest ? "הבא: " + ex + " · סט " + no + " · " + values
                : no < of ? "אחר כך: סט " + (no + 1) + " מתוך " + of
                : next.length() > 0 ? "התרגיל הבא: " + next : "סט אחרון";

        android.widget.RemoteViews big = new android.widget.RemoteViews(ctx.getPackageName(), res(ctx, "layout", "gy_nb"));
        android.widget.RemoteViews small = new android.widget.RemoteViews(ctx.getPackageName(), res(ctx, "layout", "gy_ns"));
        for (android.widget.RemoteViews v : new android.widget.RemoteViews[]{big, small}) {
            v.setTextViewText(id(ctx, "gy_title"), title);
            v.setTextViewText(id(ctx, "gy_hr"), hr);
            v.setInt(id(ctx, "gy_hr"), "setBackgroundResource", res(ctx, "drawable", "gy_z" + zone));
        }
        big.setTextViewText(id(ctx, "gy_sub"), sub);
        small.setTextViewText(id(ctx, "gy_sub"), all || rest ? sub : "סט " + no + "/" + of + " · " + values);
        big.setTextViewText(id(ctx, "gy_foot"), foot);
        big.setViewVisibility(id(ctx, "gy_set"), !rest && !all ? android.view.View.VISIBLE : android.view.View.GONE);
        big.setViewVisibility(id(ctx, "gy_rest"), rest ? android.view.View.VISIBLE : android.view.View.GONE);
        big.setViewVisibility(id(ctx, "gy_spot_row"), !rest && !all ? android.view.View.VISIBLE : android.view.View.GONE);
        big.setViewVisibility(id(ctx, "gy_foot"), all ? android.view.View.GONE : android.view.View.VISIBLE);
        if (rest) {
            long left = playerState.optLong("restEnd") - System.currentTimeMillis();
            big.setChronometer(id(ctx, "gy_clock"), android.os.SystemClock.elapsedRealtime() + left, null, true);
            if (Build.VERSION.SDK_INT >= 24) big.setChronometerCountDown(id(ctx, "gy_clock"), true);
            tap(ctx, big, "gy_less", 9301, "less30");
            tap(ctx, big, "gy_more", 9302, "more30");
            tap(ctx, big, "gy_ready", 9303, "ready");
        } else if (!all) {
            big.setTextViewText(id(ctx, "gy_kg"), kg.length() > 0 ? kg : "0");
            big.setTextViewText(id(ctx, "gy_reps"), String.valueOf(playerState.optInt("reps")));
            big.setTextViewText(id(ctx, "gy_ok"), "✓ סיימתי סט " + no);
            tap(ctx, big, "gy_kg_up", 9304, "kgUp");
            tap(ctx, big, "gy_kg_down", 9305, "kgDown");
            tap(ctx, big, "gy_rep_up", 9306, "repUp");
            tap(ctx, big, "gy_rep_down", 9307, "repDown");
            tap(ctx, big, "gy_ok", 9308, "done");
            big.setTextViewText(id(ctx, "gy_spot"), "🤝 " + num(playerState.optDouble("spot", 0)));
            tap(ctx, big, "gy_sp_up", 9309, "spUp");
            tap(ctx, big, "gy_sp_down", 9310, "spDown");
        }

        Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (launch != null) { launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP); launch.putExtra("openLiveWorkout", true); }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL_ID) : new Notification.Builder(ctx);
        nb.setContentTitle(title).setContentText(sub).setOngoing(true).setOnlyAlertOnce(true)
                .setSmallIcon(ctx.getApplicationInfo().icon != 0 ? ctx.getApplicationInfo().icon : android.R.drawable.ic_media_play)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (Build.VERSION.SDK_INT >= 24) nb.setCustomContentView(small).setCustomBigContentView(big).setStyle(new Notification.DecoratedCustomViewStyle());
        if (launch != null) nb.setContentIntent(PendingIntent.getActivity(ctx, 9200, launch, PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)));

        floating = big;
        playerHandler.removeCallbacks(restOver);
        if (rest) playerHandler.postDelayed(restOver, Math.max(500L, playerState.optLong("restEnd") - System.currentTimeMillis() + 200L));
        return nb.build();
    }

    /* ---------- the live cardio workout: notification, milestones and what shows above other apps ---------- */
    private static org.json.JSONObject cardioState;
    private static String flash = "";
    private static long flashUntil = 0L;
    private static android.os.PowerManager.WakeLock cardioLock;
    private static final java.util.ArrayList<Runnable> stones = new java.util.ArrayList<>();
    private static final Runnable cardioTick = new Runnable() { @Override public void run() {
        if (cardioState == null || playerCtx == null) return;
        drawBubble();
        playerHandler.postDelayed(this, 1000L);
    } };

    public static void updateCardio(Context ctx, String json) {
        try {
            playerCtx = ctx.getApplicationContext();
            for (Runnable r : stones) playerHandler.removeCallbacks(r);
            stones.clear();
            playerHandler.removeCallbacks(cardioTick);
            if (json == null || json.length() == 0) { clearCardio(); return; }
            cardioState = new org.json.JSONObject(json);
            boolean paused = cardioState.optBoolean("paused");
            if (cardioLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager) playerCtx.getSystemService(Context.POWER_SERVICE);
                cardioLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "gymy:cardio");
                cardioLock.setReferenceCounted(false);
            }
            if (paused) { if (cardioLock.isHeld()) cardioLock.release(); }
            else cardioLock.acquire(3 * 60 * 60 * 1000L);
            org.json.JSONArray list = cardioState.optJSONArray("stones");
            long base = cardioState.optLong("base");
            for (int i = 0; !paused && list != null && i < list.length(); i++) {
                final org.json.JSONObject m = list.getJSONObject(i);
                long wait = base + m.optLong("at") * 1000L - System.currentTimeMillis();
                if (wait <= 500L) continue;
                Runnable r = new Runnable() { @Override public void run() { reach(m); } };
                stones.add(r);
                playerHandler.postDelayed(r, wait);
            }
            showPlayer();
            playerHandler.post(cardioTick);
        } catch (Exception ignored) {}
    }

    private static void clearCardio() {
        boolean was = cardioState != null;
        cardioState = null;
        flashUntil = 0L;
        if (cardioLock != null && cardioLock.isHeld()) cardioLock.release();
        if (playerCtx == null) return;
        GymyOverlay.hide(playerCtx);
        if (!was || playerState != null) return;
        NotificationManager nm = (NotificationManager) playerCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (self != null) nm.notify(NOTIF_ID, self.buildNotif(self.latestBpm, self.latestDeviceName, self.isConnected));
        else nm.cancel(NOTIF_ID);
    }

    private static void reach(org.json.JSONObject m) {
        if (cardioState == null || playerCtx == null) return;
        String kind = m.optString("k");
        flash = m.optString("title");
        flashUntil = System.currentTimeMillis() + 60000L;
        showPlayer();
        boolean gold = "last".equals(kind) || "end".equals(kind);
        GymyOverlay.popup(playerCtx, flash, m.optString("text"), gold ? 0xFFFBBF24 : 0xFF2DD4BF, "last".equals(kind) ? 60 : 0);
        try {
            Vibrator v = (Vibrator) playerCtx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && !GymyOverlay.appVisible) {
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot("end".equals(kind) ? 700 : 300, VibrationEffect.DEFAULT_AMPLITUDE));
                else v.vibrate(300);
            }
        } catch (Exception ignored) {}
    }

    private static int zoneOf(int bpm, int maxHr) {
        double pct = bpm > 0 ? bpm * 100.0 / Math.max(150, maxHr) : 0;
        return bpm <= 0 ? 0 : pct < 60 ? 1 : pct < 70 ? 2 : pct < 80 ? 3 : pct < 90 ? 4 : 5;
    }

    private static final int[] ZONE_LINE = {0xFF94A3B8, 0xFF38BDF8, 0xFF2DD4BF, 0xFFA3E635, 0xFFA78BFA, 0xFFE879F9};

    private static android.widget.RemoteViews floating;
    private static int lastBpm = 0;

    static void drawBubble() {
        if (playerCtx == null) return;
        if (playerState == null && cardioState == null) { GymyOverlay.hidePanel(playerCtx); return; }
        if (floating == null) return;
        String pill = "●  אימון";
        if (cardioState != null) {
            long ms = System.currentTimeMillis() - cardioState.optLong("base");
            pill = (cardioState.optBoolean("paused") ? "⏸" : String.format(java.util.Locale.US, "%02d:%02d", ms / 60000, (ms / 1000) % 60));
        }
        /* the smallest window always shows the live heart rate, big, and the rest that is running */
        String clock = "";
        if (cardioState == null && playerState != null && "rest".equals(playerState.optString("mode"))) {
            long left = Math.max(0, (playerState.optLong("restEnd") - System.currentTimeMillis() + 999) / 1000);
            clock = String.format(java.util.Locale.US, "\u23F1 %d:%02d", left / 60, left % 60);
        }
        pill = "♥ " + (lastBpm > 0 ? String.valueOf(lastBpm) : "--") + (cardioState != null ? "   " + pill : clock.isEmpty() ? "" : "   " + clock);
        org.json.JSONObject mini = cardioState != null ? cardioState.optJSONObject("mini") : null;
        GymyOverlay.style(mini != null ? mini.optInt("alpha", 92) : 100, mini != null && "video".equals(mini.optString("mode")));
        CharSequence shownPill = pill;
        String now = cardioState != null ? cardioState.optString("line", "") : "";
        if (now.length() > 0) {
            android.text.SpannableString two = new android.text.SpannableString(pill + "\n" + now);
            two.setSpan(new android.text.style.RelativeSizeSpan(0.55f), pill.length() + 1, two.length(), 0);
            shownPill = two;
        }
        int maxHr = cardioState != null ? cardioState.optInt("maxHr", 185) : playerState.optInt("maxHr", 185);
        GymyOverlay.heart = lastBpm > 0 ? ZONE_LINE[zoneOf(lastBpm, maxHr)] : 0xFFFFFFFF;
        GymyOverlay.panel(playerCtx, floating, shownPill);
    }

    static void refreshFloating() { if (playerState != null || cardioState != null) showPlayer(); }

    private static Notification buildCardio(Context ctx, int bpm) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "אימון פעיל", NotificationManager.IMPORTANCE_LOW));
        }
        int zone = zoneOf(bpm, cardioState.optInt("maxHr", 185));
        String hr = bpm > 0 ? "❤️ " + bpm : "❤️ --";
        boolean el = cardioState.optBoolean("el"), paused = cardioState.optBoolean("paused");
        long base = cardioState.optLong("base"), goal = cardioState.optLong("goal"), now = System.currentTimeMillis();
        long ran = Math.max(0L, now - base);
        String sub = goal <= 0 ? "פעילות לא מתוכננת" : ran >= goal * 60000L ? "🏆 היעד הושלם · בונוס" : "מתוך " + goal + " דקות";
        String title = now < flashUntil ? flash : cardioState.optString("title");
        String line = cardioState.optString("line", "");

        android.widget.RemoteViews big = new android.widget.RemoteViews(ctx.getPackageName(), res(ctx, "layout", "gy_cb"));
        android.widget.RemoteViews small = new android.widget.RemoteViews(ctx.getPackageName(), res(ctx, "layout", "gy_cs"));
        for (android.widget.RemoteViews v : new android.widget.RemoteViews[]{big, small}) {
            v.setInt(id(ctx, "gy_root"), "setBackgroundResource", res(ctx, "drawable", "gy_z" + zone));
            v.setTextViewText(id(ctx, "gy_title"), title);
            v.setTextViewText(id(ctx, "gy_sub"), sub);
            v.setTextViewText(id(ctx, "gy_hr"), hr);
            v.setTextColor(id(ctx, "gy_hr"), ZONE_LINE[zone]);
            v.setChronometer(id(ctx, "gy_clock"), SystemClock.elapsedRealtime() - ran, null, !paused);
        }
        double a = cardioState.optDouble("a", 0), b = cardioState.optDouble("b", 0);
        /* what the strip holds is chosen in the app settings */
        org.json.JSONObject mini = cardioState.optJSONObject("mini");
        if (mini == null) mini = new org.json.JSONObject();
        show(ctx, big, "gy_spbox", mini.optBoolean("spotify", true));
        show(ctx, big, "gy_clock", mini.optBoolean("time", true));
        show(ctx, big, "gy_hr", mini.optBoolean("bpm", true));
        show(ctx, big, "gy_done", mini.optBoolean("flag", true));
        boolean full = !"video".equals(mini.optString("mode", "full"));
        show(ctx, big, "gy_b_box", mini.optBoolean("speed", true));
        show(ctx, big, "gy_a_box", mini.optBoolean("incline", true));
        show(ctx, big, "gy_kc", mini.optBoolean("kcal", false));
        show(ctx, big, "gy_row2", full);
        big.setTextViewText(id(ctx, "gy_kc"), "🔥 " + cardioState.optInt("kcal"));
        show(ctx, big, "gy_title", now < flashUntil);
        show(ctx, big, "gy_sub", true);
        big.setTextViewText(id(ctx, "gy_sub"), full || line.length() == 0 ? sub : sub + " · " + line);
        small.setTextViewText(id(ctx, "gy_sub"), line.length() == 0 ? sub : sub + " · " + line);
        show(ctx, small, "gy_sub", true);
        tap(ctx, big, "gy_m_prev", 9411, "m:prev");
        tap(ctx, big, "gy_m_toggle", 9412, "m:toggle");
        tap(ctx, big, "gy_m_next", 9413, "m:next");
        big.setTextViewText(id(ctx, "gy_a_name"), el ? "שיפוע" : "שיפוע %");
        big.setTextViewText(id(ctx, "gy_b_name"), el ? "התנגדות" : "מהירות");
        big.setTextViewText(id(ctx, "gy_a"), num(a));
        big.setTextViewText(id(ctx, "gy_b"), num(b));
        String ka = el ? "inc" : "grade", kb = el ? "res" : "speed";
        tap(ctx, big, "gy_a_up", 9401, "c:" + ka + ":1");
        tap(ctx, big, "gy_a_down", 9402, "c:" + ka + ":-1");
        tap(ctx, big, "gy_b_up", 9403, "c:" + kb + ":1");
        tap(ctx, big, "gy_b_down", 9404, "c:" + kb + ":-1");

        Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (launch != null) { launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP); launch.putExtra("openLiveWorkout", true); }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent end = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
        if (end != null) {
            end.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            end.putExtra(GymyWidget.EXTRA_ACTION, "cardioFinish");
            big.setOnClickPendingIntent(id(ctx, "gy_done"), PendingIntent.getActivity(ctx, 9405, end, flags));
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL_ID) : new Notification.Builder(ctx);
        nb.setContentTitle(title).setContentText(sub).setOngoing(true).setOnlyAlertOnce(true)
                .setSmallIcon(ctx.getApplicationInfo().icon != 0 ? ctx.getApplicationInfo().icon : android.R.drawable.ic_media_play)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        floating = big;
        if (Build.VERSION.SDK_INT >= 24) nb.setCustomContentView(small).setCustomBigContentView(big).setStyle(new Notification.DecoratedCustomViewStyle());
        if (launch != null) nb.setContentIntent(PendingIntent.getActivity(ctx, 9200, launch, flags));
        return nb.build();
    }

    private static void show(Context ctx, android.widget.RemoteViews v, String view, boolean on) {
        v.setViewVisibility(id(ctx, view), on ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private static void press(String cmd) {
        try {
            if (cmd != null && cmd.startsWith("m:")) {
                if (playerCtx != null) GymyMedia.quiet(playerCtx, cmd.substring(2));
                return;
            }
            if (cmd != null && cmd.startsWith("c:") && cardioState != null) {
                String[] part = cmd.split(":");
                String k = part[1];
                double by = Double.parseDouble(part[2]) * ("speed".equals(k) ? 0.1 : "grade".equals(k) ? 0.5 : 1);
                String slot = "inc".equals(k) || "grade".equals(k) ? "a" : "b";
                cardioState.put(slot, Math.max(0, Math.round((cardioState.optDouble(slot, 0) + by) * 10) / 10.0));
                GymyHealthPlugin.sendPlayerAction(new org.json.JSONObject().put("a", cmd).toString());
                showPlayer();
                return;
            }
            if (playerState == null) return;
            double kg = playerState.optDouble("kg", 0);
            int reps = playerState.optInt("reps");
            String send = cmd;
            if ("kgUp".equals(cmd) || "kgDown".equals(cmd)) {
                double step = 0.5;
                playerState.put("kg", Math.max(0, kg + ("kgUp".equals(cmd) ? step : -step)));
                send = "adj";
            } else if ("repUp".equals(cmd) || "repDown".equals(cmd)) {
                playerState.put("reps", Math.max(1, reps + ("repUp".equals(cmd) ? 1 : -1)));
                send = "adj";
            } else if ("spUp".equals(cmd) || "spDown".equals(cmd)) {
                playerState.put("spot", Math.max(0, playerState.optDouble("spot", 0) + ("spUp".equals(cmd) ? 0.5 : -0.5)));
                send = "spot";
            } else if ("less30".equals(cmd) || "more30".equals(cmd)) {
                int d = "more30".equals(cmd) ? 30 : -30;
                playerState.put("restSec", Math.max(1, playerState.optInt("restSec") + d));
                playerState.put("restEnd", playerState.optLong("restEnd") + d * 1000L);
                send = d > 0 ? "more" : "less";
            } else if ("ready".equals(cmd)) {
                playerState.put("mode", "set");
                send = "ready";
            } else if ("done".equals(cmd)) {
                if (System.currentTimeMillis() - playerDoneAt < 1500L) return;
                playerDoneAt = System.currentTimeMillis();
                send = "done";
            }
            org.json.JSONObject out = new org.json.JSONObject();
            out.put("a", send);
            out.put("key", playerState.optString("key"));
            out.put("kg", playerState.optString("kg").length() == 0 ? "" : playerState.optDouble("kg", 0));
            out.put("reps", playerState.optInt("reps"));
            out.put("spot", playerState.optDouble("spot", 0));
            GymyHealthPlugin.sendPlayerAction(out.toString());
            showPlayer();
        } catch (Exception ignored) {}
    }

    private Notification buildNotif(int bpm, String devName, boolean conn) {
        self = this;
        if (playerState != null) {
            if (playerCtx == null) playerCtx = getApplicationContext();
            return buildPlayer(playerCtx, bpm);
        }
        if (cardioState != null) {
            if (playerCtx == null) playerCtx = getApplicationContext();
            return buildCardio(playerCtx, bpm);
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch == null) {
            launch = new Intent(this, MainActivity.class);
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        launch.putExtra("openLiveWorkout", true);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch, flags);

        String wLabel = (workoutTitle != null) ? workoutTitle.trim() : "";
        boolean hasWorkout = !wLabel.isEmpty();
        boolean isPausedW = hasWorkout && wLabel.contains("מושהה");
        String title;
        if (!hasWorkout) {
            if (bpm > 0) {
                title = "🐧 ג'ימי איתך תמיד • ❤️ " + bpm + " BPM";
            } else {
                title = "🐧 ג'ימי איתך תמיד";
            }
        } else {
            String prefix = isPausedW ? "⏸️ " : "🔥 ";
            String timerStr = "";
            if (!isPausedW && workoutStartMs > 0L) {
                timerStr = "⏱ " + formatElapsedBold(Math.max(0L, System.currentTimeMillis() - workoutStartMs)) + " | ";
            }
            if (bpm > 0) {
                title = timerStr + prefix + wLabel + " • ❤️ " + bpm + " BPM";
            } else {
                title = timerStr + prefix + wLabel;
            }
        }
        StringBuilder sub = new StringBuilder();
        if (workoutKcal > 0) sub.append("~").append(workoutKcal).append(" קלוריות");
        if (devName != null && !devName.trim().isEmpty()) {
            if (sub.length() > 0) sub.append(" • ");
            sub.append(devName.trim());
        }
        if (sub.length() == 0) sub.append("ג'ימי פועל ברקע");

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID);
        IconCompat pIcon = getPenguinSmallIcon();
        if (pIcon != null) {
            b.setSmallIcon(pIcon);
        } else {
            b.setSmallIcon(getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.stat_sys_data_bluetooth);
        }
        b
            .setContentTitle(title)
            .setContentText(sub.toString())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(pi);

        if (hasWorkout && workoutStartMs > 0L && !isPausedW) {
            b.setWhen(workoutStartMs);
            b.setShowWhen(true);
            b.setUsesChronometer(true);
        } else {
            b.setUsesChronometer(false);
            b.setShowWhen(false);
        }
        return b.build();
    }

    private void publishLiveState() {
        long hrTs = lastUpdateMs;
        try {
            String safeName = (latestDeviceName != null ? latestDeviceName : "").replace("\"", "").replace("\\", "");
            String safeAddr = (latestDeviceAddress != null ? latestDeviceAddress : "").replace("\"", "").replace("\\", "");
            String json = "{\"connected\":" + isConnected + ",\"bpm\":" + latestBpm
                + ",\"name\":\"" + safeName + "\",\"addr\":\"" + safeAddr + "\",\"ts\":" + hrTs + "}";
            File f = new File(getFilesDir(), "hr_live_state.json");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(json.getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            prefs.edit()
                .putBoolean("live_conn", isConnected)
                .putInt("live_bpm", latestBpm)
                .putString("live_name", latestDeviceName != null ? latestDeviceName : "")
                .putString("live_addr", latestDeviceAddress != null ? latestDeviceAddress : "")
                .putLong("live_ts", hrTs)
                .commit();
        } catch (Exception ignored) {}
        try {
            Intent bi = new Intent(ACTION_LIVE_UPDATE);
            bi.setPackage(getPackageName());
            bi.putExtra(EXTRA_CONN, isConnected);
            bi.putExtra(EXTRA_BPM, latestBpm);
            bi.putExtra(EXTRA_NAME, latestDeviceName != null ? latestDeviceName : "");
            bi.putExtra(EXTRA_ADDR, latestDeviceAddress != null ? latestDeviceAddress : "");
            bi.putExtra(EXTRA_TS, hrTs);
            sendBroadcast(bi);
        } catch (Exception ignored) {}
    }

    private void refreshNotif(boolean force) {
        publishLiveState();
        long now = System.currentTimeMillis();
        if (!force && (now - lastNotifMs) < 400L) return;
        lastNotifMs = now;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotif(latestBpm, latestDeviceName, isConnected));
        }
    }

    private void scheduleReconnect() {
        handler.removeCallbacks(reconnectRunnable);
        if (!shouldStayConnected) return;
        long delayMs;
        if (reconnectAttempts == 0) delayMs = 2000L;
        else if (reconnectAttempts == 1) delayMs = 4000L;
        else if (reconnectAttempts == 2) delayMs = 8000L;
        else delayMs = 15000L;
        reconnectAttempts++;
        handler.postDelayed(reconnectRunnable, delayMs);
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                hrLog("מחובר");
                isConnected = true;
                isConnecting = false;
                reconnectAttempts = 0;
                handler.removeCallbacks(reconnectRunnable);
                refreshNotif(true);
                try { g.discoverServices(); } catch (Exception ignored) {}
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                hrLog("התנתק, קוד " + status + (status == 8 ? " (הקשר אבד: מרחק או הצמיד הפסיק לשדר)" : status == 19 ? " (הצמיד ניתק)" : status == 22 || status == 0 ? " (הטלפון ניתק)" : status == 133 ? " (תקלת בלוטות׳ באנדרואיד)" : ""));
                isConnected = false;
                isConnecting = false;
                latestBpm = 0;
                lastUpdateMs = 0L;
                refreshNotif(true);
                if (shouldStayConnected) {
                    scheduleReconnect();
                }
            }
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                if (shouldStayConnected) scheduleReconnect();
                return;
            }
            try {
                BluetoothGattService svc = g.getService(HR_SVC_UUID);
                if (svc == null) { hrLog("הצמיד לא משדר דופק (שיתוף דופק כבוי?)"); return; }
                BluetoothGattCharacteristic chr = svc.getCharacteristic(HR_CHR_UUID);
                if (chr == null) return;
                g.setCharacteristicNotification(chr, true);
                BluetoothGattDescriptor d = chr.getDescriptor(CCCD_UUID);
                if (d != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    } else {
                        d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        g.writeDescriptor(d);
                    }
                }
            } catch (Exception ignored) {}
        }

        private void parseHrBytes(byte[] data) {
            if (data == null || data.length < 2) return;
            int flags = data[0] & 0xFF;
            int bpm;
            if ((flags & 0x01) == 0) {
                bpm = data[1] & 0xFF;
            } else if (data.length >= 3) {
                bpm = ((data[2] & 0xFF) << 8) | (data[1] & 0xFF);
            } else {
                return;
            }
            handler.post(idleStop);
            if (bpm > 25 && bpm < 250) {
                isConnected = true;
                isConnecting = false;
                reconnectAttempts = 0;
                latestBpm = bpm;
                long nowMs = System.currentTimeMillis();
                if (lastUpdateMs == 0L) hrLog("מגיע דופק: " + bpm);
                else if (nowMs - lastUpdateMs > 10000L) hrLog("הפסקה של " + ((nowMs - lastUpdateMs) / 1000) + " שנ׳ בלי נתונים");
                lastUpdateMs = nowMs;
                recordWorkoutBpm(bpm, nowMs);
                refreshNotif(false);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic chr) {
            if (HR_CHR_UUID.equals(chr.getUuid())) {
                parseHrBytes(chr.getValue());
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic chr, byte[] value) {
            if (HR_CHR_UUID.equals(chr.getUuid())) {
                parseHrBytes(value);
            }
        }
    };

    @SuppressLint("MissingPermission")
    private void connectGattTo(String addr, boolean autoConnect) {
        if (addr == null || addr.trim().isEmpty()) return;
        String clean = addr.trim();
        shouldStayConnected = true;
        if (gatt != null && clean.equalsIgnoreCase(latestDeviceAddress) && (isConnected || isConnecting)) {
            publishLiveState();
            return;
        }
        closeGatt();
        latestDeviceAddress = clean;
        isConnecting = true;
        hrLog("מנסה להתחבר" + (autoConnect ? " (חיבור אוטומטי)" : ""));
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                hrLog("הבלוטות׳ בטלפון כבוי");
                scheduleReconnect();
                return;
            }
            BluetoothDevice dev = adapter.getRemoteDevice(clean);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                gatt = dev.connectGatt(this, autoConnect, gattCb, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = dev.connectGatt(this, autoConnect, gattCb);
            }
        } catch (Exception e) {
            hrLog("שגיאה בחיבור: " + e.getClass().getSimpleName() + " " + e.getMessage());
            scheduleReconnect();
        }
    }

    /* a short diary of the link to the watch, to see why it drops */
    private synchronized void hrLog(String what) {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "hr_link_log.txt");
            if (f.length() > 40000) {
                java.util.List<String> all = java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                java.nio.file.Files.write(f.toPath(), all.subList(all.size() / 2, all.size()), java.nio.charset.StandardCharsets.UTF_8);
            }
            String line = new java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + "  " + what + "\n";
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            out.write(line.getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {}
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        isConnecting = false;
        if (gatt != null) {
            try { gatt.disconnect(); } catch (Exception ignored) {}
            try { gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String action = (intent != null && intent.getAction() != null) ? intent.getAction() : ACTION_START;
        if (ACTION_START.equals(action) && intent != null) {
            String _wtCheck = intent.getStringExtra(EXTRA_WORKOUT_TITLE);
            if (_wtCheck != null && !_wtCheck.trim().isEmpty() && !"__IDLE__".equals(_wtCheck)) {
                startVolDownSession();
            }
        }

        if (ACTION_BACKGROUND.equals(action)) {
            handler.removeCallbacks(idleStop);
            if (!shouldStayConnected) { idleStopAt = 0L; stopSelf(); return START_NOT_STICKY; }
            idleStopAt = android.os.SystemClock.elapsedRealtime() + IDLE_MS;
            handler.postDelayed(idleStop, IDLE_MS + 500L);
            return START_STICKY;
        }
        if (ACTION_FOREGROUND.equals(action)) {
            idleStopAt = 0L;
            handler.removeCallbacks(idleStop);
            if (!shouldStayConnected) { stopSelf(); return START_NOT_STICKY; }
            return START_STICKY;
        }

        if (ACTION_STOP.equals(action)) {
            idleStopAt = 0L;
            handler.removeCallbacks(idleStop);
            hrLog("האפליקציה ביקשה לנתק");
            clearCardio();
            stopVolDownSession();
            notifTickRunning = false;
            handler.removeCallbacks(notifTickRunnable);
            shouldStayConnected = false;
            handler.removeCallbacks(reconnectRunnable);
            closeGatt();
            isConnected = false;
            latestBpm = 0;
            lastUpdateMs = 0L;
            latestDeviceAddress = "";
            persistWorkoutSession(true);
            workoutTitle = "";
            workoutStartMs = 0L;
            workoutKcal = 0;
            saveWorkoutMetaToPrefs();
            // v88: Keep KEY_ADDR and KEY_NAME saved so next workout auto-connects immediately!
            publishLiveState();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_PING.equals(action)) {
            publishLiveState();
            return START_STICKY;
        }
        if (ACTION_PLAYER_BTN.equals(action)) {
            press(intent.getStringExtra("cmd"));
            return START_STICKY;
        }
        if (ACTION_DAY_SUMMARY.equals(action)) {
            handleDaySummary();
            return shouldStayConnected ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_WEEK_REMINDER.equals(action)) {
            handleWeekReminder();
            return shouldStayConnected ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_SUPP_REMINDER.equals(action)) {
            handleSuppReminderIntent(intent);
            return shouldStayConnected ? START_STICKY : START_NOT_STICKY;
        }

        ensureChannel();
        shouldStayConnected = true;
        restoreWorkoutStateIfNeeded();
        if (intent != null) {
            int b = intent.getIntExtra(EXTRA_BPM, 0);
            String wt = intent.getStringExtra(EXTRA_WORKOUT_TITLE);
            if ("__IDLE__".equals(wt)) {
                persistWorkoutSession(true);
                workoutTitle = "";
                workoutStartMs = 0L;
                workoutKcal = 0;
                saveWorkoutMetaToPrefs();
            } else if (wt != null && !wt.trim().isEmpty()) {
                workoutTitle = wt.trim();
            }
            boolean forceResetSess = intent.getBooleanExtra(EXTRA_RESET_SESSION, false);
            long sms = intent.getLongExtra(EXTRA_START_MS, 0L);
            if (sms > 0L) {
                boolean sameWorkout = (sessStartMs > 0L && Math.abs(sessStartMs - sms) < 60000L);
                // also restore it after an idle signal, or recording never resumes for this workout
                if (!sameWorkout || workoutStartMs <= 0L) {
                    workoutStartMs = sms;
                }
                if ((forceResetSess && !(sameWorkout && sessCount > 0)) || (!sameWorkout && sessCount == 0)) {
                    resetWorkoutSession(sms);
                }
            }
            int wk = intent.getIntExtra(EXTRA_KCAL, -1);
            if (wk >= 0) workoutKcal = wk;
            if (!"__IDLE__".equals(wt)) {
                saveWorkoutMetaToPrefs();
            }
            if (b > 0) latestBpm = b;
            String n = intent.getStringExtra(EXTRA_NAME);
            if (n != null && !n.trim().isEmpty()) {
                latestDeviceName = n.trim();
                prefs.edit().putString(KEY_NAME, latestDeviceName).apply();
            }
            String a = intent.getStringExtra(EXTRA_ADDR);
            if (a != null && !a.trim().isEmpty()) {
                prefs.edit().putString(KEY_ADDR, a.trim()).apply();
                connectGattTo(a.trim(), false);
            } else if (!isConnected) {
                String savedAddr = prefs.getString(KEY_ADDR, "");
                if (!savedAddr.isEmpty()) connectGattTo(savedAddr, false);
            }
        } else {
            String savedAddr = prefs.getString(KEY_ADDR, "");
            String savedName = prefs.getString(KEY_NAME, "");
            if (!savedName.isEmpty()) latestDeviceName = savedName;
            if (!savedAddr.isEmpty()) connectGattTo(savedAddr, true);
        }

        syncNotifTicker();
        Notification notif = buildNotif(latestBpm, latestDeviceName, isConnected);
        if (ACTION_UPDATE.equals(action)) {
            refreshNotif(true);
            return START_STICKY;
        }

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } catch (Throwable t) {
                try {
                    startForeground(NOTIF_ID, notif);
                } catch (Throwable ignored) {}
            }
        } else {
            startForeground(NOTIF_ID, notif);
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try {
            persistWorkoutSession(true);
            saveWorkoutMetaToPrefs();
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedAddr = prefs.getString(KEY_ADDR, "");
            if (shouldStayConnected && workoutTitle != null && !workoutTitle.trim().isEmpty() && savedAddr != null && !savedAddr.isEmpty()) {
                Intent restart = new Intent(getApplicationContext(), GymyHrService.class);
                restart.setAction(ACTION_START);
                restart.putExtra(EXTRA_ADDR, savedAddr);
                restart.putExtra(EXTRA_NAME, prefs.getString(KEY_NAME, ""));
                restart.putExtra(EXTRA_BPM, latestBpm);
                restart.putExtra(EXTRA_WORKOUT_TITLE, workoutTitle);
                restart.putExtra(EXTRA_START_MS, workoutStartMs);
                restart.putExtra(EXTRA_KCAL, workoutKcal);
                int flags = PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    flags |= PendingIntent.FLAG_IMMUTABLE;
                }
                PendingIntent pi;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    pi = PendingIntent.getForegroundService(getApplicationContext(), 49101, restart, flags);
                } else {
                    pi = PendingIntent.getService(getApplicationContext(), 49101, restart, flags);
                }
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 800L, pi);
                }
            }
            // No active workout: do not keep HR running after swipe-away
            if (workoutTitle == null || workoutTitle.trim().isEmpty()) {
                shouldStayConnected = false;
                handler.removeCallbacks(reconnectRunnable);
                closeGatt();
                isConnected = false;
                publishLiveState();
                stopForeground(true);
                stopSelf();
            }
        } catch (Exception ignored) {}
        super.onTaskRemoved(rootIntent);
    }


    private void startVolDownSession() {
        if (volMediaSession != null) return;
        try {
            volMediaSession = new MediaSession(this, "GymyRestVolSession");
            PlaybackState state = new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1.0f)
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
                    .build();
            volMediaSession.setPlaybackState(state);
            VolumeProvider vp = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                @Override
                public void onAdjustVolume(int direction) {
                    if (direction == AudioManager.ADJUST_LOWER) {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastVolDownMs <= 450L) {
                            lastVolDownMs = 0L;
                            try {
                                Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                                if (vib != null && vib.hasVibrator()) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        vib.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE));
                                    } else {
                                        vib.vibrate(70);
                                    }
                                }
                            } catch (Exception ignored) {}
                            try {
                                Intent bi = new Intent(ACTION_VOL_DOWN_DOUBLE);
                                bi.setPackage(getPackageName());
                                sendBroadcast(bi);
                            } catch (Exception ignored) {}
                            return;
                        }
                        lastVolDownMs = now;
                    }
                    // Single press passes through to normal music volume
                    try {
                        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                        if (am != null) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
                        }
                    } catch (Exception ignored) {}
                }
            };
            volMediaSession.setPlaybackToRemote(vp);
            volMediaSession.setActive(true);
        } catch (Exception ignored) {}
    }

    private void stopVolDownSession() {
        try {
            if (volMediaSession != null) {
                volMediaSession.setActive(false);
                volMediaSession.release();
                volMediaSession = null;
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        hrLog("שירות הדופק נסגר");
        self = null;
        stopVolDownSession();
        notifTickRunning = false;
        handler.removeCallbacks(notifTickRunnable);
        handler.removeCallbacks(reconnectRunnable);
        persistWorkoutSession(true);
        if (!isConnected) {
            closeGatt();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public static final String ACTION_WEEK_REMINDER = "com.gymy.app.WEEK_REMINDER";

    // every Thursday at 18:00: time to schedule next week
    public static void scheduleWeekReminder(Context ctx) {
        try {
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, 18);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            while (cal.get(Calendar.DAY_OF_WEEK) != Calendar.THURSDAY || cal.getTimeInMillis() <= System.currentTimeMillis() + 60000L) {
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            Intent it = new Intent(ctx, GymyHrService.class);
            it.setAction(ACTION_WEEK_REMINDER);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? PendingIntent.getForegroundService(ctx, 8900, it, pFlags)
                : PendingIntent.getService(ctx, 8900, it, pFlags);
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            }
        } catch (Exception ignored) {}
    }

    private void handleWeekReminder() {
        try {
            ensureSuppChannel();
            String body = "רוצה לשבץ את האימונים לשבוע הבא?";
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch != null) launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            NotificationCompat.Builder b = new NotificationCompat.Builder(this, SUPP_CHANNEL_ID)
                .setContentTitle("🗓️ ג׳ימי — השבוע הבא")
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true);
            if (launch != null) b.setContentIntent(PendingIntent.getActivity(this, 9100, launch, pFlags));
            if (cachedPenguinIcon != null) b.setSmallIcon(cachedPenguinIcon);
            else b.setSmallIcon(getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.ic_popup_reminder);
            Notification notif = b.build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (!shouldStayConnected) {
                try {
                    if (Build.VERSION.SDK_INT >= 34) {
                        try { startForeground(52900, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); }
                        catch (Exception e34) { startForeground(52900, notif); }
                    } else {
                        startForeground(52900, notif);
                    }
                } catch (Exception ignored) {}
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_DETACH);
                } catch (Exception ignored) {}
                if (nm != null) nm.notify(52900, notif);
                stopSelf();
            } else if (nm != null) {
                nm.notify(52900, notif);
            }
            scheduleWeekReminder(this);
        } catch (Exception ignored) {}
    }

    public static final String ACTION_DAY_SUMMARY = "com.gymy.app.DAY_SUMMARY";

    // every morning at 07:00: yesterday's summary (on Sunday also last week's)
    public static void scheduleDaySummary(Context ctx) {
        try {
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, 7);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (cal.getTimeInMillis() <= System.currentTimeMillis() + 60000L) cal.add(Calendar.DAY_OF_YEAR, 1);
            Intent it = new Intent(ctx, GymyHrService.class);
            it.setAction(ACTION_DAY_SUMMARY);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? PendingIntent.getForegroundService(ctx, 8901, it, pFlags)
                : PendingIntent.getService(ctx, 8901, it, pFlags);
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi);
            }
        } catch (Exception ignored) {}
    }

    private void handleDaySummary() {
        try {
            ensureSuppChannel();
            boolean sunday = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY;
            String body = sunday ? "רוצה לראות את סיכום אתמול ואת סיכום השבוע?" : "רוצה לראות את סיכום יום האתמול שלך?";
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch != null) { launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP); launch.putExtra("gymy_open", "daily"); }
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            NotificationCompat.Builder b = new NotificationCompat.Builder(this, SUPP_CHANNEL_ID)
                .setContentTitle("☀️ ג׳ימי — בוקר טוב")
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true);
            if (launch != null) b.setContentIntent(PendingIntent.getActivity(this, 9101, launch, pFlags));
            if (cachedPenguinIcon != null) b.setSmallIcon(cachedPenguinIcon);
            else b.setSmallIcon(getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.ic_popup_reminder);
            Notification notif = b.build();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (!shouldStayConnected) {
                try {
                    if (Build.VERSION.SDK_INT >= 34) {
                        try { startForeground(52901, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); }
                        catch (Exception e34) { startForeground(52901, notif); }
                    } else {
                        startForeground(52901, notif);
                    }
                } catch (Exception ignored) {}
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_DETACH);
                } catch (Exception ignored) {}
                if (nm != null) nm.notify(52901, notif);
                stopSelf();
            } else if (nm != null) {
                nm.notify(52901, notif);
            }
            scheduleDaySummary(this);
        } catch (Exception ignored) {}
    }

    private void ensureSuppChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(SUPP_CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                    SUPP_CHANNEL_ID,
                    "תזכורות ויטמינים ותוספים",
                    NotificationManager.IMPORTANCE_HIGH
                );
                ch.enableVibration(true);
                ch.setShowBadge(true);
                nm.createNotificationChannel(ch);
            }
        }
    }

    public static void scheduleOneSuppAlarm(Context ctx, int reqCode, String name, String dose, String hhmm, boolean forceTomorrow) {
        scheduleOneSuppAlarm(ctx, reqCode, name, dose, hhmm, forceTomorrow, "", "");
    }

    // from / until are yyyy-MM-dd or empty: a plan that changes on a date stops and starts by itself
    public static void scheduleOneSuppAlarm(Context ctx, int reqCode, String name, String dose, String hhmm, boolean forceTomorrow, String from, String until) {
        if (ctx == null || hhmm == null || !hhmm.contains(":")) return;
        try {
            String[] parts = hhmm.trim().split(":");
            int hour = Integer.parseInt(parts[0].trim());
            int min = Integer.parseInt(parts[1].trim());
            if (hour < 0 || hour > 23 || min < 0 || min > 59) return;
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, hour);
            cal.set(Calendar.MINUTE, min);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            if (forceTomorrow || cal.getTimeInMillis() <= System.currentTimeMillis() + 5000L) {
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            java.text.SimpleDateFormat isoDay = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
            String fromDay = from != null ? from : "";
            String untilDay = until != null ? until : "";
            for (int i = 0; i < 400 && fromDay.length() == 10 && isoDay.format(cal.getTime()).compareTo(fromDay) < 0; i++) {
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            if (untilDay.length() == 10 && isoDay.format(cal.getTime()).compareTo(untilDay) > 0) return;
            Intent it = new Intent(ctx, GymyHrService.class);
            it.setAction(ACTION_SUPP_REMINDER);
            it.putExtra("supp_from", fromDay);
            it.putExtra("supp_until", untilDay);
            it.putExtra(EXTRA_SUPP_NAME, name != null ? name : "תוסף תזונה");
            it.putExtra(EXTRA_SUPP_DOSE, dose != null ? dose : "");
            it.putExtra(EXTRA_SUPP_TIME, hhmm.trim());
            it.putExtra(EXTRA_SUPP_CODE, reqCode);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? PendingIntent.getForegroundService(ctx, reqCode, it, pFlags)
                : PendingIntent.getService(ctx, reqCode, it, pFlags);
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long triggerAt = cal.getTimeInMillis();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            }
        } catch (Exception ignored) {}
    }

    private void handleSuppReminderIntent(Intent intent) {
        try {
            ensureSuppChannel();
            String name = (intent != null && intent.getStringExtra(EXTRA_SUPP_NAME) != null)
                ? intent.getStringExtra(EXTRA_SUPP_NAME) : "ויטמין / תוסף";
            String dose = (intent != null && intent.getStringExtra(EXTRA_SUPP_DOSE) != null)
                ? intent.getStringExtra(EXTRA_SUPP_DOSE) : "";
            String hhmm = (intent != null && intent.getStringExtra(EXTRA_SUPP_TIME) != null)
                ? intent.getStringExtra(EXTRA_SUPP_TIME) : "";
            int reqCode = (intent != null) ? intent.getIntExtra(EXTRA_SUPP_CODE, 8100) : 8100;
            String body = "הגיע הזמן לקחת " + name + (!dose.trim().isEmpty() ? " (" + dose.trim() + ")" : "") + "!";

            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch != null) launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (launch != null) { launch.putExtra("gymy_supp_name", name); launch.putExtra("gymy_supp_dose", dose); launch.putExtra("gymy_supp_time", hhmm); }
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent openPi = launch != null ? PendingIntent.getActivity(this, reqCode + 200, launch, pFlags) : null;

            NotificationCompat.Builder b = new NotificationCompat.Builder(this, SUPP_CHANNEL_ID)
                .setContentTitle("💊 תזכורת תוסף תזונה — ג׳ימי")
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true);
            if (openPi != null) b.setContentIntent(openPi);
            GymyReminders.decorate(this, b, name, dose, 52000 + (Math.abs(reqCode) % 500));
            if (cachedPenguinIcon != null) {
                b.setSmallIcon(cachedPenguinIcon);
            } else {
                b.setSmallIcon(getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.ic_popup_reminder);
            }
            Notification notif = b.build();
            int notifId = 52000 + (Math.abs(reqCode) % 500);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);

            if (!shouldStayConnected) {
                // Satisfy Android O+ getForegroundService() contract briefly, then detach keeping notification visible
                try {
                    if (Build.VERSION.SDK_INT >= 34) {
                        try {
                            startForeground(notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                        } catch (Exception e34) {
                            startForeground(notifId, notif);
                        }
                    } else {
                        startForeground(notifId, notif);
                    }
                } catch (Exception ignored) {}
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_DETACH);
                    }
                } catch (Exception ignored) {}
                if (nm != null) nm.notify(notifId, notif);
                stopSelf();
            } else {
                if (nm != null) nm.notify(notifId, notif);
            }
            // Auto-reschedule for tomorrow at the exact same HH:MM
            if (!hhmm.isEmpty()) {
                String from = intent != null ? intent.getStringExtra("supp_from") : "";
                String until = intent != null ? intent.getStringExtra("supp_until") : "";
                scheduleOneSuppAlarm(this, reqCode, name, dose, hhmm, true, from, until);
            }
        } catch (Exception ignored) {}
    }

}
