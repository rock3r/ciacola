package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.document.CanonicalJson
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Suffix appended to `<deckId>` for deck-adjacent Insights suppression sidecar files. */
const val INSIGHTS_IGNORES_FILE_SUFFIX: String = ".insights-ignores.json"

/**
 * Location from which `<deckId>.insights-ignores.json` is loaded:
 * - [File]: deck-adjacent writable/file-backed sidecar next to `<deckId>.deck.json`.
 * - [Classpath]: read-only bundled resource under `decks/<deckId>.insights-ignores.json`.
 * - [ReadOnly]: explicit non-writable sidecar without persistence.
 */
sealed interface InsightsIgnoreSource {
    /** With [isReadOnly], the rules in [file] apply, but nothing changes them. */
    data class File(val file: Path, val isReadOnly: Boolean = false) : InsightsIgnoreSource

    data class Classpath(
        val resourcePath: String,
        val classLoader: ClassLoader = InsightsIgnoreStore::class.java.classLoader,
    ) : InsightsIgnoreSource

    data object ReadOnly : InsightsIgnoreSource
}

/**
 * Outcome of decoding a raw `<deckId>.insights-ignores.json` payload.
 */
sealed interface InsightsIgnoreDecodeResult {
    data class Loaded(
        val document: InsightsIgnoreDocument,
        val warnings: List<String> = emptyList(),
    ) : InsightsIgnoreDecodeResult

    data class FallbackEmpty(
        val reason: String,
    ) : InsightsIgnoreDecodeResult
}

/**
 * Codec and canonical formatter for `<deckId>.insights-ignores.json`.
 */
object InsightsIgnoreCodec {

    @OptIn(ExperimentalSerializationApi::class)
    private val decodeJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        encodeDefaults = false
        explicitNulls = false
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val encodeJson: Json = Json {
        encodeDefaults = false
        explicitNulls = false
    }

    /**
     * Decodes [rawText] into a canonicalized [InsightsIgnoreDocument]. Missing/blank text,
     * malformed JSON, unsupported schema versions, or invalid entry payloads fall back safely to
     * [InsightsIgnoreDecodeResult.FallbackEmpty] without throwing.
     */
    fun decode(rawText: String?): InsightsIgnoreDecodeResult {
        if (rawText == null || rawText.isBlank()) {
            return InsightsIgnoreDecodeResult.Loaded(InsightsIgnoreDocument.Empty)
        }
        val parsed = try {
            decodeJson.parseToJsonElement(rawText)
        } catch (ex: Exception) {
            return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Malformed insights-ignores JSON (${ex::class.simpleName}).",
            )
        }
        val obj = parsed as? JsonObject
            ?: return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Insights ignores root must be a JSON object.",
            )
        val formatPrimitive = obj["format"] as? JsonPrimitive
        val formatVersion = formatPrimitive?.takeIf { !it.isString }?.intOrNull
        if (formatVersion == null || formatPrimitive.content != formatVersion.toString() || formatVersion < 1) {
            return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Insights ignores document requires integer 'format' >= 1.",
            )
        }
        if (formatVersion > CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION) {
            return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Insights ignores format v$formatVersion is newer than supported v$CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION.",
            )
        }
        val decoded = try {
            decodeJson.decodeFromJsonElement(InsightsIgnoreDocument.serializer(), obj)
        } catch (ex: SerializationException) {
            return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Invalid insights-ignores schema (${ex::class.simpleName}).",
            )
        } catch (ex: IllegalArgumentException) {
            return InsightsIgnoreDecodeResult.FallbackEmpty(
                "Invalid insights-ignores schema (${ex::class.simpleName}).",
            )
        }

        val warnings = mutableListOf<String>()
        val validEntries = mutableListOf<InsightsIgnoreEntry>()
        for ((index, entry) in decoded.ignores.withIndex()) {
            val normalized = entry.normalized()
            if (normalized.isApplicable()) {
                validEntries += normalized
            } else {
                warnings += "Skipped invalid ignore entry #$index for scope '${entry.scope.name.lowercase()}'."
            }
        }
        return InsightsIgnoreDecodeResult.Loaded(
            document = InsightsIgnoreDocument(
                format = CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION,
                ignores = InsightsIgnoreMatcher.canonicalizeEntries(validEntries),
            ),
            warnings = warnings,
        )
    }

    /**
     * Serializes [document] using canonical 2-space indentation, deterministic entry ordering,
     * shortest formatting, and trailing LF for clean Git diffs.
     */
    fun print(document: InsightsIgnoreDocument): String {
        val canonicalDoc = document.canonicalized()
        val element = encodeJson.encodeToJsonElement(InsightsIgnoreDocument.serializer(), canonicalDoc)
        return CanonicalJson.print(element, InsightsIgnoreDocument.serializer().descriptor)
    }
}

