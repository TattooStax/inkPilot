package org.fossify.messages.messaging

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.AlarmManagerCompat
import org.fossify.messages.helpers.SCHEDULED_MESSAGE_ID
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.models.Message
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.receivers.ScheduledMessageReceiver

/**
 * All things related to scheduled messages are here.
 */

fun Context.getScheduleSendPendingIntent(message: Message): PendingIntent {
    val intent = scheduledAlarmIntent(message.key(), message.threadId)

    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getBroadcast(this, 0, intent, flags)
}

fun Context.scheduleMessage(message: Message) {
    rearmQueued(message) { postScheduledAlarm(it) }
}

/** Re-read inside the editor's journal lock; never post a stale startup snapshot.
 * The post callback must use the raw AlarmManager operation, not open this journal. */
internal fun Context.rearmQueued(snapshot: Message, post: (Message) -> Unit): Boolean =
    ScheduledVerdicts(this).use { journal ->
        var posted = false
        val queued = journal.editQueued(listOf(snapshot.key())) {
            messagesDB.get(snapshot.key())?.let { current ->
                posted = runCatching { post(current) }.onSuccess {
                    journal.alarmIssues().clear(current.key())
                }.onFailure {
                    journal.alarmIssues().mark(current.key())
                }.isSuccess
            }
        }
        queued && posted
    }

/** Caller already holds the queued journal claim lock while repairing an early, stale alarm. */
internal fun Context.postScheduledAlarm(message: Message) {
    val pendingIntent = getScheduleSendPendingIntent(message)
    val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
    AlarmManagerCompat.setExactAndAllowWhileIdle(alarmManager, AlarmManager.RTC_WAKEUP,
        message.millis(), pendingIntent)
}

fun Context.cancelScheduleSendPendingIntent(key: MessageKey) {
    val intent = Intent(this, ScheduledMessageReceiver::class.java)
    intent.data = Uri.parse(key.alarmIdentity())
    val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    PendingIntent.getBroadcast(this, 0, intent, flags)?.cancel()
}

internal fun Context.scheduledAlarmIntent(key: MessageKey, threadId: Long) =
    Intent(this, ScheduledMessageReceiver::class.java).apply {
        data = Uri.parse(key.alarmIdentity())
        putExtra(THREAD_ID, threadId)
        putExtra(SCHEDULED_MESSAGE_ID, key.id)
    }
