package io.solkopya.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Toplu blok taramasını uygulama arka plandayken de sürdüren ön plan servisi. */
public class BulkService extends Service {
    private static final String CH_PROGRESS = "progress";
    private static final String CH_DONE = "done2";
    private static final int ID_PROGRESS = 1, ID_DONE = 2;
    private NotificationManager nm;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        nm = getSystemService(NotificationManager.class);
        createChannels();
        Notification n = progress("Tarama başlıyor…", 0, 0, true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(ID_PROGRESS, n);

        if (intent == null || BulkState.running) return START_NOT_STICKY;
        final String eps = intent.getStringExtra("eps");
        final long start = intent.getLongExtra("start", 0);
        final int cnt = intent.getIntExtra("cnt", 20);
        final boolean evm = "evm".equals(intent.getStringExtra("chain"));
        BulkState.reset(start, start + cnt - 1, intent.getStringExtra("raw"));
        new Thread(() -> work(eps, start, cnt, evm), "bulk").start();
        return START_NOT_STICKY;
    }

    private void work(String epsJson, long start, int cnt, boolean evm) {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SolKopya:bulk");
        wl.acquire(60 * 60 * 1000L);
        boolean ok = true;
        try {
            JSONArray eps = new JSONArray(epsJson);
            long end = start + cnt - 1;
            JSONArray slots;
            if (evm) { slots = new JSONArray(); for (long n = start; n <= end; n++) slots.put(n); }
            else slots = (JSONArray) rpcRetry(eps, "getBlocks", new JSONArray().put(start).put(end));
            BulkState.total = slots.length();
            BulkState.skipped = cnt - slots.length();
            for (int i = 0; i < slots.length(); i++) {
                if (BulkState.stopReq) { BulkState.stopped = true; break; }
                long slot = slots.getLong(i);
                BulkState.slot = slot;
                JSONObject g = new JSONObject();
                try {
                  if (evm) {
                    Object r = rpcRetry(eps, "eth_getBlockByNumber", new JSONArray().put("0x" + Long.toHexString(slot)).put(false));
                    if (r instanceof JSONObject) {
                        JSONObject b = (JSONObject) r;
                        JSONArray txs = b.optJSONArray("transactions");
                        int n = txs == null ? 0 : txs.length();
                        JSONArray items = new JSONArray();
                        items.put(new JSONArray().put("Block Hash").put(b.optString("hash")));
                        for (int k = 0; k < n; k++) items.put(new JSONArray().put("Tx " + (k + 1)).put(txs.getString(k)));
                        g.put("t", "Block " + slot + " · " + n + " işlem");
                        g.put("items", items);
                        BulkState.add(g);
                    }
                  } else {
                    JSONObject cfg = new JSONObject();
                    cfg.put("encoding", "json");
                    cfg.put("maxSupportedTransactionVersion", 0);
                    cfg.put("transactionDetails", "signatures");
                    cfg.put("rewards", false);
                    Object r = rpcRetry(eps, "getBlock", new JSONArray().put(slot).put(cfg));
                    if (r instanceof JSONObject) {
                        JSONObject b = (JSONObject) r;
                        JSONArray sigs = b.optJSONArray("signatures");
                        int n = sigs == null ? 0 : sigs.length();
                        JSONArray items = new JSONArray();
                        items.put(new JSONArray().put("Block Hash").put(b.optString("blockhash")));
                        for (int k = 0; k < n; k++) items.put(new JSONArray().put("Signature " + (k + 1)).put(sigs.getString(k)));
                        g.put("t", "Block " + slot + " · " + n + " işlem");
                        g.put("items", items);
                        BulkState.add(g);
                    }
                  }
                } catch (Exception e) {
                    g.put("t", "Block " + slot + " · alınamadı");
                    g.put("items", new JSONArray().put(new JSONArray().put("Hata").put(String.valueOf(e.getMessage()))));
                    BulkState.add(g);
                }
                BulkState.done = i + 1;
                BulkState.lastOk = slot;
                if ((i + 1) % 5 == 0 || i + 1 == slots.length()) {
                    nm.notify(ID_PROGRESS, progress("Taranıyor: " + (i + 1) + "/" + slots.length() + " (blok " + slot + ")",
                            slots.length(), i + 1, false));
                }
                Thread.sleep(120);
            }
        } catch (Exception e) {
            ok = false;
            BulkState.error = String.valueOf(e.getMessage());
        } finally {
            BulkState.running = false;
            BulkState.finished = true;
            if (wl.isHeld()) wl.release();
        }
        String text;
        if (!ok && BulkState.done == 0) text = "Hata: " + BulkState.error;
        else text = (BulkState.stopped ? "Durduruldu. " : "") + BulkState.done + " blok tarandı. Sonuçlar için dokun.";
        stopForeground(STOP_FOREGROUND_REMOVE);
        nm.notify(ID_DONE, doneNotif(ok && !BulkState.stopped ? "Tarama bitti" : "Tarama sona erdi", text));
        stopSelf();
    }

    private Object rpcRetry(JSONArray eps, String method, JSONArray params) throws Exception {
        for (int i = 0; ; i++) {
            try { return rpc(eps, method, params); }
            catch (Exception e) {
                String m = String.valueOf(e.getMessage()).toLowerCase();
                if (i >= 3 || m.contains("skipped") || m.contains("missing") || m.contains("cleaned up")) throw e;
                Thread.sleep(800L * (i + 1));
            }
        }
    }

    private Object rpc(JSONArray eps, String method, JSONArray params) throws Exception {
        Exception last = null;
        for (int i = 0; i < eps.length(); i++) {
            HttpURLConnection c = null;
            try {
                JSONObject body = new JSONObject();
                body.put("jsonrpc", "2.0"); body.put("id", 1); body.put("method", method); body.put("params", params);
                c = (HttpURLConnection) new URL(eps.getString(i)).openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
                int code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String txt = read(is);
                if (code == 429) throw new Exception("Çok fazla istek (429)");
                JSONObject j = new JSONObject(txt);
                if (j.has("error")) {
                    JSONObject er = j.optJSONObject("error");
                    throw new Exception(er != null ? er.optString("message", "RPC hatası") : "RPC hatası");
                }
                return j.isNull("result") ? null : j.get("result");
            } catch (Exception e) {
                last = e;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        throw last != null ? last : new Exception("RPC erişilemedi");
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toString("UTF-8");
    }

    private void createChannels() {
        NotificationChannel p = new NotificationChannel(CH_PROGRESS, "Tarama ilerlemesi", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(p);
        NotificationChannel d = new NotificationChannel(CH_DONE, "Tarama bitti", NotificationManager.IMPORTANCE_HIGH);
        d.enableVibration(true);
        d.setVibrationPattern(new long[]{0, 250, 120, 250, 120, 400});
        d.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        nm.createNotificationChannel(d);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification progress(String text, int max, int val, boolean indeterminate) {
        return new Notification.Builder(this, CH_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("SolKopya toplu tarama")
                .setContentText(text)
                .setProgress(max, val, indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .build();
    }

    private Notification doneNotif(String title, String text) {
        return new Notification.Builder(this, CH_DONE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build();
    }
}
