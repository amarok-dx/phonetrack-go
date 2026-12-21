package app.phonetrackgo

import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import java.util.concurrent.Executors

/**
 * Two states: MOVING and STILL. While moving, the GPS interval follows the profile and the speed
 * (on foot rarely, driving often). Long intervals switch the GPS on only for each fix, with a time limit
 * so it does not search for satellites indoors. While still, the position is checked with Wi-Fi/cell
 * location and the significant-motion sensor wakes the GPS.
 */
class LogService : Service() {
    private lateinit var lm: LocationManager
    private lateinit var sm: SensorManager
    private val h = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadExecutor()
    private val filter = TrackFilter()
    private var still = false
    private var lastMove = 0L
    private var lastUpload = 0L
    private var interval: Long? = -1L
    private var mode: Mode? = null
    private var fast = false
    private var followAt: Fix? = null
    private var followR = 0
    private lateinit var followPi: PendingIntent

    /** Leaving the adaptive zone (system proximity alert, from Wi-Fi/cell): take a position at once. */
    private val followExit = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, true) != false) return
            followAt = null
            if (still) { lastMove = SystemClock.elapsedRealtime(); setStill(false) }
            else if (mode == Mode.POLL_GPS || mode == Mode.POLL_NET) { h.removeCallbacks(poll); h.post(poll) }
        }
    }

    /** (Re)draws the adaptive zone around [f]; skipped while the current one still fits. */
    @SuppressLint("MissingPermission")
    private fun follow(fix: Fix?) {
        val f = fix ?: lastPlace()
        val r = followRadius(Store(this).follow, still, maxOf(f?.speed ?: 0f, filter.speed.toFloat()), interval)
        if (r == null || f == null) { clearFollow(); return }
        val at = followAt
        if (at != null && r == followR && distanceM(at, f) < r / 3.0) return
        runCatching {
            lm.removeProximityAlert(followPi)
            lm.addProximityAlert(f.lat, f.lon, r.toFloat(), -1, followPi)
            followAt = f; followR = r
        }
    }

    /** Without a fresh GPS point (indoors after a restart): last saved point, else the system's last known place. */
    @SuppressLint("MissingPermission")
    private fun lastPlace(): Fix? {
        val now = System.currentTimeMillis() / 1000
        Db.get(this).between(now - 86400, now + 60).lastOrNull()?.let { return it }
        val l = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 3_600_000 }.maxByOrNull { it.time } ?: return null
        return Fix(l.time / 1000, l.latitude, l.longitude, l.accuracy)
    }

    private fun clearFollow() {
        if (followAt != null) runCatching { lm.removeProximityAlert(followPi) }
        followAt = null; followR = 0
    }
    private var wifi = false
    private var lastBeat = 0L
    private var zone: Zone? = null

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = listen()
    }
    private val wifiWatch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { h.post { wifi = true; listen() } }
        // losing Wi-Fi while still = probably leaving, even if the motion sensor slept through it
        override fun onLost(n: Network) { h.post { wifi = false; if (still) { lastMove = SystemClock.elapsedRealtime(); setStill(false) } else listen() } }
    }

    private fun battery() = getSystemService(BatteryManager::class.java)
    private fun level() = battery().getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) = onFix(l)
        override fun onProviderDisabled(p: String) {}
        override fun onProviderEnabled(p: String) {}
        @Deprecated("") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
    }
    private val motion = object : TriggerEventListener() {
        override fun onTrigger(e: TriggerEvent?) { lastMove = SystemClock.elapsedRealtime(); setStill(false) }
    }
    /** One fix: GPS or Wi-Fi/cell switched on until a good position or the time limit. */
    private val poll = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            val m = mode ?: return
            val iv = interval ?: return
            lm.removeUpdates(gps)
            h.removeCallbacks(giveUp)
            val provider = if (m == Mode.POLL_NET) LocationManager.NETWORK_PROVIDER else LocationManager.GPS_PROVIDER
            runCatching { lm.requestLocationUpdates(provider, 0L, 0f, gps, Looper.getMainLooper()) }
            val t = Store(this@LogService).prof.timeoutS
            if (t > 0) h.postDelayed(giveUp, t * 1000L)
            h.postDelayed(this, iv)
        }
    }
    private val giveUp = Runnable { if (mode != Mode.CONTINUOUS) lm.removeUpdates(gps) }

    private fun stopFix() {
        lm.removeUpdates(gps)
        h.removeCallbacks(poll)
        h.removeCallbacks(giveUp)
    }

    private fun netAvailable() = runCatching {
        lm.allProviders.contains(LocationManager.NETWORK_PROVIDER) && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(false)

    private val tick = object : Runnable {
        override fun run() {
            val stillAfter = maxOf(STILL_AFTER_MS, Store(this@LogService).prof.walkMs * 2 + 30_000)
            if (!still && SystemClock.elapsedRealtime() - lastMove > stillAfter) setStill(true)
            listen() // the battery level may have changed
            heartbeat()
            h.postDelayed(this, 30_000)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(1, note())
            lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
            followPi = PendingIntent.getBroadcast(this, 7, Intent(FOLLOW).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(followExit, IntentFilter(FOLLOW), RECEIVER_NOT_EXPORTED)
            else registerReceiver(followExit, IntentFilter(FOLLOW))
            running = true
            Store(this).recording = true
            lastMove = SystemClock.elapsedRealtime()
            listen()
            follow(null)
            h.postDelayed(tick, 30_000)
            registerReceiver(power, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) })
            getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiWatch)
        } catch (e: SecurityException) {
            status = getString(R.string.no_location_permission); stopSelf()
        }
        return START_STICKY
    }

    private fun note(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("log", getString(R.string.recording_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "log").setSmallIcon(R.drawable.ic_notify).setContentTitle("PhoneTrack Go")
            .setContentText(zone?.let { getString(R.string.note_zone, it.name) } ?: getString(if (still) R.string.note_still else R.string.note_moving))
            .setContentIntent(open).setOngoing(true).build()
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        if (!running) return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) != null
        val pr = Store(this).prof
        filter.maxAcc = pr.maxAcc.toFloat()
        filter.minDist = pr.minDistM.toDouble()
        val charging = battery().isCharging
        val wanted = gpsInterval(still, charging, level(), wifi, sensor, fast, pr, zone)
        val m = wanted?.let { fixMode(it, still, charging, pr, netAvailable()) }
        status = (zone?.let { getString(R.string.status_zone, it.name) } ?: getString(if (still) R.string.status_still else R.string.status_moving)) +
            when {
                wanted == null -> ", " + getString(R.string.gps_off)
                m == Mode.POLL_NET -> ", " + getString(R.string.net_check, wanted / 60_000)
                else -> ", " + getString(R.string.gps_every, if (wanted < 60_000) "${wanted / 1000} s" else "${wanted / 60_000} min")
            } + (if (followR > 0) ", " + getString(R.string.follow_status, followR) else "")
        if (wanted == interval && m == mode) return
        interval = wanted
        mode = m
        stopFix()
        when (m) {
            null -> {}
            Mode.CONTINUOUS -> lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, wanted!!, 0f, gps, Looper.getMainLooper())
            Mode.POLL_GPS, Mode.POLL_NET -> h.post(poll)
        }
    }

    /** With GPS off, repeats the last place every 10 min so others know the phone is alive. */
    private fun heartbeat() {
        if (interval != null && mode != Mode.POLL_NET) return
        // inside a zone report its centre
        val p = filter.last?.let { l -> zone?.let { l.copy(lat = it.lat, lon = it.lon) } ?: l } ?: return
        val now = System.currentTimeMillis() / 1000
        if (now - maxOf(p.ts, lastBeat) < TrackFilter.HEARTBEAT_S) return
        lastBeat = now
        Db.get(this).add(p.copy(ts = now, speed = 0f, bat = level()))
        upload()
    }

    private fun setStill(s: Boolean) {
        if (!running || s == still) return
        still = s
        if (s) fast = false
        listen()
        if (!still) lastUpload = 0 // upload at once after starting to move
        if (still) {
            sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.requestTriggerSensor(motion, it) }
            followAt = null
            follow(filter.last)
            upload()
        }
        getSystemService(NotificationManager::class.java).notify(1, note())
    }

    private fun onFix(l: Location) {
        val bat = level()
        val f = Fix(l.time / 1000, l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 999f,
            if (l.hasAltitude()) l.altitude else null, if (l.hasSpeed()) l.speed else null,
            if (l.hasBearing()) l.bearing else null, bat)
        if (l.provider == LocationManager.NETWORK_PROVIDER) {
            // Wi-Fi/cell check while still: never recorded, only tells whether the phone has left
            lm.removeUpdates(gps); h.removeCallbacks(giveUp)
            if (netMoved(filter.last, f)) { lastMove = SystemClock.elapsedRealtime(); setStill(false) }
            return
        }
        // single fix taken: switch the GPS off until the next one
        if (mode == Mode.POLL_GPS && f.acc <= filter.maxAcc) { lm.removeUpdates(gps); h.removeCallbacks(giveUp) }
        val verdict = filter.offer(f)
        if (verdict == Verdict.MOVE) {
            val v = maxOf(f.speed ?: 0f, filter.speed.toFloat())
            val nowFast = if (fast) v > DRIVE_MPS * 0.6f else v > DRIVE_MPS
            if (nowFast != fast) { fast = nowFast; h.post { listen() } }
        }
        if (verdict != Verdict.BAD) {
            val before = zone
            zone = zoneAt(Store(this).zones, f.lat, f.lon)
            if (before != null && zone == null) lastUpload = 0 // report leaving a zone at once
            val z = zone
            if (z != before) {
                // entering a zone: one point at its centre, then upload
                if (z != null && z.noRecord) { Db.get(this).add(f.copy(lat = z.lat, lon = z.lon, speed = 0f)); upload() }
                listen()
                getSystemService(NotificationManager::class.java).notify(1, note())
            }
            if (z != null && z.noRecord) {
                if (verdict == Verdict.MOVE) { lastMove = SystemClock.elapsedRealtime(); setStill(false) }
                return
            }
        }
        if (verdict == Verdict.MOVE || verdict == Verdict.HEARTBEAT) follow(filter.last)
        when (verdict) {
            Verdict.MOVE -> { Db.get(this).add(f); lastMove = SystemClock.elapsedRealtime(); setStill(false) }
            Verdict.HEARTBEAT -> Db.get(this).add(f)
            else -> return
        }
        if (SystemClock.elapsedRealtime() - lastUpload > uploadInterval(battery().isCharging, f.bat ?: 100, nearZone(Store(this).zones, f.lat, f.lon))) upload()
    }

    private fun upload() {
        lastUpload = SystemClock.elapsedRealtime()
        val app = applicationContext
        net.execute { send(app) }
    }

    override fun onDestroy() {
        if (running) {
            running = false
            status = ""
            h.removeCallbacks(tick)
            runCatching { unregisterReceiver(power) }
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifiWatch) }
            stopFix()
            clearFollow()
            runCatching { unregisterReceiver(followExit) }
            sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.cancelTriggerSensor(motion, it) }
            upload()
        }
        net.shutdown()
        super.onDestroy()
    }

    companion object {
        const val STILL_AFTER_MS = 180_000L
        const val FOLLOW = "app.phonetrackgo.FOLLOW"
        @Volatile var running = false
        @Volatile var status = ""
        @Volatile var uploadError: String? = null
        @Volatile var haError: String? = null

        @Synchronized fun send(c: Context) {
            val prefs = c.getSharedPreferences("s", Context.MODE_PRIVATE)
            val t = Target.parse(prefs.getString("link", "") ?: "")
            val name = prefs.getString("device", null)?.takeIf { it.isNotBlank() } ?: t?.device ?: Build.MODEL
            val db = Db.get(c)
            sendHa(prefs.getString("ha", "") ?: "", name, db, prefs)
            if (t == null) return
            while (true) {
                val batch = db.unsent()
                if (batch.isEmpty()) { uploadError = null; return }
                uploadError = post(t.url(name), body(batch.map { it.second }))
                if (uploadError != null) return
                db.markSent(batch.last().first)
            }
        }

        /** Only the newest position goes to HA; old ones must not trigger automations. */
        private fun sendHa(url: String, name: String, db: Db, prefs: android.content.SharedPreferences) {
            if (!url.startsWith("https://")) { haError = null; return }
            val now = System.currentTimeMillis() / 1000
            val p = db.between(now - 900, now + 60).lastOrNull() ?: return
            if (p.ts == prefs.getLong("haTs", 0)) return
            haError = postHa(url, haUser(name), p)
            if (haError == null) prefs.edit().putLong("haTs", p.ts).apply()
        }
    }
}
