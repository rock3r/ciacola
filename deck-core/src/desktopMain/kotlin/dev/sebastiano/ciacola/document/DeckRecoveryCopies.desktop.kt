package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

/** The label of a recovery copy that Studio makes when it closes a deck with edits that it could not save. */
const val CLOSE_RECOVERY_LABEL: String = "close-recovery"

/** The file in a recovery folder that has the full path of the deck file of these copies. */
private const val DECK_PATH_FILE = ".deck-path"

/** The file in a recovery folder that names the copies that the author has seen or dismissed. */
private const val SEEN_COPIES_FILE = ".seen-copies"

private const val MAX_SEEN_NAMES = 100
private const val MAX_COPIES_TO_COMPARE = 3
private const val MAX_OTHER_FOLDERS = 100
private const val MAX_OTHER_COPIES = 300
private const val ID_FIRST_READ_BYTES = 4 * 1024
private const val ID_READ_LIMIT_BYTES = 64 * 1024

/** A recovery copy of the same deck, made while the deck file had another name or was in another folder. */
data class OtherPathRecoveryCopy(
    val file: Path,
    /** The name that the deck file had. */
    val deckFileName: String,
    /** The folder of the deck file, or `null` for a copy of an older version, which did not store it. */
    val deckFolder: String?,
)

/** The regular files in [folder], in order of name. Studio's own files there start with a dot and are left out. */
internal fun recoveryCopiesIn(folder: Path): List<Path> {
    if (!Files.isDirectory(folder)) return emptyList()
    return Files.list(folder).use { stream ->
        stream.filter { Files.isRegularFile(it) && !it.fileName.toString().startsWith(".") }.sorted().toList()
    }
}

/**
 * Stores the path of [targetFile] in its recovery [folder], so its copies can say where they come from after a
 * move. For the unpacked deck of a `.ciacola` document, that is the document.
 */
internal fun storeDeckPath(folder: Path, targetFile: Path) {
    val path = (documentOfWorkingFile(targetFile) ?: targetFile).toAbsolutePath().normalize().toString()
    val file = folder.resolve(DECK_PATH_FILE)
    try {
        if (!Files.exists(file) || Files.readString(file) != path) Files.writeString(file, path)
    } catch (_: IOException) {
        // Only a label needs it.
    }
}

/**
 * The recovery copies of this deck that Studio made under another file name or in another folder,
 * newest first. A copy belongs to this deck when it has the deck's id. A duplicate of a deck can have
 * the same id, so a copy can also come from a duplicate.
 *
 * Reads the start of each file only, and at most [MAX_OTHER_COPIES] files. A copy with its id after
 * the first [ID_READ_LIMIT_BYTES] bytes is not found. Blocks: call it off the UI thread. It never
 * changes these folders.
 */
fun DeckFileSync.recoveryCopiesOfOtherPaths(): List<OtherPathRecoveryCopy> = orEmptyOnFailure("find older recovery copies") {
    if (!Files.isDirectory(recoveryRootDir)) return@orEmptyOnFailure emptyList()
    val id = if (store.load == DeckLoadState.Loaded) store.committedDocument.id else readDeckId(targetFile)
    if (id.isNullOrBlank()) return@orEmptyOnFailure emptyList()
    val ownFolders = setOf(recoveryDir, SyncFilesHelper.sharedRecoveryDir(recoveryRootDir, targetFile))
    val folders = Files.list(recoveryRootDir).use { stream ->
        stream.filter { it !in ownFolders && Files.isDirectory(it) }.toList()
    }
    folders.sortedByDescending(::modifiedMillis).take(MAX_OTHER_FOLDERS)
        .flatMap { folder -> orEmptyOnFailure("read a recovery folder") { recoveryCopiesIn(folder) } }
        .sortedByDescending(::modifiedMillis)
        .take(MAX_OTHER_COPIES)
        .filter { readDeckId(it) == id }
        .map { copy ->
            val deckFile = storedDeckPath(copy.parent)
            OtherPathRecoveryCopy(
                file = copy,
                deckFileName = deckFile?.fileName?.toString() ?: deckFileNameOf(copy.parent),
                deckFolder = deckFile?.parent?.toString(),
            )
        }
}

