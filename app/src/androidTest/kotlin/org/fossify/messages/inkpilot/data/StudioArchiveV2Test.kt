package org.fossify.messages.inkpilot.data

import android.os.Build
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.fossify.messages.inkpilot.studio.StudioAlbumStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class StudioArchiveV2Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "archive-v2-" + UUID.randomUUID() + ".db"
    private val originalName = "synthetic-" + UUID.randomUUID() + ".image"
    private val original get() = File(context.filesDir, "studio-images/" + originalName)
    private val passphrase = "synthetic-archive-secret".toCharArray()

    @Before fun emulatorOnly() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Disposable emulator only." }
    }

    @After fun cleanup() {
        original.delete()
        context.deleteDatabase(dbName)
    }

    @Test fun encryptedSnapshotDryRunReportsAllRowsAndRetainedOriginal() {
        val bytes = encryptedFixture()
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("Synthetic Archive Client"))
        val report = StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(bytes), passphrase)
        assertEquals(7, report.schemaVersion)
        assertTrue(report.tableRows.containsKey("staff_attention"))
        assertEquals(1, report.originals)
        assertTrue(report.tableRows.getValue("studio_contacts") >= 1)
        assertTrue(report.tableRows.getValue("studio_images") >= 1)
        assertTrue(report.snapshotBytes > 0)
        assertTrue(report.sequences.getValue("studio_albums") >
            report.tableRows.getValue("studio_albums"))
    }

    @Test fun upgradedLegacyDatabaseMatchesFreshV7TableShape() {
        val legacyName = "archive-migrated-" + UUID.randomUUID() + ".db"
        try {
            StudioV1Fixture(context, legacyName).use { it.writableDatabase }
            StudioRepository(context, legacyName).use { repository ->
                assertEquals(7, repository.database.version)
                val output = ByteArrayOutputStream()
                StudioArchiveExporter(context, repository).exportEncrypted(output, passphrase) { true }
                val report = StudioArchiveVerifierV2.dryRun(
                    context, ByteArrayInputStream(output.toByteArray()), passphrase,
                )
                assertEquals(7, report.schemaVersion)
                assertTrue(report.tableRows.containsKey("staff_attention"))
            }
        } finally {
            context.deleteDatabase(legacyName)
        }
    }

    @Test fun stagedImportReconstructsRowsAndOriginalWithoutCreatingAProfileFile() {
        val bytes = encryptedFixture()
        val databases = context.databaseList().toSet()
        val originalBytes = original.readBytes()
        val stage = StudioArchiveStageV2.rehearse(context, ByteArrayInputStream(bytes), passphrase)
        assertEquals(stage.verified.tableRows["studio_contacts"], stage.importedRows["studio_contacts"])
        assertEquals(1, stage.originalDigests.size)
        assertTrue(stage.originalDigests.containsKey(originalName))
        assertArrayEquals(originalBytes, original.readBytes())
        assertEquals(databases, context.databaseList().toSet())
    }

    @Test fun stagedOperationalHistoryStaysInertAndIsReported() {
        val repository = StudioRepository(context, dbName)
        try {
            val contact = repository.upsertContact("+15550005555", "Synthetic Reconciliation")
            val db = repository.database
            db.execSQL("INSERT INTO inbound_events VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any>("event-stage", "42", contact.id, contact.number, "Synthetic request", 1000L, 1, 0))
            db.execSQL("INSERT INTO held_drafts VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>("draft-stage", "event-stage", "CUSTOMER_SERVICE_REPLY", "42", contact.id,
                    contact.number, 0, "Synthetic reply", "UNKNOWN", 1000L))
            db.execSQL("INSERT INTO send_claims(draft_id,body,subscription_id,claimed_at) VALUES(?,?,?,?)",
                arrayOf<Any>("draft-stage", "Synthetic reply", 1, 1001L))
            db.execSQL("INSERT INTO staff_attention(event_id,source_revision,reason) VALUES(?,?,?)",
                arrayOf<Any>("event-stage", 0, "Synthetic staff task"))
            val output = ByteArrayOutputStream()
            StudioArchiveExporter(context, repository).exportEncrypted(output, passphrase) { true }
            val stage = StudioArchiveStageV2.rehearse(context, ByteArrayInputStream(output.toByteArray()), passphrase)
            assertEquals(1L, stage.sendClaims)
            assertEquals(1L, stage.unresolvedAttention)
            assertEquals(1L, stage.providerBoundEvents)
            assertEquals(1L, stage.importedRows["held_drafts"])
        } finally {
            repository.close()
        }
    }

    @Test fun typedReadbackRejectsSQLiteAffinityCoercion() {
        val db = SQLiteDatabase.create(null)
        try {
            db.execSQL("CREATE TABLE typed_value(id INTEGER PRIMARY KEY, amount INTEGER)")
            val columns = listOf("id", "amount")
            val row = JSONArray()
                .put(JSONObject().put("type", "integer").put("value", "1"))
                .put(JSONObject().put("type", "text").put("value", "001"))
            val values = StudioArchiveRowCodec.decode(row, columns)
            val rowId = db.insertOrThrow("typed_value", null, values)
            val error = runCatching {
                StudioArchiveRowCodec.assertInserted(db, "typed_value", columns, rowId, values)
            }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("typed value differs"))
        } finally {
            db.close()
        }
    }

    @Test fun sequenceBelowRetainedImageIdCannotPassStagedReadback() {
        val archive = rewriteManifest(encryptedFixture()) { manifest ->
            val rows = manifest.getJSONArray("sequences")
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.getString("table") == "studio_images") row.put("seq", "0")
            }
        }
        val error = runCatching {
            StudioArchiveStageV2.rehearse(context, ByteArrayInputStream(archive), passphrase)
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("sequence precedes"))
    }

    @Test fun injectedStagedInsertFailureLeavesSourceAndAppFilesUntouched() {
        val bytes = encryptedFixture()
        val databases = context.databaseList().toSet()
        val originalBytes = original.readBytes()
        val error = runCatching {
            StudioArchiveStageV2.rehearse(context, ByteArrayInputStream(bytes), passphrase) { table ->
                if (table == "studio_contacts") error("Synthetic staged insert failure")
            }
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("Synthetic staged insert failure"))
        assertArrayEquals(originalBytes, original.readBytes())
        assertEquals(databases, context.databaseList().toSet())
    }

    @Test fun wrongKeyTamperTruncationAndTrailingBytesAllFailClosed() {
        val bytes = encryptedFixture()
        val tampered = bytes.clone().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val variants = listOf(
            bytes to "wrong-synthetic-passphrase".toCharArray(),
            tampered to passphrase,
            bytes.copyOf(bytes.size - 1) to passphrase,
            bytes + byteArrayOf(1) to passphrase,
        )
        variants.forEach { (data, key) ->
            assertNotNull(runCatching {
                StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(data), key)
            }.exceptionOrNull())
        }
    }

    @Test fun authenticatedPathTraversalAndMissingManifestAreRejected() {
        val badPath = encryptedZip("studio/images/../outside", includeManifest = true)
        val noManifest = encryptedZip("studio/images/safe.image", includeManifest = false)
        for (data in listOf(badPath, noManifest)) {
            assertNotNull(runCatching {
                StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(data), passphrase)
            }.exceptionOrNull())
        }
    }

    @Test fun authenticatedCentralDirectoryDisagreementIsRejected() {
        val plain = ByteArrayOutputStream()
        StudioArchiveCipherV2.open(ByteArrayInputStream(encryptedFixture()), passphrase) { chunk, count ->
            plain.write(chunk, 0, count)
        }
        val bytes = plain.toByteArray()
        val end = bytes.size - 22
        val central = (bytes[end + 16].toInt() and 0xff) or
            ((bytes[end + 17].toInt() and 0xff) shl 8) or
            ((bytes[end + 18].toInt() and 0xff) shl 16) or
            ((bytes[end + 19].toInt() and 0xff) shl 24)
        bytes[central + 46] = 'x'.code.toByte() // Central name now differs from local header.
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, passphrase) { it.write(bytes) }
        bytes.fill(0)
        assertNotNull(runCatching {
            StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(output.toByteArray()), passphrase)
        }.exceptionOrNull())
    }

    @Test fun authenticatedButUnlistedEntryIsRejected() {
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, passphrase) { sink ->
            ZipOutputStream(sink).use { zip ->
                zip.putNextEntry(ZipEntry("studio/images/unlisted.image"))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("manifest.json"))
                val manifest = JSONObject().put("format", "inkpilot-studio-export-v2")
                    .put("plaintext", false)
                    .put("scope", "Studio database rows and retained reference originals only")
                    .put("studioSchemaVersion", 7)
                    .put("entries", JSONArray()).put("tables", JSONArray()).put("originalCount", 0)
                zip.write(manifest.toString().toByteArray())
                zip.closeEntry()
            }
        }
        assertNotNull(runCatching {
            StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(output.toByteArray()), passphrase)
        }.exceptionOrNull())
    }

    @Test fun olderSchemaAndSelfConsistentEmptyV7InventoryFailClosed() {
        val old = runCatching {
            StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(encryptedEmptyArchive(6)), passphrase)
        }.exceptionOrNull()
        assertTrue(old?.message.orEmpty().contains("v7 required"))
        val empty = runCatching {
            StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(encryptedEmptyArchive(7)), passphrase)
        }.exceptionOrNull()
        assertTrue(empty?.message.orEmpty().contains("inventory differs"))
    }

    @Test fun lockTransitionCannotProduceACompleteEncryptedArchive() {
        val repository = StudioRepository(context, dbName)
        try {
            repository.upsertContact("+15550004444", "Synthetic Lock")
            val output = ByteArrayOutputStream()
            var checks = 0
            assertNotNull(runCatching {
                StudioArchiveExporter(context, repository).exportEncrypted(output, passphrase) {
                    ++checks <= 3
                }
            }.exceptionOrNull())
            assertNotNull(runCatching {
                StudioArchiveVerifierV2.dryRun(context, ByteArrayInputStream(output.toByteArray()), passphrase)
            }.exceptionOrNull())
        } finally {
            repository.close()
        }
    }

    private fun encryptedFixture(): ByteArray {
        val repository = StudioRepository(context, dbName)
        return try {
            val contact = repository.upsertContact("+15550003333", "Synthetic Archive Client")
            repository.saveMemory(contact.id, "Synthetic private memory")
            val albums = StudioAlbumStore(repository)
            val album = albums.saveAlbum(null, "Synthetic Album", "")
            original.parentFile!!.mkdirs()
            original.writeBytes("Synthetic original image bytes".toByteArray())
            val image = albums.addOriginal(album, originalName, "Original")
            albums.removeMembership(album, image)
            val deleted = albums.saveAlbum(null, "Deleted High-Water", "")
            repository.database.delete("studio_albums", "id=?", arrayOf(deleted.toString()))
            val output = ByteArrayOutputStream()
            StudioArchiveExporter(context, repository).exportEncrypted(output, passphrase) { true }
            output.toByteArray()
        } finally {
            repository.close()
        }
    }

    private fun rewriteManifest(archive: ByteArray, change: (JSONObject) -> Unit): ByteArray {
        val plaintext = ByteArrayOutputStream()
        StudioArchiveCipherV2.open(ByteArrayInputStream(archive), passphrase) { bytes, count ->
            plaintext.write(bytes, 0, count)
        }
        val entries = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(plaintext.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val bytes = zip.readBytes()
                entries += entry.name to if (entry.name == "manifest.json") {
                    JSONObject(bytes.toString(Charsets.UTF_8)).also(change).toString().toByteArray()
                } else bytes
                zip.closeEntry()
            }
        }
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, passphrase) { sink ->
            ZipOutputStream(sink).use { zip ->
                entries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
        return output.toByteArray()
    }

    private fun encryptedEmptyArchive(schema: Int): ByteArray {
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, passphrase) { sink ->
            ZipOutputStream(sink).use { zip ->
                val manifest = JSONObject().put("format", "inkpilot-studio-export-v2")
                    .put("plaintext", false)
                    .put("scope", "Studio database rows and retained reference originals only")
                    .put("studioSchemaVersion", schema)
                    .put("entries", JSONArray()).put("tables", JSONArray()).put("originalCount", 0)
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toString().toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun encryptedZip(path: String, includeManifest: Boolean): ByteArray {
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, passphrase) { sink ->
            ZipOutputStream(sink).use { zip ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
                if (includeManifest) {
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write("""{"format":"inkpilot-studio-export-v2"}""".toByteArray())
                    zip.closeEntry()
                }
            }
        }
        return output.toByteArray()
    }
}
