package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.copyDamagedStateFile
import dev.sebastiano.ciacola.core.paths.migrateLegacyStateFile
import dev.sebastiano.ciacola.core.paths.reviewsDir
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import dev.sebastiano.ciacola.decks.DeckReviewCli
import dev.sebastiano.ciacola.isSameFile
import dev.sebastiano.ciacola.review.ReviewClaims
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewConfig
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.review.SlideReviewComment
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** In the folder with the review folders: which old folders were copied, and where to. */
internal const val COPIED_FOLDERS_FILE_NAME = "review-copied-folders.json"

/**
 * The review folders that earlier releases kept for one deck in `.storyboard`, in the workspace or in the
 * launch folder. [copyTo] brings their comments to the review folder in the app data folder.
 *
 * Each old folder is copied once, for one deck. [COPIED_FOLDERS_FILE_NAME] records it, so a comment that
 * the author deletes later does not come back. The new folder can have comments already, for example
 * because the deck was opened from another workspace first. Then the old comments are added to them, and
 * a comment that is in both keeps its new state. The old files stay as they are.
 *
 * An old folder that cannot be read or copied is not recorded, and the next start tries again. The settings are in
 * another folder, so they can fail alone. Then only they are tried again ([copyMissingSettings]).
 *
 * While the record exists but cannot be read, nothing is copied: a second copy would bring back deleted comments.
 * A record that is not valid JSON never gets better, so then the folders are copied again, and the damaged record
 * stays next to the new one.
 *
 * [deckFile] is null for a built-in deck without a file, and for a deck whose file nobody knows.
 */
