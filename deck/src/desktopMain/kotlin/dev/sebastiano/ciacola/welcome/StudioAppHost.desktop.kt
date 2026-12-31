package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.cachedEntries
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.document.isDeckFileThere
import dev.sebastiano.ciacola.document.restoreDeckFile
import dev.sebastiano.ciacola.inspector.design.revealInFileManager
import dev.sebastiano.ciacola.inspector.lint.closeSharedDeckCheckScenes
import dev.sebastiano.ciacola.listFirstDeck
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.DECK_FILE_ENDINGS_TEXT
import dev.sebastiano.ciacola.studio.DeckLoads
import dev.sebastiano.ciacola.studio.StudioHotReload
import dev.sebastiano.ciacola.studio.deckOpenFailedMessage
import dev.sebastiano.ciacola.studio.externalDeckEntryFor
import dev.sebastiano.ciacola.studio.prepareStudioState
import dev.sebastiano.ciacola.studio.resolveInitialDeck
import dev.sebastiano.ciacola.studio.studioSessionStore
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a deck did not open or was not created. [seq] tells two messages with the same text apart. */
@Immutable
internal data class WelcomeProblem(val seq: Int, val message: String)

/**
 * What the app shows: Studio with the deck of [launch], or the welcome window while [launch] is `null`.
 *
 * `main` creates it outside composition and closes it after the last window. It opens a deck in its
 * own [scope], so the deck's snapshot state is created in the global snapshot, never while composing.
 * The scope is not one of the application's either: the application waits for its own effects when it
 * quits, and a file on a disk that does not answer must not hold that up.
 */
