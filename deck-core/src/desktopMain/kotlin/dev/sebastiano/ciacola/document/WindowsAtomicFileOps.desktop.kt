package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path
import java.util.Locale

/**
 * [AtomicFileOps] for Windows, which cannot swap two files in one step.
 *
 * [exchange] of `A` and `B` is `ReplaceFileW`, with a third name `D` beside `A`, and then a move of `D` to `A`. So `A`
 * is really the file that was at `B` in that moment, as with a swap. When the app or the computer stops in between,
 * the files are in one of these states:
 *
 * | State | `A` | `B` | `D` | [finishInterruptedExchanges] |
 * |---|---|---|---|---|
 * | Not started | new | old | – | nothing to do |
 * | Half | new | **missing** | old | moves `D` back to `B` |
 * | Installed | missing | new | old | moves `D` to `A` |
 * | Finished | old | new | – | nothing to do |
 *
 * The name of `D` is the name of `A`, a hash of the file name of `B`, and [DISPLACED_SUFFIX]. So `D` is found again
 * when only `B` is known. No step ever replaces a file that is at `B`, except `ReplaceFileW` itself, and it keeps it.
 *
 * A virus scanner, a search index or an editor can have a file open for a moment. So each step is tried again for
 * about half a second.
 */
internal class WindowsAtomicFileOps(
    private val calls: WindowsFileCalls,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : AtomicFileOps {

    override fun probeExchangeSupport(syncDir: Path): AtomicExchangeResult {
        val probeA = syncDir.resolve(".exchange-probe-a-${System.nanoTime()}")
        val probeB = syncDir.resolve(".exchange-probe-b-${System.nanoTime()}")
        return try {
            Files.write(probeA, byteArrayOf(1))
            Files.write(probeB, byteArrayOf(2))
            val result = exchange(probeA, probeB)
            // Something looks at the new files. That says nothing about the disk, and a save tries again later.
            if (result is AtomicExchangeResult.Failed && result.errno in BUSY) AtomicExchangeResult.Success else result
        } catch (e: IOException) {
            AtomicExchangeResult.Unsupported("Atomic exchange probe failed: ${e.message}")
        } finally {
            for (file in listOf(probeA, probeB, displacedPathOf(probeA, probeB))) runCatching { deleteIfExists(file) }
        }
    }

    /**
     * After [AtomicExchangeResult.Success], [pathB] is the new file. When Windows then refuses the last move, [pathA]
     * is missing until [finishInterruptedExchanges]. A caller that reads [pathA] gets an [IOException] and knows that
     * the save itself worked.
     *
     * After [AtomicExchangeResult.Failed], [pathB] is as it was. Only when Windows also refuses to move it back is it
     * missing, and then [interruptedExchanges] has it.
     */
    override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
        val displaced = displacedPathOf(pathA, pathB)
        // Windows would replace the file that is there, and it can be the only copy of a version.
        if (isThere(displaced)) {
            try {
                finishExchange(displaced, pathA, pathB, keepAs = null)
            } catch (e: IOException) {
                // Not the message: it has the paths of Studio's own files.
                val reason = (e as? FileSystemException)?.reason?.removeSuffix(".")
                return AtomicExchangeResult.Failed(ERROR_OF_JAVA, if (reason == null) IN_USE_TEXT else "$reason.")
            }
        }
        var attempt = 0
        while (true) {
            val error = calls.replaceFile(replaced = pathB, replacement = pathA, backup = displaced)
            // The files decide, and not the error: they are what the next start finds too.
            val isInstalled = error == WindowsError.NONE || (isThere(displaced) && Files.notExists(pathA) && isThere(pathB))
            if (isInstalled) {
                move(displaced, pathA)
                return AtomicExchangeResult.Success
            }
            // The half state. A file that something else put at B in the meantime stays there.
            if (isThere(displaced) && Files.notExists(pathB)) move(displaced, pathB)
            if (isThere(displaced) || !canPass(error, pathB) || attempt == RETRY_WAITS_MS.size) return resultOf(error, pathB)
            sleep(RETRY_WAITS_MS[attempt++])
        }
    }

    private fun resultOf(error: Int, pathB: Path): AtomicExchangeResult = when {
        error in UNSUPPORTED -> AtomicExchangeResult.Unsupported("ReplaceFileW unsupported on filesystem (errno=$error)")
        error == WindowsError.ACCESS_DENIED && calls.isReadOnly(pathB) ->
            AtomicExchangeResult.Failed(error, "The file is set to read-only.")
        else -> AtomicExchangeResult.Failed(error, textOf(error))
    }

    /** Whether [error] can go away by itself in a moment. A read-only [target] stays read-only. */
    private fun canPass(error: Int, target: Path): Boolean = when (error) {
        WindowsError.ACCESS_DENIED -> !calls.isReadOnly(target)
        WindowsError.DELETE_PENDING -> true
        else -> error in BUSY
    }

    override fun interruptedExchanges(folder: Path, pathB: Path): List<Path> {
        if (!Files.isDirectory(folder)) return emptyList()
        return try {
            Files.newDirectoryStream(folder, "*.${nameHash(pathB)}$DISPLACED_SUFFIX").use { it.toList() }
                // The newest one first: that is the version that was in use last.
                .sortedByDescending { file -> runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L) }
        } catch (_: IOException) {
            emptyList()
        } catch (_: DirectoryIteratorException) {
            emptyList()
        }
    }

    override fun finishInterruptedExchanges(folder: Path, pathB: Path, keepAs: (attempt: Int) -> Path) {
        for (displaced in interruptedExchanges(folder, pathB)) {
            val nameOfA = displaced.fileName.toString().removeSuffix(".${nameHash(pathB)}$DISPLACED_SUFFIX")
            finishExchange(displaced, displaced.resolveSibling(nameOfA), pathB, keepAs)
        }
    }

    /**
     * Moves [displaced] to its place. When both places are taken, something else put a file at [pathB] in the half
     * state. That file stays, and [displaced] gets a name from [keepAs], so that no version is lost.
     */
    private fun finishExchange(displaced: Path, pathA: Path, pathB: Path, keepAs: ((attempt: Int) -> Path)?) {
        var error = WindowsError.NONE
        // Another file can take a place between the look and the move. Then the next look finds the right place.
        repeat(MAX_LOOKS) { look ->
            if (!isThere(displaced)) return
            val place = when {
                // First, because the user must have the file. A can be missing too, after a failed save cleaned up.
                Files.notExists(pathB) -> pathB
                !isThere(pathB) -> throw FileSystemException(pathB.toString(), null, IN_USE_TEXT)
                Files.notExists(pathA) -> pathA
                else -> keepAs?.invoke(look) ?: throw FileSystemException(displaced.toString(), null, IN_USE_TEXT)
            }
            error = move(displaced, place)
            // Another Studio on the same network disk can have moved it.
            if (error == WindowsError.NONE || !isThere(displaced)) return
            if (error !in TAKEN) throw failure(error, displaced, place)
        }
        throw failure(error, displaced, pathB)
    }

    override fun atomicMove(from: Path, to: Path) {
        val error = move(from, to, replaceExisting = true)
        if (error != WindowsError.NONE) throw failure(error, from, to)
    }

    override fun moveToNewFile(from: Path, to: Path) {
        val error = move(from, to)
        if (error != WindowsError.NONE) throw failure(error, from, to)
    }

    private fun move(from: Path, to: Path, replaceExisting: Boolean = false): Int {
        var attempt = 0
        while (true) {
            val error = calls.moveFile(from, to, replaceExisting)
            val canPass = error == WindowsError.ACCESS_DENIED || error == WindowsError.DELETE_PENDING || error in IN_USE
            if (!canPass || attempt == RETRY_WAITS_MS.size) return error
            sleep(RETRY_WAITS_MS[attempt++])
        }
    }

    override fun deleteIfExists(path: Path) {
        retryWhileBusy { Files.deleteIfExists(path) }
    }

    override fun <T> retryWhileBusy(block: () -> T): T {
        for (wait in RETRY_WAITS_MS) {
            try {
                return block()
            } catch (e: FileSystemException) {
                // Java does not give the error number, so this leaves out what surely stays the same.
                val isFinal = e is NoSuchFileException || e is FileAlreadyExistsException || e is NotDirectoryException ||
                    e is DirectoryNotEmptyException || e is AtomicMoveNotSupportedException
                if (isFinal) throw e
            }
            sleep(wait)
        }
        return block()
    }

    override fun writeFileAndFsync(path: Path, bytes: ByteArray) = writeAndForceFile(path, bytes)

    /** Windows cannot do this for a folder, see [fsyncDirectoryOn]. Each move here is on the disk when it returns. */
    override fun fsyncDirectory(dir: Path) = Unit

    private fun failure(error: Int, from: Path, to: Path): IOException {
        val reason = textOf(error).removeSuffix(".")
        val failure = when (error) {
            WindowsError.FILE_NOT_FOUND, WindowsError.PATH_NOT_FOUND -> NoSuchFileException(from.toString(), to.toString(), reason)
            WindowsError.ACCESS_DENIED -> AccessDeniedException(from.toString(), to.toString(), reason)
            WindowsError.NOT_SAME_DEVICE -> AtomicMoveNotSupportedException(from.toString(), to.toString(), reason)
            in TAKEN -> FileAlreadyExistsException(from.toString(), to.toString(), reason)
            else -> FileSystemException(from.toString(), to.toString(), reason)
        }
        // For the log, see [technicalCauseOf]. The reason itself can reach the screen.
        failure.initCause(IOException("errno=$error"))
        return failure
    }

    companion object {
        /** The end of the name of a file that [exchange] took out of its place. */
        const val DISPLACED_SUFFIX = ".displaced"

        /** 630 ms in all. */
        internal val RETRY_WAITS_MS = longArrayOf(10L, 20L, 40L, 80L, 160L, 320L)

        private const val MAX_LOOKS = 20
        private const val NAME_HASH_LENGTH = 12
        private const val ERROR_OF_JAVA = -1

        private val IN_USE = setOf(WindowsError.SHARING_VIOLATION, WindowsError.LOCK_VIOLATION)
        private val BUSY = IN_USE + setOf(
            WindowsError.UNABLE_TO_REMOVE_REPLACED,
            WindowsError.UNABLE_TO_MOVE_REPLACEMENT,
            WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2,
        )
        private val TAKEN = setOf(WindowsError.FILE_EXISTS, WindowsError.ALREADY_EXISTS)

        /** The disk cannot do it at all, so another attempt cannot help. */
        private val UNSUPPORTED = setOf(
            WindowsError.INVALID_FUNCTION,
            WindowsError.NOT_SAME_DEVICE,
            WindowsError.NOT_SUPPORTED,
            WindowsError.CALL_NOT_IMPLEMENTED,
        )

        internal const val IN_USE_TEXT = "Another program is using the file."

        /** A user can read this text. The number goes only to the log. */
        internal fun textOf(error: Int): String = when (error) {
            in BUSY, WindowsError.DELETE_PENDING -> IN_USE_TEXT
            WindowsError.ACCESS_DENIED -> "Another program is using the file, or Ciacola has no permission to change it."
            WindowsError.DISK_FULL, WindowsError.HANDLE_DISK_FULL -> "There is not enough space on the disk."
            WindowsError.FILE_NOT_FOUND, WindowsError.PATH_NOT_FOUND -> "The file or its folder is not there."
            else -> "Windows could not replace the file."
        }

        /** Where [exchange] puts the file that was at [pathB], until it can go to [pathA]. */
        internal fun displacedPathOf(pathA: Path, pathB: Path): Path =
            pathA.resolveSibling("${pathA.fileName}.${nameHash(pathB)}$DISPLACED_SUFFIX")

        /** Windows ignores upper and lower case in a name, so the hash does too. */
        private fun nameHash(file: Path): String = SyncFilesHelper
            .sha256Hex(file.fileName.toString().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)).take(NAME_HASH_LENGTH)

        private fun isThere(file: Path): Boolean = Files.exists(file)
    }
}
