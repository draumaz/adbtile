package xyz.draumaz.adbtile

/** All session decisions use elapsed realtime. Only the tile renderer needs an epoch timestamp. */
internal const val IDLE_SECONDS = 5 * 60

internal data class IdleTimer(val startedElapsed: Long) {
    val deadlineElapsed = startedElapsed + IDLE_SECONDS * 1_000L

    fun afterSample(nowElapsed: Long, active: Boolean) =
        if (active) IdleTimer(nowElapsed) else this

    fun remainingSeconds(nowElapsed: Long): Int =
        ((deadlineElapsed - nowElapsed + 999) / 1_000).toInt().coerceIn(0, IDLE_SECONDS)

    fun deadlineEpochSeconds(nowElapsed: Long, nowEpochMillis: Long): Long =
        (nowEpochMillis + deadlineElapsed - nowElapsed) / 1_000
}

internal fun autoOffLabel(seconds: Int) = "Auto-off ${timerDigits(seconds)}"

internal fun timerDigits(seconds: Int) =
    "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

internal fun restoredTimer(now: Long, saved: Long, savedBoot: Int, boot: Int): IdleTimer =
    IdleTimer(if (boot >= 0 && savedBoot == boot && saved in 0L..now) saved else now)

/** Recheck a positive edge after the trust prompt has had time to retract it.
 * A missed callback is recovered by polling until the original connection deadline. */
internal fun connectionWaitMs(now: Long, deadline: Long, enabledSince: Long?): Long =
    if (enabledSince != null) (enabledSince + 500L - now).coerceAtLeast(0L)
    else (deadline - now).coerceIn(0L, 1_000L)