@Stable
internal class StudioAppHost(
    initialLaunch: StudioLaunch?,
    val recentDecks: RecentDecks,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The files that the system asks the app to open, also the ones from before this host. */
    val openRequests: OpenFileRequests = OpenFileRequests(),
    private val openLaunch: suspend (DeckEntry) -> StudioLaunch,
) {
    /** Loads the decks, also the ones that the user chooses in Studio. */
    val deckLoads = DeckLoads(scope)

    var launch: StudioLaunch? by mutableStateOf(initialLaunch)
        private set

    /** The name of the deck that is opening, until Studio shows it or [problem] says why not. */
    var openingDeck: String? by mutableStateOf(null)
        private set

    var problem: WelcomeProblem? by mutableStateOf(null)
        private set

    /** What Studio says once it shows the deck that opened from the welcome window. */
    private var openedNotice: String? = null

    private var openJob: Job? = null
    private var attempt = 0

    /** Opens the deck in [file] from the welcome window. */
    fun openFile(file: Path, name: String = file.fileName?.toString().orEmpty(), rememberedId: String? = null) =
        open(name, { deckOpenFailedMessage(name, it) }) { withContext(io) { deckEntryToOpen(file, rememberedId) } }

    /** Opens the first file of [request] from the welcome window. With a deck open, Studio takes the request. */
    fun openRequested(request: OpenFileRequest) {
        if (launch != null || !openRequests.take(request)) return
        open(request.name, request::failedMessage, openedNotice = request.othersNotice) { entryOf(request.file) }
    }

    /** What Studio says about the deck that opened from the welcome window, once, or `null`. */
    fun takeOpenedNotice(): String? = openedNotice.also { openedNotice = null }

    fun openRecent(item: RecentDeckItem) {
        val file = pathOrNull(item.deck.path) ?: return
        openFile(file, item.deck.title, rememberedId = item.deck.id)
    }

    fun openExample(example: DeckEntry) = openDeck(example)

    /** Opens [deck] while Studio is closed. */
    fun openDeck(deck: DeckEntry) = open(deck.title, { deckOpenFailedMessage(deck.title, it) }) { deck }

    /** Creates the deck that [choice] asks for and opens it. */
    fun createDeck(choice: NewDeckChoice) =
        open(choice.name, { newDeckFailedMessage(choice, it) }) { createDeckFile(choice, openFile = null) }

    /** Creates the deck that [choice] asks for and returns its entry. [openFile] is never replaced. */
    suspend fun createDeckFile(choice: NewDeckChoice, openFile: Path?): DeckEntry {
        val knownIds = recentDecks.items.mapTo(HashSet()) { it.deck.id }
        return onDisk { deckEntryToOpen(createNewDeck(choice, knownIds, openFile)) }
    }

    /** The entry of a recent deck that the user chose while Studio is open. */
    suspend fun entryOf(item: RecentDeckItem): DeckEntry = onDisk {
        deckEntryToOpen(pathOrNull(item.deck.path) ?: throw DeckFileException(FILE_IS_GONE), item.deck.id)
    }

    /** The entry of the deck in [file], for Studio to open. */
    suspend fun entryOf(file: Path): DeckEntry = onDisk { deckEntryToOpen(file) }

    /**
     * Runs [block] in [scope], also for a caller in the application's scope. Cancelling cannot interrupt a
     * disk that does not answer, and the application would wait for the call before it quits.
     */
    private suspend fun <T> onDisk(block: () -> T): T {
        val work = scope.async(io) { block() }
        try {
            return work.await()
        } finally {
            work.cancel()
        }
    }

    private fun open(
        name: String,
        describe: (Throwable) -> String,
        openedNotice: String? = null,
        entry: suspend () -> DeckEntry,
    ) {
        if (launch != null) return
        // A deck on a disk that does not answer must not keep the user from choosing another one.
        openJob?.cancel()
        val current = ++attempt
        problem = null
        openingDeck = name
        openJob = scope.launch {
            try {
                val deck = entry()
                val opened = deckLoads.load(deck, release = { it.sessions.close() }) { openLaunch(deck) }
                opened.prewarmFontResolver()
                this@StudioAppHost.openedNotice = openedNotice
                Snapshot.withMutableSnapshot {
                    openingDeck = null
                    launch = opened
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (current != attempt) return@launch
                openingDeck = null
                problem = WelcomeProblem(current, describe(t))
                // A file that is gone shows so in the list.
                recentDecks.refresh()
            }
        }
    }

    fun dismissProblem() {
        problem = null
    }

    fun reveal(item: RecentDeckItem) {
        scope.launch(io) { pathOrNull(item.deck.path)?.let(::revealInFileManager) }
    }

    /** A deck reached the screen without a load error. A deck with a file goes on the recent list. */
    fun onDeckLoaded(entry: DeckEntry, session: ActiveDeckSession) {
        val file = (session.source as? DeckSource.File)?.place ?: return
        recentDecks.recordOpened(file, entry.id, entry.title)
    }

    /**
     * Leaves Studio for the welcome window. Everything must be saved before. The file lock is free when
     * this returns, so the same deck can open again at once.
     */
    fun closeDeck() {
        val closing = launch ?: return
        Snapshot.withMutableSnapshot {
            problem = null
            launch = null
        }
        closing.sessions.close()
    }

    /** Closes what outlives the windows, when the app quits. [launch] stays, for a restart to read. */
    fun close() {
        scope.cancel()
        launch?.close() ?: closeSharedDeckCheckScenes()
    }

    /** What a restarted app must show again. */
    val restart: StudioRestart get() = StudioRestart.of(launch?.sessions?.active?.entry)

    /**
     * Keeps the application running while one window closes and the next one opens: an application ends
     * when it has no window and no running effect.
     */
    @Composable
    fun KeepApplicationRunning() {
        LaunchedEffect(Unit) { awaitCancellation() }
    }

    companion object {
        /** Decides what to show first, and opens the deck for it if there is one. Call it before any composition. */
        fun start(workspaceRoot: Path, openRequests: OpenFileRequests): StudioAppHost {
            val storyboardDir = prepareStudioState()
            val session = studioSessionStore(storyboardDir)
            val start = chooseStudioStart(StudioHotReload.isActive) { session.load().activeDeckId != null }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            return StudioAppHost(
                initialLaunch = openFirstDeck(start, workspaceRoot, storyboardDir),
                recentDecks = RecentDecks(RecentDecksStore.forApp(session, ::fileOfCatalogDeck), scope),
                scope = scope,
                openRequests = openRequests,
                openLaunch = { StudioLaunch.openChosen(workspaceRoot, storyboardDir, it) },
            )
        }
    }
}

/** The launch for [start], or `null` for the welcome window. */
internal fun openFirstDeck(start: StudioStart, workspaceRoot: Path, storyboardDir: Path): StudioLaunch? = when (start) {
    StudioStart.Welcome -> null
    StudioStart.NamedOrLastDeck -> StudioLaunch.resolve(workspaceRoot, storyboardDir)
    is StudioStart.Reopen -> StudioLaunch.resolve(workspaceRoot, storyboardDir) { opened ->
        val external = start.file?.let(::pathOrNull)?.let { externalDeckEntryFor(it, rememberedId = start.deckId) }
        if (external != null) listFirstDeck(external, opened) else resolveInitialDeck(storyboardDir, start.deckId, opened = opened)
    }
}

/** The examples of the welcome window: the decks that come with the app. */
internal fun exampleDecks(): List<DeckEntry> = DeckCatalog.cachedEntries().filterNot { it.isExternalFile }

/** The file of the deck [id] in the decks folder, or `null` when there is none, as for an example. */
private fun fileOfCatalogDeck(id: String): Path? =
    DeckCatalog.byIdOrNull(id)?.let { (resolveDeckSource(it) as? DeckSource.File)?.file }

/** The entry for the deck in [file]. Throws [DeckFileException] when it is gone or is no deck file. */
internal fun deckEntryToOpen(
    file: Path,
    rememberedId: String? = null,
    fileOps: AtomicFileOps = NativeAtomicFileOps,
): DeckEntry {
    // On Windows, a save that did not end can have left the file under another name. Its id is in the file.
    if (!Files.isRegularFile(file) && !isCiacolaDocument(file)) restoreDeckFile(file, fileOps)
    if (!isDeckFileThere(file, fileOps)) throw DeckFileException(FILE_IS_GONE)
    return externalDeckEntryFor(file, rememberedId = rememberedId?.takeIf { it.isNotBlank() })
        ?: throw DeckFileException(DECK_FILE_ENDINGS_TEXT)
}

internal fun newDeckFailedMessage(choice: NewDeckChoice, error: Throwable): String {
    val reason = (error as? DeckFileException)?.message ?: "${error::class.simpleName}."
    return "Could not create “${choice.name}”: $reason"
}

private const val FILE_IS_GONE = "the file is not there any more."
