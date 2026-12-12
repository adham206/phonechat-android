package com.phonechat.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

import java.io.File;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PhoneChat for Android: a thin shell around the chat page served by the PC.
 * - first run: scan the QR shown on the PC (or paste the link)
 * - afterwards it opens the chat directly
 * - file picking and downloads are wired to Android
 */
public class MainActivity extends Activity {

    private static final int REQ_FILE = 4001;
    private static final String PREFS = "phonechat";
    private static final String KEY_URL = "url";
    private static final String KEY_RECOVERING = "recovering_once";
    private static final int BG = Color.parseColor("#0b1220");

    private SharedPreferences prefs;
    private WebView web;
    private LinearLayout connect;
    private TextView message;
    private EditText urlField;
    private ValueCallback<Uri[]> fileCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        // A corrupted WebView data store is the classic cause of "the app
        // never opens again unless I clear its storage". If building the UI
        // throws, wipe just the WebView's own cache/cookies once and retry -
        // this is exactly what "clear app data" does, but automatic and
        // without losing the saved connection link.
        try {
            buildUi();
        } catch (Throwable t) {
            if (!prefs.getBoolean(KEY_RECOVERING, false)) {
                prefs.edit().putBoolean(KEY_RECOVERING, true).apply();
                wipeWebViewData();
                buildUi();
            } else {
                throw t;
            }
        }
        // Reaching here means startup succeeded: clear the recovery flag so
        // a future, unrelated crash can still trigger one auto-recovery.
        prefs.edit().putBoolean(KEY_RECOVERING, false).apply();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        web = buildWebView();
        connect = buildConnectScreen();
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(connect, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        String saved = prefs.getString(KEY_URL, "");
        if (saved.isEmpty()) {
            showConnect(null);
        } else {
            open(saved);
        }
    }

