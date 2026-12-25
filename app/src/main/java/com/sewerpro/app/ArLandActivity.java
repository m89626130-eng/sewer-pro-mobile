package com.sewerpro.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Bundle;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.GeomagneticField;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.ar.core.Anchor;
import com.google.ar.core.ArCoreApk;
import com.google.ar.core.Config;
import com.google.ar.core.Frame;
import com.google.ar.core.Plane;
import com.google.ar.core.Session;
import com.google.ar.core.TrackingState;
import com.google.ar.core.exceptions.CameraNotAvailableException;
import com.google.ar.core.exceptions.UnavailableApkTooOldException;
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException;
import com.google.ar.core.exceptions.UnavailableSdkTooOldException;
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * ARCore field viewer. The first horizontal-plane tap anchors point A.
 * UTM deltas are displayed in a local east/up/north frame; compass alignment
 * is deliberately not implied because E/N coordinates alone do not calibrate heading.
 */
public class ArLandActivity extends Activity implements GLSurfaceView.Renderer, SensorEventListener {
    private static final int CAMERA_REQUEST = 8801;
    private static final int LOCATION_REQUEST = 8802;
    private GLSurfaceView surface;
    private TextView status;
    private Session session;
    private boolean installRequested;
    private boolean sessionConfigured;
    private boolean initializing;
    private volatile boolean northAligned;
    private volatile float declinationDegrees = Float.NaN;
    private volatile float calibrationBias = Float.NaN;
    private String geometryJson = "{}";
    private String targetPointName = "";
    private int utmZone = 38;
    private boolean utmSouth = false;
    private int targetPointIndex = -1;
    private LocationManager locationManager;
    private android.location.LocationListener targetLocationListener;
    private volatile float targetDistanceMeters = Float.NaN;
    private volatile float targetBearingDegrees = Float.NaN;
    private volatile float targetAccuracyMeters = Float.NaN;
    private volatile boolean targetLocationReady = false;
    private volatile float targetMarkerX = Float.NaN, targetMarkerY = Float.NaN;
    private volatile boolean targetMarkerVisible = false;
    private double targetLatitude = Double.NaN;
    private double targetLongitude = Double.NaN;
    private final List<float[]> localPoints = new ArrayList<>();
    private final List<String> pointNames = new ArrayList<>();
    private final Object tapLock = new Object();
    private float tapX, tapY;
    private boolean tapPending;
    private Anchor originAnchor;
    private volatile int cameraTexture = -1;
    // Creation and ARCore binding are separate lifecycle states.
    private volatile boolean cameraTextureCreated;
    private volatile boolean cameraTextureReady;
    private volatile boolean sessionRunning;
    private volatile boolean resumePending;
    private volatile String lastFrameError = "";
    private long lastCameraDiagMs = 0L;
    private long lastFrameTimestamp = -1L;
    private int frameCount = 0;
    private int cameraProgram, lineProgram;
    private int cameraPosition, cameraUv, cameraSampler;
    private int linePosition, lineMvp, lineColor;
    private FloatBuffer cameraVertices, cameraUvs;
    private FloatBuffer lineVertices;
    private final float[] viewMatrix = new float[16];
    private final float[] projectionMatrix = new float[16];
    private final float[] modelMatrix = new float[16];
    private final float[] mvpMatrix = new float[16];
    private final float[] identity = new float[16];
    private int viewportWidth = 1, viewportHeight = 1;
    private volatile boolean planeReady;
    private boolean activityResumed;
    private SensorManager sensorManager;
    private Sensor rotationSensor;
    private volatile float trueAzimuth = Float.NaN;
    private volatile float arCameraYaw = Float.NaN;
    private volatile float northYaw = Float.NaN;
    private volatile boolean northCalibrated;
    private TextView headingText;
    private ArOverlayView arOverlay;
    private static final String PREFS = "arkan_ar_north";
    private static final String PREF_HEADING = "true_north_sensor_bias";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        geometryJson = getIntent().getStringExtra("geometry");
        if (geometryJson == null) geometryJson = "{}";
        parseGeometry();
        Matrix.setIdentityM(identity, 0);

