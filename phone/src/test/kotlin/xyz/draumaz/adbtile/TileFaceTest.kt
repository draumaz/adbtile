package xyz.draumaz.adbtile

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.draumaz.adbtile.DebugSessionService.Phase
import xyz.draumaz.adbtile.TileFace.Update

class TileFaceTest {
    private val off = TileFace(false, "Off")
    private val starting = TileFace(false, "Connecting…")
    private val connected = TileFace(true, "192.168.1.1:32145")

    @Test fun firstBindAndReducedMotionUseStillIcons() {
        assertEquals(Update.STILL, connected.update(null, false, true))
        assertEquals(Update.STILL, starting.update(off, false, false))
    }

    @Test fun tapAndMidBounceReversalBothAnimate() {
        assertEquals(Update.STILL, starting.update(off, false, true))
        assertEquals(Update.BOUNCE, connected.update(starting, false, true))
        assertEquals(Update.BOUNCE, off.update(connected, true, true))
    }

    @Test fun onlyConfirmedDebuggingFillsTheTile() {
        assertEquals(false, tileActive(true, Phase.OFF))
        assertEquals(false, tileActive(true, Phase.CONNECTING))
        assertEquals(true, tileActive(true, Phase.ON))
        assertEquals(false, tileActive(false, Phase.ON))
    }

    @Test fun portDiscoveryDoesNotInterruptOrReplayTheBounce() {
        val finding = TileFace(true, "Finding port…")
        assertEquals(Update.SKIP, connected.update(finding, true, true))
        assertEquals(Update.STILL, connected.update(finding, false, true))
        assertEquals(Update.SKIP, connected.update(connected, false, true))
    }
}
