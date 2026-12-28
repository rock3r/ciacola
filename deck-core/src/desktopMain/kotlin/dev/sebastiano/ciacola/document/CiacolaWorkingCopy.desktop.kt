package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.deckAssetsFolderOfFile
import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import dev.sebastiano.ciacola.inspector.insights.INSIGHTS_IGNORES_FILE_SUFFIX
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val DECK_FOLDER = "deck"
private const val STATE_FILE = "working-copy.json"
private const val LOCK_FILE = "lock"
private const val INCOMING_PREFIX = "incoming-"
private const val DECK_FILE_SUFFIX = ".deck.json"
private const val ASSETS_FOLDER_SUFFIX = ".assets"
private const val EXTRAS_FOLDER_SUFFIX = ".extras"
private const val BRIEF_FILE_SUFFIX = ".brief.md"
private const val MAX_NAME_LENGTH = 60
private const val NAME_HASH_LENGTH = 12

private val stateJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** What Studio knows about the working copy of a document. It is stored beside the unpacked files. */
@Serializable
internal data class WorkingCopyState(
    /** The real path of the document. */
    val document: String,
    /** The document as last read or written. `null` when that is not known. */
    val sha256: String? = null,
    /** The unpacked files have changes that the document does not have. */
    val notWrittenBack: Boolean = false,
    /** The document that Studio was about to put in place. After a crash, it shows whether that happened. */
    val writingSha256: String? = null,
    /** Studio was replacing the unpacked files with those of the document. */
    val replacing: Boolean = false,
    /** The name of the unpacked deck file. */
    val deckFile: String,
    /** The unpacked files when they were last equal to the document. See [CiacolaWorkingCopy.fingerprint]. */
    val fingerprint: String? = null,
)

/** A document that was unpacked, but is not the working copy yet. [sha256] is the hash of what was unpacked. */
internal class IncomingDeck(val root: Path, val deckFile: Path, val sha256: String) : AutoCloseable {
    @OptIn(ExperimentalPathApi::class)
    override fun close() {
        runCatching { root.deleteRecursively() }
    }
}

/**
 * The unpacked files of one `.ciacola` document, in [folder]:
 *
 * - `deck/` holds the deck file with its images and the files beside it. Studio edits these files.
 * - `working-copy.json` holds the [WorkingCopyState].
 * - `lock` is locked while a Studio has the document open.
 *
 * All functions read or write files, so call them off the UI thread. Except for [tryLock], they need the lock.
 */
