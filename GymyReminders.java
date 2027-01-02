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
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.records.SleepSessionRecord;
import androidx.health.connect.client.request.ReadRecordsRequest;
import androidx.health.connect.client.response.ReadRecordsResponse;
import androidx.health.connect.client.time.TimeRangeFilter;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.JvmClassMappingKt;

/* Supplement reminders that do not get lost when swiped away, and the morning check-in answered from the notification. */
public class GymyReminders extends BroadcastReceiver {
    static final String SWIPED = "com.gymy.app.SUPP_SWIPED", TAKEN = "com.gymy.app.SUPP_TAKEN",
            SNOOZE = "com.gymy.app.SUPP_SNOOZE", MEAL = "com.gymy.app.MEAL", MORNING = "com.gymy.app.MORNING", AGAIN = "com.gymy.app.MORNING_AGAIN", ANSWER = "com.gymy.app.MORNING_ANSWER";
    static final String PREFS = "gymy_reminders";
    private static final String CH = "gymy_remind_v1";
    private static View shown;
    private static String shownName;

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

    /* anything that closes today's reminder: taken (here or in the app) or "not today" */
    static boolean done(Context c, String name) {
        String k = today() + "|" + name;
        return taken(c, name) || prefs(c).getStringSet("skipped", new HashSet<String>()).contains(k)
                || prefs(c).getStringSet("app_done", new HashSet<String>()).contains(k);
    }

    private static void markSkipped(Context c, String name) {
        Set<String> s = new HashSet<>();
        for (String x : prefs(c).getStringSet("skipped", new HashSet<String>())) if (x.startsWith(today())) s.add(x);
        s.add(today() + "|" + name);
        prefs(c).edit().putStringSet("skipped", s).apply();
    }

    /* what the app says is closed for today; replaced on every sync, so unmarking in the app brings the reminder back */
    static void setAppDone(Context c, Set<String> names) {
        Set<String> s = new HashSet<>();
        for (String x : names) s.add(today() + "|" + x);
        prefs(c).edit().putStringSet("app_done", s).apply();
        if (shownName != null && names.contains(shownName)) close(c);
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
        if (quiet(c)) return;
        NotificationCompat.Builder b = builder(c, "💊 עוד לא לקחת: " + name, dose.isEmpty() ? "זה עניין של שנייה אחת" : dose);
        decorate(c, b, name, dose, id);
        Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (open != null) {
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            open.putExtra("gymy_supp_name", name); open.putExtra("gymy_supp_dose", dose);
            b.setContentIntent(PendingIntent.getActivity(c, 990000 + id, open, flags()));
        }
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
        shownName = null;
    }