/**
 * Result of persisting an [InsightsIgnoreDocument] via [InsightsIgnoreStore].
 */
sealed interface InsightsIgnoreWriteResult {
    data object Saved : InsightsIgnoreWriteResult
    data class ReadOnly(val reason: String) : InsightsIgnoreWriteResult
    data class Rejected(val reason: String) : InsightsIgnoreWriteResult
    data class Failed(val message: String, val cause: Throwable? = null) : InsightsIgnoreWriteResult
}

/**
 * Result of a read-modify-write update on [InsightsIgnoreStore].
 */
sealed interface InsightsIgnoreUpdateResult {
    data class Updated(val document: InsightsIgnoreDocument) : InsightsIgnoreUpdateResult
    data class ReadOnly(val reason: String) : InsightsIgnoreUpdateResult
    data class LoadFailed(val reason: String) : InsightsIgnoreUpdateResult
    data class Rejected(val reason: String) : InsightsIgnoreUpdateResult
    data class SaveFailed(val message: String, val cause: Throwable? = null) : InsightsIgnoreUpdateResult
}

/**
 * Persistent store for per-deck Insights suppressions stored in `<deckId>.insights-ignores.json`
 * adjacent to `<deckId>.deck.json`.
 *
 * Guarantees:
 * - Deterministic, canonical JSON output (clean Git diffs).
 * - Atomic temp-file write + move (`ATOMIC_MOVE` with `REPLACE_EXISTING` fallback).
 * - Resilient loading when the sidecar is missing, unreadable, or contains malformed JSON.
 * - Read-modify-write mutations refuse to overwrite existing unreadable, malformed, or
 *   newer-format sidecar files so existing suppressions are never silently discarded.
 * - Safe read-only operation for bundled classpath decks or non-writable paths: reads bundled
 *   sidecars if present and refuses/no-ops persistence writes without crashing.
 */
