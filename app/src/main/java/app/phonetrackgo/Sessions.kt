package app.phonetrackgo

import org.json.JSONArray
import org.json.JSONObject

const val SESSION = "PhoneTrack Go"

data class Session(val name: String, val token: String, val owner: String?, val devices: List<String>)

/** api/getsessions: own sessions are longer (10 fields); shared ones carry the share token and the owner. */
fun parseSessions(json: String): List<Session> {
    val a = JSONArray(json)
    return (0 until a.length()).mapNotNull { i ->
        val s = a.optJSONArray(i) ?: return@mapNotNull null
        val token = s.optString(1).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Session(s.optString(0), token, if (s.length() >= 10) null else s.optString(2), deviceNames(s.opt(3)))
    }
}

/** Session devices: array or object of [id, name, ...] or {name: ...} entries. */
private fun deviceNames(d: Any?): List<String> {
    val items: List<Any?> = when (d) {
        is JSONArray -> (0 until d.length()).map { d.opt(it) }
        is JSONObject -> d.keys().asSequence().map { d.opt(it) }.toList()
        else -> emptyList()
    }
    return items.mapNotNull {
        when (it) {
            is JSONArray -> it.optString(1)
            is JSONObject -> it.optString("name")
            else -> null
        }?.takeIf { n -> n.isNotEmpty() }
    }
}

fun createdToken(json: String): String? = JSONObject(json).optString("token").takeIf { it.isNotEmpty() }

fun logLink(server: String, token: String) = server.trimEnd('/') + "/index.php/apps/phonetrack/logGet/$token/yourname"

data class Device(val name: String, val lat: Double, val lon: Double, val ts: Long, val bat: Int?, val color: String?)

/** api/getuserlastpositions: {token: {name: {lat, lon, timestamp, batterylevel, color}}}. */
fun parsePositions(json: String): List<Device> {
    val root = JSONObject(json)
    return root.keys().asSequence().flatMap { token ->
        val devices = root.optJSONObject(token) ?: return@flatMap emptySequence<Device>()
        devices.keys().asSequence().mapNotNull { name ->
            val d = devices.optJSONObject(name) ?: return@mapNotNull null
            val lat = d.optDouble("lat")
            val lon = d.optDouble("lon")
            if (lat.isNaN() || lon.isNaN()) return@mapNotNull null
            Device(name, lat, lon, d.optLong("timestamp"), d.optDouble("batterylevel").takeIf { it >= 0 }?.toInt(),
                d.optString("color").takeIf { it.startsWith("#") })
        }
    }.sortedBy { it.name.lowercase() }.toList()
}

/** Age of a position as a string resource and its number. */
fun ago(seconds: Long): Pair<Int, Long> = when {
    seconds < 90 -> R.string.ago_now to 0L
    seconds < 3600 -> R.string.ago_min to seconds / 60
    seconds < 86400 -> R.string.ago_hours to seconds / 3600
    else -> R.string.ago_days to seconds / 86400
}

/** api/getuserpositions: {token: {name: {points: [...]}}} - points of one device. */
fun parseHistory(json: String, device: String): List<Fix> {
    val root = JSONObject(json)
    val token = root.keys().asSequence().firstOrNull() ?: return emptyList()
    val pts = root.optJSONObject(token)?.optJSONObject(device)?.optJSONArray("points") ?: return emptyList()
    return (0 until pts.length()).mapNotNull { i ->
        val p = pts.optJSONObject(i) ?: return@mapNotNull null
        val lat = p.optDouble("lat")
        val lon = p.optDouble("lon")
        if (lat.isNaN() || lon.isNaN()) return@mapNotNull null
        Fix(p.optLong("timestamp"), lat, lon, p.optDouble("accuracy").let { if (it.isNaN() || it < 0) 0f else it.toFloat() })
    }
}

/** History to show: ordered, without duplicates, jumps and jitter while standing. */
fun clean(points: List<Fix>): List<Fix> {
    val f = TrackFilter(maxAcc = 100f)
    return points.sortedBy { it.ts }.distinctBy { it.ts }.filter { f.offer(it).let { v -> v == Verdict.MOVE || v == Verdict.HEARTBEAT } }
}
