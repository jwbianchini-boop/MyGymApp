package com.gymy.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/* Supplement reminders that do not get lost when swiped away, and the morning check-in answered from the notification. */
public class GymyReminders extends BroadcastReceiver {
    static final String SWIPED = "com.gymy.app.SUPP_SWIPED", TAKEN = "com.gymy.app.SUPP_TAKEN",
            SNOOZE = "com.gymy.app.SUPP_SNOOZE", MORNING = "com.gymy.app.MORNING", ANSWER = "com.gymy.app.MORNING_ANSWER";
    static final String PREFS = "gymy_reminders";
    private static final String CH = "gymy_remind_v1";
    private static View shown;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    private static int flags() { return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0); }

    private static PendingIntent act(Context c, String action, int code, Intent data) {
        Intent it = new Intent(c, GymyReminders.class);
        if (data != null) it.putExtras(data);
        it.setAction(action);
        return PendingIntent.getBroadcast(c, code, it, flags());
    }

    static Intent supp(String name, String dose, int id) {
        return new Intent().putExtra("name", name).putExtra("dose", dose).putExtra("id", id);
    }

    /* added to the supplement notification: a "taken" button, and what happens when it is swiped */
    static void decorate(Context c, NotificationCompat.Builder b, String name, String dose, int id) {
        Intent d = supp(name, dose, id);
        b.addAction(0, "✓ לקחתי", act(c, TAKEN, id * 4 + 1, d));
        b.setDeleteIntent(act(c, SWIPED, id * 4 + 2, d));
    }

    static boolean taken(Context c, String name) {
        return prefs(c).getStringSet("taken", new HashSet<String>()).contains(today() + "|" + name);
    }

    private static void markTaken(Context c, String name) {
        Set<String> s = new HashSet<>();
        for (String x : prefs(c).getStringSet("taken", new HashSet<String>())) if (x.startsWith(today())) s.add(x);
        s.add(today() + "|" + name);
        prefs(c).edit().putStringSet("taken", s).apply();
    }

    private static NotificationManager channel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(CH, "תזכורות חשובות", NotificationManager.IMPORTANCE_HIGH));
        return nm;
    }

    private static NotificationCompat.Builder builder(Context c, String title, String text) {
        Intent launch = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CH)
                .setSmallIcon(c.getApplicationInfo().icon)
                .setContentTitle(title).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true);
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            b.setContentIntent(PendingIntent.getActivity(c, 777, launch, flags()));
        }
        return b;
    }

    private static void suppNotify(Context c, String name, String dose, int id) {
        NotificationCompat.Builder b = builder(c, "💊 עוד לא לקחת: " + name, dose.isEmpty() ? "זה עניין של שנייה אחת" : dose);
        decorate(c, b, name, dose, id);
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) {
            Intent s = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + c.getPackageName()));
            s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            b.addAction(0, "אפשר חלון קופץ", PendingIntent.getActivity(c, id * 4 + 3, s, flags()));
        }
        channel(c).notify(id, b.build());
    }

    private static void snooze(Context c, String name, String dose, int id, int minutes) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = act(c, SNOOZE, id * 4, supp(name, dose, id));
        long at = System.currentTimeMillis() + minutes * 60000L;
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); }
        catch (Exception e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); }
    }

    private static TextView button(Context c, String text, int fill, int color, View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(text); t.setTextSize(17); t.setTextColor(color); t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(c, 13), 0, dp(c, 13));
        GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(dp(c, 14)); t.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, 9); t.setLayoutParams(p); t.setOnClickListener(l);
        return t;
    }

    private static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    private static void close(Context c) {
        if (shown == null) return;
        try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).removeView(shown); } catch (Exception ignored) {}
        shown = null;
    }

    /* the same choices as the reminder window inside the app, on top of whatever is on screen */
    private static boolean window(final Context c, final String name, final String dose, final int id) {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) return false;
        try {
            close(c);
            LinearLayout box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            box.setPadding(dp(c, 18), dp(c, 18), dp(c, 18), dp(c, 18));
            GradientDrawable g = new GradientDrawable(); g.setColor(0xFF0F1D2E); g.setCornerRadius(dp(c, 22)); g.setStroke(dp(c, 2), 0xFF2DD4BF); box.setBackground(g);
            TextView h = new TextView(c);
            h.setText("💊 " + name + (dose.isEmpty() ? "" : " · " + dose)); h.setTextSize(19); h.setTextColor(0xFFF1F5F9); h.setGravity(Gravity.CENTER);
            box.addView(h);
            box.addView(button(c, "✅ לקחתי!", 0xFF2DD4BF, 0xFF04201D, v -> { markTaken(c, name); channel(c).cancel(id); close(c); }));
            box.addView(button(c, "😴 תזכיר לי עוד 10 דקות", 0xFF10323A, 0xFF2DD4BF, v -> { channel(c).cancel(id); snooze(c, name, dose, id, 10); close(c); }));
            box.addView(button(c, "⏰ בעוד שעה", 0xFF10323A, 0xFF2DD4BF, v -> { channel(c).cancel(id); snooze(c, name, dose, id, 60); close(c); }));
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    c.getResources().getDisplayMetrics().widthPixels - dp(c, 40), WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_DIM_BEHIND, PixelFormat.TRANSLUCENT);
            p.dimAmount = 0.6f;
            p.gravity = Gravity.CENTER;
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(box, p);
            shown = box;
            return true;
        } catch (Exception e) { return false; }
    }

    /* ---------- morning check-in ---------- */
    static void scheduleMorning(Context c, int hour, int minute, String name) {
        prefs(c).edit().putInt("m_hour", hour).putInt("m_min", minute).putString("m_name", name).apply();
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour); cal.set(Calendar.MINUTE, minute); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 30000L) cal.add(Calendar.DAY_OF_YEAR, 1);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = act(c, MORNING, 880001, null);
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi); }
        catch (Exception e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi); }
    }

    private static void morning(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getInt("m_hour", -1) >= 0) scheduleMorning(c, p.getInt("m_hour", 7), p.getInt("m_min", 30), p.getString("m_name", ""));
        if (today().equals(p.getString("c_date", ""))) return;
        String name = p.getString("m_name", "");
        NotificationCompat.Builder b = builder(c, "בוקר טוב" + (name.isEmpty() ? "" : ", " + name) + "! ☕", "איך קמת היום?");
        String[][] a = {{"fresh", "רענן ⚡"}, {"ok", "רגיל 🙂"}, {"tired", "עייף 😴"}};
        for (int i = 0; i < a.length; i++) b.addAction(0, a[i][1], act(c, ANSWER, 880010 + i, new Intent().putExtra("v", a[i][0])));
        channel(c).notify(880002, b.build());
    }

    @Override
    public void onReceive(Context c, Intent it) {
        String a = it == null ? null : it.getAction();
        if (a == null) return;
        String name = it.getStringExtra("name"), dose = it.getStringExtra("dose");
        int id = it.getIntExtra("id", 52000);
        if (name == null) name = "תוסף";
        if (dose == null) dose = "";
        if (a.equals(TAKEN)) { markTaken(c, name); channel(c).cancel(id); close(c); }
        else if (a.equals(SWIPED)) {
            if (taken(c, name)) return;
            if (!window(c, name, dose, id)) { suppNotify(c, name, dose, id); snooze(c, name, dose, id, 5); }
        } else if (a.equals(SNOOZE)) { if (!taken(c, name)) suppNotify(c, name, dose, id); }
        else if (a.equals(MORNING)) morning(c);
        else if (a.equals(ANSWER)) {
            String v = it.getStringExtra("v");
            prefs(c).edit().putString("c_date", today()).putString("c_value", v).apply();
            channel(c).cancel(880002);
            if ("tired".equals(v)) {
                NotificationCompat.Builder b = builder(c, "קמת עייף: שווה להקל היום", "להוריד עומס או להזיז את האימון?");
                Intent launch = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    launch.putExtra("gymy_open", "plan");
                    b.addAction(0, "עדכן בלו״ז", PendingIntent.getActivity(c, 880020, launch, flags()));
                }
                channel(c).notify(880003, b.build());
            }
        }
    }
}
