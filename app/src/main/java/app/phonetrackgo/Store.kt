package app.phonetrackgo

import android.content.Context
import android.graphics.Color
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate

val ACCENT = Color.parseColor("#0082C9")
val PALETTE = listOf("#0082C9", "#E9322D", "#46BA61", "#ECA700", "#8E44AD", "#E91E63", "#795548", "#424242")

val MAP_STYLES = listOf("liberty" to R.string.style_colour, "bright" to R.string.style_bright, "positron" to R.string.style_muted, "dark" to R.string.style_dark)
val THEMES = listOf(R.string.theme_system, R.string.theme_light, R.string.theme_dark)

/** App settings; device names and colours are local only. */
class Store(c: Context) {
    val p = c.getSharedPreferences("s", Context.MODE_PRIVATE)
    private fun str(k: String) = p.getString(k, "") ?: ""
    private fun put(k: String, v: String) = p.edit().putString(k, v).apply()

    val account get() = p.getString("account", null)
    val link get() = str("link")
    val me get() = str("device").ifBlank { Build.MODEL }
    var mapStyle get() = str("mapStyle").ifEmpty { "liberty" }; set(v) = put("mapStyle", v)
    /** Index in [PRESETS], or [CUSTOM]. Old 0.12 setting (saver/balanced/precise) is carried over. */
    var profile get() = p.getInt("prof", intArrayOf(0, 1, 5)[p.getInt("profile", 1).coerceIn(0, 2)]); set(v) = p.edit().putInt("prof", v).apply()
    var custom: Profile
        get() = runCatching { str("custom").split(",").let { a ->
            Profile(a[0].toLong(), a[1].toLong(), a[2].toLong(), a[3].toInt(), a[4].toInt(), a[5].toInt(), a[6] == "1", a[7] == "1") } }
            .getOrDefault(PRESETS[1].second)
        set(v) = put("custom", listOf(v.walkMs, v.driveMs, v.stillMs, v.timeoutS, v.minDistM, v.maxAcc, if (v.netStill) 1 else 0, if (v.keepGps) 1 else 0).joinToString(","))
    val prof: Profile get() = if (profile == CUSTOM) custom else PRESETS[profile.coerceIn(0, PRESETS.size - 1)].second
    /** Changing one value turns the current profile into "Custom". */
    fun tweak(f: (Profile) -> Profile) { custom = f(prof); profile = CUSTOM }
    var theme get() = p.getInt("theme", 0); set(v) = p.edit().putInt("theme", v).apply()
    var lineWidth get() = p.getInt("lineWidth", 5); set(v) = p.edit().putInt("lineWidth", v).apply()

    fun label(device: String) = str("label.$device").ifBlank { device }
    fun setLabel(device: String, v: String) = put("label.$device", v.trim())
    fun color(device: String, server: String?): Int =
        runCatching { Color.parseColor(str("color.$device").ifEmpty { server ?: PALETTE[0] }) }.getOrDefault(ACCENT)
    fun setColor(device: String, v: String) = put("color.$device", v)

    var follow get() = p.getInt("follow", FOLLOW_AUTO); set(v) = p.edit().putInt("follow", v).apply()
    var autostart get() = p.getBoolean("autostart", true); set(v) = p.edit().putBoolean("autostart", v).apply()
    var recording get() = p.getBoolean("recording", false); set(v) = p.edit().putBoolean("recording", v).apply()
    var zones get() = runCatching { zonesFromJson(str("zones")) }.getOrDefault(emptyList()); set(v) = put("zones", zonesToJson(v))

    var endpoint get() = str("endpoint"); set(v) = put("endpoint", v)

    fun applyTheme() = AppCompatDelegate.setDefaultNightMode(
        intArrayOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)[theme.coerceIn(0, 2)])
}
