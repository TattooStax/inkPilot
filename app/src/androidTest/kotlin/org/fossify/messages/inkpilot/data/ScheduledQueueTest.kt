package org.fossify.messages.inkpilot.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.messaging.*
import org.fossify.messages.models.Message
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic local rows only. The injected post never creates an alarm or invokes a radio. */
@RunWith(AndroidJUnit4::class)
class ScheduledQueueTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun message() = Message(System.nanoTime(), "original human text", 6, 0, arrayListOf(), 1,
        false, System.nanoTime(), false, null, "", "", "", -1, true)

    @Test fun alarmPostFailureLeavesExactDueRowAndBodyRecoverable() {
        val row = message()
        try {
            assertEquals(ScheduledQueueResult.POST_FAILED, context.queueScheduled(row) {
                assertEquals(row.body, context.messagesDB.get(row.key())?.body)
                error("synthetic alarm post failure")
            })
            assertEquals(row, context.messagesDB.get(row.key()))
            ScheduledVerdicts(context).use {
                assertEquals("QUEUED", it.state(row.key()))
                assertTrue(it.alarmIssues().needsRearm(row.key()))
            }
            assertTrue(context.scheduledStatus(row.key()).contains("Alarm not confirmed"))
            // A later process start re-reads this durable row and clears the warning
            // only after AlarmManager accepts its exact current snapshot.
            assertTrue(context.rearmQueued(row) { })
            ScheduledVerdicts(context).use { assertFalse(it.alarmIssues().needsRearm(row.key())) }
            assertTrue(context.dispatchScheduled(row) is DispatchOutcome.Rejected)
            assertEquals(row, context.messagesDB.get(row.key()))
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }
    @Test fun oldAlarmAfterDurableSameKeyEditRearmsLatestDateWithoutDispatchClaim() {
        val now = System.currentTimeMillis()
        val oldDue = now + 2 * 60_000L
        val newDue = now + 10 * 60_000L
        val row = message().copy(date = (oldDue / 1000L).toInt())
        val edited = row.copy(body = "revised human text", date = (newDue / 1000L).toInt())
        try {
            assertEquals(ScheduledQueueResult.QUEUED, context.queueScheduled(row) { })
            // Simulate death after Room committed the edit and before AlarmManager replaced
            // the old trigger. The old alarm still names this typed key.
            assertEquals(ScheduledQueueResult.POST_FAILED, context.queueScheduled(edited, row.key()) {
                error("synthetic crash before the new alarm is posted")
            })
            ScheduledVerdicts(context).use { assertTrue(it.alarmIssues().needsRearm(row.key())) }
            val rearmed = mutableListOf<Message>()
            val outcome = context.dispatchScheduledAlarm(row, { oldDue + 1000L }) { rearmed += it }
            assertTrue(outcome is DispatchOutcome.Rejected)
            assertEquals(listOf(edited), rearmed)
            assertEquals(edited, context.messagesDB.get(row.key()))
            ScheduledVerdicts(context).use {
                assertEquals("QUEUED", it.state(row.key()))
                assertFalse(it.alarmIssues().needsRearm(row.key()))
            }
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }

    @Test fun staleStartupSnapshotPostsTheCurrentEditedRow() {
        val now = System.currentTimeMillis()
        val row = message().copy(date = ((now + 600_000L) / 1000L).toInt())
        val edited = row.copy(body = "new staff wording", date = ((now + 120_000L) / 1000L).toInt())
        try {
            context.queueScheduled(row) { }
            context.queueScheduled(edited, row.key()) { }
            var posted: Message? = null
            assertTrue(context.rearmQueued(row) { posted = it })
            assertEquals(edited, posted)
            assertEquals(edited, context.messagesDB.get(row.key()))
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }

    @Test fun failedRepairOfEarlyOldAlarmLeavesEditedRowQueuedAndUnclaimed() {
        val now = System.currentTimeMillis()
        val row = message().copy(date = ((now + 60_000L) / 1000L).toInt())
        val edited = row.copy(date = ((now + 600_000L) / 1000L).toInt())
        try {
            context.queueScheduled(row) { }
            context.queueScheduled(edited, row.key()) { }
            val outcome = context.dispatchScheduledAlarm(row, { now + 61_000L }) {
                error("synthetic alarm permission loss")
            }
            assertTrue(outcome is DispatchOutcome.Rejected)
            assertTrue((outcome as DispatchOutcome.Rejected).reason.contains("could not be re-armed"))
            assertEquals(edited, context.messagesDB.get(row.key()))
            ScheduledVerdicts(context).use {
                assertEquals("QUEUED", it.state(row.key()))
                assertTrue(it.alarmIssues().needsRearm(row.key()))
            }
            assertTrue(context.scheduledStatus(row.key()).contains("Alarm not confirmed"))
            assertTrue(context.rearmQueued(row) { assertEquals(edited, it) })
            ScheduledVerdicts(context).use { assertFalse(it.alarmIssues().needsRearm(row.key())) }
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }

    @Test fun claimedUnknownEditCannotOverwriteOriginalOrPostAlarm() {
        val row = message()
        try {
            context.queueScheduled(row) { }
            ScheduledVerdicts(context).use { assertTrue(it.claim(row.key(), 1)); it.unknown(row.key()) }
            var posted = false
            assertEquals(ScheduledQueueResult.CLAIMED,
                context.queueScheduled(row.copy(body = "edited"), row.key()) { posted = true })
            assertFalse(posted)
            assertEquals(row, context.messagesDB.get(row.key()))
            assertTrue(context.dispatchScheduled(row) is DispatchOutcome.Rejected)
            assertEquals(row, context.messagesDB.get(row.key()))
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }
    @Test fun dispatchClaimsLatestPersistedSnapshotAndBlocksFutureEdits() {
        val row = message()
        try {
            context.queueScheduled(row) { }
            val edited = row.copy(body = "latest edit")
            assertEquals(ScheduledQueueResult.QUEUED, context.queueScheduled(edited, row.key()) { })
            ScheduledVerdicts(context).use { journal ->
                val claimed = journal.claimPrepared(row.key()) { context.messagesDB.get(row.key())?.let { it to 1 } }
                assertEquals("latest edit", claimed?.body)
                assertFalse(journal.editQueued(listOf(row.key())) { error("must not run") })
            }
        } finally {
            ScheduledVerdicts(context).use { it.alarmIssues().clear(row.key()) }
            context.messagesDB.delete(row.key())
        }
    }
}
