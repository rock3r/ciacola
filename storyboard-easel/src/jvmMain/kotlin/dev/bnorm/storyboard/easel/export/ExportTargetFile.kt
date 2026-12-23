package dev.bnorm.storyboard.easel.export

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.writeBytes

/**
 * The file an export to [target] writes: [target] itself, or the file it points to when it is a
 * symbolic link, so that the link stays a link.
 */
internal fun exportDestination(target: Path): Path {
    val absolute = target.toAbsolutePath()
    return if (Files.isSymbolicLink(absolute)) runCatching { absolute.toRealPath() }.getOrDefault(absolute) else absolute
}

/**
 * Creates an empty, hidden file next to [destination] for an export to write before it takes the final
 * name. It gets the permissions of any new file: `Files.createTempFile` would make the finished export
 * readable by its owner only. A [destination] that may not be overwritten fails here.
 */
internal fun createExportTempFile(destination: Path, extension: String): Path {
    if (Files.exists(destination) && !Files.isWritable(destination)) throw AccessDeniedException(destination.toString())
    val parent = destination.parent ?: throw IOException("Invalid output path: $destination")
    return try {
        Files.createFile(parent.resolve(".storyboard-export-${UUID.randomUUID()}.$extension"))
    } catch (_: AccessDeniedException) {
        throw AccessDeniedException(parent.toString())
    }
}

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

/** What went wrong, for a failure message. The JDK's own message for some file errors is only a path. */
internal fun exportErrorDetail(e: Throwable): String = when {
    e is AccessDeniedException && e.reason == null -> "no permission to write to ${e.file}"
    e is NoSuchFileException && e.reason == null -> "the folder does not exist: ${Path.of(e.file).parent ?: e.file}"
    e is FileSystemException && e.reason == null -> "${e::class.simpleName}: ${e.message}"
    else -> e.message ?: e::class.simpleName.orEmpty()
}
