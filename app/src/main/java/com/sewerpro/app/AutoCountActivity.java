package com.sewerpro.app;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.Preview;
import androidx.camera.core.ImageProxy;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AutoCountActivity extends ComponentActivity {
    private static final int CAMERA_REQ = 9101;
    private PreviewView previewView;
    private Overlay overlay;
    private TextView totalText, infoText;
    private Spinner categorySpinner;
    private ObjectDetector detector;
    private ExecutorService cameraExecutor;
    private volatile boolean paused = false;
    private int manualAdjustment = 0;
    private final Map<Integer, Long> seen = new HashMap<>();
    private final Map<Integer, RectF> currentBoxes = new HashMap<>();
    private final Map<Integer, String> currentLabels = new HashMap<>();
    private final Object lock = new Object();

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
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        root.addView(previewView, new FrameLayout.LayoutParams(-1, -1));
        overlay = new Overlay();
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(16, 12, 16, 12);
        top.setBackgroundColor(0xCC10243A);
        TextView title = new TextView(this);
        title.setText("العدّ التلقائي — يعمل دون إنترنت");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(18);
        top.addView(title);
        categorySpinner = new Spinner(this);
        String[] categories = {"كل العناصر", "أغراض ومواد", "أنابيب", "أعمدة إنارة", "مركبات", "أشخاص"};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, categories);
        categorySpinner.setAdapter(adapter);
        top.addView(categorySpinner);
        infoText = new TextView(this);
        infoText.setText("اختر الفئة لتسمية جلسة العدّ. التعرّف العام لا يميّز كل الفئات المتخصصة.");
        infoText.setTextColor(0xFFFFE082);
        infoText.setTextSize(12);
        top.addView(infoText);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(top, tp);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(14, 10, 14, 12);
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
        reset.setOnClickListener(v -> { synchronized(lock) { seen.clear(); currentBoxes.clear(); currentLabels.clear(); } manualAdjustment=0; updateTotal(); overlay.invalidate(); });
        controls.addView(minus); controls.addView(pause); controls.addView(plus); controls.addView(reset);
        bottom.addView(controls);
        Button close = new Button(this); close.setText("رجوع");
        close.setOnClickListener(v -> finish());
        bottom.addView(close);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(bottom, bp);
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
        InputImage image = InputImage.fromMediaImage(media, proxy.getImageInfo().getRotationDegrees());
        detector.process(image)
                .addOnSuccessListener(objects -> {
                    long now = System.currentTimeMillis();
                    synchronized (lock) {
                        currentBoxes.clear(); currentLabels.clear();
                        for (DetectedObject object : objects) {
                            Integer id = object.getTrackingId();
                            if (id == null) id = System.identityHashCode(object);
                            seen.put(id, now);
                            android.graphics.Rect b = object.getBoundingBox();
                            currentBoxes.put(id, new RectF(b));
                            String label = object.getLabels().isEmpty() ? "عنصر" : object.getLabels().get(0).getText();
                            currentLabels.put(id, label);
                        }
                        Iterator<Map.Entry<Integer,Long>> it = seen.entrySet().iterator();
                        while (it.hasNext()) if (now - it.next().getValue() > 5000) it.remove();
                    }
                    runOnUiThread(() -> { updateTotal(); overlay.invalidate(); });
                })
                .addOnFailureListener(e -> runOnUiThread(() -> infoText.setText("تعذر تحليل الصورة: " + e.getMessage())))
                .addOnCompleteListener(task -> proxy.close());
    }

    private int detectedCount() { synchronized(lock) { return seen.size(); } }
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
        Overlay() { super(AutoCountActivity.this); boxPaint.setStyle(Paint.Style.STROKE); boxPaint.setStrokeWidth(5f); boxPaint.setColor(0xFFFFD600); textPaint.setColor(0xFFFFFFFF); textPaint.setTextSize(38f); textPaint.setFakeBoldText(true); setLayerType(View.LAYER_TYPE_HARDWARE, null); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            List<Map.Entry<Integer,RectF>> snapshot = new ArrayList<>();
            synchronized(lock) { snapshot.addAll(currentBoxes.entrySet()); }
            float sx = getWidth() / (float)Math.max(1, previewView.getWidth());
            float sy = getHeight() / (float)Math.max(1, previewView.getHeight());
            for (Map.Entry<Integer,RectF> entry : snapshot) {
                RectF r = new RectF(entry.getValue());
                // Camera image coordinates and preview are not guaranteed to align perfectly on every sensor crop.
                r.left *= sx; r.right *= sx; r.top *= sy; r.bottom *= sy;
                canvas.drawRoundRect(r, 12, 12, boxPaint);
                canvas.drawText("#" + entry.getKey(), r.left + 8, Math.max(42, r.top - 8), textPaint);
            }
        }
    }
}
