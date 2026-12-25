package com.gymy.app;

import android.content.Intent;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.aggregate.AggregationResult;
import androidx.health.connect.client.records.HeartRateRecord;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.JvmClassMappingKt;

@CapacitorPlugin(name = "GymyHealth")
public class GymyHealthPlugin extends Plugin {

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
                getContext().startActivity(specific);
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
                true,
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
                    JSObject ret = new JSObject();
                    ret.put("available", true);
                    ret.put("status", "ok");
                    ret.put("count", count);
                    ret.put("min", count > 0 ? min : 0);
                    ret.put("max", count > 0 ? max : 0);
                    ret.put("avg", count > 0 ? Math.round((double) sum / count) : 0);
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

    @PluginMethod
    public void startHrService(PluginCall call) {
        try {
            int bpm = call.getInt("bpm", 0);
            String devName = call.getString("deviceName", "");
            String devAddr = call.getString("deviceAddress", call.getString("deviceId", ""));
            Intent it = new Intent(getContext(), GymyHrService.class);
            it.setAction(GymyHrService.ACTION_START);
            it.putExtra(GymyHrService.EXTRA_BPM, bpm);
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

    @PluginMethod
    public void getLiveHrState(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("connected", GymyHrService.isConnected);
        ret.put("bpm", GymyHrService.latestBpm);
        ret.put("deviceName", GymyHrService.latestDeviceName != null ? GymyHrService.latestDeviceName : "");
        ret.put("deviceAddress", GymyHrService.latestDeviceAddress != null ? GymyHrService.latestDeviceAddress : "");
        ret.put("lastUpdateMs", GymyHrService.lastUpdateMs);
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
}
