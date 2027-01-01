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

/* what shows above other apps during a live workout: a floating copy of the notification, a quarter screen popup and sparks */
public class GymyOverlay {
    static volatile boolean appVisible = true;
    private static final Handler ui = new Handler(Looper.getMainLooper());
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

    private static android.widget.FrameLayout panel;
    private static boolean folded = false;
    private static boolean tunes = false;
    private static android.widget.RemoteViews shown;
    private static float alpha = 1f;
    private static boolean autoFold = false;
    private static long touched = 0L;

    /* see-through level, and folding by itself when he watches a video */
    static void style(int percent, boolean fold) {
        alpha = Math.max(0.4f, Math.min(1f, percent / 100f));
        autoFold = fold;
    }

    /* the floating window: the same view as the notification, draggable, with working buttons */
    static int heart = 0xFFFFFFFF;

    static void panel(final Context c, final android.widget.RemoteViews rv, final CharSequence pill) {
        ui.post(new Runnable() { @Override public void run() {
            try {
                if (appVisible || pilotView != null || !canDraw(c)) { removeBubble(c); return; }
                if (panel == null) {
                    final WindowManager.LayoutParams p = params(dp(c, 330), WindowManager.LayoutParams.WRAP_CONTENT, 0);
                    touched = System.currentTimeMillis();
                    p.gravity = Gravity.TOP | Gravity.LEFT;
                    p.x = dp(c, 14);
                    p.y = dp(c, 110);
                    panel = new android.widget.FrameLayout(c) {
                        float x, y; int sx, sy;
                        boolean drag(MotionEvent e) {
                            if (e.getAction() == MotionEvent.ACTION_DOWN) { x = e.getRawX(); y = e.getRawY(); sx = p.x; sy = p.y; }
                            else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                                float dx = e.getRawX() - x, dy = e.getRawY() - y;
                                if (Math.abs(dx) + Math.abs(dy) > dp(c, 10)) {
                                    p.x = sx + Math.round(dx); p.y = sy + Math.round(dy);
                                    try { wm(c).updateViewLayout(this, p); } catch (Exception ignored) {}
                                    return true;
                                }
                            }
                            return false;
                        }
                        void snap(MotionEvent e) {
                            if (e.getAction() != MotionEvent.ACTION_UP) return;
                            int free = c.getResources().getDisplayMetrics().widthPixels - getWidth();
                            if (free <= 0) return;
                            p.x = p.x + getWidth() / 2 < c.getResources().getDisplayMetrics().widthPixels / 2 ? 0 : free;
                            try { wm(c).updateViewLayout(this, p); } catch (Exception ignored) {}
                        }
                        @Override public boolean onInterceptTouchEvent(MotionEvent e) { touched = System.currentTimeMillis(); return drag(e); }
                        @Override public boolean onTouchEvent(MotionEvent e) { touched = System.currentTimeMillis(); drag(e); snap(e); return true; }
                    };
                    wm(c).addView(panel, p);
                    shown = null;
                }
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
                if (autoFold && !folded && System.currentTimeMillis() - touched > 7000L) { folded = true; shown = null; }
                lp.width = folded ? WindowManager.LayoutParams.WRAP_CONTENT : Math.min(dp(c, 330), c.getResources().getDisplayMetrics().widthPixels);
                panel.setAlpha(alpha);
                wm(c).updateViewLayout(panel, lp);
                if (folded) {
                    LinearLayout col = panel.getChildCount() == 1 && "pill".equals(panel.getChildAt(0).getTag()) ? (LinearLayout) panel.getChildAt(0) : null;
                    if (col == null) {
                        panel.removeAllViews();
                        col = new LinearLayout(c);
                        col.setTag("pill");
                        col.setOrientation(LinearLayout.VERTICAL);
                        col.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
                        LinearLayout row = new LinearLayout(c);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        TextView beat = label(c, "");
                        beat.setTextSize(22);
                        beat.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        beat.setOnClickListener(v -> { folded = false; shown = null; touched = System.currentTimeMillis(); panel(c, rv, pill); });
                        /* the Spotify button is exactly the size of the heart pill: an icon drawable must not decide it */
                        android.graphics.drawable.Drawable sp = GymyMedia.appIcon(c);
                        final View music;
                        if (sp != null) {
                            android.widget.ImageView icon = new android.widget.ImageView(c);
                            icon.setImageDrawable(sp);
                            icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                            icon.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));
                            music = icon;
                        } else {
                            TextView note = label(c, "\u266B");
                            note.setTextSize(16);
                            note.setPadding(0, 0, 0, 0);
                            note.setBackground(box(c, 0xFF1DB954, 0xFF1ED760, 17));
                            note.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));
                            music = note;
                        }
                        /* the note only opens and closes the buttons; Spotify itself opens by a long press or the arrow */
                        music.setOnClickListener(v -> { tunes = !tunes; touched = System.currentTimeMillis(); panel(c, rv, pill); });
                        music.setOnLongClickListener(v -> { GymyMedia.open(c, false); return true; });
                        row.addView(beat);
                        row.addView(music);
                        col.addView(row);
                        LinearLayout bar = new LinearLayout(c);
                        bar.setOrientation(LinearLayout.VERTICAL);
                        bar.setBackground(box(c, 0xFF000000, 0xFF1DB954, 16));
                        bar.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
                        TextView song = label(c, "");
                        song.setBackground(null);
                        song.setTextSize(13);
                        song.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        song.setSingleLine(true);
                        song.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
                        song.setMarqueeRepeatLimit(-1);
                        song.setSelected(true);
                        bar.addView(song, new LinearLayout.LayoutParams(dp(c, 196), LinearLayout.LayoutParams.WRAP_CONTENT));
                        TextView singer = label(c, "");
                        singer.setBackground(null);
                        singer.setTextSize(11);
                        singer.setTextColor(0xFFB3B3B3);
                        singer.setSingleLine(true);
                        bar.addView(singer, new LinearLayout.LayoutParams(dp(c, 196), LinearLayout.LayoutParams.WRAP_CONTENT));
                        LinearLayout keys = new LinearLayout(c);
                        String[][] k = {{"\u23EE", "prev"}, {"\u23EF", "toggle"}, {"\u23ED", "next"}};
                        for (final String[] one : k) {
                            TextView b = label(c, one[0]);
                            b.setTextSize(17);
                            boolean mid = "toggle".equals(one[1]);
                            b.setBackground(mid ? box(c, 0xFF1DB954, 0xFF1DB954, 20) : null);
                            if (mid) b.setTextColor(Color.BLACK);
                            b.setOnClickListener(v -> { touched = System.currentTimeMillis(); GymyMedia.quiet(c, one[1]); });
                            keys.addView(b, new LinearLayout.LayoutParams(dp(c, 52), dp(c, 38)));
                        }
                        TextView away = label(c, "\u2197");
                        away.setBackground(null);
                        away.setOnClickListener(v -> GymyMedia.open(c, false));
                        keys.addView(away, new LinearLayout.LayoutParams(dp(c, 40), dp(c, 38)));
                        bar.addView(keys);
                        col.addView(bar);
                        panel.addView(col);
                    }
                    TextView live = (TextView) ((LinearLayout) col.getChildAt(0)).getChildAt(0);
                    live.setText(pill);
                    live.setTextColor(heart);
                    LinearLayout bar = (LinearLayout) col.getChildAt(1);
                    bar.setVisibility(tunes ? View.VISIBLE : View.GONE);
                    if (tunes) {
                        TextView song = (TextView) bar.getChildAt(0);
                        String now = GymyMedia.title(c);
                        if (!now.contentEquals(song.getText())) { song.setText(now); ((TextView) bar.getChildAt(1)).setText(GymyMedia.artist(c)); }
                    }
                    return;
                }
                if (shown == rv) return;
                shown = rv;
                panel.removeAllViews();
                View view = rv.apply(c, panel);
                panel.addView(view);
                View inFold = view.findViewById(c.getResources().getIdentifier("gy_fold", "id", c.getPackageName()));
                View inOpen = view.findViewById(c.getResources().getIdentifier("gy_open", "id", c.getPackageName()));
                if (inFold != null && inOpen != null) {
                    /* the cardio strip keeps these two inside its own frame */
                    inFold.setVisibility(View.VISIBLE);
                    inOpen.setVisibility(View.VISIBLE);
                    inFold.setOnClickListener(v -> { folded = true; panel(c, rv, pill); });
                    inOpen.setOnClickListener(v -> openApp(c));
                    return;
                }
                LinearLayout bar = new LinearLayout(c);
                bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
                TextView fold = label(c, "▁"), open = label(c, "⤢");
                fold.setOnClickListener(v -> { folded = true; panel(c, rv, pill); });
                open.setOnClickListener(v -> openApp(c));
                bar.addView(fold);
                bar.addView(open);
                android.widget.FrameLayout.LayoutParams bp = new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
                android.widget.FrameLayout.LayoutParams cp = (android.widget.FrameLayout.LayoutParams) view.getLayoutParams();
                cp.bottomMargin = dp(c, 32);
                panel.addView(bar, bp);
            } catch (Exception ignored) {}
        } });
    }

    /* ---- Auto-Pilot: a card, or a small bubble, each with its own buttons ---- */
    private static LinearLayout pilotView;
    private static boolean pilotSmall = false;
    private static int pilotX = 14, pilotY = 110;

    private static void pilotTap(Context c, String action) {
        Intent i = new Intent(c, GymyPilotService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    private static View spotify(final Context c) {
        android.widget.ImageView v = new android.widget.ImageView(c);
        android.graphics.drawable.Drawable d = GymyMedia.appIcon(c);
        if (d != null) v.setImageDrawable(d); else v.setBackground(box(c, 0xFF1DB954, 0xFF1ED760, 18));
        v.setOnClickListener(x -> GymyMedia.open(c, false));
        return v;
    }

    static void pilotHide(final Context c) {
        ui.post(() -> { if (pilotView != null) { try { wm(c).removeView(pilotView); } catch (Exception ignored) {} pilotView = null; } });
    }

    static void pilot(final Context c, final String state, final String time, final int bpm, final String line, final String set, final boolean paused, final boolean rest, final float left, final String detail) {
        ui.post(new Runnable() { @Override public void run() {
            try {
                if (appVisible || !canDraw(c)) { if (pilotView != null) { try { wm(c).removeView(pilotView); } catch (Exception ignored) {} pilotView = null; } return; }
                removeBubble(c);
                if (pilotView != null && !((pilotSmall ? "small" : "card")).equals(pilotView.getTag())) { try { wm(c).removeView(pilotView); } catch (Exception ignored) {} pilotView = null; }
                if (pilotView == null) build(c);
                String heart = "\u2665 " + (bpm > 0 ? String.valueOf(bpm) : "--");
                if (pilotSmall) {
                    ((TextView) pilotView.findViewWithTag("t")).setText("\u26A1 " + time + "  " + heart + "  " + set);
                } else {
                    ((TextView) pilotView.findViewWithTag("s")).setText("\u26A1 " + state);
                    Dial dial = (Dial) pilotView.findViewWithTag("t");
                    dial.time = time; dial.left = left; dial.color = rest ? 0xFFFBBF24 : 0xFF34D399; dial.invalidate();
                    ((TextView) pilotView.findViewWithTag("h")).setText(heart);
                    ((TextView) pilotView.findViewWithTag("l")).setText(line);
                    ((TextView) pilotView.findViewWithTag("d")).setText(detail);
                    pilotView.findViewWithTag("ok").setVisibility(rest ? View.GONE : View.VISIBLE);
                    ((TextView) pilotView.findViewWithTag("p")).setText(paused ? "\u25B6" : "\u23F8");
                    ((TextView) pilotView.findViewWithTag("p")).setOnClickListener(v -> pilotTap(c, paused ? "resume" : "pause"));
                }
            } catch (Exception ignored) {}
        } });
    }

    private static void build(final Context c) {
        final WindowManager.LayoutParams p = params(pilotSmall ? WindowManager.LayoutParams.WRAP_CONTENT : dp(c, 300), WindowManager.LayoutParams.WRAP_CONTENT, 0);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.x = dp(c, pilotX);
        p.y = dp(c, pilotY);
        final LinearLayout v = new LinearLayout(c) {
            float x, y; int sx, sy; boolean moved;
            @Override public boolean onInterceptTouchEvent(MotionEvent e) { return move(e); }
            @Override public boolean onTouchEvent(MotionEvent e) {
                move(e);
                if (e.getAction() == MotionEvent.ACTION_UP && !moved && pilotSmall) { pilotSmall = false; }
                return true;
            }
            boolean move(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) { x = e.getRawX(); y = e.getRawY(); sx = p.x; sy = p.y; moved = false; }
                else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    float dx = e.getRawX() - x, dy = e.getRawY() - y;
                    if (Math.abs(dx) + Math.abs(dy) > dp(c, 10)) {
                        moved = true;
                        p.x = sx + Math.round(dx); p.y = sy + Math.round(dy);
                        float den = c.getResources().getDisplayMetrics().density;
                        pilotX = Math.round(p.x / den); pilotY = Math.round(p.y / den);
                        try { wm(c).updateViewLayout(this, p); } catch (Exception ignored) {}
                    }
                }
                return moved;
            }
        };
        v.setTag(pilotSmall ? "small" : "card");
        v.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        v.setBackground(box(c, 0xF50B1C2E, 0xFF2DD4BF, pilotSmall ? 24 : 18));
        v.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        if (pilotSmall) {
            v.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = line(c, "", 15, Color.WHITE);
            t.setTag("t");
            t.setPadding(dp(c, 4), dp(c, 4), dp(c, 8), dp(c, 4));
            t.setOnClickListener(x -> pilotSmall = false);
            v.addView(t);
            v.addView(spotify(c), new LinearLayout.LayoutParams(dp(c, 32), dp(c, 32)));
        } else {
            v.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(c);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView s = line(c, "", 13, 0xFF5EEAD4), h = line(c, "", 16, 0xFFF87171);
            Dial t = new Dial(c);
            s.setTag("s"); t.setTag("t"); h.setTag("h");
            top.addView(h, new LinearLayout.LayoutParams(0, -2, 1f));
            top.addView(t, new LinearLayout.LayoutParams(dp(c, 96), dp(c, 96)));
            top.addView(s, new LinearLayout.LayoutParams(0, -2, 1.2f));
            v.addView(top);
            TextView l = line(c, "", 13, 0xFFFBBF24);
            l.setTag("l");
            l.setEllipsize(android.text.TextUtils.TruncateAt.END);
            l.setTextDirection(View.TEXT_DIRECTION_RTL);
            v.addView(l);
            TextView d = line(c, "", 16, Color.WHITE);
            d.setTag("d");
            d.setTextDirection(View.TEXT_DIRECTION_RTL);
            v.addView(d);
            TextView ok = label(c, "\u2713 סיימתי");
            ok.setTag("ok");
            ok.setOnClickListener(x -> pilotTap(c, "done"));
            v.addView(ok, new LinearLayout.LayoutParams(-1, dp(c, 40)));
            LinearLayout keys = new LinearLayout(c);
            keys.setGravity(Gravity.CENTER_VERTICAL);
            TextView pause = label(c, "\u23F8"), skip = label(c, "\u23ED"), less = label(c, "-15"), more = label(c, "+15"), small = label(c, "\u2581"), open = label(c, "\u2922");
            pause.setTag("p");
            skip.setOnClickListener(x -> pilotTap(c, "skip"));
            more.setOnClickListener(x -> pilotTap(c, "add15"));
            less.setOnClickListener(x -> pilotTap(c, "sub15"));
            small.setOnClickListener(x -> pilotSmall = true);
            open.setOnClickListener(x -> openApp(c));
            for (TextView b : new TextView[]{pause, less, more, skip}) b.setPadding(0, 0, 0, 0);
            for (TextView b : new TextView[]{pause, less, more, skip}) keys.addView(b, new LinearLayout.LayoutParams(0, dp(c, 38), 1f));
            keys.addView(spotify(c), new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)));
            for (TextView b : new TextView[]{small, open}) { b.setPadding(0, 0, 0, 0); b.setBackground(null); keys.addView(b, new LinearLayout.LayoutParams(dp(c, 30), dp(c, 38))); }
            v.addView(keys);
        }
        wm(c).addView(v, p);
        pilotView = v;
    }

    /* the countdown ring of the small window */
    static class Dial extends View {
        String time = "";
        float left = 0;
        int color = 0xFF34D399;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        Dial(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), stroke = w * 0.08f;
            android.graphics.RectF r = new android.graphics.RectF(stroke, stroke, w - stroke, getHeight() - stroke);
            paint.setStyle(android.graphics.Paint.Style.STROKE); paint.setStrokeWidth(stroke); paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(0xFF1E293B); canvas.drawOval(r, paint);
            paint.setColor(color); canvas.drawArc(r, -90, 360 * Math.max(0, Math.min(1, left)), false, paint);
            paint.setStyle(android.graphics.Paint.Style.FILL); paint.setColor(Color.WHITE); paint.setTextAlign(android.graphics.Paint.Align.CENTER); paint.setTextSize(w * 0.26f); paint.setFakeBoldText(true);
            canvas.drawText(time, w / 2, getHeight() / 2f + w * 0.09f, paint);
        }
    }

    private static TextView label(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 14), dp(c, 5), dp(c, 14), dp(c, 5));
        t.setBackground(box(c, 0xF20B1C2E, 0xFF2DD4BF, 16));
        return t;
    }

    static void hidePanel(final Context c) { ui.post(() -> removeBubble(c)); }

    private static void removeBubble(Context c) {
        if (panel != null) { try { wm(c).removeView(panel); } catch (Exception ignored) {} panel = null; shown = null; }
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
