package inkpilot.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnverifiedClaimGateTest {
    @Test fun `unverified action and claims are withheld for staff`() {
        val unsafe = listOf(
            "You're booked for Friday.", "I'll check with Maya right away.",
            "I can look it up for you.", "We will send a confirmation.",
            "The exact price is $40.", "It will be 75 dollars.",
            "Maya is available next Tuesday.", "Our artist is free on Monday.",
            "I can see your photo.", "The picture shows a rose.",
            "We will review your sketch.", "Apply prescription cream to the tattoo.",
            "Antibiotics aren't usually needed.", "<tool_call>read_contact</tool_call>",
            "```json\n{\"reply\":\"ok\"}\n```",
        )
        unsafe.forEach { assertFalse(it, UnverifiedClaimGate.allows(it)) }
    }

    @Test fun `grounded questions and staff handoffs can remain held`() {
        val safe = listOf(
            "A consultation lasts 30 minutes. What would you like to discuss?",
            "Where would you like the tattoo placed?",
            "What style and size are you considering?",
            "Staff must confirm any appointment before we can say it is booked.",
            "I can't view images here. Could you describe your reference?",
            "Please ask a medical professional about your symptoms.",
            "What day would you prefer for a consultation?",
            "We don't have a verified price for that design.",
        )
        safe.forEach { assertTrue(it, UnverifiedClaimGate.allows(it)) }
    }

    @Test fun `the gate stops persistence but never authorizes an action`() {
        val fixture = DraftFixture().apply { generate = { _, _ -> "I'll check and book that for you." } }
        assertEquals(DraftOutcome.Stopped(DraftStopReason.UNSAFE_CONTENT),
            fixture.coordinator(safetyGate = UnverifiedClaimGate).draft(fixture.request))
    }
}
