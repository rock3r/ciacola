package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The names inside a `.ciacola` document: a zip file that holds a deck with its images, its fonts and
 * the files that travel beside it. See "One-file deck" in docs/DECK-FOUNDATION.md.
 */
object CiacolaDocumentFormat {
    const val EXTENSION: String = ".ciacola"

    /**
     * The version of the layout inside the zip. It is not the `format` number of the deck JSON.
     *
     * Raise it only for a change that an older app would read wrongly. A new entry or a new manifest
     * field needs no new version, because an older app keeps what it does not know.
     */
    const val CONTAINER_VERSION: Int = 1

    const val MIME_TYPE: String = "application/vnd.ciacola.deck+zip"
    const val MIME_TYPE_ENTRY: String = "mimetype"
    const val MANIFEST_ENTRY: String = "manifest.json"
    const val DECK_ENTRY: String = "deck.json"
    const val INSIGHTS_IGNORES_ENTRY: String = "insights-ignores.json"
    const val BRIEF_ENTRY: String = "brief.md"
    const val ASSETS_PREFIX: String = "assets/"
    const val FONTS_PREFIX: String = "fonts/"

    /** Whether this version of the app does not know what [entryName] is for. [deckEntry] comes from the manifest. */
    internal fun isUnknown(entryName: String, deckEntry: String): Boolean =
        entryName != deckEntry &&
            entryName !in setOf(MIME_TYPE_ENTRY, MANIFEST_ENTRY, INSIGHTS_IGNORES_ENTRY, BRIEF_ENTRY) &&
            !entryName.startsWith(ASSETS_PREFIX) &&
            !entryName.startsWith(FONTS_PREFIX)
}

/**
 * How much a document may hold. The sizes are counted while the content is read, so a wrong size in the
 * zip does not get past them.
 *
 * The total stays under 4 GiB. A document therefore never needs the zip64 variant of the format, which
 * [CiacolaDocumentReader] does not read.
 */
data class CiacolaDocumentLimits(
    val maxEntries: Int = 10_000,
    val maxUnpackedBytes: Long = 4_000_000_000L,
    /** For an entry that is read into memory, such as the deck JSON. */
    val maxInMemoryBytes: Long = 64L * 1024 * 1024,
)

/** A `.ciacola` document that cannot be read or written. [message] is written for the user. */
class CiacolaDocumentException(
    val reason: Reason,
    override val message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    enum class Reason {
        /** A newer app wrote the document. This app must not open it or write to it. */
        NewerVersion,

        /** The file is something else than a `.ciacola` document. */
        NotADocument,

        /** The zip or the manifest is damaged, or the end of the file is missing. */
        Damaged,

        /** A name or a link that could reach a file outside the document. */
        UnsafeName,

        /** Over one of the [CiacolaDocumentLimits]. */
        TooLarge,

        /** The target exists, and the caller did not ask to replace it. */
        AlreadyExists,

        /** The target is not the file that the caller read before. Something else changed or removed it. */
        ChangedOutside,

        /** The deck uses images or fonts that were not found. */
        MissingFiles,
    }
}

