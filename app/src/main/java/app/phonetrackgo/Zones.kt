package app.phonetrackgo

import org.json.JSONArray
import org.json.JSONObject

/** Pause zone: inside it recording and GPS can be switched off. */
data class Zone(
    val name: String, val lat: Double, val lon: Double, val radius: Int = 100,
    val noRecord: Boolean = true, val pauseWifi: Boolean = true, val pauseStill: Boolean = true,
)

fun zoneAt(zones: List<Zone>, lat: Double, lon: Double): Zone? =
    zones.firstOrNull { distanceM(Fix(0, it.lat, it.lon, 0f), Fix(0, lat, lon, 0f)) <= it.radius }

const val NEAR_M = 2000

fun nearZone(zones: List<Zone>, lat: Double, lon: Double): Boolean =
    zoneAt(zones.map { it.copy(radius = NEAR_M) }, lat, lon) != null

fun zonesToJson(zones: List<Zone>): String = JSONArray().apply {
    zones.forEach { z -> put(JSONObject().put("name", z.name).put("lat", z.lat).put("lon", z.lon).put("radius", z.radius)
        .put("noRecord", z.noRecord).put("pauseWifi", z.pauseWifi).put("pauseStill", z.pauseStill)) }
}.toString()

fun zonesFromJson(json: String): List<Zone> {
    val a = JSONArray(json.ifEmpty { "[]" })
    return (0 until a.length()).map { a.getJSONObject(it) }.map {
        Zone(it.getString("name"), it.getDouble("lat"), it.getDouble("lon"), it.getInt("radius"),
            it.getBoolean("noRecord"), it.getBoolean("pauseWifi"), it.getBoolean("pauseStill"))
    }
}
