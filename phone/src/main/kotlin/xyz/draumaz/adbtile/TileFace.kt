package xyz.draumaz.adbtile

import xyz.draumaz.adbtile.DebugSessionService.Phase

internal fun tileActive(ready: Boolean, phase: Phase) = ready && phase == Phase.ON

/** Keep the current animation intact while discovery is updating the subtitle. */
internal data class TileFace(val active: Boolean, val subtitle: String) {
    enum class Update { SKIP, STILL, BOUNCE }

    fun update(previous: TileFace?, animating: Boolean, motionAllowed: Boolean): Update = when {
        previous == null -> Update.STILL
        active != previous.active -> if (motionAllowed) Update.BOUNCE else Update.STILL
        animating || this == previous -> Update.SKIP
        else -> Update.STILL
    }
}
