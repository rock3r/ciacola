package dev.sebastiano.ciacola

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.deckJsonFileStem
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.resolveDefaultDecksDirectory
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import dev.sebastiano.ciacola.document.isCiacolaDocument
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val DiscoveryJson = Json { ignoreUnknownKeys = true }
private val SafeDeckIdRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

private data class CachedDeckMeta(
    val lastModified: FileTime,
    val size: Long,
    val id: String?,
    val title: String?,
)

private data class CachedDirEntries(
    val dirModified: FileTime,
    val cachedAtNanos: Long,
    val specimensEpoch: Long,
    val entries: List<DeckEntry>,
)

private const val DIR_CATALOG_CACHE_TTL_NANOS = 2_000_000_000L

private data class CachedDefaultCatalog(
    val specimensEpoch: Long,
    val entries: List<DeckEntry>,
)

private val deckMetaCache = ConcurrentHashMap<Path, CachedDeckMeta>()
private val dirCatalogCache = ConcurrentHashMap<Path, CachedDirEntries>()

@Volatile
private var cachedDefaultCatalog: CachedDefaultCatalog? = null

/**
 * Invalidates cached directory catalog entries after Compose Hot Reload so subsequent catalog
 * lookups pick up refreshed specimen registries from [AllDocumentDecks].
 */
fun DeckCatalog.refreshCatalogForHotReload() {
    dirCatalogCache.clear()
    cachedDefaultCatalog = null
}

internal fun isValidDeckId(id: String): Boolean =
    SafeDeckIdRegex.matches(id) && ".." !in id

private val CombiningMarks = Regex("\\p{M}+")

/** Letters that Unicode does not split into a plain letter and an accent. */
private val PlainLetters = mapOf(
    'ß' to "ss", 'ẞ' to "SS", 'æ' to "ae", 'Æ' to "AE", 'œ' to "oe", 'Œ' to "OE", 'ø' to "o", 'Ø' to "O",
    'đ' to "d", 'Đ' to "D", 'ł' to "l", 'Ł' to "L", 'ı' to "i",
)

/** This name with plain letters in place of accented ones, for a file name or an id that holds only ASCII. */
internal fun String.withoutAccents(): String = Normalizer.normalize(this, Normalizer.Form.NFD)
    .replace(CombiningMarks, "")
    .map { PlainLetters[it] ?: it.toString() }
    .joinToString("")

internal fun sanitizeDeckId(raw: String, fallback: String = "external-deck"): String {
    val trimmed = raw.trim()
    if (isValidDeckId(trimmed)) return trimmed
    val cleaned = trimmed
        .replace(Regex("[^A-Za-z0-9._-]+"), "-")
        .replace(Regex("\\.{2,}"), ".")
        .trimStart('.', '-', '_')
        .trimEnd('-', '_')
        .take(128)
    return if (isValidDeckId(cleaned)) cleaned else fallback
}

internal actual val platformDeckEntries: List<DeckEntry>
    get() = discoverDocumentDeckEntries(resolveDefaultDecksDirectory(), forceRefresh = false)

internal actual fun platformDiscoverDeckEntries(decksDirPath: String?, forceRefresh: Boolean): List<DeckEntry> {
    val explicit = decksDirPath?.trim()?.takeIf { it.isNotEmpty() }
    val dir = explicit?.let(Path::of) ?: resolveDefaultDecksDirectory()
    val epoch = AllDocumentDecks.specimensEpoch
    val entries = discoverDocumentDeckEntries(dir, forceRefresh = forceRefresh)
    if (explicit == null && AllDocumentDecks.specimensEpoch == epoch) {
        cachedDefaultCatalog = CachedDefaultCatalog(specimensEpoch = epoch, entries = entries)
    }
    return entries
}

/**
 * Returns the most recently discovered default catalog entries from memory (falling back to
 * built-in [AllDocumentDecks] entries if disk discovery has not completed yet) without performing
 * any filesystem I/O.
 */
