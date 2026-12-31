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
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.HexFormat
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
     * Writes [entries] to [target] and returns the SHA-256 of the new file. An existing file needs [overwrite].
     * A document of a newer container version is never replaced, not even with [overwrite].
     *
     * With [expectedSha256], [target] is replaced only while it is still that file. Another content, or no file,
     * fails with [Reason.ChangedOutside], and that content stays. [onReady] gets the SHA-256 of the new file just
     * before the replace, so a caller can recognize its own file after a crash.
     */
    fun write(
        target: Path,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
        overwrite: Boolean = false,
        expectedSha256: String? = null,
        onReady: (sha256: String) -> Unit = {},
    ): String = writeAndReplace(target, manifest, entries, overwrite) { temporary, destination, sha256 ->
        onReady(sha256)
        if (expectedSha256 == null) {
            fileOps.installFile(temporary, destination, overwrite)
        } else {
            replaceExpected(temporary, sha256, destination, expectedSha256)
        }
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
            writeAndReplace(file, manifest, kept + changes.values.filterNotNull(), overwrite = true) { temporary, destination, _ ->
                reader.close()
                fileOps.installFile(temporary, destination, overwrite = true)
            }
        }
    }

    private fun writeAndReplace(
        target: Path,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
        overwrite: Boolean,
        replace: (temporary: Path, destination: Path, sha256: String) -> Unit,
    ): String {
        val destination = followDeckLink(target.toAbsolutePath().normalize())
        checkTarget(destination, overwrite)
        checkContent(destination.fileName.toString(), manifest, entries)

        // Without the name of the document: a long one would get too long for the disk.
        val temporary = destination.resolveSibling(".${UUID.randomUUID()}.tmp")
        var keepsTemporary = false
        try {
            val sha256 = writeZip(temporary, destination.fileName.toString(), manifest, entries)
            keepExtendedAttributes(destination, temporary)
            keepPermissions(destination, temporary)
            replace(temporary, destination, sha256)
            // The document is complete here. Some systems cannot sync a folder.
            runCatching { fileOps.fsyncDirectory(destination.parent) }
            return sha256
        } catch (e: DisplacedDocumentException) {
            keepsTemporary = true
            throw e
        } finally {
            if (!keepsTemporary) runCatching { fileOps.deleteIfExists(temporary) }
        }
    }

    /**
     * Replaces [destination] only while it is the file with [expectedSha256].
     *
     * Something else can replace it after any check. So the two files change places in one step, and then the file
     * that came out is checked. When it is not the expected one, it goes back. Windows does this in a few steps, and
     * [finishDocumentSaves] finishes them after a crash. A disk that cannot do it at all has a short time between the
     * check and the replace.
     */
    private fun replaceExpected(temporary: Path, sha256: String, destination: Path, expectedSha256: String) {
        if (!Files.exists(destination) || sha256OfFile(destination) != expectedSha256) throw changedOutside(destination)
        var putThere = versionOf(temporary, sha256)
        when (val result = fileOps.exchange(temporary, destination)) {
            AtomicExchangeResult.Success -> Unit
            is AtomicExchangeResult.Unsupported -> return fileOps.installFile(temporary, destination, overwrite = true)
            is AtomicExchangeResult.Failed ->
                throw if (Files.exists(destination)) failedExchange(result) else changedOutside(destination)
        }
        var displaced = displacedVersion(temporary, destination)
        if (displaced.sha256 == expectedSha256) {
            // Nobody needs the older version now. [temporary] itself goes away after this.
            halfWayFile(temporary, destination)?.let { runCatching { fileOps.deleteIfExists(it) } }
            return
        }
        // It can change again while it goes back. Then the newest one goes back, until the file that comes out is the
        // one that was put there last: only that one is not needed any more.
        repeat(MAX_PUT_BACKS) {
            if (fileOps.exchange(temporary, destination) != AtomicExchangeResult.Success) throw displacedDocument(temporary, destination)
            val cameOut = displacedVersion(temporary, destination)
            if (cameOut.isSameAs(putThere)) throw changedOutside(destination)
            putThere = displaced
            displaced = cameOut
        }
        throw displacedDocument(temporary, destination)
    }

    private fun displacedVersion(temporary: Path, destination: Path): FileVersion = try {
        val file = halfWayFile(temporary, destination) ?: temporary
        versionOf(file, sha256OfFile(file))
    } catch (e: IOException) {
        throw displacedDocument(temporary, destination, e)
    }

    /** The number goes to the log through the cause, when the message for the user does not have it. */
    private fun failedExchange(result: AtomicExchangeResult.Failed): IOException {
        val number = "errno=${result.errno}"
        return if (number in result.message) IOException(result.message) else IOException(result.message, IOException(number))
    }

    private fun versionOf(file: Path, sha256: String): FileVersion {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
        return FileVersion(sha256, attributes.fileKey() ?: WindowsFileIds.of(file), attributes.lastModifiedTime())
    }

    private fun displacedDocument(temporary: Path, document: Path, cause: IOException? = null): DisplacedDocumentException {
        return DisplacedDocumentException(document, halfWayFile(temporary, document) ?: temporary, cause)
    }

    /** Windows can refuse the last step of an exchange. Then the version that came out still has the name of that step. */
    private fun halfWayFile(temporary: Path, document: Path): Path? {
        val folder = temporary.parent
        if (folder == null || Files.exists(temporary)) return null
        return fileOps.interruptedExchanges(folder, document).firstOrNull { it.fileName.toString().startsWith("${temporary.fileName}.") }
    }

    /** The version of something else is in [keptIn] and could not go back, so that file must stay. */
    private class DisplacedDocumentException(document: Path, keptIn: Path, cause: IOException?) :
        IOException("${document.fileName} was changed by something else at the same time. That version is now in $keptIn.", cause)

    private fun changedOutside(destination: Path) = CiacolaDocumentException(
        Reason.ChangedOutside,
        "${destination.fileName} was changed or removed by something else, so it was not replaced.",
    )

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

    /** Writes the zip and returns its SHA-256. */
    private fun writeZip(
        temporary: Path,
        documentName: String,
        manifest: CiacolaDocumentManifest,
        entries: List<CiacolaDocumentEntry>,
    ): String {
        val (deck, others) = entries.partition { it.name == manifest.deck }
        val ordered = listOf(
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.MIME_TYPE_ENTRY, CiacolaDocumentFormat.MIME_TYPE.encodeToByteArray()),
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.MANIFEST_ENTRY, manifest.toJsonBytes()),
        ) + deck + others.sortedBy { it.name }

        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(temporary.toFile()).use { file ->
            ZipOutputStream(BufferedOutputStream(DigestOutputStream(file, digest))).use { zip ->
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
        return HexFormat.of().formatHex(digest.digest())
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

        /** Something that changes the document this many times in a row does not stop. */
        private const val MAX_PUT_BACKS = 20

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

/** One version of a document. */
internal data class FileVersion(val sha256: String, val fileKey: Any?, val modified: FileTime) {
    /**
     * Another program can write the same content again, so the content alone does not tell two versions apart. The
     * replace of Windows can change the time of a file, but not its [WindowsFileId]. Some disks have no key at all, and
     * there only the content is left.
     */
    fun isSameAs(other: FileVersion): Boolean = when (fileKey) {
        null, is WindowsFileId -> fileKey == other.fileKey && sha256 == other.sha256
        else -> this == other
    }
}

/** The SHA-256 of [file] as lower-case hex. Reads the whole file: never call it on the UI thread. */
internal fun sha256OfFile(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use { input ->
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

private const val HASH_BUFFER_BYTES = 256 * 1024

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
        // Some disks have no such move. The check and the move are then two steps.
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) throw alreadyExists(to)
        try {
            atomicMove(from, to)
        } catch (second: IOException) {
            second.addSuppressed(e)
            throw second
        }
    }
}
