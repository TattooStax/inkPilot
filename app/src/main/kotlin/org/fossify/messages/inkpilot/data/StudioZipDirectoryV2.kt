package org.fossify.messages.inkpilot.data

/** Strictly validates the ZIP subset emitted by StudioArchiveExporter, including both headers. */
internal object StudioZipDirectoryV2 {
    private data class Central(
        val next: Int,
        val name: String,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val compressed: Long,
        val uncompressed: Long,
        val local: Long,
    )

    private const val END_BYTES = 22
    private const val CENTRAL_BYTES = 46
    private const val LOCAL_BYTES = 30
    private const val DESCRIPTOR_BYTES = 16
    private const val END_SIGNATURE = 0x06054b50L
    private const val CENTRAL_SIGNATURE = 0x02014b50L
    private const val LOCAL_SIGNATURE = 0x04034b50L
    private const val DESCRIPTOR_SIGNATURE = 0x08074b50L
    private const val DEFLATE_METHOD = 8
    private const val DESCRIPTOR_FLAG = 8
    private const val ENCRYPTED_FLAG = 1
    private const val MAX_COMPRESSED_BYTES = 32L * 1024 * 1024
    private const val BYTE_MASK = 0xff
    private const val HIGH_BYTE = 1
    private const val WORD_BYTES = 2
    private const val WORD_SHIFT_BITS = 8
    private const val DWORD_SHIFT_BITS = 16
    private const val END_DISK = 4
    private const val END_DIRECTORY_DISK = 6
    private const val END_DISK_COUNT = 8
    private const val END_TOTAL_COUNT = 10
    private const val END_DIRECTORY_LENGTH = 12
    private const val END_DIRECTORY_OFFSET = 16
    private const val END_COMMENT_LENGTH = 20
    private const val CENTRAL_FLAGS = 8
    private const val CENTRAL_METHOD = 10
    private const val CENTRAL_CRC = 16
    private const val CENTRAL_COMPRESSED = 20
    private const val CENTRAL_UNCOMPRESSED = 24
    private const val CENTRAL_NAME_LENGTH = 28
    private const val CENTRAL_EXTRA_LENGTH = 30
    private const val CENTRAL_COMMENT_LENGTH = 32
    private const val CENTRAL_DISK_START = 34
    private const val CENTRAL_LOCAL_OFFSET = 42
    private const val LOCAL_FLAGS = 6
    private const val LOCAL_METHOD = 8
    private const val LOCAL_CRC = 14
    private const val LOCAL_COMPRESSED = 18
    private const val LOCAL_UNCOMPRESSED = 22
    private const val LOCAL_NAME_LENGTH = 26
    private const val LOCAL_EXTRA_LENGTH = 28
    private const val DESCRIPTOR_CRC = 4
    private const val DESCRIPTOR_COMPRESSED = 8
    private const val DESCRIPTOR_UNCOMPRESSED = 12

    fun verify(bytes: ByteArray, length: Int, entries: Map<String, Pair<Long, Long>>) {
        require(length in 0..bytes.size) { "Invalid staged ZIP length." }
        val end = length - END_BYTES
        val directoryStart = directoryStart(bytes, end, entries.size)
        var position = directoryStart
        var expectedLocal = 0L
        entries.forEach { (name, actual) ->
            val central = readCentral(bytes, position, end)
            require(central.name == name) { "ZIP directory name differs." }
            expectedLocal = verifyLocal(bytes, central, expectedLocal, directoryStart, actual)
            position = central.next
        }
        require(position == end && expectedLocal == directoryStart.toLong()) {
            "Extra ZIP directory data."
        }
    }

    private fun directoryStart(bytes: ByteArray, end: Int, count: Int): Int {
        require(end >= 0) { "Incomplete ZIP." }
        require(u32(bytes, end) == END_SIGNATURE) { "Invalid ZIP end record." }
        require(u16(bytes, end + END_DISK) == 0 &&
            u16(bytes, end + END_DIRECTORY_DISK) == 0) { "Multi-disk ZIP unsupported." }
        require(u16(bytes, end + END_DISK_COUNT) == count && u16(bytes, end + END_TOTAL_COUNT) == count) {
            "ZIP entry count differs."
        }
        require(u16(bytes, end + END_COMMENT_LENGTH) == 0) { "ZIP comment unsupported." }
        val start = u32(bytes, end + END_DIRECTORY_OFFSET)
        require(start + u32(bytes, end + END_DIRECTORY_LENGTH) == end.toLong()) {
            "ZIP directory length differs."
        }
        require(start in 0..end.toLong()) { "ZIP directory offset differs." }
        return start.toInt()
    }