        FrameLayout root = new FrameLayout(this);
        surface = new GLSurfaceView(this);
        surface.setEGLContextClientVersion(2);
        surface.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        surface.setPreserveEGLContextOnPause(false);
        // Keep GLSurfaceView at the default behind-window Z order. MediaOverlay=true
        // places its Surface above ordinary Android Views and hides the staking HUD.
        surface.setZOrderOnTop(false);
        surface.setZOrderMediaOverlay(false);
        surface.setRenderer(this);
        surface.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        surface.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                synchronized (tapLock) {
                    tapX = event.getX();
                    tapY = event.getY();
                    tapPending = true;
                }
                return true;
            }
            return true;
        });
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        arOverlay = new ArOverlayView(this);
        if (targetPointIndex >= 0) {
            arOverlay.setTargetData(targetPointName, Float.NaN, Float.NaN, trueAzimuth, Float.NaN);
        }
        arOverlay.setClickable(false);
        arOverlay.setFocusable(false);
        root.addView(arOverlay, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(18, 14, 18, 14);
        panel.setBackgroundColor(0xCC08264B);
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(15);
        status.setText("وجّه الكاميرا نحو الأرض وحرك الهاتف ببطء لاكتشاف سطح مستوٍ.");
        panel.addView(status);
        headingText = new TextView(this);
        headingText.setTextColor(0xFFFFD54F);
        headingText.setTextSize(14);
        headingText.setText("وجّه الهاتف نحو الشمال الجغرافي");
        panel.addView(headingText);
        Button calibrate = new Button(this);
        calibrate.setText("معايرة الشمال");
        calibrate.setTextColor(0xFF111111);
        calibrate.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFFC107));
        calibrate.setOnClickListener(v -> calibrateNorth());
        panel.addView(calibrate);
        Button resetNorth = new Button(this);
        resetNorth.setText("إعادة ضبط المعايرة");
        resetNorth.setOnClickListener(v -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_HEADING).apply();
            calibrationBias = Float.NaN;
            northCalibrated = false;
            northAligned = false;
            northYaw = Float.NaN;
            updateStatus("تمت إعادة ضبط المعايرة. وجّه الهاتف نحو الشمال الجغرافي ثم عاير من جديد.");
            if (headingText != null) headingText.setText("وجّه الهاتف نحو الشمال الجغرافي");
        });
        panel.addView(resetNorth);
        Button close = new Button(this);
        close.setText("إنهاء AR");
        close.setOnClickListener(v -> finish());
        panel.addView(close);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        root.addView(panel, panelParams);
        setContentView(root);
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        rotationSensor = sensorManager == null ? null : sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        float saved = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat(PREF_HEADING, Float.NaN);
        if (!Float.isNaN(saved)) {
            calibrationBias = saved;
            northCalibrated = true;
            headingText.setText("تم تحميل تصحيح البوصلة المحفوظ؛ جارٍ محاذاة جلسة AR");
        }
        refreshDeclination();

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
        } else {
            initializeAr();
        }
    }

    private void parseGeometry() {
        try {
            JSONObject root = new JSONObject(geometryJson);
            utmZone = Math.max(1, Math.min(60, root.optInt("zone", 38)));
            utmSouth = "S".equalsIgnoreCase(root.optString("hemisphere", "N"));
            targetPointName = root.optString("targetName", "");
            JSONArray points = root.optJSONArray("points");
            if (points == null || points.length() < 3) throw new IllegalArgumentException("أدخل إحداثيات ثلاث نقاط على الأقل.");
            double e0 = points.getJSONObject(0).getDouble("e");
            double n0 = points.getJSONObject(0).getDouble("n");
            for (int i = 0; i < points.length(); i++) {
                JSONObject p = points.getJSONObject(i);
                double eastValue = p.getDouble("e"), northValue = p.getDouble("n");
                double east = eastValue - e0, north = northValue - n0;
                if (Math.abs(east) > 10000 || Math.abs(north) > 10000) throw new IllegalArgumentException("الإحداثيات غير متجانسة أو ليست بالمتر.");
                String name = p.optString("name", "P" + (i + 1));
                localPoints.add(new float[]{(float)east, 0f, (float)-north});
                pointNames.add(name);
                if (!targetPointName.isEmpty() && targetPointName.equalsIgnoreCase(name)) targetPointIndex = i;
            }
            if (!targetPointName.isEmpty()) {
                if (targetPointIndex < 0) throw new IllegalArgumentException("النقطة المطلوبة غير موجودة ضمن الإحداثيات.");
                JSONObject target = points.getJSONObject(targetPointIndex);
                double[] ll = utmToLatLon(target.getDouble("e"), target.getDouble("n"), utmZone, utmSouth);
                targetLatitude = ll[0]; targetLongitude = ll[1];
            }
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage() == null ? "تعذر قراءة الإحداثيات" : e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private static double[] utmToLatLon(double easting, double northing, int zone, boolean south) {
        final double a = 6378137.0, ecc = 0.0066943799901413165, k0 = 0.9996;
        double x = easting - 500000.0, y = northing;
        if (south) y -= 10000000.0;
        double ep2 = ecc / (1.0 - ecc), m = y / k0;
        double mu = m / (a * (1 - ecc/4 - 3*ecc*ecc/64 - 5*ecc*ecc*ecc/256));
        double e1 = (1 - Math.sqrt(1-ecc)) / (1 + Math.sqrt(1-ecc));
        double j1 = 3*e1/2 - 27*Math.pow(e1,3)/32;
        double j2 = 21*e1*e1/16 - 55*Math.pow(e1,4)/32;
        double j3 = 151*Math.pow(e1,3)/96, j4 = 1097*Math.pow(e1,4)/512;
        double fp = mu + j1*Math.sin(2*mu) + j2*Math.sin(4*mu) + j3*Math.sin(6*mu) + j4*Math.sin(8*mu);
        double sinFp = Math.sin(fp), cosFp = Math.cos(fp), tanFp = Math.tan(fp);
        double c1 = ep2*cosFp*cosFp, t1 = tanFp*tanFp;
        double n1 = a / Math.sqrt(1 - ecc*sinFp*sinFp), r1 = a*(1-ecc)/Math.pow(1-ecc*sinFp*sinFp,1.5);
        double d = x/(n1*k0), q1=n1*tanFp/r1, q2=d*d/2;
        double q3=(5+3*t1+10*c1-4*c1*c1-9*ep2)*Math.pow(d,4)/24;
        double q4=(61+90*t1+298*c1+45*t1*t1-252*ep2-3*c1*c1)*Math.pow(d,6)/720;
        double lat=fp-q1*(q2-q3+q4);
        double lon=(d-(1+2*t1+c1)*Math.pow(d,3)/6+(5-2*c1+28*t1-3*c1*c1+8*ep2+24*t1*t1)*Math.pow(d,5)/120)/cosFp;
        lon += Math.toRadians((zone-1)*6-180+3);
        return new double[]{Math.toDegrees(lat),Math.toDegrees(lon)};
    }

    private void startTargetLocationUpdates() {
        if (targetPointIndex < 0 || locationManager != null) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
            updateStatus("اسمح بالموقع لتوجيهك إلى النقطة " + targetPointName + ".");
            return;
        }
        locationManager = (LocationManager)getSystemService(LOCATION_SERVICE);
        if (locationManager == null) { updateStatus("خدمة GPS غير متاحة."); return; }
        targetLocationListener = new android.location.LocationListener() {
            @Override public void onLocationChanged(Location location) {
                float[] result = new float[3];
                Location.distanceBetween(location.getLatitude(), location.getLongitude(), targetLatitude, targetLongitude, result);
                targetDistanceMeters = result[0];
                targetBearingDegrees = result[1] < 0 ? result[1] + 360f : result[1];
                targetAccuracyMeters = location.hasAccuracy() ? location.getAccuracy() : Float.NaN;
                targetLocationReady = true;
                if (arOverlay != null) arOverlay.setTargetData(targetPointName, targetDistanceMeters, targetBearingDegrees, trueAzimuth, targetAccuracyMeters);
                String acc = Float.isNaN(targetAccuracyMeters) ? "غير معروفة" : String.format(java.util.Locale.US, "%.1f م", targetAccuracyMeters);
                String dist = String.format(java.util.Locale.US, "%.1f م", targetDistanceMeters);
                updateStatus("النقطة " + targetPointName + " — المتبقي " + dist + " — دقة GPS ±" + acc);
            }
            @Override public void onProviderEnabled(String provider) { updateStatus("تم تفعيل " + provider + "؛ جارٍ تحديد الموقع."); }
            @Override public void onProviderDisabled(String provider) { updateStatus("فعّل GPS للحصول على اتجاه ومسافة النقطة."); }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        };
        try {
            boolean requested = false;
            Location last = null;
            try { last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
            try {
                Location networkLast = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                if (networkLast != null && (last == null || networkLast.getTime() > last.getTime())) last = networkLast;
            } catch (Exception ignored) {}
            if (last != null) targetLocationListener.onLocationChanged(last);
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0.5f, targetLocationListener, getMainLooper());
                requested = true;
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1500L, 0.5f, targetLocationListener, getMainLooper());
                requested = true;
            }
            if (!requested) updateStatus("خدمات الموقع متوقفة. فعّل الموقع وGPS من إعدادات الهاتف.");
            else if (last == null) updateStatus("جارٍ تحديد موقعك… انتظر ظهور المسافة.");
        } catch (SecurityException e) {
            locationManager = null;
            updateStatus("لم تُمنح صلاحية الموقع؛ لا يمكن حساب اتجاه النقطة.");
        } catch (Exception e) {
            updateStatus("تعذر تشغيل تحديثات GPS: " + e.getMessage());
        }
    }

    private void stopTargetLocationUpdates() {
        if (locationManager != null && targetLocationListener != null) {
            try { locationManager.removeUpdates(targetLocationListener); } catch (Exception ignored) {}
        }
        locationManager = null;
        targetLocationListener = null;
    }

    private void calibrateNorth() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
            updateStatus("اسمح بالوصول إلى الموقع لحساب تصحيح الانحراف المغناطيسي بدقة.");
            return;
        }
        if (!refreshDeclination()) {
            updateStatus("جارٍ طلب موقع حديث لحساب الشمال الجغرافي...");
            requestFreshLocation();
            return;
        }
        if (Float.isNaN(trueAzimuth)) {
            updateStatus("قراءة البوصلة غير جاهزة. حرّك الهاتف بشكل رقم 8 ثم وجّهه نحو الشمال الجغرافي.");
            return;
        }
        // The phone top edge must point to true north when the user taps calibrate.
        calibrationBias = trueAzimuth;
        northCalibrated = true;
        northAligned = false;
        northYaw = Float.NaN;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(PREF_HEADING, calibrationBias).apply();
        if (headingText != null) headingText.setText("تم حفظ تصحيح البوصلة؛ جارٍ ربط اتجاه الرسم بالشمال");
        updateStatus("تم حفظ المعايرة. أبقِ الهاتف باتجاه الشمال لحظة حتى تتم محاذاة الرسم، ثم ثبّت A.");
    }

    private boolean refreshDeclination() {
        try {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                declinationDegrees = Float.NaN;
                return false;
            }
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            Location loc = null;
            if (lm != null) {
                try { loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
                if (loc == null) try { loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER); } catch (Exception ignored) {}
            }
            if (loc == null || System.currentTimeMillis() - loc.getTime() > 7L * 24L * 60L * 60L * 1000L) {
                declinationDegrees = Float.NaN;
                return false;
            }
            declinationDegrees = new GeomagneticField((float)loc.getLatitude(), (float)loc.getLongitude(),
                    (float)loc.getAltitude(), System.currentTimeMillis()).getDeclination();
            return true;
        } catch (Exception ignored) {
            declinationDegrees = Float.NaN;
            return false;
        }
    }

    private void requestFreshLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm == null) { updateStatus("خدمة الموقع غير متاحة على الهاتف."); return; }
        android.location.LocationListener listener = new android.location.LocationListener() {
            @Override public void onLocationChanged(Location location) {
                try {
                    declinationDegrees = new GeomagneticField((float)location.getLatitude(),
                            (float)location.getLongitude(), (float)location.getAltitude(),
                            System.currentTimeMillis()).getDeclination();
                    updateStatus("تم تحديد موقع حديث. وجّه الهاتف نحو الشمال الجغرافي ثم اضغط معايرة الشمال.");
                } catch (Exception e) {
                    declinationDegrees = Float.NaN;
                    updateStatus("تعذر حساب الانحراف المغناطيسي من الموقع الحالي.");
                } finally {
                    try { lm.removeUpdates(this); } catch (Exception ignored) {}
                }
            }
            @Override public void onProviderEnabled(String provider) {}
            @Override public void onProviderDisabled(String provider) {}
            @Override public void onStatusChanged(String provider, int status, android.os.Bundle extras) {}
        };
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, listener, getMainLooper());
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, listener, getMainLooper());
            } else {
                updateStatus("فعّل GPS أو خدمة الموقع ثم حاول معايرة الشمال.");
            }
        } catch (SecurityException e) {
            updateStatus("اسمح بصلاحية الموقع لحساب الشمال الجغرافي.");
        } catch (Exception e) {
            updateStatus("تعذر طلب الموقع الحالي. تحقق من تفعيل GPS.");
        }
    }

    private static float normalizeDegrees(float value) {
        value %= 360f;
        return value < 0f ? value + 360f : value;
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ROTATION_VECTOR) return;
        float[] rotation = new float[9], adjusted = new float[9], orientation = new float[3];
        SensorManager.getRotationMatrixFromVector(rotation, event.values);
        int displayRotation = getWindowManager().getDefaultDisplay().getRotation();
        int axisX = SensorManager.AXIS_X, axisY = SensorManager.AXIS_Y;
        if (displayRotation == Surface.ROTATION_90) { axisX = SensorManager.AXIS_Y; axisY = SensorManager.AXIS_MINUS_X; }
        else if (displayRotation == Surface.ROTATION_180) { axisX = SensorManager.AXIS_MINUS_X; axisY = SensorManager.AXIS_MINUS_Y; }
        else if (displayRotation == Surface.ROTATION_270) { axisX = SensorManager.AXIS_MINUS_Y; axisY = SensorManager.AXIS_X; }
        SensorManager.remapCoordinateSystem(rotation, axisX, axisY, adjusted);
        SensorManager.getOrientation(adjusted, orientation);
        float magnetic = (float)Math.toDegrees(orientation[0]);
        float declination = Float.isNaN(declinationDegrees) ? 0f : declinationDegrees;
        trueAzimuth = normalizeDegrees(magnetic + declination);
        if (targetPointIndex >= 0 && arOverlay != null) {
            arOverlay.setTargetData(targetPointName, targetDistanceMeters, targetBearingDegrees, trueAzimuth, targetAccuracyMeters);
        }
        if (headingText != null && !northCalibrated) {
            final String north = Float.isNaN(declinationDegrees) ? "الشمال المغناطيسي (تقريبي)" : "الشمال الجغرافي";
            final String reading = String.format(java.util.Locale.US, "اتجاه الهاتف إلى %s — %.0f°", north, trueAzimuth);
            runOnUiThread(() -> { if (headingText != null && !northCalibrated) headingText.setText(reading); });
        }
    }
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    private void initializeAr() {
        if (initializing || session != null || isFinishing()) return;
        initializing = true;
        try {
            ArCoreApk.Availability availability = ArCoreApk.getInstance().checkAvailability(this);
            if (availability.isTransient()) {
                initializing = false;
                status.setText("جارٍ التحقق من دعم ARCore...");
                status.postDelayed(this::initializeAr, 800);
                return;
            }
            if (!availability.isSupported()) {
                initializing = false;
                showError("هذا الجهاز لا يدعم ARCore.");
                return;
            }
            ArCoreApk.InstallStatus installStatus = ArCoreApk.getInstance().requestInstall(this, !installRequested);
            if (installStatus == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                installRequested = true;
                initializing = false;
                return;
            }
            session = new Session(this);
            Config config = new Config(session);
            config.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL);
            session.configure(config);
            sessionConfigured = true;
            initializing = false;
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
            } else if (!refreshDeclination()) requestFreshLocation();
            status.setText("جارٍ تهيئة كاميرا AR... انتظر لحظة.");
            // ARCore must receive the current GL external texture before Session.resume().
            if (cameraTextureCreated && cameraTexture >= 0) {
                surface.queueEvent(() -> configureCameraTextureAndResume());
            } else {
                resumePending = true;
                updateStatus("جارٍ تشغيل واجهة الكاميرا...");
            }
        } catch (UnavailableArcoreNotInstalledException | UnavailableApkTooOldException |
                 UnavailableSdkTooOldException | UnavailableDeviceNotCompatibleException e) {
            initializing = false;
            showError("تعذر تشغيل ARCore: " + e.getMessage());
        } catch (Exception e) {
            initializing = false;
            showError("فشل تهيئة الواقع المعزز: " + e.getMessage());
        }
    }

    private void showError(String message) {
        new AlertDialog.Builder(this).setTitle("الواقع المعزز").setMessage(message)
                .setPositiveButton("رجوع", (d, w) -> finish()).show();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_REQUEST) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) initializeAr();
            else showError("يلزم السماح باستخدام الكاميرا لتشغيل AR.");
        } else if (requestCode == LOCATION_REQUEST) {
            if (results.length > 0 && (results[0] == PackageManager.PERMISSION_GRANTED ||
                    (results.length > 1 && results[1] == PackageManager.PERMISSION_GRANTED))) {
                startTargetLocationUpdates();
                if (!refreshDeclination()) requestFreshLocation();
                else updateStatus(targetPointIndex >= 0 ? "تم السماح بالموقع. جارٍ توجيهك إلى النقطة " + targetPointName : "تم تحديد الانحراف المغناطيسي. وجّه الهاتف نحو الشمال الجغرافي ثم اضغط معايرة الشمال.");
            } else updateStatus("يلزم السماح بالموقع لحساب الشمال الجغرافي بصورة صحيحة.");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (sensorManager != null && rotationSensor != null) sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME);
        if (surface != null) surface.onResume();
        startTargetLocationUpdates();
        if (session == null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) initializeAr();
        else if (cameraTextureCreated && cameraTexture >= 0) surface.queueEvent(() -> configureCameraTextureAndResume());
        else resumePending = true;
    }

    // Called only on the GLSurfaceView GL thread, after its OES texture exists.
    private void configureCameraTextureAndResume() {
        try {
            if (session == null || cameraTexture < 0) return;
            android.util.Log.i("SEWER_AR_DIAG", "BIND_TEXTURE id=" + cameraTexture + " created=" + cameraTextureCreated + " egl=" + EGL14ContextInfo());
            session.setCameraTextureName(cameraTexture);
            cameraTextureReady = true;
            android.util.Log.i("SEWER_AR_DIAG", "SET_CAMERA_TEXTURE_OK id=" + cameraTexture);
            if (activityResumed && !sessionRunning) {
                android.util.Log.i("SEWER_AR_DIAG", "SESSION_RESUME_BEGIN");
                session.resume();
                sessionRunning = true;
                android.util.Log.i("SEWER_AR_DIAG", "SESSION_RESUME_OK");
                resumePending = false;
                updateStatus("تم تشغيل الكاميرا. وجّه الهاتف نحو الأرض وحركه ببطء لاكتشاف سطح مستوٍ.");
            }
        } catch (CameraNotAvailableException e) {
            sessionRunning = false;
            updateStatus("كاميرا الهاتف مشغولة أو غير متاحة. أغلق تطبيق الكاميرا أو أعد تشغيل الهاتف ثم حاول مجدداً.");
            android.util.Log.e("SEWER_AR", "ARCore camera unavailable during resume", e);
        } catch (Throwable t) {
            sessionRunning = false;
            updateStatus("تعذر تشغيل كاميرا AR: " + t.getClass().getSimpleName() + " — " + String.valueOf(t.getMessage()));
            android.util.Log.e("SEWER_AR", "Camera texture/session start failed", t);
        }
    }

    private void resumeArSession() {
        if (session == null || !activityResumed) return;
        if (!cameraTextureCreated || cameraTexture < 0) {
            resumePending = true;
            updateStatus("بانتظار تهيئة سطح عرض الكاميرا...");
            return;
        }
        if (surface != null) surface.queueEvent(() -> configureCameraTextureAndResume());
    }

    @Override protected void onPause() {
        activityResumed = false;
        stopTargetLocationUpdates();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        if (session != null && sessionRunning) {
            try { session.pause(); } catch (Exception ignored) {}
            sessionRunning = false;
        }
        if (surface != null) surface.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopTargetLocationUpdates();
        if (originAnchor != null) originAnchor.detach();
        if (session != null) {
            session.close();
            session = null;
        }
        super.onDestroy();
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        try {
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            cameraProgram = createProgram(CAMERA_VERTEX, CAMERA_FRAGMENT);
            lineProgram = createProgram(LINE_VERTEX, LINE_FRAGMENT);
            cameraPosition = GLES20.glGetAttribLocation(cameraProgram, "aPosition");
            cameraUv = GLES20.glGetAttribLocation(cameraProgram, "aTexCoord");
            cameraSampler = GLES20.glGetUniformLocation(cameraProgram, "sTexture");
            linePosition = GLES20.glGetAttribLocation(lineProgram, "aPosition");
            lineMvp = GLES20.glGetUniformLocation(lineProgram, "uMvp");
            lineColor = GLES20.glGetUniformLocation(lineProgram, "uColor");
            cameraTexture = createCameraTexture();
            cameraTextureCreated = cameraTexture >= 0;
            android.util.Log.i("SEWER_AR_DIAG", "SURFACE_CREATED glVersion=" + GLES20.glGetString(GLES20.GL_VERSION) + " renderer=" + GLES20.glGetString(GLES20.GL_RENDERER) + " extensions=" + GLES20.glGetString(GLES20.GL_EXTENSIONS) + " oesTexture=" + cameraTexture);
            cameraTextureReady = false;
            if (!cameraTextureCreated) throw new RuntimeException("تعذر إنشاء سطح بث الكاميرا");
            float[] quad = {-1,-1, 1,-1, -1,1, 1,1};
            float[] uv = new float[8];
            cameraVertices = buffer(quad);
            cameraUvs = buffer(uv);
            int glError = GLES20.glGetError();
            if (glError != GLES20.GL_NO_ERROR) throw new RuntimeException("OpenGL error 0x" + Integer.toHexString(glError));
            updateStatus("تم إنشاء سطح عرض الكاميرا؛ جارٍ ربطه بـ ARCore...");
            if (session != null) configureCameraTextureAndResume();
        } catch (Throwable t) {
            android.util.Log.e("SEWER_AR", "OpenGL surface initialization failed", t);
            updateStatus("تعذر تهيئة عرض الكاميرا: " + t.getClass().getSimpleName() + " — " + String.valueOf(t.getMessage()));
        }
    }

    @Override public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewportWidth = width;
        viewportHeight = height;
        GLES20.glViewport(0, 0, width, height);
        if (session != null) {
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            try { session.setDisplayGeometry(rotation, width, height); }
            catch (Exception e) { android.util.Log.e("SEWER_AR", "Display geometry update failed", e); }
        }
    }

    @Override public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        if (session == null || !sessionRunning) {
            if (session == null) updateStatus("بانتظار إنشاء جلسة ARCore...");
            else if (!cameraTextureCreated) updateStatus("بانتظار إنشاء سطح بث الكاميرا...");
            else updateStatus("جلسة ARCore غير مشغّلة؛ جارٍ انتظار ربط الكاميرا...");
            return;
        }
        try {
            Frame frame = session.update();
            frameCount++;
            long ts = frame.getTimestamp();
            if (System.currentTimeMillis() - lastCameraDiagMs >= 2000L) {
                lastCameraDiagMs = System.currentTimeMillis();
                android.util.Log.i("SEWER_AR_DIAG", "FRAME count=" + frameCount + " timestampNs=" + ts + " timestampChanged=" + (ts != lastFrameTimestamp) + " tracking=" + frame.getCamera().getTrackingState() + " texture=" + cameraTexture + " ready=" + cameraTextureReady + " sessionRunning=" + sessionRunning);
                lastFrameTimestamp = ts;
            }
            drawCamera(frame);
            if (frame.getCamera().getTrackingState() != TrackingState.TRACKING) {
                updateStatus("جارٍ تتبع الكاميرا... حرّك الهاتف ببطء.");
                return;
            }
            frame.getCamera().getProjectionMatrix(projectionMatrix, 0, 0.1f, 100f);
            frame.getCamera().getViewMatrix(viewMatrix, 0);
            float[] q = frame.getCamera().getPose().getRotationQuaternion();
            // Camera yaw in the ARCore world coordinate frame.
            arCameraYaw = (float)Math.atan2(2.0 * (q[3]*q[1] + q[0]*q[2]), 1.0 - 2.0 * (q[1]*q[1] + q[2]*q[2]));
            if (northCalibrated && !northAligned && !Float.isNaN(trueAzimuth) && !Float.isNaN(calibrationBias)) {
                float correctedHeading = normalizeDegrees(trueAzimuth - calibrationBias);
                northYaw = arCameraYaw - (float)Math.toRadians(correctedHeading);
                northAligned = true;
                updateStatus("تم ربط اتجاه الرسم بالشمال الجغرافي. ابحث عن سطح أفقي ثم المسه لتثبيت A.");
            }
            processTap(frame);
            drawLandGeometry();
            drawTargetGuide(frame);
            updateScreenOverlay();
            if (originAnchor == null && !northCalibrated) updateStatus("وجّه الهاتف نحو الشمال الجغرافي واضغط «معايرة الشمال» أولاً.");
            else if (originAnchor == null && !northAligned) updateStatus("جارٍ محاذاة اتجاه الشمال؛ أبقِ الهاتف ثابتاً لحظة.");
            else if (originAnchor == null) updateStatus("ابحث عن سطح أفقي ثم المسه لتثبيت النقطة A.");
        } catch (Throwable t) {
            String detail = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            if (!detail.equals(lastFrameError)) {
                lastFrameError = detail;
                updateStatus("خطأ أثناء تشغيل الكاميرا: " + detail);
                android.util.Log.e("SEWER_AR_DIAG", "AR_FRAME_FAILED", t);
            }
        }
    }

    private void processTap(Frame frame) {
        float x, y;
        synchronized (tapLock) {
            if (!tapPending) return;
            x = tapX; y = tapY; tapPending = false;
        }
        if (originAnchor != null) {
            updateStatus("تم تثبيت القطعة. أعد فتح AR لإعادة اختيار نقطة A.");
            return;
        }
        if (!northCalibrated || !northAligned) {
            updateStatus("عاير الشمال الجغرافي وانتظر محاذاة الاتجاه قبل تثبيت النقطة A.");
            return;
        }
        try {
            for (com.google.ar.core.HitResult hit : frame.hitTest(x, y)) {
                if (hit.getTrackable() instanceof Plane) {
                    Plane plane = (Plane) hit.getTrackable();
                    if (plane.getTrackingState() == TrackingState.TRACKING && plane.isPoseInPolygon(hit.getHitPose())) {
                        originAnchor = hit.createAnchor();
                        planeReady = true;
                        updateStatus("تم تثبيت A. تُعرض حدود الأرض بمقياس إحداثيات E/N.");
                        break;
                    }
                }
            }
        } catch (Exception e) {
            updateStatus("لم يتم التقاط السطح؛ وجّه الكاميرا إلى الأرض وحاول مجدداً.");
        }
    }

    private void drawCamera(Frame frame) {
        if (cameraTexture < 0) return;
        // Follow the official ARCore camera-background coordinate path:
        // transform the actual OpenGL clip-space quad into the camera texture UVs.
        // VIEW_NORMALIZED coordinates here caused a black/unstable OES preview on
        // some devices because the input coordinate space did not match the quad.
        FloatBuffer transformed = ByteBuffer.allocateDirect(8 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        cameraVertices.position(0);
        frame.transformCoordinates2d(
                com.google.ar.core.Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                cameraVertices,
                com.google.ar.core.Coordinates2d.TEXTURE_NORMALIZED,
                transformed);
        transformed.position(0);
        cameraUvs = transformed;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glColorMask(true, true, true, true);
        GLES20.glUseProgram(cameraProgram);
        cameraVertices.position(0);
        cameraUvs.position(0);
        GLES20.glEnableVertexAttribArray(cameraPosition);
        GLES20.glVertexAttribPointer(cameraPosition, 2, GLES20.GL_FLOAT, false, 0, cameraVertices);
        GLES20.glEnableVertexAttribArray(cameraUv);
        GLES20.glVertexAttribPointer(cameraUv, 2, GLES20.GL_FLOAT, false, 0, cameraUvs);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture);
        GLES20.glUniform1i(cameraSampler, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        int cameraGlError = GLES20.glGetError();
        if (cameraGlError != GLES20.GL_NO_ERROR) {
            android.util.Log.e("SEWER_AR_DIAG", "CAMERA_DRAW_GL_ERROR=0x" + Integer.toHexString(cameraGlError));
        }
        GLES20.glDisableVertexAttribArray(cameraPosition);
        GLES20.glDisableVertexAttribArray(cameraUv);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void drawLandGeometry() {
        if (originAnchor == null || originAnchor.getTrackingState() != TrackingState.TRACKING || localPoints.size() < 3) return;
        float[] anchorPose = new float[16];
        originAnchor.getPose().toMatrix(anchorPose, 0);
        // Place the geometry at A and rotate its E/N frame into ARCore world north.
        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.translateM(modelMatrix, 0, anchorPose[12], anchorPose[13], anchorPose[14]);
        float angle = northAligned && !Float.isNaN(northYaw) ? -northYaw : 0f;
        Matrix.rotateM(modelMatrix, 0, (float)Math.toDegrees(angle), 0f, 1f, 0f);
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, viewMatrix, 0);
        Matrix.multiplyMM(mvpMatrix, 0, mvpMatrix, 0, modelMatrix, 0);

        float[] perimeter = new float[localPoints.size() * 3];
        for (int i = 0; i < localPoints.size(); i++) {
            float[] p = localPoints.get(i);
            perimeter[i*3] = p[0]; perimeter[i*3+1] = 0.04f; perimeter[i*3+2] = p[2];
        }
        float[] fill = new float[(localPoints.size()+2)*3];
        fill[0] = 0f; fill[1] = 0.04f; fill[2] = 0f;
        System.arraycopy(perimeter, 0, fill, 3, perimeter.length);
        System.arraycopy(perimeter, 0, fill, 3 + perimeter.length, 3);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        drawLines(fill, GLES20.GL_TRIANGLE_FAN, 0.08f, 0.72f, 0.32f, 0.22f, 1f);
        drawLines(perimeter, GLES20.GL_LINE_LOOP, 0.12f, 1.0f, 0.18f, 1f, 3.5f);
        GLES20.glDisable(GLES20.GL_BLEND);

        // Diagonal reference and corner ticks make the quadrilateral legible in the camera view.
        float[] diagonal = new float[]{localPoints.get(0)[0],0.045f,localPoints.get(0)[2],
                localPoints.get(2)[0],0.045f,localPoints.get(2)[2]};
        drawLines(diagonal, GLES20.GL_LINES, 1f, 0.78f, 0.08f, 1f, 2.2f);
        for (int i = 0; i < localPoints.size(); i++) {
            float[] p = localPoints.get(i);
            float d = 0.22f;
            float[] cross = {p[0]-d,0.06f,p[2], p[0]+d,0.06f,p[2],
                    p[0],0.06f,p[2]-d, p[0],0.06f,p[2]+d};
            drawLines(cross, GLES20.GL_LINES, 1f, 0.9f, 0.15f, 1f, 4f);
        }
    }


    // Dashed AR navigation line from the live camera position to the GPS-computed target.
    // GPS provides horizontal position only; target height is approximated at ground level.
    // Draw a dashed guide in AR space from the live camera position toward
    // the GPS target bearing. The direction is relative to the phone's current
    // compass heading, so the guide follows the user as they move and turn.
    private void drawTargetGuide(Frame frame) {
        if (targetPointIndex < 0 || !targetLocationReady ||
                Float.isNaN(targetBearingDegrees) || Float.isNaN(targetDistanceMeters) ||
                Float.isNaN(trueAzimuth)) {
            targetMarkerVisible = false;
            if (arOverlay != null) arOverlay.setTargetMarker(Float.NaN, Float.NaN, false);
            return;
        }
        try {
            com.google.ar.core.Pose pose = frame.getCamera().getPose();
            float relative = normalizeDegrees(targetBearingDegrees - trueAzimuth);
            float drawDistance = Math.max(1.5f, Math.min(targetDistanceMeters, 35f));
            double angle = Math.toRadians(relative);

            // ARCore camera-local coordinates: +X right, +Y up, -Z forward.
            // Begin slightly below/forward of the camera so the line is visible,
            // then extend it toward the target's live bearing.
            float[] start = pose.transformPoint(new float[]{0f, -0.85f, -0.30f});
            float[] end = pose.transformPoint(new float[]{
                    (float)Math.sin(angle) * drawDistance,
                    -0.85f,
                    (float)-Math.cos(angle) * drawDistance
            });

            float dx=end[0]-start[0], dy=end[1]-start[1], dz=end[2]-start[2];
            float length=(float)Math.sqrt(dx*dx+dy*dy+dz*dz);
            java.util.ArrayList<Float> vertices = new java.util.ArrayList<>();
            float dash=0.75f, gap=0.48f;
            for(float at=0f; at<length; at+=dash+gap) {
                float from=at/length, to=Math.min(length,at+dash)/length;
                vertices.add(start[0]+dx*from); vertices.add(start[1]+dy*from); vertices.add(start[2]+dz*from);
                vertices.add(start[0]+dx*to); vertices.add(start[1]+dy*to); vertices.add(start[2]+dz*to);
            }
            float[] line=new float[vertices.size()];
            for(int i=0;i<vertices.size();i++) line[i]=vertices.get(i);

            Matrix.multiplyMM(mvpMatrix,0,projectionMatrix,0,viewMatrix,0);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA);
            drawLines(line,GLES20.GL_LINES,1f,0.78f,0.12f,1f,6f);

            float r=0.24f;
            float[] ring=new float[48*3];
            for(int i=0;i<24;i++){
                double a1=2*Math.PI*i/24, a2=2*Math.PI*(i+1)/24;
                ring[i*6]=end[0]+(float)Math.cos(a1)*r; ring[i*6+1]=end[1]; ring[i*6+2]=end[2]+(float)Math.sin(a1)*r;
                ring[i*6+3]=end[0]+(float)Math.cos(a2)*r; ring[i*6+4]=end[1]; ring[i*6+5]=end[2]+(float)Math.sin(a2)*r;
            }
            drawLines(ring,GLES20.GL_LINES,1f,0.82f,0.12f,1f,5f);
            GLES20.glDisable(GLES20.GL_BLEND);

            float[] clip=new float[4];
            Matrix.multiplyMV(clip,0,mvpMatrix,0,new float[]{end[0],end[1],end[2],1f},0);
            boolean visible=clip[3]>0.01f;
            if(visible){
                float nx=clip[0]/clip[3], ny=clip[1]/clip[3];
                visible=nx>=-1.25f&&nx<=1.25f&&ny>=-1.25f&&ny<=1.25f;
                if(visible){
                    targetMarkerX=(nx*0.5f+0.5f)*viewportWidth;
                    targetMarkerY=(1f-(ny*0.5f+0.5f))*viewportHeight;
                }
            }
            targetMarkerVisible=visible;
            if(arOverlay!=null) arOverlay.setTargetMarker(targetMarkerX,targetMarkerY,visible);
        } catch(Exception e) {
            targetMarkerVisible=false;
            if(arOverlay!=null) arOverlay.setTargetMarker(Float.NaN,Float.NaN,false);
            android.util.Log.w("SEWER_AR_DIAG","TARGET_GUIDE_FAILED",e);
        }
    }

    // Project the surveyed E/N vertices into screen pixels so labels and dimensions
    // remain registered to the live AR camera as the device moves.
    private void updateScreenOverlay() {
        if (arOverlay == null || originAnchor == null ||
                originAnchor.getTrackingState() != TrackingState.TRACKING || localPoints.size() < 3) {
            if (arOverlay != null) arOverlay.clearData();
            return;
        }
        float[] anchorPose = new float[16];
        originAnchor.getPose().toMatrix(anchorPose, 0);
        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.translateM(modelMatrix, 0, anchorPose[12], anchorPose[13], anchorPose[14]);
        float angle = northAligned && !Float.isNaN(northYaw) ? -northYaw : 0f;
        Matrix.rotateM(modelMatrix, 0, (float)Math.toDegrees(angle), 0f, 1f, 0f);
        float[] vp = new float[16];
        Matrix.multiplyMM(vp, 0, projectionMatrix, 0, viewMatrix, 0);
        Matrix.multiplyMM(mvpMatrix, 0, vp, 0, modelMatrix, 0);
        float[] screen = new float[localPoints.size() * 2];
        boolean[] visible = new boolean[localPoints.size()];
        for (int i = 0; i < localPoints.size(); i++) {
            float[] p = localPoints.get(i);
            float[] clip = new float[4];
            Matrix.multiplyMV(clip, 0, mvpMatrix, 0, new float[]{p[0], 0.10f, p[2], 1f}, 0);
            if (clip[3] <= 0.01f) continue;
            float nx = clip[0] / clip[3], ny = clip[1] / clip[3];
            screen[i * 2] = (nx * 0.5f + 0.5f) * viewportWidth;
            screen[i * 2 + 1] = (1f - (ny * 0.5f + 0.5f)) * viewportHeight;
            visible[i] = nx >= -1.2f && nx <= 1.2f && ny >= -1.2f && ny <= 1.2f;
        }
        String[] labels = pointNames.toArray(new String[0]);
        float[] lengths = new float[localPoints.size()];
        for (int i = 0; i < localPoints.size(); i++) {
            float[] a = localPoints.get(i), b = localPoints.get((i + 1) % localPoints.size());
            lengths[i] = (float)Math.hypot(b[0] - a[0], b[2] - a[2]);
        }
        arOverlay.setData(screen, visible, labels, lengths);
    }

    private final class ArOverlayView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float[] points = new float[0];
        private boolean[] shown = new boolean[0];
        private String[] names = new String[0];
        private float[] sideLengths = new float[0];
        private String targetName = "";
        private float targetDistance = Float.NaN, targetBearing = Float.NaN, heading = Float.NaN, targetAccuracy = Float.NaN;
        private float markerX = Float.NaN, markerY = Float.NaN;
        private boolean markerVisible = false;
        void setTargetData(String name, float distance, float bearing, float azimuth, float accuracy) {
            targetName=name; targetDistance=distance; targetBearing=bearing; heading=azimuth; targetAccuracy=accuracy; postInvalidate();
        }
        void setTargetMarker(float x, float y, boolean visible) {
            markerX=x; markerY=y; markerVisible=visible; postInvalidate();
        }
        ArOverlayView(Context context) { super(context); setLayerType(View.LAYER_TYPE_SOFTWARE, null); }
        void clearData() { points = new float[0]; shown = new boolean[0]; names = new String[0]; sideLengths = new float[0]; postInvalidate(); }
        void setData(float[] p, boolean[] v, String[] n, float[] d) {
            points = p; shown = v; names = n; sideLengths = d; postInvalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // Draw parcel geometry only after an AR plane anchor is established.
            // Target guidance HUD must remain visible even before the user anchors a plane.
            if (points.length >= 6) {
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(3.5f);
            paint.setColor(0xFFFFD54F);
            Path path = new Path();
            boolean started = false;
            for (int i = 0; i < shown.length; i++) {
                if (!shown[i]) continue;
                float x = points[i * 2], y = points[i * 2 + 1];
                if (!started) { path.moveTo(x, y); started = true; } else path.lineTo(x, y);
            }
            if (started) { path.close(); canvas.drawPath(path, paint); }
            for (int i = 0; i < shown.length; i++) {
                if (!shown[i]) continue;
                float x = points[i * 2], y = points[i * 2 + 1];
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFC107);
                canvas.drawCircle(x, y, 8f, paint);
                paint.setTextSize(34f); paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                paint.setShadowLayer(4f, 1f, 2f, 0xFF000000);
                canvas.drawText(i < names.length ? names[i] : ("P" + (i + 1)), x + 12f, y - 12f, paint);
                int j = (i + 1) % shown.length;
                if (j < shown.length && shown[j]) {
                    float mx = (x + points[j * 2]) * 0.5f;
                    float my = (y + points[j * 2 + 1]) * 0.5f;
                    paint.setTextSize(27f); paint.setColor(0xFFFFFFFF);
                    String dim = i < sideLengths.length ? String.format(java.util.Locale.US, "%.2f m", sideLengths[i]) : "";
                    canvas.drawText(dim, mx + 6f, my - 8f, paint);
                }
            }
            }
            if (targetPointIndex >= 0) {
                // No black information card: only the target point symbol and a
                // compact distance label, positioned at the projected AR target.
                if (markerVisible && !Float.isNaN(markerX) && !Float.isNaN(markerY)) {
                    float x=markerX, y=markerY;
                    paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(5f);
                    paint.setColor(0xFFFFC83D);
                    canvas.drawCircle(x,y,22f,paint);
                    canvas.drawCircle(x,y,9f,paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setTextSize(34f); paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    paint.setColor(0xFFFFFFFF); paint.setShadowLayer(4f,1f,2f,0xFF000000);
                    String label=targetName;
                    canvas.drawText(label,Math.max(10f,Math.min(getWidth()-paint.measureText(label)-10f,x+26f)),y-12f,paint);
                    if(!Float.isNaN(targetDistance)){
                        String dist=targetDistance>=1000f
                                ? String.format(java.util.Locale.US,"%.2f km",targetDistance/1000f)
                                : String.format(java.util.Locale.US,"%.1f m",targetDistance);
                        paint.setTextSize(27f); paint.setColor(0xFFFFE08A);
                        canvas.drawText(dist,Math.max(10f,Math.min(getWidth()-paint.measureText(dist)-10f,x+26f)),y+22f,paint);
                    }
                }
            }
            // Compact bottom-left direction/radar indicator like the reference image.
            // It remains visible independently of the target marker and black info cards are omitted.
            if (targetPointIndex >= 0) {
                float density = getResources().getDisplayMetrics().density;
                float radius = Math.min(132f * density, Math.max(112f * density, getWidth() * 0.17f));
                float cx = radius + 24f * density;
                // Keep the enlarged radar safely above the bottom touch/navigation controls.
                float cy = getHeight() - radius - 176f * density;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x99071118);
                canvas.drawCircle(cx, cy, radius + 5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.5f);
                paint.setColor(0xFF71818A);
                canvas.drawCircle(cx, cy, radius, paint);
                paint.setStrokeWidth(1.5f);
                paint.setColor(0x667F929B);
                canvas.drawCircle(cx, cy, radius * 0.66f, paint);
                canvas.drawCircle(cx, cy, radius * 0.33f, paint);
                canvas.drawLine(cx-radius*0.82f,cy,cx+radius*0.82f,cy,paint);
                canvas.drawLine(cx,cy-radius*0.82f,cx,cy+radius*0.82f,paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx,cy,5f,paint);
                if (!Float.isNaN(targetBearing) && !Float.isNaN(heading)) {
                    float relative=(targetBearing-heading+360f)%360f;
                    double a=Math.toRadians(relative-90f);
                    float tx=cx+(float)Math.cos(a)*radius*0.78f;
                    float ty=cy+(float)Math.sin(a)*radius*0.78f;
                    paint.setColor(0xFFFFC83D);
                    canvas.drawLine(cx,cy,tx,ty,paint);
                    canvas.drawCircle(tx,ty,7f,paint);
                    paint.setTextSize(19f);
                    paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    String compass=String.format(java.util.Locale.US,"%03.0f°",targetBearing);
                    float tw=paint.measureText(compass);
                    paint.setColor(0xFFFFFFFF);
                    canvas.drawText(compass,cx-tw/2f,cy+radius+20f,paint);
                } else {
                    paint.setTextSize(17f);
                    paint.setColor(0xFFFFFFFF);
                    canvas.drawText("—",cx-5f,cy+radius+20f,paint);
                }
                paint.setStyle(Paint.Style.FILL);
            }
            paint.clearShadowLayer();
        }
    }

    private void drawLines(float[] vertices, int mode, float r, float g, float b, float a, float width) {
        lineVertices = buffer(vertices);
        GLES20.glUseProgram(lineProgram);
        lineVertices.position(0);
        GLES20.glEnableVertexAttribArray(linePosition);
        GLES20.glVertexAttribPointer(linePosition, 3, GLES20.GL_FLOAT, false, 0, lineVertices);
        GLES20.glUniformMatrix4fv(lineMvp, 1, false, mvpMatrix, 0);
        GLES20.glUniform4f(lineColor, r, g, b, a);
        GLES20.glLineWidth(width);
        GLES20.glDrawArrays(mode, 0, vertices.length / 3);
        GLES20.glDisableVertexAttribArray(linePosition);
    }

    private void updateStatus(String message) {
        runOnUiThread(() -> { if (status != null && !message.contentEquals(status.getText())) status.setText(message); });
    }

    private static FloatBuffer buffer(float[] data) {
        FloatBuffer b = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(data).position(0);
        return b;
    }

    private String EGL14ContextInfo() {
        return "gl=" + GLES20.glGetString(GLES20.GL_VERSION) + ",vendor=" + GLES20.glGetString(GLES20.GL_VENDOR);
    }

    private int createCameraTexture() {
        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return textures[0];
    }

    private static int createProgram(String vertex, String fragment) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) throw new RuntimeException("OpenGL program link failed: " + GLES20.glGetProgramInfoLog(program));
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs);
        return program;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new RuntimeException("OpenGL shader compile failed: " + GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private static final String CAMERA_VERTEX =
            "attribute vec4 aPosition; attribute vec2 aTexCoord; varying vec2 vTexCoord;" +
            "void main(){ gl_Position=aPosition; vTexCoord=aTexCoord; }";
    private static final String CAMERA_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float;" +
            "uniform samplerExternalOES sTexture; varying vec2 vTexCoord;" +
            "void main(){ gl_FragColor=texture2D(sTexture,vTexCoord); }";
    private static final String LINE_VERTEX =
            "attribute vec4 aPosition; uniform mat4 uMvp; void main(){ gl_Position=uMvp*aPosition; }";
    private static final String LINE_FRAGMENT =
            "precision mediump float; uniform vec4 uColor; void main(){ gl_FragColor=uColor; }";
}