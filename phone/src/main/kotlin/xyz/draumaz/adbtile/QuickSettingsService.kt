package xyz.draumaz.adbtile

import android.animation.ValueAnimator
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.edit
import xyz.draumaz.adbtile.DebugSessionService.Phase

internal fun Adb.shouldResumeAfterUpdate(ctx: Context) =
    ctx.getSharedPreferences("tiles", Context.MODE_PRIVATE).getBoolean("managed", false)

// A non-active tile is rebound whenever the shade opens. Only notify a visible tile.
internal fun Adb.refreshTile(ctx: Context) {
    val prefs = ctx.getSharedPreferences("tiles", Context.MODE_PRIVATE)
    val managed = DebugSessionService.idleTimer != null
    if (managed != prefs.getBoolean("managed", false)) prefs.edit { putBoolean("managed", managed) }
    QuickSettingsService.visible?.render()
}

class QuickSettingsService : TileService() {
    companion object {
        internal var visible: QuickSettingsService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val observation by lazy { SessionObservation(this, ::render) }
    private var face: TileFace? = null
    private val settle = Runnable {
        face = null
        render()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        getSharedPreferences("tiles", MODE_PRIVATE).edit { putBoolean("added", true) }
    }

    override fun onTileRemoved() {
        getSharedPreferences("tiles", MODE_PRIVATE).edit { putBoolean("added", false) }
        super.onTileRemoved()
    }

    override fun onStartListening() {
        super.onStartListening()
        visible = this
        face = null
        observation.open()
        DebugSessionService.resumeIfNeeded(this)
        render()
    }

    override fun onStopListening() {
        if (visible === this) {
            // Leave SystemUI with a static icon even if the shade closed mid-bounce.
            settle.run()
            visible = null
        }
        observation.close()
        main.removeCallbacks(settle)
        face = null
        super.onStopListening()
    }

    internal fun render() {
        if (visible !== this) return
        observation.refresh()
        val tile = qsTile ?: return
        val ready = Adb.canWrite(this)
        val phase = observation.phase
        val active = tileActive(ready, phase)
        val text = when {
            !ready -> "Set up"
            phase == Phase.OFF -> "Off"
            phase == Phase.CONNECTING -> "Connecting…"
            Adb.tlsPort == null && DebugSessionService.idleTimer != null ->
                if (Adb.canDiscover(this)) "Finding port…" else "Port unknown"
            observation.port != null ->
                Adb.wifiAddress(this)?.let { "$it:${observation.port}" } ?: "On"
            else -> Adb.endpoint(this) ?: "On"
        }
        val next = TileFace(active, text)
        val update = next.update(face, main.hasCallbacks(settle),
            Build.VERSION.SDK_INT >= 37 && ValueAnimator.areAnimatorsEnabled())
        if (update == TileFace.Update.SKIP) return
        main.removeCallbacks(settle)
        val bounce = update == TileFace.Update.BOUNCE
        val icon = when {
            bounce && active -> R.drawable.qs_on_bounce
            bounce -> R.drawable.qs_off_bounce
            active -> R.drawable.qs_on
            else -> R.drawable.qs_off
        }
        tile.icon = Icon.createWithResource(this, icon)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.subtitle = text
        tile.stateDescription = text
        tile.contentDescription = "${tile.label}, $text"
        tile.updateTile()
        face = next
        // Port discovery can complete mid-animation. Publish the new subtitle at rest.
        if (bounce) main.postDelayed(settle, 700)
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        if (!Adb.canWrite(this)) return openApp()
        val start = observation.phase == Phase.OFF
        observation.forget()
        Haptics.toggle(this, start)
        try {
            if (start) DebugSessionService.start(this) else DebugSessionService.stop(this)
        } catch (_: ForegroundServiceStartNotAllowedException) {
            openApp()
        }
    }

    private fun openApp() {
        startActivityAndCollapse(PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        ))
    }
}
