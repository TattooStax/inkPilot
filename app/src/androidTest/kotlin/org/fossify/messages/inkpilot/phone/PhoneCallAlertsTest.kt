package org.fossify.messages.inkpilot.phone

import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Pure preflight matrix; no role chooser, notification setting, or carrier call is invoked. */
@RunWith(AndroidJUnit4::class)
class PhoneCallAlertsTest {
    @Test fun deniedPostOrDisabledAppBlocksRolePreflight() {
        assertEquals(PhoneCallAlerts.Block.POST, PhoneCallAlerts.evaluate(
            false, true, NotificationManager.IMPORTANCE_HIGH, true))
        assertEquals(PhoneCallAlerts.Block.APP, PhoneCallAlerts.evaluate(
            true, false, NotificationManager.IMPORTANCE_HIGH, true))
    }

    @Test fun quietChannelBlocksRoleButDeniedFullScreenIsAdvisory() {
        val quiet = PhoneCallAlerts.evaluate(true, true, NotificationManager.IMPORTANCE_DEFAULT, true)
        assertEquals(PhoneCallAlerts.Block.CHANNEL, quiet)
        assertTrue(quiet!!.stopsRole)
        val fullScreen = PhoneCallAlerts.evaluate(true, true, NotificationManager.IMPORTANCE_HIGH, false)
        assertEquals(PhoneCallAlerts.Block.FULL_SCREEN, fullScreen)
        assertFalse(fullScreen!!.stopsRole)
    }

    @Test fun enabledHighImportanceAndFullScreenAllowsRolePreflight() {
        assertNull(PhoneCallAlerts.evaluate(
            true, true, NotificationManager.IMPORTANCE_HIGH, true))
    }
}
