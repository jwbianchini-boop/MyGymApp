package com.gymy.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Home screen widget. The app draws the picture; this shows it and handles taps. */
public class GymyWidget extends AppWidgetProvider {
    public static final String PREFS = "gymy_widget";
    public static final String EXTRA_ACTION = "gy_action";

    public static File imageFile(Context c) {
        return new File(c.getFilesDir(), "gymy_widget.png");
    }

    public static File fullImageFile(Context c) {
        return new File(c.getFilesDir(), "gymy_widget_full.png");
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager am, int id, Bundle options) {
        render(c, am, id);
    }

    public static void refresh(Context c) {
        AppWidgetManager am = AppWidgetManager.getInstance(c);
        int[] ids = am.getAppWidgetIds(new ComponentName(c, GymyWidget.class));
        for (int id : ids) render(c, am, id);
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager am, int[] ids) {
        for (int id : ids) render(c, am, id);
    }

    private static void render(Context c, AppWidgetManager am, int id) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.gy_widget);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        String drawn = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("date", "");
        Bitmap bmp = today.equals(drawn) ? BitmapFactory.decodeFile(pick(c, am, id).getAbsolutePath()) : null;
        if (bmp != null) {
            v.setImageViewBitmap(R.id.gyw_img, bmp);
            v.setViewVisibility(R.id.gyw_msg, View.GONE);
        } else {
            // yesterday's numbers are never shown as today's
            v.setViewVisibility(R.id.gyw_msg, View.VISIBLE);
        }
        v.setOnClickPendingIntent(R.id.gyw_msg, open(c, 1, "home"));
        v.setOnClickPendingIntent(R.id.gyw_top, open(c, 2, "insight"));
        v.setOnClickPendingIntent(R.id.gyw_mid, open(c, 3, "home"));
        v.setOnClickPendingIntent(R.id.gyw_steps, open(c, 4, "steps"));
        v.setOnClickPendingIntent(R.id.gyw_meal, open(c, 5, "meal"));
        v.setOnClickPendingIntent(R.id.gyw_workout, open(c, 6, "workout"));
        am.updateAppWidget(id, v);
    }

    /** Each size has its own picture, so nothing gets stretched. */
    private static File pick(Context c, AppWidgetManager am, int id) {
        int h = am.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        File full = fullImageFile(c);
        return h >= 270 && full.exists() ? full : imageFile(c);
    }

    private static PendingIntent open(Context c, int code, String action) {
        Intent i = new Intent(c, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(EXTRA_ACTION, action);
        return PendingIntent.getActivity(c, 7400 + code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
