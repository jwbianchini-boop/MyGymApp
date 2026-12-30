package com.gymy.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/* what shows above other apps during a live workout: a small bubble, a quarter screen popup and sparks */
public class GymyOverlay {
    static volatile boolean appVisible = true;
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static TextView bubble;
    private static View card, sparks;
    private static final Runnable dropPopup = new Runnable() { @Override public void run() { closePopup(); } };

    static boolean canDraw(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    private static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    private static WindowManager wm(Context c) { return (WindowManager) c.getSystemService(Context.WINDOW_SERVICE); }

    private static WindowManager.LayoutParams params(int w, int h, int flags) {
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        return new WindowManager.LayoutParams(w, h, type, flags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
    }

    private static GradientDrawable box(Context c, int fill, int line, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radius));
        g.setStroke(dp(c, 2), line);
        return g;
    }

    private static void openApp(Context c) {
        Intent it = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (it == null) return;
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        c.startActivity(it);
    }

    static void bubble(final Context c, final String text, final int accent) {
        ui.post(new Runnable() { @Override public void run() {
            try {
                if (appVisible || !canDraw(c)) { removeBubble(c); return; }
                if (bubble == null) {
                    final TextView t = new TextView(c);
                    t.setTextColor(Color.WHITE);
                    t.setTextSize(13);
                    t.setGravity(Gravity.CENTER);
                    t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    t.setSingleLine(true);
                    t.setPadding(dp(c, 16), 0, dp(c, 16), 0);
                    final WindowManager.LayoutParams p = params(WindowManager.LayoutParams.WRAP_CONTENT, dp(c, 42), 0);
                    p.gravity = Gravity.TOP | Gravity.LEFT;
                    p.x = dp(c, 10);
                    p.y = dp(c, 140);
                    t.setOnTouchListener(new View.OnTouchListener() {
                        float x, y; int sx, sy; boolean moved;
                        @Override public boolean onTouch(View v, MotionEvent e) {
                            if (e.getAction() == MotionEvent.ACTION_DOWN) { x = e.getRawX(); y = e.getRawY(); sx = p.x; sy = p.y; moved = false; }
                            else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                                float dx = e.getRawX() - x, dy = e.getRawY() - y;
                                if (Math.abs(dx) + Math.abs(dy) > dp(c, 8)) moved = true;
                                p.x = sx + Math.round(dx); p.y = sy + Math.round(dy);
                                try { wm(c).updateViewLayout(v, p); } catch (Exception ignored) {}
                            } else if (e.getAction() == MotionEvent.ACTION_UP && !moved) openApp(c);
                            return true;
                        }
                    });
                    wm(c).addView(t, p);
                    bubble = t;
                }
                bubble.setText("●  " + text.replace("\n", "   ·   "));
                bubble.setBackground(box(c, 0xF20B1C2E, accent, 21));
            } catch (Exception ignored) {}
        }});
    }

    private static void removeBubble(Context c) {
        if (bubble != null) { try { wm(c).removeView(bubble); } catch (Exception ignored) {} bubble = null; }
    }

    private static void closePopup() {
        ui.removeCallbacks(dropPopup);
        View a = card, b = sparks;
        card = null; sparks = null;
        for (View v : new View[]{a, b}) if (v != null) { try { wm(v.getContext()).removeView(v); } catch (Exception ignored) {} }
    }

    /* count > 0 turns the popup into a countdown */
    static void popup(final Context c, final String title, final String text, final int accent, final int count) {
        ui.post(new Runnable() { @Override public void run() {
            try {
                closePopup();
                if (appVisible || !canDraw(c)) return;
                LinearLayout l = new LinearLayout(c);
                l.setOrientation(LinearLayout.VERTICAL);
                l.setGravity(Gravity.CENTER);
                l.setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14));
                l.setBackground(box(c, 0xF50E1C36, accent, 22));
                TextView h = line(c, title, 24, accent);
                l.addView(h);
                l.addView(line(c, text, 14, 0xFFF4F7FF));
                if (count > 0) {
                    final TextView n = line(c, String.valueOf(count), 46, Color.WHITE);
                    l.addView(n);
                    final long end = System.currentTimeMillis() + count * 1000L;
                    n.post(new Runnable() { @Override public void run() {
                        long left = Math.max(0, (end - System.currentTimeMillis() + 999) / 1000);
                        n.setText(String.valueOf(left));
                        if (left <= 10) n.setTextColor(0xFFFB7185);
                        if (left > 0 && n.isAttachedToWindow()) n.postDelayed(this, 250);
                    }});
                }
                l.addView(line(c, "נגיעה לסגירה", 11, 0xFF7B8DB5));
                l.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closePopup(); } });
                int screen = c.getResources().getDisplayMetrics().widthPixels;
                WindowManager.LayoutParams p = params(screen - dp(c, 20), WindowManager.LayoutParams.WRAP_CONTENT, 0);
                p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                p.y = dp(c, 24);
                Sparks s = new Sparks(c);
                WindowManager.LayoutParams sp = params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
                sp.alpha = 0.8f; /* Android only lets touches pass through below this */
                wm(c).addView(s, sp);
                sparks = s;
                wm(c).addView(l, p);
                card = l;
                ui.postDelayed(dropPopup, count > 0 ? (count + 3) * 1000L : 15000L);
            } catch (Exception ignored) {}
        }});
    }

    private static TextView line(Context c, String s, int size, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        if (size > 14) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    static void hide(final Context c) {
        ui.post(new Runnable() { @Override public void run() { removeBubble(c); closePopup(); } });
    }

    /* bursts of light lines, about twelve seconds */
    static class Sparks extends View {
        private static final int[] COLORS = {0xFF2DD4BF, 0xFF38BDF8, 0xFFA78BFA, 0xFFFBBF24};
        private final float[][] p = new float[220][6];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final long start = System.currentTimeMillis();
        private long lastBurst = 0;
        private int next = 0;

        Sparks(Context c) { super(c); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeWidth(dp(c, 2)); }

        @Override protected void onDraw(Canvas canvas) {
            long now = System.currentTimeMillis(), age = now - start;
            if (age < 12000 && now - lastBurst > 800 && getWidth() > 0) {
                lastBurst = now;
                float cx = (float) (getWidth() * (0.15 + Math.random() * 0.7)), cy = (float) (getHeight() * (0.15 + Math.random() * 0.45));
                float unit = getResources().getDisplayMetrics().density;
                for (int i = 0; i < 44; i++) {
                    double a = Math.random() * 6.283, v = (2 + Math.random() * 6) * unit;
                    float[] s = p[next++ % p.length];
                    s[0] = cx; s[1] = cy; s[2] = (float) (Math.cos(a) * v); s[3] = (float) (Math.sin(a) * v); s[4] = 1f; s[5] = i % COLORS.length;
                }
            }
            boolean alive = false;
            for (float[] s : p) {
                if (s[4] <= 0) continue;
                alive = true;
                s[0] += s[2]; s[1] += s[3]; s[2] *= 0.95f; s[3] = s[3] * 0.95f + 0.4f; s[4] -= 0.02f;
                paint.setColor(COLORS[(int) s[5]]);
                paint.setAlpha((int) (255 * Math.max(0, s[4])));
                canvas.drawLine(s[0], s[1], s[0] - s[2] * 3, s[1] - s[3] * 3, paint);
            }
            if (alive || age < 12000) postInvalidateOnAnimation();
        }
    }
}
