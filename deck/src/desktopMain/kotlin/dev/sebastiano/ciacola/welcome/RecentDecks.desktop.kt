package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.isDeckFileThere
import dev.sebastiano.ciacola.humanizeDeckTitle
import dev.sebastiano.ciacola.readDeckIdAndTitle
import dev.sebastiano.ciacola.studio.deckFileStem
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One row of the recent decks, with what the last look at its file found. */
@Immutable
data class RecentDeckItem(val deck: RecentDeck, val status: Status = Status.Checking) {
    /** [Checking] lasts until the file system answers, which can take long on a network disk. */
    enum class Status { Checking, Available, Missing }

    val isMissing: Boolean get() = status == Status.Missing
}

/** What one look at the file of a recent deck found: whether it is there, and its entry as it is now. */
internal class RecentDeckCheck(val exists: Boolean, val deck: RecentDeck)

/**
 * The recent decks as the welcome window and the File menu show them.
 *
 * All file work runs on [io]. Each file is looked up on its own, so a disk that does not answer holds
 * up neither the window nor the other rows. Call every method on the thread of [scope], the UI thread.
 */
@Stable
internal class RecentDecks(
    private val store: RecentDecksStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val check: (RecentDeck) -> RecentDeckCheck = { checkRecentDeck(it) },
) {
    var items: List<RecentDeckItem> by mutableStateOf(emptyList())
        private set

    /** Whether the list was read. Before that, an empty [items] says nothing. */
    var isLoaded: Boolean by mutableStateOf(false)
        private set

    /** Store work runs one after another, in the order of the calls. */
    private val storeTurn = Mutex()
    private val checking = mutableSetOf<String>()

    /** Reads the list, then looks at each file. */
    fun refresh(): Job = scope.launch {
        useStore { load() }
        items.forEach { lookAt(it.deck) }
    }

    /** Puts the deck in [file], which has just opened, at the top of the list. */
    fun recordOpened(file: Path, id: String, title: String): Job {
        val openedAt = clock()
        return scope.launch {
            val deck = withContext(io) {
                val absolute = file.toAbsolutePath().normalize()
                RecentDeck(absolute.toString(), realPathOf(absolute), id, title, openedAt)
            }
            useStore { add(deck) }
            setStatus(deck.path, RecentDeckItem.Status.Available)
        }
    }

    fun remove(item: RecentDeckItem): Job = scope.launch { useStore { remove(item.deck.path) } }

    fun clear(): Job = scope.launch { useStore { clear() } }

    private suspend fun useStore(work: RecentDecksStore.() -> List<RecentDeck>) = storeTurn.withLock {
        val decks = withContext(io) { store.work() }
        val known = items.associate { it.deck.path to it.status }
        items = decks.map { RecentDeckItem(it, known[it.path] ?: RecentDeckItem.Status.Checking) }
        isLoaded = true
    }

    private fun lookAt(deck: RecentDeck) {
        // A look that still waits for its disk is not started twice, so it holds one thread at most.
        if (!checking.add(deck.path)) return
        scope.launch {
            val found = try {
                withContext(io) { runCatching { check(deck) }.getOrNull() }
            } finally {
                checking -= deck.path
            } ?: return@launch
            setStatus(deck.path, if (found.exists) RecentDeckItem.Status.Available else RecentDeckItem.Status.Missing)
            if (found.deck != deck) useStore { replace(deck.path, found.deck.keepingTimeOf(this, deck.path)) }
        }
    }

    private fun setStatus(path: String, status: RecentDeckItem.Status) {
        items = items.map { if (it.deck.path == path) it.copy(status = status) else it }
    }
}

/** The deck may have been opened again while its file was looked at: the newer time stays. */
private fun RecentDeck.keepingTimeOf(store: RecentDecksStore, path: String): RecentDeck =
    copy(openedAtMillis = store.load().firstOrNull { it.path == path }?.openedAtMillis ?: openedAtMillis)

/** Looks at the file of [deck]: is it there, and what are its title and real path now. Reads the file. */
internal fun checkRecentDeck(deck: RecentDeck, fileOps: AtomicFileOps = NativeAtomicFileOps): RecentDeckCheck {
    val file = pathOrNull(deck.path)
    if (file == null || !Files.isRegularFile(file)) {
        // A save that did not end can hide the file for a moment. Opening the deck puts it back.
        return RecentDeckCheck(exists = file != null && isDeckFileThere(file, fileOps), deck)
    }
    val (readId, readTitle) = readDeckIdAndTitle(file)
    val id = readId ?: deck.id
    val title = AllDocumentDecks.byId(id)?.title ?: readTitle ?: deck.title
    return RecentDeckCheck(exists = true, deck.copy(id = id, title = title, realPath = realPathOf(file)))
}

/** [file] with symbolic links resolved, or [file] itself when that fails. */
internal fun realPathOf(file: Path): String = runCatching { file.toRealPath() }.getOrDefault(file).toString()

/** A title for the deck in [file] when the file gives none. */
internal fun deckTitleFromFileName(file: Path): String =
    file.fileName?.toString().orEmpty().let { name -> humanizeDeckTitle(deckFileStem(name) ?: name) }
