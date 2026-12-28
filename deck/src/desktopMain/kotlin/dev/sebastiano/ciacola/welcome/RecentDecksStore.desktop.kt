package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.copyDamagedStateFile
import dev.sebastiano.ciacola.document.StudioSessionStore
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One deck file that was opened. */
@Immutable
@Serializable
data class RecentDeck(
    /** The absolute path the deck was opened with. */
    val path: String,
    /** The same file with symbolic links resolved, so one file has one entry. */
    val realPath: String = path,
    val id: String = "",
    val title: String = "",
    val openedAtMillis: Long = 0L,
)

/** What `recent-decks.json` holds, newest first. */
@Serializable
internal data class RecentDecksState(val decks: List<RecentDeck> = emptyList())

/**
 * The deck files opened lately, in [file], newest first and at most [limit].
 *
 * When [file] does not exist yet, the list starts with the deck that [seed] gives and is written at
 * once, so the seed is used one time only. A file that cannot be read gives an empty list, and the
 * first write after that keeps it as `recent-decks.corrupt.json`.
 *
 * Every method reads or writes files: never call one on the UI thread.
 */
internal class RecentDecksStore(
    val file: Path,
    private val limit: Int = MAX_RECENT_DECKS,
    private val seed: () -> RecentDeck? = { null },
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): List<RecentDeck> = synchronized(lockFor(file)) { loadUnlocked() }

    /** Puts [deck] first. Every other entry for the same file goes away. */
    fun add(deck: RecentDeck): List<RecentDeck> {
        // This can ask another disk, so it runs before the lock is taken.
        val sameFile = load().filter { isSameDeckFile(it, deck) }.mapTo(HashSet()) { it.path }
        return update { decks -> listOf(deck) + decks.filterNot { it.path in sameFile || it.path == deck.path } }
    }

    /** Replaces the entry of [path] with [deck], in its place. Entries that now name one file become one. */
    fun replace(path: String, deck: RecentDeck): List<RecentDeck> =
        update { decks -> decks.map { if (it.path == path) deck else it }.distinctBy { it.realPath } }

    fun remove(path: String): List<RecentDeck> = update { decks -> decks.filterNot { it.path == path } }

    fun clear(): List<RecentDeck> = update { emptyList() }

    private fun update(transform: (List<RecentDeck>) -> List<RecentDeck>): List<RecentDeck> =
        synchronized(lockFor(file)) {
            val before = loadUnlocked()
            val after = transform(before).take(limit)
            if (after != before || !Files.exists(file)) save(after)
            after
        }

    private fun loadUnlocked(): List<RecentDeck> {
        if (!Files.exists(file)) {
            val first = listOfNotNull(runCatching(seed).getOrNull())
            save(first)
            return first
        }
        return readFile().getOrElse { emptyList() }.take(limit)
    }

    private fun readFile(): Result<List<RecentDeck>> = runCatching {
        json.decodeFromString(RecentDecksState.serializer(), Files.readString(file, StandardCharsets.UTF_8))
            .decks.filter { it.path.isNotBlank() }.distinctBy { it.path }
    }

    /** Writes [decks]. The list is a convenience, so a write that fails is logged and Studio goes on. */
    private fun save(decks: List<RecentDeck>) {
        runCatching { write(decks) }.onFailure {
            CiacolaLoggers.Deck.warn("Could not save the recent decks: {}", it::class.simpleName)
        }
    }

    private fun write(decks: List<RecentDeck>) {
        if (Files.exists(file) && readFile().isFailure) {
            val copy = copyDamagedStateFile(file)
            CiacolaLoggers.Deck.warn("Replacing a recent decks file that cannot be read; copy kept: {}", copy != null)
        }
        val target = file.toAbsolutePath().normalize()
        val parent = target.parent ?: Path.of(".")
        Files.createDirectories(parent)
        val tmp = Files.createTempFile(parent, ".${target.fileName}.", ".tmp")
        try {
            Files.writeString(tmp, json.encodeToString(RecentDecksState.serializer(), RecentDecksState(decks)) + "\n")
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    companion object {
        const val MAX_RECENT_DECKS = 20
        const val FILE_NAME = "recent-decks.json"

        private val fileLocks = ConcurrentHashMap<Path, Any>()

        private fun lockFor(file: Path): Any =
            fileLocks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

        /** The app's own list, one for all workspaces. The deck that [session] remembers starts it. */
        fun forApp(
            session: StudioSessionStore,
            fileOfDeckId: (String) -> Path?,
            appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
        ): RecentDecksStore =
            RecentDecksStore(appPaths.configDir.resolve(FILE_NAME)) { recentDeckFromSession(session, fileOfDeckId) }
    }
}

/**
 * The deck that [session] remembers, or `null` when it remembers none or an example that is no file.
 * It does not touch the deck file, which can be on a slow disk: the first check of the list does.
 */
internal fun recentDeckFromSession(session: StudioSessionStore, fileOfDeckId: (String) -> Path?): RecentDeck? {
    if (!session.hasSavedSession()) return null
    val state = session.load()
    val file = state.activeDeckFile?.takeIf { it.isNotBlank() }?.let(::pathOrNull)
        ?: state.activeDeckId?.let(fileOfDeckId)
        ?: return null
    val absolute = file.toAbsolutePath().normalize()
    return RecentDeck(
        path = absolute.toString(),
        id = state.activeDeckId.orEmpty(),
        title = deckTitleFromFileName(absolute),
        openedAtMillis = runCatching { Files.getLastModifiedTime(session.sessionFile).toMillis() }.getOrDefault(0L),
    )
}

/**
 * Whether [a] and [b] name one file: the same real path, or the same name in another letter case or
 * Unicode form and the same file on disk. Only files with such names are looked up on disk.
 */
internal fun isSameDeckFile(a: RecentDeck, b: RecentDeck): Boolean {
    if (a.path == b.path || a.realPath == b.realPath) return true
    val first = pathOrNull(a.realPath) ?: return false
    val second = pathOrNull(b.realPath) ?: return false
    if (comparableName(first) != comparableName(second)) return false
    return runCatching { Files.isSameFile(first, second) }.getOrDefault(false)
}

private fun comparableName(file: Path): String =
    Normalizer.normalize(file.fileName?.toString().orEmpty(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

/** [raw] as a path, or `null` when this system does not accept it as one. */
internal fun pathOrNull(raw: String): Path? = runCatching { Path.of(raw) }.getOrNull()
