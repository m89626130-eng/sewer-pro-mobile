package com.sewerpro.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.objects.ObjectDetection;
import com.google.mlkit.vision.objects.ObjectDetector;
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions;
import com.google.mlkit.vision.objects.DetectedObject;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AutoCountActivity extends ComponentActivity {
    private static final int CAMERA_REQ = 9101;
    private static final long TRACK_KEEP_MS = 10000;
    private PreviewView previewView;
    private Overlay overlay;
    private TextView totalText, infoText;
    private Spinner categorySpinner;
    private ObjectDetector detector;
    private ExecutorService cameraExecutor;
    private volatile boolean paused = false;
    private int manualAdjustment = 0;
    private int nextLocalId = 1;
    private int imageWidth = 1, imageHeight = 1;
    private final Map<String, Track> activeTracks = new HashMap<>();
    private final Set<String> countedTracks = new HashSet<>();
    private final Map<String, RectF> currentBoxes = new HashMap<>();
    private final Object lock = new Object();

    private static class Track {
        RectF box;
        long lastSeen;
        Track(RectF b, long t) { box = new RectF(b); lastSeen = t; }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        cameraExecutor = Executors.newSingleThreadExecutor();
        ObjectDetectorOptions options = new ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
                .enableMultipleObjects()
                .enableClassification()
                .build();
        detector = ObjectDetection.getClient(options);
        buildUi();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera();
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, CAMERA_REQ);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        previewView = new PreviewView(this);
        // FIT_CENTER keeps the camera image geometry predictable for the detection overlay.
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);
        root.addView(previewView, new FrameLayout.LayoutParams(-1, -1));
        overlay = new Overlay();
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(16, 12, 16, 12);
        top.setBackgroundColor(0xCC10243A);
        TextView title = new TextView(this);
        title.setText("العدّ التلقائي — دون إنترنت");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(18);
        top.addView(title);
        categorySpinner = new Spinner(this);
        String[] categories = {"كل العناصر", "أغراض ومواد", "أنابيب", "أعمدة إنارة", "مركبات", "أشخاص"};
        categorySpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, categories));
        top.addView(categorySpinner);
        infoText = new TextView(this);
        infoText.setText("وجّه الكاميرا نحو العناصر. الإطار والرقم يثبتان على الجسم أثناء تتبعه. الفئات المتخصصة تحتاج نموذج تعرّف خاص.");
        infoText.setTextColor(0xFFFFE082);
        infoText.setTextSize(12);
        top.addView(infoText);
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(10, 8, 10, 10);
        bottom.setBackgroundColor(0xDD10243A);
        totalText = new TextView(this);
        totalText.setText("العدد الإجمالي: 0");
        totalText.setTextColor(0xFFFFFFFF);
        totalText.setTextSize(24);
        totalText.setGravity(Gravity.CENTER);
        bottom.addView(totalText);
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        Button minus = new Button(this); minus.setText("− تصحيح");
        minus.setOnClickListener(v -> { manualAdjustment--; updateTotal(); });
        Button pause = new Button(this); pause.setText("إيقاف العد");
        pause.setOnClickListener(v -> { paused = !paused; pause.setText(paused ? "استئناف العد" : "إيقاف العد"); });
        Button plus = new Button(this); plus.setText("+ تصحيح");
        plus.setOnClickListener(v -> { manualAdjustment++; updateTotal(); });
        Button reset = new Button(this); reset.setText("تصفير");
        reset.setOnClickListener(v -> {
            synchronized (lock) {
                activeTracks.clear(); countedTracks.clear(); currentBoxes.clear(); nextLocalId = 1;
            }
            manualAdjustment = 0; updateTotal(); overlay.invalidate();
        });
        controls.addView(minus); controls.addView(pause); controls.addView(plus); controls.addView(reset);
        bottom.addView(controls);
        Button close = new Button(this); close.setText("رجوع"); close.setOnClickListener(v -> finish());
        bottom.addView(close);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        updateTotal();
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, this::analyze);
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
            } catch (Exception e) {
                Toast.makeText(this, "تعذر تشغيل الكاميرا: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void analyze(ImageProxy proxy) {
        if (paused) { proxy.close(); return; }
        android.media.Image media = proxy.getImage();
        if (media == null) { proxy.close(); return; }
        int rotation = proxy.getImageInfo().getRotationDegrees();
        int w = proxy.getWidth(), h = proxy.getHeight();
        final int orientedW = (rotation == 90 || rotation == 270) ? h : w;
        final int orientedH = (rotation == 90 || rotation == 270) ? w : h;
        InputImage image = InputImage.fromMediaImage(media, rotation);
        detector.process(image)
                .addOnSuccessListener(objects -> {
                    long now = System.currentTimeMillis();
                    synchronized (lock) {
                        imageWidth = orientedW; imageHeight = orientedH;
                        currentBoxes.clear();
                        Set<String> matchedThisFrame = new HashSet<>();
                        for (DetectedObject object : objects) {
                            RectF box = new RectF(object.getBoundingBox());
                            Integer mlId = object.getTrackingId();
                            String key = mlId == null ? null : "ml-" + mlId;
                            if (key == null || (activeTracks.containsKey(key) && matchedThisFrame.contains(key))) {
                                key = findPreviousTrack(box, matchedThisFrame);
                            }
                            if (key == null) key = "local-" + (nextLocalId++);
                            matchedThisFrame.add(key);
                            activeTracks.put(key, new Track(box, now));
                            if (countedTracks.add(key)) { /* one-time cumulative count */ }
                            currentBoxes.put(key, box);
                        }
                        Iterator<Map.Entry<String, Track>> it = activeTracks.entrySet().iterator();
                        while (it.hasNext()) {
                            Map.Entry<String, Track> e = it.next();
                            if (now - e.getValue().lastSeen > TRACK_KEEP_MS) it.remove();
                        }
                    }
                    runOnUiThread(() -> { updateTotal(); overlay.invalidate(); });
                })
                .addOnFailureListener(e -> runOnUiThread(() -> infoText.setText("تعذر تحليل الصورة: " + e.getMessage())))
                .addOnCompleteListener(task -> proxy.close());
    }

    private String findPreviousTrack(RectF box, Set<String> alreadyMatched) {
        String bestKey = null;
        float bestScore = 0.20f;
        for (Map.Entry<String, Track> entry : activeTracks.entrySet()) {
            if (alreadyMatched.contains(entry.getKey())) continue;
            float score = iou(box, entry.getValue().box);
            if (score > bestScore) { bestScore = score; bestKey = entry.getKey(); }
        }
        return bestKey;
    }

    private float iou(RectF a, RectF b) {
        float left = Math.max(a.left, b.left), top = Math.max(a.top, b.top);
        float right = Math.min(a.right, b.right), bottom = Math.min(a.bottom, b.bottom);
        float intersection = Math.max(0, right-left) * Math.max(0, bottom-top);
        float union = a.width()*a.height() + b.width()*b.height() - intersection;
        return union <= 0 ? 0 : intersection / union;
    }

    private int detectedCount() { synchronized(lock) { return countedTracks.size(); } }
    private void updateTotal() {
        int total = Math.max(0, detectedCount() + manualAdjustment);
        if (totalText != null) totalText.setText("العدد الإجمالي: " + total);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_REQ && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else { Toast.makeText(this, "يلزم السماح للكاميرا لاستخدام العدّ", Toast.LENGTH_LONG).show(); finish(); }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (detector != null) detector.close();
        if (cameraExecutor != null) cameraExecutor.shutdown();
    }

    private class Overlay extends View {
        private final Paint boxPaint = new Paint(3);
        private final Paint textPaint = new Paint(3);
        private final Paint fillPaint = new Paint(3);
        Overlay() {
            super(AutoCountActivity.this);
            boxPaint.setStyle(Paint.Style.STROKE); boxPaint.setStrokeWidth(5f); boxPaint.setColor(0xFFFFD600);
            textPaint.setColor(0xFFFFFFFF); textPaint.setTextSize(34f); textPaint.setFakeBoldText(true);
            fillPaint.setColor(0xCC10243A); setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Map<String, RectF> snapshot;
            int iw, ih;
            synchronized(lock) { snapshot = new HashMap<>(currentBoxes); iw = imageWidth; ih = imageHeight; }
            if (iw <= 0 || ih <= 0 || previewView.getWidth() == 0 || previewView.getHeight() == 0) return;
            float scale = Math.min(previewView.getWidth()/(float)iw, previewView.getHeight()/(float)ih);
            float dx = (previewView.getWidth() - iw*scale)/2f;
            float dy = (previewView.getHeight() - ih*scale)/2f;
            for (Map.Entry<String,RectF> entry : snapshot.entrySet()) {
                RectF src = entry.getValue();
                RectF r = new RectF(dx + src.left*scale, dy + src.top*scale,
                        dx + src.right*scale, dy + src.bottom*scale);
                canvas.drawRoundRect(r, 12, 12, boxPaint);
                String label = "#" + entry.getKey().replace("ml-","").replace("local-","");
                float tw = textPaint.measureText(label);
                RectF tag = new RectF(r.left, Math.max(0, r.top-44), r.left+tw+18, Math.max(0,r.top-8));
                canvas.drawRoundRect(tag, 8, 8, fillPaint);
                canvas.drawText(label, tag.left+9, tag.bottom-7, textPaint);
            }
        }
    }
}