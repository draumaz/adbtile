package xyz.draumaz.adbtile

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.wear.tiles.TileService
import java.net.Inet4Address

/** Reads and writes the system's ADB settings, the same ones Developer options uses. */
object Adb {
    /** Settings.Global.ADB_WIFI_ENABLED, which is hidden from the SDK. */
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    /** The one-time command that lets this app change the setting. */
    fun grantCommand(ctx: Context) =
        "adb shell pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS"

    fun canWrite(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun isWirelessOn(ctx: Context): Boolean =
        Settings.Global.getInt(ctx.contentResolver, ADB_WIFI_ENABLED, 0) == 1

    val wirelessUri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)!!

    /**
     * Turns wireless debugging on or off. Turning it on also turns on ADB itself, which wireless
     * debugging needs. The system turns it straight back off if Wi-Fi isn't connected, or asks
     * first if the network hasn't been trusted before.
     */
    fun setWireless(ctx: Context, on: Boolean): Boolean = runCatching {
        val cr = ctx.contentResolver
        if (on) Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putInt(cr, ADB_WIFI_ENABLED, if (on) 1 else 0)
    }.getOrDefault(false)

    /**
     * The port adbd listens on. Wear builds don't publish it as a property, so
     * [PortFinder] looks for adbd's own mDNS advertisement and stores it here.
     */
    @Volatile
    var tlsPort: Int? = null

    /**
     * The port from the last session. mDNS caches advertisements for a while, so right after
     * debugging comes back on, the old session's entry can resolve before adbd advertises the
     * new one. adbd picks a fresh port every time, so seeing the old one early means it's stale.
     */
    @Volatile
    var previousPort: Int? = null

    @Volatile private var cachedAddress: String? = null
    @Volatile private var cachedAt = 0L

    /**
     * The watch's IPv4 address on Wi-Fi, if it's connected. Looking it up takes several calls to
     * the system, and the tile asks while answering a tap, so the answer is kept for a few
     * seconds. The service clears it whenever the Wi-Fi link changes.
     */
    fun wifiAddress(ctx: Context): String? {
        val now = SystemClock.uptimeMillis()
        if (now - cachedAt < ADDRESS_TTL_MS) return cachedAddress
        cachedAddress = lookUpWifiAddress(ctx)
        cachedAt = now
        return cachedAddress
    }

    fun forgetWifiAddress() {
        cachedAt = 0L
    }

    /** Every address (IPv4 and IPv6, without scope) the watch has on Wi-Fi. */
    @Suppress("DEPRECATION") // allNetworks: the only way to find Wi-Fi when it isn't the default
    fun wifiAddresses(ctx: Context): Set<String> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks
            .filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            .flatMap { n -> cm.getLinkProperties(n)?.linkAddresses.orEmpty() }
            .mapNotNull { it.address.hostAddress?.substringBefore('%') }
            .toSet()
    }

    @Suppress("DEPRECATION") // allNetworks: the only way to find Wi-Fi when it isn't the default
    private fun lookUpWifiAddress(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks
            .filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            .firstNotNullOfOrNull { n ->
                cm.getLinkProperties(n)?.linkAddresses
                    ?.map { it.address }
                    ?.firstOrNull { it is Inet4Address }
                    ?.hostAddress
            }
    }

    /** "192.168.0.138:35711", or just the address when the port can't be read. */
    fun endpoint(ctx: Context): String? {
        val ip = wifiAddress(ctx) ?: return null
        return tlsPort?.let { "$ip:$it" } ?: ip
    }

    private val main = Handler(Looper.getMainLooper())
    private var lastUpdateAt = 0L
    private var pendingUpdate: Runnable? = null

    /**
     * Asks the tile to redraw, unless it already shows the current state.
     *
     * Requests are merged and spaced at least [MIN_UPDATE_GAP_MS] apart: the Tiles library's
     * updater crashes the app ("Service not registered") if a second request arrives while the
     * first is still binding, and a crash would take the Wi-Fi request, and so adb, down with it.
     */
    fun refreshTile(ctx: Context) {
        val app = ctx.applicationContext
        pendingUpdate?.let { main.removeCallbacks(it) }
        var retries = 2
        val run = object : Runnable {
            override fun run() {
                pendingUpdate = null
                if (!AdbTileService.needsRedraw(app)) return
                lastUpdateAt = SystemClock.elapsedRealtime()
                runCatching { TileService.getUpdater(app).requestUpdate(AdbTileService::class.java) }
                // A host can coalesce a request with the previous frame. Retry only
                // until onTileRequest acknowledges the latest session signature.
                if (DebugSessionService.phase == DebugSessionService.Phase.ON && retries > 0) {
                    pendingUpdate = this
                    main.postDelayed(this, if (retries-- == 2) 2_000L else 5_000L)
                }
            }
        }
        pendingUpdate = run
        val now = SystemClock.elapsedRealtime()
        val wait = maxOf(UPDATE_DEBOUNCE_MS, lastUpdateAt + MIN_UPDATE_GAP_MS - now, AdbTileService.arrivalDelay(now))
        main.postDelayed(run, wait)
    }

    private const val ADDRESS_TTL_MS = 5_000L
    private const val MIN_UPDATE_GAP_MS = 1_500L
    private const val UPDATE_DEBOUNCE_MS = 150L
}

