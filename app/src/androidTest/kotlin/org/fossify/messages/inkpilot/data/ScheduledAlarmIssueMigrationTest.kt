package org.fossify.messages.inkpilot.data

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.fossify.messages.messaging.MessageKey
import org.fossify.messages.messaging.MessageOrigin
import org.fossify.messages.messaging.ScheduledVerdicts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A shipped v1 verdict journal keeps its claims when the alarm issue table is added. */
@RunWith(AndroidJUnit4::class)
class ScheduledAlarmIssueMigrationTest {
    @Test fun v1JournalUpgradesAndAlarmIssueSurvivesReopen() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "scheduled-alarm-upgrade-" + System.nanoTime() + ".db"
        val key = MessageKey(MessageOrigin.SCHEDULED_SMS, 42L)
        try {
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
                db.execSQL("CREATE TABLE claims (identity TEXT PRIMARY KEY, state TEXT NOT NULL, parts INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE parts (identity TEXT NOT NULL, part INTEGER NOT NULL, outcome INTEGER NOT NULL, PRIMARY KEY(identity, part))")
                db.version = 1
            }
            ScheduledVerdicts(context, name).use { journal ->
                assertFalse(journal.alarmIssues().needsRearm(key))
                journal.alarmIssues().mark(key)
                assertTrue(journal.alarmIssues().needsRearm(key))
                assertTrue(journal.claim(key, 1))
            }
            ScheduledVerdicts(context, name).use { journal ->
                assertTrue(journal.alarmIssues().needsRearm(key))
                assertFalse(journal.claim(key, 1))
                journal.alarmIssues().clear(key)
                assertFalse(journal.alarmIssues().needsRearm(key))
            }
        } finally { context.deleteDatabase(name) }
    }
}
