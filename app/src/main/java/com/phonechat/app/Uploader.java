package com.phonechat.app;

import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Uploads a file straight to the PC's /upload endpoint over HTTP, bypassing
 *  the WebView's file-input machinery entirely (that path is what silently
 *  failed to send picker-sourced media). The server just reads the raw POST
 *  body as the file - no multipart encoding needed. */
final class Uploader {
    interface Callback {
        void onDone(boolean ok, String error);
    }

    private Uploader() { }

    static void upload(String baseUrl, String cookie, InputStream in, String name, String mime,
                        String cid, String sender, Callback cb) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                Uri base = Uri.parse(baseUrl);
                int port = base.getPort() == -1 ? 80 : base.getPort();
                Uri url = Uri.parse(base.getScheme() + "://" + base.getHost() + ":" + port + "/upload")
                        .buildUpon()
                        .appendQueryParameter("name", name)
                        .appendQueryParameter("mime", mime)
                        .appendQueryParameter("cid", cid)
                        .appendQueryParameter("sender", sender)
                        .build();
                conn = (HttpURLConnection) new URL(url.toString()).openConnection();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setChunkedStreamingMode(256 * 1024);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(120000);
                if (cookie != null) conn.setRequestProperty("Cookie", cookie);

                try (OutputStream out = conn.getOutputStream()) {
                    byte[] buf = new byte[256 * 1024];
                    int r;
                    while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                }
                int code = conn.getResponseCode();
                if (cb != null) cb.onDone(code == 200, code == 200 ? null : ("HTTP " + code));
            } catch (IOException e) {
                if (cb != null) cb.onDone(false, e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
                try { in.close(); } catch (IOException ignored) { }
            }
        }).start();
    }
}
