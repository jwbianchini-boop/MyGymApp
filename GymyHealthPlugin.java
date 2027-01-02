package com.gymy.app;

import android.content.Intent;
import android.app.AlarmManager;
import android.app.PendingIntent;
import org.json.JSONArray;
import android.provider.Settings;
import android.os.PowerManager;
import android.os.Build;
import android.net.Uri;
import android.content.SharedPreferences;
import android.content.IntentFilter;
import android.content.Context;
import android.content.BroadcastReceiver;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.aggregate.AggregationResult;
import androidx.health.connect.client.records.ExerciseSessionRecord;
import androidx.health.connect.client.records.HeartRateRecord;
import androidx.health.connect.client.records.RestingHeartRateRecord;
import androidx.health.connect.client.records.SleepSessionRecord;
import androidx.health.connect.client.records.StepsRecord;
import androidx.health.connect.client.records.metadata.DataOrigin;
import androidx.health.connect.client.request.AggregateRequest;
import androidx.health.connect.client.request.ReadRecordsRequest;
import androidx.health.connect.client.response.ReadRecordsResponse;
import androidx.health.connect.client.time.TimeRangeFilter;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.FileInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.JvmClassMappingKt;

@CapacitorPlugin(name = "GymyHealth")
public class GymyHealthPlugin extends Plugin {
    private volatile boolean ipcConn = false;
    private volatile int ipcBpm = 0;
    private volatile String ipcName = "";
    private volatile String ipcAddr = "";
    private volatile long ipcTs = 0L;
    private BroadcastReceiver hrReceiver = null;

    private static GymyHealthPlugin live;

    static void sendPlayerAction(final String json) {
        try {
            if (live == null || live.getBridge() == null || live.getBridge().getWebView() == null) return;
            live.getBridge().getWebView().post(() -> live.getBridge().getWebView().evaluateJavascript(
                    "window.gyPlayerAction && window.gyPlayerAction(" + json + ")", null));
        } catch (Exception ignored) {}
    }

    @PluginMethod
    public void workoutPlayer(PluginCall call) {
        GymyHrService.updatePlayer(getContext(), call.getString("state", ""));
        call.resolve();
    }

    @PluginMethod
    public void media(PluginCall call) {
        call.resolve(GymyMedia.info(getContext(), call.getString("known", "")));
    }

    @PluginMethod
    public void otaOk(PluginCall call) {
        GymyUpdate.ok(getContext());
        call.resolve();
    }

    @PluginMethod
    public void mediaCmd(PluginCall call) {
        GymyMedia.command(getContext(), call.getString("cmd", "toggle"));
        call.resolve();
    }

    @PluginMethod
    public void mediaOpen(PluginCall call) {
        GymyMedia.open(getContext(), Boolean.TRUE.equals(call.getBoolean("settings", false)));
        call.resolve();
    }

    @PluginMethod
    public void cardioLive(PluginCall call) {
        GymyHrService.updateCardio(getContext(), call.getString("state", ""));
        call.resolve();
    }

    @PluginMethod
    public void overlayStatus(PluginCall call) {
        call.resolve(new JSObject().put("granted", GymyOverlay.canDraw(getContext())));
    }

