package org.fossify.messages.transport

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import inkstax.sms.transport.DeviceCredential
import inkstax.sms.transport.InboundSms
import inkstax.sms.transport.OutboundAckEvent
import inkstax.sms.transport.OutboundWork
import inkstax.sms.transport.RolePosture
import java.io.File
import java.util.UUID
import org.fossify.messages.BuildConfig
import org.fossify.messages.helpers.SmsRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic local state only: no default-role request, SMS submission, or endpoint. */
@RunWith(AndroidJUnit4::class)
class BridgeConsentBoundaryTest {
    @Test fun stalePairingCannotForwardOrContactEndpointAfterPersonalAnswer() {
        assumeTrue(BuildConfig.OPTIONAL_BRIDGE_ENABLED)
        val base = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue(SmsRole.isHeld(base))
        val context = IsolatedBridgeContext(base)
        val credential = DeviceCredential("https://synthetic.example", "device", "synthetic-secret")
        val inbound = InboundSms("+15555550123", "private text", 1L, 1, providerId = 9L)
        try {
            context.storeRolePosture(RolePosture.DEFAULT_ROLE)
            assertEquals(RolePosture.DEFAULT_ROLE, context.storedRolePosture())
            assertTrue(context.storeDeviceCredential(credential))
            assertEquals(credential, context.storedDeviceCredential())
            // The old key stays on disk until disconnect, but switching the
            // device answer must immediately stop every bridge boundary.
            context.storeRolePosture(RolePosture.PERMISSIONS_ONLY)
            assertEquals(RolePosture.PERMISSIONS_ONLY, context.storedRolePosture())
            assertTrue(context.hasStoredCredentialMaterial())
            assertNull(context.storedDeviceCredential())
            assertFalse(context.holdAndDrainInboundArrival(inbound))
            assertEquals(InboundDeliveryBindingResult.NoUsableCredential,
                context.performInboundDelivery(credential, inbound, 2L))
            assertEquals(OutboundAckBindingResult.NoUsableCredential,
                context.performOutboundAckReport(credential, "source", OutboundAckEvent.PHONE_ACKED_SENT, null, 2L))
            assertEquals(OutboundPickupBindingResult.NoUsableCredential,
                context.performOutboundPickup(credential, 2L))
            assertEquals(HeartbeatBindingResult.NoUsableCredential, context.performHeartbeat(2L))
            assertEquals(OutboundWorkSendResult.NotPaired,
                context.sendOutboundWork(credential, OutboundWork("source", "+15555550123", "reply", 2L)))
            assertTrue(context.clearDeviceCredential())
            assertFalse(context.hasStoredCredentialMaterial())
        } finally {
            context.deleteFixture()
        }
    }

    private class IsolatedBridgeContext(base: Context) : ContextWrapper(base) {
        private val prefix = "bridge_consent_" + UUID.randomUUID() + "_"
        private val preferenceNames = mutableSetOf<String>()
        private val tokenDirectory = File(base.noBackupFilesDir, prefix).apply { mkdirs() }

        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = tokenDirectory
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val uniqueName = prefix + name
            preferenceNames += uniqueName
            return baseContext.getSharedPreferences(uniqueName, mode)
        }
        fun deleteFixture() {
            preferenceNames.forEach { baseContext.deleteSharedPreferences(it) }
            tokenDirectory.deleteRecursively()
        }
    }
}
