package xyz.draumaz.adbtile

/** All session decisions use elapsed realtime. Only the tile renderer needs an epoch timestamp. */
internal const val IDLE_SECONDS = 5 * 60

internal data class IdleTimer(val startedElapsed: Long) {
    val deadlineElapsed = startedElapsed + IDLE_SECONDS * 1_000L

    fun remainingSeconds(nowElapsed: Long): Int =
        ((deadlineElapsed - nowElapsed + 999) / 1_000).toInt().coerceIn(0, IDLE_SECONDS)

    fun deadlineEpochSeconds(nowElapsed: Long, nowEpochMillis: Long): Long =
        (nowEpochMillis + deadlineElapsed - nowElapsed) / 1_000
}

internal fun autoOffLabel(seconds: Int) = "Auto-off ${timerDigits(seconds)}"

internal fun timerDigits(seconds: Int) =
    "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
