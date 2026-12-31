package xyz.draumaz.adbtile

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import xyz.draumaz.adbtile.DebugSessionService.Phase

/** A local advertisement may reveal debugging on builds that mask the global setting. */
internal fun observedPhase(phase: Phase, localPort: Int?): Phase =
    if (phase == Phase.OFF && localPort != null) Phase.ON else phase

/** Only observe while the UI is visible. Keep looking across slow Wi-Fi joins and adbd restarts. */
internal class SessionObservation(private val ctx: Context, private val redraw: () -> Unit = {}) {
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private fun changed() {
        changes.trySend(Unit)
        redraw()
    }

    /** Called from repeatOnLifecycle. Events wake the UI immediately. A periodic read
     * advances the countdown and recovers if Android coalesces a settings change. */
    suspend fun monitor(render: () -> Unit) {
        open()
        try {
            var attempted = false
            while (true) {
                refresh()
                val current = phase
                if (current != Phase.ON || !Adb.canWrite(ctx)) {
                    attempted = false
                } else if (!attempted && Adb.isWirelessOn(ctx)) {
                    DebugSessionService.resumeIfNeeded(ctx)
                    attempted = true
                }
                render()
                withTimeoutOrNull(if (current == Phase.CONNECTING) 200L else 1_000L) { changes.receive() }
            }
        } finally {
            close()
        }
    }

    private var visible = false
    private val finder = PortFinder(ctx) {
        Adb.forgetWifiAddress()
        changed()
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!visible) return
            if (!Adb.isWirelessOn(ctx)) forget()
            refresh()
            changed()
        }
    }
    val port get() = if (DebugSessionService.phase == Phase.OFF) finder.currentPort else Adb.tlsPort
    val phase get() = observedPhase(DebugSessionService.displayPhase(ctx),
        if (DebugSessionService.phase == Phase.OFF) finder.currentPort else null)

    fun open() {
        if (!visible) {
            visible = true
            ctx.contentResolver.registerContentObserver(Adb.wirelessUri, false, observer)
        }
        Adb.forgetWifiAddress()
        refresh()
    }

    fun refresh() {
        if (!visible) return
        if (DebugSessionService.phase == Phase.OFF && Adb.canDiscover(ctx)) {
            finder.start(Adb.previousPort)
        } else finder.stop()
    }

    fun forget() {
        finder.currentPort?.let { Adb.previousPort = it }
        finder.stop()
        Adb.forgetWifiAddress()
    }

    fun close() {
        if (!visible) return
        visible = false
        ctx.contentResolver.unregisterContentObserver(observer)
        finder.stop()
    }
}
