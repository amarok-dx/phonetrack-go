package app.phonetrackgo

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import com.nextcloud.android.sso.helper.SingleAccountHelper
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

/** One list entry: this phone or another device of the session. */
private data class Row(val name: String, val mine: Boolean, val last: Device?)

class MainActivity : AppCompatActivity() {
    private lateinit var store: Store
    private lateinit var mapView: MapView
    private var map: MapLibreMap? = null
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var rows = listOf<Row>()
    private var selected: String? = null
    private var daysBack = 0
    private var track = listOf<Fix>()
    private var trackNote = ""
    private var loading = false
    private var error: String? = null
    private var lastFetch = 0L
    private var framedAll = false
    private var styleName = ""

    private val refresh = object : Runnable {
        override fun run() { reload(); h.postDelayed(this, 15_000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        store = Store(this)
        store.applyTheme()
        super.onCreate(b)
        MapLibre.getInstance(this)
        val root = CoordinatorLayout(this)
        mapView = MapView(this)
        root.addView(mapView, MATCH_PARENT, MATCH_PARENT)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(20)) }
        val night = resources.configuration.uiMode and 0x30 == 0x20
        val sheet = NestedScrollView(this).apply {
            background = GradientDrawable().apply {
                setColor(if (night) Color.parseColor("#171717") else Color.WHITE)
                val r = dp(16).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dp(12).toFloat()
            addView(content)
        }
        val behavior = BottomSheetBehavior<NestedScrollView>().apply {
            peekHeight = dp(120); isFitToContents = false; halfExpandedRatio = 0.5f
            state = BottomSheetBehavior.STATE_HALF_EXPANDED
        }
        root.addView(sheet, CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { this.behavior = behavior })
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (selected != null) select(null) else finish() }
        })

        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.cameraPosition = CameraPosition.Builder().target(LatLng(52.0, 19.0)).zoom(5.0).build()
            m.addOnMapClickListener { at ->
                val p = m.projection.toScreenLocation(at)
                val r = dp(24).toFloat()
                m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), "devices")
                    .firstOrNull()?.getStringProperty("id")?.let { select(it); true } ?: false
            }
            m.addOnMapLongClickListener { at ->
                zoneDialog(this, store, Zone(getString(R.string.zone_default_name, store.zones.size + 1), at.latitude, at.longitude), -1) { drawMap() }
                true
            }
            loadStyle()
        }
    }

    private fun loadStyle() {
        val m = map ?: return
        styleName = store.mapStyle
        m.setStyle(Style.Builder().fromUri("https://tiles.openfreemap.org/styles/$styleName")) { s ->
            s.addSource(GeoJsonSource("track")); s.addSource(GeoJsonSource("devices")); s.addSource(GeoJsonSource("zones"))
            s.addLayer(FillLayer("zones", "zones").withProperties(fillColor("#0082C9"), fillOpacity(0.15f), fillOutlineColor("#0082C9")))
            s.addLayer(LineLayer("track", "track").withProperties(lineColor(Expression.get("color")),
                lineWidth(store.lineWidth.toFloat()), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
            s.addLayer(CircleLayer("devices", "devices").withProperties(circleRadius(11f),
                circleColor(Expression.get("color")), circleStrokeColor("#FFFFFF"), circleStrokeWidth(3f)))
            s.addLayer(SymbolLayer("names", "devices").withProperties(textField(Expression.get("name")),
                textFont(arrayOf("Noto Sans Regular")), textSize(13f), textOffset(arrayOf(0f, 1.6f)),
                textColor("#222222"), textHaloColor("#FFFFFF"), textHaloWidth(2f), textAllowOverlap(true)))
            drawMap()
        }
    }

    // ---- data ----

    /** List from cache and database (in background); fresh server positions every 30 s. */
    private fun reload() {
        val app = applicationContext
        val now = System.currentTimeMillis() / 1000
        val fetch = store.account != null && SystemClock.elapsedRealtime() - lastFetch > 30_000
        if (fetch) lastFetch = SystemClock.elapsedRealtime()
        io.execute {
            if (fetch) runCatching {
                val token = Target.parse(store.link)!!.token
                lastPositions(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token).also { parsePositions(it) }
            }.onSuccess { error = null; store.p.edit().putString("others", it).apply() }
                .onFailure { error = getString(R.string.devices_failed, it.javaClass.simpleName) }
            val server = runCatching { parsePositions(store.p.getString("others", "{}")!!) }.getOrDefault(emptyList())
            val local = Db.get(app).between(now - 7 * 86400, now + 60).lastOrNull()
            val me = store.me
            val mine = listOfNotNull(server.firstOrNull { it.name == me },
                local?.let { Device(me, it.lat, it.lon, it.ts, it.bat, null) }).maxByOrNull { it.ts }
                ?.let { m -> m.copy(color = server.firstOrNull { it.name == me }?.color) }
            val list = listOf(Row(me, true, mine)) + server.filter { it.name != me }.map { Row(it.name, false, it) }
            h.post { if (!isDestroyed) { rows = list; render(); drawMap() } }
        }
        if (selected != null && daysBack == 0 && fetch) loadTrack(false)
    }

    private fun dayStart(): Calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, -daysBack)
    }

    /** History of the selected device from the server (for this phone also from its database). */
    private fun loadTrack(frame: Boolean) {
        val name = selected ?: return
        val day = daysBack
        val start = dayStart()
        val from = start.timeInMillis / 1000
        val to = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis / 1000
        val app = applicationContext
        if (frame) { loading = true; track = emptyList(); trackNote = ""; render(); drawMap() }
        io.execute {
            var note = ""
            var server = emptyList<Fix>()
            if (store.account != null) runCatching {
                val token = Target.parse(store.link)!!.token
                history(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token, from, name)
            }.onSuccess { server = it }.onFailure { note = getString(R.string.history_failed, it.javaClass.simpleName, it.message.orEmpty().take(120)) }
            else note = getString(R.string.history_login)
            val local = if (name == store.me) Db.get(app).between(from, to) else emptyList()
            val points = clean((server + local).filter { it.ts >= from && it.ts < to })
            h.post {
                if (isDestroyed || selected != name || daysBack != day) return@post
                loading = false; track = points; trackNote = note
                render(); drawMap()
                if (frame) frame(points.map { LatLng(it.lat, it.lon) })
            }
        }
    }

    private fun select(name: String?) {
        selected = name; daysBack = 0; track = emptyList(); loading = false
        render(); drawMap()
        if (name == null) frame(rows.mapNotNull { r -> r.last?.let { LatLng(it.lat, it.lon) } })
        else {
            // show the current place at once; the track is framed when history arrives
            frame(listOfNotNull(rows.firstOrNull { it.name == name }?.last?.let { LatLng(it.lat, it.lon) }))
            loadTrack(true)
        }
    }

    // ---- views ----

    private fun text(t: String, size: Float, bold: Boolean = false, dim: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; paint.isFakeBoldText = bold; if (dim) alpha = 0.7f; setPadding(0, dp(2), 0, dp(2))
    }

    private fun button(t: String, primary: Boolean, click: () -> Unit) =
        MaterialButton(this, null, if (primary) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = t; isAllCaps = false; cornerRadius = dp(22); textSize = 15f; setOnClickListener { click() }
        }

    private fun avatar(name: String, color: Int, size: Int) = TextView(this).apply {
        text = name.take(1).uppercase(); gravity = Gravity.CENTER; textSize = size / 2.6f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(12) }
    }

    private fun summary(d: Device?): String {
        if (d == null) return getString(R.string.no_position)
        val (res, n) = ago(System.currentTimeMillis() / 1000 - d.ts)
        return getString(res, n) + (d.bat?.let { " · " + getString(R.string.battery_level, it) } ?: "")
    }

    private fun render() {
        content.removeAllViews()
        content.addView(View(this).apply { background = GradientDrawable().apply { setColor(0x66888888); cornerRadius = dp(3).toFloat() } },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
        val row = rows.firstOrNull { it.name == selected }
        if (selected == null || row == null) renderList() else renderDetail(row)
        content.addView(text(getString(R.string.map_credit), 11f, dim = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) })
    }

    private fun renderList() {
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(getString(R.string.devices), 22f, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(button("⚙ " + getString(R.string.settings), false) { startActivity(Intent(this, SettingsActivity::class.java)) })
        content.addView(head)
        for (r in rows) {
            val line = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)); setOnClickListener { select(r.name) }
            }
            line.addView(avatar(store.label(r.name), store.color(r.name, r.last?.color), 44))
            val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            words.addView(text(store.label(r.name) + if (r.mine) "  · " + getString(R.string.this_phone) else "", 16f, bold = true))
            words.addView(text(summary(r.last) + if (r.mine && LogService.running) " · ${LogService.status}" else "", 13f, dim = true))
            line.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            line.addView(text("›", 22f, dim = true))
            content.addView(line)
        }
        error?.let { content.addView(text(it, 13f)) }
        if (store.account == null) content.addView(text(getString(R.string.login_to_see), 13f, dim = true))
        content.addView(button(getString(if (LogService.running) R.string.stop_recording else R.string.start_recording), !LogService.running) {
            if (LogService.running) stop() else start()
        }, MATCH_PARENT, WRAP_CONTENT)
        val pending = Db.get(this).pending()
        val problem = LogService.uploadError ?: LogService.haError
        if (pending > 0 || problem != null) content.addView(text(getString(R.string.pending, pending) + (problem?.let { " · $it" } ?: ""), 12f, dim = true))
    }

    private fun renderDetail(r: Row) {
        content.addView(button("‹ " + getString(R.string.all_devices), false) { select(null) })
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(4)) }
        head.addView(avatar(store.label(r.name), store.color(r.name, r.last?.color), 56))
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text(store.label(r.name), 22f, bold = true))
        words.addView(text(summary(r.last), 14f, dim = true))
        head.addView(words)
        content.addView(head)
        r.last?.let { d ->
            content.addView(text("%.5f, %.5f · %s".format(Locale.US, d.lat, d.lon,
                SimpleDateFormat("d.MM HH:mm", Locale.US).format(Date(d.ts * 1000))), 13f, dim = true))
        }
        val actions = LinearLayout(this)
        fun half() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        r.last?.let { d ->
            actions.addView(button(getString(R.string.navigate), true) {
                val uri = Uri.parse("geo:${d.lat},${d.lon}?q=${d.lat},${d.lon}(${Uri.encode(store.label(r.name))})")
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure { Toast.makeText(this, getString(R.string.no_map_app), Toast.LENGTH_SHORT).show() }
            }, half())
        }
        actions.addView(button(getString(R.string.personalize), false) { personalize(r) }, half())
        content.addView(actions)
        if (!r.mine && store.account != null) content.addView(button(getString(R.string.zone_notifications), false) { alerts(r.name) }, MATCH_PARENT, WRAP_CONTENT)

        content.addView(text(getString(R.string.history), 16f, bold = true).apply { setPadding(0, dp(12), 0, 0) })
        val days = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun go(n: Int) { daysBack = maxOf(0, n); loadTrack(true) }
        val cal = dayStart()
        days.addView(button("‹", false) { go(daysBack + 1) })
        days.addView(text((if (daysBack == 0) getString(R.string.today) else SimpleDateFormat("EEE, d MMMM", Locale.getDefault()).format(cal.time)) + " ▾", 16f).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                DatePickerDialog(this@MainActivity, { _, y, mo, d ->
                    val picked = Calendar.getInstance().apply { clear(); set(y, mo, d) }.timeInMillis
                    val today = Calendar.getInstance().let { t -> Calendar.getInstance().apply { clear(); set(t[Calendar.YEAR], t[Calendar.MONTH], t[Calendar.DAY_OF_MONTH]) } }.timeInMillis
                    go(Math.round((today - picked) / 86_400_000.0).toInt())
                }, cal[Calendar.YEAR], cal[Calendar.MONTH], cal[Calendar.DAY_OF_MONTH]).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        days.addView(button("›", false) { go(daysBack - 1) })
        content.addView(days)

        val time = SimpleDateFormat("HH:mm", Locale.US)
        content.addView(text(when {
            loading -> getString(R.string.loading_history)
            track.isEmpty() -> getString(R.string.no_points)
            else -> getString(R.string.track_summary, lengthM(track) / 1000, time.format(Date(track.first().ts * 1000)), time.format(Date(track.last().ts * 1000)), track.size)
        }, 14f))
        if (trackNote.isNotEmpty()) content.addView(text(trackNote, 13f, dim = true))
    }

    private fun <T> online(work: () -> T, done: (T) -> Unit) {
        io.execute {
            val res = runCatching(work)
            h.post {
                if (isDestroyed) return@post
                res.onSuccess(done).onFailure { showError(this, it) }
            }
        }
    }

    /** Which zones notify about this device (state from the server). */
    private fun alerts(device: String) {
        val zones = store.zones
        if (zones.isEmpty()) { Toast.makeText(this, getString(R.string.add_zone_first), Toast.LENGTH_LONG).show(); return }
        if (store.endpoint.isEmpty()) { enablePush(this) { alerts(device) }; return }
        val app = applicationContext
        val token = Target.parse(store.link)?.token ?: return
        val me = store.me
        val endpoint = store.endpoint
        online({ ownDevice(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token, device) }) { d ->
            if (d == null) { Toast.makeText(this, getString(R.string.owner_only), Toast.LENGTH_LONG).show(); return@online }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
            val checks = zones.map { z ->
                val old = d.fences.firstOrNull { it.name == fenceName(me, z.name) }
                box.addView(text(z.name, 16f, bold = true))
                val enter = CheckBox(this).apply { text = getString(R.string.on_enter); isChecked = old?.urlEnter?.startsWith(endpoint) == true }
                val leave = CheckBox(this).apply { text = getString(R.string.on_leave); isChecked = old?.urlLeave?.startsWith(endpoint) == true }
                box.addView(enter); box.addView(leave)
                Triple(z, enter, leave)
            }
            AlertDialog.Builder(this).setTitle(getString(R.string.alerts_title, store.label(device), ALERT_RADIUS))
                .setView(ScrollView(this).apply { addView(box) })
                .setPositiveButton(R.string.save) { _, _ ->
                    val wanted = checks.map { (z, e, l) -> Triple(z, e.isChecked, l.isChecked) }
                    online({ saveAlerts(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token, device, me, endpoint, wanted) }) {
                        Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    private fun personalize(r: Row) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = EditText(this).apply { setText(store.label(r.name)); setSingleLine() }
        box.addView(name, MATCH_PARENT, WRAP_CONTENT)
        var chosen: String? = null
        val colors = LinearLayout(this)
        val dots = PALETTE.map { c ->
            View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(c)) }
                alpha = if (Color.parseColor(c) == store.color(r.name, r.last?.color)) 1f else 0.35f
            }
        }
        dots.forEachIndexed { i, dot ->
            dot.setOnClickListener { chosen = PALETTE[i]; dots.forEach { it.alpha = 0.35f }; dot.alpha = 1f }
            colors.addView(dot, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(4) })
        }
        box.addView(colors)
        AlertDialog.Builder(this).setTitle(R.string.personalization).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                store.setLabel(r.name, name.text.toString().takeIf { it != r.name } ?: "")
                chosen?.let { store.setColor(r.name, it) }
                render(); drawMap()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun drawMap() {
        val style = map?.style ?: return
        if (!style.isFullyLoaded) return
        val shown = if (selected == null) rows else rows.filter { it.name == selected }
        style.getSourceAs<GeoJsonSource>("devices")?.setGeoJson(FeatureCollection.fromFeatures(shown.mapNotNull { r ->
            // for another day the dot stands at the end of that track
            val at = if (selected != null && daysBack > 0) track.lastOrNull()?.let { it.lat to it.lon } else r.last?.let { it.lat to it.lon }
            at?.let { (lat, lon) ->
                Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
                    addStringProperty("id", r.name); addStringProperty("name", store.label(r.name))
                    addStringProperty("color", hex(store.color(r.name, r.last?.color)))
                }
            }
        }))
        val color = hex(store.color(selected ?: "", rows.firstOrNull { it.name == selected }?.last?.color))
        val lines = segments(if (selected == null) emptyList() else track).filter { it.size > 1 }.map { s ->
            Feature.fromGeometry(LineString.fromLngLats(simplify(s).map { Point.fromLngLat(it.lon, it.lat) }))
                .apply { addStringProperty("color", color) }
        }
        style.getSourceAs<GeoJsonSource>("track")?.setGeoJson(FeatureCollection.fromFeatures(lines))
        style.getSourceAs<GeoJsonSource>("zones")?.setGeoJson(FeatureCollection.fromFeatures(store.zones.map { z ->
            val ring = (0..48).map { i ->
                val a = Math.PI * 2 * i / 48
                Point.fromLngLat(z.lon + z.radius * Math.sin(a) / (111320.0 * Math.cos(Math.toRadians(z.lat))), z.lat + z.radius * Math.cos(a) / 110540.0)
            }
            Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
        }))
        if (!framedAll && selected == null) {
            val all = rows.filter { !it.mine || rows.size == 1 }.mapNotNull { r -> r.last?.let { LatLng(it.lat, it.lon) } }
            if (all.isNotEmpty()) { framedAll = true; frame(rows.mapNotNull { r -> r.last?.let { LatLng(it.lat, it.lon) } }) }
        }
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    /** Frame the points in the visible upper half of the screen. */
    private fun frame(points: List<LatLng>) {
        val m = map ?: return
        if (points.isEmpty()) return
        val bottom = mapView.height / 2 + dp(24)
        if (points.distinct().size > 1)
            m.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), dp(48), dp(48), dp(48), bottom))
        else m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(points[0]).zoom(15.0)
            .padding(0.0, 0.0, 0.0, bottom.toDouble()).build()))
    }

    // ---- recording ----

    private fun start() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(wanted.toTypedArray(), 1)
            return
        }
        startForegroundService(Intent(this, LogService::class.java))
        h.postDelayed({ render() }, 500)
        if (store.autostart && !canRunInBackground(this)) askBackground()
    }

    private fun askBackground() {
        AlertDialog.Builder(this).setTitle(R.string.start_on_boot)
            .setMessage(R.string.background_hint)
            .setPositiveButton(R.string.next) { _, _ -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2) }
            .setNegativeButton(R.string.not_now, null).show()
    }

    private fun stop() {
        store.recording = false
        stopService(Intent(this, LogService::class.java))
        h.postDelayed({ render() }, 500)
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(c, p, r)
        if (c != 1) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) start()
        else Toast.makeText(this, getString(R.string.need_precise), Toast.LENGTH_LONG).show()
    }

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() {
        super.onResume(); mapView.onResume()
        lastFetch = 0
        if (map != null && styleName != store.mapStyle) loadStyle()
        else { (map?.style?.getLayer("track") as? LineLayer)?.setProperties(lineWidth(store.lineWidth.toFloat())); drawMap() }
        render(); h.post(refresh)
    }
    override fun onPause() { h.removeCallbacks(refresh); mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onDestroy() { io.shutdown(); mapView.onDestroy(); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); mapView.onSaveInstanceState(out) }
}
