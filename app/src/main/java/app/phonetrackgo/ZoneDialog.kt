package app.phonetrackgo

import android.app.Activity
import android.widget.*
import com.google.android.material.button.MaterialButton
import com.nextcloud.android.sso.helper.SingleAccountHelper
import androidx.appcompat.app.AlertDialog

val RADII = listOf(50, 100, 200, 500)

/** New zone (index = -1) or editing an existing one. */
fun zoneDialog(a: Activity, store: Store, zone: Zone, index: Int, done: () -> Unit) {
    val pad = (20 * a.resources.displayMetrics.density).toInt()
    val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0) }
    val name = EditText(a).apply { setText(zone.name); setSingleLine() }
    val radius = Spinner(a).apply {
        adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, RADII.map { a.getString(R.string.radius_m, it) })
        setSelection(RADII.indexOf(zone.radius).coerceAtLeast(0))
    }
    fun check(t: String, on: Boolean) = CheckBox(a).apply { text = t; isChecked = on }
    val noRecord = check(a.getString(R.string.check_no_record), zone.noRecord)
    val wifi = check(a.getString(R.string.check_wifi), zone.pauseWifi)
    val still = check(a.getString(R.string.check_still), zone.pauseStill)
    listOf(name, radius, noRecord, wifi, still).forEach { box.addView(it) }
    fun zoneFromForm() = zone.copy(name = name.text.toString().trim().ifEmpty { a.getString(R.string.zone) }, radius = RADII[radius.selectedItemPosition],
        noRecord = noRecord.isChecked, pauseWifi = wifi.isChecked, pauseStill = still.isChecked)
    fun save(): Zone {
        val z = zoneFromForm()
        store.zones = store.zones.toMutableList().also { if (index in it.indices) it[index] = z else it.add(z) }
        if (index >= 0 && z.name != zone.name) follow(a, store, zone.name, z)
        done()
        return z
    }
    var dialog: AlertDialog? = null
    box.addView(MaterialButton(a).apply {
        text = a.getString(R.string.notifications_button, ALERT_RADIUS); isAllCaps = false
        setOnClickListener { val z = save(); dialog?.dismiss(); zoneAlerts(a, store, z) }
    })
    val d = AlertDialog.Builder(a).setTitle(R.string.pause_zone).setView(box)
        .setPositiveButton(R.string.save) { _, _ -> save() }
        .setNegativeButton(R.string.cancel, null)
    if (index >= 0) d.setNeutralButton(R.string.delete) { _, _ -> store.zones = store.zones.filterIndexed { i, _ -> i != index }; follow(a, store, zone.name, null); done() }
    dialog = d.show()
}

private fun say(a: Activity, t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()

fun showError(a: Activity, e: Throwable) {
    AlertDialog.Builder(a).setTitle(R.string.failed)
        .setMessage(generateSequence(e) { it.cause }.take(3).joinToString("\n\n") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(300)}" })
        .setPositiveButton(R.string.close, null).show()
}

private fun <T> online(a: Activity, work: () -> T, done: (T) -> Unit) {
    Thread {
        val r = runCatching(work)
        a.runOnUiThread {
            if (a.isDestroyed) return@runOnUiThread
            r.onSuccess(done).onFailure { showError(a, it) }
        }
    }.start()
}

private fun follow(a: Activity, store: Store, old: String, new: Zone?) {
    if (store.account == null || store.endpoint.isEmpty()) return
    val token = Target.parse(store.link)?.token ?: return
    val app = a.applicationContext
    val me = store.me
    val endpoint = store.endpoint
    online(a, { moveAlerts(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token, me, endpoint, old, new) }) {}
}

/** Whose arrivals and departures at this zone notify us (state from the server). */
fun zoneAlerts(a: Activity, store: Store, zone: Zone) {
    if (store.account == null) { say(a, a.getString(R.string.login_first)); return }
    if (store.endpoint.isEmpty()) { enablePush(a) { if (store.endpoint.isNotEmpty()) zoneAlerts(a, store, zone) }; return }
    val token = Target.parse(store.link)?.token ?: return
    val app = a.applicationContext
    val me = store.me
    val endpoint = store.endpoint
    online(a, { ownDevices(app, SingleAccountHelper.getCurrentSingleSignOnAccount(app), token) }) { all ->
        if (all == null) { say(a, a.getString(R.string.owner_only)); return@online }
        val others = all.filterKeys { it != me }
        if (others.isEmpty()) { say(a, a.getString(R.string.no_other_devices)); return@online }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0) }
        val checks = others.map { (device, d) ->
            val old = d.fences.firstOrNull { it.name == fenceName(me, zone.name) }
            box.addView(TextView(a).apply { text = store.label(device); textSize = 16f; paint.isFakeBoldText = true; setPadding(0, pad / 2, 0, 0) })
            val enter = CheckBox(a).apply { text = a.getString(R.string.on_enter); isChecked = old?.urlEnter?.startsWith(endpoint) == true }
            val leave = CheckBox(a).apply { text = a.getString(R.string.on_leave); isChecked = old?.urlLeave?.startsWith(endpoint) == true }
            box.addView(enter); box.addView(leave)
            Triple(device, enter, leave)
        }
        AlertDialog.Builder(a).setTitle(a.getString(R.string.alerts_title, zone.name, ALERT_RADIUS))
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton(R.string.save) { _, _ ->
                val wanted = checks.map { (device, e, l) -> Triple(device, e.isChecked, l.isChecked) }
                online(a, {
                    val account = SingleAccountHelper.getCurrentSingleSignOnAccount(app)
                    wanted.forEach { (device, e, l) -> saveAlerts(app, account, token, device, me, endpoint, listOf(Triple(zone, e, l))) }
                }) { say(a, a.getString(R.string.saved)) }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }
}
