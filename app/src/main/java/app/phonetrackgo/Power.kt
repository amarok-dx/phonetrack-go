package app.phonetrackgo

/**
 * Recording profile. Ideas taken from the presets of the original PhoneTrack Android app
 * (walk / bike / drive / max precision / battery saving), no code copied.
 *
 * walkMs: GPS interval while moving slowly (on foot, around the yard)
 * driveMs: GPS interval above [DRIVE_MPS]
 * stillMs: check interval while standing still
 * timeoutS: give up looking for satellites after this long (indoors); 0 = never
 * minDistM: smaller moves are treated as GPS noise
 * maxAcc: fixes less accurate than this are dropped
 * netStill: while still, check the position with Wi-Fi/cell location instead of GPS
 * keepGps: keep GPS on between fixes (most accurate, most battery)
 */
data class Profile(
    val walkMs: Long, val driveMs: Long, val stillMs: Long, val timeoutS: Int,
    val minDistM: Int, val maxAcc: Int, val netStill: Boolean, val keepGps: Boolean = false,
)

/** Built-in profiles; the last entry of the menu is "Custom". */
val PRESETS = listOf(
    R.string.profile_saver to Profile(120_000, 30_000, 900_000, 30, 20, 100, true),
    R.string.profile_balanced to Profile(60_000, 10_000, 600_000, 30, 10, 50, true),
    R.string.profile_walk to Profile(15_000, 10_000, 300_000, 45, 5, 25, true),
    R.string.profile_bike to Profile(10_000, 5_000, 300_000, 45, 5, 30, true),
    R.string.profile_drive to Profile(60_000, 10_000, 600_000, 30, 50, 50, true),
    R.string.profile_precise to Profile(2_000, 2_000, 120_000, 0, 1, 20, false, keepGps = true),
)
const val CUSTOM = 6

/** Above this speed (m/s, about 20 km/h) the driving interval is used. */
const val DRIVE_MPS = 5.5f

/** Below this interval the GPS is simply left on: switching it on and off would cost more. */
const val CONTINUOUS_MS = 20_000L

/** Result: GPS interval in ms; null = GPS off. */
fun gpsInterval(still: Boolean, charging: Boolean, bat: Int, wifi: Boolean, motionSensor: Boolean,
                fast: Boolean = false, pr: Profile = PRESETS[1].second, zone: Zone? = null): Long? {
    val moving = if (fast) pr.driveMs else pr.walkMs
    return when {
        zone != null && zone.pauseWifi && wifi -> null
        zone != null && zone.pauseStill && still && motionSensor -> null
        // still and on Wi-Fi: no GPS needed; motion sensor or Wi-Fi loss wakes it
        still && wifi && motionSensor && !charging -> null
        still -> if (charging) minOf(60_000L, pr.stillMs) else pr.stillMs
        charging -> minOf(moving, 5_000L)
        bat in 0..5 -> 300_000L
        bat in 6..15 -> maxOf(moving, 30_000L)
        else -> moving
    }
}

/** How the position is taken: GPS left on, GPS switched on for each fix, or Wi-Fi/cell location. */
enum class Mode { CONTINUOUS, POLL_GPS, POLL_NET }

fun fixMode(intervalMs: Long, still: Boolean, charging: Boolean, pr: Profile, netAvailable: Boolean): Mode = when {
    still && pr.netStill && !charging && netAvailable -> Mode.POLL_NET
    pr.keepGps || intervalMs < CONTINUOUS_MS -> Mode.CONTINUOUS
    else -> Mode.POLL_GPS
}

/** A Wi-Fi/cell fix this far from the last GPS point means the phone has left. */
fun netMoved(last: Fix?, net: Fix): Boolean =
    last != null && distanceM(last, net) > maxOf(150.0, net.acc.toDouble() * 1.5)

/** Upload interval while moving: less often = the radio sleeps longer. */
fun uploadInterval(charging: Boolean, bat: Int, nearZone: Boolean = false): Long = when {
    // near a zone: upload often so that 500 m notifications arrive in time
    nearZone && bat !in 0..5 -> 30_000L
    charging -> 60_000L
    bat in 0..15 -> 900_000L
    else -> 300_000L
}

/**
 * Adaptive zone, like the "+follow" region of OwnTracks: a circle around the last position.
 * While the phone stays inside, the GPS sleeps; leaving it is noticed by the system from Wi-Fi/cell
 * and wakes the GPS at once. Moving, the circle grows with speed.
 * setting: 0 = off, -1 = automatic, otherwise a fixed radius in metres.
 */
const val FOLLOW_OFF = 0
const val FOLLOW_AUTO = -1

fun followRadius(setting: Int, still: Boolean, speedMps: Float, intervalMs: Long?): Int? = when {
    setting == FOLLOW_OFF -> null
    setting > 0 -> setting
    still || intervalMs == null -> 150
    else -> (speedMps * intervalMs / 1000f).toInt().coerceIn(100, 1000)
}
