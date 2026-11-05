package org.fossify.messages.inkpilot.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase

/**
 * Fresh production Studio table/column inventory. The archive's SQL is never trusted or run.
 * sqlite_sequence is SQLite-owned, and android_metadata is an optional platform locale table.
 */
internal object StudioArchiveSchema {
    const val VERSION = 7
    const val PLATFORM_TABLE = "android_metadata"
    private val platformColumns = listOf("locale")

    data class Shape(val columns: Map<String, List<String>>, val autoincrement: Set<String>)

    fun freshInMemoryDatabase(context: Context): SQLiteDatabase {
        val helper = StudioDatabase(context, "unused-schema-contract.db")
        val db = SQLiteDatabase.create(null)
        var initialized = false
        try {
            helper.onCreate(db)
            helper.onOpen(db)
            db.version = VERSION
            initialized = true
            return db
        } finally {
            if (!initialized) db.close()
            helper.close()
        }
    }

    fun expected(context: Context): Shape {
        val db = freshInMemoryDatabase(context)
        return try {
            val auto = mutableSetOf<String>()
            val columns = db.rawQuery(
                "SELECT name, sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name != 'android_metadata' ORDER BY name",
                null,
            ).use { tables ->
                buildMap {
                    while (tables.moveToNext()) {
                        val name = tables.getString(0)
                        if (tables.getString(1).contains("AUTOINCREMENT", ignoreCase = true)) auto += name
                        val ordered = db.rawQuery("PRAGMA table_info(\"" + name + "\")", null).use { info ->
                            buildList { while (info.moveToNext()) add(info.getString(1)) }
                        }
                        put(name, ordered)
                    }
                }
            }
            Shape(columns, auto)
        } finally {
            db.close()
        }
    }

    fun isPlatformTable(name: String, columns: List<String>): Boolean =
        name == PLATFORM_TABLE && columns == platformColumns
}