/**
 * The recovery copies with edits that the deck file does not have, newest first. Studio offers them
 * once the deck is open. A copy counts when all of this is true:
 *
 * - It has edits that Studio could not save: a copy from close ([CLOSE_RECOVERY_LABEL]), or the new
 *   version of a save that a crash stopped ([crashCopies]).
 * - The deck file did not change after it. A later save or outside edit means that work went on without it.
 * - It can be read, and its deck is not equal to the deck in the file.
 * - The author has not opened or dismissed it ([rememberSeenCopies]).
 *
 * The answer comes only from the files, so it is the same each time the deck opens.
 *
 * It says nothing when another program changed only the date of the deck file, or when the deck file
 * was renamed or moved. The recovery picker still lists the copy then. Blocks: call it off the UI thread.
 */
suspend fun DeckFileSync.recoveryCopiesWithUnsavedEdits(): List<Path> = orEmptyOnFailure("compare the recovery copies") {
    if (store.load != DeckLoadState.Loaded) return@orEmptyOnFailure emptyList()
    if (Files.isDirectory(recoveryDir)) storeDeckPath(recoveryDir, targetFile)
    val fileChanged = Files.getLastModifiedTime(targetFile)
    val seen = seenCopyNames()
    val fromClose = closeCopies().filter { (_, savedAt) -> savedAt >= fileChanged.toMillis() }
    val candidates = (fromClose + crashCopies(fileChanged))
        .filter { (copy, _) -> copy.fileName.toString() !in seen }
        .sortedByDescending { (_, savedAt) -> savedAt }
        .take(MAX_COPIES_TO_COMPARE)
        .map { (copy, _) -> copy }
    if (candidates.isEmpty()) return@orEmptyOnFailure emptyList()
    val inFile = readDocument(targetFile) ?: return@orEmptyOnFailure emptyList()
    candidates.filter { copy ->
        Files.mismatch(copy, targetFile) != -1L && readDocument(copy).let { it != null && it != inFile }
    }
}

/** Whether Studio can offer [copy] by itself, as [recoveryCopiesWithUnsavedEdits] does. */
fun DeckFileSync.isCopyOfUnsavedEdits(copy: Path): Boolean =
    (copy.parent == quarantineDir && SyncFilesHelper.parseQuarantineFileName(copy.fileName.toString())?.third in UnsavedKinds) ||
        (copy.parent == recoveryDir && closeCopySavedAt(copy) != null)

/** Makes sure that Studio does not offer [copies] again. Blocks: call it off the UI thread. */
fun DeckFileSync.rememberSeenCopies(copies: List<Path>) {
    try {
        val names = (seenCopyNames() + copies.map { it.fileName.toString() }).distinct().takeLast(MAX_SEEN_NAMES)
        Files.createDirectories(recoveryDir)
        Files.write(recoveryDir.resolve(SEEN_COPIES_FILE), names)
    } catch (e: IOException) {
        CiacolaLoggers.Deck.warn("Could not store which recovery copies were seen: {}", e::class.simpleName)
    }
}

private fun DeckFileSync.seenCopyNames(): List<String> {
    val file = recoveryDir.resolve(SEEN_COPIES_FILE)
    return if (Files.isRegularFile(file)) Files.readAllLines(file) else emptyList()
}

private fun DeckFileSync.closeCopies(): List<Pair<Path, Long>> =
    recoveryCopiesIn(recoveryDir).mapNotNull { copy -> closeCopySavedAt(copy)?.let { copy to it } }

/** The time in the name of a copy that Studio made at close, or `null` for another file. */
private fun closeCopySavedAt(copy: Path): Long? {
    val name = copy.fileName.toString()
    return if ("-$CLOSE_RECOVERY_LABEL-" in name) name.substringBefore('-').toLongOrNull() else null
}

/** The kinds of quarantine files that can have edits of Studio that never reached the deck file. */
private val UnsavedKinds = setOf(QuarantineKind.Mine, QuarantineKind.Unknown)

/**
 * The versions that a crash kept out of the deck file, with the time of their save. The deck file last
 * changed at [fileChanged], and none of these is older.
 *
 * The time in a quarantine name is the time when Studio opened the deck again. The time of the save is
 * the modification time of the file, which a rename keeps.
 *
 * A [QuarantineKind.Base] file is the version before a finished save, so it is no candidate. Neither is
 * a [QuarantineKind.Theirs] file, a version that a save of Studio replaced. While the deck file is still
 * that save, the conflict banner offers it on each open, until the author chooses. After that, work
 * went on without it.
 */
