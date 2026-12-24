package com.gymy.app;

import android.content.Intent;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.records.StepsRecord;
import androidx.health.connect.client.records.metadata.DataOrigin;
import androidx.health.connect.client.request.AggregateRequest;
import androidx.health.connect.client.aggregate.AggregationResult;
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
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;

@CapacitorPlugin(name = "GymyHealth")
public class GymyHealthPlugin extends Plugin {

    private boolean isPhoneOrigin(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        // On Android 14-16 Health Connect, the phone's built-in step counter (e.g. Zz1)
        // often uses an anonymized ID hash rather than com.sec.android.app.shealth.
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

            // Always inspect real contributing DataOrigins first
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
}
