package xyz.draumaz.adbtile

import org.junit.Assert.assertEquals
import org.junit.Test

class IdleTimerTest {
    private val timer = IdleTimer(10_000L)

    @Test fun countsDownToZeroAndNeverGoesNegative() {
        assertEquals("Auto-off 5:00", autoOffLabel(timer.remainingSeconds(10_000)))
        assertEquals("Auto-off 4:59", autoOffLabel(timer.remainingSeconds(11_000)))
        assertEquals("Auto-off 1:05", autoOffLabel(timer.remainingSeconds(245_000)))
        assertEquals("Auto-off 0:01", autoOffLabel(timer.remainingSeconds(309_999)))
        assertEquals("Auto-off 0:00", autoOffLabel(timer.remainingSeconds(310_000)))
        assertEquals(0, timer.remainingSeconds(320_000))
    }

    @Test fun activityStartsANewWindow() {
        val reset = IdleTimer(280_000)
        assertEquals(300, reset.remainingSeconds(280_000))
        assertEquals(270, reset.remainingSeconds(timer.deadlineElapsed))
    }

    @Test fun reopeningAfterSleepKeepsTheSameDeadline() {
        val deadline = timer.deadlineEpochSeconds(10_000, 1_000_000)
        assertEquals(1_300L, deadline)
        assertEquals(deadline, timer.deadlineEpochSeconds(212_345, 1_202_345))
        assertEquals(98, timer.remainingSeconds(212_345))
    }

    @Test fun transientTrustPromptDoesNotEndConnectionAttempt() {
        val deadline = 30_000L
        assertEquals(500L, connectionWaitMs(100, deadline, 100))
        assertEquals(1_000L, connectionWaitMs(350, deadline, null))
        assertEquals(500L, connectionWaitMs(12_000, deadline, 12_000))
        assertEquals(0L, connectionWaitMs(12_500, deadline, 12_000))
        assertEquals(100L, connectionWaitMs(29_900, deadline, null))
        assertEquals(0L, connectionWaitMs(30_000, deadline, null))
    }
}
