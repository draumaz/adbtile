package xyz.draumaz.adbtile

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
