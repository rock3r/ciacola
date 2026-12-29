package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.paths.deckSideFileStem
import dev.sebastiano.ciacola.core.paths.existingDeckAssetsFolder
import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import dev.sebastiano.ciacola.inspector.insights.INSIGHTS_IGNORES_FILE_SUFFIX
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.TreeMap
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val DECK_FILE_SUFFIX = ".deck.json"
private const val BRIEF_FILE_SUFFIX = ".brief.md"
private const val ASSETS_FOLDER_SUFFIX = ".assets"

/** Holds the entries and manifest fields of a document that this version of the app does not know. */
private const val EXTRAS_FOLDER_SUFFIX = ".extras"

/**
 * What [packDeck] wrote. [missing] describes each image or font that the deck uses and that was not found.
 * [sha256] is the hash of the new document.
 */
data class PackedDeck(val document: Path, val fileCount: Int, val missing: List<String>, val sha256: String)

/**
 * What [unpackDeck] wrote. [unknownEntries] are in the `.extras` folder. [leftInPlace] are older files beside
 * the deck that the document does not have.
 */
data class UnpackedDeck(
    val deckFile: Path,
    val fileCount: Int,
    val unknownEntries: List<String>,
    val leftInPlace: List<Path>,
)

/**
 * Puts the deck in [deckFile] with its assets folder and the files beside it into one document at [target].
 *
 * [deckBytes] are the bytes of [deckFile] and [deck] is what they decode to. The bytes are stored as they are.
 * The whole assets folder is stored. A hidden file in it is only stored when the deck uses it. [isBuiltIn] says whether
 * an image or font `src` comes with the app. When any other one is not found, this fails unless [allowMissing] is set.
 * For the unpacked files of a document, an assets folder that is named after an older deck id counts too.
 * For [expectedSha256] and [onReady], see [CiacolaDocumentWriter.write].
 */
fun packDeck(
    deckFile: Path,
    deckBytes: ByteArray,
    deck: DeckDocument,
    target: Path,
    overwrite: Boolean = false,
    allowMissing: Boolean = false,
    writtenBy: String? = ciacolaAppVersion(),
    writer: CiacolaDocumentWriter = CiacolaDocumentWriter(),
    expectedSha256: String? = null,
    onReady: (sha256: String) -> Unit = {},
    isBuiltIn: (src: String, isFont: Boolean) -> Boolean = { _, _ -> false },
): PackedDeck {
    val file = deckFile.toAbsolutePath().normalize()
    requireUsableDeckId(deck.id, file.fileName.toString())
    val files = TreeMap<String, Path>()
    val unpackedFolders = unpackedAssetsFolders(file)
    val assets = existingDeckAssetsFolder(file, deck.id) ?: unpackedFolders.firstOrNull()
    if (assets != null) filesIn(assets).forEach { (name, path) -> files[assetEntryName(name)] = path }

    val missing = ArrayList<String>()
    for (reference in deck.fileReferences()) {
        val name = normalizedSource(reference.src)
        val found = name?.let { locate(it, reference.isFont, file, deck.id, assets, unpackedFolders) }
        when {
            name == null || found == null -> if (!isBuiltIn(reference.src, reference.isFont)) missing += reference.description
            assets == null || !found.startsWith(assets) -> files[assetEntryName(name)] = found
            // An `src` that names the assets folder is only found there while that folder keeps its name.
            assets.fileName.toString() != "${deck.id}$ASSETS_FOLDER_SUFFIX" && name.startsWith("${assets.fileName}/") ->
                files[assetEntryName(name)] = found
            // Everything else in the assets folder is already there.
            isHiddenPath(assets.relativize(found).joinToString("/")) ->
                files[assetEntryName(assets.relativize(found).joinToString("/"))] = found
        }
    }
    if (missing.isNotEmpty() && !allowMissing) {
        throw CiacolaDocumentException(
            Reason.MissingFiles,
            "${file.fileName} uses files that were not found in its assets folder:\n" + missing.joinToString("\n") { "  $it" },
        )
    }

    val stem = deckSideFileStem(file.fileName.toString())
    InsightsIgnoreStore.sidecarPathForDeckFile(file).takeIf { Files.isRegularFile(it) }
        ?.let { files[CiacolaDocumentFormat.INSIGHTS_IGNORES_ENTRY] = it }
    existingDeckBrief(file, deck.id)?.let { files[CiacolaDocumentFormat.BRIEF_ENTRY] = it }

    var unknownFields = emptyMap<String, JsonElement>()
    val extras = file.resolveSibling("$stem$EXTRAS_FOLDER_SUFFIX")
    if (Files.isDirectory(extras)) {
        for ((name, path) in filesIn(extras, withHidden = true)) {
            if (name == CiacolaDocumentFormat.MANIFEST_ENTRY) {
                unknownFields = CiacolaDocumentManifest.unknownFieldsIn(readJsonObject(Files.readAllBytes(path), path.toString()))
            } else if (files.put(name, path) != null || !CiacolaDocumentFormat.isUnknown(name, CiacolaDocumentFormat.DECK_ENTRY)) {
                throw CiacolaDocumentException(
                    Reason.UnsafeName,
                    "$path has the name of a file that Ciacola writes itself. Move it out of ${extras.fileName}.",
                )
            }
        }
    }

    val entries = files.map { (name, path) -> CiacolaDocumentEntry.ofFile(name, path) } +
        CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, deckBytes)
    val manifest = CiacolaDocumentManifest(writtenBy = writtenBy, unknownFields = unknownFields)
    val sha256 = writer.write(target, manifest, entries, overwrite, expectedSha256, onReady)
    return PackedDeck(target, entries.size, missing, sha256)
}

