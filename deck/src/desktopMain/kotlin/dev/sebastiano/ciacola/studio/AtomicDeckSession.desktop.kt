package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.openReadOnlyFileDeckStore
import dev.sebastiano.ciacola.decks.openReadOnlyResourceDeckStore
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.CiacolaDocumentCopy
import dev.sebastiano.ciacola.document.CiacolaDocumentSync
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.followDeckLink
import dev.sebastiano.ciacola.inspector.sync.DocumentLoadStateGate
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Atomic bundle representing a fully decoded, lock-acquired deck session.
 *
 * Pre-opening [ActiveDeckSession] off the active composition before swapping [Main]'s state
 * guarantees zero frames of mixed deck title / blank stage / loading flash when switching decks.
 */
@Stable
data class ActiveDeckSession(
    val entry: DeckEntry,
    val source: DeckSource,
    val store: DeckDocumentStore,
    val fileSync: DeckFileSync?,
    val loadToken: Int,
    /** The `.ciacola` document that the deck comes from. `null` for a deck file of its own. */
    val documentCopy: CiacolaDocumentCopy? = null,
) {
    /** Writes the document back. `null` for a deck file of its own, and for a document that is only viewed. */
    val documentSync: CiacolaDocumentSync? get() = documentCopy as? CiacolaDocumentSync

    /** Releases the deck file, then the document. It saves nothing. */
    fun closeFiles(closeSync: (DeckFileSync) -> Unit = DeckFileSync::close) {
        fileSync?.let { sync -> runCatching { closeSync(sync) } }
        documentCopy?.let { copy -> runCatching { copy.close() } }
    }
}

/**
 * Decodes and opens [entry] completely before returning so callers can swap UI state in a single
 * atomic Compose snapshot update. Releases the file lock if cancelled before it returns, also when
 * the deck was already open and only the way back to the caller was cancelled.
 */
suspend fun preOpenDeckSession(
    entry: DeckEntry,
    recoveryRootDir: Path,
    loadToken: Int,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
    dataDir: Path = CiacolaAppPaths.current().dataDir,
): ActiveDeckSession {
    val startNanos = System.nanoTime()
    val opened = AtomicReference<ActiveDeckSession?>(null)
    val session = try {
        openDeckSession(entry, recoveryRootDir, loadToken, decksDirProperty, dataDir, onOpened = opened::set)
    } catch (c: CancellationException) {
        // The session never reached the caller, so nobody else can release its file lock.
        opened.get()?.closeFiles()
        throw c
    } catch (t: Throwable) {
        CiacolaLoggers.Deck.warn(
            "Deck {} failed to load after {} ms",
            entry.id,
            CiacolaLoggers.elapsedMs(startNanos),
            t,
        )
        throw t
    }
    logDeckLoaded(session, CiacolaLoggers.elapsedMs(startNanos))
    return session
}

/** One line per deck load: INFO when it loaded, WARN when the deck is invalid or read-only. */
internal fun logDeckLoaded(session: ActiveDeckSession, durationMs: Long) {
    val log = CiacolaLoggers.Deck
    val deckId = session.entry.id
    val slideCount = session.store.committedDocument.slides.size
    val source = when (val source = session.source) {
        is DeckSource.File -> source.place.toAbsolutePath().normalize().toString()
        is DeckSource.Resource -> "resource:${source.resourcePath}"
    }
    when (val load = session.store.load) {
        DeckLoadState.Loaded -> log.info(
            "Loaded deck {} ({} slides, {}) from {} in {} ms",
            deckId,
            slideCount,
            if (session.store.isReadOnly) "read-only" else "writable",
            source,
            durationMs,
        )

        is DeckLoadState.Invalid -> log.warn(
            "Deck {} is invalid ({} load errors) at {}; loaded in {} ms",
            deckId,
            load.errors.size,
            source,
            durationMs,
        )

        is DeckLoadState.ReadOnlyNewerFormat -> log.warn(
            "Deck {} uses format {} (newer than {}), opened read-only from {} in {} ms",
            deckId,
            load.foundVersion,
            load.supportedVersion,
            source,
            durationMs,
        )

        DeckLoadState.Loading -> log.warn("Deck {} is still loading after {} ms ({})", deckId, durationMs, source)
    }
}

