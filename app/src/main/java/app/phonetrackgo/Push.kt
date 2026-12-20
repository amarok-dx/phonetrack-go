package app.phonetrackgo

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.unifiedpush.android.connector.MessagingReceiver
import org.unifiedpush.android.connector.UnifiedPush

class PushReceiver : MessagingReceiver() {
    override fun onNewEndpoint(context: Context, endpoint: String, instance: String) {
        Store(context).endpoint = endpoint
    }

    override fun onMessage(context: Context, message: ByteArray, instance: String) {
        val (title, text) = parsePush(String(message, Charsets.UTF_8)) ?: return
        notifyEvent(context, title, context.getString(text))
    }

    override fun onRegistrationFailed(context: Context, instance: String) =
        notifyEvent(context, "PhoneTrack Go", context.getString(R.string.push_failed))

    override fun onUnregistered(context: Context, instance: String) {
        Store(context).endpoint = ""
    }
}

fun notifyEvent(c: Context, title: String, text: String) {
    val nm = c.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("events", c.getString(R.string.zones), NotificationManager.IMPORTANCE_HIGH))
    val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    nm.notify((title + text).hashCode(), Notification.Builder(c, "events").setSmallIcon(R.drawable.ic_notify)
        .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build())
}

/** Pick a distributor (NextPush, ntfy…) and register. */
fun enablePush(a: Activity, done: () -> Unit) {
    if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
    val list = UnifiedPush.getDistributors(a)
    fun use(d: String) { UnifiedPush.saveDistributor(a, d); UnifiedPush.registerApp(a); a.window.decorView.postDelayed({ done() }, 2000) }
    when (list.size) {
        0 -> Toast.makeText(a, a.getString(R.string.need_distributor), Toast.LENGTH_LONG).show()
        1 -> use(list[0])
        else -> AlertDialog.Builder(a).setTitle(R.string.which_app)
            .setItems(list.map { p -> runCatching { a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) }.toTypedArray()) { _, i -> use(list[i]) }
            .show()
    }
}
