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
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Passive "where did my steps happen" recorder. GPS is on only while walking. */
public class GymyDayService extends Service implements SensorEventListener, LocationListener {
    public static final String ACTION_START = "com.gymy.app.DAY_START";
    public static final String ACTION_STOP = "com.gymy.app.DAY_STOP";
    public static final String PREFS = "gymy_daymap";
    public static volatile boolean running = false;
    private static final String CHANNEL_ID = "gymy_daymap_v1";
    private static final int NOTIF_ID = 49102;
    // battery: GPS only for a real walk, not for every few steps around the house
    private static final long IDLE_MS = 90000L;
    private static final int WALK_STEPS = 80;
    private static final long WALK_WINDOW_MS = 120000L;
    private static final long NO_FIX_MS = 60000L;
    private static final long INDOOR_PAUSE_MS = 600000L;
    private static final long COARSE_EVERY_MS = 600000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SensorManager sensors;
    private LocationManager lm;
    private PowerManager.WakeLock wake;
    private Sensor motion;
    private Location lastStored;
    private long lastMoveMs = 0L;
    private boolean sensing = false;
    private boolean gpsOn = false;
    private boolean wakeSteps = false;
    private long gpsStartMs = 0L;
    private long lastFixMs = 0L;
    private long gpsBlockedUntil = 0L;
    private long lastCoarseMs = 0L;
    private final java.util.ArrayDeque<long[]> recentSteps = new java.util.ArrayDeque<>();

    private final TriggerEventListener motionListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            // only phones without a wake-up step sensor need this to start recording
            if (!wakeSteps) {
                lastMoveMs = System.currentTimeMillis();
                startGps();
            }
            armMotion();
        }
    };

    private final Runnable idleCheck = new Runnable() {
        @Override
        public void run() {
            if (!gpsOn) return;
            long now = System.currentTimeMillis();
            boolean noFix = now - Math.max(gpsStartMs, lastFixMs) > NO_FIX_MS;
            if (noFix) gpsBlockedUntil = now + INDOOR_PAUSE_MS; // indoors: stop searching and rest
            if (noFix || now - lastMoveMs > IDLE_MS) {
                stopGps();
                armMotion();
            } else {
                holdWake();
                handler.postDelayed(this, 30000L);
            }
        }
    };

    public static File dayFile(Context c, String date) {
        return new File(c.getFilesDir(), "daymap_" + date + ".csv");
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String action = (intent != null) ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            p.edit().putBoolean("enabled", false).remove("lastTotal").apply();
            shutdown();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) p.edit().putBoolean("enabled", true).apply();
        if (!p.getBoolean("enabled", false) || !showNotification()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startSensing();
        return START_STICKY;
    }

    private boolean showNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "מפת צעדים", NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, NOTIF_ID, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle("מפת צעדים פעילה")
                    .setContentText("מיקום נרשם רק כשאתה הולך")
                    .setContentIntent(pi)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, n);
            }
            running = true;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void startSensing() {
        if (sensing) return;
        try {
            sensors = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            Sensor steps = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER, true);
            wakeSteps = steps != null;
            if (steps == null) steps = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
            if (steps != null) sensors.registerListener(this, steps, SensorManager.SENSOR_DELAY_NORMAL, 30000000);
            motion = sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION);
            armMotion();
            sensing = true;
            cleanupOldDays();
        } catch (Exception ignored) {}
    }

    private void armMotion() {
        try { if (sensors != null && motion != null) sensors.requestTriggerSensor(motionListener, motion); } catch (Exception ignored) {}
    }

    private void holdWake() {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gymy:daymap");
                wake.setReferenceCounted(false);
            }
            wake.acquire(60000L);
        } catch (Exception ignored) {}
    }

    private void startGps() {
        if (gpsOn) return;
        if (System.currentTimeMillis() < gpsBlockedUntil) return;
        holdWake();
        gpsStartMs = System.currentTimeMillis();
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15000L, 0f, this, Looper.getMainLooper());
            gpsOn = true;
            handler.removeCallbacks(idleCheck);
            handler.postDelayed(idleCheck, 30000L);
        } catch (Exception ignored) {}
    }

    private void stopGps() {
        try { if (lm != null) lm.removeUpdates(this); } catch (Exception ignored) {}
        gpsOn = false;
        handler.removeCallbacks(idleCheck);
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception ignored) {}
    }

    private void shutdown() {
        stopGps();
        try { if (sensors != null) sensors.unregisterListener(this); } catch (Exception ignored) {}
        try { if (sensors != null && motion != null) sensors.cancelTriggerSensor(motionListener, motion); } catch (Exception ignored) {}
        sensing = false;
        running = false;
    }

    private void append(long wallMs, String line) {
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(wallMs));
        try (FileOutputStream out = new FileOutputStream(dayFile(this, date), true)) {
            out.write((line + "\n").getBytes("UTF-8"));
        } catch (Exception ignored) {}
    }

    private void cleanupOldDays() {
        try {
            File[] files = getFilesDir().listFiles();
            if (files == null) return;
            long limit = System.currentTimeMillis() - 15L * 86400000L;
            for (File f : files) {
                if (f.getName().startsWith("daymap_") && f.lastModified() < limit) f.delete();
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        float total = event.values[0];
        float last = p.getFloat("lastTotal", -1f);
        p.edit().putFloat("lastTotal", total).apply();
        if (last < 0f || total <= last) return;
        long now = System.currentTimeMillis();
        long ageMs = Math.max(0L, (SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1000000L);
        if (ageMs > 86400000L) ageMs = 0L;
        append(now - ageMs, String.format(Locale.US, "S,%d,%d", now - ageMs, (int) (total - last)));
        if (ageMs < 60000L) {
            int walked = 0;
            recentSteps.addLast(new long[] { now, (long) (total - last) });
            while (!recentSteps.isEmpty() && now - recentSteps.peekFirst()[0] > WALK_WINDOW_MS) recentSteps.removeFirst();
            for (long[] s : recentSteps) walked += (int) s[1];
            if (gpsOn) lastMoveMs = now;
            else if (walked >= WALK_STEPS) {
                lastMoveMs = now;
                startGps();
            }
            if (!gpsOn) coarseFix(now);
        }
    }

    /** A few steps at home: one cheap Wi-Fi position now and then, so they still get a place on the map. */
    private void coarseFix(long now) {
        if (now - lastCoarseMs < COARSE_EVERY_MS) return;
        lastCoarseMs = now;
        try {
            if (lm == null) lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, this, Looper.getMainLooper());
            }
        } catch (Exception ignored) {}
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onLocationChanged(Location loc) {
        if (loc == null || !loc.hasAccuracy() || loc.getAccuracy() > 50f) return;
        long now = System.currentTimeMillis();
        lastFixMs = now;
        if (lastStored != null) {
            float d = lastStored.distanceTo(loc);
            long dt = (loc.getElapsedRealtimeNanos() - lastStored.getElapsedRealtimeNanos()) / 1000000L;
            if (d < 15f && dt < 60000L) return;
        }
        lastStored = loc;
        append(now, String.format(Locale.US, "L,%d,%.6f,%.6f,%.0f", now, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy()));
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
