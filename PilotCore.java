package com.gymy.app;

import java.util.ArrayList;
import java.util.List;

/** The Auto-Pilot engine, with no Android in it. The same rules as the one the screen uses. */
final class PilotCore {
    static final class Step {
        String raw = null, key = "", title = "", text = "", say = "", warn = "";
        boolean rest;
        int sec;
    }

    static final class Event {
        final String key; final long s, e; final boolean skipped;
        Event(String key, long s, long e, boolean skipped) { this.key = key; this.s = s; this.e = e; this.skipped = skipped; }
    }

    List<Step> steps = new ArrayList<>();
    int idx = 0;
    String status = "idle";
    long start = 0, end = 0, rem = 0;
    final List<Event> events = new ArrayList<>();

    Step current() { return idx >= 0 && idx < steps.size() ? steps.get(idx) : null; }

    void begin(List<Step> list, long now) {
        steps = list; idx = 0; events.clear();
        if (list.isEmpty()) { status = "done"; return; }
        status = "run"; enter(now);
    }

    private void enter(long now) {
        Step st = steps.get(idx);
        start = now; end = st.sec > 0 ? now + st.sec * 1000L : 0; rem = 0;
    }

    private void advance(long at, boolean skipped) {
        events.add(new Event(steps.get(idx).key, start, at, skipped));
        idx++;
        if (idx >= steps.size()) { status = "done"; return; }
        enter(at);
    }

    /** true when a rest ran out and the next step started */
    boolean tick(long now) {
        Step st = current();
        if (!"run".equals(status) || st == null || st.sec <= 0 || now < end) return false;
        advance(end, false);
        return true;
    }

    void cmd(String c, long now) {
        Step st = current();
        if ("done".equals(status) || st == null) return;
        if (c.equals("pause") && status.equals("run")) { status = "paused"; rem = st.sec > 0 ? Math.max(0, end - now) : 0; return; }
        if (c.equals("resume") && status.equals("paused")) { status = "run"; if (st.sec > 0) end = now + rem; return; }
        if (c.equals("done") && !st.rest) { status = "run"; advance(now, false); return; }
        if (c.equals("skip")) { status = "run"; advance(now, true); return; }
        if ((c.equals("add30") || c.equals("sub15") || c.equals("add15")) && st.sec > 0) {
            long d = c.equals("add30") ? 30000 : c.equals("add15") ? 15000 : -15000;
            if (status.equals("paused")) rem = Math.max(0, rem + d);
            else { end = Math.max(now, end + d); if (end <= now) advance(now, false); }
        }
    }

    void update(List<Step> list, long now) {
        Step cur = current();
        boolean same = cur != null && !list.isEmpty() && cur.key.equals(list.get(0).key);
        steps = list; idx = 0;
        if (list.isEmpty()) { status = "done"; return; }
        if (!same) { status = "run"; enter(now); }
    }
}
