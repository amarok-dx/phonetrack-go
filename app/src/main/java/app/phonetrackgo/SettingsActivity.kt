package app.phonetrackgo

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.nextcloud.android.sso.AccountImporter
import com.nextcloud.android.sso.helper.SingleAccountHelper
import com.nextcloud.android.sso.model.SingleSignOnAccount

class SettingsActivity : AppCompatActivity() {
    private lateinit var store: Store
    private lateinit var box: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(24)) }
        setContentView(ScrollView(this).apply { addView(box); fitsSystemWindows = true })
        build()
    }

    private fun header(t: String) = box.addView(TextView(this).apply {
        text = t; textSize = 14f; setTextColor(ACCENT); paint.isFakeBoldText = true; setPadding(0, dp(20), 0, dp(4))
    })

    private fun row(title: String, value: String, click: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { click() }
        }
        r.addView(TextView(this).apply { text = title; textSize = 16f })
        r.addView(TextView(this).apply { text = value; textSize = 13f; alpha = 0.7f })
        box.addView(r, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun choose(title: String, items: List<String>, current: Int, done: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), current) { d, i -> d.dismiss(); done(i); build() }.show()
    }

    private fun build() {
        box.removeAllViews()
        box.addView(TextView(this).apply { text = getString(R.string.settings); textSize = 24f; paint.isFakeBoldText = true })

        header(getString(R.string.account))
        row(getString(R.string.account_session), store.account ?: getString(R.string.not_logged_in)) { pickAccount() }
        row(getString(R.string.device_name), store.me) { edit(getString(R.string.device_name_title), store.me) { store.p.edit().putString("device", it).apply() } }

        header(getString(R.string.appearance))
        val themes = THEMES.map { getString(it) }
        row(getString(R.string.theme), themes[store.theme]) { choose(getString(R.string.theme), themes, store.theme) { store.theme = it; store.applyTheme() } }
        val styles = MAP_STYLES.map { getString(it.second) }
        val style = MAP_STYLES.indexOfFirst { it.first == store.mapStyle }.coerceAtLeast(0)
        row(getString(R.string.map), styles[style]) { choose(getString(R.string.map), styles, style) { store.mapStyle = MAP_STYLES[it].first } }
        val widths = listOf(3, 5, 8)
        val names = listOf(R.string.thin, R.string.medium, R.string.thick).map { getString(it) }
        val w = widths.indexOf(store.lineWidth).coerceAtLeast(0)
        row(getString(R.string.track_line), names[w]) { choose(getString(R.string.track_line), names, w) { store.lineWidth = widths[it] } }
        box.addView(TextView(this).apply { text = getString(R.string.device_look_hint); textSize = 13f; alpha = 0.7f })

        header(getString(R.string.battery))
        val profiles = PRESETS.map { getString(it.first) } + getString(R.string.profile_custom)
        val cur = store.profile.coerceIn(0, CUSTOM)
        row(getString(R.string.profile), profiles[cur]) { choose(getString(R.string.profile), profiles, cur) {
            if (it == CUSTOM && store.profile != CUSTOM) store.tweak { p -> p } else store.profile = it } }
        box.addView(TextView(this).apply { text = getString(R.string.profile_hint); textSize = 13f; alpha = 0.7f })
        val pr = store.prof
        fun t(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"
        fun pick(title: Int, values: List<Long>, now: Long, label: (Long) -> String, set: (Profile, Long) -> Profile) {
            val vals = (values + now).distinct().sorted()
            row(getString(title), label(now)) {
                choose(getString(title), vals.map(label), vals.indexOf(now)) { i -> store.tweak { p -> set(p, vals[i]) } }
            }
        }
        val every = { ms: Long -> getString(R.string.every, t(ms)) }
        pick(R.string.set_walk, listOf(5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000), pr.walkMs, every) { p, v -> p.copy(walkMs = v) }
        pick(R.string.set_drive, listOf(2_000, 5_000, 10_000, 15_000, 30_000, 60_000), pr.driveMs, every) { p, v -> p.copy(driveMs = v) }
        pick(R.string.set_still, listOf(120_000, 300_000, 600_000, 900_000, 1_800_000), pr.stillMs, every) { p, v -> p.copy(stillMs = v) }
        pick(R.string.set_timeout, listOf(0, 15, 30, 45, 60, 120), pr.timeoutS.toLong(), { if (it == 0L) getString(R.string.no_limit) else "$it s" }) { p, v -> p.copy(timeoutS = v.toInt()) }
        pick(R.string.set_min_dist, listOf(1, 5, 10, 20, 50, 100), pr.minDistM.toLong(), { "$it m" }) { p, v -> p.copy(minDistM = v.toInt()) }
        pick(R.string.set_max_acc, listOf(10, 20, 30, 50, 100, 200), pr.maxAcc.toLong(), { "$it m" }) { p, v -> p.copy(maxAcc = v.toInt()) }
        row(getString(R.string.set_net_still), getString(if (pr.netStill) R.string.on else R.string.off)) { store.tweak { p -> p.copy(netStill = !p.netStill) }; build() }
        row(getString(R.string.set_keep_gps), if (pr.keepGps) getString(R.string.set_keep_gps_on) else getString(R.string.off)) { store.tweak { p -> p.copy(keepGps = !p.keepGps) }; build() }

        val fv = listOf(FOLLOW_OFF, FOLLOW_AUTO, 100, 200, 500, 1000)
        val fl = fv.map { when (it) { FOLLOW_OFF -> getString(R.string.off); FOLLOW_AUTO -> getString(R.string.follow_auto); else -> "$it m" } }
        val fi = fv.indexOf(store.follow).coerceAtLeast(0)
        row(getString(R.string.follow), fl[fi]) { choose(getString(R.string.follow), fl, fi) { store.follow = fv[it] } }
        box.addView(TextView(this).apply { text = getString(R.string.follow_hint); textSize = 13f; alpha = 0.7f })

        row(getString(R.string.start_on_boot), when {
            !store.autostart -> getString(R.string.off)
            canRunInBackground(this) -> getString(R.string.on)
            else -> getString(R.string.needs_always)
        }) {
            if (store.autostart && !canRunInBackground(this)) requestBackground()
            else { store.autostart = !store.autostart; if (store.autostart && !canRunInBackground(this)) requestBackground(); build() }
        }

        header(getString(R.string.pause_zones))
        store.zones.forEachIndexed { i, z ->
            val how = listOfNotNull(getString(R.string.zone_no_record).takeIf { z.noRecord }, getString(R.string.zone_gps_wifi).takeIf { z.pauseWifi }, getString(R.string.zone_gps_still).takeIf { z.pauseStill })
            row(z.name, "${z.radius} m · ${how.joinToString(", ")}") { zoneDialog(this, store, z, i) { build() } }
        }
        row(getString(R.string.add_zone_here), getString(R.string.or_long_press)) {
            val now = System.currentTimeMillis() / 1000
            val here = Db.get(this).between(now - 86400, now + 60).lastOrNull()
            if (here == null) say(getString(R.string.no_saved_position))
            else zoneDialog(this, store, Zone(getString(R.string.zone_default_name, store.zones.size + 1), here.lat, here.lon), -1) { build() }
        }

        header(getString(R.string.push_header))
        row(getString(R.string.zone_notifications), getString(if (store.endpoint.isEmpty()) R.string.push_off else R.string.push_on)) {
            enablePush(this) { build() }
        }
        if (store.endpoint.isNotEmpty()) row(getString(R.string.push_test), getString(R.string.push_test_hint)) {
            val url = store.endpoint
            background({ post(url, "pt=test")?.let { error(it) } ?: Unit }) { say(getString(R.string.sent)) }
        }
        box.addView(TextView(this).apply {
            text = getString(R.string.push_what_hint); textSize = 13f; alpha = 0.7f
        })

        header(getString(R.string.advanced))
        row(getString(R.string.manual_link), getString(if (store.link.isEmpty()) R.string.none else R.string.is_set)) {
            edit(getString(R.string.login_link), store.link) {
                if (it.isNotEmpty() && Target.parse(it) == null) say(getString(R.string.not_a_link))
                else store.p.edit().putString("link", it).apply { if (it != store.link) remove("account") }.apply()
            }
        }
        row(getString(R.string.ha_webhook), getString(if (store.p.getString("ha", "").isNullOrEmpty()) R.string.off else R.string.is_set)) {
            edit(getString(R.string.webhook_title), store.p.getString("ha", "") ?: "") {
                if (it.isNotEmpty() && !it.startsWith("https://")) say(getString(R.string.webhook_https))
                else store.p.edit().putString("ha", it).apply()
            }
        }
        box.addView(MaterialButton(this).apply {
            text = getString(R.string.done); isAllCaps = false; cornerRadius = dp(22); setOnClickListener { finish() }
        }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun edit(title: String, value: String, save: (String) -> Unit) {
        val e = EditText(this).apply { setText(value); setSingleLine() }
        val pad = LinearLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(e, MATCH_PARENT, WRAP_CONTENT) }
        AlertDialog.Builder(this).setTitle(title).setView(pad)
            .setPositiveButton(R.string.save) { _, _ -> save(e.text.toString().trim()); build() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun requestBackground() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            say(getString(R.string.enable_recording_first))
        else requestPermissions(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
    }

    override fun onResume() { super.onResume(); build() }

    private fun say(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun pickAccount() {
        try { AccountImporter.pickNewAccount(this) }
        catch (e: Exception) { say(getString(R.string.need_nextcloud_app, e.javaClass.simpleName)) }
    }

    @Deprecated("required by the Nextcloud login library")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        try { AccountImporter.onActivityResult(requestCode, resultCode, data, this) { account -> connect(account) } }
        catch (e: Exception) { say(getString(R.string.no_account)) }
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(c, p, r)
        if (c == 2) build() else AccountImporter.onRequestPermissionsResult(c, p, r, this)
    }

    /** Server request in the background, result back on the UI thread. */
    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        Thread {
            val r = runCatching(work)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess(done).onFailure { say(getString(R.string.connect_failed, it.message ?: it.javaClass.simpleName)) }
            }
        }.start()
    }

    private fun connect(account: SingleSignOnAccount) {
        val app = applicationContext
        say(getString(R.string.loading_sessions, account.name))
        background({ sessions(app, account) }) { list ->
            val create = getString(R.string.new_session, SESSION)
            val canCreate = list.none { it.owner == null && it.name == SESSION }
            val labels = list.map { it.name + (it.owner?.let { o -> " " + getString(R.string.shared_by, o) } ?: "") } + listOfNotNull(create.takeIf { canCreate })
            AlertDialog.Builder(this).setTitle(getString(R.string.session_title))
                .setItems(labels.toTypedArray()) { _, i ->
                    if (i < list.size) askDevice(account, list[i].token, list[i].name, list[i].devices)
                    else background({ createSession(app, account) }) { askDevice(account, it, SESSION, emptyList()) }
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
    }

    /** The same device name continues its existing history. */
    private fun askDevice(account: SingleSignOnAccount, token: String, session: String, devices: List<String>) {
        val items = devices + getString(R.string.other_name, Build.MODEL)
        AlertDialog.Builder(this).setTitle(getString(R.string.which_device))
            .setItems(items.toTypedArray()) { _, i ->
                val link = logLink(account.url, token)
                if (Target.parse(link) == null) { say(getString(R.string.need_https)); return@setItems }
                SingleAccountHelper.commitCurrentAccount(applicationContext, account.name)
                store.p.edit().putString("link", link).putString("account", account.name)
                    .putString("device", devices.getOrNull(i) ?: Build.MODEL).remove("others").apply()
                val app = applicationContext
                Thread { LogService.send(app) }.start()
                say(getString(R.string.connected, session)); build()
            }.show()
    }
}
