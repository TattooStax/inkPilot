package org.fossify.messages.inkpilot.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONArray

/** Typed JSONL cell decoder plus exact SQLite affinity readback for the disposable stage. */
internal object StudioArchiveRowCodec {
    fun decode(row: JSONArray, columns: List<String>): ContentValues {
        require(row.length() == columns.size) { "Studio row width differs." }
        return ContentValues(columns.size).apply {
            columns.forEachIndexed { index, column -> putCell(this, column, row, index) }
        }
    }

    fun assertInserted(db: SQLiteDatabase, table: String, columns: List<String>,
                       rowId: Long, expected: ContentValues) {
        db.rawQuery("SELECT * FROM \"" + table + "\" WHERE rowid=?", arrayOf(rowId.toString())).use { cursor ->
            require(cursor.moveToFirst()) { "Staged Studio row missing after insert." }
            require(cursor.columnNames.toList() == columns) { "Staged Studio columns differ." }
            columns.forEachIndexed { index, column ->
                require(sameValue(cursor, index, expected.get(column))) { "Staged Studio typed value differs." }
            }
            require(!cursor.moveToNext()) { "Duplicate staged Studio row." }
        }
    }

    private fun putCell(values: ContentValues, column: String, row: JSONArray, index: Int) {
        if (row.isNull(index)) {
            values.putNull(column)
            return
        }
        val cell = row.getJSONObject(index)
        require(cell.length() == 2 && !cell.isNull("value")) { "Invalid typed Studio value." }
        val value = cell.getString("value")
        when (cell.getString("type")) {
            "integer" -> values.put(column, value.toLong())
            "real" -> values.put(column, value.toDouble().also {
                require(it.isFinite()) { "Invalid Studio real value." }
            })
            "text" -> values.put(column, value)
            "base64" -> {
                val bytes = Base64.decode(value, Base64.NO_WRAP)
                require(Base64.encodeToString(bytes, Base64.NO_WRAP) == value) {
                    "Invalid Studio binary encoding."
                }
                values.put(column, bytes)
            }
            else -> error("Unsupported Studio value type.")
        }
    }

    private fun sameValue(cursor: Cursor, index: Int, expected: Any?): Boolean = when (expected) {
        null -> cursor.isNull(index)
        is Long -> cursor.getType(index) == Cursor.FIELD_TYPE_INTEGER && cursor.getLong(index) == expected
        is Double -> cursor.getType(index) == Cursor.FIELD_TYPE_FLOAT && cursor.getDouble(index) == expected
        is String -> cursor.getType(index) == Cursor.FIELD_TYPE_STRING && cursor.getString(index) == expected
        is ByteArray -> cursor.getType(index) == Cursor.FIELD_TYPE_BLOB &&
            cursor.getBlob(index).contentEquals(expected)
        else -> false
    }
}
