package dev.sebastiano.ciacola.document

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path

/** One record of the central directory of a zip. */
internal data class ZipDirectoryRecord(
    val name: String,
    /** A link, a device or another special file. `java.util.zip` does not report these. */
    val isSpecialFile: Boolean,
)

private const val END_SIGNATURE = 0x06054b50
private const val END_LENGTH = 22
private const val MAX_COMMENT_LENGTH = 0xFFFF
private const val RECORD_SIGNATURE = 0x02014b50
private const val RECORD_LENGTH = 46
private const val LOCAL_SIGNATURE = 0x04034b50
private const val MAX_DIRECTORY_BYTES = 64L * 1024 * 1024

/**
 * Reads the list of entries at the end of the zip [file], in the order of the zip and with duplicates.
 *
 * [java.util.zip.ZipFile] hides the file type of an entry, so links need this. It reads only the plain
 * format, without zip64: see [CiacolaDocumentLimits].
 */
internal fun readZipDirectory(file: Path): List<ZipDirectoryRecord> {
    val documentName = file.fileName.toString()
    fun damaged() = CiacolaDocumentException(
        CiacolaDocumentException.Reason.Damaged,
        "$documentName is damaged or incomplete. Use another copy of it.",
    )

    RandomAccessFile(file.toFile(), "r").use { input ->
        val length = input.length()
        if (length == 0L) throw damaged()
        val tail = input.littleEndian((length - END_LENGTH - MAX_COMMENT_LENGTH).coerceAtLeast(0), length)
        val end = (tail.limit() - END_LENGTH downTo 0).firstOrNull { at ->
            tail.getInt(at) == END_SIGNATURE && at + END_LENGTH + tail.unsignedShort(at + 20) == tail.limit()
        }
        if (end == null) {
            val isZip = length >= 4 && input.littleEndian(0, 4).getInt(0) == LOCAL_SIGNATURE
            if (isZip) throw damaged()
            throw CiacolaDocumentException(
                CiacolaDocumentException.Reason.NotADocument,
                "$documentName is not a Ciacola document.",
            )
        }

        val endPosition = length - tail.limit() + end
        val size = tail.unsignedInt(end + 12)
        val start = tail.unsignedInt(end + 16)
        // The largest values mean that the real ones are in a zip64 record.
        if (start + size > endPosition) throw damaged()
        if (size > MAX_DIRECTORY_BYTES) {
            throw CiacolaDocumentException(CiacolaDocumentException.Reason.TooLarge, "$documentName has too many entries.")
        }

        val directory = input.littleEndian(start, start + size)
        val records = ArrayList<ZipDirectoryRecord>()
        var at = 0
        while (at < directory.limit()) {
            if (directory.limit() - at < RECORD_LENGTH || directory.getInt(at) != RECORD_SIGNATURE) throw damaged()
            val nameLength = directory.unsignedShort(at + 28)
            val next = at + RECORD_LENGTH + nameLength + directory.unsignedShort(at + 30) + directory.unsignedShort(at + 32)
            if (next > directory.limit()) throw damaged()
            val name = String(directory.array(), at + RECORD_LENGTH, nameLength, Charsets.UTF_8)
            // The high half of the external attributes is the Unix mode. Its top four bits are the file type:
            // none, a folder (4) or a regular file (8). A link is 10.
            val fileType = directory.getInt(at + 38) ushr 28
            records += ZipDirectoryRecord(name, isSpecialFile = fileType != 0 && fileType != 4 && fileType != 8)
            at = next
        }
        return records
    }
}

private fun RandomAccessFile.littleEndian(from: Long, to: Long): ByteBuffer {
    val bytes = ByteArray((to - from).toInt())
    seek(from)
    readFully(bytes)
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}

private fun ByteBuffer.unsignedShort(at: Int): Int = getShort(at).toInt() and 0xFFFF

private fun ByteBuffer.unsignedInt(at: Int): Long = getInt(at).toLong() and 0xFFFFFFFFL
