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
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.PixelCopy;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
import androidx.core.content.FileProvider;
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
    private static final int REQUEST_COORDINATE_SCAN = 707;
    private static final int REQUEST_SEWER_PIPE_SCAN = 708;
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
        // Required for drawing the complete WebView document into a PDF canvas.
        WebView.enableSlowWholeDocumentDraw();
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
                Uri uri = request.getUrl();
                android.webkit.WebResourceResponse local = assetLoader.shouldInterceptRequest(uri);
                if (local != null) return local;
                return interceptArcGisTile(uri.toString());
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                Uri uri = Uri.parse(url);
                android.webkit.WebResourceResponse local = assetLoader.shouldInterceptRequest(uri);
                if (local != null) return local;
                return interceptArcGisTile(url);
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
            // Android WebView does not show JavaScript confirm() dialogs unless
            // the host activity explicitly handles onJsConfirm. The drawing
            // workflow relies on this choice to save a polygon or open line.
            @Override public boolean onJsConfirm(WebView view, String url, String message, android.webkit.JsResult result) {
                runOnUiThread(() -> {
                    AlertDialog dialog = new AlertDialog.Builder(MainActivity.this)
                            .setTitle("تأكيد نوع الرسم")
                            .setMessage(message)
                            .setPositiveButton("نعم", (d, which) -> result.confirm())
                            .setNegativeButton("لا", (d, which) -> result.cancel())
                            .create();
                    dialog.setOnCancelListener(d -> result.cancel());
                    dialog.show();
                });
                return true;
            }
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

    /*
     * ArcGIS raster tiles are fetched by MapLibre inside WebView. Some Android
     * WebView/network combinations reject cross-origin tile fetches with the
     * opaque "Failed to fetch (0)" error. Fetch ArcGIS tiles natively and
     * return the image with permissive CORS headers to the embedded map.
     */
    // Persistent on-disk cache for high-resolution Esri and Wayback raster tiles.
    // Tiles are immutable for a given URL, so cached originals retain full resolution.
    private java.io.File tileCacheFile(String address) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(address.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte b : hash) key.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            java.io.File dir = new java.io.File(getCacheDir(), "arkan_highres_tiles_v1");
            if (!dir.exists()) dir.mkdirs();
            return new java.io.File(dir, key.toString() + ".tile");
        } catch (Exception e) {
            Log.w("ARKAN_TILE_CACHE", "Cannot create tile cache key", e);
            return null;
        }
    }

    private String detectRasterMime(byte[] body) {
        if (body == null) return null;
        if (body.length >= 8 && body[0] == (byte)0x89 && body[1] == 0x50
                && body[2] == 0x4e && body[3] == 0x47
                && body[4] == 0x0d && body[5] == 0x0a
                && body[6] == 0x1a && body[7] == 0x0a) return "image/png";
        if (body.length >= 3 && body[0] == (byte)0xff
                && body[1] == (byte)0xd8 && body[2] == (byte)0xff) return "image/jpeg";
        // SVG/XML/HTML/JSON error payloads are deliberately rejected as map tiles.
        return null;
    }

    private byte[] readCachedTile(String address) {
        java.io.File file = tileCacheFile(address);
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > 8L * 1024L * 1024L) return null;
        try (InputStream in = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192]; int n;
            while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
            byte[] bytes = out.toByteArray();
            if (detectRasterMime(bytes) == null) { file.delete(); return null; }
            file.setLastModified(System.currentTimeMillis());
            return bytes;
        } catch (Exception e) {
            Log.w("ARKAN_TILE_CACHE", "Cached tile read failed", e);
            return null;
        }
    }

    private void writeCachedTile(String address, byte[] body) {
        if (detectRasterMime(body) == null) return;
        java.io.File file = tileCacheFile(address);
        if (file == null) return;
        java.io.File temp = new java.io.File(file.getParentFile(), file.getName() + "." + Thread.currentThread().getId() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            out.write(body); out.flush();
            if (!temp.renameTo(file)) {
                try (java.io.FileInputStream in = new java.io.FileInputStream(temp);
                     java.io.FileOutputStream copy = new java.io.FileOutputStream(file)) {
                    byte[] chunk = new byte[8192]; int n;
                    while ((n = in.read(chunk)) != -1) copy.write(chunk, 0, n);
                }
                temp.delete();
            }
            trimTileCache(file.getParentFile());
        } catch (Exception e) {
            temp.delete();
            Log.w("ARKAN_TILE_CACHE", "Cached tile write failed", e);
        }
    }

    private void trimTileCache(java.io.File dir) {
        try {
            java.io.File[] files = dir.listFiles();
            if (files == null) return;
            long total = 0;
            for (java.io.File f : files) if (f.isFile() && f.getName().endsWith(".tile")) total += f.length();
            // Keep up to 256 MB of original-resolution tiles; evict least recently used first.
            if (total <= 256L * 1024L * 1024L) return;
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (java.io.File f : files) {
                if (!f.isFile() || !f.getName().endsWith(".tile")) continue;
                if (total <= 220L * 1024L * 1024L) break;
                long size = f.length();
                if (f.delete()) total -= size;
            }
        } catch (Exception e) {
            Log.w("ARKAN_TILE_CACHE", "Tile cache cleanup failed", e);
        }
    }

    private android.webkit.WebResourceResponse interceptArcGisTile(String address) {
        if (address == null) return null;
        final Uri uri;
        try { uri = Uri.parse(address); }
        catch (Exception ignored) { return null; }

        String host = uri.getHost();
        String path = uri.getPath();
        boolean allowedHost = "services.arcgisonline.com".equalsIgnoreCase(host)
                || "server.arcgisonline.com".equalsIgnoreCase(host)
                || "wayback.maptiles.arcgis.com".equalsIgnoreCase(host);
        // Only proxy actual raster tile requests, not every ArcGIS REST endpoint.
        if (!allowedHost || path == null || !path.contains("/MapServer/tile/")) return null;

        // Serve a previously downloaded full-resolution PNG/JPEG tile immediately.
        byte[] cachedTile = readCachedTile(address);
        if (cachedTile != null) {
            String cachedMime = detectRasterMime(cachedTile);
            java.util.Map<String, String> cachedHeaders = new java.util.HashMap<>();
            cachedHeaders.put("Access-Control-Allow-Origin", "*");
            cachedHeaders.put("Cache-Control", "public, max-age=2592000");
            cachedHeaders.put("Content-Type", cachedMime);
            Log.i("ARKAN_TILE_CACHE", "HIT " + cachedMime + " " + cachedTile.length + " bytes");
            return new android.webkit.WebResourceResponse(cachedMime, null, 200, "OK",
                    cachedHeaders, new java.io.ByteArrayInputStream(cachedTile));
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "ARKAN-SURVEY-Android/1.0");
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
            connection.setRequestProperty("Accept-Encoding", "identity");

            int code = connection.getResponseCode();
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, OPTIONS");
            headers.put("Cache-Control", "public, max-age=86400");

            InputStream responseStream = (code >= 200 && code < 300)
                    ? connection.getInputStream() : connection.getErrorStream();
            if (responseStream == null) responseStream = new java.io.ByteArrayInputStream(new byte[0]);

            // Read the complete response BEFORE disconnecting. Returning the
            // live HttpURLConnection stream and disconnecting in finally
            // closes it before WebView/MapLibre can decode the tile.
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            try (InputStream input = responseStream) {
                byte[] chunk = new byte[8192];
                int count;
                while ((count = input.read(chunk)) != -1) buffer.write(chunk, 0, count);
            }

            byte[] body = buffer.toByteArray();
            if (code >= 200 && code < 300) {
                String mime = detectRasterMime(body);
                if (mime == null) {
                    Log.e("ARKAN_TILE", "ArcGIS returned unsupported/non-raster tile: bytes="
                            + body.length + ", type=" + connection.getContentType()
                            + ", url=" + address);
                    return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                            502, "Unsupported tile format; PNG/JPEG required", headers,
                            new java.io.ByteArrayInputStream(body));
                }
                writeCachedTile(address, body);
                headers.put("Cache-Control", "public, max-age=2592000");
                Log.i("ARKAN_TILE", "Tile OK: " + mime + ", " + body.length + " bytes");
                return new android.webkit.WebResourceResponse(mime, null, 200, "OK",
                        headers, new java.io.ByteArrayInputStream(body));
            }

            Log.e("ARKAN_TILE", "ArcGIS tile HTTP " + code + " for " + address);
            return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                    (code >= 400 && code <= 599) ? code : 502, "ArcGIS tile HTTP error",
                    headers, new java.io.ByteArrayInputStream(body));
        } catch (Exception ex) {
            Log.e("ARKAN_TILE", "Primary ArcGIS tile request failed: " + address, ex);
            // Retry the same tile through Esri's alternate public host. The
            // native proxy is already handling CORS, so this fallback is safe.
            HttpURLConnection fallback = null;
            try {
                String alternate = address.replaceFirst(
                        "(?i)://services\\.arcgisonline\\.com",
                        "://server.arcgisonline.com");
                if (alternate.equals(address)) {
                    alternate = address.replaceFirst(
                            "(?i)://server\\.arcgisonline\\.com",
                            "://services.arcgisonline.com");
                }
                fallback = (HttpURLConnection) new URL(alternate).openConnection();
                fallback.setRequestMethod("GET");
                fallback.setConnectTimeout(12000);
                fallback.setReadTimeout(18000);
                fallback.setInstanceFollowRedirects(true);
                fallback.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
                fallback.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
                fallback.setRequestProperty("Accept-Encoding", "identity");
                int fallbackCode = fallback.getResponseCode();
                if (fallbackCode >= 200 && fallbackCode < 300) {
                    byte[] fallbackBody;
                    try (InputStream in = fallback.getInputStream();
                         java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                        byte[] chunk = new byte[8192]; int n;
                        while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
                        fallbackBody = out.toByteArray();
                    }
                    String fallbackMime = detectRasterMime(fallbackBody);
                    if (fallbackMime != null) {
                        writeCachedTile(address, fallbackBody);
                        java.util.Map<String, String> h = new java.util.HashMap<>();
                        h.put("Access-Control-Allow-Origin", "*");
                        h.put("Cache-Control", "public, max-age=2592000");
                        h.put("Content-Type", fallbackMime);
                        Log.i("ARKAN_TILE", "Fallback tile OK: " + fallbackMime + ", " + fallbackBody.length + " bytes");
                        return new android.webkit.WebResourceResponse(fallbackMime, null, 200, "OK", h,
                                new java.io.ByteArrayInputStream(fallbackBody));
                    }
                }
                Log.e("ARKAN_TILE", "Alternate ArcGIS host failed, HTTP " + fallbackCode + ", URL " + alternate);
            } catch (Exception fallbackError) {
                Log.e("ARKAN_TILE", "Alternate ArcGIS host exception", fallbackError);
            } finally {
                if (fallback != null) fallback.disconnect();
            }
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            String reason = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "network error" : ex.getMessage());
            if (reason.length() > 120) reason = reason.substring(0, 120);
            byte[] message = ("ArcGIS tile request failed: " + reason)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return new android.webkit.WebResourceResponse("text/plain", "UTF-8", 502,
                    "Tile proxy error: " + reason, headers, new java.io.ByteArrayInputStream(message));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }


    /*
     * MapTiler styles, sprites, glyphs and raster tiles are fetched by MapLibre
     * inside WebView. Fetch these resources natively as well so WebView CORS /
     * opaque fetch failures do not prevent the map style from loading.
     */
    private android.webkit.WebResourceResponse interceptMapTilerResource(String address) {
        if (address == null) return null;
        final Uri uri;
        try { uri = Uri.parse(address); } catch (Exception ignored) { return null; }
        if (!"api.maptiler.com".equalsIgnoreCase(uri.getHost())
                || !"https".equalsIgnoreCase(uri.getScheme())) return null;

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "ARKAN-SEWER-PRO-Android/1.0");
            connection.setRequestProperty("Accept", "*/*");
            connection.setRequestProperty("Accept-Encoding", "identity");
            int code = connection.getResponseCode();
            InputStream stream = (code >= 200 && code < 300)
                    ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) stream = new java.io.ByteArrayInputStream(new byte[0]);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (InputStream in = stream) {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            byte[] body = out.toByteArray();
            String contentType = connection.getContentType();
            String mime = "application/octet-stream";
            String encoding = null;
            if (contentType != null) {
                String[] parts = contentType.split(";");
                if (parts.length > 0 && !parts[0].trim().isEmpty()) mime = parts[0].trim();
                for (int i = 1; i < parts.length; i++) {
                    String part = parts[i].trim();
                    if (part.toLowerCase(java.util.Locale.ROOT).startsWith("charset=")) {
                        encoding = part.substring(8).replace("\"", "").trim();
                    }
                }
            }
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, OPTIONS");
            headers.put("Cache-Control", "public, max-age=3600");
            headers.put("Content-Type", mime);
            if (code >= 200 && code < 300) {
                Log.i("ARKAN_MAPTILER", "Resource OK " + code + " " + mime + " bytes=" + body.length + " " + uri.getPath());
                return new android.webkit.WebResourceResponse(mime, encoding, code, "OK",
                        headers, new java.io.ByteArrayInputStream(body));
            }
            String preview = new String(body, java.nio.charset.StandardCharsets.UTF_8);
            if (preview.length() > 240) preview = preview.substring(0, 240);
            Log.e("ARKAN_MAPTILER", "HTTP " + code + " " + uri.getPath() + " response=" + preview);
            return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                    code >= 400 && code <= 599 ? code : 502, "MapTiler HTTP " + code,
                    headers, new java.io.ByteArrayInputStream(body));
        } catch (Exception ex) {
            String reason = ex.getClass().getSimpleName() + ": "
                    + (ex.getMessage() == null ? "network error" : ex.getMessage());
            Log.e("ARKAN_MAPTILER", "Native MapTiler request failed: " + address, ex);
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            byte[] body = ("MapTiler proxy error: " + reason).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return new android.webkit.WebResourceResponse("text/plain", "UTF-8", 502,
                    "MapTiler proxy error", headers, new java.io.ByteArrayInputStream(body));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private class SewerNativeBridge {
        @JavascriptInterface public void openSewerPipeScanner() { runOnUiThread(() -> { Intent intent = new Intent(MainActivity.this, SewerPipeScanActivity.class); startActivityForResult(intent, REQUEST_SEWER_PIPE_SCAN); }); }
        @JavascriptInterface public void openCoordinateScanner() { runOnUiThread(() -> { Intent intent = new Intent(MainActivity.this, CoordinateScanActivity.class); intent.putExtra("paper_plan_mode", true); startActivityForResult(intent, REQUEST_COORDINATE_SCAN); }); }

        @JavascriptInterface public void openLandAr(String geometryJson) {
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(MainActivity.this, ArLandActivity.class);
                    intent.putExtra("geometry", geometryJson == null ? "{}" : geometryJson);
                    startActivity(intent);
                } catch (Exception e) {
                    Log.e("SEWER_AR", "Cannot launch AR land activity", e);
                    Toast.makeText(MainActivity.this, "تعذر فتح الواقع المعزز: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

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

        @JavascriptInterface public void captureMapPreview(String callbackId, float x, float y, float width, float height) {
            runOnUiThread(() -> {
                try {
                    if (webView == null || width < 10 || height < 10) throw new IllegalStateException("Map preview area is unavailable");
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        captureMapPreviewLegacy(callbackId, x, y, width, height);
                        return;
                    }
                    float scale = webView.getScale();
                    int[] location = new int[2];
                    webView.getLocationInWindow(location);
                    int left = Math.max(0, Math.round(location[0] + x * scale));
                    int top = Math.max(0, Math.round(location[1] + y * scale));
                    int right = Math.min(webView.getWidth() + location[0], Math.round(location[0] + (x + width) * scale));
                    int bottom = Math.min(webView.getHeight() + location[1], Math.round(location[1] + (y + height) * scale));
                    Rect source = new Rect(left, top, right, bottom);
                    if (source.width() < 64 || source.height() < 64) throw new IllegalStateException("Invalid map preview bounds");
                    Bitmap bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888);
                    PixelCopy.request(getWindow(), source, bitmap, result -> {
                        try {
                            if (result != PixelCopy.SUCCESS) {
                                bitmap.recycle();
                                Log.e("ARKAN_LAYOUT", "PixelCopy failed with code " + result);
                                captureMapPreviewLegacy(callbackId, x, y, width, height);
                                return;
                            }
                            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out);
                            bitmap.recycle();
                            String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                            String script = "window.arkanLayoutNativeCapture && window.arkanLayoutNativeCapture("
                                    + JSONObject.quote(callbackId) + "," + JSONObject.quote(dataUrl) + ")";
                            if (webView != null) webView.evaluateJavascript(script, null);
                        } catch (Exception e) {
                            Log.e("ARKAN_LAYOUT", "PixelCopy encode failed", e);
                            captureMapPreviewLegacy(callbackId, x, y, width, height);
                        }
                    }, new Handler(Looper.getMainLooper()));
                } catch (Exception e) {
                    Log.e("ARKAN_LAYOUT", "Native map preview capture failed", e);
                    captureMapPreviewLegacy(callbackId, x, y, width, height);
                }
            });
        }

        private void captureMapPreviewLegacy(String callbackId, float x, float y, float width, float height) {
            try {
                if (webView == null) throw new IllegalStateException("WebView unavailable");
                float scale = webView.getScale();
                int left = Math.max(0, Math.round(x * scale));
                int top = Math.max(0, Math.round(y * scale));
                int right = Math.min(webView.getWidth(), Math.round((x + width) * scale));
                int bottom = Math.min(webView.getHeight(), Math.round((y + height) * scale));
                if (right <= left || bottom <= top) throw new IllegalStateException("Invalid legacy preview bounds");
                Bitmap whole = Bitmap.createBitmap(webView.getWidth(), webView.getHeight(), Bitmap.Config.ARGB_8888);
                webView.draw(new Canvas(whole));
                Bitmap crop = Bitmap.createBitmap(whole, left, top, right - left, bottom - top);
                whole.recycle();
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                crop.compress(Bitmap.CompressFormat.JPEG, 94, out);
                crop.recycle();
                String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                String script = "window.arkanLayoutNativeCapture && window.arkanLayoutNativeCapture("
                        + JSONObject.quote(callbackId) + "," + JSONObject.quote(dataUrl) + ")";
                if (webView != null) webView.evaluateJavascript(script, null);
            } catch (Exception e) {
                Log.e("ARKAN_LAYOUT", "Legacy map preview capture failed", e);
                if (webView != null) webView.evaluateJavascript("window.arkanLayoutNativeCapture && window.arkanLayoutNativeCapture("
                        + JSONObject.quote(callbackId) + ", '')", null);
            }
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

        @JavascriptInterface public void shareFile(String fileName, String mimeType, String base64) {
            runOnUiThread(() -> {
                try {
                    byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                    java.io.File dir = new java.io.File(getCacheDir(), "shared_exports");
                    if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Cannot create export folder");
                    String safeName = (fileName == null || fileName.trim().isEmpty()) ? "ARKAN_SURVEY_Layout.png" : fileName.replaceAll("[^A-Za-z0-9._-]", "_");
                    java.io.File outFile = new java.io.File(dir, safeName);
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(outFile)) {
                        out.write(bytes);
                        out.flush();
                    }
                    Uri contentUri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", outFile);
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType((mimeType == null || mimeType.isEmpty()) ? "application/octet-stream" : mimeType);
                    share.putExtra(Intent.EXTRA_STREAM, contentUri);
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "مشاركة لوحة ARKAN SURVEY"));
                } catch (Exception e) {
                    Log.e("ARKAN_EXPORT", "Share failed", e);
                    Toast.makeText(MainActivity.this, "تعذرت مشاركة الملف", Toast.LENGTH_LONG).show();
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

        @JavascriptInterface public void sharePageAsPdf(String fileName) {
            runOnUiThread(() -> webView.postDelayed(() -> {
                try {
                    webView.invalidate();
                    webView.requestLayout();
                    int width = webView.getWidth();
                    int contentHeight = (int) Math.ceil(webView.getContentHeight() * webView.getScale());
                    if (width <= 0 || contentHeight <= 0) throw new IllegalStateException("Page is not ready");
                    int oldWidth = webView.getWidth();
                    int oldHeight = webView.getHeight();
                    webView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    webView.layout(0, 0, width, Math.max(contentHeight, webView.getMeasuredHeight()));
                    int fullHeight = Math.max(contentHeight, webView.getHeight());
                    android.graphics.pdf.PdfDocument document = new android.graphics.pdf.PdfDocument();
                    final int pageWidth = 842, pageHeight = 595; // A4 landscape
                    float scale = pageWidth / (float) width;
                    int sourcePageHeight = Math.max(1, (int) (pageHeight / scale));
                    int pageCount = (int) Math.ceil(fullHeight / (double) sourcePageHeight);
                    for (int pageNo = 0; pageNo < pageCount; pageNo++) {
                        android.graphics.pdf.PdfDocument.PageInfo info =
                                new android.graphics.pdf.PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNo + 1).create();
                        android.graphics.pdf.PdfDocument.Page page = document.startPage(info);
                        Canvas canvas = page.getCanvas();
                        canvas.save();
                        canvas.scale(scale, scale);
                        canvas.translate(0, -pageNo * sourcePageHeight);
                        webView.draw(canvas);
                        canvas.restore();
                        document.finishPage(page);
                    }
                    webView.layout(0, 0, oldWidth, oldHeight);
                    java.io.File dir = new java.io.File(getCacheDir(), "shared_exports");
                    if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Cannot create PDF folder");
                    String safeName = (fileName == null || fileName.trim().isEmpty() ? "ARKAN_Report.pdf" : fileName)
                            .replaceAll("[^A-Za-z0-9._-]", "_");
                    if (!safeName.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) safeName += ".pdf";
                    java.io.File pdfFile = new java.io.File(dir, safeName);
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(pdfFile)) { document.writeTo(out); }
                    document.close();
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", pdfFile);
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/pdf");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.putExtra(Intent.EXTRA_SUBJECT, "تقرير ARKAN SURVEY");
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "مشاركة ملف PDF"));
                    webView.evaluateJavascript("window.arkanPdfShareFinished&&window.arkanPdfShareFinished(true)", null);
                } catch (Exception e) {
                    Log.e("ARKAN_PDF", "PDF share failed", e);
                    webView.evaluateJavascript("window.arkanPdfShareFinished&&window.arkanPdfShareFinished(false)", null);
                    Toast.makeText(MainActivity.this, "تعذر إنشاء ملف PDF", Toast.LENGTH_LONG).show();
                }
            }, 350));
        }

        @JavascriptInterface public void exportLandReportHtml(String html, String fileName, boolean share) {
            runOnUiThread(() -> {
                final WebView reportView = new WebView(MainActivity.this);
                final android.widget.FrameLayout host = findViewById(android.R.id.content);
                final int width = Math.max(600, webView.getWidth());
                reportView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                reportView.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
                reportView.getSettings().setJavaScriptEnabled(false);
                reportView.setVerticalScrollBarEnabled(false);
                reportView.setHorizontalScrollBarEnabled(false);
                android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(width, 2);
                host.addView(reportView, lp);
                reportView.setTranslationX(-width - 20);
                reportView.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) {
                        view.postDelayed(() -> {
                            try {
                                int contentHeight = (int) Math.ceil(view.getContentHeight() * view.getScale());
                                if (contentHeight < 100) throw new IllegalStateException("Report HTML is empty");
                                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                        View.MeasureSpec.makeMeasureSpec(contentHeight, View.MeasureSpec.AT_MOST));
                                int fullHeight = Math.max(contentHeight, view.getMeasuredHeight());
                                android.view.ViewGroup.LayoutParams params = view.getLayoutParams();
                                params.height = fullHeight;
                                view.setLayoutParams(params);
                                view.layout(0, 0, width, fullHeight);
                                view.invalidate();

                                String jobName = (fileName == null || fileName.trim().isEmpty()
                                        ? "SEWER PRO Land Report" : fileName.replace(".pdf", ""));
                                // Android's print service applies @media print, A4 landscape and CSS page-break rules.
                                // Unlike manual canvas slicing, this preserves section breaks and table row boundaries.
                                PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                                PrintAttributes attributes = new PrintAttributes.Builder()
                                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asLandscape())
                                        .setResolution(new PrintAttributes.Resolution("sewerpro", "SEWER PRO PDF", 300, 300))
                                        .setMinMargins(new PrintAttributes.Margins(0, 0, 0, 0))
                                        .build();
                                printManager.print(jobName, view.createPrintDocumentAdapter(jobName), attributes);
                                Toast.makeText(MainActivity.this,
                                        "اختر حفظ بصيغة PDF من شاشة الطباعة", Toast.LENGTH_LONG).show();
                            } catch (Exception e) {
                                Log.e("ARKAN_PDF", "Land report print failed", e);
                                Toast.makeText(MainActivity.this, "تعذر تجهيز تقرير PDF: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                host.removeView(reportView);
                                reportView.destroy();
                            }
                        }, 900);
                    }
                });
                reportView.loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null);
            });
        }

        @JavascriptInterface public void shareMapCanvasAsPdf(String dataUrl, String fileName) {
            runOnUiThread(() -> {
                try {
                    if (dataUrl == null || !dataUrl.startsWith("data:image/")) throw new IllegalArgumentException("Map image is missing");
                    int comma = dataUrl.indexOf(',');
                    if (comma < 0) throw new IllegalArgumentException("Invalid map image");
                    byte[] imageBytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
                    Bitmap bitmap = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
                    if (bitmap == null) throw new IllegalStateException("Cannot decode map image");
                    final int pageWidth = 842, pageHeight = 595;
                    android.graphics.pdf.PdfDocument document = new android.graphics.pdf.PdfDocument();
                    android.graphics.pdf.PdfDocument.PageInfo info = new android.graphics.pdf.PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create();
                    android.graphics.pdf.PdfDocument.Page page = document.startPage(info);
                    Canvas canvas = page.getCanvas();
                    canvas.drawColor(android.graphics.Color.WHITE);
                    float scale = Math.min(pageWidth / (float) bitmap.getWidth(), pageHeight / (float) bitmap.getHeight());
                    float drawWidth = bitmap.getWidth() * scale, drawHeight = bitmap.getHeight() * scale;
                    float left = (pageWidth - drawWidth) / 2f, top = (pageHeight - drawHeight) / 2f;
                    canvas.drawBitmap(bitmap, null, new Rect((int) left, (int) top, (int) (left + drawWidth), (int) (top + drawHeight)), new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                    document.finishPage(page);
                    java.io.File dir = new java.io.File(getCacheDir(), "shared_exports");
                    if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Cannot create PDF folder");
                    String safeName = (fileName == null || fileName.trim().isEmpty() ? "ARKAN_Map.pdf" : fileName).replaceAll("[^A-Za-z0-9._-]", "_");
                    if (!safeName.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) safeName += ".pdf";
                    java.io.File pdfFile = new java.io.File(dir, safeName);
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(pdfFile)) { document.writeTo(out); }
                    document.close(); bitmap.recycle();
                    Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", pdfFile);
                    Intent send = new Intent(Intent.ACTION_SEND); send.setType("application/pdf");
                    send.putExtra(Intent.EXTRA_STREAM, uri); send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(send, "مشاركة خريطة PDF"));
                    webView.evaluateJavascript("window.arkanMapPdfFinished&&window.arkanMapPdfFinished(true)", null);
                } catch (Exception e) {
                    Log.e("ARKAN_MAP_PDF", "Map-only PDF export failed", e);
                    webView.evaluateJavascript("window.arkanMapPdfFinished&&window.arkanMapPdfFinished(false)", null);
                    Toast.makeText(MainActivity.this, "تعذر إنشاء PDF للخريطة", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void printMapCanvasAsPdf(String dataUrl, String fileName) {
            runOnUiThread(() -> {
                try {
                    if (dataUrl == null || !dataUrl.startsWith("data:image/")) throw new IllegalArgumentException("Map image is missing");
                    int comma = dataUrl.indexOf(',');
                    if (comma < 0) throw new IllegalArgumentException("Invalid map image");
                    byte[] imageBytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
                    Bitmap bitmap = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
                    if (bitmap == null) throw new IllegalStateException("Cannot decode map image");
                    String jobName = (fileName == null || fileName.trim().isEmpty() ? "ARKAN_map_report.pdf" : fileName);
                    PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    android.print.PrintDocumentAdapter adapter = new android.print.PrintDocumentAdapter() {
                        @Override public void onLayout(android.print.PrintAttributes oldAttributes,
                                android.print.PrintAttributes newAttributes,
                                android.os.CancellationSignal cancellationSignal,
                                LayoutResultCallback callback, android.os.Bundle extras) {
                            if (cancellationSignal.isCanceled()) {
                                callback.onLayoutCancelled();
                                return;
                            }
                            android.print.PrintDocumentInfo info = new android.print.PrintDocumentInfo.Builder(jobName)
                                    .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                                    .setPageCount(1).build();
                            callback.onLayoutFinished(info, true);
                        }

                        @Override public void onWrite(android.print.PageRange[] pages,
                                android.os.ParcelFileDescriptor destination,
                                android.os.CancellationSignal cancellationSignal,
                                WriteResultCallback callback) {
                            android.graphics.pdf.PdfDocument document = new android.graphics.pdf.PdfDocument();
                            try {
                                if (cancellationSignal.isCanceled()) {
                                    callback.onWriteCancelled();
                                    return;
                                }
                                int width = 842, height = 595;
                                android.print.PrintAttributes attrs = new android.print.PrintAttributes.Builder()
                                        .setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4.asLandscape())
                                        .setMinMargins(android.print.PrintAttributes.Margins.NO_MARGINS).build();
                                android.graphics.pdf.PdfDocument.PageInfo info =
                                        new android.graphics.pdf.PdfDocument.PageInfo.Builder(width, height, 1).create();
                                android.graphics.pdf.PdfDocument.Page page = document.startPage(info);
                                Canvas pageCanvas = page.getCanvas();
                                pageCanvas.drawColor(android.graphics.Color.WHITE);
                                float scale = Math.min(width / (float) bitmap.getWidth(), height / (float) bitmap.getHeight());
                                float drawWidth = bitmap.getWidth() * scale, drawHeight = bitmap.getHeight() * scale;
                                float left = (width - drawWidth) / 2f, top = (height - drawHeight) / 2f;
                                pageCanvas.drawBitmap(bitmap, null,
                                        new Rect((int) left, (int) top, (int) (left + drawWidth), (int) (top + drawHeight)),
                                        new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                                document.finishPage(page);
                                java.io.FileOutputStream output = new java.io.FileOutputStream(destination.getFileDescriptor());
                                document.writeTo(output);
                                output.flush();
                                callback.onWriteFinished(new android.print.PageRange[]{android.print.PageRange.ALL_PAGES});
                            } catch (Exception e) {
                                Log.e("ARKAN_MAP_PRINT", "Map-only PDF print failed", e);
                                callback.onWriteFailed(e.getMessage());
                            } finally {
                                document.close();
                                try { destination.close(); } catch (Exception ignored) {}
                                if (!bitmap.isRecycled()) bitmap.recycle();
                            }
                        }
                    };
                    PrintAttributes attributes = new PrintAttributes.Builder()
                            .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asLandscape())
                            .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build();
                    printManager.print(jobName, adapter, attributes);
                    webView.evaluateJavascript("window.arkanMapPdfFinished&&window.arkanMapPdfFinished(true)", null);
                } catch (Exception e) {
                    Log.e("ARKAN_MAP_PRINT", "Could not open map PDF print dialog", e);
                    webView.evaluateJavascript("window.arkanMapPdfFinished&&window.arkanMapPdfFinished(false)", null);
                    Toast.makeText(MainActivity.this, "تعذر فتح حفظ PDF للخريطة", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void printPage() {
            runOnUiThread(() -> webView.postDelayed(() -> {
                try {
                    webView.invalidate();
                    webView.requestLayout();
                    PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    String jobName = "SEWER PRO report";
                    printManager.print(jobName, webView.createPrintDocumentAdapter(jobName), new PrintAttributes.Builder().build());
                } catch (Exception e) {
                    Log.e("ARKAN_PDF", "Print failed", e);
                    Toast.makeText(MainActivity.this, "تعذرت الطباعة على هذا الجهاز", Toast.LENGTH_LONG).show();
                }
            }, 350));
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
        if (requestCode == REQUEST_SEWER_PIPE_SCAN) {
            if (resultCode == RESULT_OK && data != null && webView != null) {
                String json = data.getStringExtra("sewer_pipe_rows");
                if (json != null) webView.evaluateJavascript("window.onSewerPipeScanImported && window.onSewerPipeScanImported(" + JSONObject.quote(json) + ")", null);
            }
            return;
        }
        if (requestCode == REQUEST_COORDINATE_SCAN) {
            if (resultCode == RESULT_OK && data != null && webView != null) {
                String planJson = data.getStringExtra("paper_plan");
                if (planJson != null) {
                    webView.evaluateJavascript("(function(){var p=JSON.parse("+JSONObject.quote(planJson)+");window.__pendingPaperPlan=p;if(typeof window.onPaperPlanImported==='function')window.onPaperPlanImported(p);else alert('تم استلام المخطط. افتح شاشة الخريطة لإكمال تحويله.');})()", null);
                }
                String json = data.getStringExtra("coordinate_points");
                if (json != null) webView.evaluateJavascript("(function(){var p=JSON.parse("+JSONObject.quote(json)+");window.__pendingCoordinateSheet=p;if(typeof window.onCoordinateSheetImported==='function')window.onCoordinateSheetImported(p);else alert('تم استلام النقاط.');})()", null);
            }
            return;
        }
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
