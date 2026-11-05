package org.fossify.messages.inkpilot.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

/**
 * Read-only inspection of an encrypted Studio-only archive. The authenticated ZIP is staged
 * in bounded memory, never written to a document or the live database. This is not a restore.
 */
internal object StudioArchiveVerifierV2 {
    data class DryRunReport(
        val schemaVersion: Int,
        val tableRows: Map<String, Long>,
        val originals: Int,
        val snapshotBytes: Long,
        val sequences: Map<String, Long>,
    )

    private data class Observed(val bytes: Long, val sha256: String, val rows: Long?, val width: Int?)
    private val tableName = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val originalName = Regex("[A-Za-z0-9._-]+")
    private val digestPattern = Regex("[0-9a-f]{64}")
    private const val FORMAT = "inkpilot-studio-export-v2"
    private const val SCOPE = "Studio database rows and retained reference originals only"
    private const val MAX_ARCHIVE_BYTES = 32 * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024
    private const val MAX_DECOMPRESSED_BYTES = 64L * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 1024 * 1024
    private const val MAX_ROW_BYTES = 8 * 1024 * 1024
    private const val MAX_ENTRIES = 256
    private const val MAX_COLUMNS = 256
    private const val COPY_BUFFER_BYTES = 32 * 1024
    private const val HEX_MASK = 0xff

    fun dryRun(context: Context, input: InputStream, passphrase: CharArray): DryRunReport =
        withVerifiedArchive(context, input, passphrase) { report, _ -> report }

    /** The caller may read authenticated ZIP bytes only while this callback is active. */
    fun <T> withVerifiedArchive(context: Context, input: InputStream, passphrase: CharArray,
                                consume: (DryRunReport, InputStream) -> T): T {
        val expected = StudioArchiveSchema.expected(context)
        val stage = WipingBuffer()
        try {
            StudioArchiveCipherV2.open(input, passphrase) { bytes, length ->
                require(stage.size().toLong() + length <= MAX_ARCHIVE_BYTES) { "Archive exceeds dry-run limit." }
                stage.write(bytes, 0, length)
            }
            val report = inspect(stage.bytes(), stage.size(), expected)
            return consume(report, ByteArrayInputStream(stage.bytes(), 0, stage.size()))
        } finally {
            stage.wipe()
        }
    }

    private data class ReadEntry(val observed: Observed, val crc: Long, val manifest: JSONObject?)

