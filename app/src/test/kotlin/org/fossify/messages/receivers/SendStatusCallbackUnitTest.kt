package org.fossify.messages.receivers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SendStatusCallbackUnitTest {
    @Test fun deliveryReportIsParsedBeforeAppCacheIsUpdated() {
        var parsedDeliveryStatus: Int? = null
        var cachedDeliveryStatus: Int? = null
        finishSendStatusCallback(
            updateNative = { parsedDeliveryStatus = 0 },
            updateApp = { cachedDeliveryStatus = parsedDeliveryStatus },
        )
        assertEquals(0, cachedDeliveryStatus)
    }

    @Test fun failedNativeUpdateDoesNotRecordAnUnverifiedLocalVerdict() {
        var cachedDeliveryStatus: Int? = null
        try {
            finishSendStatusCallback(
                updateNative = { error("Native row could not be read") },
                updateApp = { cachedDeliveryStatus = 0 },
            )
            fail("Native failure must propagate to the receiver's finally block")
        } catch (_: IllegalStateException) {
            assertNull(cachedDeliveryStatus)
        }
    }
}
