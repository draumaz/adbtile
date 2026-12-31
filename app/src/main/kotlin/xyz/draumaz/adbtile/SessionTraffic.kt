package xyz.draumaz.adbtile

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Process

// Production adbd drops to AID_SHELL. TrafficStats hides other UIDs, so use Android's
// Wi-Fi history with optional usage access. Never substitute device-wide counters.
private const val SHELL_UID = 2000

internal fun hasUsageAccess(ctx: Context): Boolean =
    ctx.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName,
    ) == AppOpsManager.MODE_ALLOWED

internal class SessionTraffic(private val ctx: Context) {
    private var previous: ShellTraffic? = null

    @Suppress("DEPRECATION") // The public UID query takes a network type.
    fun sample(): Boolean {
        if (!hasUsageAccess(ctx)) {
            previous = null
            return false
        }
        val stats = ctx.getSystemService(NetworkStatsManager::class.java)
        var bytes = 0L
        var packets = 0L
        // Include the open bucket. A range ending at 'now' omits partial buckets.
        stats.queryDetailsForUid(ConnectivityManager.TYPE_WIFI, null, 0L, Long.MAX_VALUE, SHELL_UID).use {
            val bucket = NetworkStats.Bucket()
            while (it.getNextBucket(bucket)) {
                bytes += bucket.rxBytes
                packets += bucket.rxPackets
            }
        }
        val current = ShellTraffic(bytes, packets)
        val active = current.activeSince(previous)
        previous = current
        return active
    }
}
