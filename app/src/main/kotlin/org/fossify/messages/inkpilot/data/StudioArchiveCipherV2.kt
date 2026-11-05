package org.fossify.messages.inkpilot.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Versioned, streaming authenticated envelope for a Studio ZIP. Each complete record is
 * authenticated before plaintext is released. The final empty record authenticates EOF.
 * This codec has no SAF or live database operations.
 */
internal object StudioArchiveCipherV2 {
    private val magic = "INKPILOT-STUDIO-2".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 2
    private const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val NONCE_PREFIX_BYTES = 8
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val TAG_BYTES = 16
    private const val CHUNK_BYTES = 64 * 1024
    private const val MAX_PLAINTEXT_BYTES = 256L * 1024 * 1024
    private const val MIN_PASSPHRASE_CHARS = 12
    private const val HEADER_INT_FIELDS = 3
    private const val FINAL_RECORD = 1
    private const val DATA_RECORD = 0

    fun seal(output: OutputStream, passphrase: CharArray, writeZip: (OutputStream) -> Unit) {
        require(passphrase.size >= MIN_PASSPHRASE_CHARS) { "Use a longer archive passphrase." }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val prefix = ByteArray(NONCE_PREFIX_BYTES).also(SecureRandom()::nextBytes)
        val header = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).apply {
                write(magic)
                writeInt(VERSION)
                writeInt(ITERATIONS)
                write(salt)
                write(prefix)
                writeInt(CHUNK_BYTES)
            }
        }.toByteArray()
        val keyBytes = derive(passphrase, salt)
        val buffer = ByteArray(CHUNK_BYTES)
        try {
            output.write(header)
            val key = SecretKeySpec(keyBytes, "AES")
            val data = DataOutputStream(output)
            var buffered = 0
            var index = 0
            var total = 0L

            fun record(length: Int, final: Boolean) {
                check(index < Int.MAX_VALUE) { "Too many archive chunks." }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(prefix, index)))
                cipher.updateAAD(aad(header, index, length, final))
                data.writeInt(length)
                data.write(cipher.doFinal(buffer, 0, length))
                index++
            }

            val sink = object : OutputStream() {
                override fun write(value: Int) {
                    buffer[buffered++] = value.toByte()
                    total++
                    check(total <= MAX_PLAINTEXT_BYTES) { "Archive exceeds dry-run size limit." }
                    if (buffered == CHUNK_BYTES) {
                        record(buffered, false)
                        buffered = 0
                    }
                }

                override fun write(bytes: ByteArray, off: Int, len: Int) {
                    require(off >= 0 && len >= 0 && off <= bytes.size - len)
                    var position = off
                    var remaining = len
                    while (remaining > 0) {
                        val copied = minOf(remaining, CHUNK_BYTES - buffered)
                        bytes.copyInto(buffer, buffered, position, position + copied)
                        buffered += copied
                        total += copied
                        check(total <= MAX_PLAINTEXT_BYTES) { "Archive exceeds dry-run size limit." }
                        position += copied
                        remaining -= copied
                        if (buffered == CHUNK_BYTES) {
                            record(buffered, false)
                            buffered = 0
                        }
                    }
                }

                // ZipOutputStream owns its supplied sink; the envelope owns the final record.
                override fun close() = Unit
            }
            writeZip(sink)
            if (buffered > 0) record(buffered, false)
            record(0, true)
            data.flush()
        } finally {
            buffer.fill(0)
            keyBytes.fill(0)
        }
    }

    fun open(input: InputStream, passphrase: CharArray, receive: (ByteArray, Int) -> Unit) {
        val data = DataInputStream(input)
        val header = ByteArray(magic.size + Int.SIZE_BYTES * HEADER_INT_FIELDS + SALT_BYTES + NONCE_PREFIX_BYTES)
        data.readFully(header)
        val fields = ByteBuffer.wrap(header)
        val actualMagic = ByteArray(magic.size).also(fields::get)
        require(actualMagic.contentEquals(magic)) { "Unsupported archive format." }
        require(fields.int == VERSION && fields.int == ITERATIONS) { "Unsupported archive parameters." }
        val salt = ByteArray(SALT_BYTES).also(fields::get)
        val prefix = ByteArray(NONCE_PREFIX_BYTES).also(fields::get)
        require(fields.int == CHUNK_BYTES) { "Unsupported archive chunk size." }
        val keyBytes = derive(passphrase, salt)
        try {
            val key = SecretKeySpec(keyBytes, "AES")
            var index = 0
            var total = 0L
            while (true) {
                val plaintext = readFrame(data, header, prefix, key, index) ?: return
                try {
                    total += plaintext.size
                    require(total <= MAX_PLAINTEXT_BYTES) { "Archive exceeds dry-run size limit." }
                    receive(plaintext, plaintext.size)
                } finally {
                    plaintext.fill(0)
                }
                index++
            }
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun readFrame(data: DataInputStream, header: ByteArray, prefix: ByteArray,
                          key: SecretKeySpec, index: Int): ByteArray? {
        val length = data.readInt()
        require(length in 0..CHUNK_BYTES) { "Invalid archive record size." }
        check(index < Int.MAX_VALUE) { "Too many archive chunks." }
        val final = length == 0
        val encrypted = ByteArray(length + TAG_BYTES)
        data.readFully(encrypted)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(prefix, index)))
        cipher.updateAAD(aad(header, index, length, final))
        val plaintext = cipher.doFinal(encrypted)
        if (plaintext.size != length) {
            plaintext.fill(0)
            error("Invalid archive record.")
        }
        if (final) {
            plaintext.fill(0)
            require(data.read() == -1) { "Trailing archive data." }
            return null
        }
        return plaintext
    }

    private fun derive(passphrase: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun nonce(prefix: ByteArray, index: Int): ByteArray =
        ByteBuffer.allocate(NONCE_BYTES).put(prefix).putInt(index).array()

    private fun aad(header: ByteArray, index: Int, length: Int, final: Boolean): ByteArray =
        ByteBuffer.allocate(header.size + Int.SIZE_BYTES * 2 + 1)
            .put(header).putInt(index).putInt(length)
            .put(if (final) FINAL_RECORD.toByte() else DATA_RECORD.toByte()).array()
}
