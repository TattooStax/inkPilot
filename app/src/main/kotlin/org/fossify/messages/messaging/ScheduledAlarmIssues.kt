package org.fossify.messages.messaging

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** AlarmManager posts cannot commit atomically with Room. Retain reported failures
 * separately from the carrier verdict so queued rows warn staff until a repost succeeds. */
internal class ScheduledAlarmIssues(private val db: SQLiteDatabase) {
    companion object {
        fun create(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE alarm_needs_rearm (identity TEXT PRIMARY KEY)")
        }
    }

    fun mark(key: MessageKey) {
        check(db.insertWithOnConflict("alarm_needs_rearm", null, ContentValues().apply {
            put("identity", key.alarmIdentity())
        }, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "Could not retain alarm repair notice" }
    }

    fun clear(key: MessageKey) {
        db.delete("alarm_needs_rearm", "identity = ?", arrayOf(key.alarmIdentity()))
    }

    fun needsRearm(key: MessageKey): Boolean = db.rawQuery(
        "SELECT 1 FROM alarm_needs_rearm WHERE identity = ?", arrayOf(key.alarmIdentity())
    ).use { it.moveToFirst() }
}
