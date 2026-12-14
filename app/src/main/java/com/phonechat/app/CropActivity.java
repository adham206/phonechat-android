package com.phonechat.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** A small, self-contained crop screen: shows the picked/captured photo with
 *  a draggable, resizable rectangle; "Crop & send" produces a new JPEG with
 *  just that region, "Use full photo" skips cropping entirely. No external
 *  cropping library involved - just a custom View and a Bitmap.createBitmap
 *  call, which keeps this easy to ship without a new Gradle dependency. */
public class CropActivity extends Activity {
    public static final String EXTRA_SOURCE_URI = "source_uri";
    public static final String EXTRA_RESULT_URI = "result_uri";
    public static final String EXTRA_CROPPED = "cropped";

    private CropView cropView;
    private Bitmap bitmap;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0b1220"));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(14), dp(14), dp(10));
        Button cancel = new Button(this);
        cancel.setText("إلغاء");
        cancel.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        TextView title = new TextView(this);
        title.setText("اسحب الإطار لتحديد الجزء اللي عايزه");
        title.setTextColor(Color.WHITE);
        title.setTextSize(14);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        bar.addView(cancel);
        bar.addView(title, titleLp);
        root.addView(bar);

        cropView = new CropView(this);
        root.addView(cropView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout row = new LinearLayout(this);
        row.setPadding(dp(14), dp(10), dp(14), dp(14));
        Button useFull = new Button(this);
        useFull.setText("استخدام الصورة كاملة");
        useFull.setOnClickListener(v -> useFullImage());
        Button crop = new Button(this);
        crop.setText("قص وإرسال");
        crop.setOnClickListener(v -> cropAndSend());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half2.setMarginStart(dp(10));
        row.addView(useFull, half);
        row.addView(crop, half2);
        root.addView(row);

        setContentView(root);

        Uri source = getIntent().getParcelableExtra(EXTRA_SOURCE_URI);
        if (source == null) { finish(); return; }
        bitmap = loadScaledBitmap(source);
        if (bitmap == null) {
            Toast.makeText(this, "مقدرتش أفتح الصورة", Toast.LENGTH_SHORT).show();
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        cropView.setBitmap(bitmap);
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    /** Decodes the image downsampled to a sane max dimension so a 12MP
     *  camera photo doesn't blow the heap just to show a preview. */
    private Bitmap loadScaledBitmap(Uri uri) {
        final int maxDim = 1600;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int sample = 1;
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            try (InputStream in2 = getContentResolver().openInputStream(uri)) {
                if (in2 == null) return null;
                return BitmapFactory.decodeStream(in2, null, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private void useFullImage() {
        Intent r = new Intent();
        r.putExtra(EXTRA_RESULT_URI, getIntent().getParcelableExtra(EXTRA_SOURCE_URI).toString());
        r.putExtra(EXTRA_CROPPED, false);
        setResult(RESULT_OK, r);
        finish();
    }

    private void cropAndSend() {
        Rect region = cropView.getCropRectInBitmap();
        if (region == null || region.width() < 10 || region.height() < 10) {
            Toast.makeText(this, "حدد منطقة أكبر شوية", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Bitmap cropped = Bitmap.createBitmap(bitmap, region.left, region.top, region.width(), region.height());
            File dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
            if (dir != null && !dir.exists()) dir.mkdirs();
            File out = new File(dir, "CROP_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                cropped.compress(Bitmap.CompressFormat.JPEG, 90, fos);
            }
            Uri resultUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", out);
            Intent r = new Intent();
            r.putExtra(EXTRA_RESULT_URI, resultUri.toString());
            r.putExtra(EXTRA_CROPPED, true);
            setResult(RESULT_OK, r);
            finish();
        } catch (Exception e) {
            Toast.makeText(this, "فشل القص", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
    }

    /** Draws the bitmap fitted to the view, plus a draggable/resizable crop
     *  rectangle on top. Touch near a corner resizes from that corner;
     *  touch inside the rectangle (away from corners) moves it. */
    private static class CropView extends View {
        private Bitmap bmp;
        private final Matrix drawMatrix = new Matrix();
        private final RectF imageRectInView = new RectF();
        private RectF cropRect; // in view coordinates
        private final Paint dim = new Paint();
        private final Paint frame = new Paint();
        private final Paint handle = new Paint();

        private static final int HANDLE_TOUCH_SLOP_DP = 24;
        private int mode = 0; // 0=none 1=move 2..5 = corner (TL,TR,BL,BR)
        private float lastX, lastY;

        CropView(android.content.Context ctx) {
            super(ctx);
            dim.setColor(Color.parseColor("#99000000"));
            frame.setColor(Color.WHITE);
            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(3f);
            handle.setColor(Color.WHITE);
        }

        void setBitmap(Bitmap b) {
            this.bmp = b;
            // the view may already have its final size by the time the
            // bitmap finishes loading, in which case onSizeChanged won't
            // fire again - so lay out immediately when that's the case.
            if (getWidth() > 0 && getHeight() > 0) layoutImage();
            else requestLayout();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            layoutImage();
        }

        private void layoutImage() {
            if (bmp == null || getWidth() == 0 || getHeight() == 0) return;
            float vw = getWidth(), vh = getHeight();
            float bw = bmp.getWidth(), bh = bmp.getHeight();
            float scale = Math.min(vw / bw, vh / bh);
            float dw = bw * scale, dh = bh * scale;
            float left = (vw - dw) / 2f, top = (vh - dh) / 2f;
            imageRectInView.set(left, top, left + dw, top + dh);
            drawMatrix.reset();
            drawMatrix.postScale(scale, scale);
            drawMatrix.postTranslate(left, top);
            // start the crop rect as the inner 80% of the image
            float mx = dw * 0.1f, my = dh * 0.1f;
            cropRect = new RectF(left + mx, top + my, left + dw - mx, top + dh - my);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (bmp == null || cropRect == null) return;
            c.drawBitmap(bmp, drawMatrix, null);
            // dim everything outside the crop rect, as four non-overlapping
            // strips (avoids clipOutRect, which needs API 26+, so this still
            // works on the app's minSdk 24)
            c.drawRect(imageRectInView.left, imageRectInView.top, imageRectInView.right, cropRect.top, dim);
            c.drawRect(imageRectInView.left, cropRect.bottom, imageRectInView.right, imageRectInView.bottom, dim);
            c.drawRect(imageRectInView.left, cropRect.top, cropRect.left, cropRect.bottom, dim);
            c.drawRect(cropRect.right, cropRect.top, imageRectInView.right, cropRect.bottom, dim);
            c.drawRect(cropRect, frame);
            float r = dpf(6);
            c.drawCircle(cropRect.left, cropRect.top, r, handle);
            c.drawCircle(cropRect.right, cropRect.top, r, handle);
            c.drawCircle(cropRect.left, cropRect.bottom, r, handle);
            c.drawCircle(cropRect.right, cropRect.bottom, r, handle);
        }

        private float dpf(int v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (cropRect == null) return false;
            float x = e.getX(), y = e.getY();
            float slop = dpf(HANDLE_TOUCH_SLOP_DP);
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    if (near(x, y, cropRect.left, cropRect.top, slop)) mode = 2;
                    else if (near(x, y, cropRect.right, cropRect.top, slop)) mode = 3;
                    else if (near(x, y, cropRect.left, cropRect.bottom, slop)) mode = 4;
                    else if (near(x, y, cropRect.right, cropRect.bottom, slop)) mode = 5;
                    else if (cropRect.contains(x, y)) mode = 1;
                    else mode = 0;
                    lastX = x; lastY = y;
                    return mode != 0;
                case MotionEvent.ACTION_MOVE:
                    float dx = x - lastX, dy = y - lastY;
                    applyDrag(mode, dx, dy);
                    lastX = x; lastY = y;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mode = 0;
                    return true;
            }
            return false;
        }

        private boolean near(float x, float y, float hx, float hy, float slop) {
            return Math.abs(x - hx) <= slop && Math.abs(y - hy) <= slop;
        }

        private static final float MIN_SIZE = 40f;

        private void applyDrag(int mode, float dx, float dy) {
            RectF bound = imageRectInView;
            switch (mode) {
                case 1: { // move
                    float w = cropRect.width(), h = cropRect.height();
                    float left = clamp(cropRect.left + dx, bound.left, bound.right - w);
                    float top = clamp(cropRect.top + dy, bound.top, bound.bottom - h);
                    cropRect.set(left, top, left + w, top + h);
                    break;
                }
                case 2: // top-left
                    cropRect.left = clamp(cropRect.left + dx, bound.left, cropRect.right - MIN_SIZE);
                    cropRect.top = clamp(cropRect.top + dy, bound.top, cropRect.bottom - MIN_SIZE);
                    break;
                case 3: // top-right
                    cropRect.right = clamp(cropRect.right + dx, cropRect.left + MIN_SIZE, bound.right);
                    cropRect.top = clamp(cropRect.top + dy, bound.top, cropRect.bottom - MIN_SIZE);
                    break;
                case 4: // bottom-left
                    cropRect.left = clamp(cropRect.left + dx, bound.left, cropRect.right - MIN_SIZE);
                    cropRect.bottom = clamp(cropRect.bottom + dy, cropRect.top + MIN_SIZE, bound.bottom);
                    break;
                case 5: // bottom-right
                    cropRect.right = clamp(cropRect.right + dx, cropRect.left + MIN_SIZE, bound.right);
                    cropRect.bottom = clamp(cropRect.bottom + dy, cropRect.top + MIN_SIZE, bound.bottom);
                    break;
                default:
            }
        }

        private float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

        /** Maps the on-screen crop rectangle back into the original
         *  (downsampled) bitmap's own pixel coordinates. */
        Rect getCropRectInBitmap() {
            if (bmp == null || cropRect == null || imageRectInView.width() <= 0) return null;
            float scale = bmp.getWidth() / imageRectInView.width();
            int left = Math.round((cropRect.left - imageRectInView.left) * scale);
            int top = Math.round((cropRect.top - imageRectInView.top) * scale);
            int right = Math.round((cropRect.right - imageRectInView.left) * scale);
            int bottom = Math.round((cropRect.bottom - imageRectInView.top) * scale);
            left = Math.max(0, Math.min(left, bmp.getWidth() - 1));
            top = Math.max(0, Math.min(top, bmp.getHeight() - 1));
            right = Math.max(left + 1, Math.min(right, bmp.getWidth()));
            bottom = Math.max(top + 1, Math.min(bottom, bmp.getHeight()));
            return new Rect(left, top, right, bottom);
        }
    }
}