/**
 * Writes the deck of [document] into [folder] as `<deckId>.deck.json`, with `<deckId>.assets` and the files beside it.
 *
 * Everything is first unpacked and checked in a temporary folder inside [folder], so a damaged document changes
 * nothing. Without [overwrite], no part of the deck may exist yet. With it, files with the same name are replaced
 * and other files stay.
 */
@OptIn(ExperimentalPathApi::class)
fun unpackDeck(
    document: Path,
    folder: Path,
    overwrite: Boolean = false,
    limits: CiacolaDocumentLimits = CiacolaDocumentLimits(),
    fileOps: AtomicFileOps = NativeAtomicFileOps,
): UnpackedDeck = CiacolaDocumentReader.open(document, limits).use { reader ->
    val documentName = document.fileName.toString()
    val deckId = deckIdIn(reader.readDeck(), documentName)
    val target = folder.toAbsolutePath().normalize()
    val deckName = "$deckId$DECK_FILE_SUFFIX"
    val rootNames = listOf(
        "$deckId$ASSETS_FOLDER_SUFFIX",
        "$deckId$EXTRAS_FOLDER_SUFFIX",
        "$deckId$INSIGHTS_IGNORES_FILE_SUFFIX",
        "$deckId$BRIEF_FILE_SUFFIX",
        // Last, so that a deck file never appears before its images.
        deckName,
    )
    val fileNames = reader.entryNames.associateWith { unpackedName(it, reader.manifest.deck, deckId) }

    try {
        if (!overwrite) {
            val existing = rootNames.map { target.resolve(it) }.filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
            if (existing.isNotEmpty()) {
                throw alreadyExists(target, existing.joinToString("\n", prefix = "These files already exist:\n") { "  $it" })
            }
        }

        val isNewFolder = !Files.exists(target)
        Files.createDirectories(target)
        val temporary = Files.createDirectory(target.resolve(".$deckId.unpack-${UUID.randomUUID()}"))
        try {
            for ((entryName, fileName) in fileNames) {
                val file = temporary.resolve(fileName).normalize()
                check(file.startsWith(temporary)) { "\"$entryName\" leaves the folder" }
                Files.createDirectories(file.parent)
                reader.openEntry(entryName).use { input ->
                    Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { input.copyTo(it) }
                }
            }
            val written = fileNames.values.toMutableSet()
            if (reader.manifest.unknownFields.isNotEmpty()) {
                val name = "$deckId$EXTRAS_FOLDER_SUFFIX/${CiacolaDocumentFormat.MANIFEST_ENTRY}"
                val file = temporary.resolve(name)
                Files.createDirectories(file.parent)
                Files.write(file, reader.manifest.toJsonBytes())
                written += name
            }

            // A folder that does not exist yet moves as a whole. Otherwise each file replaces its older version.
            val moves = if (overwrite) written.sortedBy { it == deckName } else rootNames.filter { Files.exists(temporary.resolve(it)) }
            for (name in moves) {
                val destination = target.resolve(name)
                Files.createDirectories(destination.parent)
                fileOps.installFile(temporary.resolve(name), if (overwrite) followDeckLink(destination) else destination, overwrite)
            }
            val leftInPlace = if (overwrite) olderFiles(target, rootNames, written) else emptyList()
            UnpackedDeck(target.resolve(deckName), fileNames.size, reader.unknownEntryNames, leftInPlace)
        } finally {
            runCatching { temporary.deleteRecursively() }
            // Fails, as it should, when the folder has files.
            if (isNewFolder) runCatching { Files.delete(target) }
        }
    } catch (e: InvalidPathException) {
        throw CiacolaDocumentException(
            Reason.UnsafeName,
            "$documentName cannot be unpacked here: \"${e.input}\" is not a valid file name on this system.",
            e,
        )
    }
}

