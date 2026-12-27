package xyz.draumaz.adbtile

import org.junit.Assert.*
import org.junit.Test
import xyz.draumaz.adbtile.DebugSessionService.Phase

class PhoneStateTest {
    private val waiting = PhoneState(true, Phase.ON, "192.168.1.5", null, 299, true, 900)

    @Test fun enabledSettingAloneIsNotAReadyEndpoint() {
        assertTrue(waiting.looking)
        assertNull(waiting.endpoint)
        assertFalse(waiting.stalled)
        assertTrue(waiting.copy(discoveryAge = 10_000).stalled)
    }

    @Test fun discoveryCompletesEvenAfterTimeout() {
        val ready = waiting.copy(port = 44321, discoveryAge = 12_000)
        assertFalse(ready.stalled)
        assertEquals("192.168.1.5:44321", ready.endpoint)
        assertNull(ready.copy(phase = Phase.OFF).endpoint)
    }

    @Test fun externalSessionsAndDeniedDiscoveryDoNotOfferRestart() {
        val late = waiting.copy(discoveryAge = 12_000)
        assertFalse(late.copy(seconds = null).stalled)
        assertFalse(late.copy(discoveryAllowed = false).stalled)
    }
}
