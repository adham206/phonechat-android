package com.phonechat.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** PhoneChat's own in-app gallery: a grid of this phone's photos and videos
 *  (newest first), tap to multi-select, Send hands the chosen URIs back to
 *  MainActivity for a native upload. No system picker involved. */
public class GalleryActivity extends Activity {
    public static final String EXTRA_URIS = "uris";
    public static final String EXTRA_MIMES = "mimes";
    private static final int REQ_PERM = 7001;

    private final ArrayList<Item> items = new ArrayList<>();
    private final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
    private Adapter adapter;
    private Button sendBtn;
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());

    private static class Item {
        Uri uri; String mime; long id; boolean isVideo;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0b1220"));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(14), dp(14), dp(10));
        Button back = new Button(this);
        back.setText("إلغاء");
        back.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        TextView title = new TextView(this);
        title.setText("اختار صور أو فيديوهات");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        sendBtn = new Button(this);
        sendBtn.setText("إرسال");
        sendBtn.setEnabled(false);
        sendBtn.setOnClickListener(v -> sendSelected());
        bar.addView(back);
        bar.addView(title, titleLp);
        bar.addView(sendBtn);
        root.addView(bar);

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setBackgroundColor(Color.parseColor("#0b1220"));
        adapter = new Adapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> toggle(position));
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        ensurePermissionThenLoad();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void ensurePermissionThenLoad() {
        String[] perms = Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO}
                : new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        boolean allGranted = true;
        for (String p : perms) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) allGranted = false;
        }
        if (allGranted) loadMedia();
        else ActivityCompat.requestPermissions(this, perms, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERM) return;
        boolean ok = results.length > 0;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) loadMedia();
        else {
            Toast.makeText(this, "محتاج إذن الوصول للصور والفيديوهات عشان تختار منها", Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    private void loadMedia() {
        io.execute(() -> {
            ArrayList<Item> found = new ArrayList<>();
            queryInto(found, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false);
            queryInto(found, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true);
            found.sort((a, c) -> Long.compare(c.id, a.id));
            main.post(() -> { items.clear(); items.addAll(found); adapter.notifyDataSetChanged(); });
        });
    }

    private void queryInto(ArrayList<Item> out, Uri collection, boolean isVideo) {
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE};
        try (Cursor c = getContentResolver().query(collection, proj, null, null,
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (c == null) return;
            int idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE);
            int n = 0;
            while (c.moveToNext() && n < 300) {
                Item it = new Item();
                it.id = c.getLong(idIdx);
                it.isVideo = isVideo;
                it.mime = mimeIdx >= 0 ? c.getString(mimeIdx) : (isVideo ? "video/mp4" : "image/jpeg");
                it.uri = Uri.withAppendedPath(collection, String.valueOf(it.id));
                out.add(it);
                n++;
            }
        } catch (Exception ignored) { }
    }

    private void toggle(int pos) {
        if (selected.contains(pos)) selected.remove(pos); else selected.add(pos);
        sendBtn.setEnabled(!selected.isEmpty());
        sendBtn.setText(selected.isEmpty() ? "إرسال" : "إرسال (" + selected.size() + ")");
        adapter.notifyDataSetChanged();
    }

    private void sendSelected() {
        ArrayList<String> uris = new ArrayList<>(), mimes = new ArrayList<>();
        for (int pos : selected) {
            uris.add(items.get(pos).uri.toString());
            mimes.add(items.get(pos).mime);
        }
        Intent r = new Intent();
        r.putStringArrayListExtra(EXTRA_URIS, uris);
        r.putStringArrayListExtra(EXTRA_MIMES, mimes);
        setResult(RESULT_OK, r);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    private Bitmap loadThumb(Item it) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                return getContentResolver().loadThumbnail(it.uri, new Size(200, 200), null);
            }
            if (it.isVideo) {
                return MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), it.id,
                        MediaStore.Video.Thumbnails.MINI_KIND, null);
            }
            return MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), it.id,
                    MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception e) {
            return null;
        }
    }

    private class Adapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return items.get(i).id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FrameLayout cell;
            ImageView img;
            TextView badge;
            if (convertView instanceof FrameLayout) {
                cell = (FrameLayout) convertView;
                img = (ImageView) cell.getChildAt(0);
                badge = (TextView) cell.getChildAt(1);
            } else {
                cell = new FrameLayout(GalleryActivity.this);
                img = new ImageView(GalleryActivity.this);
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                img.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));
                badge = new TextView(GalleryActivity.this);
                badge.setTextColor(Color.WHITE);
                badge.setBackgroundColor(Color.parseColor("#802563eb"));
                badge.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(22), dp(22));
                blp.gravity = Gravity.TOP | Gravity.END;
                blp.setMargins(0, dp(4), dp(4), 0);
                badge.setLayoutParams(blp);
                cell.addView(img);
                cell.addView(badge);
                cell.setPadding(dp(1), dp(1), dp(1), dp(1));
            }
            Item it = items.get(position);
            img.setImageBitmap(null);
            img.setTag(it.uri);
            io.execute(() -> {
                Bitmap bmp = loadThumb(it);
                main.post(() -> { if (it.uri.equals(img.getTag())) img.setImageBitmap(bmp); });
            });
            boolean sel = selected.contains(position);
            badge.setText(sel ? "✓" : (it.isVideo ? "▶" : ""));
            badge.setVisibility(sel || it.isVideo ? View.VISIBLE : View.GONE);
            cell.setAlpha(sel ? 0.6f : 1f);
            return cell;
        }
    }
}
