package com.gymy.app;

import android.content.Intent;
import androidx.health.connect.client.HealthConnectClient;
import androidx.health.connect.client.permission.HealthPermission;
import androidx.health.connect.client.records.StepsRecord;
import androidx.health.connect.client.request.AggregateRequest;
import androidx.health.connect.client.aggregate.AggregationResult;
import androidx.health.connect.client.time.TimeRangeFilter;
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

    @PluginMethod
    public void requestPermissions(PluginCall call) {
        try {
            int status = HealthConnectClient.getSdkStatus(getContext());
            if (status != HealthConnectClient.SDK_AVAILABLE) {
                JSObject ret = new JSObject();
                ret.put("available", false);
                call.resolve(ret);
                return;
            }
            // Open Health Connect permission/app screen so user grants Steps access once
            Intent intent = new Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                getContext().startActivity(intent);
            } catch (Exception ignored) {}
            JSObject ret = new JSObject();
            ret.put("available", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Health Connect error: " + e.getMessage());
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
                call.resolve(ret);
                return;
            }
            HealthConnectClient client = HealthConnectClient.getOrCreate(getContext());
            ZoneId zone = ZoneId.systemDefault();
            Instant startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant();
            Instant now = Instant.now();
            AggregateRequest req = new AggregateRequest(
                Collections.singleton(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(startOfDay, now),
                new HashSet<>()
            );
            client.aggregate(req, new Continuation<AggregationResult>() {
                @Override
                public CoroutineContext getContext() {
                    return EmptyCoroutineContext.INSTANCE;
                }
                @Override
                public void resumeWith(Object result) {
                    if (result instanceof kotlin.Result.Failure) {
                        JSObject ret = new JSObject();
                        ret.put("steps", 0);
                        call.resolve(ret);
                        return;
                    }
                    AggregationResult agg = (AggregationResult) result;
                    Long total = agg.get(StepsRecord.COUNT_TOTAL);
                    JSObject ret = new JSObject();
                    ret.put("steps", total != null ? total.longValue() : 0L);
                    ret.put("available", true);
                    call.resolve(ret);
                }
            });
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("steps", 0);
            call.resolve(ret);
        }
    }
}
