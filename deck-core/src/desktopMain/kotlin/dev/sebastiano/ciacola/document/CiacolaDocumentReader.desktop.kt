package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * An open `.ciacola` document. [open] checks the version, all names and the number of entries. The content
 * of an entry is checked while it is read: its size, its checksum and the total of the document.
 *
 * The file stays open until [close].
 */
class CiacolaDocumentReader private constructor(
    val file: Path,
    val manifest: CiacolaDocumentManifest,
    private val zip: ZipFile,
    private val entries: Map<String, ZipEntry>,
    private val limits: CiacolaDocumentLimits,
) : Closeable {
    private val documentName = file.fileName.toString()

    /** Bytes read so far from each entry. An entry that is read twice counts once. */
    private val unpackedBytes = HashMap<String, Long>()
    private var totalUnpackedBytes = 0L

    /** The files in the document, without `mimetype`, the manifest and folders. */
    val entryNames: List<String> =
        entries.keys.filter { it != CiacolaDocumentFormat.MIME_TYPE_ENTRY && it != CiacolaDocumentFormat.MANIFEST_ENTRY }

    /** The files this version of the app does not know. A writer must keep them. */
    val unknownEntryNames: List<String> = entryNames.filter { CiacolaDocumentFormat.isUnknown(it, manifest.deck) }

    /** The deck JSON, exactly as it was written. */
    fun readDeck(): ByteArray = readBytes(manifest.deck)

    /** The content of a small entry. */
    fun readBytes(name: String): ByteArray = openEntry(name, limits.maxInMemoryBytes).use { it.readBytes() }

    /** The content of [name] as a stream. Read it to the end: the checksum is compared there. */
    fun openEntry(name: String): InputStream = openEntry(name, limits.maxUnpackedBytes)

    private fun openEntry(name: String, maxBytes: Long): InputStream {
        val entry = entries[name] ?: throw NoSuchFileException("$documentName: $name")
        return CheckedEntryStream(entry, maxBytes, damagedOnZipError(documentName) { zip.getInputStream(entry) })
    }

    override fun close() {
        zip.close()
    }

    @Synchronized
    private fun countBytes(entryName: String, bytes: Long, maxBytes: Long) {
        val before = unpackedBytes[entryName] ?: 0L
        if (bytes > before) {
            unpackedBytes[entryName] = bytes
            totalUnpackedBytes += bytes - before
        }
        if (bytes > maxBytes || totalUnpackedBytes > limits.maxUnpackedBytes) {
            throw CiacolaDocumentException(
                Reason.TooLarge,
                "$documentName is too large: \"$entryName\" goes over the limit of " +
                    "${minOf(maxBytes, limits.maxUnpackedBytes)} bytes.",
            )
        }
    }

    private fun damaged(entryName: String, cause: Throwable? = null) = CiacolaDocumentException(
        Reason.Damaged,
        "$documentName is damaged: \"$entryName\" cannot be read. Use another copy of it.",
        cause,
    )

    private inner class CheckedEntryStream(
        private val entry: ZipEntry,
        private val maxBytes: Long,
        private val input: InputStream,
    ) : InputStream() {
        private val crc = CRC32()
        private var count = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val read = try {
                input.read(buffer, offset, length)
            } catch (e: ZipException) {
                throw damaged(entry.name, e)
            } catch (e: EOFException) {
                throw damaged(entry.name, e)
            }
            if (read < 0) {
                if (count != entry.size || crc.value != entry.crc) throw damaged(entry.name)
            } else {
                crc.update(buffer, offset, read)
                count += read
                countBytes(entry.name, count, maxBytes)
            }
            return read
        }

        override fun close() {
            input.close()
        }
    }

    companion object {
        /**
         * Opens [file]. Throws [CiacolaDocumentException] when it is not a document that this version of the
         * app can read safely, and another [IOException] when the file itself cannot be read.
         */
        fun open(file: Path, limits: CiacolaDocumentLimits = CiacolaDocumentLimits()): CiacolaDocumentReader {
            if (!Files.isRegularFile(file)) throw NoSuchFileException(file.toString())
            val documentName = file.fileName.toString()
            val records = readZipDirectory(file)
            val zip = damagedOnZipError(documentName) { ZipFile(file.toFile()) }
            try {
                return open(file, documentName, records, zip, limits)
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }

        private fun open(
            file: Path,
            documentName: String,
            records: List<ZipDirectoryRecord>,
            zip: ZipFile,
            limits: CiacolaDocumentLimits,
        ): CiacolaDocumentReader {
            val all = zip.entries().asSequence().toList()
            // The links come from one parser and the content from the other, so both must see the same zip.
            if (all.map { it.name } != records.map { it.name }) {
                throw CiacolaDocumentException(Reason.Damaged, "$documentName is damaged: its list of entries is not valid.")
            }

            // The version comes first. The other rules can change in a newer version.
            val manifestEntry = all.firstOrNull { it.name == CiacolaDocumentFormat.MANIFEST_ENTRY }
                ?: throw CiacolaDocumentException(
                    Reason.NotADocument,
                    "$documentName is not a Ciacola document: it has no ${CiacolaDocumentFormat.MANIFEST_ENTRY}.",
                )
            val files = all.filterNot { it.isDirectory }.associateBy { it.name }
            val probe = CiacolaDocumentReader(file, CiacolaDocumentManifest(), zip, mapOf(manifestEntry.name to manifestEntry), limits)
            val manifest = CiacolaDocumentManifest.parse(probe.readBytes(manifestEntry.name), documentName)

            if (all.size > limits.maxEntries) {
                throw CiacolaDocumentException(
                    Reason.TooLarge,
                    "$documentName has ${all.size} entries. The limit is ${limits.maxEntries}.",
                )
            }
            records.firstOrNull { it.isSpecialFile }?.let {
                throw CiacolaDocumentException(
                    Reason.UnsafeName,
                    "$documentName cannot be used: \"${it.name}\" is a link or another special file.",
                )
            }
            checkEntryNames(records.map { it.name }, documentName)

            val reader = CiacolaDocumentReader(file, manifest, zip, files, limits)
            if (CiacolaDocumentFormat.MIME_TYPE_ENTRY in files) {
                val mimeType = reader.readBytes(CiacolaDocumentFormat.MIME_TYPE_ENTRY).decodeToString().trim()
                if (mimeType != CiacolaDocumentFormat.MIME_TYPE) {
                    throw CiacolaDocumentException(
                        Reason.NotADocument,
                        "$documentName is not a Ciacola document: its mimetype is not ${CiacolaDocumentFormat.MIME_TYPE}.",
                    )
                }
            }
            if (manifest.deck !in reader.entryNames) {
                throw CiacolaDocumentException(
                    Reason.Damaged,
                    "$documentName is damaged: the deck \"${manifest.deck}\" is not in it.",
                )
            }
            return reader
        }

        private inline fun <T> damagedOnZipError(documentName: String, block: () -> T): T = try {
            block()
        } catch (e: ZipException) {
            throw CiacolaDocumentException(
                Reason.Damaged,
                "$documentName is damaged or incomplete. Use another copy of it.",
                e,
            )
        }
    }
}