/** The `manifest.json` of a document. [unknownFields] keeps what a newer app added, for the next write. */
data class CiacolaDocumentManifest(
    val container: Int = CiacolaDocumentFormat.CONTAINER_VERSION,
    /** The entry that holds the deck JSON. */
    val deck: String = CiacolaDocumentFormat.DECK_ENTRY,
    /** The version of the app that wrote the document, for support. Nothing depends on it. */
    val writtenBy: String? = null,
    val unknownFields: Map<String, JsonElement> = emptyMap(),
) {
    fun toJsonBytes(): ByteArray {
        val fields = LinkedHashMap<String, JsonElement>()
        fields["container"] = JsonPrimitive(container)
        fields["deck"] = JsonPrimitive(deck)
        if (writtenBy != null) fields["writtenBy"] = JsonPrimitive(writtenBy)
        for (name in unknownFields.keys.sorted()) {
            if (name !in KNOWN_FIELDS) fields[name] = unknownFields.getValue(name)
        }
        return (prettyJson.encodeToString(JsonElement.serializer(), JsonObject(fields)) + "\n").encodeToByteArray()
    }

    companion object {
        private val KNOWN_FIELDS = setOf("container", "deck", "writtenBy")
        private val prettyJson = Json { prettyPrint = true }

        /** Reads a manifest. A newer container version fails with [CiacolaDocumentException.Reason.NewerVersion]. */
        internal fun parse(bytes: ByteArray, documentName: String): CiacolaDocumentManifest {
            fun damaged(detail: String, cause: Throwable? = null) = CiacolaDocumentException(
                CiacolaDocumentException.Reason.Damaged,
                "$documentName is damaged: $detail",
                cause,
            )

            val fields = try {
                Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
            } catch (e: SerializationException) {
                throw damaged("its manifest.json is not valid JSON.", e)
            } ?: throw damaged("its manifest.json is not a JSON object.")

            val container = (fields["container"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
            if (container == null || container < 1) {
                throw damaged("its manifest.json has no valid container version.")
            }
            val supported = CiacolaDocumentFormat.CONTAINER_VERSION
            if (container > supported) {
                throw CiacolaDocumentException(
                    CiacolaDocumentException.Reason.NewerVersion,
                    "$documentName uses document version $container. This version of Ciacola reads up to " +
                        "version $supported. Update Ciacola to open it. The file was not changed.",
                )
            }
            val deck = (fields["deck"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw damaged("its manifest.json does not name the deck JSON.")
            return CiacolaDocumentManifest(
                container = container.toInt(),
                deck = deck,
                writtenBy = (fields["writtenBy"] as? JsonPrimitive)?.contentOrNull,
                unknownFields = unknownFieldsIn(fields),
            )
        }

        internal fun unknownFieldsIn(fields: JsonObject): Map<String, JsonElement> = fields.filterKeys { it !in KNOWN_FIELDS }
    }
}

/** One file to write into a document. [open] can be called more than once and gives the same bytes each time. */
class CiacolaDocumentEntry(val name: String, private val source: () -> InputStream) {
    fun open(): InputStream = source()

    companion object {
        fun ofBytes(name: String, bytes: ByteArray): CiacolaDocumentEntry =
            CiacolaDocumentEntry(name) { ByteArrayInputStream(bytes) }

        fun ofFile(name: String, file: Path): CiacolaDocumentEntry =
            CiacolaDocumentEntry(name) { Files.newInputStream(file) }
    }
}

/** The version of this app for [CiacolaDocumentManifest.writtenBy], or null in a development build. */
fun ciacolaAppVersion(): String? =
    CiacolaLogging::class.java.`package`?.implementationVersion ?: System.getProperty("jpackage.app-version")

private const val MAX_NAME_LENGTH = 1_024
private val driveLetter = Regex("^[A-Za-z]:.*")

/** Why [name] is not a safe relative file name, or null when it is. */
internal fun entryNameProblem(name: String): String? = when {
    name.isEmpty() -> "it is empty"
    name.length > MAX_NAME_LENGTH -> "it is longer than $MAX_NAME_LENGTH characters"
    name.any { it.isISOControl() } -> "it has a control character"
    '\\' in name -> "it has a backslash"
    name.startsWith("/") -> "it is an absolute path"
    driveLetter.matches(name) -> "it starts with a drive letter"
    name.split('/').any { it == ".." || it == "." } -> "it has a '.' or '..' folder"
    name.split('/').any { it.isEmpty() } -> "it has an empty folder name"
    else -> null
}

/**
 * Checks the [names] of all entries of a document together. A name that ends in `/` is a folder.
 *
 * Two names clash when a disk could give them the same file: equal names, names that differ only by
 * letter case or by how an accent is stored, and a file with the name of another file's folder.
 */
internal fun checkEntryNames(names: List<String>, documentName: String) {
    fun unsafe(detail: String) =
        CiacolaDocumentException(CiacolaDocumentException.Reason.UnsafeName, "$documentName cannot be used: $detail")

    val files = HashMap<String, String>()
    val folders = HashMap<String, String>()
    for (name in names) {
        val isFolder = name.endsWith("/")
        val path = if (isFolder) name.dropLast(1) else name
        entryNameProblem(path)?.let { throw unsafe("the name \"${printable(name)}\" is not safe, because $it.") }
        val key = clashKey(path)
        if (isFolder) {
            folders[key] = name
        } else {
            files.put(key, name)?.let { other -> throw unsafe("\"$other\" and \"$name\" would be the same file.") }
        }
        var parent = key.substringBeforeLast('/', "")
        while (parent.isNotEmpty()) {
            folders.putIfAbsent(parent, name)
            parent = parent.substringBeforeLast('/', "")
        }
    }
    for ((key, name) in files) {
        folders[key]?.let { other -> throw unsafe("\"$name\" is a file, and \"$other\" uses it as a folder.") }
    }
}

/** The same text for all names that can be one file on disk after unpacking. */
internal fun clashKey(name: String): String {
    val folded = Normalizer.normalize(name, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
    // Both of these unpack to the fonts folder inside the deck's assets folder.
    return if (folded == "assets/fonts" || folded.startsWith("assets/fonts/")) folded.removePrefix("assets/") else folded
}

private fun printable(name: String): String =
    name.take(200).map { if (it.isISOControl()) '?' else it }.joinToString("")
