package org.fossify.messages.transport

import inkstax.sms.transport.RolePosture
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test fun dedicatedPhoneMustAlsoHoldThePlatformRole() {
        assertSame(
            OutboundWorkSendResult.NotDefaultSmsApp,
            bridgeSendBlocker(RolePosture.DEFAULT_ROLE, holdsDefaultSmsRole = false),
        )
        assertNull(bridgeSendBlocker(RolePosture.DEFAULT_ROLE, holdsDefaultSmsRole = true))
    }
}
