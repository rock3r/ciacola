package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * The deck file of an open deck when it is gone: renamed, moved or deleted outside Studio.
 *
 * [DeckFileSync] calls it with its IO lock held. A save never creates the file again, also not one that
 * Studio tries again by itself: only the author does, from the banner, with [create].
 */
internal class MissingDeckFile(
    private val targetFile: Path,
    private val deckDir: Path,
    private val syncDir: Path,
    private val dirLock: SyncDirectoryLock,
    private val fileOps: AtomicFileOps,
    private val clock: SyncClock,
) {
    private var missingSinceMonoMs: Long? = null

    /**
     * The failure to report while the file is gone, or `null` when it is there or cannot be checked. A save that is
     * not finished needs the old file, so then the author cannot make a new one.
     */
    fun failureOrNull(): WriteFailure? {
        if (!Files.notExists(targetFile)) return null
        val journalFile = syncDir.resolve("journal")
        if (!Files.exists(journalFile)) return WriteFailure.FileMissing(folderMissing = !Files.isDirectory(deckDir))
        val txid = SyncFilesHelper.readJournalOrNull(journalFile)?.txid
        val displacedAt = txid?.let { displacedFileOf(it, syncDir, syncDir.resolve("quarantine")) } ?: syncDir
        return WriteFailure.AfterExchange(
            displacedAt = displacedAt.toString(),
            message = "The deck file was moved or deleted before its last save was finished.",
            isFileMissing = true,
        )
    }

    /**
     * Whether the file is gone, but not for long yet. Some programs replace a file by deleting it and
     * writing it again, so an automatic save waits before it reports a missing file.
     */
    fun isMissingOnlyForAMoment(): Boolean {
        if (!Files.notExists(targetFile)) {
            missingSinceMonoMs = null
            return false
        }
        val now = clock.monotonicTimeMillis()
        val since = missingSinceMonoMs ?: now.also { missingSinceMonoMs = it }
        return now - since < MISSING_GRACE_MS
    }

    /** The file is there: the next time it is gone, the wait of [isMissingOnlyForAMoment] starts again. */
    fun markPresent() {
        missingSinceMonoMs = null
    }

    /**
     * Makes the sync folder, its lock and its quarantine folder again when they went away. A new folder
     * can have a lock that another Studio holds. Returns why Studio cannot save in this folder, or `null`
     * when it can.
     */
    fun restoreSyncFolder(): WriteFailure? {
        return try {
            if (!dirLock.isHeld()) dirLock.release() // The lock is on the file that went away.
            if (dirLock.ensureDirectoriesAndAcquire()) null else WriteFailure.BeforeExchange("Another Studio has this deck open.")
        } catch (e: IOException) {
            failedBeforeExchange("Could not create the sync folder", e)
        }
    }

    /**
     * Creates the deck file with [bytes]. They go to a temporary file first, so a crash leaves no half
     * deck file, and the last step fails when a file appeared at the deck's path in the meantime.
     */
    suspend fun create(bytes: ByteArray, afterTmp: suspend () -> Unit): CreateResult {
        // Checked first: making the sync folder would make the deck's folder too.
        if (!Files.isDirectory(deckDir)) return CreateResult.Failed(WriteFailure.FileMissing(folderMissing = true))
        restoreSyncFolder()?.let { return CreateResult.Failed(it) }
        val tmpPath = syncDir.resolve("${UUID.randomUUID()}.tmp")
        return try {
            fileOps.writeFileAndFsync(tmpPath, bytes)
            afterTmp()
            fileOps.moveToNewFile(tmpPath, targetFile)
            CreateResult.Created(syncFailure = syncFolders())
        } catch (_: FileAlreadyExistsException) {
            runCatching { fileOps.deleteIfExists(tmpPath) }
            CreateResult.FileAppeared
        } catch (e: IOException) {
            runCatching { fileOps.deleteIfExists(tmpPath) }
            CreateResult.Failed(
                (failureOrNull() as? WriteFailure.FileMissing)?.takeIf { it.folderMissing }
                    ?: failedBeforeExchange("Could not create the deck file", e),
            )
        }
    }

    private fun syncFolders(): WriteFailure? = try {
        fileOps.fsyncDirectory(deckDir)
        fileOps.fsyncDirectory(syncDir)
        null
    } catch (e: IOException) {
        failedBeforeExchange("The deck file is on disk, but directory sync failed", e)
    }

    sealed interface CreateResult {
        /** The file is there. [syncFailure] says that a power loss could still undo that. */
        data class Created(val syncFailure: WriteFailure?) : CreateResult

        /** Another program put a file at the deck's path first. It is unchanged. */
        data object FileAppeared : CreateResult

        data class Failed(val failure: WriteFailure) : CreateResult
    }

    companion object {
        const val MISSING_GRACE_MS: Long = 2_000L
    }
}