class InsightsIgnoreStore(
    val source: InsightsIgnoreSource,
    private val warn: (String) -> Unit = System.err::println,
) {
    constructor(
        sidecarFile: Path,
        warn: (String) -> Unit = System.err::println,
    ) : this(
        source = InsightsIgnoreSource.File(sidecarFile.toAbsolutePath().normalize()),
        warn = warn,
    )

    val isReadOnly: Boolean
        get() = readOnlyReasonOrNull() != null

    val lastLoadWarning: String?
        get() = synchronized(lockFor(source)) { lastWarning }

    private var lastWarning: String? = null

    /**
     * Loads the current [InsightsIgnoreDocument] from [source]. Missing or malformed sidecars fall
     * back cleanly to [InsightsIgnoreDocument.Empty] (and record any warning via [warn]).
     */
    fun load(): InsightsIgnoreDocument = synchronized(lockFor(source)) {
        loadUnlocked()
    }

    /**
     * Loads the current [InsightsIgnoreDocument] from [source], returning
     * [InsightsIgnoreDecodeResult.FallbackEmpty] when an existing sidecar could not be read or
     * decoded cleanly. Missing files return [InsightsIgnoreDecodeResult.Loaded] with
     * [InsightsIgnoreDocument.Empty].
     */
    fun loadWithResult(): InsightsIgnoreDecodeResult = synchronized(lockFor(source)) {
        when (val attempt = loadAttemptUnlocked()) {
            LoadAttempt.Missing -> InsightsIgnoreDecodeResult.Loaded(InsightsIgnoreDocument.Empty)
            is LoadAttempt.Loaded -> InsightsIgnoreDecodeResult.Loaded(attempt.document, attempt.warnings)
            is LoadAttempt.Failed -> InsightsIgnoreDecodeResult.FallbackEmpty(attempt.reason)
        }
    }

    /**
     * Persists [document] atomically when [source] is writable; returns `false` without throwing
     * when read-only (e.g., bundled classpath resource or non-writable filesystem location) or when
     * persistence fails.
     *
     * When [document] canonicalizes to zero ignore entries and the sidecar file does not exist yet,
     * avoids creating an empty sidecar file on disk. When a sidecar file already exists on disk and
     * all entries are removed, writes canonical `{"format": 1, "ignores": []}` atomically (unless
     * [deleteWhenEmpty] is `true`, in which case it deletes the empty file).
     */
    fun save(
        document: InsightsIgnoreDocument,
        deleteWhenEmpty: Boolean = false,
    ): Boolean = saveWithResult(document, deleteWhenEmpty = deleteWhenEmpty) is InsightsIgnoreWriteResult.Saved

    /**
     * Persists [document] atomically and returns a structured [InsightsIgnoreWriteResult] without
     * throwing on read-only sources or I/O failures.
     */
    fun saveWithResult(
        document: InsightsIgnoreDocument,
        deleteWhenEmpty: Boolean = false,
    ): InsightsIgnoreWriteResult = synchronized(lockFor(source)) {
        saveUnlocked(document, deleteWhenEmpty = deleteWhenEmpty)
    }

    /**
     * Atomically applies [transform] to the latest loaded document and persists if writable,
     * returning a structured [InsightsIgnoreUpdateResult].
     *
     * Refuses to mutate read-only sources or existing sidecars that cannot be read or decoded
     * (e.g. malformed JSON or a newer unsupported format version), and propagates persistence
     * failures or rejected format versions instead of claiming the update succeeded.
     */
    fun update(
        deleteWhenEmpty: Boolean = false,
        transform: (InsightsIgnoreDocument) -> InsightsIgnoreDocument,
    ): InsightsIgnoreUpdateResult = updateInternal(
        deleteWhenEmpty = deleteWhenEmpty,
        writer = ::writeAtomically,
        transform = transform,
    )

    internal fun updateInternal(
        deleteWhenEmpty: Boolean = false,
        writer: (Path, String) -> Unit = ::writeAtomically,
        transform: (InsightsIgnoreDocument) -> InsightsIgnoreDocument,
    ): InsightsIgnoreUpdateResult = synchronized(lockFor(source)) {
        readOnlyReasonOrNull()?.let { reason ->
            return@synchronized InsightsIgnoreUpdateResult.ReadOnly(reason)
        }
        val current = when (val attempt = loadAttemptUnlocked()) {
            LoadAttempt.Missing -> InsightsIgnoreDocument.Empty
            is LoadAttempt.Loaded -> attempt.document
            is LoadAttempt.Failed -> return@synchronized InsightsIgnoreUpdateResult.LoadFailed(attempt.reason)
        }
        val transformed = transform(current)
        if (transformed.format != CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION) {
            return@synchronized InsightsIgnoreUpdateResult.Rejected(
                "Unsupported insights ignore format v${transformed.format}.",
            )
        }
        val updated = transformed.canonicalized()
        when (val writeResult = saveUnlocked(updated, deleteWhenEmpty = deleteWhenEmpty, writer = writer)) {
            InsightsIgnoreWriteResult.Saved -> InsightsIgnoreUpdateResult.Updated(updated)
            is InsightsIgnoreWriteResult.ReadOnly -> InsightsIgnoreUpdateResult.ReadOnly(writeResult.reason)
            is InsightsIgnoreWriteResult.Rejected -> InsightsIgnoreUpdateResult.Rejected(writeResult.reason)
            is InsightsIgnoreWriteResult.Failed ->
                InsightsIgnoreUpdateResult.SaveFailed(writeResult.message, writeResult.cause)
        }
    }

    /**
     * Adds or updates [entry] (canonicalizing scope-irrelevant fields and coalescing duplicate
     * `(rule, scope, slideId, nodeId)` entries) and persists the sidecar if writable.
     * Returns `true` if persisted to a writable file, `false` if read-only, invalid entry,
     * existing sidecar could not be decoded, or persistence failed.
     */
    fun addIgnore(entry: InsightsIgnoreEntry): Boolean {
        val normalized = entry.normalized()
        if (!normalized.isApplicable()) return false
        return update { current ->
            current.copy(ignores = current.ignores + normalized)
        } is InsightsIgnoreUpdateResult.Updated
    }

    /**
     * Removes [entry] (matched by canonical semantic identity `(rule, scope, slideId, nodeId)`)
     * from the sidecar and persists if writable. Returns `true` if an entry was removed and saved,
     * `false` if read-only, not present, existing sidecar could not be decoded, or persistence failed.
     */
    fun restoreIgnore(
        entry: InsightsIgnoreEntry,
        deleteWhenEmpty: Boolean = false,
    ): Boolean {
        val normalized = entry.normalized()
        val key = normalized.identityKey()
        return restoreWhere(deleteWhenEmpty = deleteWhenEmpty) { it.normalized().identityKey() == key }
    }

    /**
     * Removes entries matching [predicate] and persists if writable. Returns `true` if at least one
     * entry was removed and saved, `false` if read-only, nothing matched, existing sidecar could not
     * be decoded, or persistence failed.
     */
    fun restoreWhere(
        deleteWhenEmpty: Boolean = false,
        predicate: (InsightsIgnoreEntry) -> Boolean,
    ): Boolean = synchronized(lockFor(source)) {
        if (readOnlyReasonOrNull() != null) return@synchronized false
        val current = when (val attempt = loadAttemptUnlocked()) {
            LoadAttempt.Missing -> return@synchronized false
            is LoadAttempt.Loaded -> attempt.document
            is LoadAttempt.Failed -> return@synchronized false
        }
        val remaining = current.ignores.filterNot(predicate)
        if (remaining.size == current.ignores.size) return@synchronized false
        val updated = current.copy(ignores = remaining).canonicalized()
        saveUnlocked(updated, deleteWhenEmpty = deleteWhenEmpty) is InsightsIgnoreWriteResult.Saved
    }

    /**
     * Convenience check for matching a finding `(rule, slideId, nodeId)` against the loaded sidecar.
     */
    fun isIgnored(
        rule: String,
        slideId: String?,
        nodeId: String?,
    ): Boolean = load().isIgnored(rule = rule, slideId = slideId, nodeId = nodeId)

    /**
     * Filters out findings from [items] that match any ignore entry in the loaded sidecar.
     */
    fun <T> filterUnignored(
        items: List<T>,
        ruleOf: (T) -> String,
        slideIdOf: (T) -> String?,
        nodeIdOf: (T) -> String?,
    ): List<T> {
        if (items.isEmpty()) return items
        val doc = load()
        if (doc.ignores.isEmpty()) return items
        return items.filterNot { item ->
            doc.isIgnored(
                rule = ruleOf(item),
                slideId = slideIdOf(item),
                nodeId = nodeIdOf(item),
            )
        }
    }

    private sealed interface LoadAttempt {
        data object Missing : LoadAttempt
        data class Loaded(
            val document: InsightsIgnoreDocument,
            val warnings: List<String> = emptyList(),
        ) : LoadAttempt
        data class Failed(val reason: String) : LoadAttempt
    }

    private sealed interface ReadAttempt {
        data object Missing : ReadAttempt
        data class Present(val content: String) : ReadAttempt
        data class Failed(val reason: String) : ReadAttempt
    }

    private fun readOnlyReasonOrNull(): String? = when (source) {
        is InsightsIgnoreSource.File -> {
            val normalized = source.file.toAbsolutePath().normalize()
            when {
                source.isReadOnly -> "Insights ignore source is read-only."
                isPathReadOnly(normalized) -> "Insights ignore path is not writable: $normalized"
                else -> null
            }
        }
        is InsightsIgnoreSource.Classpath, InsightsIgnoreSource.ReadOnly ->
            "Insights ignore source is read-only."
    }

    private fun loadUnlocked(): InsightsIgnoreDocument = when (val attempt = loadAttemptUnlocked()) {
        LoadAttempt.Missing -> InsightsIgnoreDocument.Empty
        is LoadAttempt.Loaded -> attempt.document
        is LoadAttempt.Failed -> InsightsIgnoreDocument.Empty
    }

    private fun loadAttemptUnlocked(): LoadAttempt {
        lastWarning = null
        val raw = when (val read = readRawText()) {
            ReadAttempt.Missing -> return LoadAttempt.Missing
            is ReadAttempt.Failed -> {
                lastWarning = read.reason
                warn(read.reason)
                return LoadAttempt.Failed(read.reason)
            }
            is ReadAttempt.Present -> read.content
        }
        return when (val result = InsightsIgnoreCodec.decode(raw)) {
            is InsightsIgnoreDecodeResult.Loaded -> {
                lastWarning = result.warnings.takeIf { it.isNotEmpty() }?.joinToString("; ")
                lastWarning?.let(warn)
                LoadAttempt.Loaded(result.document, result.warnings)
            }
            is InsightsIgnoreDecodeResult.FallbackEmpty -> {
                lastWarning = result.reason
                warn(result.reason)
                LoadAttempt.Failed(result.reason)
            }
        }
    }

    private fun readRawText(): ReadAttempt = when (val src = source) {
        is InsightsIgnoreSource.File -> {
            val file = src.file
            if (!Files.exists(file)) {
                ReadAttempt.Missing
            } else if (!Files.isRegularFile(file)) {
                ReadAttempt.Failed("Insights ignores path is not a regular file: $file")
            } else {
                runCatching { ReadAttempt.Present(Files.readString(file, StandardCharsets.UTF_8)) }
                    .getOrElse { err ->
                        ReadAttempt.Failed("Failed to read $file: ${err.message ?: err::class.simpleName}")
                    }
            }
        }
        is InsightsIgnoreSource.Classpath -> {
            runCatching {
                val stream = src.classLoader.getResourceAsStream(src.resourcePath)
                    ?: return@runCatching ReadAttempt.Missing
                ReadAttempt.Present(stream.use { it.readBytes().toString(StandardCharsets.UTF_8) })
            }.getOrElse { err ->
                ReadAttempt.Failed("Failed to read classpath resource '${src.resourcePath}': ${err.message}")
            }
        }
        InsightsIgnoreSource.ReadOnly -> ReadAttempt.Missing
    }

    private fun saveUnlocked(
        document: InsightsIgnoreDocument,
        deleteWhenEmpty: Boolean = false,
        writer: (Path, String) -> Unit = ::writeAtomically,
    ): InsightsIgnoreWriteResult {
        val fileSource = source as? InsightsIgnoreSource.File
            ?: return InsightsIgnoreWriteResult.ReadOnly("Insights ignore source is read-only.")
        readOnlyReasonOrNull()?.let { return InsightsIgnoreWriteResult.ReadOnly(it) }
        val normalized = fileSource.file.toAbsolutePath().normalize()
        if (document.format != CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION) {
            return InsightsIgnoreWriteResult.Rejected(
                "Unsupported insights ignore format v${document.format}.",
            )
        }
        val canonical = document.canonicalized()
        if (canonical.ignores.isEmpty()) {
            if (!Files.exists(normalized)) {
                return InsightsIgnoreWriteResult.Saved
            }
            if (deleteWhenEmpty) {
                return runCatching {
                    Files.deleteIfExists(normalized)
                    InsightsIgnoreWriteResult.Saved
                }.getOrElse { err ->
                    val msg = "Failed to delete empty $normalized: ${err.message ?: err::class.simpleName}"
                    warn(msg)
                    InsightsIgnoreWriteResult.Failed(msg, err)
                }
            }
        }
        return try {
            writer(normalized, InsightsIgnoreCodec.print(canonical))
            InsightsIgnoreWriteResult.Saved
        } catch (err: Exception) {
            val msg = "Failed to write $normalized: ${err.message ?: err::class.simpleName}"
            warn(msg)
            InsightsIgnoreWriteResult.Failed(msg, err)
        }
    }

    internal fun writeAtomically(
        targetFile: Path,
        content: String,
        atomicMove: (Path, Path) -> Unit = { from, to ->
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        },
        fallbackMove: (Path, Path) -> Unit = { from, to ->
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        },
    ) {
        val normalized = targetFile.toAbsolutePath().normalize()
        val parent = normalized.parent ?: Path.of(".")
        Files.createDirectories(parent)
        // Files.createTempFile would make the saved list readable by its owner only.
        val tmp = Files.createFile(parent.resolve(".${normalized.fileName}.${UUID.randomUUID()}.tmp"))
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8)
            if (Files.exists(normalized) && "posix" in normalized.fileSystem.supportedFileAttributeViews()) {
                Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(normalized))
            }
            try {
                atomicMove(tmp, normalized)
            } catch (_: AtomicMoveNotSupportedException) {
                fallbackMove(tmp, normalized)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    companion object {
        private val fileLocks = ConcurrentHashMap<Path, Any>()
        private val fallbackLock = Any()

        private fun lockFor(source: InsightsIgnoreSource): Any = when (source) {
            is InsightsIgnoreSource.File ->
                fileLocks.computeIfAbsent(source.file.toAbsolutePath().normalize()) { Any() }
            is InsightsIgnoreSource.Classpath, InsightsIgnoreSource.ReadOnly -> fallbackLock
        }

        private fun isPathReadOnly(file: Path): Boolean {
            val normalized = file.toAbsolutePath().normalize()
            if (Files.exists(normalized)) {
                return !Files.isRegularFile(normalized) || !Files.isWritable(normalized)
            }
            var ancestor: Path? = normalized.parent
            while (ancestor != null && !Files.exists(ancestor)) {
                ancestor = ancestor.parent
            }
            return ancestor != null && (!Files.isDirectory(ancestor) || !Files.isWritable(ancestor))
        }

        /**
         * Derives the deck-adjacent `<deckId>.insights-ignores.json` path from a `.deck.json`
         * file path (preserving the deck file stem, e.g. `foo.deck.json` -> `foo.insights-ignores.json`).
         */
        fun sidecarPathForDeckFile(deckFile: Path): Path {
            val normalized = deckFile.toAbsolutePath().normalize()
            val fileName = normalized.fileName?.toString().orEmpty()
            val stem = when {
                fileName.endsWith(".deck.json") -> fileName.removeSuffix(".deck.json")
                '.' in fileName -> fileName.substringBeforeLast('.')
                else -> fileName
            }.ifBlank { "deck" }
            return normalized.resolveSibling("$stem$INSIGHTS_IGNORES_FILE_SUFFIX")
        }

        /**
         * Derives the deck-adjacent `<deckId>.insights-ignores.json` path inside [deckDir] for [deckId].
         */
        fun sidecarPathForDeckId(deckDir: Path, deckId: String): Path {
            val cleanId = deckId.trim().ifBlank { "deck" }
            return deckDir.toAbsolutePath().normalize().resolve("$cleanId$INSIGHTS_IGNORES_FILE_SUFFIX")
        }

        /**
         * Derives the bundled classpath resource path (`decks/<deckId>.insights-ignores.json`)
         * from a deck's [deckResourcePath] (e.g. `decks/foundation.deck.json`).
         */
        fun sidecarResourcePathForDeckResource(deckResourcePath: String): String {
            val clean = deckResourcePath.trim().removePrefix("/")
            return when {
                clean.endsWith(".deck.json") -> clean.removeSuffix(".deck.json") + INSIGHTS_IGNORES_FILE_SUFFIX
                '.' in clean.substringAfterLast('/') ->
                    clean.substringBeforeLast('.') + INSIGHTS_IGNORES_FILE_SUFFIX
                clean.isNotEmpty() -> "$clean$INSIGHTS_IGNORES_FILE_SUFFIX"
                else -> "decks/deck$INSIGHTS_IGNORES_FILE_SUFFIX"
            }
        }

        /** Creates a read-only [InsightsIgnoreStore] backed by a bundled classpath resource. */
        fun forClasspathDeck(
            deckResourcePath: String,
            classLoader: ClassLoader = InsightsIgnoreStore::class.java.classLoader,
            warn: (String) -> Unit = System.err::println,
        ): InsightsIgnoreStore = InsightsIgnoreStore(
            source = InsightsIgnoreSource.Classpath(
                resourcePath = sidecarResourcePathForDeckResource(deckResourcePath),
                classLoader = classLoader,
            ),
            warn = warn,
        )

        /** Creates a store backed by the sidecar adjacent to [deckFile]. With [isReadOnly], it only reads that file. */
        fun forDeckFile(
            deckFile: Path,
            warn: (String) -> Unit = System.err::println,
            isReadOnly: Boolean = false,
        ): InsightsIgnoreStore = InsightsIgnoreStore(
            source = InsightsIgnoreSource.File(sidecarPathForDeckFile(deckFile), isReadOnly),
            warn = warn,
        )

        /** Creates a read-only no-op store with no backing file or resource. */
        fun readOnly(warn: (String) -> Unit = System.err::println): InsightsIgnoreStore =
            InsightsIgnoreStore(source = InsightsIgnoreSource.ReadOnly, warn = warn)
    }
}
