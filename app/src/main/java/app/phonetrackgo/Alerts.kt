package app.phonetrackgo

import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

/** Zone notifications: a PhoneTrack geofence POSTs to this phone's UnifiedPush endpoint. */
data class Fence(val id: Int, val name: String, val urlEnter: String, val urlLeave: String)
data class OwnDevice(val sessionId: Int, val deviceId: Int, val fences: List<Fence>)

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

/** PhoneTrack turns the URL query into the POST body. */
fun hookUrl(endpoint: String, event: String, zone: String, device: String) =
    endpoint + "?pt=$event&z=${enc(zone)}&d=${enc(device)}"

/** Notifications use a fixed radius, larger than the GPS pause radius. */
const val ALERT_RADIUS = 500

/** Name of our geofence; used to recognise and replace it. */
fun fenceName(me: String, zone: String) = "PTG $me: $zone"

/** Push body -> (title, string resource of the text). */
fun parsePush(body: String): Pair<String, Int>? {
    val p = body.split('&').mapNotNull {
        val kv = it.split('=', limit = 2)
        if (kv.size == 2) kv[0] to runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrDefault(kv[1]) else null
    }.toMap()
    val text = when (p["pt"]) {
        "enter" -> R.string.event_enter
        "leave" -> R.string.event_leave
        "test" -> R.string.event_test
        else -> return null
    }
    return listOfNotNull(p["d"], p["z"]).joinToString(" · ").ifEmpty { "PhoneTrack Go" } to text
}

/** Devices of an own session from /sessions (shared sessions lack "shares"); null = not ours. */
fun findOwnDevices(json: String, token: String): Map<String, OwnDevice>? {
    val root = JSONObject(json)
    val s = root.keys().asSequence().mapNotNull { root.optJSONObject(it) }
        .firstOrNull { it.optString("token") == token && it.has("shares") } ?: return null
    val devices = s.optJSONArray("devices") ?: return emptyMap()
    return (0 until devices.length()).map { devices.getJSONObject(it) }.associate { d ->
        val f = d.optJSONObject("geofences")
        val fences = f?.keys()?.asSequence()?.mapNotNull { f.optJSONObject(it) }
            ?.map { Fence(it.getInt("id"), it.optString("name"), it.optString("urlenter"), it.optString("urlleave")) }?.toList()
        d.optString("name") to OwnDevice(s.getInt("id"), d.getInt("id"), fences.orEmpty())
    }
}

fun findOwnDevice(json: String, token: String, device: String): OwnDevice? = findOwnDevices(json, token)?.get(device)

/** Body of the request creating a geofence around a zone. */
fun fenceBody(me: String, device: String, z: Zone, endpoint: String, enter: Boolean, leave: Boolean): String {
    val dLat = ALERT_RADIUS / 110540.0
    val dLon = ALERT_RADIUS / (111320.0 * Math.cos(Math.toRadians(z.lat)))
    return JSONObject().put("name", fenceName(me, z.name))
        .put("latmin", z.lat - dLat).put("latmax", z.lat + dLat).put("lonmin", z.lon - dLon).put("lonmax", z.lon + dLon)
        .put("urlenter", if (enter) hookUrl(endpoint, "enter", z.name, device) else "")
        .put("urlleave", if (leave) hookUrl(endpoint, "leave", z.name, device) else "")
        .put("urlenterpost", 1).put("urlleavepost", 1).put("sendemail", 0).put("emailaddr", "").put("sendnotif", 0)
        .toString()
}
