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
import android.widget.Toast
import androidx.core.app.NotificationCompat

/**
 * Runs for as long as wireless debugging is on.
 *
 * Wear OS keeps Wi-Fi off while the phone is connected over Bluetooth, and wireless debugging
 * turns itself off when Wi-Fi drops. So this service asks for Wi-Fi, turns debugging on once
 * Wi-Fi is up, and holds the request until debugging is turned off again. Wear OS shows its own
 * "Wireless debugging connected" notification, so this one sits on a minimal-importance channel:
 * Android requires it for the service, and it carries a Turn off button.
 */
class DebugSessionService : Service() {

    enum class Phase { OFF, CONNECTING, ON }

    companion object {
        private const val ACTION_START = "xyz.draumaz.adbtile.START"
        private const val ACTION_STOP = "xyz.draumaz.adbtile.STOP"
        private const val CHANNEL = "session_quiet"
        private const val OLD_CHANNEL = "session" // was IMPORTANCE_LOW, with a watch-face status
        private const val NOTIFICATION_ID = 1
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /** Read by the tile and the app. Reset to OFF if the process dies. */
        @Volatile
        var phase = Phase.OFF
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, DebugSessionService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            if (phase == Phase.OFF) {
                // Nothing is holding Wi-Fi (the app was restarted, or debugging was turned on
                // in Settings). Just turn the setting off.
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
    private val portFinder by lazy {
        PortFinder(this) { updateNotification(); Adb.refreshTile(this) }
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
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
        if (alreadyOn) portFinder.start() else handler.postDelayed(giveUp, CONNECT_TIMEOUT_MS)
        Adb.refreshTile(this)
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
                    if (phase == Phase.CONNECTING && !Adb.isWirelessOn(this@DebugSessionService)) {
                        Adb.setWireless(this@DebugSessionService, true)
                    }
                }
            }

            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                Adb.forgetWifiAddress()
                handler.post { if (phase == Phase.ON) updateNotification() }
            }
        }
        cm.requestNetwork(request, callback)
        wifiCallback = callback
    }

    private fun onSettingChanged() {
        val on = Adb.isWirelessOn(this)
        when {
            on && phase != Phase.ON -> {
                phase = Phase.ON
                handler.removeCallbacks(giveUp)
                updateNotification()
                // adbd advertises its port a moment after the setting flips.
                portFinder.start()
            }
            // Turned off in Settings, or by the system when Wi-Fi went away.
            !on && phase == Phase.ON -> shutDown()
            // While connecting, the system may flip it back off (untrusted network); keep
            // waiting until the user answers or the timeout gives up.
        }
        Adb.refreshTile(this)
    }

    private fun shutDown() {
        handler.removeCallbacksAndMessages(null)
        portFinder.stop()
        Adb.tlsPort = null
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiCallback = null
        if (observing) {
            contentResolver.unregisterContentObserver(settingObserver)
            observing = false
        }
        phase = Phase.OFF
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
        val turnOff = PendingIntent.getService(
            this, 1, Intent(this, DebugSessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val connecting = phase == Phase.CONNECTING
        val title = if (connecting) "Turning on wireless debugging" else "Wireless debugging is on"
        val text = if (connecting) "Connecting to Wi-Fi…" else Adb.endpoint(this) ?: "Waiting for Wi-Fi"

        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_adb)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .addAction(R.drawable.ic_adb, "Turn off", turnOff)

        return builder.build()
    }
}
