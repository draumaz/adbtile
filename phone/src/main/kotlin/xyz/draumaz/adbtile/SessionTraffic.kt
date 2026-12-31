package xyz.draumaz.adbtile

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Process

/** Phone sessions retain the existing Wi-Fi upload estimate without usage access. */
internal class SessionTraffic(ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private var lastIface: String? = null
    private var lastTx = 0L
    private var lastOwn = 0L

    @Suppress("DEPRECATION")
    fun sample(): Boolean {
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return false
        val iface = cm.getLinkProperties(wifi)?.interfaceName ?: return false
        val tx = TrafficStats.getTxBytes(iface)
        if (tx < 0L) return false
        val own = TrafficStats.getUidTxBytes(Process.myUid()).coerceAtLeast(0L)
        val active = iface == lastIface && tx - lastTx - (own - lastOwn).coerceAtLeast(0L) > 1_024L
        lastIface = iface
        lastTx = tx
        lastOwn = own
        return active
    }
}
