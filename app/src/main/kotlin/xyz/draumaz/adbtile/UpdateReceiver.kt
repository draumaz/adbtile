package xyz.draumaz.adbtile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Updating the app stops its service, and with it the Wi-Fi request that keeps wireless
 * debugging alive; a few minutes later the watch drops off adb. If debugging was on, pick the
 * session straight back up. (Android allows starting a foreground service from this broadcast.)
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Adb.canWrite(context) && Adb.isWirelessOn(context)) {
            runCatching { DebugSessionService.start(context) }
        }
    }
}
