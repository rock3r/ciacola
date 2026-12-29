package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.resolveStoryboardWorkspaceRoot
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.declaredDeckId
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDefaultDecksDirectory
import dev.sebastiano.ciacola.document.documentOfWorkingFile
import dev.sebastiano.ciacola.isSameFile
import dev.sebastiano.ciacola.resolveDeckFilePath
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.sanitizeDeckId
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** In each review folder: which deck file the folder belongs to. */
const val REVIEW_OWNER_FILE_NAME = "review-owner.json"

/**
 * The folder that holds the review comments of [deckFile], under [storageRoot]. This is the only place
 * that chooses it: Studio and the review commands must both ask here, or they read different comments.
 *
 * A copy of a deck file keeps the deck's id, so the id alone does not name a folder. The folder of the
 * id ([storyboardDirForDeck]) belongs to one file, which [REVIEW_OWNER_FILE_NAME] in it names. Every
 * other file with the same id has its own folder, `decks/<deckId>@<hash>/`. An id cannot contain `@`, so
 * this is never the folder of another id. The rules, in this order:
 *
 * 1. A folder that names [deckFile] as its owner is the one, whatever its name is.
 * 2. A folder whose owner is gone goes to the file that was moved: the same file on disk, or else the
 *    one with the same name.
 * 3. The folder of the id goes to [deckFile] when its owner is gone, or when it has no owner yet. An
 *    older release wrote no owner. Then the comments say which file they were made on, and that file
 *    gets the folder while it exists. So a copy that is opened first does not take the comments.
 * 4. A single other folder of this id whose owner is gone goes to [deckFile]: a copy that was renamed.
 * 5. Any other file gets a new folder.
 *
 * The id in a deck file can change while Studio has the deck open. Then the deck keeps its folder, and Studio
 * adds the new id to the owner file ([recordDeckId]). Such a folder is one of the new id in the rules above. Under
 * an older id, only the owner itself still finds it, so a copy with the old id does not take the comments.
 *
 * Studio has one [storageRoot] for the whole app. It holds the decks of every checkout of a repository, and
 * a checkout that was deleted is not a deck that was moved. So there, the comments of a file in a
 * repository go only to the same file on disk or to another file in the same checkout.
 *
 * It never deletes, moves or changes comments. It writes owner files, under a lock, so two Studios
 * cannot both take a folder. When the lock does not come free in time, a folder without comments that
 * names no other file could go to another file at the same moment. Then [deckFile] gets a new folder of its
 * own. When it cannot write at all, it still answers with the folder it would claim.
 *
 * Earlier releases kept the comments in `.storyboard` in the workspace or in [launchDir]. The first time
 * that a deck opens, they are copied to its folder ([OldReviewFolders]).
 *
 * For the unpacked deck of a `.ciacola` document, the document is the file that owns the folder.
 * [deckFile] is null for a built-in deck without a file. Such a deck uses the folder of its id. A file
 * that does not exist claims nothing, unless it has old comments. With [createFolder] false, a folder
 * that does not exist yet is created only for old comments. [listedDeck] is the deck that the catalog shows for this id.
 */
