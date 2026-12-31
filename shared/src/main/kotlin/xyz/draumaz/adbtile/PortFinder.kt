package xyz.draumaz.adbtile

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executor

/**
 * Finds the port adbd is listening on, and keeps it current while wireless debugging is on.
 *
 * Wear OS doesn't publish the port anywhere an app can read, but adbd advertises itself over mDNS
 * as `_adb-tls-connect._tcp`, the same service `adb mdns services` lists. This browses for that
 * service, resolves each one it sees, and keeps the one whose address is this device's own.
 *
 * mDNS is unreliable on a first query, and adbd only advertises a moment after debugging comes on,
 * so until the port is found the search restarts every [RETRY_MS]. Once found, discovery stops but
 * the resolved service stays watched, so a new port (adbd restarting) or the service going away
 * is picked up without searching again.
 */
class PortFinder(private val ctx: Context, private val onChange: (Int?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { main.post(it) }
    private val nsd: NsdManager? by lazy { runCatching { ctx.getSystemService(NsdManager::class.java) }.getOrNull() }

    var currentPort: Int? = null
        private set
    private var previousPort: Int? = null
    private var retryDelay = RETRY_MS
    private var running = false
    private var startedAt = 0L
    private var discovery: NsdManager.DiscoveryListener? = null
    /** Resolve watches by service name. The one for this device stays after the port is found. */
    private val watches = mutableMapOf<String, NsdManager.ServiceInfoCallback>()
    private var ours: String? = null

    private val retry = object : Runnable {
        override fun run() {
            if (!running || currentPort != null) return
            Log.i(TAG, "port not found yet, searching again")
            stopDiscovery()
            // A registered callback can retain a stale result and never deliver it
            // again. Re-resolve from scratch, including after the stale window.
            watches.keys.toList().forEach(::dropWatch)
            startDiscovery()
            retryDelay = (retryDelay * 2).coerceAtMost(60_000L)
            main.postDelayed(this, retryDelay)
        }
    }

    fun start(previousPort: Int? = null) {
        if (running) return
        running = true
        retryDelay = RETRY_MS
        this.previousPort = previousPort
        startedAt = SystemClock.uptimeMillis()
        startDiscovery()
        main.postDelayed(retry, RETRY_MS)
    }

    fun stop() {
        if (!running) return
        currentPort = null
        running = false
        main.removeCallbacks(retry)
        stopDiscovery()
        nsd?.let { nsd -> watches.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } } }
        watches.clear()
        ours = null
    }

    private fun startDiscovery() {
        val nsd = nsd ?: return
        if (discovery != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { if (discovery === this) resolve(info) }
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                Log.w(TAG, "discovery failed to start: $code")
                main.post { if (discovery === this) discovery = null }
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        discovery = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "discovery failed: $it"); discovery = null }
    }

    private fun stopDiscovery() {
        discovery?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        discovery = null
    }

    private fun resolve(info: NsdServiceInfo) {
        if (!running) return
        val nsd = nsd ?: return
        val name = info.serviceName
        if (name in watches) return
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceUpdated(resolved: NsdServiceInfo) {
                if (watches[name] !== this) return
                consider(name, resolved.hostAddresses.mapNotNull { it.hostAddress }, resolved.port)
            }
            override fun onServiceLost() {
                if (watches[name] === this) lost(name)
            }
            override fun onServiceInfoCallbackRegistrationFailed(code: Int) {
                if (watches[name] === this) watches.remove(name)
            }
            override fun onServiceInfoCallbackUnregistered() {}
        }
        watches[name] = cb
        runCatching { nsd.registerServiceInfoCallback(info, executor, cb) }
            .onFailure { watches.remove(name) }
    }

    /** Runs on the main thread. Keeps the advertisement if it's this device's own. */
    private fun consider(name: String, addresses: List<String>, port: Int) {
        if (!running || port <= 0) return
        if (port == previousPort && SystemClock.uptimeMillis() - startedAt < STALE_WINDOW_MS) return
        // A fresh lookup, never the cached one: right after Wi-Fi connects the cache can still
        // say "no address", and that would turn away the right answer.
        val mine = Adb.wifiAddresses(ctx)
        if (addresses.none { it.substringBefore('%') in mine }) {
            if (ours == name) lost(name) else dropWatch(name)
            return
        }
        ours = name
        stopDiscovery()
        main.removeCallbacks(retry)
        // Only this device's advertisement needs watching from here on.
        watches.keys.filter { it != name }.forEach { dropWatch(it) }
        if (currentPort != port) {
            Log.i(TAG, "adbd is on port $port")
            currentPort = port
            onChange(port)
        }
    }

    private fun lost(name: String) {
        if (name != ours) return
        Log.i(TAG, "adbd's advertisement went away")
        dropWatch(name)
        ours = null
        currentPort = null
        onChange(null)
        if (running) {
            startDiscovery()
            main.postDelayed(retry, RETRY_MS)
        }
    }

    private fun dropWatch(name: String) {
        val cb = watches.remove(name) ?: return
        runCatching { nsd?.unregisterServiceInfoCallback(cb) }
    }

    private companion object {
        const val TAG = "AdbTile"
        const val SERVICE_TYPE = "_adb-tls-connect._tcp"
        const val RETRY_MS = 8_000L
        const val STALE_WINDOW_MS = 15_000L
    }
}
