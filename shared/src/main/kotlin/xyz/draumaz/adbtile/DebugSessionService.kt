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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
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
 * debugging off after five minutes without ADB activity (see IdleWatcher). Wear OS shows its own
 * "Wireless debugging connected" notification, so this one sits on a minimal-importance channel:
 * Tapping the compact notification opens the session controls.
 */
class DebugSessionService : Service() {

    enum class Phase { OFF, CONNECTING, ON }

    companion object {
        private const val ACTION_START = "xyz.draumaz.adbtile.START"
        private const val ACTION_RESUME = "xyz.draumaz.adbtile.RESUME"
        private const val ACTION_RESTART = "xyz.draumaz.adbtile.RESTART"
        private const val ACTION_STOP = "xyz.draumaz.adbtile.STOP"
        private const val CHANNEL = "session_quiet"
        private const val OLD_CHANNEL = "session" // was IMPORTANCE_LOW, with a watch-face status
        private const val NOTIFICATION_ID = 1
        // Rapid off/on can race the previous adbd listener shutting down.
        private var lastStop = -2_000L
        internal const val CONNECT_TIMEOUT_MS = 30_000L
        internal var connectDeadline: Long? = null
            private set
        private const val TAG = "AdbTile"
        @Volatile
        internal var idleTimer: IdleTimer? = null
            private set

        internal var portSearchStarted: Long? = null
            private set

        /** Read by the tile and the app. Reset to OFF if the process dies. */
        @Volatile
        var phase = Phase.OFF
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_START))
        }

        /** Observation must never turn a session back on after an intervening stop. */
        fun resumeIfNeeded(ctx: Context) {
            val recover = phase == Phase.OFF && Adb.shouldResumeAfterUpdate(ctx)
            val gainedDiscovery = phase == Phase.ON && portSearchStarted == null && Adb.canDiscover(ctx)
            if (recover || gainedDiscovery) resume(ctx)
        }

        fun resume(ctx: Context) {
            if (!Adb.canWrite(ctx) || !Adb.isWirelessOn(ctx)) return
            runCatching {
                ctx.startForegroundService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_RESUME))
            }.onFailure { Log.w(TAG, "Cannot resume debugging here", it) }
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
    private var watcher: IdleWatcher? = null
    private val session by lazy { getSharedPreferences("deadline", MODE_PRIVATE) }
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

    // Android briefly reports "on" before opening the trust prompt. Keep the Wi-Fi
    // request until approval, cancellation or timeout, even if the tile has gone away.
    private var enabledSince: Long? = null
    private val checkConnection = Runnable { onSettingChanged() }

    private fun startIdleWatcher() {
        if (watcher != null) return
        val now = SystemClock.elapsedRealtime()
        val boot = android.provider.Settings.Global.getInt(contentResolver, "boot_count", -1)
        val saved = session.getLong("start", -1L)
        val initial = restoredTimer(now, saved, session.getInt("boot", -1), boot)
        watcher = IdleWatcher(this, handler, onTimer = { timer ->
            idleTimer = timer
            session.edit { putLong("start", timer.startedElapsed); putInt("boot", boot) }
            updateNotification()
            Adb.refreshTile(this)
        }, expire = {
            if (Adb.isWirelessOn(this) && Adb.setWireless(this, false)) {
                Log.i(TAG, "Idle deadline reached, turned off wireless debugging")
                Toast.makeText(this, "Wireless debugging turned off by Auto-off", Toast.LENGTH_LONG).show()
            }
            shutDown()
        }).also { it.start(initial) }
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
            ACTION_START -> begin()
            else -> begin(resumeOnly = true)
        }
        return if (phase == Phase.OFF) START_NOT_STICKY else START_STICKY
    }

    private fun begin(resumeOnly: Boolean = false) {
        if (!observing) {
            contentResolver.registerContentObserver(Adb.wirelessUri, false, settingObserver)
            observing = true
        }
        val alreadyOn = Adb.isWirelessOn(this)
        val wasConnecting = phase == Phase.CONNECTING
        phase = if (alreadyOn) Phase.ON else Phase.CONNECTING
        // Even a cancelled foreground start must be promoted before stopSelf. Android can
        // revoke the setting between the trust dialog opening and delivery of ACTION_RESUME.
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!Adb.canWrite(this)) {
            shutDown()
            return
        }
        if (resumeOnly && !alreadyOn) {
            if (!wasConnecting) shutDown()
            return
        }
        if (!alreadyOn) session.edit { clear() }
        handler.removeCallbacks(checkConnection)
        connectDeadline = when {
            alreadyOn -> null
            wasConnecting && connectDeadline != null -> connectDeadline
            else -> SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS
        }

        if (wifiCallback == null) {
            try {
                requestWifi()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not request Wi-Fi", e)
                if (!alreadyOn) {
                    shutDown()
                    return
                }
            }
        }
        if (alreadyOn) {
            startPortSearch()
            startIdleWatcher()
        } else handler.post(checkConnection)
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
                    if (phase == Phase.ON) {
                        startPortSearch()
                        Adb.refreshTile(this@DebugSessionService)
                        return@post
                    }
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

            override fun onLost(network: Network) {
                handler.post {
                    if (wifiCallback !== this || wifiNetwork != network) return@post
                    wifiNetwork = null
                    Adb.forgetWifiAddress()
                    if (phase == Phase.ON) {
                        if (!Adb.isWirelessOn(this@DebugSessionService)) {
                            shutDown()
                            return@post
                        }
                        portFinder.stop()
                        portSearchStarted = null
                        Adb.tlsPort = null
                        updateNotification()
                        Adb.refreshTile(this@DebugSessionService)
                    }
                }
            }

            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                Adb.forgetWifiAddress()
                handler.post {
                    // A late link update must not resurrect a network after onLost.
                    if (wifiCallback !== this || wifiNetwork != network) return@post
                    if (phase == Phase.ON) {
                        startPortSearch()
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
        if (phase == Phase.CONNECTING) {
            handler.removeCallbacks(checkConnection)
            val now = SystemClock.elapsedRealtime()
            enabledSince = if (on) enabledSince ?: now else null
            val wait = connectionWaitMs(now, connectDeadline ?: return, enabledSince)
            when {
                wait > 0 -> handler.postDelayed(checkConnection, wait)
                on -> {
                    phase = Phase.ON
                    connectDeadline = null
                    enabledSince = null
                    startPortSearch()
                    startIdleWatcher()
                }
                else -> {
                    Toast.makeText(this, "Couldn't turn on wireless debugging. Is Wi-Fi available?", Toast.LENGTH_LONG).show()
                    shutDown()
                }
            }
            return
        }
        if (!on && phase == Phase.ON) {
            shutDown()
            return
        }
        Adb.refreshTile(this)
    }

    private fun clearSession() {
        lastStop = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(null)
        idleTimer = null
        enabledSince = null
        connectDeadline = null
        wifiNetwork = null
        watcher?.stop()
        watcher = null
        session.edit { clear() }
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
                if (phase == Phase.ON && timer != null) {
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
