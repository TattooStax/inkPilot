package org.fossify.messages.inkpilot.data

import android.os.Build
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
        val report = StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(bytes), passphrase)
        assertEquals(6, report.schemaVersion)
        assertEquals(1, report.originals)
        assertTrue(report.tableRows.getValue("studio_contacts") >= 1)
        assertTrue(report.tableRows.getValue("studio_images") >= 1)
        assertTrue(report.snapshotBytes > 0)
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
                StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(data), key)
            }.exceptionOrNull())
        }
    }

    @Test fun authenticatedPathTraversalAndMissingManifestAreRejected() {
        val badPath = encryptedZip("studio/images/../outside", includeManifest = true)
        val noManifest = encryptedZip("studio/images/safe.image", includeManifest = false)
        for (data in listOf(badPath, noManifest)) {
            assertNotNull(runCatching {
                StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(data), passphrase)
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
            StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(output.toByteArray()), passphrase)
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
                    .put("studioSchemaVersion", 6)
                    .put("entries", JSONArray()).put("tables", JSONArray()).put("originalCount", 0)
                zip.write(manifest.toString().toByteArray())
                zip.closeEntry()
            }
        }
        assertNotNull(runCatching {
            StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(output.toByteArray()), passphrase)
        }.exceptionOrNull())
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
                StudioArchiveVerifierV2.dryRun(ByteArrayInputStream(output.toByteArray()), passphrase)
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
            val output = ByteArrayOutputStream()
            StudioArchiveExporter(context, repository).exportEncrypted(output, passphrase) { true }
            output.toByteArray()
        } finally {
            repository.close()
        }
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
