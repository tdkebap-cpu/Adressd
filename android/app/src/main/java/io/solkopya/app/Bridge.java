package io.solkopya.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Sayfadaki JavaScript'in çağırdığı Android köprüsü (window.AndroidBridge). */
public class Bridge {
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());

    Bridge(Context c) { ctx = c.getApplicationContext(); }

    @JavascriptInterface
    public void copy(final String text) {
        main.post(() -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SolKopya", text));
        });
    }

    @JavascriptInterface
    public String paste() {
        FutureTask<String> t = new FutureTask<>(() -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) return "";
            CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
            return cs == null ? "" : cs.toString();
        });
        main.post(t);
        try { return t.get(2, TimeUnit.SECONDS); } catch (Exception e) { return ""; }
    }

    @JavascriptInterface
    public void startBulk(String endpointsJson, double start, int count, String raw, String chain) {
        if (BulkState.running) return;
        Intent i = new Intent(ctx, BulkService.class);
        i.putExtra("eps", endpointsJson);
        i.putExtra("start", (long) start);
        i.putExtra("cnt", count);
        i.putExtra("raw", raw);
        i.putExtra("chain", chain == null ? "sol" : chain);
        ctx.startForegroundService(i);
    }

    @JavascriptInterface
    public void stopBulk() { BulkState.stopReq = true; }

    @JavascriptInterface
    public String bulkStatus() { return BulkState.statusJson(); }

    @JavascriptInterface
    public String bulkResult() { return BulkState.takeResult(); }
}
