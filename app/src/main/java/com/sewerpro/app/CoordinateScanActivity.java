package com.sewerpro.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.ActivityNotFoundException;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.util.Base64;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.arabic.ArabicTextRecognizerOptions;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CoordinateScanActivity extends Activity {
    private static final int CAM = 9301, GALLERY = 9302;
    private static final Pattern NUMBER = Pattern.compile("[-+]?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{4,})(?:\\.[0-9]+)?");
    private Bitmap photo;
    private Uri photoUri;
    private ImageView preview;
    private EditText rows;
    private TextView status;
    private Spinner zoneSpinner, hemisphereSpinner;
    private EditText planDimensions;
    private LinearLayout settingsPanel;
    private Button readButton;
    private boolean planMode = false;
    private JSONArray recognizedTextItems = new JSONArray();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(16, 14, 16, 14);
        root.setBackgroundColor(0xff152231);
        // Keep the bottom action buttons above Android's gesture/navigation bar.
        final int baseLeft = 16, baseTop = 14, baseRight = 16, baseBottom = 14;
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            int navBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            view.setPadding(baseLeft, baseTop, baseRight,
                    baseBottom + navBottom + (int) (12 * getResources().getDisplayMetrics().density));
            return insets;
        });
        TextView title = new TextView(this);
        title.setText("استيراد إحداثيات من صورة");
        title.setTextColor(0xffffffff);
        title.setTextSize(21);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        Button pointsMode = new Button(this); pointsMode.setText("تسقيط نقاط"); styleActionButton(pointsMode, 0xff1976d2);
        Button planModeButton = new Button(this); planModeButton.setText("مسح مخطط ورقي"); styleActionButton(planModeButton, 0xff7046a8);
        modeRow.addView(pointsMode, new LinearLayout.LayoutParams(0, -2, 1));
        modeRow.addView(planModeButton, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(modeRow);

        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(preview, new LinearLayout.LayoutParams(-1, 0, 3));

        status = new TextView(this);
        status.setTextColor(0xffffffff);
        status.setText("صوّر الجدول بوضوح، ويفضّل أن تكون أعمدة الاسم وE وN ظاهرة.");
        status.setPadding(0, 8, 0, 8);
        root.addView(status);

        LinearLayout actions = new LinearLayout(this);
        Button camera = new Button(this); camera.setText("تصوير بالكاميرا"); styleActionButton(camera, 0xff7b1838);
        Button gallery = new Button(this); gallery.setText("اختيار صورة"); styleActionButton(gallery, 0xff263f58);
        actions.addView(camera, new LinearLayout.LayoutParams(0, -2, 1));
        actions.addView(gallery, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(actions);

        LinearLayout settings = new LinearLayout(this);
        settingsPanel = settings;
        settings.setOrientation(LinearLayout.HORIZONTAL);
        settings.setGravity(Gravity.CENTER_VERTICAL);
        zoneSpinner = new Spinner(this);
        String[] zones = new String[60];
        for (int i = 0; i < 60; i++) zones[i] = "UTM Zone " + (i + 1);
        ArrayAdapter<String> zoneAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, zones);
        zoneAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        zoneSpinner.setAdapter(zoneAdapter); zoneSpinner.setSelection(37);
        hemisphereSpinner = new Spinner(this);
        ArrayAdapter<String> hemisphereAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item,
                new String[]{"نصف الكرة الشمالي (N)", "نصف الكرة الجنوبي (S)"});
        hemisphereAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        hemisphereSpinner.setAdapter(hemisphereAdapter);
        settings.addView(createDropdownControl("UTM Zone", zoneSpinner, 0xff7046a8),
                new LinearLayout.LayoutParams(0, -2, 1));
        settings.addView(createDropdownControl("نصف الكرة", hemisphereSpinner, 0xff1976d2),
                new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(settings);
        rows = new EditText(this);
        rows.setTextColor(0xffffffff);
        rows.setHintTextColor(0xffb8c4d2);
        rows.setHint("راجع وعدّل كل نقطة بسطر مستقل: الاسم E N");
        rows.setMinLines(5);
        rows.setGravity(Gravity.TOP | Gravity.START);
        rows.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        root.addView(rows, new LinearLayout.LayoutParams(-1, 0, 2));
        planDimensions = new EditText(this);
        planDimensions.setTextColor(0xffffffff);
        planDimensions.setHintTextColor(0xffb8c4d2);
        planDimensions.setHint("الأبعاد المستخرجة: AB=... m، BC=... m، CD=... m، DA=... m. راجعها وعدّلها.");
        planDimensions.setMinLines(3);
        planDimensions.setGravity(Gravity.TOP | Gravity.START);
        planDimensions.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        planDimensions.setVisibility(View.GONE);
        root.addView(planDimensions, new LinearLayout.LayoutParams(-1, 0, 1));

        Button read = new Button(this); readButton = read; read.setText("قراءة الإحداثيات"); styleActionButton(read, 0xffd97706);
        Button accept = new Button(this); accept.setText("اعتماد وإرسال للخريطة"); styleActionButton(accept, 0xff5b9f20);
        // Compact horizontal action row: approval on the left, OCR reading on the right.
        LinearLayout bottomActions = new LinearLayout(this);
        bottomActions.setOrientation(LinearLayout.HORIZONTAL);
        bottomActions.setGravity(Gravity.CENTER_VERTICAL);
        bottomActions.setWeightSum(2f);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, -2, 1f);
        actionParams.setMargins(4, 6, 4, 6);
        bottomActions.addView(accept, new LinearLayout.LayoutParams(actionParams));
        bottomActions.addView(read, new LinearLayout.LayoutParams(actionParams));
        root.addView(bottomActions);
        setContentView(root);

        // Start in paper-plan mode when launched from land division.
        setMode(getIntent() != null && getIntent().getBooleanExtra("paper_plan_mode", false));

        pointsMode.setOnClickListener(v -> setMode(false));
        planModeButton.setOnClickListener(v -> setMode(true));
        camera.setOnClickListener(v -> takePhoto());
        gallery.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            startActivityForResult(Intent.createChooser(pick, "اختيار صورة الإحداثيات"), GALLERY);
        });
        read.setOnClickListener(v -> recognize());
        accept.setOnClickListener(v -> acceptPoints());
    }

    private void setMode(boolean paperPlan) {
        planMode = paperPlan;
        // Keep camera/gallery shared, but never mix the two modes' input panels.
        if (planDimensions != null) planDimensions.setVisibility(paperPlan ? View.VISIBLE : View.GONE);
        if (rows != null) rows.setVisibility(paperPlan ? View.GONE : View.VISIBLE);
        if (settingsPanel != null) settingsPanel.setVisibility(paperPlan ? View.GONE : View.VISIBLE);
        if (readButton != null) readButton.setText(paperPlan ? "قراءة نص وأبعاد المخطط" : "قراءة الإحداثيات");
        if (status != null) status.setText(paperPlan
                ? "مسح مخطط ورقي: صوّر المخطط أو اختر صورة، ثم استخرج النص وراجع الأبعاد المقروءة قبل الاعتماد."
                : "تسقيط نقاط: صوّر جدول الإحداثيات أو اختر صورة، ثم راجع E وN.");
    }

    private LinearLayout createDropdownControl(String title, Spinner source, int buttonColor) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setPadding(4, 8, 4, 8);
        TextView caption = new TextView(this);
        caption.setText(title);
        caption.setTextColor(0xffdce7f2);
        caption.setTextSize(12);
        caption.setGravity(Gravity.CENTER);
        group.addView(caption);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button choice = new Button(this);
        choice.setAllCaps(false);
        choice.setTextColor(0xffffffff);
        choice.setTextSize(12);
        choice.setTypeface(null, android.graphics.Typeface.BOLD);
        choice.setPadding(5, 8, 5, 8);
        choice.setBackgroundTintList(ColorStateList.valueOf(buttonColor));
        Button arrow = new Button(this);
        arrow.setText("▼");
        arrow.setAllCaps(false);
        arrow.setTextColor(0xff172231);
        arrow.setTextSize(14);
        arrow.setTypeface(null, android.graphics.Typeface.BOLD);
        arrow.setGravity(Gravity.CENTER);
        arrow.setBackgroundTintList(ColorStateList.valueOf(0xffffd21f));
        arrow.setMinWidth(48);
        arrow.setPadding(8, 8, 8, 8);
        LinearLayout.LayoutParams choiceParams = new LinearLayout.LayoutParams(0, -2, 1);
        choiceParams.setMargins(0, 0, 4, 0);
        row.addView(choice, choiceParams);
        row.addView(arrow, new LinearLayout.LayoutParams(-2, -2));
        group.addView(row);
        Runnable updateLabel = () -> choice.setText(String.valueOf(source.getSelectedItem()));
        updateLabel.run();
        View.OnClickListener openMenu = v -> {
            PopupMenu popup = new PopupMenu(CoordinateScanActivity.this, v);
            for (int i = 0; i < source.getCount(); i++) {
                popup.getMenu().add(0, i, i, String.valueOf(source.getItemAtPosition(i)));
            }
            popup.setOnMenuItemClickListener(item -> {
                source.setSelection(item.getItemId());
                updateLabel.run();
                return true;
            });
            popup.show();
        };
        choice.setOnClickListener(openMenu);
        arrow.setOnClickListener(openMenu);
        return group;
    }

    private void styleActionButton(Button button, int color) {
        button.setAllCaps(false);
        button.setTextColor(0xffffffff);
        button.setTextSize(14);
        button.setTypeface(null, android.graphics.Typeface.BOLD);
        button.setBackgroundTintList(ColorStateList.valueOf(color));
        button.setPadding(10, 10, 10, 10);
    }

    private void takePhoto() {
        try {
            File dir = new File(getCacheDir(), "coordinate_photos");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("تعذر إنشاء مجلد الصورة");
            File image = new File(dir, "coordinates_" + System.currentTimeMillis() + ".jpg");
            if (!image.createNewFile()) throw new IllegalStateException("تعذر إنشاء ملف الصورة");
            photoUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", image);
            Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            camera.putExtra(MediaStore.EXTRA_OUTPUT, photoUri);
            camera.setClipData(android.content.ClipData.newRawUri("coordinate photo", photoUri));
            camera.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(camera, CAM);
        } catch (ActivityNotFoundException e) {
            status.setText("لم يتم العثور على تطبيق كاميرا. يمكنك اختيار صورة محفوظة.");
        } catch (Exception e) {
            status.setText("تعذر فتح الكاميرا: " + e.getClass().getSimpleName() + " - " + e.getMessage());
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) return;
        try {
            if (requestCode == CAM && photoUri != null) {
                try (java.io.InputStream in = getContentResolver().openInputStream(photoUri)) {
                    photo = BitmapFactory.decodeStream(in);
                }
                if (photo == null) {
                    File captured = new File(getCacheDir(), "coordinate_photos");
                    File[] files = captured.listFiles((d, name) -> name.endsWith(".jpg"));
                    if (files != null && files.length > 0) {
                        File newest = files[0];
                        for (File candidate : files) if (candidate.lastModified() > newest.lastModified()) newest = candidate;
                        photo = BitmapFactory.decodeFile(newest.getAbsolutePath());
                    }
                }
            } else if (requestCode == GALLERY && data != null && data.getData() != null) {
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                    photo = BitmapFactory.decodeStream(in);
                }
            }
            if (photo != null) {
                preview.setImageBitmap(photo);
                status.setText("تم تحميل الصورة. اضغط قراءة الإحداثيات.");
            } else status.setText("تعذر قراءة الصورة المختارة.");
        } catch (Exception e) {
            status.setText("تعذر تحميل الصورة: " + e.getMessage());
        }
    }

    private static String normalizeDigits(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '\u0660' && c <= '\u0669') c = (char) ('0' + c - '\u0660');
            else if (c >= '\u06f0' && c <= '\u06f9') c = (char) ('0' + c - '\u06f0');
            out.append(c);
        }
        return out.toString();
    }

    private void recognize() {
        if (photo == null) { status.setText("صوّر الورقة أو اختر صورة أولاً."); return; }
        status.setText("جارٍ استخراج النص العربي والإنجليزي والأرقام...");
        InputImage input = InputImage.fromBitmap(photo, 0);
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                .process(input)
                .addOnSuccessListener(latin -> TextRecognition.getClient(
                        new ArabicTextRecognizerOptions.Builder().build())
                        .process(input)
                        .addOnSuccessListener(arabic -> {
                            ArrayList<Text.Line> lines = new ArrayList<>();
                            java.util.LinkedHashMap<String, Text.Line> unique = new java.util.LinkedHashMap<>();
                            for (Text.TextBlock block : latin.getTextBlocks())
                                for (Text.Line line : block.getLines())
                                    unique.putIfAbsent(normalizeDigits(line.getText()).trim(), line);
                            for (Text.TextBlock block : arabic.getTextBlocks())
                                for (Text.Line line : block.getLines())
                                    unique.putIfAbsent(normalizeDigits(line.getText()).trim(), line);
                            lines.addAll(unique.values());
                            lines.sort((a, b) -> {
                                android.graphics.Rect ra = a.getBoundingBox(), rb = b.getBoundingBox();
                                int ya = ra == null ? 0 : ra.top, yb = rb == null ? 0 : rb.top;
                                return ya == yb ? Integer.compare(ra == null ? 0 : ra.left, rb == null ? 0 : rb.left) : Integer.compare(ya, yb);
                            });
                            finishRecognition(lines);
                        })
                        .addOnFailureListener(error -> status.setText("فشلت قراءة النص العربي: " + error.getMessage())))
                .addOnFailureListener(error -> status.setText("فشلت قراءة النص: " + error.getMessage()));
    }

    private void finishRecognition(ArrayList<Text.Line> lines) {
        StringBuilder rawText = new StringBuilder();
        StringBuilder candidates = new StringBuilder();
        String pendingLine = null;
        int found = 0;
        recognizedTextItems = new JSONArray();
        for (Text.Line line : lines) {
            String value = normalizeDigits(line.getText())
                    .replace('،', ',').replace('٫', '.').replace('٬', ',').trim();
            if (value.isEmpty()) continue;
            if (rawText.length() > 0) rawText.append('\\n');
            rawText.append(value);
            android.graphics.Rect box = line.getBoundingBox();
            if (box != null && photo != null) {
                try {
                    JSONObject item = new JSONObject();
                    item.put("text", value);
                    item.put("x", Math.max(0, Math.min(1, box.left / (double) photo.getWidth())));
                    item.put("y", Math.max(0, Math.min(1, box.top / (double) photo.getHeight())));
                    item.put("height", Math.max(0.004, Math.min(0.12, box.height() / (double) photo.getHeight())));
                    recognizedTextItems.put(item);
                } catch (Exception ignored) { }
            }
            Matcher matcher = NUMBER.matcher(value);
            ArrayList<String> nums = new ArrayList<>();
            while (matcher.find()) nums.add(matcher.group().replace(",", ""));
            if (nums.size() >= 2) {
                if (pendingLine != null) { candidates.append(pendingLine).append('\\n'); pendingLine = null; }
                candidates.append(value).append('\\n'); found++;
            } else if (nums.size() == 1) {
                if (pendingLine == null) pendingLine = value;
                else { candidates.append(pendingLine).append(' ').append(value).append('\\n'); pendingLine = null; found++; }
            }
        }
        if (pendingLine != null && candidates.length() > 0) candidates.append(pendingLine).append('\\n');
        if (planMode) {
            rows.setText(candidates.toString().trim());
            planDimensions.setText(rawText.toString().trim());
            status.setText(rawText.length() > 0
                    ? (found > 0 ? "تم استخراج النص العربي والإنجليزي، ووجدت " + found + " سطر/أزواج أرقام مرشحة. راجعها قبل الاعتماد."
                    : "تم استخراج النص، لكن لم أجد أزواج إحداثيات واضحة. ستظهر النصوص منفصلة في مراجعة المخطط.")
                    : "لم يتم التعرف على نص واضح. حسّن الإضاءة وصوّر الورقة من الأعلى.");
            return;
        }
        if (candidates.length() > 0) {
            rows.setText(candidates.toString().trim());
            status.setText("تم التقاط " + found + " سطر/أزواج محتملة. راجع E وN وصححها قبل الاعتماد.");
        } else if (rawText.length() > 0) {
            rows.setText(rawText.toString());
            status.setText("تمت قراءة النص، لكن لم أتعرف على زوج إحداثيات واضح. صحح الأرقام يدوياً.");
        } else {
            rows.setText("");
            status.setText("لم يتمكن محرك القراءة من تمييز نص في الصورة. قرّب الورقة وحسّن الإضاءة.");
        }
    }

    private String encodePaperPlanImageDataUrl() throws Exception {
        if (photo == null) return "";
        int maxSide = 1100;
        float scale = Math.min(1f, maxSide / (float) Math.max(photo.getWidth(), photo.getHeight()));
        int width = Math.max(1, Math.round(photo.getWidth() * scale));
        int height = Math.max(1, Math.round(photo.getHeight() * scale));
        Bitmap scaled = (width == photo.getWidth() && height == photo.getHeight())
                ? photo : Bitmap.createScaledBitmap(photo, width, height, true);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, out);
        if (out.size() > 650 * 1024) {
            out.reset();
            scaled.compress(Bitmap.CompressFormat.JPEG, 62, out);
        }
        if (scaled != photo) scaled.recycle();
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    private void acceptPoints() {
        JSONArray points = new JSONArray();
        String[] lines = rows.getText().toString().split("\\r?\\n");
        for (String raw : lines) {
            String line = normalizeDigits(raw.trim()).replace('٫', '.').replace('٬', ',');
            line = line.replaceAll("(?<=\\d),(?=\\d{3}(?:\\D|$))", "").replace(',', '.');
            Matcher matcher = Pattern.compile("[-+]?(?:[0-9]{4,})(?:\\.[0-9]+)?").matcher(line);
            ArrayList<Double> values = new ArrayList<>();
            while (matcher.find()) {
                try { values.add(Double.parseDouble(matcher.group())); }
                catch (NumberFormatException ignored) { }
            }
            if (values.size() < 2) continue;
            try {
                String name = line.replaceAll("[-+]?(?:[0-9]{4,})(?:\\.[0-9]+)?", "").trim();
                JSONObject point = new JSONObject();
                point.put("name", name.isEmpty() ? "P" + (points.length() + 1) : name);
                point.put("e", values.get(values.size() - 2));
                point.put("n", values.get(values.size() - 1));
                points.put(point);
            } catch (Exception ignored) { }
        }
        if (points.length() < 1 && !planMode) {
            status.setText("أدخل نقطة واحدة على الأقل، وكل نقطة تحتوي E وN بالمتر.");
            return;
        }
        if (planMode && photo == null) {
            status.setText("اختر صورة المخطط أو التقطها بالكاميرا أولاً، ثم اضغط اعتماد وإرسال.");
            return;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("zone", zoneSpinner.getSelectedItemPosition() + 1);
            payload.put("hemisphere", hemisphereSpinner.getSelectedItemPosition() == 0 ? "N" : "S");
            payload.put("points", points);
            Intent result = new Intent();
            if (planMode) {
                JSONObject plan = new JSONObject();
                plan.put("zone", zoneSpinner.getSelectedItemPosition() + 1);
                plan.put("hemisphere", hemisphereSpinner.getSelectedItemPosition() == 0 ? "N" : "S");
                plan.put("dimensions_text", planDimensions.getText().toString());
                plan.put("text_items", recognizedTextItems);
                plan.put("points", points);
                if (photo != null) plan.put("image_data_url", encodePaperPlanImageDataUrl());
                result.putExtra("paper_plan", plan.toString());
            }
            if (points.length() > 0 && !planMode) result.putExtra("coordinate_points", payload.toString());
            setResult(RESULT_OK, result);
            finish();
        } catch (Exception e) {
            status.setText("تعذر تجهيز الإحداثيات: " + e.getMessage());
        }
    }

    @Override protected void onDestroy() {
        if (photo != null && !photo.isRecycled()) photo.recycle();
        super.onDestroy();
    }
}
