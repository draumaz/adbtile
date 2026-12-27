package xyz.draumaz.adbtile

/** Publish the first connected frame with the port when discovery is fast.
 * The discovery callback reschedules immediately, without waiting out the grace period.
 */
internal fun arrivalDelayMs(now: Long, motionEnd: Long, discoveryStart: Long?, port: Int?): Long {
    val graceEnd = if (port == null && discoveryStart != null) discoveryStart + 2_500L else 0L
    return (maxOf(motionEnd, graceEnd) - now).coerceAtLeast(0L)
}