    private void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    /** Wipes only the WebView's own storage (cookies, cache, local/IndexedDB),
     *  never the saved connection link or app preferences. */
    private void wipeWebViewData() {
        try { WebStorage.getInstance().deleteAllData(); } catch (Throwable ignored) { }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Throwable ignored) { }
        try { deleteRecursive(new File(getApplicationInfo().dataDir, "app_webview")); } catch (Throwable ignored) { }
        try { deleteRecursive(getCacheDir()); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ WebView
    private WebView buildWebView() {
        WebView w = new WebView(this);
        w.setBackgroundColor(BG);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                Uri current = Uri.parse(prefs.getString(KEY_URL, ""));
                String host = target.getHost();
                if (host != null && host.equals(current.getHost())) {
                    return false; // our own PC: stay inside the app
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, target)); // external links
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    showConnect("مقدرتش أوصل للكمبيوتر. تأكد إن PhoneChat شغال عليه وإن الاتنين على نفس الواي فاي، "
                            + "أو اعمل Scan للـ QR تاني.");
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() == 401) {
                    showConnect("الرابط مش صالح. اعمل Scan للـ QR الجديد من الكمبيوتر.");
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // The PC's /logout page clears its cookie on the way here;
                // forget the saved link too so the app shows Scan next time.
                if (url != null && url.contains("/logout")) {
                    prefs.edit().remove(KEY_URL).apply();
                    try { CookieManager.getInstance().removeAllCookies(null); } catch (Throwable ignored) { }
                    showConnect("تم تسجيل الخروج. اعمل Scan لـ QR جديد عشان تدخل تاني.");
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The WebView's internal render process crashed (usually low
                // memory). Rebuild cleanly instead of letting Android kill
                // the whole app, which is the other classic "won't reopen"
                // cause.
                if (view != null) {
                    ViewGroup parent = (ViewGroup) view.getParent();
                    if (parent != null) parent.removeView(view);
                    view.destroy();
                }
                recreate();
                return true;
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) {
                    fileCallback.onReceiveValue(null);
                }
                fileCallback = callback;
                try {
                    startActivityForResult(buildPickerIntent(params), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        w.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                String name = null;
                if (contentDisposition != null) {
                    Matcher m = Pattern.compile("filename\\*=UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE)
                            .matcher(contentDisposition);
                    if (m.find()) {
                        name = URLDecoder.decode(m.group(1), "UTF-8");
                    }
                }
                if (name == null) {
                    name = URLUtil.guessFileName(url, contentDisposition, mimeType);
                }
                DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null) {
                    r.addRequestHeader("Cookie", cookie);
                }
                r.setTitle(name);
                r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                Toast.makeText(this, "بينزّل: " + name, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "فشل التنزيل", Toast.LENGTH_SHORT).show();
            }
        });
        return w;
    }

    /** True if the web page's <input accept="..."> is asking for photos/videos
     *  (our gallery button), as opposed to "any file" (our attach button). */
    private static boolean wantsMedia(String[] acceptTypes) {
        if (acceptTypes == null) return false;
        for (String t : acceptTypes) {
            if (t != null && (t.startsWith("image/") || t.startsWith("video/"))) return true;
        }
        return false;
    }

    /** For photos/videos: opens Android's built-in Photos picker, which slides
     *  up from the bottom exactly like WhatsApp/Messenger's gallery sheet and
     *  needs no storage permission at all. Falls back to the system "any
     *  file" chooser otherwise, or on very old Android versions. */
    private Intent buildPickerIntent(WebChromeClient.FileChooserParams params) {
        if (wantsMedia(params.getAcceptTypes())) {
            if (Build.VERSION.SDK_INT >= 33) {
                Intent i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
                return i;
            }
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            return i;
        }
        return params.createIntent();
    }

    // ----------------------------------------------------- connect screen
    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private LinearLayout buildConnectScreen() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(BG);
        l.setClickable(true); // don't let touches fall through to the WebView
        l.setPadding(dp(24), dp(24), dp(24), dp(24));

        TextView title = new TextView(this);
        title.setText("PhoneChat");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        title.setGravity(Gravity.CENTER);
        l.addView(title);

        message = new TextView(this);
        message.setTextColor(Color.parseColor("#9fb0cc"));
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        message.setGravity(Gravity.CENTER);
        message.setPadding(0, dp(12), 0, dp(20));
        l.addView(message);

        Button scan = new Button(this);
        scan.setText("📷  اعمل Scan للـ QR من الكمبيوتر");
        scan.setOnClickListener(v -> new IntentIntegrator(this)
                .setPrompt("وجّه الكاميرا على الـ QR اللي ظاهر على الكمبيوتر")
                .setBeepEnabled(false)
                .setOrientationLocked(false)
                .initiateScan());
        l.addView(scan, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView or = new TextView(this);
        or.setText("أو الصق الرابط هنا:");
        or.setTextColor(Color.parseColor("#9fb0cc"));
        or.setGravity(Gravity.CENTER);
        or.setPadding(0, dp(20), 0, dp(6));
        l.addView(or);

        urlField = new EditText(this);
        urlField.setHint("http://192.168.1.5:8765/?t=...");
        urlField.setHintTextColor(Color.parseColor("#5d6b86"));
        urlField.setTextColor(Color.WHITE);
        urlField.setSingleLine(true);
        urlField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        l.addView(urlField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button go = new Button(this);
        go.setText("اتصل");
        go.setOnClickListener(v -> connectTo(urlField.getText().toString()));
        l.addView(go, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView reset = new TextView(this);
        reset.setText("التطبيق واقف أو مش بيفتح صح؟ دوس هنا");
        reset.setTextColor(Color.parseColor("#5d8cff"));
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(0, dp(22), 0, 0);
        reset.setOnClickListener(v -> {
            wipeWebViewData();
            Toast.makeText(this, "اتمسح. جرب تتصل تاني.", Toast.LENGTH_SHORT).show();
        });
        l.addView(reset);
        return l;
    }

    private void showConnect(String msg) {
        message.setText(msg != null ? msg
                : "افتح PhoneChat على الكمبيوتر، وبعدين اعمل Scan للـ QR اللي هيظهرلك.");
        urlField.setText(prefs.getString(KEY_URL, ""));
        connect.setVisibility(View.VISIBLE);
    }

    private void connectTo(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) {
            Toast.makeText(this, "اكتب الرابط أو اعمل Scan للـ QR", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        prefs.edit().putString(KEY_URL, url).apply();
        open(url);
    }

    private void open(String url) {
        connect.setVisibility(View.GONE);
        web.loadUrl(url);
    }

    // ------------------------------------------------------------ results
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(
                        WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
            return;
        }
        IntentResult result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (result != null && result.getContents() != null) {
            urlField.setText(result.getContents());
            connectTo(result.getContents());
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onBackPressed() {
        if (connect.getVisibility() != View.VISIBLE && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }
}
