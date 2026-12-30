package com.gymy.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import com.getcapacitor.Bridge;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/* quiet update: new screens are downloaded on open and used from the next open; native code still needs an install */
public class GymyUpdate {
    private static final String BASE = "https://raw.githubusercontent.com/jwbianchini-boop/MyGymApp/main/";

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("gy_ota", Context.MODE_PRIVATE); }

    private static long number(InputStream in) {
        try { return Long.parseLong(new String(read(in), "UTF-8").trim()); } catch (Exception e) { return 0; }
    }

    private static byte[] read(InputStream in) throws Exception {
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[65536];
            for (int n; (n = s.read(b)) > 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(8000);
        h.setReadTimeout(30000);
        h.setUseCaches(false);
        if (h.getResponseCode() != 200) throw new Exception("http");
        return read(h.getInputStream());
    }

    private static long installed(Context c) {
        try { return number(c.getAssets().open("public/version.txt")); } catch (Exception e) { return 0; }
    }

    private static long stored(File dir) {
        try { return number(new FileInputStream(new File(dir, "version.txt"))); } catch (Exception e) { return 0; }
    }

    private static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    private static void copy(AssetManager a, String from, File to) throws Exception {
        String[] kids = a.list(from);
        if (kids != null && kids.length > 0) {
            to.mkdirs();
            for (String k : kids) copy(a, from + "/" + k, new File(to, k));
            return;
        }
        try (InputStream in = a.open(from); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        }
    }

    private static void write(File f, byte[] data) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) { out.write(data); }
    }

    static void start(final Context c, final Bridge bridge) {
        final File live = new File(c.getFilesDir(), "gyweb"), next = new File(c.getFilesDir(), "gyweb_next");
        final long apk = installed(c);
        try {
            /* a downloaded version that is ready replaces the previous one before the screen uses it */
            if (stored(next) > apk) { delete(live); next.renameTo(live); prefs(c).edit().putInt("tries", 0).apply(); }
            if (live.exists()) {
                int tries = prefs(c).getInt("tries", 0);
                /* older than the installed app, or it failed to come up twice: go back to what was installed */
                if (stored(live) <= apk || tries >= 2) {
                    if (tries >= 2) prefs(c).edit().putLong("bad", stored(live)).apply();
                    delete(live);
                } else {
                    prefs(c).edit().putInt("tries", tries + 1).apply();
                    bridge.setServerBasePath(live.getAbsolutePath());
                }
            }
        } catch (Exception ignored) {}
        new Thread(() -> {
            try {
                long remote = Long.parseLong(new String(get(BASE + "ota.txt?t=" + System.currentTimeMillis()), "UTF-8").trim());
                if (remote <= Math.max(apk, stored(live)) || remote == prefs(c).getLong("bad", -1)) return;
                byte[] page = get(BASE + "index.html?t=" + remote);
                String tail = new String(page, Math.max(0, page.length - 200), Math.min(200, page.length), "UTF-8");
                if (page.length < 500000 || !tail.contains("</html>")) return;
                delete(next);
                copy(c.getAssets(), "public", next);
                write(new File(next, "index.html"), page);
                write(new File(next, "version.txt"), String.valueOf(remote).getBytes("UTF-8"));
            } catch (Exception e) { delete(next); }
        }).start();
    }

    static void ok(Context c) { prefs(c).edit().putInt("tries", 0).apply(); }
}