    /* the same choices as the reminder window inside the app, on top of whatever is on screen */
    private static boolean window(final Context c, final String name, final String dose, final int id) {
        if (quiet(c) || done(c, name)) return true;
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
            /* two taps: the first one says what the second will do */
            box.addView(button(c, "🚫 לא לוקח היום", 0xFF10323A, 0xFFFB7185, v -> {
                TextView t = (TextView) v;
                if (!t.getText().toString().startsWith("לאשר")) { t.setText("לאשר? לא תהיה עוד תזכורת היום"); return; }
                markSkipped(c, name); channel(c).cancel(id); close(c);
            }));
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    c.getResources().getDisplayMetrics().widthPixels - dp(c, 40), WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_DIM_BEHIND, PixelFormat.TRANSLUCENT);
            p.dimAmount = 0.6f;
            p.gravity = Gravity.CENTER;
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(box, p);
            shown = box;
            shownName = name;
            return true;
        } catch (Exception e) { return false; }
    }

    /* ---------- morning check-in: half an hour after the watch says the night ended ---------- */
    static final long MIN = 60000L, STEP = 15 * MIN;

    /* when to look next: every quarter hour from two hours before the usual wake-up until an hour and a half after it */
    static long nextCheck(long now, long dayStart, int targetMin, boolean done) {
        long start = dayStart + (targetMin - 150) * MIN, end = dayStart + (targetMin + 60) * MIN;
        if (!done) {
            if (now < start) return start;
            long next = start + ((now - start) / STEP + 1) * STEP;
            if (next <= end) return next;
        }
        return start + 24 * 60 * MIN;
    }

    private static final int WAIT = 0, SEND = 1, SEND_LATER = 2;

    /* wake = end of last night as the watch recorded it, 0 when there is none (or no permission to read it) */
    static int decide(long now, long dayStart, int targetMin, long wake, boolean canRead) {
        if (wake > 0) return now >= wake + 30 * MIN ? SEND : SEND_LATER;
        long last = dayStart + (targetMin + (canRead ? 60 : 0)) * MIN;
        return now >= last - MIN ? SEND : WAIT;
    }

    private static long dayStart() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    static boolean canReadInBackground(Context c) {
        return Build.VERSION.SDK_INT >= 34 && c.checkSelfPermission("android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND") == PackageManager.PERMISSION_GRANTED;
    }

    private static void alarm(Context c, int code, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = act(c, MORNING, code, null);
        try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); }
        catch (Exception e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi); }
    }

    private static void scheduleNext(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getInt("m_hour", -1) < 0) return;
        String t = today();
        boolean done = t.equals(p.getString("c_date", "")) || t.equals(p.getString("m_sent", ""));
        alarm(c, 880001, nextCheck(System.currentTimeMillis(), dayStart(), p.getInt("m_hour", 7) * 60 + p.getInt("m_min", 30), done));
    }

    static void scheduleMorning(Context c, int hour, int minute, String name) {
        prefs(c).edit().putInt("m_hour", hour).putInt("m_min", minute).putString("m_name", name).apply();
        scheduleNext(c);
    }

    interface Wake { void found(long end); }

    /* the latest sleep of three hours or more that ended this morning */
    private static void lastWake(Context c, final Wake then) {
        try {
            Instant now = Instant.now();
            ReadRecordsRequest<SleepSessionRecord> req = new ReadRecordsRequest<>(
                    JvmClassMappingKt.getKotlinClass(SleepSessionRecord.class),
                    TimeRangeFilter.between(now.minusSeconds(86400L), now),
                    Collections.emptySet(), false, 100, null);
            final long from = dayStart() + 3 * 60 * MIN;
            Continuation<ReadRecordsResponse<SleepSessionRecord>> done = new Continuation<ReadRecordsResponse<SleepSessionRecord>>() {
                @Override
                public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                @SuppressWarnings("unchecked")
                public void resumeWith(Object result) {
                    long best = 0;
                    try {
                        if (result instanceof ReadRecordsResponse) {
                            for (SleepSessionRecord r : ((ReadRecordsResponse<SleepSessionRecord>) result).getRecords()) {
                                long s = r.getStartTime().toEpochMilli(), e = r.getEndTime().toEpochMilli();
                                if (e >= from && e - s >= 180 * MIN && e > best) best = e;
                            }
                        }
                    } catch (Exception ignored) {}
                    then.found(best);
                }
            };
            Object direct = HealthConnectClient.getOrCreate(c).readRecords(req, done);
            if (direct instanceof ReadRecordsResponse) done.resumeWith(direct);
        } catch (Throwable e) { then.found(0); }
    }

    private void check(final Context c) {
        final SharedPreferences p = prefs(c);
        final String t = today();
        if (p.getInt("m_hour", -1) < 0) return;
        if (t.equals(p.getString("c_date", "")) || t.equals(p.getString("m_sent", ""))) { scheduleNext(c); return; }
        final int target = p.getInt("m_hour", 7) * 60 + p.getInt("m_min", 30);
        final boolean canRead = canReadInBackground(c);
        final PendingResult pending = goAsync();
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] over = {false};
        final Wake then = wake -> h.post(() -> {
            if (over[0]) return;
            over[0] = true;
            int what = decide(System.currentTimeMillis(), dayStart(), target, wake, canRead);
            if (what == SEND) { p.edit().putString("m_sent", t).putInt("m_again", 0).apply(); morning(c); }
            else if (what == SEND_LATER) alarm(c, 880004, wake + 30 * MIN);
            scheduleNext(c);
            pending.finish();
        });
        h.postDelayed(() -> then.found(0), 8000);
        if (canRead) lastWake(c, then); else then.found(0);
    }

    private static void morning(Context c) {
        if (quiet(c)) return;
        SharedPreferences p = prefs(c);
        String name = p.getString("m_name", "");
        NotificationCompat.Builder b = builder(c, "בוקר טוב" + (name.isEmpty() ? "" : ", " + name) + "! ☕", "איך קמת היום?");
        String[][] a = {{"fresh", "רענן ⚡"}, {"ok", "רגיל 🙂"}, {"tired", "עייף 😴"}};
        for (int i = 0; i < a.length; i++) b.addAction(0, a[i][1], act(c, ANSWER, 880010 + i, new Intent().putExtra("v", a[i][0])));
        /* tapping the notification itself opens the question inside the app */
        Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (open != null) {
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            open.putExtra("gymy_open", "checkin");
            b.setContentIntent(PendingIntent.getActivity(c, 880030, open, flags()));
        }
        channel(c).notify(880002, b.build());
        /* missed it: ask again in an hour, twice at most */
        if (p.getInt("m_again", 0) < 2) {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            long at = System.currentTimeMillis() + 60 * MIN;
            PendingIntent again = act(c, AGAIN, 880040, null);
            try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, again); }
            catch (Exception e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, again); }
        }
    }

    /* ---------- meal reminders of the personal menu, separate from supplements: their own channel and alarms ---------- */
    private static final String MEAL_CH = "gymy_meals_v1";

    /* Shabbat and holidays of someone who observes them: no reminder of any kind inside these hours */
    static void setQuiet(Context c, String json) { prefs(c).edit().putString("quiet", json == null ? "[]" : json).apply(); }
    private static boolean quiet(Context c) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray(prefs(c).getString("quiet", "[]"));
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONArray w = arr.getJSONArray(i);
                if (now >= w.getLong(0) && now <= w.getLong(1)) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    static void syncMeals(Context c, String json) throws org.json.JSONException {
        prefs(c).edit().putString("meals", json == null ? "[]" : json).apply();
        org.json.JSONArray arr = new org.json.JSONArray(json == null ? "[]" : json);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int i = 0; i < 400; i++) am.cancel(act(c, MEAL, 870000 + i, null));
        long now = System.currentTimeMillis();
        for (int i = 0; i < Math.min(arr.length(), 360); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null || o.optLong("at") <= now) continue;
            PendingIntent pi = act(c, MEAL, 870000 + i, new Intent().putExtra("title", o.optString("title")).putExtra("text", o.optString("text")));
            try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, o.optLong("at"), pi); }
            catch (Exception e) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, o.optLong("at"), pi); }
        }
    }

    private static void meal(Context c, String title, String text) {
        if (quiet(c)) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(MEAL_CH, "תזכורות ארוחה", NotificationManager.IMPORTANCE_HIGH));
        NotificationCompat.Builder b = builder(c, title == null ? "🍽️ זמן לאכול" : title, text == null ? "" : text);
        b.setChannelId(MEAL_CH);
        nm.notify(870500, b.build());
    }

    @Override
    public void onReceive(Context c, Intent it) {
        String a = it == null ? null : it.getAction();
        if (a == null) return;
        /* a restart or an update clears alarms: set the meal reminders again */
        if (a.equals(Intent.ACTION_BOOT_COMPLETED) || a.equals(Intent.ACTION_MY_PACKAGE_REPLACED)) {
            try { syncMeals(c, prefs(c).getString("meals", "[]")); } catch (Exception ignored) {}
            /* right after an update: if today's morning question is still open, before 14:00, send it again */
            SharedPreferences p = prefs(c);
            if (a.equals(Intent.ACTION_MY_PACKAGE_REPLACED) && p.getInt("m_hour", -1) >= 0
                    && !today().equals(p.getString("c_date", "")) && System.currentTimeMillis() - dayStart() < 14 * 60 * MIN) {
                p.edit().putString("m_sent", today()).putInt("m_again", 0).apply();
                morning(c);
            }
            return;
        }
        if (a.equals(MEAL)) { meal(c, it.getStringExtra("title"), it.getStringExtra("text")); return; }
        String name = it.getStringExtra("name"), dose = it.getStringExtra("dose");
        int id = it.getIntExtra("id", 52000);
        if (name == null) name = "תוסף";
        if (dose == null) dose = "";
        if (a.equals(TAKEN)) { markTaken(c, name); channel(c).cancel(id); close(c); }
        else if (a.equals(SWIPED)) {
            if (done(c, name)) return;
            if (!window(c, name, dose, id)) { suppNotify(c, name, dose, id); snooze(c, name, dose, id, 5); }
        } else if (a.equals(SNOOZE)) { if (!done(c, name)) suppNotify(c, name, dose, id); }
        else if (a.equals(MORNING)) check(c);
        else if (a.equals(AGAIN)) {
            SharedPreferences p = prefs(c);
            if (!today().equals(p.getString("c_date", "")) && today().equals(p.getString("m_sent", ""))) {
                p.edit().putInt("m_again", p.getInt("m_again", 0) + 1).apply();
                channel(c).cancel(880002);
                morning(c);
            }
        }
        else if (a.equals(ANSWER)) {
            String v = it.getStringExtra("v");
            prefs(c).edit().putString("c_date", today()).putString("c_value", v).apply();
            channel(c).cancel(880002);
        }
    }
}