    @PluginMethod
    public void overlayRequest(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= 23 && getActivity() != null) {
                getActivity().startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getContext().getPackageName())));
            }
        } catch (Exception ignored) {}
        call.resolve();
    }

    @Override
    protected void handleOnPause() {
        GymyOverlay.appVisible = false;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(GymyHrService::refreshFloating, 250);
        super.handleOnPause();
    }

    @Override
    protected void handleOnResume() {
        GymyOverlay.appVisible = true;
        GymyOverlay.hide(getContext().getApplicationContext());
        super.handleOnResume();
    }

    @Override
    public void load() {
        super.load();
        live = this;
        try {
            hrReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent it) {
                    if (it != null && GymyHrService.ACTION_VOL_DOWN_DOUBLE.equals(it.getAction())) {
                        try {
                            if (getBridge() != null && getBridge().getWebView() != null) {
                                getBridge().getWebView().post(() ->
                                    getBridge().getWebView().evaluateJavascript(
                                        "if (typeof window._gymyTriggerLastRestTimer === 'function') window._gymyTriggerLastRestTimer();",
                                        null
                                    )
                                );
                            }
                        } catch (Exception ignored) {}
                        return;
                    }
                    if (it == null) return;
                    ipcConn = it.getBooleanExtra(GymyHrService.EXTRA_CONN, false);
                    ipcBpm = it.getIntExtra(GymyHrService.EXTRA_BPM, 0);
                    String n = it.getStringExtra(GymyHrService.EXTRA_NAME);
                    String a = it.getStringExtra(GymyHrService.EXTRA_ADDR);
                    if (n != null) ipcName = n;
                    if (a != null) ipcAddr = a;
                    ipcTs = it.getLongExtra(GymyHrService.EXTRA_TS, System.currentTimeMillis());
                }
            };
            IntentFilter flt = new IntentFilter(GymyHrService.ACTION_LIVE_UPDATE);
            flt.addAction(GymyHrService.ACTION_VOL_DOWN_DOUBLE);
            if (Build.VERSION.SDK_INT >= 33) {
                getContext().registerReceiver(hrReceiver, flt, Context.RECEIVER_NOT_EXPORTED);
            } else {
                getContext().registerReceiver(hrReceiver, flt);
            }
        } catch (Exception ignored) {}
        // Intercept Android hardware/gesture Back button and route to JS window._gymyHandleBack()
        try {
            final androidx.activity.ComponentActivity act = getActivity();
            if (act != null) {
                act.runOnUiThread(() -> {
                    try {
                        act.getOnBackPressedDispatcher().addCallback(act, new androidx.activity.OnBackPressedCallback(true) {
                            @Override
                            public void handleOnBackPressed() {
                                try {
                                    if (getBridge() != null) {
                                        getBridge().eval("if(typeof window._gymyHandleBack==='function'){window._gymyHandleBack();}", null);
                                    }
                                } catch (Exception ignored) {}
                            }
                        });
                    } catch (Exception ignored) {}
                });
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void handleOnDestroy() {
        if (hrReceiver != null) {
            try { getContext().unregisterReceiver(hrReceiver); } catch (Exception ignored) {}
            hrReceiver = null;
        }
        super.handleOnDestroy();
    }


    private boolean isPhoneOrigin(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return !isBandOrigin(pkg);
    }

    private boolean isBandOrigin(String pkg) {
        String p = pkg == null ? "" : pkg.toLowerCase();
        return p.contains("fitbit") || p.contains("google.android.apps.fitness") || p.contains("garmin") || p.contains("polar") || p.contains("huawei") || p.contains("xiaomi") || p.contains("mi.health") || p.contains("withings") || p.contains("whoop") || p.contains("oura");
    }

    @PluginMethod
    public void requestPermissions(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                ret.put("status", status == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ? "update_required" : "unavailable");
                call.resolve(ret);
                return;
            }
            boolean opened = false;
            try {
                Intent specific = new Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS");
                specific.putExtra(Intent.EXTRA_PACKAGE_NAME, getContext().getPackageName());
                specific.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
                specific.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getActivity() != null) { specific.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK); getActivity().startActivity(specific); } else { getContext().startActivity(specific); }
                opened = true;
            } catch (Exception ignored) {}
            if (!opened) {
                try {
                    Intent general = new Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS");
                    general.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(general);
                    opened = true;
                } catch (Exception ignored) {}
            }
            if (!opened) {
                Intent appDetails = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                appDetails.setData(android.net.Uri.parse("package:" + getContext().getPackageName()));
                appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(appDetails);
            }
            JSObject ret = new JSObject();
            ret.put("available", true);
            ret.put("opened", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    private void resolveAggregate(HealthConnectClient client, Instant start, Instant end, Set<DataOrigin> filter, String source, JSArray allOriginNames, PluginCall call) {
        AggregateRequest req = new AggregateRequest(
            Collections.singleton(StepsRecord.COUNT_TOTAL),
            TimeRangeFilter.between(start, end),
            filter
        );
        client.aggregate(req, new Continuation<AggregationResult>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }
            @Override
            public void resumeWith(Object result) {
                if (result instanceof kotlin.Result.Failure) {
                    Throwable err = ((kotlin.Result.Failure) result).exception;
                    String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                    JSObject ret = new JSObject();
                    ret.put("steps", 0);
                    ret.put("source", source);
                    ret.put("origins", allOriginNames);
                    ret.put("available", true);
                    ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                    ret.put("error", msg);
                    call.resolve(ret);
                    return;
                }
                AggregationResult agg = (AggregationResult) result;
                Long total = agg.get(StepsRecord.COUNT_TOTAL);
                JSObject ret = new JSObject();
                ret.put("steps", total != null ? total.longValue() : 0L);
                ret.put("source", source);
                ret.put("origins", allOriginNames);
                ret.put("available", true);
                ret.put("status", "ok");
                call.resolve(ret);
            }
        });
    }

    /* ---- vitals: resting HR, HRV, breathing rate, oxygen, body temperature ---- */
    private interface VitMap<T> { double[] get(T r); }

    private <T extends androidx.health.connect.client.records.Record> void readVit(
            final HealthConnectClient client, final Class<T> cls, final Instant start, final Instant end,
            final String key, final VitMap<T> map, final JSObject out, final JSArray missing, final Runnable next) {
        try {
            ReadRecordsRequest<T> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(cls), TimeRangeFilter.between(start, end),
                Collections.emptySet(), false, 5000, null);
            client.readRecords(req, new Continuation<ReadRecordsResponse<T>>() {
                @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                @SuppressWarnings("unchecked")
                public void resumeWith(Object res) {
                    try {
                        if (res instanceof kotlin.Result.Failure) {
                            missing.put(key);
                        } else {
                            JSArray a = new JSArray();
                            for (T r : ((ReadRecordsResponse<T>) res).getRecords()) {
                                double[] p = map.get(r);
                                JSArray one = new JSArray();
                                one.put((long) p[0]);
                                one.put(Math.round(p[1] * 10.0) / 10.0);
                                a.put(one);
                            }
                            out.put(key, a);
                        }
                    } catch (Exception ignored) { missing.put(key); }
                    next.run();
                }
            });
        } catch (Exception e) { missing.put(key); next.run(); }
    }

    /* a meal (or any text) to WhatsApp and every other app on the phone */
    @PluginMethod
    public void shareText(final PluginCall call) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, call.getString("text", ""));
            getActivity().startActivity(Intent.createChooser(send, "שיתוף"));
            call.resolve();
        } catch (Exception e) {
            call.reject("share_failed");
        }
    }

    @PluginMethod
    public void getVitals(final PluginCall call) {
        try {
            if (HealthConnectClient.getSdkStatus(getContext()) != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                call.resolve(ret);
                return;
            }
            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            final Instant end = Instant.now();
            final Instant start = end.minusSeconds(30L * 24 * 3600);
            final JSObject out = new JSObject();
            final JSArray missing = new JSArray();
            out.put("available", true);
            final Runnable done = () -> { out.put("missing", missing); call.resolve(out); };
            final Runnable vo2 = () -> readVit(client, androidx.health.connect.client.records.Vo2MaxRecord.class, end.minusSeconds(180L * 24 * 3600), end, "vo2",
                r -> new double[]{r.getTime().toEpochMilli(), r.getVo2MillilitersPerMinuteKilogram()}, out, missing, done);
            final Runnable temp = () -> readVit(client, androidx.health.connect.client.records.BodyTemperatureRecord.class, start, end, "temp",
                r -> new double[]{r.getTime().toEpochMilli(), r.getTemperature().getCelsius()}, out, missing, vo2);
            final Runnable spo = () -> readVit(client, androidx.health.connect.client.records.OxygenSaturationRecord.class, start, end, "spo2",
                r -> new double[]{r.getTime().toEpochMilli(), r.getPercentage().getValue()}, out, missing, temp);
            final Runnable resp = () -> readVit(client, androidx.health.connect.client.records.RespiratoryRateRecord.class, start, end, "resp",
                r -> new double[]{r.getTime().toEpochMilli(), r.getRate()}, out, missing, spo);
            final Runnable hrv = () -> readVit(client, androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord.class, start, end, "hrv",
                r -> new double[]{r.getTime().toEpochMilli(), r.getHeartRateVariabilityMillis()}, out, missing, resp);
            readVit(client, RestingHeartRateRecord.class, start, end, "rhr",
                r -> new double[]{r.getTime().toEpochMilli(), r.getBeatsPerMinute()}, out, missing, hrv);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void getTodaySteps(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("steps", 0);
                ret.put("available", false);
                ret.put("status", "unavailable");
                ret.put("error", "Health Connect SDK status=" + status);
                call.resolve(ret);
                return;
            }
            final String source = call.getString("source", "all");
            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            ZoneId zone = ZoneId.systemDefault();
            final Instant startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant();
            final Instant now = Instant.now();

            AggregateRequest discoverReq = new AggregateRequest(
                Collections.singleton(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(startOfDay, now),
                new HashSet<>()
            );
            client.aggregate(discoverReq, new Continuation<AggregationResult>() {
                @Override
                public CoroutineContext getContext() {
                    return EmptyCoroutineContext.INSTANCE;
                }
                @Override
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        Throwable err = ((kotlin.Result.Failure) result).exception;
                        String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                        JSObject ret = new JSObject();
                        ret.put("steps", 0);
                        ret.put("source", source);
                        ret.put("available", true);
                        ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                        ret.put("error", msg);
                        call.resolve(ret);
                        return;
                    }
                    AggregationResult agg = (AggregationResult) result;
                    Set<DataOrigin> allOrigins = agg.getDataOrigins();
                    JSArray allNames = new JSArray();
                    Set<DataOrigin> filtered = new HashSet<>();
                    if (allOrigins != null) {
                        for (DataOrigin d : allOrigins) {
                            String pkg = d.getPackageName();
                            allNames.put(pkg);
                            if ("phone".equalsIgnoreCase(source) && isPhoneOrigin(pkg)) {
                                filtered.add(d);
                            } else if ("band".equalsIgnoreCase(source) && isBandOrigin(pkg)) {
                                filtered.add(d);
                            }
                        }
                    }
                    if ("all".equalsIgnoreCase(source)) {
                        Long total = agg.get(StepsRecord.COUNT_TOTAL);
                        JSObject ret = new JSObject();
                        ret.put("steps", total != null ? total.longValue() : 0L);
                        ret.put("source", source);
                        ret.put("origins", allNames);
                        ret.put("available", true);
                        ret.put("status", "ok");
                        call.resolve(ret);
                        return;
                    }
                    if (filtered.isEmpty()) {
                        JSObject ret = new JSObject();
                        ret.put("steps", 0);
                        ret.put("source", source);
                        ret.put("origins", allNames);
                        ret.put("available", true);
                        ret.put("status", "no_matching_origin");
                        call.resolve(ret);
                        return;
                    }
                    resolveAggregate(client, startOfDay, now, filtered, source, allNames, call);
                }
            });
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("steps", 0);
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    private void fetchStepsForDateRecursive(
            final HealthConnectClient client,
            final List<String> dates,
            final int idx,
            final String source,
            final JSObject stepsByDate,
            final PluginCall call) {
        if (idx >= dates.size()) {
            JSObject ret = new JSObject();
            ret.put("available", true);
            ret.put("status", "ok");
            ret.put("source", source);
            ret.put("stepsByDate", stepsByDate);
            call.resolve(ret);
            return;
        }
        final String iso = dates.get(idx);
        final LocalDate ld;
        try {
            ld = LocalDate.parse(iso);
        } catch (Exception e) {
            fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
            return;
        }
        final ZoneId zone = ZoneId.systemDefault();
        final Instant start = ld.atStartOfDay(zone).toInstant();
        final Instant endFull = ld.plusDays(1).atStartOfDay(zone).toInstant();
        final Instant now = Instant.now();
        final Instant end = endFull.isAfter(now) ? now : endFull;
        if (!end.isAfter(start)) {
            stepsByDate.put(iso, 0L);
            fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
            return;
        }
        AggregateRequest discoverReq = new AggregateRequest(
            Collections.singleton(StepsRecord.COUNT_TOTAL),
            TimeRangeFilter.between(start, end),
            new HashSet<>()
        );
        client.aggregate(discoverReq, new Continuation<AggregationResult>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }
            @Override
            public void resumeWith(Object result) {
                if (result instanceof kotlin.Result.Failure) {
                    Throwable err = ((kotlin.Result.Failure) result).exception;
                    String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                    if (msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission")) {
                        JSObject ret = new JSObject();
                        ret.put("available", true);
                        ret.put("status", "permission_missing");
                        ret.put("source", source);
                        ret.put("error", msg);
                        call.resolve(ret);
                        return;
                    }
                    stepsByDate.put(iso, 0L);
                    fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
                    return;
                }
                AggregationResult agg = (AggregationResult) result;
                if ("all".equalsIgnoreCase(source)) {
                    Long total = agg.get(StepsRecord.COUNT_TOTAL);
                    stepsByDate.put(iso, total != null ? total.longValue() : 0L);
                    fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
                    return;
                }
                Set<DataOrigin> allOrigins = agg.getDataOrigins();
                Set<DataOrigin> filtered = new HashSet<>();
                if (allOrigins != null) {
                    for (DataOrigin d : allOrigins) {
                        String pkg = d.getPackageName();
                        if ("phone".equalsIgnoreCase(source) && isPhoneOrigin(pkg)) {
                            filtered.add(d);
                        } else if ("band".equalsIgnoreCase(source) && isBandOrigin(pkg)) {
                            filtered.add(d);
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    stepsByDate.put(iso, 0L);
                    fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
                    return;
                }
                AggregateRequest fReq = new AggregateRequest(
                    Collections.singleton(StepsRecord.COUNT_TOTAL),
                    TimeRangeFilter.between(start, end),
                    filtered
                );
                client.aggregate(fReq, new Continuation<AggregationResult>() {
                    @Override
                    public CoroutineContext getContext() {
                        return EmptyCoroutineContext.INSTANCE;
                    }
                    @Override
                    public void resumeWith(Object res2) {
                        if (res2 instanceof kotlin.Result.Failure) {
                            stepsByDate.put(iso, 0L);
                        } else {
                            AggregationResult agg2 = (AggregationResult) res2;
                            Long tot2 = agg2.get(StepsRecord.COUNT_TOTAL);
                            stepsByDate.put(iso, tot2 != null ? tot2.longValue() : 0L);
                        }
                        fetchStepsForDateRecursive(client, dates, idx + 1, source, stepsByDate, call);
                    }
                });
            }
        });
    }

    @PluginMethod
    public void getStepsForDates(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                ret.put("status", "unavailable");
                call.resolve(ret);
                return;
            }
            final String source = call.getString("source", "all");
            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            List<String> dates = new ArrayList<>();
            JSArray arr = call.getArray("dates");
            if (arr != null && arr.length() > 0) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (s != null && s.length() == 10) dates.add(s);
                }
            }
            if (dates.isEmpty()) {
                ZoneId zone = ZoneId.systemDefault();
                LocalDate today = LocalDate.now(zone);
                for (int d = 0; d < 14; d++) {
                    dates.add(today.minusDays(d).toString());
                }
            }
            fetchStepsForDateRecursive(client, dates, 0, source, new JSObject(), call);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    private boolean isNonStepExerciseType(int type) {
        return type == ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL
            || type == ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            || type == ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
            || type == ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE
            || type == ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
            || type == ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER
            || type == ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE
            || type == ExerciseSessionRecord.EXERCISE_TYPE_WHEELCHAIR;
    }

    private boolean isTreadmillOrInclineSession(ExerciseSessionRecord s) {
        if (s == null) return false;
        if (s.getExerciseType() == ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL) return true;
        String title = s.getTitle();
        if (title != null) {
            String tl = title.toLowerCase();
            if (tl.contains("treadmill") || tl.contains("incline") || tl.contains("הליכון") || tl.contains("שיפוע")) {
                return true;
            }
        }
        return false;
    }

    private String getExerciseTypeLabel(int type) {
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL) return "אליפטי";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL) return "הליכון";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_BIKING) return "אופניים";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY) return "אופני כושר";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE) return "חתירה";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL || type == ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER) return "שחייה";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING || type == ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING) return "אימון כוח";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_YOGA) return "יוגה";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_PILATES) return "פילאטיס";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING_MACHINE) return "מדרגות";
        if (type == ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING) return "HIIT";
        return "אימון";
    }

    private void computeStepsExcludingWindows(
            final HealthConnectClient client,
            final Instant start,
            final Instant end,
            final String source,
            final String dateStr,
            final List<long[]> excl,
            final boolean exercisePermMissing,
            final int autoSessionCount,
            final JSArray excludedSessions,
            final JSArray treadmillSessions,
            final PluginCall call) {
        ReadRecordsRequest<StepsRecord> req = new ReadRecordsRequest<>(
            JvmClassMappingKt.getKotlinClass(StepsRecord.class),
            TimeRangeFilter.between(start, end),
            Collections.emptySet(),
            true,
            1000,
            null
        );
        client.readRecords(req, new Continuation<ReadRecordsResponse<StepsRecord>>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }
            @Override
            public void resumeWith(Object result) {
                if (result instanceof kotlin.Result.Failure) {
                    Throwable err = ((kotlin.Result.Failure) result).exception;
                    String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                    ret.put("error", msg);
                    call.resolve(ret);
                    return;
                }
                ReadRecordsResponse<StepsRecord> resp = (ReadRecordsResponse<StepsRecord>) result;
                long rawSteps = 0L;
                long ghostSteps = 0L;
                if (resp != null && resp.getRecords() != null) {
                    for (StepsRecord r : resp.getRecords()) {
                        String pkg = r.getMetadata() != null && r.getMetadata().getDataOrigin() != null
                            ? r.getMetadata().getDataOrigin().getPackageName() : "";
                        boolean ok = "all".equalsIgnoreCase(source)
                            || ("phone".equalsIgnoreCase(source) && isPhoneOrigin(pkg))
                            || ("band".equalsIgnoreCase(source) && isBandOrigin(pkg));
                        if (!ok) continue;
                        long cnt = r.getCount();
                        rawSteps += cnt;
                        long rS = r.getStartTime().toEpochMilli();
                        long rE = r.getEndTime().toEpochMilli();
                        long dur = rE - rS;
                        long overlapMs = 0L;
                        for (long[] ex : excl) {
                            if (dur <= 0) {
                                if (rS >= ex[0] && rS <= ex[1]) {
                                    overlapMs = 1L;
                                    break;
                                }
                            } else {
                                long oS = Math.max(rS, ex[0]);
                                long oE = Math.min(rE, ex[1]);
                                if (oE > oS) overlapMs += (oE - oS);
                            }
                        }
                        if (overlapMs > 0L) {
                            if (dur <= 0) {
                                ghostSteps += cnt;
                            } else {
                                long ov = Math.min(overlapMs, dur);
                                ghostSteps += Math.round((double) cnt * ov / dur);
                            }
                        }
                    }
                }
                long netSteps = Math.max(0L, rawSteps - ghostSteps);
                JSObject ret = new JSObject();
                ret.put("available", true);
                ret.put("status", "ok");
                ret.put("source", source);
                ret.put("date", dateStr);
                ret.put("rawSteps", rawSteps);
                ret.put("ghostSteps", ghostSteps);
                ret.put("netSteps", netSteps);
                ret.put("autoSessionCount", autoSessionCount);
                ret.put("exercisePermMissing", exercisePermMissing);
                ret.put("excludedSessions", excludedSessions);
                ret.put("treadmillSessions", treadmillSessions);
                call.resolve(ret);
            }
        });
    }

    @PluginMethod
    public void getStepsExcludingRanges(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                ret.put("status", "unavailable");
                call.resolve(ret);
                return;
            }
            final String source = call.getString("source", "all");
            final String dateIso = call.getString("date", "");
            final boolean includeSessions = call.getBoolean("includeExerciseSessions", true);
            final ZoneId zone = ZoneId.systemDefault();
            final LocalDate ld = (dateIso != null && dateIso.length() == 10) ? LocalDate.parse(dateIso) : LocalDate.now(zone);
            final Instant start = ld.atStartOfDay(zone).toInstant();
            final Instant endFull = ld.plusDays(1).atStartOfDay(zone).toInstant();
            final Instant now = Instant.now();
            final Instant end = endFull.isAfter(now) ? now : endFull;

            final List<long[]> excl = new ArrayList<>();
            final JSArray excludedSessions = new JSArray();
            final JSArray treadmillSessions = new JSArray();
            final DateTimeFormatter hmFmt = DateTimeFormatter.ofPattern("HH:mm");
            JSArray ranges = call.getArray("excludeRanges");
            if (ranges != null) {
                for (int i = 0; i < ranges.length(); i++) {
                    JSONObject ro = ranges.optJSONObject(i);
                    if (ro == null) continue;
                    String st = ro.optString("start", "");
                    String en = ro.optString("end", "");
                    if (st.length() >= 5 && en.length() >= 5) {
                        try {
                            long wS = ld.atTime(LocalTime.parse(st.substring(0, 5))).atZone(zone).toInstant().toEpochMilli();
                            long wE = ld.atTime(LocalTime.parse(en.substring(0, 5))).atZone(zone).toInstant().toEpochMilli();
                            if (wE > wS) {
                                excl.add(new long[]{wS, wE});
                                excludedSessions.put("אימון באפליקציה " + st.substring(0, 5) + "–" + en.substring(0, 5));
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }

            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            if (!includeSessions) {
                computeStepsExcludingWindows(client, start, end, source, ld.toString(), excl, false, 0, excludedSessions, new JSArray(), call);
                return;
            }

            ReadRecordsRequest<ExerciseSessionRecord> exReq = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(ExerciseSessionRecord.class),
                TimeRangeFilter.between(start, end),
                Collections.emptySet(),
                true,
                200,
                null
            );
            client.readRecords(exReq, new Continuation<ReadRecordsResponse<ExerciseSessionRecord>>() {
                @Override
                public CoroutineContext getContext() {
                    return EmptyCoroutineContext.INSTANCE;
                }
                @Override
                public void resumeWith(Object res) {
                    boolean permMissing = false;
                    int autoCount = 0;
                    if (res instanceof kotlin.Result.Failure) {
                        Throwable err = ((kotlin.Result.Failure) res).exception;
                        String msg = err != null ? String.valueOf(err.getMessage()) : "";
                        if (msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission")) {
                            permMissing = true;
                        }
                    } else {
                        ReadRecordsResponse<ExerciseSessionRecord> er = (ReadRecordsResponse<ExerciseSessionRecord>) res;
                        if (er != null && er.getRecords() != null) {
                            for (ExerciseSessionRecord s : er.getRecords()) {
                                int exType = s.getExerciseType();
                                long sS = s.getStartTime().toEpochMilli();
                                long sE = s.getEndTime().toEpochMilli();
                                if (sE <= sS) continue;
                                String t1 = s.getStartTime().atZone(zone).toLocalTime().format(hmFmt);
                                String t2 = s.getEndTime().atZone(zone).toLocalTime().format(hmFmt);
                                if (isNonStepExerciseType(exType)) {
                                    excl.add(new long[]{sS, sE});
                                    autoCount++;
                                    String lbl = getExerciseTypeLabel(exType);
                                    excludedSessions.put(lbl + " " + t1 + "–" + t2);
                                    JSObject cs = new JSObject();
                                    cs.put("id", ld.toString() + "_" + sS + "_" + sE);
                                    cs.put("kind", "cardio");
                                    cs.put("label", lbl);
                                    cs.put("dateIso", ld.toString());
                                    cs.put("start", t1);
                                    cs.put("end", t2);
                                    cs.put("startMs", sS);
                                    cs.put("endMs", sE);
                                    cs.put("durationMin", Math.max(1, (int) Math.round((sE - sS) / 60000.0)));
                                    treadmillSessions.put(cs);
                                } else if (isTreadmillOrInclineSession(s)) {
                                    JSObject tm = new JSObject();
                                    tm.put("id", ld.toString() + "_" + sS + "_" + sE);
                                    tm.put("kind", "treadmill");
                                    String tmTitle = (s.getTitle() != null && !s.getTitle().trim().isEmpty()) ? s.getTitle().trim() : "הליכון";
                                    tm.put("label", tmTitle.toLowerCase().contains("incline") ? "הליכת שיפוע (הליכון)" : "הליכון");
                                    tm.put("dateIso", ld.toString());
                                    tm.put("start", t1);
                                    tm.put("end", t2);
                                    tm.put("startMs", sS);
                                    tm.put("endMs", sE);
                                    tm.put("durationMin", Math.max(1, (int) Math.round((sE - sS) / 60000.0)));
                                    treadmillSessions.put(tm);
                                }
                            }
                        }
                    }
                    computeStepsExcludingWindows(client, start, end, source, ld.toString(), excl, permMissing, autoCount, excludedSessions, treadmillSessions, call);
                }
            });
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void getHeartRate24h(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                ret.put("status", "unavailable");
                ret.put("count", 0);
                call.resolve(ret);
                return;
            }
            final int hours = call.getInt("hours", 24);
            final Instant now = Instant.now();
            final Instant start = now.minusSeconds(Math.max(1, hours) * 3600L);
            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());

            ReadRecordsRequest<HeartRateRecord> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(HeartRateRecord.class),
                TimeRangeFilter.between(start, now),
                new HashSet<>(),
                false, // newest first, so a long day never cuts off the latest readings
                1000,
                null
            );

            client.readRecords(req, new Continuation<ReadRecordsResponse<HeartRateRecord>>() {
                @Override
                public CoroutineContext getContext() {
                    return EmptyCoroutineContext.INSTANCE;
                }
                @Override
                @SuppressWarnings("unchecked")
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        Throwable err = ((kotlin.Result.Failure) result).exception;
                        String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                        JSObject ret = new JSObject();
                        ret.put("available", true);
                        ret.put("count", 0);
                        ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                        ret.put("error", msg);
                        call.resolve(ret);
                        return;
                    }
                    ReadRecordsResponse<HeartRateRecord> resp = (ReadRecordsResponse<HeartRateRecord>) result;
                    List<HeartRateRecord> records = resp.getRecords();
                    List<long[]> raw = new ArrayList<>();
                    long sum = 0;
                    long min = Long.MAX_VALUE;
                    long max = Long.MIN_VALUE;
                    if (records != null) {
                        for (HeartRateRecord r : records) {
                            List<HeartRateRecord.Sample> samples = r.getSamples();
                            if (samples == null) continue;
                            for (HeartRateRecord.Sample s : samples) {
                                long bpm = s.getBeatsPerMinute();
                                if (bpm < 30 || bpm > 240) continue;
                                long tMs = s.getTime().toEpochMilli();
                                raw.add(new long[]{tMs, bpm});
                                sum += bpm;
                                if (bpm < min) min = bpm;
                                if (bpm > max) max = bpm;
                            }
                        }
                    }
                    java.util.Collections.sort(raw, (x, y) -> Long.compare(x[0], y[0]));
                    int count = raw.size();
                    JSArray outSamples = new JSArray();
                    // Keep payload compact (max ~360 evenly spaced points) while stats stay exact
                    int step = count > 360 ? Math.max(1, count / 360) : 1;
                    for (int i = 0; i < count; i += step) {
                        long[] p = raw.get(i);
                        JSObject o = new JSObject();
                        o.put("t", p[0]);
                        o.put("b", p[1]);
                        outSamples.put(o);
                    }
                    /* thinning must never drop the newest reading: it is what the home screen shows */
                    if (step > 1 && (count - 1) % step != 0) {
                        JSObject o = new JSObject();
                        o.put("t", raw.get(count - 1)[0]);
                        o.put("b", raw.get(count - 1)[1]);
                        outSamples.put(o);
                    }
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("status", "ok");
                    ret.put("count", count);
                    ret.put("min", count > 0 ? min : 0);
                    ret.put("max", count > 0 ? max : 0);
                    ret.put("avg", count > 0 ? Math.round((double) sum / count) : 0);
                    if (count > 0 && (count - 1) % step != 0) {
                        JSObject o = new JSObject();
                        o.put("t", raw.get(count - 1)[0]);
                        o.put("b", raw.get(count - 1)[1]);
                        outSamples.put(o);
                    }
                    ret.put("samples", outSamples);
                    call.resolve(ret);
                }
            });
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("count", 0);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    private void finishHrHistory(
            final LocalDate today,
            final int numDays,
            final ZoneId zone,
            final List<long[]> hrSamples,
            final List<ExerciseSessionRecord> exSessions,
            final Map<String, Long> restingByDate,
            final List<long[]> sleepRanges,
            final boolean permMissingResting,
            final boolean permMissingSleep,
            final PluginCall call) {
        final DateTimeFormatter hmFmt = DateTimeFormatter.ofPattern("HH:mm");
        JSObject daysObj = new JSObject();
        for (int i = 0; i < numDays; i++) {
            LocalDate ld = today.minusDays(i);
            String iso = ld.toString();
            long dS = ld.atStartOfDay(zone).toInstant().toEpochMilli();
            long dE = ld.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();

            long sumAll = 0, cntAll = 0, minAll = 999, maxAll = 0;
            long sumSlp = 0, cntSlp = 0, minSlp = 999;
            for (long[] s : hrSamples) {
                long t = s[0];
                long bpm = s[1];
                if (t >= dS && t < dE) {
                    sumAll += bpm; cntAll++;
                    if (bpm < minAll) minAll = bpm;
                    if (bpm > maxAll) maxAll = bpm;
                    for (long[] sl : sleepRanges) {
                        if (t >= sl[0] && t <= sl[1]) {
                            sumSlp += bpm; cntSlp++;
                            if (bpm < minSlp) minSlp = bpm;
                            break;
                        }
                    }
                }
            }

            JSArray wkArr = new JSArray();
            for (ExerciseSessionRecord ex : exSessions) {
                long wS = ex.getStartTime().toEpochMilli();
                long wE = ex.getEndTime().toEpochMilli();
                if (wS >= dS && wS < dE && wE > wS) {
                    long wSum = 0, wCnt = 0, wMax = 0;
                    for (long[] s : hrSamples) {
                        if (s[0] >= wS && s[0] <= wE) {
                            wSum += s[1]; wCnt++;
                            if (s[1] > wMax) wMax = s[1];
                        }
                    }
                    JSObject wo = new JSObject();
                    wo.put("label", getExerciseTypeLabel(ex.getExerciseType()));
                    wo.put("start", ex.getStartTime().atZone(zone).toLocalTime().format(hmFmt));
                    wo.put("end", ex.getEndTime().atZone(zone).toLocalTime().format(hmFmt));
                    wo.put("avgBpm", wCnt > 0 ? Math.round((double) wSum / wCnt) : 0);
                    wo.put("maxBpm", wMax);
                    wo.put("samples", wCnt);
                    wkArr.put(wo);
                }
            }

            Long rhr = restingByDate.get(iso);
            if (cntAll > 0 || rhr != null || cntSlp > 0 || wkArr.length() > 0) {
                JSObject doObj = new JSObject();
                doObj.put("date", iso);
                doObj.put("avgBpm", cntAll > 0 ? Math.round((double) sumAll / cntAll) : 0);
                doObj.put("minBpm", cntAll > 0 ? minAll : 0);
                doObj.put("maxBpm", cntAll > 0 ? maxAll : 0);
                doObj.put("samples", cntAll);
                doObj.put("restingBpm", rhr != null ? rhr.longValue() : 0);
                doObj.put("sleepAvgBpm", cntSlp > 0 ? Math.round((double) sumSlp / cntSlp) : 0);
                doObj.put("sleepMinBpm", cntSlp > 0 ? minSlp : 0);
                doObj.put("workouts", wkArr);
                daysObj.put(iso, doObj);
            }
        }
        JSObject ret = new JSObject();
        ret.put("available", true);
        ret.put("status", "ok");
        ret.put("days", daysObj);
        ret.put("permMissingResting", permMissingResting);
        ret.put("permMissingSleep", permMissingSleep);
        call.resolve(ret);
    }

    @PluginMethod
    public void getHeartRateHistory(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                ret.put("status", "unavailable");
                call.resolve(ret);
                return;
            }
            final int numDays = Math.min(30, Math.max(1, call.getInt("days", 14)));
            final ZoneId zone = ZoneId.systemDefault();
            final LocalDate today = LocalDate.now(zone);
            final Instant start = today.minusDays(numDays).atStartOfDay(zone).toInstant();
            final Instant now = Instant.now();
            final HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());

            final List<long[]> hrSamples = new ArrayList<>();
            fetchHrHistoryPage(client, start, now, null, 0, hrSamples, new Runnable() {
                @Override public void run() {
                    ReadRecordsRequest<ExerciseSessionRecord> exReq = new ReadRecordsRequest<>(
                        JvmClassMappingKt.getKotlinClass(ExerciseSessionRecord.class),
                        TimeRangeFilter.between(start, now),
                        Collections.emptySet(),
                        false,
                        500,
                        null
                    );
                    client.readRecords(exReq, new Continuation<ReadRecordsResponse<ExerciseSessionRecord>>() {
                        @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                        @Override
                        @SuppressWarnings("unchecked")
                        public void resumeWith(Object res2) {
                            final List<ExerciseSessionRecord> exList = new ArrayList<>();
                            if (!(res2 instanceof kotlin.Result.Failure)) {
                                ReadRecordsResponse<ExerciseSessionRecord> er = (ReadRecordsResponse<ExerciseSessionRecord>) res2;
                                if (er != null && er.getRecords() != null) exList.addAll(er.getRecords());
                            }

                            ReadRecordsRequest<RestingHeartRateRecord> rhrReq = new ReadRecordsRequest<>(
                                JvmClassMappingKt.getKotlinClass(RestingHeartRateRecord.class),
                                TimeRangeFilter.between(start, now),
                                Collections.emptySet(),
                                false,
                                200,
                                null
                            );
                            client.readRecords(rhrReq, new Continuation<ReadRecordsResponse<RestingHeartRateRecord>>() {
                                @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                                @Override
                                @SuppressWarnings("unchecked")
                                public void resumeWith(Object res3) {
                                    boolean missingR = false;
                                    final Map<String, Long> restingByDate = new HashMap<>();
                                    if (res3 instanceof kotlin.Result.Failure) {
                                        Throwable err = ((kotlin.Result.Failure) res3).exception;
                                        String m = err != null ? String.valueOf(err.getMessage()).toLowerCase() : "";
                                        if (m.contains("security") || m.contains("permission")) missingR = true;
                                    } else {
                                        ReadRecordsResponse<RestingHeartRateRecord> rr = (ReadRecordsResponse<RestingHeartRateRecord>) res3;
                                        if (rr != null && rr.getRecords() != null) {
                                            for (RestingHeartRateRecord r : rr.getRecords()) {
                                                String iso = r.getTime().atZone(zone).toLocalDate().toString();
                                                restingByDate.put(iso, r.getBeatsPerMinute());
                                            }
                                        }
                                    }
                                    final boolean permMissingResting = missingR;

                                    ReadRecordsRequest<SleepSessionRecord> slpReq = new ReadRecordsRequest<>(
                                        JvmClassMappingKt.getKotlinClass(SleepSessionRecord.class),
                                        TimeRangeFilter.between(start, now),
                                        Collections.emptySet(),
                                        false,
                                        200,
                                        null
                                    );
                                    client.readRecords(slpReq, new Continuation<ReadRecordsResponse<SleepSessionRecord>>() {
                                        @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                                        @Override
                                        @SuppressWarnings("unchecked")
                                        public void resumeWith(Object res4) {
                                            boolean missingS = false;
                                            final List<long[]> sleepRanges = new ArrayList<>();
                                            if (res4 instanceof kotlin.Result.Failure) {
                                                Throwable err = ((kotlin.Result.Failure) res4).exception;
                                                String m = err != null ? String.valueOf(err.getMessage()).toLowerCase() : "";
                                                if (m.contains("security") || m.contains("permission")) missingS = true;
                                            } else {
                                                ReadRecordsResponse<SleepSessionRecord> sr = (ReadRecordsResponse<SleepSessionRecord>) res4;
                                                if (sr != null && sr.getRecords() != null) {
                                                    for (SleepSessionRecord sl : sr.getRecords()) {
                                                        sleepRanges.add(new long[]{sl.getStartTime().toEpochMilli(), sl.getEndTime().toEpochMilli()});
                                                    }
                                                }
                                            }
                                            finishHrHistory(today, numDays, zone, hrSamples, exList, restingByDate, sleepRanges, permMissingResting, missingS, call);
                                        }
                                    });
                                }
                            });
                        }
                    });
                }
            }, call);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("available", false);
            ret.put("status", "error");
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    @SuppressWarnings("unchecked")
    private void fetchHrHistoryPage(
            final HealthConnectClient client,
            final Instant start,
            final Instant now,
            final String pageToken,
            final int pageNum,
            final List<long[]> hrSamples,
            final Runnable onDone,
            final PluginCall call) {
        ReadRecordsRequest<HeartRateRecord> hrReq = new ReadRecordsRequest<>(
            JvmClassMappingKt.getKotlinClass(HeartRateRecord.class),
            TimeRangeFilter.between(start, now),
            Collections.emptySet(),
            false,
            1000,
            pageToken
        );
        client.readRecords(hrReq, new Continuation<ReadRecordsResponse<HeartRateRecord>>() {
            @Override public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
            @Override
            public void resumeWith(Object res1) {
                if (res1 instanceof kotlin.Result.Failure) {
                    if (pageNum == 0) {
                        Throwable err = ((kotlin.Result.Failure) res1).exception;
                        String msg = err != null ? String.valueOf(err.getMessage()) : "unknown";
                        JSObject ret = new JSObject();
                        ret.put("available", true);
                        ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                        ret.put("error", msg);
                        call.resolve(ret);
                        return;
                    }
                    onDone.run();
                    return;
                }
                ReadRecordsResponse<HeartRateRecord> hrResp = (ReadRecordsResponse<HeartRateRecord>) res1;
                if (hrResp != null && hrResp.getRecords() != null) {
                    for (HeartRateRecord r : hrResp.getRecords()) {
                        if (r.getSamples() == null) continue;
                        for (HeartRateRecord.Sample s : r.getSamples()) {
                            long bpm = s.getBeatsPerMinute();
                            if (bpm > 25 && bpm < 250) {
                                hrSamples.add(new long[]{s.getTime().toEpochMilli(), bpm});
                            }
                        }
                    }
                }
                String nextTok = hrResp != null ? hrResp.getPageToken() : null;
                if (nextTok != null && !nextTok.isEmpty() && pageNum < 14 && hrSamples.size() < 45000) {
                    fetchHrHistoryPage(client, start, now, nextTok, pageNum + 1, hrSamples, onDone, call);
                } else {
                    onDone.run();
                }
            }
        });
    }

    // ---------- Passive step map ----------
    private boolean hasActivityPermission() {
        return Build.VERSION.SDK_INT < 29 || getContext().checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @PluginMethod
    public void daymapStatus(PluginCall call) {
        JSObject ret = new JSObject();
        boolean gps = false;
        try {
            android.location.LocationManager lm = (android.location.LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
            gps = lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER);
        } catch (Exception ignored) {}
        ret.put("location", hasFineLocation());
        ret.put("activity", hasActivityPermission());
        ret.put("gps", gps);
        ret.put("running", GymyDayService.running);
        call.resolve(ret);
    }

    @PluginMethod
    public void daymapRequestPermissions(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 23 && getActivity() != null) {
            java.util.List<String> need = new ArrayList<>();
            if (!hasFineLocation()) {
                need.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
                need.add(android.Manifest.permission.ACCESS_COARSE_LOCATION);
            }
            if (!hasActivityPermission()) need.add(android.Manifest.permission.ACTIVITY_RECOGNITION);
            if (!need.isEmpty()) getActivity().requestPermissions(need.toArray(new String[0]), 7313);
        }
        call.resolve();
    }

    private void sendDaymap(PluginCall call, String action, boolean foreground) {
        JSObject ret = new JSObject();
        try {
            Intent it = new Intent(getContext(), GymyDayService.class);
            it.setAction(action);
            if (foreground && Build.VERSION.SDK_INT >= 26) getContext().startForegroundService(it);
            else getContext().startService(it);
            ret.put("ok", true);
        } catch (Exception e) {
            ret.put("ok", false);
            ret.put("error", String.valueOf(e.getMessage()));
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void daymapStart(PluginCall call) {
        if (!hasFineLocation() || !hasActivityPermission()) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            ret.put("error", "no_permission");
            call.resolve(ret);
            return;
        }
        sendDaymap(call, GymyDayService.ACTION_START, true);
    }

    @PluginMethod
    public void daymapStop(PluginCall call) { sendDaymap(call, GymyDayService.ACTION_STOP, false); }

    @PluginMethod
    public void daymapGet(PluginCall call) {
        String date = call.getString("date", "");
        JSArray arr = new JSArray();
        if (date != null && date.matches("\\d{4}-\\d{2}-\\d{2}")) {
            File f = GymyDayService.dayFile(getContext(), date);
            if (f.exists()) {
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
                    String line;
                    while ((line = r.readLine()) != null) arr.put(line);
                } catch (Exception ignored) {}
            }
        }
        JSObject ret = new JSObject();
        ret.put("lines", arr);
        call.resolve(ret);
    }

    /** Health Connect steps of one day per hour (phone + watch: the larger source per hour, never summed). */
    @PluginMethod
    public void getStepsByHour(PluginCall call) {
        try {
            if (HealthConnectClient.getSdkStatus(getContext()) != HealthConnectClient.SDK_AVAILABLE) {
                call.resolve(new JSObject().put("available", false));
                return;
            }
            ZoneId zone = ZoneId.systemDefault();
            LocalDate date = LocalDate.parse(call.getString("date", LocalDate.now(zone).toString()));
            final long dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli();
            final long dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            ReadRecordsRequest<StepsRecord> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(StepsRecord.class),
                TimeRangeFilter.between(Instant.ofEpochMilli(dayStart), Instant.ofEpochMilli(dayEnd)),
                Collections.emptySet(), true, 5000, null);
            HealthConnectClient.getOrCreate(getContext()).readRecords(req, new Continuation<ReadRecordsResponse<StepsRecord>>() {
                @Override
                public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        call.resolve(new JSObject().put("available", false));
                        return;
                    }
                    ReadRecordsResponse<StepsRecord> resp = (ReadRecordsResponse<StepsRecord>) result;
                    Map<String, double[]> byOrigin = new HashMap<>();
                    if (resp != null && resp.getRecords() != null) {
                        for (StepsRecord r : resp.getRecords()) {
                            String pkg = r.getMetadata() != null && r.getMetadata().getDataOrigin() != null
                                ? r.getMetadata().getDataOrigin().getPackageName() : "";
                            double[] h = byOrigin.get(pkg);
                            if (h == null) { h = new double[24]; byOrigin.put(pkg, h); }
                            long a = r.getStartTime().toEpochMilli();
                            long b = Math.max(a + 1, r.getEndTime().toEpochMilli());
                            for (int i = 0; i < 24; i++) {
                                long ov = Math.min(b, dayStart + (i + 1) * 3600000L) - Math.max(a, dayStart + i * 3600000L);
                                if (ov > 0) h[i] += (double) r.getCount() * ov / (b - a);
                            }
                        }
                    }
                    JSArray hours = new JSArray();
                    for (int i = 0; i < 24; i++) {
                        double best = 0;
                        for (double[] h : byOrigin.values()) best = Math.max(best, h[i]);
                        hours.put(Math.round(best));
                    }
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("hours", hours);
                    call.resolve(ret);
                }
            });
        } catch (Exception e) {
            call.resolve(new JSObject().put("available", false));
        }
    }

    @PluginMethod
    public void getStepRecords(PluginCall call) {
        try {
            if (HealthConnectClient.getSdkStatus(getContext()) != HealthConnectClient.SDK_AVAILABLE) {
                call.resolve(new JSObject().put("available", false));
                return;
            }
            ZoneId zone = ZoneId.systemDefault();
            LocalDate date = LocalDate.parse(call.getString("date", LocalDate.now(zone).toString()));
            final long dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli();
            final long dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            ReadRecordsRequest<StepsRecord> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(StepsRecord.class),
                TimeRangeFilter.between(Instant.ofEpochMilli(dayStart), Instant.ofEpochMilli(dayEnd)),
                Collections.emptySet(), true, 5000, null);
            HealthConnectClient.getOrCreate(getContext()).readRecords(req, new Continuation<ReadRecordsResponse<StepsRecord>>() {
                @Override
                public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        call.resolve(new JSObject().put("available", false));
                        return;
                    }
                    ReadRecordsResponse<StepsRecord> resp = (ReadRecordsResponse<StepsRecord>) result;
                    JSArray list = new JSArray();
                    if (resp != null && resp.getRecords() != null) {
                        for (StepsRecord r : resp.getRecords()) {
                            String pkg = r.getMetadata() != null && r.getMetadata().getDataOrigin() != null
                                ? r.getMetadata().getDataOrigin().getPackageName() : "";
                            JSObject o = new JSObject();
                            o.put("a", r.getStartTime().toEpochMilli());
                            o.put("b", r.getEndTime().toEpochMilli());
                            o.put("n", r.getCount());
                            o.put("o", pkg);
                            list.put(o);
                        }
                    }
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("records", list);
                    call.resolve(ret);
                }
            });
        } catch (Exception e) {
            call.resolve(new JSObject().put("available", false));
        }
    }

    /* lowers other apps' music for a moment, so the rest-end sound is heard */
    @PluginMethod
    public void duck(PluginCall call) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                final android.media.AudioManager am = (android.media.AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
                final android.media.AudioFocusRequest req = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).build();
                am.requestAudioFocus(req);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> am.abandonAudioFocusRequest(req), call.getInt("ms", 2000));
            }
        } catch (Exception ignored) {}
        call.resolve();
    }

    // ---------- Black workout screen, also over the lock screen ----------
    private volatile boolean darkOn = false;

    private void applyDark(boolean on) {
        android.app.Activity a = getActivity();
        if (a == null) return;
        darkOn = on;
        if (Build.VERSION.SDK_INT >= 27) { a.setShowWhenLocked(on); a.setTurnScreenOn(on); }
        android.view.Window w = a.getWindow();
        int keep = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        if (on) w.addFlags(keep); else w.clearFlags(keep);
        android.view.WindowManager.LayoutParams p = w.getAttributes();
        p.screenBrightness = on ? 0.35f : -1f;
        w.setAttributes(p);
    }

    @PluginMethod
    public void darkScreen(PluginCall call) {
        final boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        if (getActivity() == null) { call.resolve(); return; }
        getActivity().runOnUiThread(() -> { applyDark(on); call.resolve(); });
    }

    /* leaving the app while the screen is on (home button) ends it, so the app never stays open over the lock */
    @Override
    protected void handleOnStop() {
        super.handleOnStop();
        if (!darkOn || getContext() == null) return;
        /* locking the phone also stops the activity, sometimes before the screen counts as off: decide a moment later */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (!darkOn || getContext() == null || getActivity() == null || getActivity().hasWindowFocus()) return;
            PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
            android.app.KeyguardManager km = (android.app.KeyguardManager) getContext().getSystemService(Context.KEYGUARD_SERVICE);
            if (pm != null && pm.isInteractive() && (km == null || !km.isKeyguardLocked())) {
                applyDark(false);
                if (getBridge() != null && getBridge().getWebView() != null)
                    getBridge().getWebView().post(() -> getBridge().getWebView().evaluateJavascript("window.gyDarkClose&&window.gyDarkClose()", null));
            }
        }, 1500);
    }

    // ---------- Home screen widget ----------
    private static volatile String pendingWidgetAction = null;

    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        if (intent != null && (intent.hasExtra("gymy_supp_name") || intent.hasExtra("gymy_open")) && getActivity() != null) getActivity().setIntent(intent);
        takeWidgetAction(intent);
        if ("cardioFinish".equals(pendingWidgetAction) && getBridge() != null && getBridge().getWebView() != null) {
            pendingWidgetAction = null;
            getBridge().getWebView().post(() -> getBridge().getWebView().evaluateJavascript("window.dispatchEvent(new Event('gyFinishFromPhone'))", null));
        }
    }

    private static volatile String pendingLink = null;

    private void takeWidgetAction(Intent intent) {
        if (intent == null) return;
        if (intent.getData() != null && "gymy".equals(intent.getData().getScheme())) {
            pendingLink = intent.getData().toString();
            intent.setData(null);
        }
        String a = intent.getStringExtra(GymyWidget.EXTRA_ACTION);
        if (a != null) {
            pendingWidgetAction = a;
            intent.removeExtra(GymyWidget.EXTRA_ACTION);
        }
    }

    @PluginMethod
    public void takeLink(PluginCall call) {
        if (getActivity() != null) takeWidgetAction(getActivity().getIntent());
        String url = pendingLink;
        pendingLink = null;
        call.resolve(new JSObject().put("url", url == null ? "" : url));
    }

    @PluginMethod
    public void widgetAction(PluginCall call) {
        if (getActivity() != null) takeWidgetAction(getActivity().getIntent());
        String a = pendingWidgetAction;
        pendingWidgetAction = null;
        call.resolve(new JSObject().put("action", a == null ? "" : a));
    }

    @PluginMethod
    public void widgetInfo(PluginCall call) {
        try {
            android.appwidget.AppWidgetManager am = android.appwidget.AppWidgetManager.getInstance(getContext());
            int[] ids = am.getAppWidgetIds(new android.content.ComponentName(getContext(), GymyWidget.class));
            JSObject ret = new JSObject();
            ret.put("count", ids.length);
            if (ids.length > 0) {
                android.os.Bundle o = am.getAppWidgetOptions(ids[0]);
                ret.put("w", o.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0));
                ret.put("h", o.getInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0));
            }
            call.resolve(ret);
        } catch (Exception e) {
            call.resolve(new JSObject().put("count", 0));
        }
    }

    @PluginMethod
    public void widgetUpdate(PluginCall call) {
        try {
            byte[] png = android.util.Base64.decode(call.getString("png", ""), android.util.Base64.DEFAULT);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(GymyWidget.imageFile(getContext()))) {
                out.write(png);
            }
            String big = call.getString("full", "");
            if (!big.isEmpty()) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(GymyWidget.fullImageFile(getContext()))) {
                    out.write(android.util.Base64.decode(big, android.util.Base64.DEFAULT));
                }
            }
            getContext().getSharedPreferences(GymyWidget.PREFS, Context.MODE_PRIVATE)
                .edit().putString("date", call.getString("date", "")).apply();
            GymyWidget.refresh(getContext());
            call.resolve(new JSObject().put("ok", true));
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void widgetPin(PluginCall call) {
        boolean ok = false;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                android.appwidget.AppWidgetManager am = android.appwidget.AppWidgetManager.getInstance(getContext());
                if (am.isRequestPinAppWidgetSupported()) {
                    ok = am.requestPinAppWidget(new android.content.ComponentName(getContext(), GymyWidget.class), null, null);
                }
            }
        } catch (Exception ignored) {}
        call.resolve(new JSObject().put("ok", ok));
    }

    // ---------- Sleep (from the wristband via Health Connect) ----------
    @PluginMethod
    public void getSleep(PluginCall call) {
        try {
            if (HealthConnectClient.getSdkStatus(getContext()) != HealthConnectClient.SDK_AVAILABLE) {
                call.resolve(new JSObject().put("available", false));
                return;
            }
            int days = call.getInt("days", 3);
            Instant now = Instant.now();
            ReadRecordsRequest<SleepSessionRecord> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(SleepSessionRecord.class),
                TimeRangeFilter.between(now.minusSeconds(86400L * days), now),
                Collections.emptySet(), false, 100, null);
            HealthConnectClient.getOrCreate(getContext()).readRecords(req, new Continuation<ReadRecordsResponse<SleepSessionRecord>>() {
                @Override
                public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                @SuppressWarnings("unchecked")
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        Throwable err = ((kotlin.Result.Failure) result).exception;
                        String m = err != null ? String.valueOf(err.getMessage()).toLowerCase() : "";
                        call.resolve(new JSObject().put("available", false)
                            .put("permMissing", m.contains("security") || m.contains("permission")));
                        return;
                    }
                    ReadRecordsResponse<SleepSessionRecord> resp = (ReadRecordsResponse<SleepSessionRecord>) result;
                    JSArray sessions = new JSArray();
                    if (resp != null && resp.getRecords() != null) {
                        for (SleepSessionRecord r : resp.getRecords()) {
                            JSArray stages = new JSArray();
                            if (r.getStages() != null) {
                                for (SleepSessionRecord.Stage s : r.getStages()) {
                                    stages.put(new JSObject().put("s", s.getStartTime().toEpochMilli())
                                        .put("e", s.getEndTime().toEpochMilli()).put("t", s.getStage()));
                                }
                            }
                            JSObject o = new JSObject();
                            o.put("start", r.getStartTime().toEpochMilli());
                            o.put("end", r.getEndTime().toEpochMilli());
                            o.put("origin", r.getMetadata() != null && r.getMetadata().getDataOrigin() != null
                                ? r.getMetadata().getDataOrigin().getPackageName() : "");
                            o.put("stages", stages);
                            sessions.put(o);
                        }
                    }
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("sessions", sessions);
                    call.resolve(ret);
                }
            });
        } catch (Exception e) {
            call.resolve(new JSObject().put("available", false));
        }
    }

    // ---------- A tapped supplement reminder ----------
    @PluginMethod
    public void getSupplementTap(PluginCall call) {
        JSObject o = new JSObject();
        android.content.Intent it = getActivity() != null ? getActivity().getIntent() : null;
        if (it != null && it.hasExtra("gymy_supp_name")) {
            o.put("name", it.getStringExtra("gymy_supp_name"));
            o.put("dose", it.getStringExtra("gymy_supp_dose"));
            o.put("time", it.getStringExtra("gymy_supp_time"));
            it.removeExtra("gymy_supp_name");
        }
        if (it != null && it.hasExtra("gymy_open")) {
            o.put("open", it.getStringExtra("gymy_open"));
            it.removeExtra("gymy_open");
        }
        call.resolve(o);
    }

    // ---------- Weight from any smart scale that writes to Health Connect ----------
    @PluginMethod
    public void getWeight(PluginCall call) {
        try {
            if (HealthConnectClient.getSdkStatus(getContext()) != HealthConnectClient.SDK_AVAILABLE) {
                call.resolve(new JSObject().put("available", false));
                return;
            }
            int days = call.getInt("days", 3650);
            Instant now = Instant.now();
            ReadRecordsRequest<androidx.health.connect.client.records.WeightRecord> req = new ReadRecordsRequest<>(
                JvmClassMappingKt.getKotlinClass(androidx.health.connect.client.records.WeightRecord.class),
                TimeRangeFilter.between(now.minusSeconds(86400L * days), now),
                Collections.emptySet(), false, 1000, null);
            HealthConnectClient.getOrCreate(getContext()).readRecords(req, new Continuation<ReadRecordsResponse<androidx.health.connect.client.records.WeightRecord>>() {
                @Override
                public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
                @Override
                @SuppressWarnings("unchecked")
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        Throwable err = ((kotlin.Result.Failure) result).exception;
                        String m = err != null ? String.valueOf(err).toLowerCase() : "";
                        call.resolve(new JSObject().put("available", false)
                            .put("permMissing", m.contains("security") || m.contains("permission")));
                        return;
                    }
                    ReadRecordsResponse<androidx.health.connect.client.records.WeightRecord> resp =
                        (ReadRecordsResponse<androidx.health.connect.client.records.WeightRecord>) result;
                    JSArray out = new JSArray();
                    if (resp != null && resp.getRecords() != null) {
                        for (androidx.health.connect.client.records.WeightRecord r : resp.getRecords()) {
                            double kg = kilograms(r.getWeight());
                            if (kg <= 0) continue;
                            JSObject o = new JSObject();
                            o.put("t", r.getTime().toEpochMilli());
                            o.put("kg", kg);
                            o.put("origin", r.getMetadata() != null && r.getMetadata().getDataOrigin() != null
                                ? r.getMetadata().getDataOrigin().getPackageName() : "");
                            out.put(o);
                        }
                    }
                    call.resolve(new JSObject().put("available", true).put("records", out));
                }
            });
        } catch (Exception e) {
            call.resolve(new JSObject().put("available", false));
        }
    }

    // the unit getter has a different name between library versions
    private static double kilograms(Object mass) {
        for (String name : new String[]{"getKilograms", "getInKilograms"}) {
            try { return ((Number) mass.getClass().getMethod(name).invoke(mass)).doubleValue(); } catch (Exception ignored) {}
        }
        return 0;
    }

    // ---------- Outdoor walk (GPS route) ----------
    private boolean hasFineLocation() {
        return Build.VERSION.SDK_INT < 23 || getContext().checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @PluginMethod
    public void walkStatus(PluginCall call) {
        JSObject ret = new JSObject();
        boolean gps = false;
        try {
            android.location.LocationManager lm = (android.location.LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
            gps = lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER);
        } catch (Exception ignored) {}
        ret.put("granted", hasFineLocation());
        ret.put("gps", gps);
        call.resolve(ret);
    }

    @PluginMethod
    public void walkRequestPermission(PluginCall call) {
        if (!hasFineLocation() && Build.VERSION.SDK_INT >= 23 && getActivity() != null) {
            getActivity().requestPermissions(new String[]{
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 7312);
        }
        JSObject ret = new JSObject();
        ret.put("granted", hasFineLocation());
        call.resolve(ret);
    }

    @PluginMethod
    public void walkOpenLocationSettings(PluginCall call) {
        try {
            Intent it = new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(it);
        } catch (Exception ignored) {}
        call.resolve();
    }

    private void sendWalk(PluginCall call, String action, boolean reset, boolean foreground) {
        JSObject ret = new JSObject();
        try {
            Intent it = new Intent(getContext(), GymyWalkService.class);
            it.setAction(action);
            it.putExtra("reset", reset);
            if (foreground && Build.VERSION.SDK_INT >= 26) getContext().startForegroundService(it);
            else getContext().startService(it);
            ret.put("ok", true);
        } catch (Exception e) {
            ret.put("ok", false);
            ret.put("error", String.valueOf(e.getMessage()));
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void walkStart(PluginCall call) {
        if (!hasFineLocation()) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            ret.put("error", "no_permission");
            call.resolve(ret);
            return;
        }
        Boolean reset = call.getBoolean("reset", false);
        sendWalk(call, GymyWalkService.ACTION_START, reset != null && reset, true);
    }

    @PluginMethod
    public void walkPause(PluginCall call) { sendWalk(call, GymyWalkService.ACTION_PAUSE, false, false); }

    @PluginMethod
    public void walkResume(PluginCall call) { sendWalk(call, GymyWalkService.ACTION_RESUME, false, true); }

    @PluginMethod
    public void walkStop(PluginCall call) { sendWalk(call, GymyWalkService.ACTION_STOP, false, false); }

    @PluginMethod
    public void walkGetTrack(PluginCall call) {
        int from = call.getInt("from", 0);
        JSArray arr = new JSArray();
        int total = 0;
        File f = new File(getContext().getFilesDir(), GymyWalkService.TRACK_FILE);
        if (f.exists()) {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (total >= from) arr.put(line);
                    total++;
                }
            } catch (Exception ignored) {}
        }
        JSObject ret = new JSObject();
        ret.put("lines", arr);
        ret.put("total", total);
        call.resolve(ret);
    }

    @PluginMethod
    public void startHrService(PluginCall call) {
        try {
            int bpm = call.getInt("bpm", 0);
            String devName = call.getString("deviceName", "");
            String devAddr = call.getString("deviceAddress", call.getString("deviceId", ""));
            Intent it = new Intent(getContext(), GymyHrService.class);
            it.setAction(GymyHrService.ACTION_START);
            it.putExtra(GymyHrService.EXTRA_BPM, bpm);
            String wTitle = call.getString("workoutTitle", "");
            if (wTitle != null && !wTitle.isEmpty()) it.putExtra(GymyHrService.EXTRA_WORKOUT_TITLE, wTitle);
            Long startMs = call.getLong("startEpochMs", 0L);
            if (startMs != null && startMs > 0L) it.putExtra(GymyHrService.EXTRA_START_MS, startMs.longValue());
            Boolean resetSess = call.getBoolean("resetSession", false);
            if (resetSess != null && resetSess.booleanValue()) it.putExtra(GymyHrService.EXTRA_RESET_SESSION, true);
            int wKcal = call.getInt("kcal", -1);
            if (wKcal >= 0) it.putExtra(GymyHrService.EXTRA_KCAL, wKcal);
            it.putExtra(GymyHrService.EXTRA_NAME, devName != null ? devName : "");
            it.putExtra(GymyHrService.EXTRA_ADDR, devAddr != null ? devAddr : "");
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                getContext().startForegroundService(it);
            } else {
                getContext().startService(it);
            }
            JSObject ret = new JSObject();
            ret.put("started", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("started", false);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    /* ---- Auto-Pilot ---- */
    @PluginMethod
    public void pilotSend(PluginCall call) {
        try {
            Intent it = new Intent(getContext(), GymyPilotService.class);
            it.setAction(call.getString("cmd", "done"));
            String steps = call.getString("steps", null);
            if (steps != null) it.putExtra("steps", steps);
            it.putExtra("voice", Boolean.TRUE.equals(call.getBoolean("voice", true)));
            it.putExtra("vib", Boolean.TRUE.equals(call.getBoolean("vib", true)));
            it.putExtra("countdown", Boolean.TRUE.equals(call.getBoolean("countdown", true)));
            if (android.os.Build.VERSION.SDK_INT >= 26) getContext().startForegroundService(it);
            else getContext().startService(it);
            call.resolve(new JSObject());
        } catch (Exception e) {
            call.reject(String.valueOf(e.getMessage()));
        }
    }

    @PluginMethod
    public void pilotState(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("state", getContext().getSharedPreferences(GymyPilotService.PREFS, android.content.Context.MODE_PRIVATE).getString("state", ""));
        call.resolve(ret);
    }

    @PluginMethod
    public void getHrLog(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            File f = new File(getContext().getFilesDir(), "hr_link_log.txt");
            String all = f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8") : "";
            ret.put("log", all.length() > 6000 ? all.substring(all.length() - 6000) : all);
        } catch (Exception e) { ret.put("log", ""); }
        call.resolve(ret);
    }

    @PluginMethod
    public void getLiveHrState(PluginCall call) {
        boolean conn = ipcConn;
        int bpm = ipcBpm;
        String name = ipcName;
        String addr = ipcAddr;
        long ts = ipcTs;
        if (GymyHrService.lastUpdateMs >= ts && GymyHrService.lastUpdateMs > 0L) {
            conn = GymyHrService.isConnected;
            bpm = GymyHrService.latestBpm;
            if (GymyHrService.latestDeviceName != null) name = GymyHrService.latestDeviceName;
            if (GymyHrService.latestDeviceAddress != null) addr = GymyHrService.latestDeviceAddress;
            ts = GymyHrService.lastUpdateMs;
        }
        try {
            File f = new File(getContext().getFilesDir(), "hr_live_state.json");
            if (f.exists() && f.length() > 2 && f.length() < 4096) {
                FileInputStream fis = new FileInputStream(f);
                byte[] buf = new byte[(int) f.length()];
                int n = fis.read(buf);
                fis.close();
                if (n > 0) {
                    JSONObject obj = new JSONObject(new String(buf, 0, n, "UTF-8"));
                    long fTs = obj.optLong("ts", 0L);
                    if (fTs >= ts) {
                        conn = obj.optBoolean("connected", conn);
                        bpm = obj.optInt("bpm", bpm);
                        name = obj.optString("name", name);
                        addr = obj.optString("addr", addr);
                        ts = fTs;
                    }
                }
            }
        } catch (Exception ignored) {}
        if (ipcTs == 0L) {
            try {
                Intent ping = new Intent(getContext(), GymyHrService.class);
                ping.setAction(GymyHrService.ACTION_PING);
                getContext().startService(ping);
            } catch (Exception ignored) {}
        }
        try {
            SharedPreferences prefs = getContext().getSharedPreferences("gymy_hr_fg_prefs", Context.MODE_PRIVATE);
            long pTs = prefs.getLong("live_ts", 0L);
            if (pTs >= ts) {
                conn = prefs.getBoolean("live_conn", conn);
                bpm = prefs.getInt("live_bpm", bpm);
                name = prefs.getString("live_name", name);
                addr = prefs.getString("live_addr", addr);
                ts = pTs;
            }
        } catch (Exception ignored) {}
        JSObject ret = new JSObject();
        ret.put("connected", conn);
        ret.put("bpm", bpm);
        ret.put("deviceName", name != null ? name : "");
        ret.put("deviceAddress", addr != null ? addr : "");
        ret.put("lastUpdateMs", ts);
        ret.put("ts", ts);
        call.resolve(ret);
    }

    @PluginMethod
    public void getWorkoutHrSession(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("startMs", 0L);
        ret.put("sum", 0L);
        ret.put("count", 0);
        ret.put("avg", 0);
        ret.put("min", 0);
        ret.put("max", 0);
        ret.put("samplesJson", "[]");
        try {
            File f = new File(getContext().getFilesDir(), "hr_workout_session.json");
            if (f.exists() && f.length() > 2 && f.length() < 262144) {
                FileInputStream fis = new FileInputStream(f);
                byte[] buf = new byte[(int) f.length()];
                int n = fis.read(buf);
                fis.close();
                if (n > 0) {
                    JSONObject obj = new JSONObject(new String(buf, 0, n, "UTF-8"));
                    ret.put("startMs", obj.optLong("startMs", 0L));
                    ret.put("sum", obj.optLong("sum", 0L));
                    ret.put("count", obj.optInt("count", 0));
                    ret.put("avg", obj.optInt("avg", 0));
                    ret.put("min", obj.optInt("min", 0));
                    ret.put("max", obj.optInt("max", 0));
                    org.json.JSONArray arr = obj.optJSONArray("samples");
                    ret.put("samplesJson", arr != null ? arr.toString() : "[]");
                }
            }
        } catch (Exception ignored) {}
        call.resolve(ret);
    }

    @PluginMethod
    public void getBatteryStatus(PluginCall call) {
        JSObject ret = new JSObject();
        boolean ignored = true;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
                ignored = (pm != null && pm.isIgnoringBatteryOptimizations(getContext().getPackageName()));
            }
        } catch (Exception ignoredEx) {}
        ret.put("ignored", ignored);
        call.resolve(ret);
    }

    @PluginMethod
    public void requestBatteryExemption(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
                String pkg = getContext().getPackageName();
                if (pm != null && pm.isIgnoringBatteryOptimizations(pkg)) {
                    ret.put("ignored", true);
                    ret.put("opened", false);
                    call.resolve(ret);
                    return;
                }
                Intent it = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                it.setData(Uri.parse("package:" + pkg));
                try {
                    if (getActivity() != null) {
                        getActivity().startActivity(it);
                    } else {
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        getContext().startActivity(it);
                    }
                    ret.put("ignored", false);
                    ret.put("opened", true);
                    call.resolve(ret);
                    return;
                } catch (Exception e1) {
                    Intent fb = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                    fb.setData(Uri.parse("package:" + pkg));
                    if (getActivity() != null) {
                        getActivity().startActivity(fb);
                    } else {
                        fb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        getContext().startActivity(fb);
                    }
                    ret.put("ignored", false);
                    ret.put("opened", true);
                    ret.put("fallback", true);
                    call.resolve(ret);
                    return;
                }
            }
            ret.put("ignored", true);
            ret.put("opened", false);
            call.resolve(ret);
        } catch (Exception e) {
            ret.put("ignored", false);
            ret.put("opened", false);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void openAppSettings(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            String pkg = getContext().getPackageName();
            Intent it = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            it.setData(Uri.parse("package:" + pkg));
            if (getActivity() != null) {
                getActivity().startActivity(it);
            } else {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(it);
            }
            ret.put("opened", true);
        } catch (Exception e) {
            ret.put("opened", false);
            ret.put("error", String.valueOf(e.getMessage()));
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void updateHrService(PluginCall call) {
        try {
            int bpm = call.getInt("bpm", 0);
            String devName = call.getString("deviceName", "");
            Intent it = new Intent(getContext(), GymyHrService.class);
            it.setAction(GymyHrService.ACTION_UPDATE);
            it.putExtra(GymyHrService.EXTRA_BPM, bpm);
            String wTitle = call.getString("workoutTitle", "");
            if (wTitle != null && !wTitle.isEmpty()) it.putExtra(GymyHrService.EXTRA_WORKOUT_TITLE, wTitle);
            Long startMs = call.getLong("startEpochMs", 0L);
            if (startMs != null && startMs > 0L) it.putExtra(GymyHrService.EXTRA_START_MS, startMs.longValue());
            Boolean resetSess = call.getBoolean("resetSession", false);
            if (resetSess != null && resetSess.booleanValue()) it.putExtra(GymyHrService.EXTRA_RESET_SESSION, true);
            int wKcal = call.getInt("kcal", -1);
            if (wKcal >= 0) it.putExtra(GymyHrService.EXTRA_KCAL, wKcal);
            it.putExtra(GymyHrService.EXTRA_NAME, devName != null ? devName : "");
            getContext().startService(it);
            JSObject ret = new JSObject();
            ret.put("updated", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("updated", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void stopHrService(PluginCall call) {
        try {
            Intent it = new Intent(getContext(), GymyHrService.class);
            it.setAction(GymyHrService.ACTION_STOP);
            getContext().startService(it);
            JSObject ret = new JSObject();
            ret.put("stopped", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("stopped", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void vibrate(PluginCall call) {
        try {
            // 1. Hardware haptic bypassing silent/global setting on Android/Samsung
            if (getBridge() != null && getBridge().getActivity() != null) {
                getBridge().getActivity().runOnUiThread(() -> {
                    try {
                        android.view.View v = getBridge().getWebView();
                        if (v != null) {
                            v.setHapticFeedbackEnabled(true);
                            v.performHapticFeedback(
                                android.view.HapticFeedbackConstants.LONG_PRESS,
                                android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING |
                                android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                            );
                        }
                    } catch (Exception ignored) {}
                });
            }
            // 2. Direct Vibrator service waveform (double pulse)
            android.content.Context ctx = getContext();
            android.os.Vibrator vib = null;
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.os.VibratorManager vm = (android.os.VibratorManager) ctx.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) vib = vm.getDefaultVibrator();
            } else {
                vib = (android.os.Vibrator) ctx.getSystemService(android.content.Context.VIBRATOR_SERVICE);
            }
            if (vib != null && vib.hasVibrator()) {
                long[] pattern = new long[]{0, 70, 55, 110};
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    android.os.VibrationAttributes attrs = new android.os.VibrationAttributes.Builder()
                        .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                        .build();
                    vib.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1), attrs);
                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                    vib.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1), aa);
                } else {
                    vib.vibrate(pattern, -1);
                }
                JSObject ret = new JSObject();
                ret.put("vibrated", true);
                call.resolve(ret);
                return;
            }
            JSObject ret = new JSObject();
            ret.put("vibrated", false);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("vibrated", false);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void exitApp(PluginCall call) {
        try {
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    try { getActivity().finish(); } catch (Exception ignored) {}
                });
            }
            JSObject ret = new JSObject();
            ret.put("ok", true);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void scheduleWeekReminder(PluginCall call) {
        GymyHrService.scheduleWeekReminder(getContext());
        GymyHrService.scheduleDaySummary(getContext());
        call.resolve();
    }

    // ---------- supplements taken / morning answer given from outside the app ----------
    @PluginMethod
    public void reminderState(PluginCall call) {
        android.content.SharedPreferences p = GymyReminders.prefs(getContext());
        JSObject o = new JSObject();
        com.getcapacitor.JSArray t = new com.getcapacitor.JSArray();
        for (String x : p.getStringSet("taken", new java.util.HashSet<String>())) t.put(x);
        o.put("taken", t);
        com.getcapacitor.JSArray k = new com.getcapacitor.JSArray();
        for (String x : p.getStringSet("skipped", new java.util.HashSet<String>())) k.put(x);
        o.put("skipped", k);
        o.put("checkinDate", p.getString("c_date", ""));
        o.put("checkin", p.getString("c_value", ""));
        o.put("overlay", Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(getContext()));
        o.put("wakeSupported", Build.VERSION.SDK_INT >= 34);
        o.put("wakeAllowed", GymyReminders.canReadInBackground(getContext()));
        call.resolve(o);
    }

    @PluginMethod
    public void setCheckin(PluginCall call) {
        GymyReminders.prefs(getContext()).edit().putString("c_date", call.getString("date", "")).putString("c_value", call.getString("value", "")).apply();
        ((android.app.NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE)).cancel(880002);
        call.resolve();
    }

    @PluginMethod
    public void wakeRequest(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 34 && getActivity() != null)
            getActivity().requestPermissions(new String[]{"android.permission.health.READ_SLEEP", "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"}, 7314);
        call.resolve();
    }

    @PluginMethod
    public void scheduleMorningCheckin(PluginCall call) {
        GymyReminders.scheduleMorning(getContext(), call.getInt("hour", 7), call.getInt("minute", 30), call.getString("name", ""));
        call.resolve();
    }

    // ---------- the 3, 2, 1 and the end-of-rest sound, on the media volume ----------
    @PluginMethod
    public void beep(PluginCall call) {
        final boolean end = Boolean.TRUE.equals(call.getBoolean("end", false));
        try {
            final android.media.ToneGenerator g = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100);
            g.startTone(end ? android.media.ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD : android.media.ToneGenerator.TONE_PROP_BEEP, end ? 1200 : 180);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(g::release, end ? 1600 : 500);
        } catch (Exception ignored) {}
        call.resolve();
    }

    @PluginMethod
    public void hrBackground(PluginCall call) {
        try {
            Boolean hidden = call.getBoolean("hidden", false);
            Intent it = new Intent(getContext(), GymyHrService.class);
            it.setAction(hidden != null && hidden ? GymyHrService.ACTION_BACKGROUND : GymyHrService.ACTION_FOREGROUND);
            getContext().startService(it);
        } catch (Exception ignored) {}
        call.resolve();
    }

    @PluginMethod
    public void syncMealReminders(PluginCall call) {
        try {
            GymyReminders.syncMeals(getContext(), call.getString("json", "[]"));
            call.resolve();
        } catch (Exception e) { call.reject("meal reminders failed"); }
    }

    @PluginMethod
    public void setQuiet(PluginCall call) {
        GymyReminders.setQuiet(getContext(), call.getString("json", "[]"));
        call.resolve();
    }

    @PluginMethod
    public void syncSupplementReminders(PluginCall call) {
        try {
            Context ctx = getContext();
            String json = call.getString("remindersJson", "[]");
            SharedPreferences sp = ctx.getSharedPreferences("gymy_supp_prefs", Context.MODE_PRIVATE);
            sp.edit().putString("reminders_json", json).apply();

            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            if (am != null) {
                for (int i = 0; i < 50; i++) {
                    Intent cancelIt = new Intent(ctx, GymyHrService.class);
                    cancelIt.setAction(GymyHrService.ACTION_SUPP_REMINDER);
                    PendingIntent pi = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                        ? PendingIntent.getForegroundService(ctx, 8100 + i, cancelIt, pFlags)
                        : PendingIntent.getService(ctx, 8100 + i, cancelIt, pFlags);
                    if (pi != null) am.cancel(pi);
                }
            }

            JSONArray arr = new JSONArray(json != null ? json : "[]");
            int scheduled = 0;
            int limit = Math.min(arr.length(), 50);
            // names whose doses up to now are all closed (taken or "not today"): silence their pop-ups and snoozes
            java.util.Set<String> closed = new java.util.HashSet<>(), open = new java.util.HashSet<>();
            String dayNow = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
            String timeNow = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date());
            android.app.NotificationManager shade = (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            for (int i = 0; i < limit; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String name = obj.optString("name", "").trim(), time = obj.optString("time", "").trim();
                if (time.length() == 4) time = "0" + time;
                if (obj.optString("takenDate", "").equals(dayNow)) {
                    closed.add(name);
                    if (shade != null) shade.cancel(52000 + ((8100 + i) % 500));
                } else if (time.compareTo(timeNow) <= 0) open.add(name);
            }
            closed.removeAll(open);
            GymyReminders.setAppDone(ctx, closed);
            for (int i = 0; i < limit; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String name = obj.optString("name", "").trim();
                String dose = obj.optString("dose", "").trim();
                String time = obj.optString("time", "").trim();
                if (!name.isEmpty() && time.contains(":")) {
                    // already marked as taken today: next reminder is tomorrow
                    boolean takenToday = obj.optString("takenDate", "").equals(new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date()));
                    GymyHrService.scheduleOneSuppAlarm(ctx, 8100 + i, name, dose, time, takenToday, obj.optString("from", ""), obj.optString("until", ""));
                    scheduled++;
                }
            }
            JSObject ret = new JSObject();
            ret.put("ok", true);
            ret.put("scheduled", scheduled);
            call.resolve(ret);
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            ret.put("error", String.valueOf(e.getMessage()));
            call.resolve(ret);
        }
    }

    // ---- Voice input: record here, Gemini transcribes in the app ----
    private android.media.MediaRecorder recorder;
    private File recordFile;

    @PluginMethod
    public void startRecording(final PluginCall call) {
        if (getContext().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            getActivity().requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 7311);
            call.reject("אשר הרשאת מיקרופון ולחץ שוב");
            return;
        }
        releaseRecorder();
        try {
            recordFile = new File(getContext().getCacheDir(), "gymy_voice.aac");
            recorder = new android.media.MediaRecorder();
            recorder.setAudioSource(android.media.MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.AAC_ADTS);
            recorder.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(16000);
            recorder.setAudioEncodingBitRate(32000);
            recorder.setOutputFile(recordFile.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            call.resolve();
        } catch (Exception e) {
            releaseRecorder();
            call.reject("ההקלטה לא התחילה: " + e.getMessage());
        }
    }

    @PluginMethod
    public void stopRecording(final PluginCall call) {
        if (recorder == null) {
            call.reject("אין הקלטה פעילה");
            return;
        }
        try {
            recorder.stop();
            releaseRecorder();
            byte[] bytes = new byte[(int) recordFile.length()];
            try (java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(recordFile))) {
                in.readFully(bytes);
            }
            JSObject o = new JSObject();
            o.put("mime", "audio/aac");
            o.put("base64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
            call.resolve(o);
        } catch (Exception e) {
            releaseRecorder();
            call.reject("ההקלטה קצרה מדי, נסה שוב");
        } finally {
            if (recordFile != null) recordFile.delete();
        }
    }

    private void releaseRecorder() {
        if (recorder != null) { recorder.release(); recorder = null; }
    }
}
