package com.gymy.app;

import android.content.Intent;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.permission.HealthPermission;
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
import kotlin.reflect.KClass;
import kotlin.jvm.JvmClassMappingKt;

@CapacitorPlugin(name = "GymyHealth")
public class GymyHealthPlugin extends Plugin {

    private Set<DataOrigin> buildOriginFilter(String source) {
        Set<DataOrigin> origins = new HashSet<>();
        if ("phone".equalsIgnoreCase(source)) {
            origins.add(new DataOrigin("com.sec.android.app.shealth"));
        } else if ("band".equalsIgnoreCase(source)) {
            origins.add(new DataOrigin("com.fitbit.FitbitMobile"));
            origins.add(new DataOrigin("com.google.android.apps.fitness"));
            origins.add(new DataOrigin("com.google.android.apps.healthdata"));
            origins.add(new DataOrigin("com.google.android.apps.health"));
        }
        return origins;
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
            // Try opening this app's specific Health Connect permission screen first, then fallback to general HC settings
            boolean opened = false;
            try {
                Intent specific = new Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS");
                specific.putExtra(Intent.EXTRA_PACKAGE_NAME, getContext().getPackageName());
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
            final String source = call.getString("source", "phone");
            final Set<DataOrigin> originFilter = buildOriginFilter(source);

            HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            ZoneId zone = ZoneId.systemDefault();
            Instant startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant();
            Instant now = Instant.now();
            AggregateRequest req = new AggregateRequest(
                Collections.singleton(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(startOfDay, now),
                originFilter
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
                        ret.put("available", true);
                        ret.put("status", msg.toLowerCase().contains("security") || msg.toLowerCase().contains("permission") ? "permission_missing" : "error");
                        ret.put("error", msg);
                        call.resolve(ret);
                        return;
                    }
                    AggregationResult agg = (AggregationResult) result;
                    Long total = agg.get(StepsRecord.COUNT_TOTAL);
                    JSArray usedOrigins = new JSArray();
                    try {
                        Set<DataOrigin> ds = agg.getDataOrigins();
                        if (ds != null) {
                            for (DataOrigin d : ds) {
                                usedOrigins.put(d.getPackageName());
                            }
                        }
                    } catch (Exception ignored) {}
                    JSObject ret = new JSObject();
                    ret.put("steps", total != null ? total.longValue() : 0L);
                    ret.put("source", source);
                    ret.put("origins", usedOrigins);
                    ret.put("available", true);
                    ret.put("status", "ok");
                    call.resolve(ret);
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
