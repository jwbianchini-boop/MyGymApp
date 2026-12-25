package com.gymy.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.core.app.NotificationCompat;

public class GymyHrService extends Service {
    public static final String CHANNEL_ID = "gymy_hr_fg_v1";
    public static final int NOTIF_ID = 49100;
    public static final String ACTION_START = "com.gymy.app.HR_START";
    public static final String ACTION_UPDATE = "com.gymy.app.HR_UPDATE";
    public static final String ACTION_STOP = "com.gymy.app.HR_STOP";
    public static final String EXTRA_BPM = "bpm";
    public static final String EXTRA_NAME = "deviceName";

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

    private Notification buildNotif(int bpm, String devName) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch == null) {
            launch = new Intent(this, MainActivity.class);
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch, flags);

        String title = (bpm > 0) ? ("ג'ימי • " + bpm + " BPM") : "ג'ימי • דופק חי פעיל";
        String sub = (devName != null && !devName.trim().isEmpty())
            ? ("מחובר ל-" + devName.trim())
            : "מחובר לשעון דופק ברקע";

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(sub)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureChannel();
        int bpm = intent != null ? intent.getIntExtra(EXTRA_BPM, 0) : 0;
        String devName = intent != null ? intent.getStringExtra(EXTRA_NAME) : "";
        Notification n = buildNotif(bpm, devName);

        if (ACTION_UPDATE.equals(action)) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ID, n);
            return START_STICKY;
        }

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIF_ID, n);
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep service alive even when app is swiped away from recents
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
