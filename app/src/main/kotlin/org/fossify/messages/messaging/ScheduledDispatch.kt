package org.fossify.messages.messaging

import android.content.Context
import org.fossify.messages.extensions.getAddresses
import org.fossify.messages.extensions.messagingUtils
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.helpers.SmsRole
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.models.Message
import org.fossify.messages.models.Attachment
import org.fossify.messages.inkpilot.runtime.AgentSettings

/** Manual "send now" claims the current row regardless of its scheduled date. */
fun Context.dispatchScheduled(snapshot: Message): DispatchOutcome =
    dispatchScheduledPrepared(snapshot, requireDue = false, nowMillis = { 0L }) {}

/** An old alarm from an edited row can fire before the new due time. Re-arm under the
 * same journal transaction that serializes edits and dispatch claims. */
internal fun Context.dispatchScheduledAlarm(snapshot: Message, nowMillis: () -> Long = { System.currentTimeMillis() },
    rearm: (Message) -> Unit = { postScheduledAlarm(it) }): DispatchOutcome =
    dispatchScheduledPrepared(snapshot, requireDue = true, nowMillis = nowMillis, rearm = rearm)

private fun Context.dispatchScheduledPrepared(snapshot: Message, requireDue: Boolean, nowMillis: () -> Long,
    rearm: (Message) -> Unit): DispatchOutcome {
    val key = snapshot.key()
    ScheduledVerdicts(this).use { journal ->
        var rejection = "This send is already claimed. Check the conversation before sending again."
        var rearmFailed = false
        val message = journal.claimPrepared(key) {
            val current = messagesDB.get(key) ?: return@claimPrepared null
            if (requireDue && current.millis() > nowMillis()) {
                rearmFailed = !repairFutureAlarm(current, key, journal, rearm)
                rejection = if (rearmFailed)
                    "The edited alarm could not be re-armed. Open the scheduled message to review it."
                    else "This scheduled message is not due yet."
                return@claimPrepared null
            }
            val addresses = current.participants.getAddresses().distinct()
            val attachments = current.attachment?.attachments.orEmpty()
            val problem = scheduledDispatchProblem(current, addresses.size, attachments)
            if (problem != null) {
                rejection = problem
                return@claimPrepared null
            }
            val parts = if (current.isMMS) maxOf(1, attachments.size)
                else getSmsManager(current.subscriptionId).divideMessage(current.body).size * addresses.size
            current to parts
        } ?: run {
            if (rearmFailed) runCatching { AgentSettings(this).recordStatus(rejection) }
            return DispatchOutcome.Rejected(rejection)
        }
        val attachments = message.attachment?.attachments.orEmpty()
        val addresses = message.participants.getAddresses().distinct()
        val settings = getSendMessageSettings().apply { subscriptionId = message.subscriptionId }
        try {
            if (message.isMMS) {
                if (attachments.isEmpty()) {
                    messagingUtils.sendMmsMessage(message.body, addresses, null, settings, scheduledCallback = ScheduledCallback(key))
                } else attachments.forEachIndexed { index, attachment ->
                    messagingUtils.sendMmsMessage(if (index == attachments.lastIndex) message.body else "", addresses,
                        attachment, settings, scheduledCallback = ScheduledCallback(key, index))
                }
            } else {
                val parts = getSmsManager(message.subscriptionId).divideMessage(message.body).size
                addresses.forEachIndexed { index, address ->
                    messagingUtils.sendSmsMessage(message.body, setOf(address), message.subscriptionId,
                        settings.deliveryReports, scheduledCallback = ScheduledCallback(key, index * parts))
                }
            }
        } catch (_: Exception) {
            journal.unknown(key)
            return DispatchOutcome.Unknown(key.alarmIdentity())
        }
    }
    refreshMessages()
    return DispatchOutcome.Accepted()
}

/** Posting happens while the journal's queued transaction excludes an overlapping edit. */
private fun repairFutureAlarm(current: Message, key: MessageKey, journal: ScheduledVerdicts,
    rearm: (Message) -> Unit): Boolean = runCatching { rearm(current) }.fold(
    onSuccess = {
        journal.alarmIssues().clear(key)
        true
    },
    onFailure = {
        journal.alarmIssues().mark(key)
        false
    },
)

private fun Context.scheduledDispatchProblem(current: Message, recipientCount: Int,
    attachments: List<Attachment>): String? {
    if (!current.isMMS && recipientCount != 1) return SMS_GROUP_REFUSAL
    return scheduledPreflight(current.subscriptionId, recipientCount > 0, SmsRole.isHeld(this)) {
        attachments.all { attachment -> runCatching {
            contentResolver.openInputStream(attachment.getUri())?.use { it.read(); true } == true
        }.getOrDefault(false) }
    }
}
