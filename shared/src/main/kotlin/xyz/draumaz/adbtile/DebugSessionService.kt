package xyz.draumaz.adbtile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat

/**
 * Runs for as long as wireless debugging is on.
 *
 * Wear OS keeps Wi-Fi off while the phone is connected over Bluetooth, and wireless debugging
 * turns itself off when Wi-Fi drops. So this service asks for Wi-Fi, turns debugging on once
 * Wi-Fi is up, and holds the request until debugging is turned off again. While on, it turns
 * debugging off after five minutes without ADB activity (see idlePoll). Wear OS shows its own
 * "Wireless debugging connected" notification, so this one sits on a minimal-importance channel:
 * Tapping the compact notification opens the session controls.
 */
class DebugSessionService : Service() {

    enum class Phase { OFF, CONNECTING, ON }

    companion object {
        private const val ACTION_START = "xyz.draumaz.adbtile.START"
        private const val ACTION_RESTART = "xyz.draumaz.adbtile.RESTART"
        private const val ACTION_STOP = "xyz.draumaz.adbtile.STOP"
        private const val CHANNEL = "session_quiet"
        private const val OLD_CHANNEL = "session" // was IMPORTANCE_LOW, with a watch-face status
        private const val NOTIFICATION_ID = 1
        // Rapid off/on can race the previous adbd listener shutting down.
        private var lastStop = -2_000L
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val TAG = "AdbTile"
        @Volatile
        internal var idleTimer: IdleTimer? = null
            private set

        internal var portSearchStarted: Long? = null
            private set

        private const val IDLE_POLL_MS = 30_000L
        /** Outbound Wi-Fi bytes in one poll interval that count as ADB activity. */
        private const val IDLE_TX_THRESHOLD_BYTES = 1_024L

        /** Read by the tile and the app. Reset to OFF if the process dies. */
        @Volatile
        var phase = Phase.OFF
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_START))
        }

        fun restart(ctx: Context) {
            ctx.startService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_RESTART))
        }

        fun stop(ctx: Context) {
            if (phase == Phase.OFF) {
                // Nothing is holding Wi-Fi (the app was restarted, or debugging was turned on
                // in Settings). Just turn the setting off.
                lastStop = SystemClock.elapsedRealtime()
                Adb.setWireless(ctx, false)
                Adb.refreshTile(ctx)
            } else {
                ctx.startService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_STOP))
            }
        }

        /** What the user sees: on if the setting is on, even if this service isn't running. */
        fun displayPhase(ctx: Context): Phase = when {
            phase == Phase.CONNECTING -> Phase.CONNECTING
            Adb.isWirelessOn(ctx) -> Phase.ON
            else -> Phase.OFF
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var observing = false
    private var wifiNetwork: Network? = null
    private var lastTxBytes: Long? = null
    private var lastOwnTxBytes: Long? = null
    private var lastIface: String? = null
    private val portFinder by lazy {
        PortFinder(this) { port ->
            Adb.tlsPort = port
            updateNotification()
            Adb.refreshTile(this)
        }
    }

    private val settingObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = onSettingChanged()
    }

    private val giveUp = Runnable {
        if (phase == Phase.CONNECTING) {
            Toast.makeText(this, "Couldn't turn on wireless debugging. Is Wi-Fi available?", Toast.LENGTH_LONG).show()
            Adb.setWireless(this, false)
            shutDown()
        }
    }

    /**
     * While ON, samples outbound Wi-Fi bytes every [IDLE_POLL_MS]. A sample over
     * [IDLE_TX_THRESHOLD_BYTES] (excluding this app's own TX) is ADB activity; after
     * [IDLE_SECONDS] seconds without one, wireless debugging is turned off, like ACTION_STOP.
     * Runs and reschedules only on the main handler, so no other synchronisation is needed.
     */
    private val idlePoll = object : Runnable {
        override fun run() {
            if (phase != Phase.ON) {
                idleTimer = null
                return
            }
            val now = SystemClock.elapsedRealtime()
            sampleIdleTx()?.let { (iface, tx, ownTx) ->
                val prevTx = lastTxBytes
                val prevOwn = lastOwnTxBytes
                // First sample, a new interface, or a counter reset: re-baseline, no credit.
                if (lastIface == iface && prevTx != null && prevOwn != null && tx >= prevTx) {
                    val delta = (tx - prevTx - (ownTx - prevOwn).coerceAtLeast(0L)).coerceAtLeast(0L)
                    Log.d(TAG, "Wi-Fi TX since last idle poll: $delta bytes")
                    if (delta > IDLE_TX_THRESHOLD_BYTES) {
                        idleTimer = IdleTimer(now)
                        updateNotification()
                        Adb.refreshTile(this@DebugSessionService)
                    }
                }
                lastIface = iface
                lastTxBytes = tx
                lastOwnTxBytes = ownTx
            }
            if (now >= (idleTimer?.deadlineElapsed ?: return)) {
                Log.i(TAG, "No ADB activity for 5 minutes; turning off wireless debugging")
                Toast.makeText(this@DebugSessionService, "Turned off wireless debugging (no ADB activity for 5 minutes)", Toast.LENGTH_LONG).show()
                Adb.setWireless(this@DebugSessionService, false)
                shutDown()
                return
            }
            handler.postDelayed(this, IDLE_POLL_MS)
        }
    }

    /** Starts the idle watcher once per ON session; re-entry does not extend the grace period. */
    private fun startIdleWatcher() {
        if (idleTimer != null) return
        idleTimer = IdleTimer(SystemClock.elapsedRealtime())
        sampleIdleTx()?.let { (iface, tx, ownTx) ->
            lastIface = iface
            lastTxBytes = tx
            lastOwnTxBytes = ownTx
        }
        Log.i(TAG, "Watching for ADB activity; will turn off after 5 minutes without it")
        handler.postDelayed(idlePoll, IDLE_POLL_MS)
    }

    /** (interface, TX bytes, own-UID TX bytes), or null when Wi-Fi counters are unavailable. */
    private fun sampleIdleTx(): Triple<String, Long, Long>? {
        val iface = wifiNetwork?.let { cm.getLinkProperties(it)?.interfaceName } ?: return null
        val tx = TrafficStats.getTxBytes(iface)
        if (tx < 0L) return null // TrafficStats.UNSUPPORTED
        val own = TrafficStats.getUidTxBytes(Process.myUid())
        return Triple(iface, tx, if (own < 0L) 0L else own)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESTART -> {
                // Only an explicit user retry can cycle an unresolved managed session.
                if (phase == Phase.ON && idleTimer != null && Adb.tlsPort == null && Adb.isWirelessOn(this)) {
                    if (Adb.setWireless(this, false)) {
                        clearSession()
                        begin()
                    }
                } else if (phase == Phase.OFF) stopSelf(startId)
            }
            ACTION_STOP -> {
                Adb.setWireless(this, false)
                shutDown()
            }
            else -> begin() // ACTION_START, or a restart by the system
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        if (!Adb.canWrite(this)) {
            shutDown()
            return
        }
        val alreadyOn = Adb.isWirelessOn(this)
        phase = if (alreadyOn) Phase.ON else Phase.CONNECTING
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        if (!observing) {
            contentResolver.registerContentObserver(Adb.wirelessUri, false, settingObserver)
            observing = true
        }
        if (wifiCallback == null) requestWifi()
        if (alreadyOn) {
            startPortSearch()
            startIdleWatcher()
        } else handler.postDelayed(giveUp, CONNECT_TIMEOUT_MS)
        Adb.refreshTile(this)
    }

    private fun startPortSearch() {
        // Android 17 can open a device picker if discovery runs without LAN access.
        if (!Adb.canDiscover(this)) return
        if (portSearchStarted == null) portSearchStarted = SystemClock.elapsedRealtime()
        portFinder.start(Adb.previousPort)
    }

    private fun requestWifi() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) // a LAN is enough for adb
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Adb.forgetWifiAddress()
                handler.post {
                    if (wifiCallback !== this) return@post
                    wifiNetwork = network
                    if (phase != Phase.CONNECTING) return@post
                    val pause = (lastStop + 1_200L - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    handler.postDelayed({
                        val service = this@DebugSessionService
                        if (phase == Phase.CONNECTING && wifiCallback === this && wifiNetwork == network) {
                            if (Adb.isWirelessOn(service)) {
                                onSettingChanged()
                            } else if (!Adb.setWireless(service, true)) {
                                Toast.makeText(service, "Android couldn't enable wireless debugging", Toast.LENGTH_LONG).show()
                                shutDown()
                            }
                        }
                    }, pause)
                }
            }

            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                Adb.forgetWifiAddress()
                handler.post {
                    if (wifiCallback !== this) return@post
                    wifiNetwork = network
                    if (phase == Phase.ON) {
                        updateNotification()
                        Adb.refreshTile(this@DebugSessionService)
                    }
                }
            }
        }
        cm.requestNetwork(request, callback)
        wifiCallback = callback
    }

    private fun onSettingChanged() {
        if (!observing) return
        val on = Adb.isWirelessOn(this)
        when {
            on && phase != Phase.ON -> {
                phase = Phase.ON
                handler.removeCallbacks(giveUp)
                updateNotification()
                // adbd advertises its port a moment after the setting flips.
                startPortSearch()
                startIdleWatcher()
            }
            // Turned off in Settings, or by the system when Wi-Fi went away.
            !on && phase == Phase.ON -> shutDown()
            // While connecting, the system may flip it back off (untrusted network); keep
            // waiting until the user answers or the timeout gives up.
        }
        Adb.refreshTile(this)
    }

    private fun clearSession() {
        lastStop = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(null) // also cancels idlePoll
        idleTimer = null
        wifiNetwork = null
        lastTxBytes = null
        lastOwnTxBytes = null
        lastIface = null
        portSearchStarted = null
        Adb.tlsPort?.let { Adb.previousPort = it }
        portFinder.stop()
        Adb.tlsPort = null
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiCallback = null
        if (observing) {
            contentResolver.unregisterContentObserver(settingObserver)
            observing = false
        }
        phase = Phase.OFF
    }

    private fun shutDown() {
        clearSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Adb.refreshTile(this)
    }

    override fun onDestroy() {
        if (phase != Phase.OFF) shutDown()
        super.onDestroy()
    }

    // --- Notification

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_CHANNEL)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_MIN),
        )

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, DebugSessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val endpoint = Adb.endpoint(this)
        val title = if (phase == Phase.CONNECTING) "Connecting…" else endpoint ?: "Waiting for Wi-Fi"

        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_adb)
            .setContentTitle(title)
            .apply {
                // System UI owns the ticking clock. Rebind only when the endpoint or deadline changes.
                val timer = idleTimer
                if (phase == Phase.ON && timer != null && Adb.tlsPort != null && endpoint != null) {
                    val countdown = RemoteViews(packageName, R.layout.notification_countdown).apply {
                        setChronometerCountDown(R.id.session_countdown, true)
                        setChronometer(R.id.session_countdown, timer.deadlineElapsed, "$title (%s)", true)
                    }
                    setStyle(NotificationCompat.DecoratedCustomViewStyle())
                    setCustomContentView(countdown)
                    setCustomBigContentView(countdown)
                }
            }
            .setShowWhen(false)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Turn off", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }
}
