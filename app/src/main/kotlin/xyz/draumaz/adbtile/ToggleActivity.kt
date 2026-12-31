package xyz.draumaz.adbtile

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Opened by the tile's button. A tile can't start a foreground service itself, but an activity
 * the user just tapped into can, so this flips debugging and closes straight away without
 * drawing anything.
 */
class ToggleActivity : Activity() {
    companion object {
        const val TURN_ON = "turn_on"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = intent.getBooleanExtra(TURN_ON, false)
        val off = DebugSessionService.displayPhase(this) == DebugSessionService.Phase.OFF
        if (!Adb.canWrite(this)) startActivity(Intent(this, MainActivity::class.java))
        else if (start == off) {
            runCatching {
                if (start) DebugSessionService.start(this) else DebugSessionService.stop(this)
            }.onFailure { android.util.Log.w("AdbTile", "Tile action failed", it) }
        }
        Adb.refreshTile(this)
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
