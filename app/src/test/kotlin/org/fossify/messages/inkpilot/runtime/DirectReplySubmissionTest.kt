package org.fossify.messages.inkpilot.runtime

import org.fossify.messages.messaging.DispatchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectReplySubmissionTest {
    @Test fun failedDurableMarkerNeverCallsCarrier() {
        var carrierCalls = 0
        val outcome = dispatchAfterDurableReplyMarker({ false }) {
            carrierCalls++
            DispatchOutcome.Accepted()
        }
        assertNull(outcome)
        assertEquals(0, carrierCalls)
    }

    @Test fun markerPrecedesHandoffAndAcceptanceDoesNotProveDelivery() {
        val steps = mutableListOf<String>()
        val outcome = dispatchAfterDurableReplyMarker({
            steps += "marker"
            true
        }) {
            steps += "handoff"
            DispatchOutcome.Accepted()
        }
        assertEquals(listOf("marker", "handoff"), steps)
        assertEquals(DispatchOutcome.Accepted(), outcome)
    }
}