private suspend fun DeckFileSync.crashCopies(fileChanged: FileTime): List<Pair<Path, Long>> {
    val entries = listQuarantineEntries(includeDismissed = false).filter { it.kind in UnsavedKinds }
    if (entries.isEmpty()) return emptyList()
    val fileHash = SyncFilesHelper.readTargetHashOrNull(targetFile) ?: return emptyList()
    return entries.mapNotNull { entry ->
        val savedAt = try {
            Files.getLastModifiedTime(entry.path)
        } catch (_: IOException) {
            return@mapNotNull null
        }
        entry.path.takeIf { isStillUnsaved(entry, savedAt, fileChanged, fileHash) }?.let { it to savedAt.toMillis() }
    }
}

/**
 * Whether the deck file is still the one that the stopped save of [entry] wanted to replace. The data
 * of the save has the hash of that file. A crash can come before Studio wrote this data. Then only the
 * times are left, and with equal times the order is not known, so the answer is no.
 */
private fun DeckFileSync.isStillUnsaved(entry: QuarantineEntry, savedAt: FileTime, fileChanged: FileTime, fileHash: String): Boolean {
    val save = SyncFilesHelper.readMetaOrNull(quarantineDir, entry.txid) ?: return savedAt > fileChanged
    return savedAt >= fileChanged && fileHash == save.baseHash && SyncFilesHelper.readTargetHashOrNull(entry.path) == save.newHash
}

private fun readDocument(file: Path): DeckDocument? = try {
    JsonMergePatch.strictJson.decodeFromString(DeckDocument.serializer(), Files.readString(file))
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null // A damaged file, or one in a newer format. SerializationException is one of these.
}

private fun modifiedMillis(file: Path): Long = try {
    Files.getLastModifiedTime(file).toMillis()
} catch (_: IOException) {
    0L
}

private fun storedDeckPath(folder: Path): Path? = runCatching {
    folder.resolve(DECK_PATH_FILE).takeIf { Files.isRegularFile(it) }?.let { Path.of(Files.readString(it)) }
}.getOrNull()

private val PathHashSuffix = Regex("-[0-9a-f]{8}$")

private fun deckFileNameOf(recoveryFolder: Path): String =
    recoveryFolder.fileName.toString().replace(PathHashSuffix, "") + ".deck.json"

/** The deck id in [file], from the start of the file only, or `null` when it is not there. */
internal fun readDeckId(file: Path): String? = try {
    Files.newInputStream(file).use { input ->
        val first = input.readNBytes(ID_FIRST_READ_BYTES)
        topLevelId(String(first, StandardCharsets.UTF_8)) ?: if (first.size < ID_FIRST_READ_BYTES) {
            null
        } else {
            val more = input.readNBytes(ID_READ_LIMIT_BYTES - ID_FIRST_READ_BYTES)
            topLevelId(String(first + more, StandardCharsets.UTF_8))
        }
    }
} catch (_: IOException) {
    null
}

/** The string value of `"id"` in the root object of [json], which can be cut off after any character. */
internal fun topLevelId(json: String): String? {
    var depth = 0
    var key: String? = null
    var inValue = false
    var index = 0
    while (index < json.length) {
        when (json[index]) {
            '{', '[' -> depth++
            '}', ']' -> depth--
            ':' -> if (depth == 1) inValue = true
            ',' -> if (depth == 1) inValue = false
            '"' -> {
                val end = endOfString(json, index) ?: return null
                if (depth == 1 && !inValue) {
                    key = json.substring(index + 1, end)
                } else if (depth == 1 && key == "id") {
                    return stringValue(json.substring(index, end + 1))
                }
                index = end
            }
        }
        index++
    }
    return null
}

private fun endOfString(json: String, start: Int): Int? {
    var index = start + 1
    while (index < json.length) {
        when (json[index]) {
            '\\' -> index++
            '"' -> return index
        }
        index++
    }
    return null
}

private fun stringValue(quoted: String): String? = try {
    Json.parseToJsonElement(quoted).jsonPrimitive.content
} catch (_: SerializationException) {
    null
}

/** Recovery copies are only offered. A folder that cannot be read must not stop the deck or the picker. */
private inline fun <T> orEmptyOnFailure(what: String, block: () -> List<T>): List<T> = try {
    block()
} catch (e: IOException) {
    CiacolaLoggers.Deck.warn("Could not {}: {}", what, e::class.simpleName)
    emptyList()
} catch (e: UncheckedIOException) {
    CiacolaLoggers.Deck.warn("Could not {}: {}", what, e::class.simpleName)
    emptyList()
}
