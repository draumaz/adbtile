package xyz.draumaz.adbtile

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.wear.tiles.TileService

internal fun Adb.shouldResumeAfterUpdate(@Suppress("UNUSED_PARAMETER") ctx: Context) = true

internal fun Adb.refreshTile(ctx: Context) = WearTileUpdates.refreshTile(ctx)

private object WearTileUpdates {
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

    private const val MIN_UPDATE_GAP_MS = 1_500L
    private const val UPDATE_DEBOUNCE_MS = 150L
}
