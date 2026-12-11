package com.phonechat.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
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
                    startActivityForResult(params.createIntent(), REQ_FILE);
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
