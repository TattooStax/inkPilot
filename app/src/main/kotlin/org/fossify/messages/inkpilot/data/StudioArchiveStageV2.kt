package org.fossify.messages.inkpilot.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Exercises a verified v7 archive against a disposable, in-memory production schema.
 * Raw operational history stays inert; no live DB, original file, role or provider is written.
 */
internal object StudioArchiveStageV2 {
    data class Report(
        val verified: StudioArchiveVerifierV2.DryRunReport,
        val importedRows: Map<String, Long>,
        val originalDigests: Map<String, String>,
        val heldDrafts: Long,
        val sendClaims: Long,
        val unresolvedAttention: Long,
        val providerBoundEvents: Long,
        val providerBoundImageLinks: Long,
        val heldProposals: Long,
        val checkpointProviderId: Long,
    )

    private const val MAX_ORIGINAL_BYTES = 32L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 16 * 1024 * 1024

    fun rehearse(context: Context, input: InputStream, passphrase: CharArray,
                 beforeInsert: (String) -> Unit = {}): Report =
        StudioArchiveVerifierV2.withVerifiedArchive(context, input, passphrase) { verified, zipInput ->
            val shape = StudioArchiveSchema.expected(context)
            val db = StudioArchiveSchema.freshInMemoryDatabase(context)
            val originals = linkedMapOf<String, ByteArray>()
            try {
                db.setForeignKeyConstraintsEnabled(false)
                db.beginTransaction()
                try {
                    shape.columns.keys.forEach { db.delete(it, null, null) }
                    db.delete("sqlite_sequence", null, null)
                    importZip(db, shape, zipInput, originals, beforeInsert)
                    restoreSequences(db, verified, shape)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                verifyDatabase(db, verified, shape, originals)
                Report(
                    verified, shape.columns.keys.associateWith { count(db, it) },
                    originals.mapValues { (_, bytes) -> sha256(bytes) },
                    count(db, "held_drafts", "state IN ('HELD','SENDING')"),
                    count(db, "send_claims"),
                    count(db, "staff_attention", "resolved_at IS NULL"),
                    count(db, "inbound_events"),
                    count(db, "image_links", "source_id IS NOT NULL OR thread_id IS NOT NULL"),
                    count(db, "action_proposals", "state = 'HELD'"),
                    checkpoint(db),
                )
            } finally {
                originals.values.forEach { it.fill(0) }
                db.close()
            }
        }

    private fun importZip(db: SQLiteDatabase, shape: StudioArchiveSchema.Shape, input: InputStream,
                          originals: MutableMap<String, ByteArray>, beforeInsert: (String) -> Unit) {
        var originalBytes = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (name.startsWith("studio/tables/")) {
                    insertTableEntry(db, shape, zip, name, beforeInsert)
                } else if (name.startsWith("studio/images/")) {
                    originalBytes = stageOriginal(zip, name, originals, originalBytes)
                }
                zip.closeEntry()
            }
        }
    }

    private fun insertTableEntry(db: SQLiteDatabase, shape: StudioArchiveSchema.Shape,
                                 zip: ZipInputStream, name: String, beforeInsert: (String) -> Unit) {
        val table = name.removePrefix("studio/tables/").removeSuffix(".jsonl")
        if (table == StudioArchiveSchema.PLATFORM_TABLE) return
        val columns = requireNotNull(shape.columns[table]) { "Untrusted Studio table." }
        beforeInsert(table)
        val rows = zip.readBytes()
        try {
            insertRows(db, table, columns, rows)
        } finally {
            rows.fill(0)
        }
    }

    private fun stageOriginal(zip: ZipInputStream, name: String, originals: MutableMap<String, ByteArray>,
                              currentBytes: Long): Long {
        val filename = name.removePrefix("studio/images/")
        val bytes = zip.readBytes()
        var retained = false
        try {
            val total = currentBytes + bytes.size
            require(bytes.size <= MAX_ENTRY_BYTES && total <= MAX_ORIGINAL_BYTES) {
                "Staged originals exceed memory limit."
            }
            require(filename !in originals) { "Duplicate staged original." }
            originals[filename] = bytes
            retained = true
            return total
        } finally {
            if (!retained) bytes.fill(0)
        }
    }

    private fun insertRows(db: SQLiteDatabase, table: String, columns: List<String>, bytes: ByteArray) {
        require(bytes.size <= MAX_ENTRY_BYTES) { "Studio table exceeds memory limit." }
        if (bytes.isEmpty()) return
        val text = bytes.toString(Charsets.UTF_8)
        require(text.endsWith("\n")) { "Incomplete Studio row." }
        text.dropLast(1).lineSequence().forEach { line ->
            val values = StudioArchiveRowCodec.decode(JSONArray(line), columns)
            val rowId = db.insertOrThrow(table, null, values)
            StudioArchiveRowCodec.assertInserted(db, table, columns, rowId, values)
        }
    }

    private fun restoreSequences(db: SQLiteDatabase, verified: StudioArchiveVerifierV2.DryRunReport,
                                 shape: StudioArchiveSchema.Shape) {
        val generated = sequences(db)
        shape.autoincrement.forEach { table ->
            val value = verified.sequences[table]
            val inserted = generated[table] ?: 0L
            require(value != null || inserted == 0L) { "Missing AUTOINCREMENT sequence." }
            if (value != null) {
                require(value >= inserted) { "AUTOINCREMENT sequence precedes a retained row." }
                db.delete("sqlite_sequence", "name=?", arrayOf(table))
                db.execSQL("INSERT INTO sqlite_sequence(name,seq) VALUES(?,?)", arrayOf<Any>(table, value))
            }
        }
        require(sequences(db) == verified.sequences) { "Staged AUTOINCREMENT sequence differs." }
    }

    private fun verifyDatabase(db: SQLiteDatabase, verified: StudioArchiveVerifierV2.DryRunReport,
                               shape: StudioArchiveSchema.Shape, originals: Map<String, ByteArray>) {
        db.rawQuery("PRAGMA integrity_check", null).use {
            require(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) {
                "Staged Studio database integrity failed."
            }
        }
        db.rawQuery("PRAGMA foreign_key_check", null).use {
            require(!it.moveToFirst()) { "Staged Studio foreign key failed." }
        }
        shape.columns.keys.forEach { table ->
            require(count(db, table) == verified.tableRows[table]) { "Staged table row count differs." }
        }
        val filenames = db.rawQuery("SELECT filename FROM studio_images", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        require(filenames == originals.keys) { "Staged original set differs from image records." }
        db.rawQuery(
            "SELECT i.filename,s.byte_count FROM image_original_sources s " +
                "JOIN studio_images i ON i.id=s.image_id", null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                require(originals.getValue(cursor.getString(0)).size.toLong() == cursor.getLong(1)) {
                    "Staged original source length differs."
                }
            }
        }
    }

    private fun count(db: SQLiteDatabase, table: String, filter: String? = null): Long =
        db.rawQuery("SELECT COUNT(*) FROM \"" + table + "\"" + (filter?.let { " WHERE " + it } ?: ""), null)
            .use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }

    private fun checkpoint(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT provider_id FROM intake_checkpoint WHERE id=1", null).use {
            require(it.moveToFirst()) { "Missing intake checkpoint." }
            it.getLong(0)
        }

    private fun sequences(db: SQLiteDatabase): Map<String, Long> =
        db.rawQuery("SELECT name,seq FROM sqlite_sequence ORDER BY name", null).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getLong(1)) }
        }
}

private const val HEX_MASK = 0xff

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it.toInt() and HEX_MASK)
    }
