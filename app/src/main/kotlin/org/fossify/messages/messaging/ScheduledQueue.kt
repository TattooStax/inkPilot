package org.fossify.messages.messaging

import android.content.Context
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.models.Message

enum class ScheduledQueueResult { QUEUED, POST_FAILED, CLAIMED }

/** The persisted row is recoverable even when posting the alarm throws or the process dies. */
internal fun persistThenPost(persist: () -> Boolean, post: () -> Unit): ScheduledQueueResult {
    if (!persist()) return ScheduledQueueResult.CLAIMED
    return try { post(); ScheduledQueueResult.QUEUED } catch (_: Exception) { ScheduledQueueResult.POST_FAILED }
}

fun Context.queueScheduled(message: Message, previousKey: MessageKey? = null,
    post: (Message) -> Unit = { postScheduledAlarm(it) }): ScheduledQueueResult =
    ScheduledVerdicts(this).use { journal ->
        var result = ScheduledQueueResult.CLAIMED
        // Keep the Room replacement and AlarmManager post serialized with timer claims
        // and startup re-arms for this key. Neither side effect is atomic with this DB:
        // a process crash still leaves the Room row for startup/old-alarm recovery.
        val editable = journal.editQueued(listOfNotNull(previousKey, message.key())) {
            result = persistThenPost(persist = {
                messagesDB.replaceScheduled(message, previousKey)
                true
            }, post = {
                post(message)
                if (previousKey != null && previousKey != message.key())
                    runCatching { cancelScheduleSendPendingIntent(previousKey) }
            })
            if (result == ScheduledQueueResult.POST_FAILED) journal.alarmIssues().mark(message.key())
            else journal.alarmIssues().clear(message.key())
            if (previousKey != null && previousKey != message.key()) journal.alarmIssues().clear(previousKey)
        }
        if (editable) result else ScheduledQueueResult.CLAIMED
    }

fun Context.scheduledStatus(key: MessageKey): String = ScheduledVerdicts(this).use { journal ->
    when (journal.state(key)) {
        "QUEUED" -> if (journal.alarmIssues().needsRearm(key))
            "Alarm not confirmed. Open this scheduled message to review or change its time."
            else "Scheduled. Edit, send now, or cancel."
        "FAILED" -> "Carrier rejected all parts. Review the conversation before composing again."
        "CONFIRMED" -> "Carrier confirmed all parts."
        else -> "Send status unknown or pending. Check the conversation; do not resend automatically."
    }
}

/** Thread IDs can migrate; the immutable typed row identity remains authoritative. */
internal fun Context.resolveScheduledAlarm(intent: android.content.Intent): Message? {
    val key = intent.scheduledKey() ?: return null // Raw-ID legacy alarms still fail closed.
    return messagesDB.get(key)
}
