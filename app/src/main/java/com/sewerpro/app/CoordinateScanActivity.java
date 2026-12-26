package com.sewerpro.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.ActivityNotFoundException;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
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
        zoneSpinner = new Spinner(this);
        String[] zones = new String[60];
        for (int i = 0; i < 60; i++) zones[i] = "UTM Zone " + (i + 1);
        ArrayAdapter<String> zoneAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, zones) {
            @Override public android.view.View getView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getView(position, convertView, parent);
                label.setTextColor(0xffffffff); label.setBackgroundColor(0xff26384b); label.setPadding(12,10,12,10); return label;
            }
            @Override public android.view.View getDropDownView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getDropDownView(position, convertView, parent);
                label.setTextColor(0xffffffff); label.setBackgroundColor(0xff26384b); label.setPadding(16,14,16,14); return label;
            }
        };
        zoneAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        zoneSpinner.setAdapter(zoneAdapter); zoneSpinner.setBackgroundColor(0xff26384b); zoneSpinner.setSelection(37);
        hemisphereSpinner = new Spinner(this);
        ArrayAdapter<String> hemisphereAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item,
                new String[]{"نصف الكرة الشمالي (N)", "نصف الكرة الجنوبي (S)"}) {
            @Override public android.view.View getView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getView(position, convertView, parent);
                label.setTextColor(0xffffffff); label.setBackgroundColor(0xff26384b); label.setPadding(12,10,12,10); return label;
            }
            @Override public android.view.View getDropDownView(int position, android.view.View convertView, android.view.ViewGroup parent) {
                TextView label = (TextView) super.getDropDownView(position, convertView, parent);
                label.setTextColor(0xffffffff); label.setBackgroundColor(0xff26384b); label.setPadding(16,14,16,14); return label;
            }
        };
        hemisphereAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        hemisphereSpinner.setAdapter(hemisphereAdapter); hemisphereSpinner.setBackgroundColor(0xff26384b);
        settings.addView(zoneSpinner, new LinearLayout.LayoutParams(0, -2, 1));
        settings.addView(hemisphereSpinner, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(settings);

        rows = new EditText(this);
        rows.setTextColor(0xffffffff);
        rows.setHintTextColor(0xffb8c4d2);
        rows.setHint("راجع وعدّل كل نقطة بسطر مستقل: الاسم E N");
        rows.setMinLines(5);
        rows.setGravity(Gravity.TOP | Gravity.START);
        rows.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        root.addView(rows, new LinearLayout.LayoutParams(-1, 0, 2));

        Button read = new Button(this); read.setText("قراءة الإحداثيات"); styleActionButton(read, 0xff263f58);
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

        camera.setOnClickListener(v -> takePhoto());
        gallery.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            startActivityForResult(Intent.createChooser(pick, "اختيار صورة الإحداثيات"), GALLERY);
        });
        read.setOnClickListener(v -> recognize());
        accept.setOnClickListener(v -> acceptPoints());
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
        status.setText("جارٍ استخراج النص والإحداثيات...");
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                .process(InputImage.fromBitmap(photo, 0))
                .addOnSuccessListener(result -> {
                    StringBuilder rawText = new StringBuilder();
                    StringBuilder candidates = new StringBuilder();
                    String pendingLine = null;
                    int found = 0;
                    for (Text.TextBlock block : result.getTextBlocks()) {
                        for (Text.Line line : block.getLines()) {
                            String value = normalizeDigits(line.getText())
                                    .replace('،', ',')
                                    .replace('٫', '.')
                                    .replace('٬', ',')
                                    .trim();
                            if (value.isEmpty()) continue;
                            if (rawText.length() > 0) rawText.append('\n');
                            rawText.append(value);

                            Matcher matcher = NUMBER.matcher(value);
                            ArrayList<String> nums = new ArrayList<>();
                            while (matcher.find()) nums.add(matcher.group().replace(",", ""));
                            if (nums.size() >= 2) {
                                if (pendingLine != null) {
                                    candidates.append(pendingLine).append('\n');
                                    pendingLine = null;
                                }
                                candidates.append(value).append('\n');
                                found++;
                            } else if (nums.size() == 1) {
                                if (pendingLine == null) {
                                    pendingLine = value;
                                } else {
                                    candidates.append(pendingLine).append(' ').append(value).append('\n');
                                    pendingLine = null;
                                    found++;
                                }
                            }
                        }
                    }
                    if (pendingLine != null) {
                        if (candidates.length() > 0) candidates.append(pendingLine).append('\n');
                    }
                    if (candidates.length() > 0) {
                        rows.setText(candidates.toString().trim());
                        status.setText("تم التقاط " + found + " سطر/أزواج محتملة. راجع E وN وصححها قبل الاعتماد.");
                    } else if (rawText.length() > 0) {
                        rows.setText(rawText.toString());
                        status.setText("تمت قراءة النص، لكن لم أتعرف على زوج إحداثيات واضح. النص المستخرج ظاهر أدناه؛ صحح الأرقام يدوياً.");
                    } else {
                        rows.setText("");
                        status.setText("لم يتمكن محرك القراءة من تمييز نص في الصورة. قرّب الورقة، حسّن الإضاءة، واجعل الأرقام واضحة.");
                    }
                })
                .addOnFailureListener(error -> status.setText("فشلت قراءة الصورة: " + error.getMessage()));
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
        if (points.length() < 1) {
            status.setText("أدخل نقطة واحدة على الأقل، وكل نقطة تحتوي E وN بالمتر.");
            return;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("zone", zoneSpinner.getSelectedItemPosition() + 1);
            payload.put("hemisphere", hemisphereSpinner.getSelectedItemPosition() == 0 ? "N" : "S");
            payload.put("points", points);
            Intent result = new Intent();
            result.putExtra("coordinate_points", payload.toString());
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