    private fun inspect(zipBytes: ByteArray, zipLength: Int,
                        expected: StudioArchiveSchema.Shape): DryRunReport {
        require(zipLength > 0) { "Incomplete ZIP." }
        val observed = linkedMapOf<String, Observed>()
        val directoryEntries = linkedMapOf<String, Pair<Long, Long>>()
        var manifest: JSONObject? = null
        var decompressed = 0L
        ZipInputStream(ByteArrayInputStream(zipBytes, 0, zipLength)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(manifest == null) { "Manifest must be the final ZIP entry." }
                require(!entry.isDirectory && observed.size < MAX_ENTRIES) { "Invalid ZIP entry." }
                val name = entry.name
                require(name == "manifest.json" || validDataName(name)) { "Unsafe or unknown ZIP path." }
                require(name !in observed) { "Duplicate ZIP entry." }
                val read = readEntry(zip, name, MAX_DECOMPRESSED_BYTES - decompressed)
                decompressed += read.observed.bytes
                directoryEntries[name] = read.observed.bytes to read.crc
                if (read.manifest != null) manifest = read.manifest else observed[name] = read.observed
                zip.closeEntry()
            }
        }
        StudioZipDirectoryV2.verify(zipBytes, zipLength, directoryEntries)
        return verifyManifest(requireNotNull(manifest) { "Missing ZIP manifest." }, observed, decompressed,
            expected)
    }

    private fun readEntry(zip: ZipInputStream, name: String, remaining: Long): ReadEntry {
        val digest = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        val rowCounter = if (name.startsWith("studio/tables/")) RowCounter() else null
        val manifestBytes = if (name == "manifest.json") ByteArrayOutputStream() else null
        val limit = if (manifestBytes != null) MAX_MANIFEST_BYTES.toLong() else MAX_ENTRY_BYTES
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var length = 0L
        while (true) {
            val count = zip.read(buffer)
            if (count < 0) break
            length += count
            require(length <= limit && length <= remaining) { "ZIP entry exceeds dry-run limit." }
            digest.update(buffer, 0, count)
            crc.update(buffer, 0, count)
            rowCounter?.accept(buffer, count)
            manifestBytes?.write(buffer, 0, count)
        }
        rowCounter?.finish()
        val entry = Observed(length, digest.digest().hex(), rowCounter?.rows, rowCounter?.width)
        val manifest = manifestBytes?.let { JSONObject(it.toString(Charsets.UTF_8.name())) }
        return ReadEntry(entry, crc.value, manifest)
    }

    private fun verifyManifest(manifest: JSONObject, observed: Map<String, Observed>, bytes: Long,
                               expected: StudioArchiveSchema.Shape): DryRunReport {
        require(manifest.getString("format") == FORMAT && !manifest.getBoolean("plaintext") &&
            manifest.getString("scope") == SCOPE) { "Unsupported Studio archive scope." }
        val schema = manifest.getInt("studioSchemaVersion")
        require(schema == StudioArchiveSchema.VERSION) { "Unsupported Studio schema; v7 required." }
        val declared = manifest.getJSONArray("entries")
        require(declared.length() == observed.size) { "Manifest entry count differs." }
        val names = mutableSetOf<String>()
        var originals = 0
        for (i in 0 until declared.length()) {
            val item = declared.getJSONObject(i)
            val name = item.getString("name")
            require(names.add(name) && validDataName(name)) { "Duplicate or unsafe manifest path." }
            val actual = requireNotNull(observed[name]) { "Manifest references a missing entry." }
            val hash = item.getString("sha256")
            require(hash.matches(digestPattern) && actual.sha256 == hash &&
                item.getLong("bytes") == actual.bytes) { "Manifest entry digest or length differs." }
            if (name.startsWith("studio/tables/")) {
                require(item.getLong("rows") == actual.rows) { "Manifest table row count differs." }
            } else {
                require(!item.has("rows")) { "Image has table row count." }
                originals++
            }
        }
        require(manifest.getInt("originalCount") == originals) { "Original count differs." }
        val tableRows = verifyTables(manifest.getJSONArray("tables"), observed, names, expected)
        val sequences = verifySequences(manifest.getJSONArray("sequences"), expected)
        return DryRunReport(schema, tableRows, originals, bytes, sequences)
    }

    private fun verifyTables(tables: JSONArray, observed: Map<String, Observed>,
                             entries: Set<String>, expected: StudioArchiveSchema.Shape): Map<String, Long> {
        val rows = linkedMapOf<String, Long>()
        for (i in 0 until tables.length()) {
            val table = tables.getJSONObject(i)
            val name = table.getString("name")
            require(name.matches(tableName) && !rows.containsKey(name)) { "Invalid table name." }
            val path = "studio/tables/" + name + ".jsonl"
            require(table.getString("entry") == path && path in entries) { "Table entry differs." }
            require(table.getString("sql").isNotBlank() && table.getString("sql").length <= MAX_MANIFEST_BYTES) {
                "Invalid table schema description."
            }
            val columns = table.getJSONArray("columns")
            require(columns.length() in 1..MAX_COLUMNS && uniqueColumns(columns)) { "Invalid table columns." }
            val namesInOrder = (0 until columns.length()).map(columns::getString)
            if (name == StudioArchiveSchema.PLATFORM_TABLE) {
                require(StudioArchiveSchema.isPlatformTable(name, namesInOrder)) { "Invalid platform table." }
            } else {
                require(expected.columns[name] == namesInOrder) { "Studio table schema differs." }
            }
            val actual = requireNotNull(observed[path])
            require(actual.width == null || actual.width == columns.length()) { "Table row width differs." }
            rows[name] = requireNotNull(actual.rows)
        }
        require(rows.size == observed.keys.count { it.startsWith("studio/tables/") }) {
            "Unlisted Studio table."
        }
        val businessTables = rows.keys.filterNot { it == StudioArchiveSchema.PLATFORM_TABLE }.toSet()
        require(businessTables == expected.columns.keys) { "Studio table inventory differs." }
        return rows
    }

    private fun verifySequences(declared: JSONArray, expected: StudioArchiveSchema.Shape): Map<String, Long> {
        val sequences = linkedMapOf<String, Long>()
        for (i in 0 until declared.length()) {
            val row = declared.getJSONObject(i)
            val table = row.getString("table")
            val value = row.getString("seq").toLong()
            require(table in expected.autoincrement && !sequences.containsKey(table) && value >= 0) {
                "Invalid AUTOINCREMENT sequence."
            }
            sequences[table] = value
        }
        return sequences
    }

    private fun validDataName(name: String): Boolean {
        val table = name.removePrefix("studio/tables/")
        if (table != name) return table.endsWith(".jsonl") &&
            table.removeSuffix(".jsonl").matches(tableName)
        val image = name.removePrefix("studio/images/")
        return image != name && image.matches(originalName) && image != "." && image != ".."
    }

    private fun uniqueColumns(columns: JSONArray): Boolean {
        val names = mutableSetOf<String>()
        for (i in 0 until columns.length()) {
            val name = columns.getString(i)
            if (!name.matches(tableName) || !names.add(name)) return false
        }
        return true
    }

    private class RowCounter {
        private val line = ByteArrayOutputStream()
        var rows = 0L
            private set
        var width: Int? = null
            private set

        fun accept(bytes: ByteArray, count: Int) {
            for (i in 0 until count) {
                if (bytes[i] == '\n'.code.toByte()) {
                    require(line.size() > 0) { "Empty Studio row." }
                    val row = JSONArray(line.toString(Charsets.UTF_8.name()))
                    require(width == null || width == row.length()) { "Inconsistent Studio row width." }
                    width = row.length()
                    rows++
                    line.reset()
                } else {
                    require(line.size() < MAX_ROW_BYTES) { "Studio row exceeds dry-run limit." }
                    line.write(bytes[i].toInt())
                }
            }
        }

        fun finish() = require(line.size() == 0) { "Incomplete Studio row." }
    }

    private class WipingBuffer : ByteArrayOutputStream() {
        fun bytes(): ByteArray = buf
        fun wipe() {
            buf.fill(0)
            reset()
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and HEX_MASK) }
}
