package xyz.draumaz.adbtile

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.draumaz.adbtile.TileFace.Update

class TileFaceTest {
    private val off = TileFace(false, "Off")
    private val starting = TileFace(true, "Connecting…")
    private val connected = TileFace(true, "192.168.1.1:32145")

    @Test fun firstBindAndReducedMotionUseStillIcons() {
        assertEquals(Update.STILL, connected.update(null, false, true))
        assertEquals(Update.STILL, starting.update(off, false, false))
    }

    @Test fun tapAndMidBounceReversalBothAnimate() {
        assertEquals(Update.BOUNCE, starting.update(off, false, true))
        assertEquals(Update.BOUNCE, off.update(starting, true, true))
    }

    @Test fun portDiscoveryDoesNotInterruptOrReplayTheBounce() {
        assertEquals(Update.SKIP, connected.update(starting, true, true))
        assertEquals(Update.STILL, connected.update(starting, false, true))
        assertEquals(Update.SKIP, connected.update(connected, false, true))
    }
}