private suspend fun openDeckSession(
    entry: DeckEntry,
    recoveryRootDir: Path,
    loadToken: Int,
    decksDirProperty: String?,
    dataDir: Path,
    onOpened: (ActiveDeckSession) -> Unit,
): ActiveDeckSession = withContext(Dispatchers.IO) {
    currentCoroutineContext().ensureActive()
    val source = when (val resolved = resolveDeckSource(entry, decksDirProperty)) {
        // The first image makes this folder. It must stay the same when the deck id changes while the deck is open.
        is DeckSource.File -> resolved.copy(assetsDir = resolved.assetsDir ?: resolved.file.resolveSibling("${entry.id}.assets"))
        is DeckSource.Resource -> resolved
    }
    when (source) {
        is DeckSource.File -> {
            val document = source.document
            if (document != null) {
                return@withContext openDocumentSession(entry, document, dataDir, recoveryRootDir, loadToken).also(onOpened)
            }
            // The file sync also takes a missing file: it reports it, and loads the deck when the file is back.
            val isMissing = !Files.exists(source.file, LinkOption.NOFOLLOW_LINKS)
            val isWritable = Files.isRegularFile(source.file) &&
                Files.isWritable(source.file) &&
                (followDeckLink(source.file).parent?.let(Files::isWritable) != false)
            if (!isMissing && !isWritable) {
                val store = openReadOnlyFileDeckStore(entry, source.file, source.assetsDir)
                currentCoroutineContext().ensureActive()
                return@withContext ActiveDeckSession(
                    entry = entry,
                    source = source,
                    store = store,
                    fileSync = null,
                    loadToken = loadToken,
                )
            }
            val store = DeckDocumentStore(
                specimens = entry.specimens,
            )
            val sync = DeckFileSync(
                targetFile = source.file,
                recoveryRootDir = recoveryRootDir,
                store = store,
                specimenRegistry = entry.specimens,
            )
            try {
                sync.open()
                currentCoroutineContext().ensureActive()
            } catch (c: CancellationException) {
                runCatching { sync.close() }
                throw c
            } catch (t: Throwable) {
                runCatching { sync.close() }
                throw t
            }
            ActiveDeckSession(
                entry = entry,
                source = source,
                store = store,
                fileSync = sync,
                loadToken = loadToken,
            ).also(onOpened)
        }
        is DeckSource.Resource -> {
            val store = openReadOnlyResourceDeckStore(entry)
            currentCoroutineContext().ensureActive()
            ActiveDeckSession(
                entry = entry,
                source = source,
                store = store,
                fileSync = null,
                loadToken = loadToken,
            )
        }
    }
}

/**
 * Opens the initial deck synchronously at application startup so frame 0 renders the decoded deck
 * immediately without a `Loading` flash.
 */
fun openInitialDeckSession(
    entry: DeckEntry,
    recoveryRootDir: Path,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): ActiveDeckSession = runBlocking {
    preOpenDeckSession(
        entry = entry,
        recoveryRootDir = recoveryRootDir,
        loadToken = 0,
        decksDirProperty = decksDirProperty,
    )
}

/**
 * Applies a chosen recovery `.deck.json` file into [store] as an external change. Returns `false`,
 * and changes nothing, when the file cannot be read or is not a valid deck.
 *
 * It does not settle a problem with the deck file itself: over a damaged file, or one with a change
 * that Studio has not loaded, the banner stays, and the author still chooses which version to keep.
 * In a read-only deck the copy opens for viewing only.
 */
fun openRecoveryCopyIntoStore(
    recoveryPath: Path,
    entry: DeckEntry,
    store: DeckDocumentStore,
    specimens: DeckSpecimenRegistry = AllDocumentDecks.resolveSpecimensForDeck(entry.id),
): Boolean {
    val raw = runCatching { Files.readString(recoveryPath, StandardCharsets.UTF_8) }.getOrNull() ?: return false
    val decoded = DeckDocumentCodec.decode(
        rawText = raw,
        specimens = specimens,
        migrations = DeckMigrations.Default,
    )
    if (decoded !is DeckDecodeResult.Success) return false
    if (store.isReadOnly) return store.viewRecoveryCopy(decoded.document, recoveryPath.fileName.toString(), decoded.lintIssues)
    store.applyExternalChange(
        newDocument = decoded.document,
        label = "Open recovery copy",
        markAsSaved = false,
        issues = decoded.lintIssues,
    )
    // A copy equal to the open deck leaves nothing to save, so the state stays as it is.
    if (store.isDirty) {
        val overwrote = (store.sync as? SyncState.Conflict)?.info?.kind == ConflictKind.Overwrote
        store.reconcileSyncState(clearWriteFailed = true, clearConflict = overwrote)
    }
    return true
}

/**
 * Sync banner + recovery picker + guarded-close decorator mounted inside the Story window.
 * [dialogs] is composed there too, also for a deck without file sync.
 */
@Composable
fun rememberDocumentSyncGateWindow(
    syncController: DocumentSyncController?,
    store: DeckDocumentStore,
    onAllowClose: () -> Unit,
    isAudiencePresentingProvider: () -> Boolean = { false },
    dialogs: @Composable () -> Unit = {},
): EaselWindow {
    val latestDialogs by androidx.compose.runtime.rememberUpdatedState(dialogs)
    val latestIsAudiencePresenting by androidx.compose.runtime.rememberUpdatedState(isAudiencePresentingProvider)
    return remember(syncController, store) {
        object : EaselWindow {
            override val name: String = "SyncGate"
            override var visible: Boolean = false
            override val decorator: ContentDecorator = ContentDecorator { content ->
                val sync = syncController
                if (sync != null) {
                    DocumentLoadStateGate(
                        store = store,
                        controller = sync,
                        onAllowClose = onAllowClose,
                        isAudiencePresentingProvider = { latestIsAudiencePresenting() },
                        unusableFileInContent = true,
                    ) {
                        content()
                    }
                } else {
                    content()
                }
                latestDialogs()
            }

            @Composable
            override fun MenuScope.Menu() = Unit

            @Composable
            override fun Content() = Unit
        }
    }
}
