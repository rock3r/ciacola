package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.studio.LatestDeckChoice
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.deckOpenFailedMessage
import java.awt.Desktop
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** Files that the user asked the system to open in the app. The app opens the first one. */
@Immutable
internal data class OpenFileRequest(val files: List<Path>) {
    init {
        require(files.isNotEmpty())
    }

    val file: Path get() = files.first()
    val name: String get() = nameOf(file)

    /** Says that only the first file opened, or `null` when there are no others. */
    val othersNotice: String?
        get() = when (files.size) {
            1 -> null
            2 -> "Ciacola opens one deck at a time. “${nameOf(files[1])}” was not opened."
            else -> "Ciacola opens one deck at a time. ${files.size - 1} other files were not opened."
        }

    /** Says why the first file did not open, and that the others did not open either. */
    fun failedMessage(error: Throwable): String = listOfNotNull(deckOpenFailedMessage(name, error), othersNotice).joinToString(" ")

    /** Says that nothing opened, because the audience saw the slides. */
    val presentingNotice: String
        get() = if (files.size == 1) {
            "“$name” was not opened because you were presenting. To open it, choose File ▸ Open…"
        } else {
            "${files.size} files were not opened because you were presenting. To open one, choose File ▸ Open…"
        }

    private fun nameOf(path: Path): String = (path.fileName ?: path).toString()
}

/**
 * The files that a double click, a drop on the Dock icon, "Open With" or the command line asks the app
 * to open. A request waits here until the welcome window or Studio takes it, so it can come from any
 * thread, and before there is a window.
 */
@Stable
internal class OpenFileRequests {
    private val lock = Any()

    var pending: OpenFileRequest? by mutableStateOf(null)
        private set

    /** Asks for [files]. The first one opens. A request that still waits joins this one, behind its files. */
    fun submit(files: List<Path>) {
        if (files.isEmpty()) return
        synchronized(lock) { pending = OpenFileRequest((files + pending?.files.orEmpty()).distinct()) }
    }

    /** Removes [request], and returns false when a newer one has replaced it. */
    fun take(request: OpenFileRequest): Boolean = synchronized(lock) {
        (pending === request).also { if (it) pending = null }
    }

    /**
     * Listens to the open-file events of macOS. Other systems start a process with the path as argument.
     * Java keeps the events that come before the first handler, also the one that starts the app, and
     * gives them to it. So this is called once and never undone: without a handler, events would be lost.
     */
    fun listen() {
        // On Linux, asking for the desktop loads GTK, and there are no such events.
        if (!System.getProperty("os.name").orEmpty().startsWith("Mac")) return
        runCatching {
            if (!Desktop.isDesktopSupported()) return
            val desktop = Desktop.getDesktop()
            if (!desktop.isSupported(Desktop.Action.APP_OPEN_FILE)) return
            desktop.setOpenFileHandler { event ->
                CiacolaLoggers.Deck.info("The system asked to open {} file(s)", event.files.size)
                submit(event.files.map(File::toPath))
            }
        }.onFailure { CiacolaLoggers.Deck.warn("Cannot listen to open-file events: {}", it.toString()) }
    }

    companion object {
        /** The requests of an app that starts with [args]. */
        fun fromArguments(args: Array<String>): OpenFileRequests =
            OpenFileRequests().apply { submit(listOfNotNull(deckFileArgument(args))) }
    }
}

/**
 * The file to open when the app starts with [args]: the only argument, as in `ciacola talk.ciacola`.
 * It is `null` for a command such as `lint`, for an option, and for more than one argument.
 */
internal fun deckFileArgument(args: Array<String>): Path? {
    if (DeckCli.isCommand(args)) return null
    val argument = args.singleOrNull()?.takeIf { it.isNotBlank() && !it.startsWith("-") } ?: return null
    return pathOrNull(argument)?.toAbsolutePath()?.normalize()
}

/** Opens the requested files while the welcome window shows. */
@Composable
internal fun OpenRequestedFilesFromWelcome(host: StudioAppHost) {
    LaunchedEffect(host) {
        snapshotFlow { host.openRequests.pending }.filterNotNull().collect { host.openRequested(it) }
    }
}

/**
 * Opens the requested files while Studio shows a deck. [openDeck] is what Open… uses, so it saves the
 * open deck first. A request never interrupts a show: it waits, and after the show Studio only says
 * that the file was not opened. A request is a choice of [choices] when Studio starts to read its file. When
 * the user then chooses another deck, Studio drops the request and says nothing.
 */
@Composable
internal fun OpenRequestedFilesInStudio(
    host: StudioAppHost,
    workspace: StudioWorkspaceController,
    choices: LatestDeckChoice,
    openDeck: (DeckEntry) -> Unit,
) {
    val latestOpenDeck by rememberUpdatedState(openDeck)
    LaunchedEffect(host, workspace) {
        val requests = host.openRequests
        host.takeOpenedNotice()?.let { workspace.showNotice(it, StudioNotice.Kind.Information) }
        while (true) {
            val request = snapshotFlow { requests.pending }.filterNotNull().first()
            if (workspace.isStageShownToAudience) {
                snapshotFlow { workspace.isStageShownToAudience }.first { !it }
                // The one that waits now also has the files that came later in the show.
                val missed = requests.pending ?: continue
                if (requests.take(missed)) workspace.showNotice(missed.presentingNotice, StudioNotice.Kind.Information)
                continue
            }
            val read = readUnlessReplaced(host, request, choices)
            if (read == null) {
                // Nothing to take when a newer request replaced this one.
                requests.take(request)
                continue
            }
            val entry = read.getOrElse { t ->
                if (requests.take(request)) {
                    workspace.showNotice(request.failedMessage(t), StudioNotice.Kind.Error)
                    host.recentDecks.refresh()
                }
                continue
            }
            // While the file was read, a show can have started, or another file can have come.
            if (workspace.isStageShownToAudience || !requests.take(request)) continue
            val storeBefore = workspace.store
            latestOpenDeck(entry)
            val notice = request.othersNotice ?: continue
            workspace.showNotice(notice, StudioNotice.Kind.Information)
            val shown = workspace.notice?.seq
            launch {
                // Studio removes its message when another deck opens, so show this one again then. A
                // newer message, such as why the deck did not open, stays.
                snapshotFlow { workspace.store !== storeBefore || workspace.notice?.seq != shown }.first { it }
                if (workspace.store !== storeBefore) workspace.showNotice(notice, StudioNotice.Kind.Information)
            }
        }
    }
}

/**
 * Reads the deck of [request], or returns `null` as soon as a newer request or another choice of the user
 * replaces it. A disk that does not answer must not keep the user from opening another file, so this does not
 * wait for that read to end.
 */
private suspend fun CoroutineScope.readUnlessReplaced(
    host: StudioAppHost,
    request: OpenFileRequest,
    choices: LatestDeckChoice,
): Result<DeckEntry>? {
    lateinit var read: Deferred<Result<DeckEntry>>
    val choice = choices.start { async { runCatching { host.entryOf(request.file) } }.also { read = it } }
    val replaced = launch { snapshotFlow { host.openRequests.pending !== request }.first { it } }
    select<Unit> {
        read.onJoin {}
        replaced.onJoin {}
    }
    read.cancel()
    replaced.cancel()
    // A newer choice cancels the read, also when it comes just as the read ends.
    if (!choices.isLatest(choice) || host.openRequests.pending !== request) return null
    return read.await()
}
