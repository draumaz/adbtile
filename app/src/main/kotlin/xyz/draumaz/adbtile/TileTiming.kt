package xyz.draumaz.adbtile

import xyz.draumaz.adbtile.DebugSessionService.Phase

/** Publish the first connected frame with the port when discovery is fast.
 * The discovery callback reschedules immediately, without waiting out the grace period.
 */
internal fun arrivalDelayMs(now: Long, motionEnd: Long, discoveryStart: Long?, port: Int?): Long {
    val graceEnd = if (port == null && discoveryStart != null) discoveryStart + 2_500L else 0L
    return (maxOf(motionEnd, graceEnd) - now).coerceAtLeast(0L)
}

/** A cached Stop must never become a Start if Android already disconnected. */
internal enum class TileCommand(val id: String) {
    START("start"), STOP("stop");

    companion object {
        fun requested(id: String, phase: Phase): TileCommand? {
            val expected = if (phase == Phase.OFF) START else STOP
            return expected.takeIf { it.id == id }
        }
    }
}

/** Every render of the same attempt shares one expiry, even after a swipe or redraw. */
internal fun tileValidityMs(
    phase: Phase,
    now: Long,
    connectDeadline: Long?,
    idleDeadline: Long?,
): Long? = when (phase) {
    Phase.CONNECTING ->
        connectDeadline?.let { (it - now).coerceAtLeast(0) } ?: DebugSessionService.CONNECT_TIMEOUT_MS
    Phase.ON -> idleDeadline?.let { (it - now).coerceAtLeast(0) }
    Phase.OFF -> null
}
