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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            !Adb.canWrite(this) -> startActivity(Intent(this, MainActivity::class.java))
            DebugSessionService.displayPhase(this) == DebugSessionService.Phase.OFF ->
                DebugSessionService.start(this)
            else -> DebugSessionService.stop(this)
        }
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
