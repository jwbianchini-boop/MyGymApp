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
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/** GPS route recorder for outdoor walks. Separate from GymyHrService on purpose. */
public class GymyWalkService extends Service implements LocationListener {
    public static final String ACTION_START = "com.gymy.app.WALK_START";
    public static final String ACTION_PAUSE = "com.gymy.app.WALK_PAUSE";
    public static final String ACTION_RESUME = "com.gymy.app.WALK_RESUME";
    public static final String ACTION_STOP = "com.gymy.app.WALK_STOP";
    public static final String TRACK_FILE = "walk_track.csv";
    public static final String PREFS = "gymy_walk_prefs";
    private static final String CHANNEL_ID = "gymy_walk_v1";
    private static final int NOTIF_ID = 49101;

    private LocationManager lm;
    private PowerManager.WakeLock wake;
    private Location lastStored;
    private int segment = 0;
    private float meters = 0f;
    private long lastNotifMs = 0L;
    private boolean listening = false;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : null;
        SharedPreferences p = prefs();
        segment = p.getInt("segment", 0);
        if (lastStored == null) meters = p.getFloat("meters", 0f);

        if (ACTION_STOP.equals(action)) {
            p.edit().putBoolean("recording", false).putBoolean("paused", false).apply();
            stopUpdates();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action)) {
            p.edit().putBoolean("paused", true).apply();
            stopUpdates();
            showNotification(true);
            return START_STICKY;
        }
        if (ACTION_START.equals(action)) {
            if (intent.getBooleanExtra("reset", false)) {
                new File(getFilesDir(), TRACK_FILE).delete();
                segment = 0;
                meters = 0f;
                lastStored = null;
            }
            p.edit().putBoolean("recording", true).putBoolean("paused", false)
                    .putInt("segment", segment).putFloat("meters", meters).apply();
        } else if (ACTION_RESUME.equals(action)) {
            segment += 1;
            lastStored = null;
            p.edit().putBoolean("recording", true).putBoolean("paused", false).putInt("segment", segment).apply();
        } else if (!p.getBoolean("recording", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        boolean paused = p.getBoolean("paused", false);
        if (!showNotification(paused)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!paused) startUpdates();
        return START_STICKY;
    }

    private boolean showNotification(boolean paused) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "הליכה עם מפה", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 49101, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String km = String.format(Locale.US, "%.2f", meters / 1000f);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setContentTitle(paused ? "הליכה מושהית" : "מקליט מסלול הליכה")
                    .setContentText(km + " ק\"מ")
                    .setContentIntent(pi)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIF_ID, n);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void startUpdates() {
        if (listening) return;
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, this, Looper.getMainLooper());
            listening = true;
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gymy:walk");
            wake.acquire(6L * 60L * 60L * 1000L);
        } catch (SecurityException e) {
            listening = false;
        } catch (Exception ignored) {}
    }

    private void stopUpdates() {
        try { if (lm != null) lm.removeUpdates(this); } catch (Exception ignored) {}
        listening = false;
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception ignored) {}
        wake = null;
    }

    @Override
    public void onLocationChanged(Location loc) {
        if (loc == null || !loc.hasAccuracy() || loc.getAccuracy() > 35f) return;
        long now = System.currentTimeMillis();
        float d = 0f;
        if (lastStored != null) {
            d = lastStored.distanceTo(loc);
            long dt = (loc.getElapsedRealtimeNanos() - lastStored.getElapsedRealtimeNanos()) / 1000000L;
            if (d < 3f && dt < 10000L) return;
            if (dt > 0 && d / (dt / 1000f) > 12f && dt < 30000L) return;
            if (d >= 4f && d >= loc.getAccuracy() * 0.6f && d / (Math.max(1L, dt) / 1000f) <= 12f) meters += d;
            else if (d < Math.max(4f, loc.getAccuracy() * 0.6f) && dt < 10000L) return;
        }
        String line = String.format(Locale.US, "%d,%.6f,%.6f,%.1f,%.1f,%.2f,%d\n",
                now, loc.getLatitude(), loc.getLongitude(), loc.getAccuracy(),
                loc.hasAltitude() ? loc.getAltitude() : -9999.0,
                loc.hasSpeed() ? loc.getSpeed() : -1f, segment);
        try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), TRACK_FILE), true)) {
            out.write(line.getBytes("UTF-8"));
        } catch (Exception ignored) {}
        lastStored = loc;
        prefs().edit().putFloat("meters", meters).apply();
        if (now - lastNotifMs > 15000L) {
            lastNotifMs = now;
            showNotification(false);
        }
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}

    @Override
    public void onDestroy() {
        stopUpdates();
        super.onDestroy();
    }
}
