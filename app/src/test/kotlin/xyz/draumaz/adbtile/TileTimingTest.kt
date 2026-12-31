package xyz.draumaz.adbtile

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.draumaz.adbtile.DebugSessionService.Phase

class TileTimingTest {
    @Test fun discoveryReleasesTheFirstFrameAsSoonAsThePortArrives() {
        assertEquals(2_500L, arrivalDelayMs(100, 460, 100, null))
        assertEquals(0L, arrivalDelayMs(965, 460, 100, 44407))
    }

    @Test fun quickDiscoveryStillAllowsTheTapAnimationToFinish() {
        assertEquals(310L, arrivalDelayMs(150, 460, 100, 44407))
    }

    @Test fun slowDiscoveryDoesNotHideTheAddressIndefinitely() {
        assertEquals(0L, arrivalDelayMs(2_600, 460, 100, null))
        assertEquals(0L, arrivalDelayMs(3_000, 460, 100, 44407))
    }

    @Test fun cachedAndRepeatedTapsCannotReverseTheRequestedAction() {
        assertEquals(TileCommand.START, TileCommand.requested("start", Phase.OFF))
        assertEquals(TileCommand.STOP, TileCommand.requested("stop", Phase.CONNECTING))
        assertEquals(TileCommand.STOP, TileCommand.requested("stop", Phase.ON))
        assertEquals(null, TileCommand.requested("stop", Phase.OFF))
        assertEquals(null, TileCommand.requested("start", Phase.ON))
        assertEquals(null, TileCommand.requested("start", Phase.CONNECTING))
        assertEquals(null, TileCommand.requested("refresh", Phase.ON))
    }

    @Test fun connectingHasABoundEvenIfTheServiceNeverStarts() {
        assertEquals(30_000L, tileValidityMs(Phase.CONNECTING, 500, null, null))
        assertEquals(100L, tileValidityMs(Phase.CONNECTING, 30_400, 30_500, null))
        assertEquals(0L, tileValidityMs(Phase.CONNECTING, 45_000, 30_500, null))
    }

    @Test fun cachedActiveFaceExpiresWithTheActualTimer() {
        assertEquals(0L, tileValidityMs(Phase.ON, 320_000, null, 300_000))
        assertEquals(295_000L, tileValidityMs(Phase.ON, 320_000, null, 615_000))
        assertEquals(null, tileValidityMs(Phase.OFF, 320_000, null, 615_000))
    }
}