fun DeckCatalog.cachedEntries(): List<DeckEntry> {
    val cached = cachedDefaultCatalog
    if (cached != null && cached.specimensEpoch == AllDocumentDecks.specimensEpoch) {
        return cached.entries
    }
    return builtInCatalogEntries()
}

/**
 * Discovers `*.deck.json` files inside [decksDirPath] (or the default decks directory when null)
 * on [Dispatchers.IO] without blocking the caller/UI thread.
 */
suspend fun DeckCatalog.discoverEntriesAsync(
    decksDirPath: String? = null,
    forceRefresh: Boolean = false,
): List<DeckEntry> = withContext(Dispatchers.IO) {
    platformDiscoverDeckEntries(decksDirPath, forceRefresh = forceRefresh)
}

/**
 * Discovers `*.deck.json` files inside [decksDir] on [Dispatchers.IO] without blocking the
 * caller/UI thread.
 */
suspend fun DeckCatalog.discoverEntriesAsync(
    decksDir: Path?,
    forceRefresh: Boolean = false,
): List<DeckEntry> = discoverEntriesAsyncWithHook(decksDir, forceRefresh = forceRefresh, onWorkerThread = null)

internal suspend fun DeckCatalog.discoverEntriesAsyncWithHook(
    decksDir: Path?,
    forceRefresh: Boolean = false,
    onWorkerThread: ((Thread) -> Unit)? = null,
): List<DeckEntry> = withContext(Dispatchers.IO) {
    onWorkerThread?.invoke(Thread.currentThread())
    discoverDocumentDeckEntries(decksDir, forceRefresh = forceRefresh)
}

/**
 * Serializes asynchronous catalog discovery refreshes behind a monotonic request sequence so
 * out-of-order completions can never overwrite a newer refresh result, and stale action refreshes
 * resolve against the latest published catalog.
 */
internal class DeckCatalogRefreshCoordinator(
    private val discover: suspend (forceRefresh: Boolean) -> List<DeckEntry> = { force ->
        DeckCatalog.discoverEntriesAsync(forceRefresh = force)
    },
) {
    private val latestSeq = AtomicLong(0L)
    private val publishLock = Any()
    private var latestPublishedSeq: Long = 0L
    private var latestPublishedEntries: List<DeckEntry>? = null
    private val backgroundRefreshJob = AtomicReference<Job?>(null)
    private val actionRefreshJob = AtomicReference<Job?>(null)

    private fun completeRefresh(
        requestSeq: Long,
        refreshed: List<DeckEntry>,
        onPublish: (List<DeckEntry>) -> Unit,
    ): List<DeckEntry> = synchronized(publishLock) {
        if (requestSeq > latestPublishedSeq) {
            latestPublishedSeq = requestSeq
            latestPublishedEntries = refreshed
            onPublish(refreshed)
            refreshed
        } else {
            latestPublishedEntries ?: refreshed
        }
    }

    fun launchBackgroundRefresh(
        scope: CoroutineScope,
        forceRefresh: Boolean,
        onPublish: (List<DeckEntry>) -> Unit,
    ): Job {
        val requestSeq = latestSeq.incrementAndGet()
        val job = scope.launch {
            val refreshed = discover(forceRefresh)
            if (!isActive) return@launch
            completeRefresh(requestSeq, refreshed, onPublish)
        }
        backgroundRefreshJob.getAndSet(job)?.cancel()
        return job
    }

    fun launchActionRefresh(
        scope: CoroutineScope,
        forceRefresh: Boolean,
        onPublish: (List<DeckEntry>) -> Unit,
        onResult: (List<DeckEntry>) -> Unit,
    ): Job {
        val requestSeq = latestSeq.incrementAndGet()
        val job = scope.launch {
            val refreshed = discover(forceRefresh)
            if (!isActive) return@launch
            val effectiveEntries = completeRefresh(requestSeq, refreshed, onPublish)
            if (isActive) {
                onResult(effectiveEntries)
            }
        }
        actionRefreshJob.getAndSet(job)?.cancel()
        return job
    }

    fun cancelAll() {
        backgroundRefreshJob.getAndSet(null)?.cancel()
        actionRefreshJob.getAndSet(null)?.cancel()
    }
}

