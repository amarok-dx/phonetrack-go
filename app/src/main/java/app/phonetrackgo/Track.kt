package app.phonetrackgo

import kotlin.math.*

/** Android-free logic: jump filter, distance, track simplification. */
data class Fix(
    val ts: Long, val lat: Double, val lon: Double, val acc: Float,
    val alt: Double? = null, val speed: Float? = null, val bearing: Float? = null, val bat: Int? = null,
)

enum class Verdict { MOVE, HEARTBEAT, NOISE, BAD }

fun distanceM(a: Fix, b: Fix): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(min(1.0, sqrt(h)))
}

class TrackFilter(var maxAcc: Float = 50f, var minDist: Double = 15.0, private val maxSpeed: Double = 70.0, private val maxAccel: Double = 4.0) {
    var last: Fix? = null
        private set
    private var lastSpeed = 0.0
    /** Last speed between accepted points, m/s. */
    val speed get() = lastSpeed
    private var rejected = 0

    fun offer(f: Fix): Verdict {
        if (f.acc > maxAcc) return Verdict.BAD
        val p = last ?: return accept(f, 0.0, Verdict.MOVE)
        val dt = (f.ts - p.ts).toDouble()
        if (dt <= 0) return Verdict.BAD
        val d = distanceM(p, f)
        if (d < max(minDist, f.acc.toDouble())) {
            rejected = 0
            return if (dt >= HEARTBEAT_S) accept(f, 0.0, Verdict.HEARTBEAT) else Verdict.NOISE
        }
        val v = d / dt
        // jump: unrealistic speed, or acceleration no vehicle can do (nobody drives 100 km/h across a field)
        val jump = v > maxSpeed || (v > 15 && (v - lastSpeed) / dt > maxAccel)
        // after 3 rejections in a row assume the previous point was the bad one
        if (jump && ++rejected < 3) return Verdict.BAD
        return accept(f, if (jump) 0.0 else v, Verdict.MOVE)
    }

    private fun accept(f: Fix, v: Double, verdict: Verdict): Verdict {
        last = f; lastSpeed = v; rejected = 0
        return verdict
    }

    companion object { const val HEARTBEAT_S = 600.0 }
}

/** Splits a track into segments at gaps longer than gapS. */
fun segments(points: List<Fix>, gapS: Long = 900): List<List<Fix>> {
    val out = mutableListOf<MutableList<Fix>>()
    for (p in points) {
        if (out.isEmpty() || p.ts - out.last().last().ts > gapS) out.add(mutableListOf())
        out.last().add(p)
    }
    return out
}

fun lengthM(points: List<Fix>): Double =
    segments(points).sumOf { s -> s.zipWithNext().sumOf { (a, b) -> distanceM(a, b).let { if (it < 15) 0.0 else it } } }

/** Douglas-Peucker, for drawing only. */
fun simplify(p: List<Fix>, tolM: Double = 5.0): List<Fix> {
    if (p.size < 3) return p
    val keep = BooleanArray(p.size).also { it[0] = true; it[p.size - 1] = true }
    val stack = ArrayDeque<Pair<Int, Int>>().apply { add(0 to p.size - 1) }
    val kx = 111320.0 * cos(Math.toRadians(p[0].lat))
    val ky = 110540.0
    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeLast()
        val bx = (p[b].lon - p[a].lon) * kx
        val by = (p[b].lat - p[a].lat) * ky
        var best = 0.0
        var idx = -1
        for (i in a + 1 until b) {
            val x = (p[i].lon - p[a].lon) * kx
            val y = (p[i].lat - p[a].lat) * ky
            val t = if (bx == 0.0 && by == 0.0) 0.0 else ((x * bx + y * by) / (bx * bx + by * by)).coerceIn(0.0, 1.0)
            val d = hypot(x - t * bx, y - t * by)
            if (d > best) { best = d; idx = i }
        }
        if (best > tolM) { keep[idx] = true; stack.add(a to idx); stack.add(idx to b) }
    }
    return p.filterIndexed { i, _ -> keep[i] }
}