/** The path, relative to the folder of the deck, that the entry [name] is unpacked to. */
private fun unpackedName(name: String, deckEntry: String, deckId: String): String = when {
    name == deckEntry -> "$deckId$DECK_FILE_SUFFIX"
    name == CiacolaDocumentFormat.INSIGHTS_IGNORES_ENTRY -> "$deckId$INSIGHTS_IGNORES_FILE_SUFFIX"
    name == CiacolaDocumentFormat.BRIEF_ENTRY -> "$deckId$BRIEF_FILE_SUFFIX"
    name.startsWith(CiacolaDocumentFormat.ASSETS_PREFIX) ->
        "$deckId$ASSETS_FOLDER_SUFFIX/" + name.removePrefix(CiacolaDocumentFormat.ASSETS_PREFIX)
    name.startsWith(CiacolaDocumentFormat.FONTS_PREFIX) -> "$deckId$ASSETS_FOLDER_SUFFIX/$name"
    else -> "$deckId$EXTRAS_FOLDER_SUFFIX/$name"
}

/** The entry for the file [name] of the assets folder. The reverse of [unpackedName]. */
private fun assetEntryName(name: String): String =
    if (name.startsWith(CiacolaDocumentFormat.FONTS_PREFIX)) name else CiacolaDocumentFormat.ASSETS_PREFIX + name

