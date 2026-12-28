package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream

/**
 * Writes `.ciacola` documents.
 *
 * The zip is written to a temporary file in the folder of the target, and replaces the target in one step
 * when it is complete. When writing fails, the target stays as it was. The same content gives the same bytes.
 */
class CiacolaDocumentWriter(
    private val limits: CiacolaDocumentLimits = CiacolaDocumentLimits(),
    private val fileOps: AtomicFileOps = NativeAtomicFileOps,
) {
    /**
     * Writes [entries] to [target]. An existing file needs [overwrite]. A document of a newer container
     * version is never replaced, not even with [overwrite].
     */
    fun write(
        target: Path,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
        overwrite: Boolean = false,
    ) {
        write(target, manifest, entries, overwrite, beforeReplace = {})
    }

    /**
     * Writes the document [file] again with [changes]: an entry adds or replaces a file, `null` removes one.
     * Everything else stays, also the entries and manifest fields that this version of the app does not know.
     */
    fun update(file: Path, changes: Map<String, CiacolaDocumentEntry?>, writtenBy: String? = ciacolaAppVersion()) {
        for ((name, entry) in changes) {
            require(entry == null || entry.name == name) { "The entry for \"$name\" has the name \"${entry?.name}\"" }
        }
        CiacolaDocumentReader.open(file, limits).use { reader ->
            val kept = reader.entryNames.filter { it !in changes }
                .map { name -> CiacolaDocumentEntry(name) { reader.openEntry(name) } }
            val manifest = reader.manifest.copy(container = CiacolaDocumentFormat.CONTAINER_VERSION, writtenBy = writtenBy)
            // Windows does not replace a file that is open.
            write(file, manifest, kept + changes.values.filterNotNull(), overwrite = true, beforeReplace = reader::close)
        }
    }

    private fun write(
        target: Path,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
        overwrite: Boolean,
        beforeReplace: () -> Unit,
    ) {
        val destination = followDeckLink(target.toAbsolutePath().normalize())
        checkTarget(destination, overwrite)
        checkContent(destination.fileName.toString(), manifest, entries)

        val temporary = destination.resolveSibling(".${destination.fileName}.${UUID.randomUUID()}.tmp")
        try {
            writeZip(temporary, destination.fileName.toString(), manifest, entries)
            keepPermissions(destination, temporary)
            beforeReplace()
            fileOps.installFile(temporary, destination, overwrite)
            // The document is complete here. Some systems cannot sync a folder.
            runCatching { fileOps.fsyncDirectory(destination.parent) }
        } finally {
            runCatching { fileOps.deleteIfExists(temporary) }
        }
    }

    /** A document that is written again keeps its access rights. */
    private fun keepPermissions(from: Path, to: Path) {
        if (!Files.exists(from)) return
        try {
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from))
        } catch (_: UnsupportedOperationException) {
            // Windows gives the file the rights of its folder.
        }
    }

    private fun checkTarget(destination: Path, overwrite: Boolean) {
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isDirectory(destination)) throw alreadyExists(destination, "$destination is a folder.")
        if (!overwrite) throw alreadyExists(destination)
        try {
            CiacolaDocumentReader.open(destination, limits).close()
        } catch (e: CiacolaDocumentException) {
            // A damaged document, or a file that is no document, can be replaced.
            if (e.reason == Reason.NewerVersion) throw e
        }
    }

    private fun checkContent(documentName: String, manifest: CiacolaDocumentManifest, entries: List<CiacolaDocumentEntry>) {
        require(manifest.container == CiacolaDocumentFormat.CONTAINER_VERSION) {
            "This app writes container version ${CiacolaDocumentFormat.CONTAINER_VERSION}, not ${manifest.container}"
        }
        require(entries.any { it.name == manifest.deck }) { "The document has no \"${manifest.deck}\"" }
        val names = listOf(CiacolaDocumentFormat.MIME_TYPE_ENTRY, CiacolaDocumentFormat.MANIFEST_ENTRY) + entries.map { it.name }
        if (names.size > limits.maxEntries) {
            throw CiacolaDocumentException(
                Reason.TooLarge,
                "$documentName would have ${names.size} entries. The limit is ${limits.maxEntries}.",
            )
        }
        checkEntryNames(names, documentName)
    }

    private fun writeZip(
        temporary: Path,
        documentName: String,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
    ) {
        val (deck, others) = entries.partition { it.name == manifest.deck }
        val ordered = listOf(
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.MIME_TYPE_ENTRY, CiacolaDocumentFormat.MIME_TYPE.encodeToByteArray()),
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.MANIFEST_ENTRY, manifest.toJsonBytes()),
        ) + deck + others.sortedBy { it.name }

        FileOutputStream(temporary.toFile()).use { file ->
            ZipOutputStream(BufferedOutputStream(file)).use { zip ->
                var total = 0L
                for (entry in ordered) {
                    // The reader takes these into memory, so a larger one could not be opened again.
                    val isReadIntoMemory = entry.name == manifest.deck || entry.name == CiacolaDocumentFormat.MANIFEST_ENTRY
                    val limit = if (isReadIntoMemory) minOf(limits.maxInMemoryBytes, limits.maxUnpackedBytes) else limits.maxUnpackedBytes
                    total += zip.writeEntry(entry, minOf(limit, limits.maxUnpackedBytes - total), limit, documentName)
                }
                zip.finish()
                zip.flush()
                file.channel.force(true)
            }
        }
    }

    /** Writes one entry of at most [maxBytes] and returns its size. An error names [limit]. */
    private fun ZipOutputStream.writeEntry(entry: CiacolaDocumentEntry, maxBytes: Long, limit: Long, documentName: String): Long {
        fun copy(input: InputStream, output: OutputStream): Long {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var count = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return count
                count += read
                if (count > maxBytes) {
                    throw CiacolaDocumentException(
                        Reason.TooLarge,
                        "$documentName would be too large: \"${entry.name}\" goes over the limit of $limit bytes.",
                    )
                }
                output.write(buffer, 0, read)
            }
        }

        val zipEntry = ZipEntry(entry.name)
        zipEntry.setTimeLocal(ENTRY_TIME)
        if (isStored(entry.name)) {
            // The zip has the size and the checksum before the content, so the file is read twice.
            val checksum = ChecksumOutput()
            val size = entry.open().use { copy(it, checksum) }
            zipEntry.method = ZipEntry.STORED
            zipEntry.size = size
            zipEntry.compressedSize = size
            zipEntry.crc = checksum.crc.value
        } else {
            zipEntry.method = ZipEntry.DEFLATED
        }
        try {
            putNextEntry(zipEntry)
            val size = entry.open().use { copy(it, this) }
            closeEntry()
            return size
        } catch (e: ZipException) {
            throw IOException("\"${entry.name}\" changed while $documentName was written. Try again.", e)
        }
    }

    private class ChecksumOutput : OutputStream() {
        val crc = CRC32()

        override fun write(byte: Int) = crc.update(byte)

        override fun write(bytes: ByteArray, offset: Int, length: Int) = crc.update(bytes, offset, length)
    }

    companion object {
        private const val COPY_BUFFER_BYTES = 64 * 1024

        /**
         * The time of every entry. It is not 1 January 1980: for that time [ZipEntry] also writes an extra
         * field that depends on the time zone, and the bytes would differ between computers.
         */
        private val ENTRY_TIME: LocalDateTime = LocalDateTime.of(2000, 1, 1, 0, 0)

        /** Files that are already compressed. To compress them again takes time and saves almost nothing. */
        private val STORED_EXTENSIONS = setOf(
            "png", "apng", "jpg", "jpeg", "gif", "webp", "avif", "heic", "heif",
            "mp4", "m4v", "mov", "webm", "mkv",
            "mp3", "m4a", "aac", "ogg", "opus", "flac",
            "woff", "woff2", "zip", "gz",
        )

        internal fun isStored(entryName: String): Boolean =
            entryName == CiacolaDocumentFormat.MIME_TYPE_ENTRY ||
                entryName.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT) in STORED_EXTENSIONS
    }
}

internal fun alreadyExists(path: Path, message: String = "$path already exists."): CiacolaDocumentException =
    CiacolaDocumentException(Reason.AlreadyExists, message)

/** Moves the complete file or folder [from] to [to] in one step. Without [overwrite], an existing [to] stays as it is. */
internal fun AtomicFileOps.installFile(from: Path, to: Path, overwrite: Boolean) {
    if (overwrite) {
        atomicMove(from, to)
        return
    }
    try {
        moveToNewFile(from, to)
    } catch (_: FileAlreadyExistsException) {
        throw alreadyExists(to)
    } catch (e: IOException) {
        // Windows and some disks have no such move. The check and the move are then two steps.
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) throw alreadyExists(to)
        try {
            atomicMove(from, to)
        } catch (second: IOException) {
            second.addSuppressed(e)
            throw second
        }
    }
}