    private fun readCentral(bytes: ByteArray, position: Int, end: Int): Central {
        require(position + CENTRAL_BYTES <= end) { "Incomplete ZIP central entry." }
        require(u32(bytes, position) == CENTRAL_SIGNATURE) { "Invalid ZIP central entry." }
        val flags = u16(bytes, position + CENTRAL_FLAGS)
        val method = u16(bytes, position + CENTRAL_METHOD)
        val nameLength = u16(bytes, position + CENTRAL_NAME_LENGTH)
        val extraLength = u16(bytes, position + CENTRAL_EXTRA_LENGTH)
        val commentLength = u16(bytes, position + CENTRAL_COMMENT_LENGTH)
        require(extraLength == 0 && commentLength == 0 && u16(bytes, position + CENTRAL_DISK_START) == 0) {
            "Unsupported ZIP central metadata."
        }
        require(flags and ENCRYPTED_FLAG == 0 && flags and DESCRIPTOR_FLAG != 0 &&
            method == DEFLATE_METHOD) { "Unsupported ZIP entry method." }
        val next = position + CENTRAL_BYTES + nameLength
        require(next <= end) { "Incomplete ZIP central name." }
        val name = bytes.copyOfRange(position + CENTRAL_BYTES, next).toString(Charsets.UTF_8)
        return Central(next, name, flags, method, u32(bytes, position + CENTRAL_CRC),
            u32(bytes, position + CENTRAL_COMPRESSED), u32(bytes, position + CENTRAL_UNCOMPRESSED),
            u32(bytes, position + CENTRAL_LOCAL_OFFSET))
    }

    private fun verifyLocal(bytes: ByteArray, central: Central, expected: Long,
                            directoryStart: Int, actual: Pair<Long, Long>): Long {
        require(central.local == expected) { "ZIP local offset differs." }
        require(central.local + LOCAL_BYTES <= directoryStart) { "Invalid ZIP local bounds." }
        require(central.compressed <= MAX_COMPRESSED_BYTES) { "ZIP compressed entry too large." }
        require(central.uncompressed == actual.first && central.crc == actual.second) {
            "ZIP directory size or CRC differs."
        }
        val at = central.local.toInt()
        require(u32(bytes, at) == LOCAL_SIGNATURE) { "Invalid ZIP local entry." }
        require(u16(bytes, at + LOCAL_FLAGS) == central.flags &&
            u16(bytes, at + LOCAL_METHOD) == central.method) {
            "ZIP local method differs."
        }
        require(u32(bytes, at + LOCAL_CRC) == 0L && u32(bytes, at + LOCAL_COMPRESSED) == 0L &&
            u32(bytes, at + LOCAL_UNCOMPRESSED) == 0L) { "Unsupported ZIP local metadata." }
        val nameLength = u16(bytes, at + LOCAL_NAME_LENGTH)
        val extraLength = u16(bytes, at + LOCAL_EXTRA_LENGTH)
        require(extraLength == 0) { "ZIP local extra data unsupported." }
        val dataStart = central.local + LOCAL_BYTES + nameLength
        val descriptor = dataStart + central.compressed
        require(descriptor + DESCRIPTOR_BYTES <= directoryStart) { "ZIP data bounds differ." }
        require(bytes.copyOfRange(at + LOCAL_BYTES, dataStart.toInt()).toString(Charsets.UTF_8) ==
            central.name) { "ZIP local name differs." }
        verifyDescriptor(bytes, descriptor.toInt(), central)
        return descriptor + DESCRIPTOR_BYTES
    }

    private fun verifyDescriptor(bytes: ByteArray, at: Int, central: Central) {
        require(u32(bytes, at) == DESCRIPTOR_SIGNATURE) { "Missing ZIP descriptor." }
        require(u32(bytes, at + DESCRIPTOR_CRC) == central.crc) { "ZIP descriptor CRC differs." }
        require(u32(bytes, at + DESCRIPTOR_COMPRESSED) == central.compressed) { "ZIP descriptor size differs." }
        require(u32(bytes, at + DESCRIPTOR_UNCOMPRESSED) == central.uncompressed) {
            "ZIP descriptor length differs."
        }
    }

    private fun u16(bytes: ByteArray, at: Int) =
        (bytes[at].toInt() and BYTE_MASK) or ((bytes[at + HIGH_BYTE].toInt() and BYTE_MASK) shl WORD_SHIFT_BITS)

    private fun u32(bytes: ByteArray, at: Int) =
        u16(bytes, at).toLong() or (u16(bytes, at + WORD_BYTES).toLong() shl DWORD_SHIFT_BITS)
}
