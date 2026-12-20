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
 * Two modes: MOVING (GPS every 5 s) and STILL (GPS off almost all the time: one fix every 5 min
 * plus the significant-motion sensor, which wakes the GPS).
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
    private val tick = object : Runnable {
        override fun run() {
            if (!still && SystemClock.elapsedRealtime() - lastMove > STILL_AFTER_MS) setStill(true)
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
            running = true
            Store(this).recording = true
            lastMove = SystemClock.elapsedRealtime()
            listen()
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
        val wanted = Store(this).let { gpsInterval(still, battery().isCharging, level(), wifi, sensor, it.moveMs, it.stillMs, zone) }
        status = (zone?.let { getString(R.string.status_zone, it.name) } ?: getString(if (still) R.string.status_still else R.string.status_moving)) +
            if (wanted == null) ", " + getString(R.string.gps_off) else ""
        if (wanted == interval) return
        interval = wanted
        lm.removeUpdates(gps)
        if (wanted != null) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, wanted, 0f, gps, Looper.getMainLooper())
    }

    /** With GPS off, repeats the last place every 10 min so others know the phone is alive. */
    private fun heartbeat() {
        if (interval != null) return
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
        listen()
        if (!still) lastUpload = 0 // upload at once after starting to move
        if (still) {
            sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.requestTriggerSensor(motion, it) }
            upload()
        }
        getSystemService(NotificationManager::class.java).notify(1, note())
    }

    private fun onFix(l: Location) {
        val bat = level()
        val f = Fix(l.time / 1000, l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else 999f,
            if (l.hasAltitude()) l.altitude else null, if (l.hasSpeed()) l.speed else null,
            if (l.hasBearing()) l.bearing else null, bat)
        val verdict = filter.offer(f)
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
            lm.removeUpdates(gps)
            sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sm.cancelTriggerSensor(motion, it) }
            upload()
        }
        net.shutdown()
        super.onDestroy()
    }

    companion object {
        const val STILL_AFTER_MS = 180_000L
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
