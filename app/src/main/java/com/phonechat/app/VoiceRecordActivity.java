package com.phonechat.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.IOException;

/** A minimal voice-note recorder: one button to start/stop, then Send or
 *  Discard. Records AAC in an .m4a container via MediaRecorder. */
public class VoiceRecordActivity extends Activity {
    public static final String EXTRA_PATH = "path";
    private static final int REQ_PERM = 7002;
    private static final int MAX_SECONDS = 180;

    private MediaRecorder recorder;
    private String outPath;
    private boolean recording = false;
    private long startedAt = 0;
    private TextView timerView;
    private Button recordBtn, sendBtn, discardBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!recording) return;
            long s = (System.currentTimeMillis() - startedAt) / 1000;
            timerView.setText(String.format("%02d:%02d", s / 60, s % 60));
            if (s >= MAX_SECONDS) stopRecording();
            else handler.postDelayed(this, 300);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#0b1220"));
        root.setPadding(dp(24), dp(24), dp(24), dp(24));

        timerView = new TextView(this);
        timerView.setText("00:00");
        timerView.setTextColor(Color.WHITE);
        timerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        timerView.setGravity(Gravity.CENTER);
        root.addView(timerView);

        recordBtn = new Button(this);
        recordBtn.setText("🎙️  ابدأ التسجيل");
        recordBtn.setOnClickListener(v -> { if (recording) stopRecording(); else startRecording(); });
        LinearLayout.LayoutParams recordLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        recordLp.topMargin = dp(24);
        root.addView(recordBtn, recordLp);

        LinearLayout row = new LinearLayout(this);
        discardBtn = new Button(this);
        discardBtn.setText("إلغاء");
        discardBtn.setEnabled(false);
        discardBtn.setOnClickListener(v -> { deleteFile(); setResult(RESULT_CANCELED); finish(); });
        sendBtn = new Button(this);
        sendBtn.setText("إرسال");
        sendBtn.setEnabled(false);
        sendBtn.setOnClickListener(v -> send());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        row.addView(discardBtn, half);
        row.addView(sendBtn, half);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(16);
        root.addView(row, rowLp);

        setContentView(root);
        ensurePermission();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void ensurePermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERM && (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED)) {
            Toast.makeText(this, "محتاج إذن الميكروفون عشان تسجل صوت", Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    private void startRecording() {
        try {
            File f = File.createTempFile("voice_", ".m4a", getExternalFilesDir(null));
            outPath = f.getAbsolutePath();
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(96000);
            recorder.setAudioSamplingRate(44100);
            recorder.setOutputFile(outPath);
            recorder.prepare();
            recorder.start();
            recording = true;
            startedAt = System.currentTimeMillis();
            recordBtn.setText("⏹️  وقف");
            sendBtn.setEnabled(false);
            discardBtn.setEnabled(false);
            handler.post(ticker);
        } catch (IOException | RuntimeException e) {
            Toast.makeText(this, "مقدرش أبدأ التسجيل", Toast.LENGTH_SHORT).show();
        }
    }

    private void stopRecording() {
        recording = false;
        try {
            recorder.stop();
        } catch (RuntimeException ignored) {
            // stop() can throw if almost nothing was recorded; the file is then unusable
        }
        recorder.release();
        recorder = null;
        recordBtn.setText("🎙️  سجّل تاني");
        sendBtn.setEnabled(true);
        discardBtn.setEnabled(true);
    }

    private void send() {
        Intent r = new Intent();
        r.putExtra(EXTRA_PATH, outPath);
        setResult(RESULT_OK, r);
        finish();
    }

    private void deleteFile() {
        if (outPath != null) new File(outPath).delete();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (recording) {
            try { recorder.stop(); recorder.release(); } catch (Exception ignored) { }
        }
    }
}
