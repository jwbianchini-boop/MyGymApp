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
import java.io.File;
import java.io.FileOutputStream;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import java.util.UUID;

public class GymyHrService extends Service {
    public static final String CHANNEL_ID = "gymy_hr_fg_v1";
    public static final int NOTIF_ID = 49100;
    public static final String ACTION_START = "com.gymy.app.HR_START";
    public static final String ACTION_UPDATE = "com.gymy.app.HR_UPDATE";
    public static final String ACTION_STOP = "com.gymy.app.HR_STOP";
    public static final String ACTION_LIVE_UPDATE = "com.gymy.app.HR_LIVE_UPDATE";
    public static final String ACTION_PING = "com.gymy.app.HR_PING";
    public static final String EXTRA_CONN = "connected";
    public static final String EXTRA_TS = "ts";
    public static final String EXTRA_BPM = "bpm";
    public static final String EXTRA_NAME = "deviceName";
    public static final String EXTRA_ADDR = "deviceAddress";
    public static final String EXTRA_WORKOUT_TITLE = "workoutTitle";
    public static final String EXTRA_START_MS = "startEpochMs";
    public static final String EXTRA_KCAL = "kcal";

    private static final String PREFS = "gymy_hr_fg_prefs";
    private static final String KEY_ADDR = "last_addr";
    private static final String KEY_NAME = "last_name";

    private static final UUID HR_SVC_UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HR_CHR_UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD_UUID   = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static volatile boolean isConnected = false;
    public static volatile int latestBpm = 0;
    public static volatile String latestDeviceName = "";
    public static volatile String latestDeviceAddress = "";
    public static volatile long lastUpdateMs = 0L;

    private BluetoothGatt gatt = null;
    private long lastNotifMs = 0L;
    private boolean shouldStayConnected = false;
    private volatile String workoutTitle = "";
    private volatile long workoutStartMs = 0L;
    private volatile int workoutKcal = 0;
    private int reconnectAttempts = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());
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

    private Notification buildNotif(int bpm, String devName, boolean conn) {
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

        String wLabel = (workoutTitle != null && !workoutTitle.trim().isEmpty()) ? workoutTitle.trim() : "אימון חי";
        String title;
        if (bpm > 0) {
            title = "🔥 " + wLabel + " • ❤️ " + bpm + " BPM";
        } else if (conn) {
            title = "🔥 " + wLabel + " • דופק חי מחובר";
        } else if (latestDeviceAddress != null && !latestDeviceAddress.isEmpty()) {
            title = "🔥 " + wLabel + " • מתחבר לשעון...";
        } else {
            title = "🔥 " + wLabel;
        }
        StringBuilder sub = new StringBuilder();
        if (workoutKcal > 0) sub.append("~").append(workoutKcal).append(" קלוריות");
        if (devName != null && !devName.trim().isEmpty()) {
            if (sub.length() > 0) sub.append(" • ");
            sub.append(devName.trim());
        }
        if (sub.length() == 0) sub.append("ג'ימי פועל ברקע");

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(sub.toString())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(pi);

        boolean isPausedTitle = (workoutTitle != null && workoutTitle.contains("מושהה"));
        if (workoutStartMs > 0L && !isPausedTitle) {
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
                isConnected = true;
                reconnectAttempts = 0;
                handler.removeCallbacks(reconnectRunnable);
                refreshNotif(true);
                try { g.discoverServices(); } catch (Exception ignored) {}
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                isConnected = false;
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
                if (svc == null) return;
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
            if (bpm > 25 && bpm < 250) {
                isConnected = true;
                reconnectAttempts = 0;
                latestBpm = bpm;
                lastUpdateMs = System.currentTimeMillis();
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
        if (gatt != null && clean.equalsIgnoreCase(latestDeviceAddress) && isConnected) {
            return;
        }
        closeGatt();
        latestDeviceAddress = clean;
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                scheduleReconnect();
                return;
            }
            BluetoothDevice dev = adapter.getRemoteDevice(clean);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                gatt = dev.connectGatt(this, autoConnect, gattCb, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = dev.connectGatt(this, autoConnect, gattCb);
            }
        } catch (Exception ignored) {
            scheduleReconnect();
        }
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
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

        if (ACTION_STOP.equals(action)) {
            shouldStayConnected = false;
            handler.removeCallbacks(reconnectRunnable);
            closeGatt();
            isConnected = false;
            latestBpm = 0;
            lastUpdateMs = 0L;
            latestDeviceAddress = "";
            workoutTitle = "";
            workoutStartMs = 0L;
            workoutKcal = 0;
            prefs.edit().remove(KEY_ADDR).remove(KEY_NAME).apply();
            publishLiveState();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_PING.equals(action)) {
            publishLiveState();
            return START_STICKY;
        }

        ensureChannel();
        shouldStayConnected = true;
        if (intent != null) {
            int b = intent.getIntExtra(EXTRA_BPM, 0);
            String wt = intent.getStringExtra(EXTRA_WORKOUT_TITLE);
            if (wt != null && !wt.trim().isEmpty()) workoutTitle = wt.trim();
            long sms = intent.getLongExtra(EXTRA_START_MS, 0L);
            if (sms > 0L) workoutStartMs = sms;
            int wk = intent.getIntExtra(EXTRA_KCAL, -1);
            if (wk >= 0) workoutKcal = wk;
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
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedAddr = prefs.getString(KEY_ADDR, "");
            if (shouldStayConnected && savedAddr != null && !savedAddr.isEmpty()) {
                Intent restart = new Intent(getApplicationContext(), GymyHrService.class);
                restart.setAction(ACTION_START);
                restart.putExtra(EXTRA_ADDR, savedAddr);
                restart.putExtra(EXTRA_NAME, prefs.getString(KEY_NAME, ""));
                restart.putExtra(EXTRA_BPM, latestBpm);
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
        } catch (Exception ignored) {}
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(reconnectRunnable);
        if (!isConnected) {
            closeGatt();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
