package org.fossify.messages.inkpilot.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Local preferences only; no role request, SMS provider write, or carrier handoff. */
@RunWith(AndroidJUnit4::class)
class DirectReplyPendingStoreTest {
    @Test fun markerSurvivesReopenAndCannotDispatchSameHeldIdAgain() = isolated { context ->
        val store = DirectReplyPendingStore(context)
        val held = store.hold(17L, "+15555550123", "client reply", 2)
        assertEquals(DirectReplyPendingStore.Phase.HELD, store.held().single().phase)
        assertTrue(store.markMayHaveSent(held.id))
        val reopened = DirectReplyPendingStore(context)
        assertEquals(DirectReplyPendingStore.Phase.MAY_HAVE_SENT, reopened.held().single().phase)
        assertFalse(reopened.markMayHaveSent(held.id))
        assertEquals("client reply", reopened.page().entries.single().body)
        reopened.dismiss(held.id)
        assertTrue(DirectReplyPendingStore(context).held().isEmpty())
    }

    @Test fun replayCannotReclaimActionEvenAfterDismissButFreshActionCan() = isolated { context ->
        val firstAction = "00000000-0000-4000-8000-000000000001"
        val nextAction = "00000000-0000-4000-8000-000000000002"
        val store = DirectReplyPendingStore(context)
        val held = store.holdOnce(firstAction, 17L, "+15555550123", "first reply", 2)
        assertNotNull(held)
        val reopened = DirectReplyPendingStore(context)
        assertNull(reopened.holdOnce(firstAction, 17L, "+15555550123", "replayed reply", 2))
        assertEquals("first reply", reopened.held().single().body)
        reopened.dismiss(requireNotNull(held).id)
        assertTrue(reopened.held().isEmpty())
        assertNull(DirectReplyPendingStore(context).holdOnce(
            firstAction, 17L, "+15555550123", "replayed after dismiss", 2))
        assertNotNull(reopened.holdOnce(nextAction, 17L, "+15555550123", "legitimate later reply", 2))
        assertEquals("legitimate later reply", reopened.held().single().body)
    }

    @Test fun legacyRowWithoutMarkerIsConservativelyUncertain() = isolated { context ->
        val raw = JSONObject().put("thread", 17L).put("recipient", "+15555550123")
            .put("body", "old reply").put("subscription", 2).put("created_at", 1L).toString()
        assertTrue(context.getSharedPreferences("inkpilot-direct-replies", Context.MODE_PRIVATE)
            .edit().putString("legacy", raw).commit())
        val store = DirectReplyPendingStore(context)
        assertEquals(DirectReplyPendingStore.Phase.MAY_HAVE_SENT, store.held().single().phase)
        assertFalse(store.markMayHaveSent("legacy"))
    }

    private fun isolated(block: (Context) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val prefix = "direct_reply_test_" + UUID.randomUUID() + "_"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        try { block(context) } finally {
            base.deleteSharedPreferences(prefix + "inkpilot-direct-replies")
        }
    }
}
