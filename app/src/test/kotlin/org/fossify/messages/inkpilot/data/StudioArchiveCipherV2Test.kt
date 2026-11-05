package org.fossify.messages.inkpilot.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class StudioArchiveCipherV2Test {
    private val secret = "synthetic-only-secret".toCharArray()
    private val payload = ("Synthetic private Studio bytes\n").repeat(3000).toByteArray()

    @Test fun multiChunkRoundTripAndFraming() {
        val archive = sealed(payload)
        assertArrayEquals("INKPILOT-STUDIO-2".toByteArray(), archive.copyOfRange(0, 17))
        assertFalse(archive.toString(Charsets.ISO_8859_1).contains("Synthetic private Studio bytes"))
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.open(ByteArrayInputStream(archive), secret) { chunk, count ->
            output.write(chunk, 0, count)
        }
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test fun wrongKeyChangedHeaderChangedCiphertextMissingFooterAndTrailingDataFail() {
        val archive = sealed(payload)
        val header = archive.clone().also { it[22] = (it[22].toInt() xor 1).toByte() }
        val encrypted = archive.clone().also { it[60] = (it[60].toInt() xor 1).toByte() }
        val cases = listOf(
            archive to "another-synthetic-key".toCharArray(),
            header to secret,
            encrypted to secret,
            archive.copyOf(archive.size - 1) to secret,
            (archive + byteArrayOf(1)) to secret,
        )
        cases.forEach { (bytes, key) ->
            assertNotNull(runCatching {
                StudioArchiveCipherV2.open(ByteArrayInputStream(bytes), key) { _, _ -> }
            }.exceptionOrNull())
        }
    }

    @Test fun failedWriterCannotEmitTheAuthenticatedFinalRecord() {
        val partial = ByteArrayOutputStream()
        assertNotNull(runCatching {
            StudioArchiveCipherV2.seal(partial, secret) { sink ->
                sink.write(payload)
                error("Synthetic writer interruption")
            }
        }.exceptionOrNull())
        assertNotNull(runCatching {
            StudioArchiveCipherV2.open(ByteArrayInputStream(partial.toByteArray()), secret) { _, _ -> }
        }.exceptionOrNull())
    }

    @Test fun producerRejectsOversizedArchiveBeforeACompleteFooter() {
        val discard = object : java.io.OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, off: Int, len: Int) = Unit
        }
        val chunk = ByteArray(64 * 1024)
        val failure = runCatching {
            StudioArchiveCipherV2.seal(discard, secret) { sink ->
                repeat(513) { sink.write(chunk) }
            }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("size limit"))
    }

    private fun sealed(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        StudioArchiveCipherV2.seal(output, secret) { it.write(bytes) }
        return output.toByteArray()
    }
}
