package dev.bnorm.storyboard.easel.export

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.io.path.writeBytes

/** More links in a row than this are a loop. */
private const val MAX_LINKS = 40

/**
 * The file an export to [target] writes: [target] itself, or the file it points to when it is a
 * symbolic link, so that the link stays a link. That file does not need to exist yet.
 */
internal fun exportDestination(target: Path): Path {
    var file = target.toAbsolutePath()
    repeat(MAX_LINKS) {
        if (!Files.isSymbolicLink(file)) return file
        file = file.resolveSibling(Files.readSymbolicLink(file))
    }
    throw IOException("Too many symbolic links: $target")
}

/**
 * Creates an empty, hidden file next to [destination] for an export to write before it takes the final
 * name. It gets the permissions of the older export at [destination], or those of any new file:
 * `Files.createTempFile` would make the finished export readable by its owner only. A [destination]
 * that may not be overwritten fails here, and so does one that another app has open on Windows.
 */
internal fun createExportTempFile(
    destination: Path,
    extension: String,
    openForWriting: (Path) -> Unit = { Files.newByteChannel(it, StandardOpenOption.WRITE).close() },
): Path {
    if (Files.exists(destination) && !Files.isWritable(destination)) throw AccessDeniedException(destination.toString())
    if (Files.isRegularFile(destination)) {
        try {
            openForWriting(destination) // Changes nothing in the file.
        } catch (_: FileSystemException) {
            // The same failure as from [moveExportIntoPlace], which would come only after all the work.
            throw FileSystemException(destination.toString(), destination.toString(), null)
        }
    }
    val parent = destination.parent ?: throw IOException("Invalid output path: $destination")
    val temp = parent.resolve(".storyboard-export-${UUID.randomUUID()}.$extension")
    val permissions = posixPermissions(destination)
    try {
        // Created with them, so that a private export is never readable by others, not even for a moment.
        if (permissions == null) Files.createFile(temp) else Files.createFile(temp, PosixFilePermissions.asFileAttribute(permissions))
    } catch (_: AccessDeniedException) {
        throw AccessDeniedException(parent.toString())
    }
    // The process's default mask can take some away from a new file.
    if (permissions != null) Files.setPosixFilePermissions(temp, permissions)
    return temp
}

/** Fails when an export cannot write [target], so that the user does not wait for an export that cannot be saved. */
internal fun checkExportTarget(target: Path) {
    Files.deleteIfExists(createExportTempFile(exportDestination(target), extension = "tmp"))
}

/** The permissions of [file], or `null` when it does not exist or its file system has none. */
private fun posixPermissions(file: Path): Set<PosixFilePermission>? =
    if (Files.exists(file) && "posix" in file.fileSystem.supportedFileAttributeViews()) Files.getPosixFilePermissions(file) else null

/** Gives the finished [temp] the name [destination], replacing an older export in one step. */
internal fun moveExportIntoPlace(temp: Path, destination: Path) {
    try {
        Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING)
    }
}

/**
 * Writes [bytes] to [target] through a temporary file. When the write fails or is interrupted (a full
 * disk, a cancelled export), an older file at [target] stays as it was and nothing half-written is left.
 */
internal fun writeExportFile(
    target: Path,
    bytes: ByteArray,
    write: (Path, ByteArray) -> Unit = { file, content -> file.writeBytes(content) },
) {
    val destination = exportDestination(target)
    val temp = createExportTempFile(destination, extension = "tmp")
    try {
        write(temp, bytes)
        // A cancel interrupts this thread, but the write above ignores that and runs to its end.
        // `runInterruptible` turns this exception into a cancellation, not a failure.
        if (Thread.interrupted()) throw InterruptedException("Export interrupted")
        moveExportIntoPlace(temp, destination)
    } finally {
        runCatching { Files.deleteIfExists(temp) }
    }
}

/**
 * What went wrong, for a failure message. The JDK's own message for some file errors is only a path. When
 * [moveExportIntoPlace] fails, `file` is the hidden temporary file and `otherFile` is the file that the user chose.
 */
internal fun exportErrorDetail(e: Throwable): String = when {
    e is NoSuchFileException && e.reason == null -> "the folder does not exist: ${Path.of(e.file).parent ?: e.file}"
    e is FileSystemException && e.otherFile != null ->
        "cannot write ${e.otherFile}: ${e.reason ?: "it is protected, or another app has it open"}"
    e is AccessDeniedException && e.reason == null -> "no permission to write to ${e.file}"
    e is FileSystemException && e.reason == null -> "${e::class.simpleName}: ${e.message}"
    else -> e.message ?: e::class.simpleName.orEmpty()
}