internal fun reviewDirForDeckFile(
    storageRoot: Path,
    deckId: String,
    deckFile: Path?,
    createFolder: Boolean = true,
    appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    launchDir: Path = launchFolder(),
    listedDeck: () -> ListedDeck? = { listedDeckFor(deckId) },
): Path {
    val ownerFile = deckFile?.let { documentOfWorkingFile(it) ?: it }
    val idFolder = storyboardDirForDeck(storageRoot, deckId)
    val isForApp = isAppReviewsDir(storageRoot, appPaths)
    val folders = ownerFile?.let { DeckReviewFolders(storageRoot, deckId, realPathOf(it), isForApp, listedDeck) }
    val old = if (isForApp) OldReviewFolders(appPaths, launchDir, deckId, ownerFile, listedDeck) else null
    val found = folders?.find() ?: idFolder
    val isThere = ownerFile != null && Files.isRegularFile(ownerFile)
    old?.copyMissingSettings(found)
    if (old == null || old.toCopy().isEmpty()) {
        if (folders == null || !isThere || folders.isClaimed(found)) return found
        if (!createFolder && !Files.isDirectory(found)) return found
    }
    return try {
        // Decided again under the lock: another Studio can have claimed a folder in the meantime.
        ReviewQueueFile.withLock(storageRoot.resolve("decks").normalize(), CLAIM_LOCK_WAIT) {
            val dir = folders?.find() ?: idFolder
            if (isThere) folders?.claim(dir)
            // A deck file that is gone still gets its old comments, and then it owns the folder.
            if (old?.copyTo(dir) == true && !isThere) folders?.claim(dir)
            dir
        }
    } catch (_: ReviewQueueFile.Busy) {
        if (folders != null && isThere) folders.findWithoutLock(createFolder) else found
    } catch (e: IOException) {
        CiacolaLoggers.Review.warn("Could not record the deck file of the review folder {}: {}", found, e.javaClass.simpleName)
        found
    }
}

/**
 * Writes to [folder], the review folder of [deckFile], that the id of the deck is now [to]. Studio had the deck open
 * when the id changed from [from], so it knows that this still is the same deck. The folder stays where it is, so a
 * comment that somebody writes at the same moment is not lost.
 *
 * It throws [ReviewQueueFile.Busy] when another process holds the lock for too long. Call it off the UI thread.
 *
 * @return `false` when [folder] is not the one of [deckFile] with the id [from], or when it cannot write.
 */
internal fun recordDeckId(storageRoot: Path, folder: Path, deckFile: Path, from: String, to: String): Boolean {
    val ownerFile = realPathOf(documentOfWorkingFile(deckFile) ?: deckFile)
    val isForApp = isAppReviewsDir(storageRoot, CiacolaAppPaths.current())
    val folders = DeckReviewFolders(storageRoot, from, ownerFile, isForApp) { listedDeckFor(from) }
    if (folders.currentIdOf(folder) == sanitizeDeckId(to)) return true
    return try {
        ReviewQueueFile.withLock(storageRoot.resolve("decks").normalize(), CLAIM_LOCK_WAIT) {
            val isOwn = isSameFile(folders.find(), folder)
            if (isOwn) folders.claim(folder, newId = to)
            isOwn
        }
    } catch (e: ReviewQueueFile.Busy) {
        throw e
    } catch (e: IOException) {
        CiacolaLoggers.Review.warn("Could not record the new deck id in the review folder {}: {}", folder, e.javaClass.simpleName)
        false
    }
}

/**
 * The deck that the catalog shows for an id. [files] are the places of its file, best first. It has none
 * when Studio reads a built-in deck from the app itself.
 */
internal class ListedDeck(val files: List<Path>, val isBuiltIn: Boolean)

private fun listedDeckFor(deckId: String): ListedDeck? {
    val entry = DeckCatalog.byIdOrNull(deckId)?.takeIf { it.id == deckId } ?: return null
    entry.externalFilePath?.trim()?.takeIf { it.isNotEmpty() }?.let {
        return ListedDeck(listOf(Path.of(it)), isBuiltIn = false)
    }
    val inDecksFolder = resolveDefaultDecksDirectory()?.resolve("$deckId.deck.json")
    val inRepository = resolveDeckFilePath(
        DeckSource.Resource(entry.resourcePath, entry.assetsResourceDir),
        resolveStoryboardWorkspaceRoot(),
    )?.let { Path.of(it) }
    return ListedDeck(listOfNotNull(inDecksFolder, inRepository).filter { Files.isRegularFile(it) }, isBuiltIn = true)
}