internal class OldReviewFolders(
    private val appPaths: CiacolaAppPaths,
    launchDir: Path,
    private val deckId: String,
    private val deckFile: Path?,
    private val listedDeck: () -> ListedDeck?,
) {
    private class OldFolder(val dir: Path, val workspace: Path?) {
        val key: String = realPathOf(dir).toString()
        val comments: Path = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
    }

    private val storyboardDirs = oldStoryboardDirs(launchDir)
    private val copiedFile: Path = appPaths.reviewsDir.resolve(COPIED_FOLDERS_FILE_NAME)

    /** The old folders that still have something to copy for this deck. */
    fun toCopy(): List<Path> = foldersToCopy().map { it.dir }

    private fun foldersToCopy(): List<OldFolder> {
        val existing = storyboardDirs.filter { Files.isDirectory(it) }
        if (existing.isEmpty()) return emptyList()
        val copied = readCopiedOrNull() ?: return emptyList()
        return existing.mapNotNull(::oldFolderIn)
            .distinctBy { it.key }
            .filter { it.key !in copied && (listOf(it.comments) + configFilesOf(it.dir)).any { file -> Files.isRegularFile(file) } }
    }

    /** The folder that an earlier release would use for this deck. */
    private fun oldFolderIn(storyboardDir: Path): OldFolder? {
        val workspace = workspaceOf(storyboardDir)
        if (deckFile != null) {
            val folders = DeckReviewFolders(storyboardDir, deckId, realPathOf(deckFile), isForApp = false, listedDeck)
            return OldFolder(folders.find(), workspace)
        }
        // Without a file the deck uses the folder of its id, unless that one belongs to another deck by now.
        val old = storyboardDirForDeck(storyboardDir, deckId)
        val oldOwner = readReviewFolderOwner(old, workspace)
        val newOwner = readReviewFolderOwner(storyboardDirForDeck(appPaths.reviewsDir, deckId), workspace = null)
        val isFree = newOwner == null || (oldOwner != null && isSameFile(oldOwner.file, newOwner.file))
        return if (isFree) OldFolder(old, workspace) else null
    }

    /**
     * Copies the old folders to [target]. The caller holds the lock of all review folders. A failure is
     * logged and does not throw, because the deck must open anyway.
     *
     * @return whether at least one folder was copied.
     */
    fun copyTo(target: Path): Boolean = foldersToCopy().count { old ->
        try {
            // The lock of the queue too: another Studio can be saving a comment in this folder.
            ReviewQueueFile.withLock(target, CLAIM_LOCK_WAIT) { copy(old, target) }
            CiacolaLoggers.Review.info("Copied the review folder {} to {}; the old files stay in place", old.dir, target)
            true
        } catch (e: IOException) {
            CiacolaLoggers.Review.warn("Could not copy the review folder {} to {}: {}", old.dir, target, e.javaClass.simpleName)
            false
        }
    } > 0

    /**
     * Copies the settings of the old folders whose comments are in [target] already, while [target] has none. It
     * leaves the comments alone: one that the author deleted would come back.
     */
    fun copyMissingSettings(target: Path) {
        if (Files.exists(settingsFileOf(target))) return
        val existing = storyboardDirs.filter { Files.isDirectory(it) }
        if (existing.isEmpty()) return
        val copied = readCopiedOrNull() ?: return
        existing.mapNotNull(::oldFolderIn).filter { copied[it.key] == target.toString() }.any { copySettings(it, target) }
    }

    private fun copySettings(old: OldFolder, target: Path): Boolean = configFilesOf(old.dir).any { file ->
        migrateLegacyStateFile(file, settingsFileOf(target), CiacolaLoggers.Review) { raw ->
            json.decodeFromString<ReviewConfig>(raw)
            true
        }
    }

    private fun settingsFileOf(folder: Path): Path =
        appPaths.storyboardStateDir(folder).resolve(ReviewCommentStore.CONFIG_FILE_NAME)

    private fun copy(old: OldFolder, target: Path) {
        // Before anything is written: without the record, this copy could not be recorded.
        val record = ReviewQueueFile.readTextOrNull(copiedFile)
        val copied = record?.let(::parseCopiedOrNull)
        copySettings(old, target)
        val oldComments = readComments(old.comments)
        val commentsFile = target.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        val present = readComments(commentsFile)
        val presentIds = present.mapTo(mutableSetOf()) { it.id }
        val added = oldComments.filter { presentIds.add(it.id) }
        if (added.isNotEmpty()) {
            val captures = target.resolve(CAPTURES_DIR_NAME)
            copyCaptures(old.dir.resolve(CAPTURES_DIR_NAME), captures)
            // Before the comments: without its claim, a waiting agent would take a comment a second time.
            copyClaims(old, target, added.mapTo(mutableSetOf()) { it.id })
            val moved = added.map { it.withNewPaths(old, captures) }
            ReviewQueueFile.writeAtomically(commentsFile, json.encodeToString(present + moved) + "\n")
        }
        copyOwner(old, target)
        if (record != null && copied == null) copyDamagedStateFile(copiedFile)
        ReviewQueueFile.writeAtomically(copiedFile, json.encodeToString(copied.orEmpty() + (old.key to target.toString())) + "\n")
    }

    private fun SlideReviewComment.withNewPaths(old: OldFolder, captures: Path): SlideReviewComment {
        val capture = screenshotPath?.let { text -> runCatching { Path.of(text) }.getOrNull() }
            ?.takeIf { it.parent?.fileName?.toString() == CAPTURES_DIR_NAME }
            ?.let { captures.resolve(it.fileName.toString()).toAbsolutePath() }
            ?.takeIf { Files.isRegularFile(it) }
        // A path in the old folder could be relative to its workspace. The new folder has no workspace.
        val file = deckFilePath?.takeIf { it.isNotBlank() }
            ?.let { text -> runCatching { old.workspace?.resolve(text)?.normalize()?.toString() }.getOrNull() }
        return copy(screenshotPath = capture?.toString() ?: screenshotPath, deckFilePath = file ?: deckFilePath)
    }

    private fun copyClaims(old: OldFolder, target: Path, commentIds: Set<String>) {
        val claims = ReviewClaims.read(old.dir.resolve(ReviewClaims.FILE_NAME)) {}.filter { it.id in commentIds }
        if (claims.isEmpty()) return
        val file = target.resolve(ReviewClaims.FILE_NAME)
        ReviewClaims.write(file, ReviewClaims.read(file) {} + claims)
    }

    /** A capture that cannot be copied is no reason to leave the comments behind: they keep its old path. */
    private fun copyCaptures(from: Path, to: Path) {
        val files = runCatching { Files.list(from).use { it.toList() } }.getOrDefault(emptyList())
        for (file in files.filter { Files.isRegularFile(it) }) {
            try {
                Files.createDirectories(to)
                val temporary = Files.createTempFile(to, ".copy-", ".tmp")
                try {
                    Files.newOutputStream(temporary).use { Files.copy(file, it) }
                    Files.move(temporary, to.resolve(file.fileName.toString()))
                } finally {
                    Files.deleteIfExists(temporary)
                }
            } catch (_: FileAlreadyExistsException) {
                // Copied before, by a run that stopped halfway.
            } catch (e: IOException) {
                CiacolaLoggers.Review.warn("Could not copy the capture {}: {}", file, e.javaClass.simpleName)
            }
        }
    }

    /** For a deck whose file nobody named: the new folder then still belongs to the file that the old one names. */
    private fun copyOwner(old: OldFolder, target: Path) {
        if (deckFile != null) return
        val owner = readReviewFolderOwner(old.dir, old.workspace) ?: return
        if (readReviewFolderOwner(target, workspace = null) != null) return
        DeckReviewFolders(appPaths.reviewsDir, deckId, owner.file, isForApp = true, listedDeck).claim(target)
    }

    /** The review settings of the folder [dir], newest place first. */
    private fun configFilesOf(dir: Path): List<Path> =
        listOf(settingsFileOf(dir), dir.resolve(ReviewCommentStore.CONFIG_FILE_NAME))

    /** Throws when the file is damaged. An empty list would look like a queue without comments. */
    private fun readComments(file: Path): List<SlideReviewComment> {
        val text = ReviewQueueFile.readTextOrNull(file)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return try {
            json.decodeFromString<List<SlideReviewComment>>(text)
        } catch (e: SerializationException) {
            throw ReviewQueueFile.Unreadable(file, e)
        } catch (e: IllegalArgumentException) {
            throw ReviewQueueFile.Unreadable(file, e)
        }
    }

    /** What was copied before, or `null` when the record exists but cannot be read. Then nobody knows. */
    private fun readCopiedOrNull(): Map<String, String>? = try {
        ReviewQueueFile.readTextOrNull(copiedFile)?.let(::parseCopiedOrNull).orEmpty()
    } catch (e: IOException) {
        CiacolaLoggers.Review.warn("Could not read {}, so no old review folder is copied: {}", copiedFile, e.javaClass.simpleName)
        null
    }

    /** `null` when [text] is not a record of copied folders. */
    private fun parseCopiedOrNull(text: String): Map<String, String>? =
        runCatching { json.decodeFromString<Map<String, String>>(text) }.getOrNull()

    private companion object {
        const val CAPTURES_DIR_NAME = "review-captures"

        val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
