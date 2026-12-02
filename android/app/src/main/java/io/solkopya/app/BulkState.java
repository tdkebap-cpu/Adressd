package io.solkopya.app;

import org.json.JSONArray;
import org.json.JSONObject;

/** Arka plan taramasının durumu; servis yazar, sayfa okur. */
final class BulkState {
    static volatile boolean running, finished, stopReq, stopped, taken = true;
    static volatile int done, total, skipped;
    static volatile long start, end, slot, lastOk;
    static volatile String error, raw = "";
    private static JSONArray groups = new JSONArray();

    private BulkState() { }

    static synchronized void reset(long s, long e, String r) {
        running = true; finished = false; stopReq = false; stopped = false; taken = false;
        done = 0; total = 0; skipped = 0; slot = 0;
        start = s; end = e; lastOk = s - 1; error = null; raw = r == null ? "" : r;
        groups = new JSONArray();
    }

    static synchronized void add(JSONObject g) { groups.put(g); }

    static synchronized String takeResult() {
        taken = true;
        return groups.toString();
    }

    static synchronized String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("running", running); o.put("finished", finished); o.put("stopped", stopped);
            o.put("taken", taken); o.put("done", done); o.put("total", total); o.put("skipped", skipped);
            o.put("start", start); o.put("end", end); o.put("slot", slot); o.put("lastOk", lastOk);
            o.put("raw", raw);
            if (error != null) o.put("error", error);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
}