/** The id of the deck in [bytes]. It works for any deck `format`, because the deck is only copied. */
internal fun deckIdIn(bytes: ByteArray, documentName: String): String {
    val id = (readJsonObject(bytes, "The deck in $documentName")["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw CiacolaDocumentException(Reason.Damaged, "$documentName is damaged: its deck has no id.")
    requireUsableDeckId(id, documentName)
    return id
}

/** The files beside a deck are named after its id, so an id such as `../talk` would leave the folder. */
private fun requireUsableDeckId(id: String, source: String) {
    if (id.isBlank() || '/' in id || entryNameProblem(id) != null) {
        throw CiacolaDocumentException(
            Reason.UnsafeName,
            "$source cannot be used: the deck id cannot be a file name. Change \"id\" in the deck JSON.",
        )
    }
}

private fun readJsonObject(bytes: ByteArray, source: String): JsonObject {
    val element = try {
        Json.parseToJsonElement(bytes.decodeToString())
    } catch (e: SerializationException) {
        throw CiacolaDocumentException(Reason.Damaged, "$source is not valid JSON.", e)
    }
    return element as? JsonObject ?: throw CiacolaDocumentException(Reason.Damaged, "$source is not a JSON object.")
}

private data class FileReference(val src: String, val isFont: Boolean, val description: String)

private fun DeckDocument.fileReferences(): List<FileReference> {
    val images = ZoomNavigation.resolveReprises(this).slides.flatMap { it.imageSources() }.distinct().sorted()
        .map { FileReference(it, isFont = false, description = "image \"$it\"") }
    val fontFiles = fonts.filter { it.isBundled }.map { font ->
        val src = font.src.orEmpty()
        FileReference(src, isFont = true, description = "font \"$src\" (${font.family})")
    }
    return images + fontFiles.distinct()
}

/**
 * [src] without `.` and `..` folders, as the stage reads it: `./photo.png` is `photo.png`. It is `null` when
 * nothing is left, or when it leads out of the folder that it starts in.
 */
private fun normalizedSource(src: String): String? {
    val parts = ArrayList<String>()
    for (part in src.trim().split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts += part
        }
    }
    return parts.joinToString("/").ifEmpty { null }
}

/**
 * The file for the `src` [name], looked for where the stage looks: the assets folder, then the folder of the deck.
 * The last places are the [unpackedFolders], see [unpackedAssetsFolders].
 * A file outside these folders is not found, so that a deck cannot put a private file into a document that is shared.
 * For the same reason, a hidden file is only found in an assets folder. An imported image can have such a name.
 */
private fun locate(
    name: String,
    isFont: Boolean,
    deckFile: Path,
    deckId: String,
    assets: Path?,
    unpackedFolders: List<Path>,
): Path? {
    if (entryNameProblem(name) != null) return null
    val ownFolders = listOfNotNull(assets, deckFile.resolveSibling("$deckId$ASSETS_FOLDER_SUFFIX"), deckFile.parent)
    val folders = (ownFolders + unpackedFolders).distinct()
    // A font is also found by its file name alone.
    val names = if (isFont) listOf(name, name.substringAfterLast('/')).distinct() else listOf(name)
    return folders.firstNotNullOfOrNull { folder ->
        names.filterNot { folder == deckFile.parent && isHiddenPath(it) }
            .mapNotNull { runCatching { folder.resolve(it) }.getOrNull() }
            .firstOrNull { Files.isRegularFile(it) && it.toRealPath().startsWith(folder.toRealPath()) }
    }
}

private fun isHidden(name: String): Boolean = name.startsWith(".")

private fun isHiddenPath(path: String): Boolean = path.split('/').any(::isHidden)

/** All files in [folder] by their path relative to it, with `/`. Hidden files are local state, such as `.DS_Store`. */
private fun filesIn(folder: Path, withHidden: Boolean = false): Map<String, Path> {
    val root = folder.toRealPath()
    val files = TreeMap<String, Path>()
    fun isSkipped(path: Path): Boolean {
        val name = path.fileName.toString()
        return if (withHidden) name == ".DS_Store" else isHidden(name)
    }

    Files.walkFileTree(
        root,
        object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir != root && isSkipped(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (isSkipped(file)) return FileVisitResult.CONTINUE
                if (attrs.isSymbolicLink) {
                    val real = try {
                        file.toRealPath()
                    } catch (_: IOException) {
                        // A link to nothing. When the deck uses it, it is reported as missing.
                        return FileVisitResult.CONTINUE
                    }
                    if (!real.startsWith(root) || !Files.isRegularFile(real)) {
                        throw CiacolaDocumentException(
                            Reason.UnsafeName,
                            "$file is a link to a folder, or to a file outside ${folder.fileName}. " +
                                "Replace it with the file itself.",
                        )
                    }
                }
                files[root.relativize(file).joinToString("/")] = file
                return FileVisitResult.CONTINUE
            }
        },
    )
    return files
}

/** The files of the deck in [folder] that are not in [written]. */
private fun olderFiles(folder: Path, rootNames: List<String>, written: Set<String>): List<Path> = rootNames.flatMap { root ->
    val path = folder.resolve(root)
    when {
        Files.isDirectory(path) -> Files.walk(path).use { it.toList() }.filter { file ->
            Files.isRegularFile(file) && file.fileName.toString() != ".DS_Store" &&
                "$root/${path.relativize(file).joinToString("/")}" !in written
        }
        Files.exists(path) && root !in written -> listOf(path)
        else -> emptyList()
    }
}
