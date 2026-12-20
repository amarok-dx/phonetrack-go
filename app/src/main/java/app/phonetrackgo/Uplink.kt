package app.phonetrackgo

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Upload target taken from a PhoneTrack logging link. */
data class Target(val base: String, val token: String, val device: String?) {
    fun url(name: String) = "$base/logPostMultiple/$token/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    companion object {
        private val RE = Regex("""^(https://.+?/apps/phonetrack)/(?:log/\w+|logGet|logPost|logPostMultiple)/([^/?\s]+)(?:/([^/?\s]*))?""")
        fun parse(link: String): Target? = RE.find(link.trim())?.let { m ->
            val dev = m.groupValues[3].takeIf { it.isNotEmpty() && it != "yourname" }
            Target(m.groupValues[1], m.groupValues[2], dev)
        }
    }
}

fun body(points: List<Fix>): String {
    fun v(x: Any?) = x ?: ""
    val arr = JSONArray()
    for (p in points) arr.put(JSONArray(listOf(p.lat, p.lon, p.ts, v(p.alt), p.acc.toDouble(), v(p.bat), "",
        "PhoneTrackGo", v(p.speed?.toDouble()), v(p.bearing?.toDouble()))))
    return JSONObject().put("points", arr).toString()
}

/** Returns null on success, otherwise a short error. */
fun post(url: String, json: String, headers: Map<String, String> = emptyMap()): String? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.outputStream.use { it.write(json.toByteArray()) }
        if (c.responseCode in 200..299) null else "HTTP ${c.responseCode}"
    } finally { c.disconnect() }
} catch (e: Exception) { e.javaClass.simpleName }

/** Home Assistant OwnTracks integration: position to a webhook; zones and automations are HA's job. */
fun haUser(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "phone" }

fun haBody(user: String, p: Fix): String = JSONObject()
    .put("_type", "location").put("topic", "owntracks/$user/phonetrackgo").put("tid", user.take(2))
    .put("lat", p.lat).put("lon", p.lon).put("acc", p.acc.toInt()).put("tst", p.ts)
    .apply { p.bat?.let { put("batt", it) } }
    .toString()

fun postHa(url: String, user: String, p: Fix): String? =
    post(url, haBody(user, p), mapOf("X-Limit-U" to user, "X-Limit-D" to "phonetrackgo"))