/**
 * Discovers all `*.deck.json` files inside [decksDir] and merges them with the built-in
 * registrations in [AllDocumentDecks], preserving curated titles and specimen registries for
 * built-in decks while exposing newly dropped or custom decks automatically.
 */
fun DeckCatalog.discoverEntries(decksDir: Path?, forceRefresh: Boolean = false): List<DeckEntry> =
    discoverDocumentDeckEntries(decksDir, forceRefresh = forceRefresh)

/**
 * Constructs a [DeckEntry] backed by an arbitrary external `.deck.json` file outside `decks/`.
 *
 * When the file gives no id, for example because it is gone, the id is [rememberedId], or else the
 * one from the file name.
 */
fun DeckEntry.Companion.forExternalFile(path: Path, rememberedId: String? = null): DeckEntry {
    val abs = path.toAbsolutePath().normalize()
    val fileName = abs.fileName?.toString().orEmpty()
    val stem = sanitizeDeckId(deckStemFromFileName(fileName), fallback = "external-deck")
    val (parsedId, parsedTitle) = readDeckIdAndTitle(abs)
    val id = parsedId ?: rememberedId?.takeIf(::isValidDeckId) ?: stem
    val title = parsedTitle ?: humanizeDeckTitle(stem)
    return DeckEntry(
        id = id,
        title = title,
        resourcePath = "decks/$id.deck.json",
        specimens = AllDocumentDecks.resolveSpecimensForDeck(id),
        externalFilePath = abs.toString(),
    )
}

private fun builtInCatalogEntries(): List<DeckEntry> = AllDocumentDecks.entries.map { reg ->
    DeckEntry(
        id = reg.id,
        title = reg.title,
        resourcePath = reg.resourcePath,
        specimens = reg.specimens,
    )
}

internal fun discoverDocumentDeckEntries(
    decksDir: Path?,
    forceRefresh: Boolean = false,
): List<DeckEntry> {
    if (decksDir == null || !Files.isDirectory(decksDir)) {
        return builtInCatalogEntries()
    }

    val absDir = decksDir.toAbsolutePath().normalize()
    val dirMtime = runCatching { Files.getLastModifiedTime(absDir) }.getOrNull()
    val nowNanos = System.nanoTime()
    val currentSpecimensEpoch = AllDocumentDecks.specimensEpoch
    if (!forceRefresh && dirMtime != null) {
        dirCatalogCache[absDir]?.let { cached ->
            if (cached.dirModified == dirMtime &&
                cached.specimensEpoch == currentSpecimensEpoch &&
                (nowNanos - cached.cachedAtNanos) < DIR_CATALOG_CACHE_TTL_NANOS
            ) {
                return cached.entries
            }
        }
    }

    val builtInEntries = builtInCatalogEntries()

    val builtInIds = builtInEntries.mapTo(HashSet()) { it.id }
    val discovered = mutableListOf<DeckEntry>()
    val files = runCatching {
        Files.list(absDir).use { stream ->
            stream.filter { p ->
                p.isRegularFile() &&
                    !p.name.startsWith(".") &&
                    deckJsonFileStem(p.name) != null
            }.sorted(Comparator.comparing { it.name }).toList()
        }
    }.getOrDefault(emptyList())

    val found = files.mapNotNull { file ->
        val rawStem = deckStemFromFileName(file.name)
        if (rawStem.isBlank() || AllDocumentDecks.byId(rawStem) != null) return@mapNotNull null
        val stem = sanitizeDeckId(rawStem, fallback = "deck")
        if (AllDocumentDecks.byId(stem) != null) return@mapNotNull null
        val (parsedId, parsedTitle) = readDeckIdAndTitle(file)
        FoundDeckFile(file, stem, id = parsedId ?: stem, title = parsedTitle)
    }
    val listedFiles = found.groupBy { it.id }.mapValues { (_, sameId) -> sameId.minWith(OriginalDeckFileFirst) }

    for (deck in found) {
        if (deck.id in builtInIds || listedFiles[deck.id] !== deck) {
            CiacolaLoggers.Deck.warn(
                "Skipping duplicate deck id '{}' at {}",
                deck.id,
                deck.file.toAbsolutePath().normalize(),
            )
            continue
        }
        discovered += DeckEntry(
            id = deck.id,
            title = deck.title ?: humanizeDeckTitle(deck.stem),
            resourcePath = "decks/${deck.file.name}",
            specimens = AllDocumentDecks.resolveSpecimensForDeck(deck.id),
            externalFilePath = deck.file.toAbsolutePath().normalize().toString(),
        )
    }

    val result = builtInEntries + discovered
    if (dirMtime != null && AllDocumentDecks.specimensEpoch == currentSpecimensEpoch) {
        dirCatalogCache[absDir] = CachedDirEntries(dirMtime, System.nanoTime(), currentSpecimensEpoch, result)
    }
    return result
}

