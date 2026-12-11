package com.sewerpro.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.PermissionRequest;
import android.content.pm.PackageManager;
import android.webkit.ConsoleMessage;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewAssetLoader;
import android.widget.Toast;
import android.speech.RecognizerIntent;
import org.json.JSONObject;
import java.util.ArrayList;
import java.io.OutputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {
    private static final int REQUEST_OPEN_JSON = 701;
    private static final int REQUEST_SAVE_FILE = 702;
    private static final int REQUEST_MIC_PERMISSION = 703;
    private static final int REQUEST_NATIVE_SPEECH_PERMISSION = 704;
    private static final int REQUEST_NATIVE_SPEECH = 705;
    private static final int REQUEST_MAP_LOCATION = 706;
    private android.webkit.GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private String pendingSpeechLanguage = "ar-IQ";
    private PermissionRequest pendingWebPermissionRequest;
    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private ValueCallback<Uri[]> filePathCallback;
    private byte[] pendingSaveBytes;
    private String pendingSaveMime = "application/octet-stream";
    private String pendingSaveName = "SEWER_PRO_file";

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF06264D);
        getWindow().setNavigationBarColor(0xFF06264D);
        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        webView = new WebView(this);
        WebView.setWebContentsDebuggingEnabled(true);
        webView.setBackgroundColor(0xFFEEF3F8);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setGeolocationEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.getSettings().setAllowContentAccess(true);
        webView.getSettings().setBuiltInZoomControls(false);
        webView.getSettings().setDisplayZoomControls(false);
        webView.getSettings().setUseWideViewPort(true);
        webView.getSettings().setLoadWithOverviewMode(true);
        webView.addJavascriptInterface(new SewerNativeBridge(), "SewerNative");
        webView.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return assetLoader.shouldInterceptRequest(Uri.parse(url));
            }
            @Override public void onPageFinished(WebView view, String url) { super.onPageFinished(view, url); Log.i("ARKAN_WEB", "Page loaded: " + url); }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) { super.onReceivedError(view, request, error); Log.e("ARKAN_WEB", "Load error: " + request.getUrl() + " / " + error.getDescription()); }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if ("file".equals(uri.getScheme()) || "about".equals(uri.getScheme())) return false;
                return !"https".equals(uri.getScheme());
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    boolean audioRequested = false;
                    for (String resource : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) audioRequested = true;
                        else { request.deny(); return; }
                    }
                    if (!audioRequested) { request.deny(); return; }
                    if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                    } else {
                        if (pendingWebPermissionRequest != null) pendingWebPermissionRequest.deny();
                        pendingWebPermissionRequest = request;
                        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQUEST_MIC_PERMISSION);
                    }
                });
            }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, android.webkit.GeolocationPermissions.Callback callback) {
                runOnUiThread(() -> {
                    if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        callback.invoke(origin, true, false);
                    } else {
                        pendingGeoOrigin = origin;
                        pendingGeoCallback = callback;
                        requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST_MAP_LOCATION);
                    }
                });
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebPermissionRequest == request) pendingWebPermissionRequest = null;
            }
            @Override public boolean onConsoleMessage(ConsoleMessage message) { Log.e("ARKAN_JS", message.message() + " -- " + message.sourceId() + ":" + message.lineNumber()); return true; }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                String[] accepted = params.getAcceptTypes();
                if (accepted != null && accepted.length > 0) intent.putExtra(Intent.EXTRA_MIME_TYPES, accepted);
                try { startActivityForResult(intent, REQUEST_OPEN_JSON); }
                catch (ActivityNotFoundException e) { filePathCallback = null; callback.onReceiveValue(null); Toast.makeText(MainActivity.this, "تعذر فتح مستعرض الملفات", Toast.LENGTH_LONG).show(); }
                return true;
            }
        });
        setContentView(webView);
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private class SewerNativeBridge {
        @JavascriptInterface public void startSpeechRecognition(String language) {
            runOnUiThread(() -> {
                pendingSpeechLanguage = (language == null || language.isEmpty()) ? "ar-IQ" : language;
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQUEST_NATIVE_SPEECH_PERMISSION);
                } else launchNativeSpeechRecognition();
            });
        }

        @JavascriptInterface public void fetchMapData(String query, String callbackId) {
            new Thread(() -> {
                String result = null;
                String lastError = "تعذر الاتصال بخوادم OpenStreetMap";
                // Free public Overpass instances. If POST is rejected with 403,
                // retry the same query as GET, then continue to the next instance.
                String[] endpoints = {
                    "https://ovp.dresel.systems/api-as/interpreter",
                    "https://overpass.private.coffee/api/interpreter",
                    "https://maps.vk.com/osm/tools/overpass/api/",
                    "https://overpass-api.de/api/interpreter"
                };
                String encodedQuery = null;
                try { encodedQuery = java.net.URLEncoder.encode(query, "UTF-8"); }
                catch (Exception ignored) { lastError = "تعذر تجهيز طلب بيانات الخريطة"; }
                for (String endpoint : endpoints) {
                    if (result != null || encodedQuery == null) break;
                    // POST is preferred; GET is a compatibility fallback for 403/405 responses.
                    String[] methods = {"POST", "GET"};
                    for (String method : methods) {
                        HttpURLConnection connection = null;
                        try {
                            String requestUrl = "GET".equals(method) ? endpoint + "?data=" + encodedQuery : endpoint;
                            connection = (HttpURLConnection) new URL(requestUrl).openConnection();
                            connection.setRequestMethod(method);
                            connection.setConnectTimeout(9000);
                            connection.setReadTimeout(15000);
                            connection.setRequestProperty("Accept", "application/json");
                            connection.setRequestProperty("User-Agent", "ARKAN-SURVEY-Android/1.0 (OpenStreetMap data client)");
                            connection.setRequestProperty("Referer", "https://www.openstreetmap.org/");
                            if ("POST".equals(method)) {
                                connection.setDoOutput(true);
                                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                                byte[] payload = ("data=" + encodedQuery).getBytes("UTF-8");
                                try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
                            }
                            int code = connection.getResponseCode();
                            if (code >= 200 && code < 300) {
                                try (InputStream stream = connection.getInputStream();
                                     BufferedReader reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"))) {
                                    StringBuilder body = new StringBuilder();
                                    String line;
                                    while ((line = reader.readLine()) != null) body.append(line);
                                    String candidate = body.toString();
                                    if (candidate.startsWith("{")) {
                                        result = candidate;
                                        break;
                                    }
                                    lastError = "خادم الخرائط لم يُرجع بيانات JSON.";
                                }
                            } else {
                                lastError = "خادم الخرائط ردّ برمز " + code;
                                if (code == 403) {
                                    lastError = "الخادم رفض طريقة الاتصال (403)، أجرب طريقة اتصال بديلة.";
                                    // A GET fallback is attempted immediately after a POST 403.
                                    if ("GET".equals(method)) break;
                                } else if (code == 429) {
                                    lastError = "خادم الخرائط مزدحم حالياً (429). أجرب خادماً آخر.";
                                    try { Thread.sleep(1800); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                                    break;
                                } else if (code == 502 || code == 503 || code == 504) {
                                    lastError = "خادم الخرائط غير متاح مؤقتاً (" + code + "). أجرب خادماً آخر.";
                                    try { Thread.sleep(900); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                                    break;
                                } else if ("GET".equals(method)) {
                                    break;
                                }
                            }
                        } catch (Exception ex) {
                            lastError = ex.getMessage() == null ? "فشل الاتصال بخادم الخرائط" : ex.getMessage();
                            if ("GET".equals(method)) break;
                        } finally {
                            if (connection != null) connection.disconnect();
                        }
                    }
                }
                final String response = result != null ? result : "{\"error\":" + JSONObject.quote(lastError + " — حاول مجدداً بعد قليل.") + "}";
                runOnUiThread(() -> {
                    if (webView != null) {
                        String key = JSONObject.quote(callbackId);
                        webView.evaluateJavascript("window.arkanMapDataCallbacks && window.arkanMapDataCallbacks[" + key + "] && window.arkanMapDataCallbacks[" + key + "](" + JSONObject.quote(response) + ")", null);
                    }
                });
            }, "ARKAN-OSM-download").start();
        }

        @JavascriptInterface public void saveFile(String fileName, String mimeType, String base64) {
            runOnUiThread(() -> {
                try {
                    pendingSaveBytes = Base64.decode(base64, Base64.DEFAULT);
                    pendingSaveMime = (mimeType == null || mimeType.isEmpty()) ? "application/octet-stream" : mimeType;
                    pendingSaveName = (fileName == null || fileName.isEmpty()) ? "SEWER_PRO_file" : fileName;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType(pendingSaveMime);
                    intent.putExtra(Intent.EXTRA_TITLE, pendingSaveName);
                    startActivityForResult(intent, REQUEST_SAVE_FILE);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر تجهيز الملف للحفظ", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void openOfflineMaps() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(MainActivity.this, OfflineMapsActivity.class));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر فتح شاشة الخرائط دون إنترنت", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void printPage() {
            runOnUiThread(() -> {
                try {
                    PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    String jobName = "SEWER PRO report";
                    printManager.print(jobName, webView.createPrintDocumentAdapter(jobName), new PrintAttributes.Builder().build());
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذرت الطباعة على هذا الجهاز", Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    private void launchNativeSpeechRecognition() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, pendingSpeechLanguage);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, pendingSpeechLanguage);
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            startActivityForResult(intent, REQUEST_NATIVE_SPEECH);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "خدمة التعرف الصوتي غير مثبتة. ثبّت أو حدّث تطبيق Google.", Toast.LENGTH_LONG).show();
            webView.evaluateJavascript("window.onNativeSpeechError && window.onNativeSpeechError('unavailable')", null);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر بدء التعرف الصوتي", Toast.LENGTH_LONG).show();
            webView.evaluateJavascript("window.onNativeSpeechError && window.onNativeSpeechError('start')", null);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MAP_LOCATION) {
            boolean granted = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (pendingGeoCallback != null) {
                pendingGeoCallback.invoke(pendingGeoOrigin, granted, false);
                pendingGeoCallback = null;
                pendingGeoOrigin = null;
            }
            if (!granted) Toast.makeText(this, "اسمح للتطبيق بالوصول إلى الموقع لتفعيل GPS", Toast.LENGTH_LONG).show();
            return;
        }
        if (requestCode == REQUEST_NATIVE_SPEECH_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) launchNativeSpeechRecognition();
            else Toast.makeText(this, "اسمح للتطبيق باستخدام المايكروفون أولاً", Toast.LENGTH_LONG).show();
            return;
        }
        if (requestCode == REQUEST_MIC_PERMISSION && pendingWebPermissionRequest != null) {
            PermissionRequest request = pendingWebPermissionRequest;
            pendingWebPermissionRequest = null;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            } else {
                request.deny();
                Toast.makeText(this, "يجب السماح باستخدام المايكروفون لتفعيل التحدث الصوتي", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_NATIVE_SPEECH) {
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (matches != null && !matches.isEmpty()) {
                    String spoken = JSONObject.quote(matches.get(0));
                    webView.evaluateJavascript("window.onNativeSpeechResult && window.onNativeSpeechResult(" + spoken + ")", null);
                }
            } else webView.evaluateJavascript("window.onNativeSpeechError && window.onNativeSpeechError('cancel')", null);
            return;
        }
        if (requestCode == REQUEST_OPEN_JSON) {
            if (filePathCallback != null) {
                Uri[] results = null;
                if (resultCode == RESULT_OK && data != null && data.getData() != null) results = new Uri[]{data.getData()};
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
        } else if (requestCode == REQUEST_SAVE_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingSaveBytes != null) {
                try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                    if (out == null) throw new IllegalStateException("No output stream");
                    out.write(pendingSaveBytes);
                    out.flush();
                    Toast.makeText(this, "تم حفظ الملف بنجاح", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show();
                }
            }
            pendingSaveBytes = null;
        }
    }

    @Override public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript("window.SewerAppBack ? window.SewerAppBack() : false", value -> {
                if (!"true".equals(value)) finish();
            });
        } else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (filePathCallback != null) filePathCallback.onReceiveValue(null);
        if (webView != null) { webView.destroy(); webView = null; }
        super.onDestroy();
    }
}
