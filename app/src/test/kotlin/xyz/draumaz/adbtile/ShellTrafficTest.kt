package xyz.draumaz.adbtile

import org.junit.Assert.*
import org.junit.Test

class ShellTrafficTest {
    private val initial = ShellTraffic(524_288, 530)

    @Test fun baselinesAndCounterResetsAreNotCommands() {
        assertFalse(initial.activeSince(null))
        assertFalse(initial.activeSince(initial))
        assertFalse(ShellTraffic(4096, 531).activeSince(initial))
        assertFalse(ShellTraffic(600_000, 9).activeSince(initial))
    }

    @Test fun idleTransportAndUnrelatedTrafficDoNotExtendDeadline() {
        val timer = IdleTimer(0)
        var last = initial
        for (poll in 1..10) {
            // No matter how many bytes other apps send, these are just shell ACKs.
            val sample = ShellTraffic(last.bytes + 72 * 60, last.packets + 60)
            assertSame(timer, timer.afterSample(poll * 30_000L, sample.activeSince(last)))
            last = sample
        }
        assertEquals(0, timer.remainingSeconds(300_000L))
    }

    @Test fun smallCommandAtDeadlineKeepsSessionAlive() {
        val command = ShellTraffic(initial.bytes + 240, initial.packets + 2)
        val timer = IdleTimer(0).afterSample(300_000, command.activeSince(initial))
        assertEquals(300, timer.remainingSeconds(300_000))
        assertEquals(0, timer.remainingSeconds(600_000))
    }

    @Test fun restartKeepsOriginalDeadlineOnSameBootOnly() {
        assertEquals(300_100L, restoredTimer(200_000, 100, 4, 4).deadlineElapsed)
        assertEquals(0, restoredTimer(400_000, 100, 4, 4).remainingSeconds(400_000))
        assertEquals(300, restoredTimer(200_000, 100, 3, 4).remainingSeconds(200_000))
        assertEquals(300, restoredTimer(200_000, 100, -1, -1).remainingSeconds(200_000))
        assertEquals(300, restoredTimer(200_000, 300_000, 4, 4).remainingSeconds(200_000))
    }
}