internal class CiacolaWorkingCopy(
    /** The real path of the document. */
    val document: Path,
    val folder: Path,
    private val fileOps: AtomicFileOps = NativeAtomicFileOps,
) : AutoCloseable {
    private val deckFolder: Path = folder.resolve(DECK_FOLDER)
    private val stateFile: Path = folder.resolve(STATE_FILE)
    private var channel: FileChannel? = null
    private var lock: FileLock? = null

    /** The stored state, once [loadState], [saveState] or [install] has run. */
    var state: WorkingCopyState? = null
        private set

    val deckFile: Path
        get() = deckFolder.resolve(checkNotNull(state) { "The working copy has no deck yet" }.deckFile)

    /** Whether the files that a write back needs are all there. Without them the document would lose its images. */
    val isIntact: Boolean
        get() = Files.isRegularFile(stateFile) && state != null && Files.isRegularFile(deckFile)

    /** Returns `false` when another Studio has the document open. */
    fun tryLock(): Boolean {
        if (lock?.isValid == true) return true
        Files.createDirectories(folder)
        val opened = FileChannel.open(folder.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val acquired = try {
            opened.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        } catch (e: IOException) {
            opened.close()
            throw e
        }
        if (acquired == null) {
            opened.close()
            return false
        }
        channel = opened
        lock = acquired
        deleteOldIncoming()
        return true
    }

    /** Releases the lock. The files stay. */
    override fun close() {
        runCatching { lock?.release() }
        runCatching { channel?.close() }
        lock = null
        channel = null
    }

    /**
     * Reads the stored state. A state that cannot be read, beside a deck that is still there, counts as a deck with
     * changes of an unknown document, so that these files are never replaced without a question.
     */
    fun loadState(): WorkingCopyState? {
        val stored = try {
            if (Files.isRegularFile(stateFile)) readStateFile(stateFile) else null
        } catch (_: SerializationException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }
        state = stored?.takeIf { it.replacing || Files.isRegularFile(deckFolder.resolve(it.deckFile)) }
            ?: findDeckFile()?.let { WorkingCopyState(document.toString(), notWrittenBack = true, deckFile = it) }
        return state
    }

    private fun findDeckFile(): String? {
        if (!Files.isDirectory(deckFolder)) return null
        return Files.list(deckFolder).use { files ->
            files.filter { Files.isRegularFile(it) }.map { it.fileName.toString() }
                .filter { it.endsWith(DECK_FILE_SUFFIX) }.sorted().findFirst().orElse(null)
        }
    }

    fun saveState(next: WorkingCopyState) {
        val temporary = folder.resolve("$STATE_FILE.tmp")
        fileOps.writeFileAndFsync(temporary, stateJson.encodeToString(WorkingCopyState.serializer(), next).toByteArray())
        Files.move(temporary, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        runCatching { fileOps.fsyncDirectory(folder) }
        state = next
    }

    /**
     * One value for the name, size and time of every unpacked file. It changes when any of them changes. It does not
     * read the files, so it is cheap enough to compare again and again. The files of [DeckFileSync] do not count.
     */
    fun fingerprint(): String = fingerprintOf(filesIn(deckFolder, stem = state?.deckFile?.removeSuffix(DECK_FILE_SUFFIX)))

    fun hasLocalEdits(): Boolean = state?.let { it.notWrittenBack || it.fingerprint != fingerprint() } == true

    /**
     * Moves the images and fonts from every other assets folder into the one that is named after the deck file. That
     * is the only one that Studio uses for a document. The others come from an older version of Studio, or from an
     * agent that named the folder after a new deck id.
     *
     * A file never replaces another one: when the name is taken, it stays where it is. The deck uses the same files as
     * before, so this is no edit. Call it before Studio opens the deck file.
     */
    fun gatherAssets() {
        val before = state ?: return
        val target = deckAssetsFolderOfFile(deckFile)
        val others = unpackedAssetsFolders(deckFile).filter { it != target }
        if (others.isEmpty()) return
        val hadEdits = hasLocalEdits()
        val deckId = runCatching { deckIdIn(Files.readAllBytes(deckFile), before.deckFile) }.getOrNull()
        // A document cannot hold two names such as `Logo.png` and `logo.png`.
        val taken = filesIn(target, stem = null, withHidden = true).keys.mapTo(HashSet(), ::clashKey)
        var changed = 0
        try {
            for (folder in others) changed += replaceLinksWithFiles(folder)
        } catch (e: IOException) {
            // Moving the other files could break the links that are left. A write back finds all of them here too.
            CiacolaLoggers.Deck.warn("Could not replace a link in the assets of {}: {}", deckFile, e::class.simpleName)
            return
        }
        // The stage shows the files of the folder with the deck id, so these go first.
        for (folder in others.sortedByDescending { it.fileName.toString() == "$deckId$ASSETS_FOLDER_SUFFIX" }) {
            for ((name, file) in filesIn(folder, stem = null, withHidden = true)) {
                if (!taken.add(clashKey(name))) continue
                try {
                    val destination = target.resolve(name)
                    Files.createDirectories(destination.parent)
                    Files.move(file, destination)
                    changed++
                    deleteEmptyFolders(file.parent)
                } catch (e: IOException) {
                    // It stays where it is. A write back finds it there too.
                    CiacolaLoggers.Deck.warn("Could not move a file of {} to {}: {}", folder, target, e::class.simpleName)
                }
            }
        }
        if (changed > 0 && !hadEdits) saveState(before.copy(fingerprint = fingerprint()))
    }

    /**
     * Replaces each link in [assets] to another file in [assets] with a copy of that file, and returns how many. A
     * link can hold the full path of its target, so it would point to nothing once the target is in another folder.
     */
    private fun replaceLinksWithFiles(assets: Path): Int {
        val root = assets.toRealPath()
        val links = filesIn(assets, stem = null, withHidden = true).values.filter { file ->
            Files.isSymbolicLink(file) && Files.isRegularFile(file) && file.toRealPath().startsWith(root)
        }
        for (link in links) {
            val temporary = folder.resolve("link-${UUID.randomUUID()}.tmp")
            try {
                Files.copy(link, temporary)
                Files.move(temporary, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
        return links.size
    }

    /**
     * Unpacks a copy of the document into a new folder. It works on a copy, so the hash always belongs to the
     * unpacked files, also when something writes the document at the same time.
     */
    fun readDocument(): IncomingDeck {
        val root = Files.createDirectories(folder.resolve("$INCOMING_PREFIX${UUID.randomUUID()}"))
        try {
            // It keeps its name, because the messages for the user have it.
            val source = Files.createDirectory(root.resolve("source")).resolve(document.fileName.toString())
            Files.copy(document, source)
            val sha256 = sha256OfFile(source)
            val unpacked = unpackDeck(source, root.resolve(DECK_FOLDER), fileOps = fileOps)
            Files.delete(source)
            return IncomingDeck(root, unpacked.deckFile, sha256)
        } catch (e: Throwable) {
            IncomingDeck(root, root, "").close()
            throw e
        }
    }

    /**
     * Makes [incoming] the working copy. Returns `false`, and changes nothing, when the unpacked files are not the
     * ones of [expectedFingerprint] any more. `null` skips this check.
     *
     * The deck file keeps its name, because Studio has it open. It is replaced last, so that the deck never uses an
     * image that is not there yet. When something wrote the deck file in the last moment, [onDisplacedDeck] gets it.
     * When that fails, the deck file with that change stays, and counts as a local edit.
     */
    fun install(incoming: IncomingDeck, expectedFingerprint: String?, onDisplacedDeck: (ByteArray) -> Unit = {}): Boolean {
        val incomingStem = incoming.deckFile.fileName.toString().removeSuffix(DECK_FILE_SUFFIX)
        val stem = state?.deckFile?.removeSuffix(DECK_FILE_SUFFIX) ?: incomingStem
        val deckName = "$stem$DECK_FILE_SUFFIX"
        val deck = deckFolder.resolve(deckName)
        val deckHashBefore = if (Files.exists(deck)) sha256OfFile(deck) else null

        val current = filesIn(deckFolder, stem)
        if (expectedFingerprint != null && fingerprintOf(current) != expectedFingerprint) return false

        val next = TreeMap<String, Path>()
        // A document only holds a hidden file when its deck uses it, so none is left out here.
        for ((name, file) in filesIn(incoming.deckFile.parent, incomingStem, withHidden = true)) {
            next[renamed(name, incomingStem, stem)] = file
        }
        val counted = filesIn(incoming.deckFile.parent, incomingStem).keys.mapTo(HashSet()) { renamed(it, incomingStem, stem) }
        // The files of the deck are replaced. Anything else in the folder stays.
        val (old, others) = current.entries.partition { isPartOfDeck(it.key, stem) }
        val fingerprint = fingerprintOf(others.associate { it.key to it.value } + next.filterKeys { it in counted })
        val done = WorkingCopyState(document.toString(), incoming.sha256, deckFile = deckName, fingerprint = fingerprint)

        val before = state ?: done
        saveState(before.copy(replacing = true))
        Files.createDirectories(deckFolder)
        for ((name, file) in old) {
            if (name !in next) {
                Files.deleteIfExists(file)
                deleteEmptyFolders(file.parent)
            }
        }
        for ((name, file) in next) {
            if (name == deckName) continue
            val target = deckFolder.resolve(name)
            Files.createDirectories(target.parent)
            fileOps.atomicMove(file, target)
        }
        try {
            installDeckFile(next.getValue(deckName), deck, deckHashBefore, onDisplacedDeck)
        } catch (e: Exception) {
            // While the state says "replacing", the next start would replace this change without a question.
            val wasChanged = runCatching { sha256OfFile(deck) }.getOrNull() != deckHashBefore
            if (wasChanged) saveState(before.copy(replacing = false, notWrittenBack = true))
            throw e
        }
        saveState(done)
        return true
    }

    private fun installDeckFile(from: Path, deck: Path, hashBefore: String?, onDisplacedDeck: (ByteArray) -> Unit) {
        if (Files.exists(deck) && fileOps.exchange(from, deck) == AtomicExchangeResult.Success) {
            // Now [from] is the older deck file, and it is deleted after this.
            try {
                if (sha256OfFile(from) != hashBefore) onDisplacedDeck(Files.readAllBytes(from))
            } catch (e: Exception) {
                if (fileOps.exchange(from, deck) != AtomicExchangeResult.Success) fileOps.atomicMove(from, deck)
                throw e
            }
            return
        }
        if (Files.exists(deck) && sha256OfFile(deck) != hashBefore) onDisplacedDeck(Files.readAllBytes(deck))
        fileOps.atomicMove(from, deck)
    }

    private fun deleteEmptyFolders(start: Path) {
        var folder = start
        while (folder != deckFolder && folder.startsWith(deckFolder)) {
            // Fails, as it should, when the folder has files.
            if (runCatching { Files.delete(folder) }.isFailure) return
            folder = folder.parent
        }
    }

    private fun deleteOldIncoming() {
        runCatching {
            Files.newDirectoryStream(folder, "$INCOMING_PREFIX*").use { found -> found.forEach { IncomingDeck(it, it, "").close() } }
        }
    }
}

private fun readStateFile(file: Path): WorkingCopyState =
    stateJson.decodeFromString(WorkingCopyState.serializer(), Files.readString(file))

/** The files beside a deck have its name. The brief has the deck id, which can be another one after the replace. */
private fun renamed(name: String, from: String, to: String): String {
    val root = name.substringBefore('/')
    val suffix = listOf(DECK_FILE_SUFFIX, ASSETS_FOLDER_SUFFIX, EXTRAS_FOLDER_SUFFIX, INSIGHTS_IGNORES_FILE_SUFFIX)
        .firstOrNull { root == "$from$it" } ?: return name
    return to + suffix + name.removePrefix(root)
}

private fun isPartOfDeck(name: String, stem: String): Boolean {
    val root = name.substringBefore('/')
    return root == "$stem$DECK_FILE_SUFFIX" || root == "$stem$EXTRAS_FOLDER_SUFFIX" ||
        root == "$stem$INSIGHTS_IGNORES_FILE_SUFFIX" || root.endsWith(ASSETS_FOLDER_SUFFIX) || root.endsWith(BRIEF_FILE_SUFFIX)
}

/**
 * The files in [folder] by their path relative to it, with `/`. It leaves out what a document never holds: hidden
 * files, but not those that belong to the deck [stem] or that are in its folder of unknown files. An image or a font in
 * an assets folder can have a hidden name too, and an edit of it counts. [withHidden] keeps all hidden files.
 */
private fun filesIn(folder: Path, stem: String?, withHidden: Boolean = false): Map<String, Path> {
    val files = TreeMap<String, Path>()
    if (!Files.isDirectory(folder)) return files
    val extras = folder.resolve("${stem.orEmpty()}$EXTRAS_FOLDER_SUFFIX")

    fun isSkipped(path: Path): Boolean {
        val name = path.fileName.toString()
        return when {
            name == ".DS_Store" -> true
            withHidden || path.parent.startsWith(extras) || !name.startsWith(".") -> false
            isImageOrFont(name) && isInAssetsFolder(folder.relativize(path)) -> false
            else -> path.parent != folder || stem == null || !name.startsWith(stem)
        }
    }

    Files.walkFileTree(
        folder,
        object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir != folder && isSkipped(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!isSkipped(file)) files[folder.relativize(file).joinToString("/")] = file
                return FileVisitResult.CONTINUE
            }

            // A file can go away while Studio looks.
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
        },
    )
    return files
}

private fun isInAssetsFolder(path: Path): Boolean =
    path.nameCount > 1 && path.first().toString().endsWith(ASSETS_FOLDER_SUFFIX)

/** A name such as `._photo.png` is a file that macOS makes beside another one, and no image. */
private fun isImageOrFont(name: String): Boolean =
    !name.startsWith("._") && name.substringAfterLast('.').lowercase() in IMAGE_AND_FONT_EXTENSIONS

private val IMAGE_AND_FONT_EXTENSIONS =
    setOf("png", "apng", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ttf", "otf", "ttc", "otc")

private fun fingerprintOf(files: Map<String, Path>): String {
    val text = StringBuilder()
    for (name in files.keys.sorted()) {
        val stat = TargetStat.readOrNull(files.getValue(name)) ?: continue
        text.append(name).append('\u0000').append(stat.size).append('\u0000')
            .append(stat.modified.to(TimeUnit.NANOSECONDS)).append('\n')
    }
    return SyncFilesHelper.sha256Hex(text.toString().toByteArray(StandardCharsets.UTF_8))
}

/** The path of [document] without links, also when the document itself does not exist. */
internal fun realDocumentPath(document: Path): Path {
    val path = document.toAbsolutePath().normalize()
    return runCatching { path.toRealPath() }
        .recoverCatching { path.parent.toRealPath().resolve(path.fileName) }
        .getOrDefault(path)
}

/** The folder in [dataDir] for the working copy of the document with the real path [document]. Always the same one. */
internal fun workingCopyFolder(dataDir: Path, document: Path): Path {
    val hash = SyncFilesHelper.sha256Hex(document.toString().toByteArray(StandardCharsets.UTF_8)).take(NAME_HASH_LENGTH)
    val name = document.fileName.toString().removeSuffix(CiacolaDocumentFormat.EXTENSION).take(MAX_NAME_LENGTH)
        // Half of an emoji is not valid in a path.
        .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    return dataDir.resolve("documents").resolve("$name-$hash")
}

/**
 * The `.ciacola` document that the unpacked [deckFile] belongs to, or `null` for a deck file of its own.
 *
 * Studio edits the unpacked file, but everything the user sees, and everything Studio stores for the deck, must use
 * the document instead.
 */
fun documentOfWorkingFile(deckFile: Path): Path? {
    val stateFile = stateFileOf(deckFile) ?: return null
    return runCatching { Path.of(readStateFile(stateFile).document) }.getOrNull()
}

/** The state file of the working copy that [deckFile] is in, or `null` for a deck file of its own. */
private fun stateFileOf(deckFile: Path): Path? {
    val folder = deckFile.toAbsolutePath().normalize().parent ?: return null
    if (folder.fileName?.toString() != DECK_FOLDER) return null
    return folder.resolveSibling(STATE_FILE).takeIf { Files.isRegularFile(it) }
}

/**
 * The brief of the deck in [deckFile]: `<deckId>.brief.md` beside it, or `null` when there is none.
 *
 * The unpacked files of a document are all of one deck. So there, a brief that still has an older id of the deck
 * counts too, and the newest one wins. Any other folder can have the briefs of other decks, so there the id must match.
 */
fun existingDeckBrief(deckFile: Path, deckId: String): Path? {
    val file = deckFile.toAbsolutePath().normalize()
    file.resolveSibling("$deckId$BRIEF_FILE_SUFFIX").takeIf { Files.isRegularFile(it) }?.let { return it }
    if (stateFileOf(file) == null) return null
    return Files.list(file.parent).use { files -> files.toList() }
        // macOS makes files such as `._talk.brief.md` beside another one.
        .filter { it.fileName.toString().run { endsWith(BRIEF_FILE_SUFFIX) && !startsWith("._") } && Files.isRegularFile(it) }
        .maxByOrNull { Files.getLastModifiedTime(it) }
}

/**
 * All assets folders beside the unpacked [deckFile] of a document, the newest one first. They are all of one deck,
 * also when their names have an older deck id. Empty for a deck file of its own, because the folders beside it can
 * belong to other decks.
 */
internal fun unpackedAssetsFolders(deckFile: Path): List<Path> {
    val file = deckFile.toAbsolutePath().normalize()
    if (stateFileOf(file) == null) return emptyList()
    return Files.list(file.parent).use { files -> files.toList() }
        .filter { folder ->
            val name = folder.fileName.toString()
            name.endsWith(ASSETS_FOLDER_SUFFIX) && !name.startsWith(".") && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
        }
        .sortedByDescending { Files.getLastModifiedTime(it) }
}

/** Whether [file] has the file name of a `.ciacola` document. */
fun isCiacolaDocument(file: Path): Boolean =
    file.fileName?.toString()?.endsWith(CiacolaDocumentFormat.EXTENSION, ignoreCase = true) == true

/** The message for the user when [error] stopped work on [document]. It never has content of the deck. */
fun documentErrorMessage(document: Path, error: Throwable): String = when {
    error is CiacolaDocumentException && error.reason != Reason.MissingFiles -> error.message
    error is NoSuchFileException -> "${document.fileName} does not exist at ${document.parent}."
    // The second one is how a stream says that it may not create a file. Its message has a temporary name.
    error is AccessDeniedException || error is FileNotFoundException -> "Studio may not read or write ${document.fileName} at ${document.parent}."
    // Its message starts with the path of a file, which can be one of Studio's own.
    error is FileSystemException ->
        "Studio cannot read or write ${document.fileName}: ${error.reason ?: error::class.simpleName}"
    error is IOException -> "Studio cannot read or write ${document.fileName}: ${error.message ?: error::class.simpleName}"
    else -> "Studio cannot read or write ${document.fileName} (${error::class.simpleName})."
}
