package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The computer stops here. It is no [Exception], so nothing in Studio can catch it and clean up. */
internal class PowerLoss : Error("The computer stopped")

/** Where a save on Windows can stop. */
internal enum class ReplaceStep { NotStarted, HalfWay, Installed, Finished }

/**
 * [WindowsFileCalls] on real files, for tests on any system. It does the steps of `ReplaceFileW` one by one. It can
 * stop after each step, and it can answer with any error of Windows.
 */
internal class FakeWindows : WindowsFileCalls {
    /** The next answers of [replaceFile]. After them, it works. With 1177, the old file has the backup name already. */
    val replaceErrors = ArrayDeque<Int>()

    /** An error for a move, or `null` when it works. */
    var moveError: (from: Path, to: Path) -> Int? = { _, _ -> null }
    var stopAfter: ReplaceStep? = null
    var readOnly: Path? = null
    var replaceCalls = 0
        private set
    var hasStopped = false
        private set
    val waits = mutableListOf<Long>()

    /** Runs in the half state, when nothing is at the place of the replaced file. */
    var onHalfWay: () -> Unit = {}

    /** The file code of Studio on this Windows. A computer that stopped does not clean up either. */
    val ops: AtomicFileOps = object : AtomicFileOps by WindowsAtomicFileOps(this@FakeWindows, sleep = { waits.add(it) }) {
        override fun deleteIfExists(path: Path) {
            if (hasStopped) throw PowerLoss()
            Files.deleteIfExists(path)
        }
    }

    private fun reached(step: ReplaceStep) {
        if (stopAfter != step) return
        hasStopped = true
        throw PowerLoss()
    }

    override fun replaceFile(replaced: Path, replacement: Path, backup: Path): Int {
        replaceCalls++
        reached(ReplaceStep.NotStarted)
        if (isReadOnly(replaced)) return WindowsError.ACCESS_DENIED
        val error = replaceErrors.removeFirstOrNull()
        if (error != null && error != WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2) return error
        if (!Files.exists(replaced) || !Files.exists(replacement)) return WindowsError.FILE_NOT_FOUND
        Files.move(replaced, backup, StandardCopyOption.REPLACE_EXISTING)
        reached(ReplaceStep.HalfWay)
        onHalfWay()
        if (error != null) return error
        Files.move(replacement, replaced, StandardCopyOption.REPLACE_EXISTING)
        reached(ReplaceStep.Installed)
        return WindowsError.NONE
    }

    override fun moveFile(from: Path, to: Path, replaceExisting: Boolean): Int {
        moveError(from, to)?.let { return it }
        if (!Files.exists(from)) return WindowsError.FILE_NOT_FOUND
        if (!Files.isDirectory(to.toAbsolutePath().parent)) return WindowsError.PATH_NOT_FOUND
        if (!replaceExisting && Files.exists(to)) return WindowsError.ALREADY_EXISTS
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        if (from.toString().endsWith(WindowsAtomicFileOps.DISPLACED_SUFFIX)) reached(ReplaceStep.Finished)
        return WindowsError.NONE
    }

    override fun isReadOnly(file: Path): Boolean = file == readOnly
}
