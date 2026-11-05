package org.fossify.messages.transport

import inkstax.sms.transport.RolePosture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgePostureGateUnitTest {
    @Test fun personalWithDefaultSmsRoleStillCannotSendAgentWork() {
        assertSame(
            OutboundWorkSendResult.NotDedicatedPosture,
            bridgeSendBlocker(RolePosture.PERMISSIONS_ONLY, holdsDefaultSmsRole = true),
        )
        assertSame(
            OutboundWorkSendResult.NotDedicatedPosture,
            bridgeSendBlocker(RolePosture.UNSET, holdsDefaultSmsRole = true),
        )
    }

    @Test fun roleRevokedAfterAdmissionSkipsFinalRadioHandoff() {
        var holdsRole = true
        assertTrue(RolePosture.DEFAULT_ROLE.canUseCompanionBridge(true, holdsRole))
        holdsRole = false
        var submissions = 0
        val dispatched = bridgeDispatchIfEligible({
            RolePosture.DEFAULT_ROLE.canUseCompanionBridge(true, holdsRole)
        }) { submissions++ }
        assertFalse(dispatched)
        assertEquals(0, submissions)
    }

    @Test fun dedicatedPhoneMustAlsoHoldThePlatformRole() {
        assertSame(
            OutboundWorkSendResult.NotDefaultSmsApp,
            bridgeSendBlocker(RolePosture.DEFAULT_ROLE, holdsDefaultSmsRole = false),
        )
        assertNull(bridgeSendBlocker(RolePosture.DEFAULT_ROLE, holdsDefaultSmsRole = true))
    }
}
