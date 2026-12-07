package com.sewerpro.app

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.*
import com.maptiler.maptilersdk.events.MTEvent
import com.maptiler.maptilersdk.map.LngLat
import com.maptiler.maptilersdk.map.MTMapViewDelegate
import com.maptiler.maptilersdk.map.types.MTData
import java.text.DecimalFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.maptiler.maptilersdk.MTConfig
import com.maptiler.maptilersdk.map.MTMapOptions
import com.maptiler.maptilersdk.map.MTMapViewClassic
import com.maptiler.maptilersdk.map.MTMapViewController
import com.maptiler.maptilersdk.map.style.MTMapReferenceStyle
import com.maptiler.maptilersdk.offline.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.util.Locale
import java.net.URL

class OfflineMapsActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var mapView: MTMapViewClassic
    private lateinit var controller: MTMapViewController
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var packList: LinearLayout
    private lateinit var download: Button
    private var activePack: MTOfflinePack? = null
    private var progressJob: Job? = null
    private var stateJob: Job? = null
    private lateinit var centerCoordinateOverlay: TextView
    private var centerReadJob: Job? = null

    private val apiKey = "3DxWNIjohUXgNMwYM28B"
    private val styles = listOf("شوارع", "فضائية", "هجينة", "تضاريس")
    private val styleValues = listOf(MTMapReferenceStyle.STREETS, MTMapReferenceStyle.SATELLITE, MTMapReferenceStyle.CUSTOM(URL("https://api.maptiler.com/maps/hybrid/style.json?key=$apiKey")), MTMapReferenceStyle.TOPO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MTConfig.apiKey = apiKey
        setContentView(R.layout.activity_offline_maps)
        mapView = findViewById(R.id.offlineMapView)
        controller = MTMapViewController(this)
        mapView.initialize(MTMapReferenceStyle.SATELLITE, MTMapOptions(), controller)
        controller.delegate = object : MTMapViewDelegate {
            override fun onMapViewInitialized() {
                statusOrNull("الخريطة جاهزة")
                scheduleCenterCoordinateUpdate()
            }
            override fun onEventTriggered(event: MTEvent, data: MTData?) {
                if (event == MTEvent.ON_MOVE || event == MTEvent.ON_MOVE_END || event == MTEvent.ON_ZOOM || event == MTEvent.ON_ZOOM_END) scheduleCenterCoordinateUpdate()
            }
        }
        status = findViewById(R.id.offStatus)
        centerCoordinateOverlay = findViewById(R.id.offCenterCoordinate)
        findViewById<Button>(R.id.offLocateCurrent).setOnClickListener { locateGps() }
        findViewById<Button>(R.id.offReturnIraq).setOnClickListener {
            controller.flyTo(com.maptiler.maptilersdk.map.options.MTCameraOptions(LngLat(44.4, 33.0)), null)
            findViewById<TextView>(R.id.offLocationStatus).text = "تمت العودة إلى خريطة العراق"
            scheduleCenterCoordinateUpdate()
        }
        findViewById<Button>(R.id.offStyleStreets).setOnClickListener { changeStyle(MTMapReferenceStyle.STREETS) }
        findViewById<Button>(R.id.offStyleSatellite).setOnClickListener { changeStyle(MTMapReferenceStyle.SATELLITE) }
        findViewById<Button>(R.id.offStyleHybrid).setOnClickListener { changeStyle(styleValues[2]) }
        findViewById<Button>(R.id.offStyleTopo).setOnClickListener { changeStyle(MTMapReferenceStyle.TOPO) }
        progress = findViewById(R.id.offProgress)
        packList = findViewById(R.id.offPackList)
        download = findViewById(R.id.offDownload)

        findViewById<Button>(R.id.offlineBack).setOnClickListener { finish() }
        val downloadPanel = findViewById<ScrollView>(R.id.offDownloadPanel)
        findViewById<Button>(R.id.offToggleDownloads).setOnClickListener {
            downloadPanel.visibility = if (downloadPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<Spinner>(R.id.offStyle).adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, styles)
        findViewById<Spinner>(R.id.offMaxZoom).apply {
            adapter = ArrayAdapter(this@OfflineMapsActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("12", "13", "14", "15", "16"))
            setSelection(0)
        }
        // A practical sample area around Nasiriyah; the user can replace all four coordinates.
        findViewById<EditText>(R.id.offMinLon).setText("46.00")
        findViewById<EditText>(R.id.offMinLat).setText("30.90")
        findViewById<EditText>(R.id.offMaxLon).setText("46.25")
        findViewById<EditText>(R.id.offMaxLat).setText("31.15")
        findViewById<EditText>(R.id.offName).setText("منطقة العمل")

        download.setOnClickListener { startDownload(false) }
        findViewById<Button>(R.id.offDownloadAll).setOnClickListener { startDownload(true) }
        refreshPacks()
    }


    private fun statusOrNull(message: String) { if (::status.isInitialized) status.text = message }

    private fun scheduleCenterCoordinateUpdate() {
        centerReadJob?.cancel()
        centerReadJob = activityScope.launch {
            delay(180)
            updateCenterCoordinateOverlay()
        }
    }

    private suspend fun updateCenterCoordinateOverlay() {
        try {
            val center = controller.getCenter()
            val utm = toUtm(center.lat, center.lng)
            val df = DecimalFormat("0.000")
            centerCoordinateOverlay.text = "UTM 38N\\nN: " + df.format(utm.second) + " m\\nE: " + df.format(utm.first) + " m"
            centerCoordinateOverlay.visibility = View.VISIBLE
        } catch (_: Exception) {
            centerCoordinateOverlay.text = "UTM 38N\\nN: —\\nE: —"
        }
    }

    private fun toUtm(lat: Double, lon: Double): Pair<Double, Double> {
        val a=6378137.0; val e=0.00669437999014; val k=0.9996; val ep=e/(1-e)
        val p=Math.toRadians(lat); val l=Math.toRadians(lon); val o=Math.toRadians(9.0)
        val n=a/kotlin.math.sqrt(1-e*kotlin.math.sin(p)*kotlin.math.sin(p))
        val t=kotlin.math.tan(p).let { it*it }; val c=ep*kotlin.math.cos(p).let { it*it }
        val aa=kotlin.math.cos(p)*(l-o)
        val m=a*((1-e/4-3*e*e/64-5*e*e*e/256)*p-(3*e/8+3*e*e/32+45*e*e*e/1024)*kotlin.math.sin(2*p)+(15*e*e/256+45*e*e*e/1024)*kotlin.math.sin(4*p)-(35*e*e*e/3072)*kotlin.math.sin(6*p))
        val east=k*n*(aa+(1-t+c)*aa*aa*aa/6+(5-18*t+t*t+72*c-58*ep)*aa*aa*aa*aa*aa/120)+500000
        var north=k*(m+n*kotlin.math.tan(p)*(aa*aa/2+(5-t+9*c+4*c*c)*aa*aa*aa*aa/24+(61-58*t+t*t+600*c-330*ep)*aa*aa*aa*aa*aa*aa/720))
        if (lat < 0) north += 10000000
        return east to north
    }

    private fun changeStyle(style: MTMapReferenceStyle) {
        controller.style?.setStyle(style)
        status.text = "تم تغيير نوع الخريطة"
    }

    private fun locateGps() {
        val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        try {
            val loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            if (loc == null) { status.text = "لم يتم الحصول على موقع GPS بعد"; return }
            controller.flyTo(com.maptiler.maptilersdk.map.options.MTCameraOptions(LngLat(loc.longitude, loc.latitude)), null)
            findViewById<TextView>(R.id.offLocationStatus).text = "تم تحديد موقعك الحالي"
            status.text = "تم الانتقال إلى موقع GPS"
            scheduleCenterCoordinateUpdate()
        } catch (_: SecurityException) {
            findViewById<TextView>(R.id.offLocationStatus).text = "اسمح للتطبيق بصلاحية الموقع أولاً"
            status.text = "اسمح للتطبيق بصلاحية الموقع أولاً"
        }
    }

    private fun number(id: Int): Double? =
        findViewById<EditText>(id).text.toString().trim().replace(',', '.').toDoubleOrNull()

    private fun startDownload(allStyles: Boolean) {
        val minLon = number(R.id.offMinLon)
        val minLat = number(R.id.offMinLat)
        val maxLon = number(R.id.offMaxLon)
        val maxLat = number(R.id.offMaxLat)
        if (minLon == null || minLat == null || maxLon == null || maxLat == null ||
            minLon < -180 || maxLon > 180 || minLat < -85.0511 || maxLat > 85.0511 ||
            minLon >= maxLon || minLat >= maxLat) {
            status.text = "خطأ: تحقق من الإحداثيات. يجب أن تكون الحدود الدنيا أقل من العليا."
            return
        }
        val name = findViewById<EditText>(R.id.offName).text.toString().trim().ifBlank { "منطقة محفوظة" }
        val styleIndex = findViewById<Spinner>(R.id.offStyle).selectedItemPosition
        val maxZoom = findViewById<Spinner>(R.id.offMaxZoom).selectedItem.toString().toInt()
        if (maxZoom > 14) {
            status.text = "مستوى التكبير فوق 14 قد يسبب حجماً كبيراً جداً. اختر 12 أو 13 أو 14."
            return
        }
        val bounds = MTBoundingBox(minLon, minLat, maxLon, maxLat)
        val targets = if (allStyles) styleValues.indices.toList() else listOf(styleIndex)
        download.isEnabled = false
        findViewById<Button>(R.id.offDownloadAll).isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        status.text = if (allStyles) "سيتم تنزيل الخرائط الأربع بالتتابع، خريطة واحدة في كل مرة." else "جارٍ تجهيز منطقة التنزيل..."

        activityScope.launch {
            try {
                for ((position, index) in targets.withIndex()) {
                    status.text = "تنزيل ${styles[index]} (${position + 1} من ${targets.size}) — انتظر اكتمالها قبل بدء التالية."
                    val definition = MTOfflineRegionDefinition(bbox = bounds, minZoom = 5, maxZoom = maxZoom, referenceStyle = styleValues[index], maxTileCount = 150000)
                    val packMetadata = JSONObject()
                        .put("name", "$name - ${styles[index]}")
                        .put("style", styles[index])
                        .put("minLon", minLon).put("minLat", minLat)
                        .put("maxLon", maxLon).put("maxLat", maxLat)
                        .toString().toByteArray(Charsets.UTF_8)
                    val pack = MTOfflineManager.createPack(applicationContext, definition, packMetadata)
                    activePack = pack
                    observePack(pack)

                    var state: MTOfflinePackState? = null
                    for (attempt in 0..3) {
                        if (attempt == 0) {
                            pack.download(useBackground = true)
                        } else {
                            val waitSeconds = 30L * (1L shl (attempt - 1))
                            status.text = "الخادم يطلب تهدئة التنزيل (429). إعادة محاولة $attempt بعد $waitSeconds ثانية..."
                            delay(waitSeconds * 1000L)
                            pack.resume(useBackground = true)
                        }
                        state = pack.stateFlow.first {
                            it == MTOfflinePackState.COMPLETED ||
                            it == MTOfflinePackState.FAILED ||
                            it == MTOfflinePackState.PAUSED
                        }
                        if (state == MTOfflinePackState.COMPLETED) break
                        if (state == MTOfflinePackState.PAUSED) {
                            status.text = "تم إيقاف التنزيل مؤقتاً. استكمله من قائمة المناطق."
                            return@launch
                        }
                    }
                    if (state != MTOfflinePackState.COMPLETED) {
                        status.text = "تعذر تنزيل ${styles[index]} بعد عدة محاولات. أوقفنا بقية الخرائط لتجنب زيادة طلبات الخادم. تحقق من حالة حساب MapTiler والإنترنت."
                        refreshPacks()
                        return@launch
                    }
                    progress.progress = 100
                    status.text = "اكتمل تنزيل ${styles[index]} (${position + 1} من ${targets.size})."
                    refreshPacks()
                }
                status.text = if (allStyles) "اكتملت الخرائط الأربع بالتتابع وأصبحت محفوظة على الهاتف." else "اكتمل تنزيل ${styles[styleIndex]} وأصبحت المنطقة محفوظة على الهاتف."
            } catch (e: Exception) {
                status.text = "فشل التنزيل: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                download.isEnabled = true
                findViewById<Button>(R.id.offDownloadAll).isEnabled = true
                refreshPacks()
            }
        }
    }
    private fun observePack(pack: MTOfflinePack) {
        progressJob?.cancel()
        stateJob?.cancel()
        progressJob = activityScope.launch {
            pack.progressFlow.collect { p ->
                val pct = (p.percentage * 100.0).toInt().coerceIn(0, 100)
                progress.progress = pct
                status.text = "التنزيل: $pct% — ${p.downloadedResources} من ${p.totalResources} ملف"
            }
        }
        stateJob = activityScope.launch {
            pack.stateFlow.collect { s ->
                when (s) {
                    MTOfflinePackState.COMPLETED -> {
                        status.text = "اكتمل التنزيل. المنطقة محفوظة على الهاتف ويمكن فتحها دون إنترنت."
                        progress.progress = 100
                        download.isEnabled = true
                        refreshPacks()
                    }
                    MTOfflinePackState.FAILED -> {
                        status.text = "فشل التنزيل. تحقق من الإنترنت ومفتاح MapTiler."
                        download.isEnabled = true
                        refreshPacks()
                    }
                    MTOfflinePackState.PAUSED -> {
                        status.text = "التنزيل متوقف مؤقتاً. يمكنك استكماله من قائمة المناطق."
                        download.isEnabled = true
                        refreshPacks()
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun refreshPacks() {
        activityScope.launch {
            try {
                val packs = MTOfflineManager.getPacks(applicationContext)
                packList.removeAllViews()
                if (packs.isEmpty()) {
                    packList.addView(TextView(this@OfflineMapsActivity).apply { text = "لا توجد مناطق محفوظة بعد." })
                    return@launch
                }
                packs.forEach { pack ->
                    val data = try { JSONObject(String(pack.contextData ?: ByteArray(0))) } catch (_: Exception) { JSONObject() }
                    val name = data.optString("name", "منطقة محفوظة")
                    val row = LinearLayout(this@OfflineMapsActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(10, 8, 10, 8)
                        setBackgroundColor(0xFFF1F6FB.toInt())
                    }
                    val label = TextView(this@OfflineMapsActivity).apply {
                        text = "$name — ${pack.state.name} — ${android.text.format.Formatter.formatFileSize(applicationContext, pack.metadata.size)}"
                        textSize = 13f
                        setTextColor(0xFF123C66.toInt())
                    }
                    row.addView(label)
                    val actions = LinearLayout(this@OfflineMapsActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    val open = Button(this@OfflineMapsActivity).apply {
                        text = "فتح"
                        isEnabled = pack.state == MTOfflinePackState.COMPLETED
                        setOnClickListener { openPack(pack) }
                    }
                    val resume = Button(this@OfflineMapsActivity).apply {
                        text = "استكمال"
                        isEnabled = pack.state == MTOfflinePackState.PAUSED || pack.state == MTOfflinePackState.FAILED
                        setOnClickListener {
                            activityScope.launch {
                                try {
                                    activePack = pack
                                    observePack(pack)
                                    pack.resume(useBackground = true)
                                    status.text = "جارٍ استكمال تنزيل المنطقة..."
                                } catch (e: Exception) { status.text = "تعذر الاستكمال: ${e.localizedMessage}" }
                            }
                        }
                    }
                    val remove = Button(this@OfflineMapsActivity).apply {
                        text = "حذف"
                        setOnClickListener {
                            activityScope.launch {
                                try {
                                    MTOfflineManager.removePack(applicationContext, pack)
                                    if (activePack?.id == pack.id) {
                                        activePack = null
                                        progressJob?.cancel()
                                        stateJob?.cancel()
                                        controller.unloadOfflinePack(MTMapReferenceStyle.STREETS)
                                    }
                                    status.text = "تم حذف المنطقة وتحرير مساحتها."
                                    refreshPacks()
                                } catch (e: Exception) { status.text = "تعذر حذف المنطقة: ${e.localizedMessage}" }
                            }
                        }
                    }
                    actions.addView(open, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    actions.addView(resume, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    actions.addView(remove, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(actions)
                    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    lp.bottomMargin = 8
                    packList.addView(row, lp)
                }
            } catch (e: Exception) {
                status.text = "تعذر قراءة المناطق المحفوظة: ${e.localizedMessage}"
            }
        }
    }

    private fun openPack(pack: MTOfflinePack) {
        activityScope.launch {
            try {
                controller.loadOfflinePack(pack, limitToRegion = true)
                activePack = pack
                status.text = "تم فتح المنطقة المحفوظة. يمكنك فصل الإنترنت واختبارها."
            } catch (e: Exception) {
                status.text = "تعذر فتح الخريطة المحفوظة: ${e.localizedMessage}"
            }
        }
    }

    override fun onDestroy() {
        progressJob?.cancel()
        stateJob?.cancel()
        super.onDestroy()
    }
}
