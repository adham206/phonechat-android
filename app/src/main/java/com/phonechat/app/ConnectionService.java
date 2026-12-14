package com.phonechat.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.webkit.CookieManager;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Keeps a lightweight connection to the PC alive while the chat app is
 *  closed or backgrounded, so the user still finds out about new messages.
 *  Deliberately uses plain polling over the same HTTP the app already talks
 *  (GET /api/history?since=...) instead of a background WebSocket client:
 *  no extra libraries, and it reuses exactly the auth cookie the WebView is
 *  already trusted with. This runs as a "data sync" foreground service,
 *  which Android may stop after several hours in the background (a policy
 *  introduced in recent Android versions) - if that happens, it simply
 *  starts again the next time the app is opened. */
public class ConnectionService extends Service {
    private static final String CHANNEL_STATUS = "phonechat_status";
    private static final String CHANNEL_MESSAGES = "phonechat_messages";
    private static final int NOTIF_STATUS = 1001;
    private static final long POLL_INTERVAL_MS = 12000;

    private Handler handler;
    private Runnable pollRunnable;
    private volatile long lastSeenTs = -1;
    private volatile boolean stopping = false;
    private int notifIdCounter = 2000;

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences("phonechat", MODE_PRIVATE);
        String url = prefs.getString("url", "");
        if (url.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        try {
            Notification n = buildStatusNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_STATUS, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_STATUS, n);
            }
        } catch (Exception e) {
            // If the platform refuses the foreground start for any reason,
            // don't crash the whole process over a best-effort feature.
            stopSelf();
            return START_NOT_STICKY;
        }

        stopping = false;
        startPolling(url);
        return START_STICKY;
    }

    private void startPolling(String baseUrl) {
        if (pollRunnable != null) return; // already polling from an earlier start
        pollRunnable = () -> {
            if (stopping) return;
            poll(baseUrl);
            handler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
        };
        // Establish a baseline from current history first, without notifying
        // about anything that was already there before the service started.
        new Thread(() -> {
            long baseline = fetchLatestTs(baseUrl);
            lastSeenTs = baseline;
            if (!stopping) handler.post(() -> handler.postDelayed(pollRunnable, POLL_INTERVAL_MS));
        }).start();
    }

    private long fetchLatestTs(String baseUrl) {
        try {
            String body = httpGet(baseUrl, -1);
            if (body == null) return System.currentTimeMillis();
            JSONArray arr = new JSONArray(body);
            long max = 0;
            for (int i = 0; i < arr.length(); i++) {
                long ts = arr.getJSONObject(i).optLong("ts", 0);
                if (ts > max) max = ts;
            }
            return max > 0 ? max : System.currentTimeMillis();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    private void poll(String baseUrl) {
        new Thread(() -> {
            try {
                String body = httpGet(baseUrl, lastSeenTs);
                if (body == null) return;
                JSONArray arr = new JSONArray(body);
                if (arr.length() == 0) return;
                boolean foreground = MainActivity.isForeground;
                long maxTs = lastSeenTs;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    long ts = m.optLong("ts", 0);
                    if (ts > maxTs) maxTs = ts;
                    if (!foreground) notifyMessage(m);
                }
                lastSeenTs = maxTs;
            } catch (Exception ignored) {
                // network hiccup or PC temporarily unreachable - just try again next cycle
            }
        }).start();
    }

    /** since < 0 means "no since filter" (full history, used once for the baseline). */
    private String httpGet(String baseUrl, long since) {
        HttpURLConnection conn = null;
        try {
            String cookie = CookieManager.getInstance().getCookie(baseUrl);
            Uri base = Uri.parse(baseUrl);
            int port = base.getPort() == -1 ? 80 : base.getPort();
            String path = "/api/history" + (since >= 0 ? ("?since=" + since) : "");
            URL url = new URL(base.getScheme() + "://" + base.getHost() + ":" + port + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            if (cookie != null) conn.setRequestProperty("Cookie", cookie);
            int code = conn.getResponseCode();
            if (code != 200) return null;
            return readAll(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
        return out.toString("UTF-8");
    }

    private void notifyMessage(JSONObject m) {
        try {
            String sender = m.optString("sender", "");
            String kind = m.optString("kind", "text");
            String body;
            if ("text".equals(kind)) {
                body = m.optString("text", "");
                if (body.length() > 160) body = body.substring(0, 160) + "…";
            } else {
                JSONObject file = m.optJSONObject("file");
                String type = file != null ? file.optString("type", "file") : "file";
                switch (type) {
                    case "image": body = "📷 صورة"; break;
                    case "video": body = "🎥 فيديو"; break;
                    case "audio": body = "🎙️ رسالة صوتية"; break;
                    default: body = "📎 ملف"; break;
                }
            }
            if (body.isEmpty()) return;
            String title = (sender != null && !sender.isEmpty()) ? sender : "PhoneChat";
            showMessageNotification(title, body);
        } catch (Exception ignored) { }
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel status = new NotificationChannel(
                    CHANNEL_STATUS, "حالة الاتصال", NotificationManager.IMPORTANCE_MIN);
            status.setShowBadge(false);
            nm.createNotificationChannel(status);
            NotificationChannel messages = new NotificationChannel(
                    CHANNEL_MESSAGES, "رسائل جديدة", NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(messages);
        }
    }

    private PendingIntent openAppIntent(int requestCode) {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildStatusNotification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_STATUS)
                : new Notification.Builder(this);
        b.setContentTitle("PhoneChat شغال في الخلفية")
                .setContentText("هيوصلك إشعار لو جاتلك رسالة وانت مقفل التطبيق")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openAppIntent(0))
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_MIN);
        return b.build();
    }

    private void showMessageNotification(String title, String body) {
        if (Build.VERSION.SDK_INT >= 33
                && ActivityCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return; // not granted - skip silently, never crash over a missing permission
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_MESSAGES)
                : new Notification.Builder(this);
        int id = notifIdCounter++;
        b.setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(openAppIntent(id))
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_DEFAULT);
        try {
            NotificationManagerCompat.from(this).notify(id, b.build());
        } catch (SecurityException ignored) { }
    }

    @Override
    public void onDestroy() {
        stopping = true;
        if (handler != null && pollRunnable != null) handler.removeCallbacks(pollRunnable);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