/** The review folders of [deckId], seen from the deck file [file]. */
internal class DeckReviewFolders(
    storageRoot: Path,
    deckId: String,
    private val file: Path,
    isForApp: Boolean,
    private val listedDeck: () -> ListedDeck?,
) {
    /** [ids] are the ids that the deck of [owner] had while it used [dir], the current one first. */
    private class OwnedFolder(val dir: Path, val owner: ReviewFolderOwner, val ids: List<String>)

    private val root: Path = storageRoot.normalize()
    private val idFolder: Path = storyboardDirForDeck(storageRoot, deckId)
    private val decksRoot: Path = storageRoot.resolve("decks").normalize()

    /**
     * Files in here are stored relative to it, so the folders still match when the workspace is moved or
     * copied. The folder of the app belongs to no workspace: every path in it is absolute.
     */
    private val workspace: Path? = if (isForApp) null else workspaceOf(storageRoot)
    private val repository: Path? = if (isForApp) repositoryOf(file) else null
    private val safeId = sanitizeDeckId(deckId)

    fun find(): Path {
        val owned = allFolders().mapNotNull { dir -> readOwner(dir)?.let { OwnedFolder(dir, it, idsOf(dir, it)) } }
            .filter { safeId in it.ids }
        // A command can make a folder for a new id just before Studio records that id. The recorded folder has the comments.
        owned.filter { isSameFile(it.owner.file, file) }
            .minByOrNull { if (it.owner.deckIds.isEmpty()) Int.MAX_VALUE else it.ids.indexOf(safeId) }
            ?.let { return it.dir }

        val isIdFolderFree = readOwner(idFolder) == null
        if (Files.notExists(file)) {
            return if (isIdFolderFree && fileForUnownedIdFolder() == file) idFolder else newFolder()
        }
        // Another file with an older id of the deck is a copy from before the change, not the deck that was moved.
        val gone = owned.filter { it.ids.first() == safeId }.filterNot { isStillThere(it) }
        // The files of a deleted checkout were not moved to another one: each checkout has its own comments.
        val left = gone.filter { it.owner.repository == null || it.owner.repository == repository }
        val number = fileNumberOf(file)
        val moved = gone.filter { number != null && it.owner.fileNumber == number }.singleOrNull()
            ?: left.filter { it.owner.file.fileName == file.fileName }.singleOrNull()
        return when {
            moved != null -> moved.dir
            isIdFolderFree && fileForUnownedIdFolder() == file -> idFolder
            left.any { it.dir == idFolder } -> idFolder
            else -> left.singleOrNull()?.dir ?: newFolder()
        }
    }

    /** Whether [dir] already names [file] as its owner, with nothing to update. */
    fun isClaimed(dir: Path): Boolean {
        val owner = readOwner(dir) ?: return false
        return owner.text == textOf(file) && owner.fileNumber == fileNumberOf(file)
    }

    /** The id that the deck of [dir] has now, as far as the folder says. */
    fun currentIdOf(dir: Path): String = idsOf(dir, readOwner(dir)).first()

    /** Makes [file] the owner of [dir]. [newId] is the id that the deck has from now on, or null when it did not change. */
    fun claim(dir: Path, newId: String? = null) {
        // Comments of an older release stay with the file they were made on, also when a copy is opened first.
        val original = if (dir != idFolder && Files.isDirectory(idFolder) && readOwner(idFolder) == null) {
            fileForUnownedIdFolder()
        } else {
            null
        }
        val before = readOwner(dir)
        val ids = if (newId == null) before?.deckIds.orEmpty() else (listOf(sanitizeDeckId(newId)) + idsOf(dir, before)).distinct()
        writeOwner(dir, file, ids)
        if (original != null) writeOwner(idFolder, original)
    }

    /**
     * The folder for [file] while another process holds the lock. That process can give any folder that does not
     * name its owner to another file. Only a folder with comments is worth that risk: without it, they would seem
     * lost. Any other time, [file] takes the folder with the hash of its own path, which no other file can get.
     */
    fun findWithoutLock(createFolder: Boolean): Path {
        val found = find()
        val isOwn = readOwner(found)?.let { isSameFile(it.file, file) } == true
        if (isOwn || !createFolder || Files.exists(found.resolve(COMMENTS_FILE_NAME))) return found
        val own = newFolder()
        CiacolaLoggers.Review.warn("The review folders are locked, so the deck file gets the folder {}", own)
        try {
            writeOwner(own, file)
        } catch (e: IOException) {
            CiacolaLoggers.Review.warn("Could not record the deck file of the review folder {}: {}", own, e.javaClass.simpleName)
        }
        return own
    }

    /** The file that the folder of the id goes to while it names no owner, or null for a built-in deck without a file. */
    private fun fileForUnownedIdFolder(): Path? {
        val listed = listedDeck()
        val listedFiles = listed?.files.orEmpty().map(::realPathOf)
        val commented = commentedFiles().filter { Files.exists(it) && belongsTo(it) }.map(::realPathOf)
        return commented.firstOrNull { it in listedFiles }
            ?: commented.firstOrNull()
            ?: file.takeIf { it in listedFiles }
            ?: listedFiles.firstOrNull { belongsTo(it) }
            ?: file.takeUnless { listed?.isBuiltIn == true }
    }

    /**
     * Whether the owner of [folder] still is the deck with these comments. The same file on disk is, also when its id
     * changed while no Studio had it open.
     */
    private fun isStillThere(folder: OwnedFolder): Boolean {
        val number = folder.owner.fileNumber
        return (number != null && number == fileNumberOf(folder.owner.file)) || belongsTo(folder.owner.file, folder.ids)
    }

    /**
     * Whether [owner] still is a deck file with one of [ids]. In doubt the answer is yes, because a wrong no gives
     * its comments to another file: the file can be damaged for a moment, or on a disk that is not connected.
     */
    private fun belongsTo(owner: Path, ids: List<String> = listOf(safeId)): Boolean {
        val disk = diskOf(owner)
        if (disk != null && Files.notExists(disk)) return true
        if (Files.notExists(owner)) return false
        // This also looks into a document. Studio asks on the UI thread, but only while the deck file has no folder yet,
        // and the answer is kept until the owner changes.
        val id = declaredDeckId(owner) ?: return true
        return ids.any { it.equals(sanitizeDeckId(id), ignoreCase = true) }
    }

    /** The deck files that the comments in the folder of the id name, oldest comment first. */
    private fun commentedFiles(): List<Path> = runCatching {
        val comments = Json.parseToJsonElement(Files.readString(idFolder.resolve(COMMENTS_FILE_NAME))) as JsonArray
        comments.mapNotNull { comment -> (comment as? JsonObject)?.text("deckFilePath") }.distinct()
            .mapNotNull { text -> runCatching { fileOf(text) }.getOrNull()?.takeIf { it.isAbsolute } }
            .map { documentOfWorkingFile(it) ?: it }
    }.getOrDefault(emptyList())

    /** The folder of the id first, then every other review folder: after an id change, its name has an older id. */
    private fun allFolders(): List<Path> {
        val others = runCatching { Files.list(decksRoot).use { dirs -> dirs.sorted().toList() } }.getOrDefault(emptyList())
        return listOf(idFolder) + (listOf(root) + others).filterNot { isSameFile(it, idFolder) }
    }

    /** The recorded ids of the deck in [dir], the current one first. Without a record, the id is in the name of [dir]. */
    private fun idsOf(dir: Path, owner: ReviewFolderOwner?): List<String> = owner?.deckIds.orEmpty().ifEmpty {
        listOf(if (dir == root) DeckCatalog.FOUNDATION_ID else dir.fileName.toString().substringBefore('@'))
    }

    /** `<id>@<hash>`. A second name is needed when the first one belongs to a deck that has moved away from here. */
    private fun newFolder(): Path = generateSequence(1) { it + 1 }
        .map { n -> decksRoot.resolve("$safeId@${shortHash(if (n == 1) textOf(file) else "${textOf(file)}\n$n")}") }
        .first { readOwner(it) == null }

    private fun textOf(deck: Path): String =
        if (workspace != null && deck.startsWith(workspace)) {
            workspace.relativize(deck).joinToString("/")
        } else {
            deck.toString()
        }

    private fun fileOf(text: String): Path = (workspace?.resolve(text) ?: Path.of(text)).normalize()

    private fun readOwner(dir: Path): ReviewFolderOwner? = readReviewFolderOwner(dir, workspace)

    private fun writeOwner(dir: Path, owner: Path, deckIds: List<String> = emptyList()) {
        val json = buildJsonObject {
            put("deckFile", textOf(owner))
            fileNumberOf(owner)?.let { put("fileNumber", it) }
            if (workspace == null) repositoryOf(owner)?.let { put("repository", it.toString()) }
            if (deckIds.isNotEmpty()) put("deckIds", JsonArray(deckIds.map { JsonPrimitive(it) }))
        }
        ReviewQueueFile.writeAtomically(dir.resolve(REVIEW_OWNER_FILE_NAME), "$json\n")
    }
}

