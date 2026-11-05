package org.fossify.messages.inkpilot.data

import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StudioZipDirectoryV2Test {
    @Test fun producerLayoutMatchesLocalAndCentralDirectory() {
        val image = byteArrayOf(1, 2, 3, 4)
        val manifest = """{"synthetic":true}""".toByteArray()
        val names = linkedMapOf("studio/images/synthetic.image" to image, "manifest.json" to manifest)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            names.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val observed = names.mapValues { (_, bytes) ->
            val crc = CRC32().also { it.update(bytes) }
            bytes.size.toLong() to crc.value
        }
        val zipBytes = output.toByteArray()
        StudioZipDirectoryV2.verify(zipBytes, zipBytes.size, observed)
        val changed = zipBytes.clone()
        val end = changed.size - 22
        val central = (changed[end + 16].toInt() and 0xff) or
            ((changed[end + 17].toInt() and 0xff) shl 8) or
            ((changed[end + 18].toInt() and 0xff) shl 16) or
            ((changed[end + 19].toInt() and 0xff) shl 24)
        changed[central + 46] = 'x'.code.toByte()
        assertNotNull(runCatching { StudioZipDirectoryV2.verify(changed, changed.size, observed) }.exceptionOrNull())
    }
}