/** A deck file in the decks folder. [stem] comes from the file name, [id] and [title] from inside the file. */
private class FoundDeckFile(val file: Path, val stem: String, val id: String, val title: String?)

/**
 * Puts the original first among files with the same deck id. A copy made in the file manager keeps the
 * id, and its name is usually the original's name with something added ("talk copy", "talk-old"). So the
 * file named after the id comes first, then the shortest name.
 */
private val OriginalDeckFileFirst: Comparator<FoundDeckFile> =
    compareBy<FoundDeckFile> { it.file.name != "${it.id}.deck.json" }.thenBy { it.file.name.length }.thenBy { it.file.name }

private fun deckStemFromFileName(fileName: String): String =
    deckJsonFileStem(fileName) ?: fileName.substringBeforeLast('.', fileName)

/** The deck id inside [file], or null when the file has no valid id or cannot be read now. */
internal fun declaredDeckId(file: Path): String? = readDeckIdAndTitle(file).first

internal fun readDeckIdAndTitle(file: Path): Pair<String?, String?> {
    val abs = file.toAbsolutePath().normalize()
    val modified = runCatching { Files.getLastModifiedTime(abs) }.getOrNull()
    val size = runCatching { Files.size(abs) }.getOrNull() ?: -1L
    val previous = deckMetaCache[abs]
    if (modified != null && size >= 0L && previous != null &&
        previous.lastModified == modified && previous.size == size
    ) {
        return previous.id to previous.title
    }
    val raw = runCatching {
        if (isCiacolaDocument(abs)) {
            CiacolaDocumentReader.open(abs).use { it.readDeck().toString(StandardCharsets.UTF_8) }
        } else {
            Files.readString(abs, StandardCharsets.UTF_8)
        }
    }.getOrNull()
        ?: return if (previous != null) previous.id to previous.title else null to null
    val obj = runCatching { DiscoveryJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: return if (previous != null) previous.id to previous.title else null to null
    val rawId = runCatching {
        (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
    val id = rawId?.takeIf(::isValidDeckId)
    val title = runCatching {
        (obj["title"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
    if (modified != null && size >= 0L) {
        deckMetaCache[abs] = CachedDeckMeta(modified, size, id, title)
    }
    return id to title
}

internal fun humanizeDeckTitle(stem: String): String =
    stem.replace('-', ' ')
        .replace('_', ' ')
        .trim()
        .split(Regex("""\s+"""))
        .filter { it.isNotEmpty() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { ch -> ch.uppercaseChar() }
        }
        .ifEmpty { "Untitled Deck" }