/**
 * The deck file that a review folder belongs to. [repository] is the checkout with the file, in the folder of the app.
 * [deckIds] are the ids that the deck had, the current one first. It is empty while the id never changed.
 */
internal class ReviewFolderOwner(
    val text: String,
    val file: Path,
    val fileNumber: Long?,
    val repository: Path?,
    val deckIds: List<String>,
)

/** Reads who owns the review folder [dir]. A relative path is one in [workspace]. */
internal fun readReviewFolderOwner(dir: Path, workspace: Path?): ReviewFolderOwner? = runCatching {
    val json = Json.parseToJsonElement(Files.readString(dir.resolve(REVIEW_OWNER_FILE_NAME))) as JsonObject
    json.text("deckFile")?.let { text ->
        ReviewFolderOwner(
            text = text,
            file = (workspace?.resolve(text) ?: Path.of(text)).normalize(),
            fileNumber = (json["fileNumber"] as? JsonPrimitive)?.longOrNull,
            repository = json.text("repository")?.let { Path.of(it) },
            deckIds = (json["deckIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        )
    }
}.getOrNull()

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/** The workspace of a `.storyboard` folder. */
internal fun workspaceOf(storyboardDir: Path): Path? = storyboardDir.toAbsolutePath().normalize().parent?.let(::realPathOf)

/** The Git checkout that has [file], if any. In a worktree, `.git` is a file. */
private fun repositoryOf(file: Path): Path? =
    generateSequence(file.parent) { it.parent }.firstOrNull { Files.exists(it.resolve(".git")) }

/** The path without links and, on macOS, with the letter case that the disk has. Also works for a missing file. */
internal fun realPathOf(path: Path): Path {
    val absolute = path.toAbsolutePath().normalize()
    return runCatching { absolute.toRealPath() }.getOrNull()
        ?: runCatching { absolute.parent.toRealPath().resolve(absolute.fileName) }.getOrNull()
        ?: absolute
}

/** The number of the file on its disk. It stays the same when the file is moved. Windows has none here. */
private fun fileNumberOf(file: Path): Long? =
    runCatching { (Files.getAttribute(file, "unix:ino") as Number).toLong() }.getOrNull()

/** The folder where the disk of [file] is mounted, when the path shows it. */
private fun diskOf(file: Path): Path? {
    val depth = when (file.firstOrNull()?.toString()) {
        "Volumes" -> 2 // macOS: /Volumes/<disk>
        "media" -> 3 // Linux: /media/<user>/<disk>
        else -> return file.root
    }
    return if (file.nameCount > depth) file.root?.resolve(file.subpath(0, depth)) else file.root
}

private fun shortHash(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
    .take(HASH_CHARS)

private const val COMMENTS_FILE_NAME = "review-comments.json"
private const val HASH_CHARS = 12

/** Short, because Studio asks for the folder on the UI thread. */
internal val CLAIM_LOCK_WAIT: Duration = Duration.ofSeconds(1)
