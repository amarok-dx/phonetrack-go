package app.phonetrackgo

/** Battery rules. Result: GPS interval in ms; null = GPS off. */
fun gpsInterval(still: Boolean, charging: Boolean, bat: Int, wifi: Boolean, motionSensor: Boolean,
                moveMs: Long = 5_000L, stillMs: Long = 300_000L, zone: Zone? = null): Long? = when {
    zone != null && zone.pauseWifi && wifi -> null
    zone != null && zone.pauseStill && still && motionSensor -> null
    // still and on Wi-Fi: no GPS needed; motion sensor or Wi-Fi loss wakes it
    still && wifi && motionSensor && !charging -> null
    still -> if (charging) 60_000L else stillMs
    charging -> minOf(moveMs, 5_000L)
    bat in 0..5 -> 300_000L
    bat in 6..15 -> 30_000L
    else -> moveMs
}

/** Upload interval while moving: less often = the radio sleeps longer. */
fun uploadInterval(charging: Boolean, bat: Int, nearZone: Boolean = false): Long = when {
    // near a zone: upload often so that 500 m notifications arrive in time
    nearZone && bat !in 0..5 -> 30_000L
    charging -> 60_000L
    bat in 0..15 -> 900_000L
    else -> 300_000L
}
