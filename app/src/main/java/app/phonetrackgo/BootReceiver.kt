package app.phonetrackgo

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** Resumes recording after a reboot (or app update) if it was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val s = Store(c)
        if (!s.autostart || !s.recording || !canRunInBackground(c)) return
        runCatching { c.startForegroundService(Intent(c, LogService::class.java)) }
    }
}

/** A location service started without the app open needs the “all the time” permission. */
fun canRunInBackground(c: Context) = Build.VERSION.SDK_INT < 29 ||
    c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
