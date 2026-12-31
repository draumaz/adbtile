package xyz.draumaz.adbtile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Updating the app stops its service, and with it the Wi-Fi request that keeps wireless
 * debugging alive; a few minutes later the watch drops off adb. If debugging was on, pick the
 * session straight back up. Some devices restrict background starts after an update.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Adb.shouldResumeAfterUpdate(context) && Adb.canWrite(context) && Adb.isWirelessOn(context)) {
            runCatching { DebugSessionService.resume(context) }
                .onFailure { Log.w("AdbTile", "Could not resume debugging after update", it) }
        }
    }
}
