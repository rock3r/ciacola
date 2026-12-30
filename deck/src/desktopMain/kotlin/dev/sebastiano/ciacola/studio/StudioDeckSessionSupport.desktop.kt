package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.deckJsonFileStem
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.HistoryTarget
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.render.buildDocumentSpeakerNotes
import dev.sebastiano.ciacola.forExternalFile
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.presenter.DeckSpeakerNotes
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.openComposerForElements
import dev.sebastiano.ciacola.review.openComposerForAnimation
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.review.SlideReviewWindow
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay

/** System property listing deck ids to cycle through after launch while logging switch timings. */
const val DECK_SWITCH_PROBE_PROPERTY = "ciacola.deckSwitchProbe"

/** Optional file the deck switch probe appends its timing lines to. */
const val DECK_SWITCH_PROBE_OUT_PROPERTY = "ciacola.deckSwitchProbeOut"

/**
 * Logs every interactive deck switch timing at INFO when `true`; without it the timing goes to the
 * app log at DEBUG only.
 */
const val DECK_SWITCH_LOG_PROPERTY = "ciacola.logDeckSwitch"

internal const val DECK_FILE_SUFFIX = ".deck.json"

/** How a message says which files Studio opens. */
internal const val DECK_FILE_ENDINGS_TEXT = "the name of a deck file ends in ${CiacolaDocumentFormat.EXTENSION} or $DECK_FILE_SUFFIX."

/** [fileName] without the ending of a `.ciacola` document or a deck file, or `null` when it has neither. */
internal fun deckFileStem(fileName: String): String? = when {
    fileName.endsWith(CiacolaDocumentFormat.EXTENSION, ignoreCase = true) -> fileName.dropLast(CiacolaDocumentFormat.EXTENSION.length)
    else -> deckJsonFileStem(fileName)
}

/** Wall-clock phases of one deck switch, in milliseconds. */
data class DeckSwitchTiming(
    val fromDeckId: String,
    val toDeckId: String,
    /** Decode + validate + file lock off the UI thread ([preOpenDeckSession]). */
    val preOpenMs: Long,
    /** Request → first fully composed, laid out, and drawn frame of the new deck. */
    val totalMs: Long,
) {
    fun formatLine(): String =
        "deck-switch $fromDeckId -> $toDeckId: preOpen=${preOpenMs}ms firstFrame=${totalMs}ms"
}

/** Measures interactive deck switches from request to the first drawn frame of the new deck. */
@Stable
class DeckSwitchTimer(private val nanoClock: () -> Long = System::nanoTime) {
    private var startedAt: Long? = null
    private var preOpenDoneAt: Long? = null
    private var fromId: String = ""
    private var toId: String = ""

    var lastTiming: DeckSwitchTiming? by mutableStateOf(null)
        private set

    val history: MutableList<DeckSwitchTiming> = mutableListOf()

    fun markRequested(fromDeckId: String, toDeckId: String) {
        fromId = fromDeckId
        toId = toDeckId
        startedAt = nanoClock()
        preOpenDoneAt = null
    }

    fun markPreOpened() {
        preOpenDoneAt = nanoClock()
    }

    /** Call after the frame that drew the new deck completed. */
    fun markFirstFrameDrawn(): DeckSwitchTiming? {
        val started = startedAt ?: return null
        val now = nanoClock()
        val timing = DeckSwitchTiming(
            fromDeckId = fromId,
            toDeckId = toId,
            preOpenMs = ((preOpenDoneAt ?: now) - started) / 1_000_000L,
            totalMs = (now - started) / 1_000_000L,
        )
        startedAt = null
        lastTiming = timing
        history += timing
        val requested = System.getProperty(DECK_SWITCH_LOG_PROPERTY).toBoolean() ||
            System.getProperty(DECK_SWITCH_PROBE_PROPERTY) != null
        // One line per switch, never per frame. INFO only when asked for: routine switches are noise.
        if (requested) {
            CiacolaLoggers.Deck.info("{}", timing.formatLine())
        } else {
            CiacolaLoggers.Deck.debug("{}", timing.formatLine())
        }
        if (requested) {
            System.getProperty(DECK_SWITCH_PROBE_OUT_PROPERTY)?.let { out ->
                runCatching {
                    Files.writeString(
                        Path.of(out),
                        timing.formatLine() + "\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND,
                    )
                }
            }
        }
        return timing
    }
}

/** Suspends until the frame that composes the current snapshot has been fully drawn. */
suspend fun awaitNextDrawnFrame() {
    withFrameNanos { }
    withFrameNanos { }
}

/**
 * When `-Dciacola.deckSwitchProbe=<id>,<id>,…` is set, cycles through those decks after launch so
 * real-app switch latency can be measured end to end (timings are printed by [DeckSwitchTimer]).
 */
@Composable
fun DeckSwitchProbeEffect(
    timer: DeckSwitchTimer,
    onRequestSwitch: (DeckEntry) -> Unit,
    entriesProvider: () -> List<DeckEntry> = { DeckCatalog.discoverEntries() },
) {
    val probe = System.getProperty(DECK_SWITCH_PROBE_PROPERTY)?.trim().orEmpty()
    if (probe.isEmpty()) return
    val latestSwitch by rememberUpdatedState(onRequestSwitch)
    val latestEntriesProvider by rememberUpdatedState(entriesProvider)
    LaunchedEffect(probe) {
        val entries = latestEntriesProvider()
        val ids = probe.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        delay(PROBE_SETTLE_MS)
        for (id in ids) {
            val entry = entries.firstOrNull { it.id == id } ?: continue
            val before = timer.history.size
            latestSwitch(entry)
            var waited = 0L
            while (timer.history.size == before && waited < PROBE_TIMEOUT_MS) {
                delay(PROBE_POLL_MS)
                waited += PROBE_POLL_MS
            }
            delay(PROBE_SETTLE_MS)
        }
    }
}

private const val PROBE_SETTLE_MS = 2_500L
private const val PROBE_POLL_MS = 50L
private const val PROBE_TIMEOUT_MS = 120_000L

/** Shows the native file picker filtered to `.ciacola` documents and `*.deck.json` files. */
fun pickDeckJsonFile(title: String = "Open Deck"): Path? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> deckFileStem(name) != null }
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val file = dialog.file ?: return null
    return Path.of(dir, file)
}

/**
 * Builds a [DeckEntry] for a `.ciacola` document or an external `<id>.deck.json` file via [DeckEntry.Companion.forExternalFile],
 * preserving curated catalog titles when the id matches a built-in deck while binding
 * [DeckEntry.externalFilePath] to [file] so `resolveDeckSource` opens the chosen file directly.
 * [rememberedId] is the id to use when the file gives none. It reads the file, so call it off the UI thread.
 */
fun externalDeckEntryFor(
    file: Path,
    catalog: List<DeckEntry> = DeckCatalog.entries,
    rememberedId: String? = null,
): DeckEntry? {
    val name = file.fileName?.toString() ?: return null
    if (deckFileStem(name).isNullOrBlank()) return null
    val external = DeckEntry.forExternalFile(file, rememberedId)
    // A copy of the author's own deck has the same id and can have another title, so only a built-in deck gives its title.
    val catalogMatch = catalog.firstOrNull { it.id == external.id && !it.isExternalFile }
    return if (catalogMatch != null && Files.isRegularFile(file)) {
        external.copy(title = catalogMatch.title, specimens = catalogMatch.specimens)
    } else {
        external
    }
}

/** Directory to treat as the decks dir when opening [file] (so `resolveDeckSource` picks the file). */
fun decksDirFor(file: Path): String? = file.toAbsolutePath().normalize().parent?.toString()

/**
 * Snapshot-observable speaker notes for the Presenter View, rebuilt only when the document instance
 * changes (inline edits through [saveSpeakerNote] update it immediately).
 */
class DocumentSpeakerNotesMemo {
    private var lastDoc: DeckDocument? = null
    private var lastNotes: DeckSpeakerNotes = DeckSpeakerNotes.Empty

    fun notesFor(doc: DeckDocument): DeckSpeakerNotes {
        if (doc !== lastDoc) {
            lastNotes = buildDocumentSpeakerNotes(doc)
            lastDoc = doc
        }
        return lastNotes
    }
}

/**
 * Persists [note] into `beats[beatIndex].notes` of slide [slideId] as one undoable edit (blank
 * notes clear the field). Returns `false` when read-only or the slide/beat does not exist.
 * Undo and Redo show the note's own slide and Build Step. Studio's place can be another one: it stays
 * where the show began while presenting, and it can move before a typed note is saved.
 */
fun saveSpeakerNote(store: DeckDocumentStore, slideId: String, beatIndex: Int, note: String?): Boolean {
    val doc = store.document
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return false
    if (beatIndex !in slide.beats.indices) return false
    val normalized = note?.trimEnd()?.takeIf { it.isNotBlank() }
    if (slide.beats[beatIndex].notes == normalized) return true
    val stage = store.historyTargetProvider?.invoke()
    val target = HistoryTarget(slideId, beatIndex, stage?.takeIf { it.slideId == slideId }?.nodeIds.orEmpty())
    return store.edit(label = "Edit speaker notes", mergeKey = null, target = target) { current ->
        current.copy(
            slides = current.slides.map { s ->
                if (s.id != slideId) {
                    s
                } else {
                    s.copy(
                        beats = s.beats.mapIndexed { i, beat ->
                            if (i == beatIndex) beat.copy(notes = normalized) else beat
                        },
                    )
                }
            },
        )
    }
}

/** The folder the fonts of [source] load from, the same one as its images, or `null` for bundled resources. */
internal fun resolveDeckFontsDir(source: DeckSource): String? = resolveDeckAssetsRootDir(source, fallbackResourceDir = null)

/**
 * Returns the asset root directory for [source]: for file-backed decks, uses the sibling
 * `<stem>.assets` directory when present and falls back to the deck file's parent directory so
 * images stored beside an external `.deck.json` render identically to the headless CLI.
 */
internal fun resolveDeckAssetsRootDir(source: DeckSource, fallbackResourceDir: String?): String? =
    when (source) {
        is DeckSource.File -> (source.assetsDir ?: source.file.toAbsolutePath().normalize().parent)?.toString()
        is DeckSource.Resource -> fallbackResourceDir
    }

internal fun pickDeckFileForCopyThemes(): Path? = pickDeckJsonFile("Copy Themes from Another Deck")

internal fun pickCodeSchemeFile(): Path? {
    val dialog = FileDialog(null as Frame?, "Import IntelliJ or VS Code color scheme", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name ->
        val lower = name.lowercase()
        lower.endsWith(".icls") || lower.endsWith(".xml") || lower.endsWith(".json") || lower.endsWith(".jsonc")
    }
    dialog.isVisible = true
    val dir = dialog.directory
    val file = dialog.file
    return if (dir != null && file != null) Path.of(dir, file) else null
}

/**
 * Runs before the outgoing deck is flushed for a deck switch, opening a deck, closing the window or
 * quitting. Typed text lands in the outgoing store, so the flush that follows persists it and nothing
 * can land in the incoming deck:
 * 1. every open live text edit is saved (the stage session and the inspector Text field, see
 *    [DocumentElementInspectorController.saveOpenTextEdits]). Saving comes first: cancelling
 *    gestures must never be what ends a text edit. The colours picked in an open theme colour popover are
 *    saved for the same reason;
 * 2. uncommitted drags are cancelled;
 * 3. every field registered in [StudioWorkspaceController.pendingTextEdits] saves its typed text
 *    (the Studio speaker notes draft, the inspector's element and theme fields);
 * 4. an open Presenter notes draft is committed.
 */
internal fun prepareToLeaveDeck(
    workspace: StudioWorkspaceController,
    elementController: DocumentElementInspectorController,
    presenterController: PresenterController?,
) {
    elementController.saveOpenTextEdits()
    workspace.pendingTextEdits.flushOpenGestures()
    workspace.cancelAnyActiveGesture()
    workspace.pendingTextEdits.flushAll()
    presenterController?.commitEditingNotesIfDirty()
}

/**
 * Repeats the guarded close flush right before swapping sessions if the outgoing deck received new
 * edits while the incoming deck was pre-opening asynchronously. Returns `true` when it is safe to
 * dispose the outgoing session and swap, or `false` when the sync close guard is holding the swap.
 *
 * With [documentLeftBehind], the user already chose to leave a document that Studio could not write, for example
 * with a recovery copy. Then only a new edit asks again.
 */
internal suspend fun flushOutgoingBeforeSwap(
    syncController: DocumentSyncController?,
    revisionAtSwitchStart: Long,
    dirtyAtSwitchStart: Boolean,
    documentLeftBehind: Boolean = false,
): Boolean {
    val sync = syncController ?: return true
    var baselineRevision = revisionAtSwitchStart
    var baselineDirty = dirtyAtSwitchStart
    repeat(3) {
        val store = sync.store
        if (store.sync is SyncState.ReadOnly && !store.isDirty) return true
        // This waits for the disk, so it comes first: the check after it also sees an edit made in that time.
        val documentLacksEdits = !documentLeftBehind && sync.documentSync?.hasLocalEdits() == true
        val needsFlush = documentLacksEdits || store.revision != baselineRevision || (!baselineDirty && store.isDirty)
        if (!needsFlush) return true
        val revBeforeFlush = store.revision
        val result = sync.requestClose(onAllowClose = {})
        if (result !is CloseFlushResult.Clean) return false
        baselineRevision = revBeforeFlush
        baselineDirty = false
    }
    return !sync.store.isDirty
}

/** Wires stage hit-testing fallbacks and keyboard comment pinning between Review and Studio. */
internal fun wireReviewAndWorkspaceCallbacks(
    reviewStageCoordinator: ReviewStageCoordinator,
    stageInspectionRegistry: StageInspectionRegistry,
    studioWorkspace: StudioWorkspaceController,
    reviewWindowHolderProvider: () -> SlideReviewWindow?,
    appScope: CoroutineScope,
    isAnyTextInputActive: () -> Boolean,
    documentRevision: () -> Long,
    closeAuthoringChrome: () -> Unit,
    restoreStageFocus: () -> Unit,
) {
    reviewStageCoordinator.isExternalTextInputActiveProvider = isAnyTextInputActive
    reviewStageCoordinator.documentRevisionProvider = documentRevision
    reviewStageCoordinator.claimFocusOnPressProvider = { stagePressTakesKeyboard(studioWorkspace, reviewStageCoordinator) }
    // Only a stage in front of an audience hides agent feedback. An open Presenter View alone does
    // not: the author keeps it open while editing or reviewing, and still needs Ask Agent, the
    // review composer and pin popups, and the agent's replies read from disk.
    reviewStageCoordinator.isAudiencePresentingProvider = studioWorkspace.stageShownToAudienceProvider
    // In Edit, Ctrl (or ⌘) click adds to the selection, so holding Ctrl must not arm the comment pin.
    reviewStageCoordinator.holdToInspectAllowedProvider = {
        !(studioWorkspace.isStudioOpen && studioWorkspace.mode == StudioMode.Edit)
    }
    // Nodes off stage at the playhead (not entered yet, or exited) take no review hover, click or pin.
    reviewStageCoordinator.offStageNodeIdsProvider = { stageInspectionRegistry.offStageIds }
    // Both fallbacks use where each node draws (its own `scale` about `origin` included), not its layout frame.
    reviewStageCoordinator.fallbackNodeIdResolver = { stagePoint, dragRect ->
        val offStage = stageInspectionRegistry.offStageIds
        stageInspectionRegistry.nodes.values
            .filter { snap ->
                val drawn = snap.drawnStageBounds
                snap.elementId !in offStage &&
                    snap.effectiveAlpha > 0.01f &&
                    drawn.width > 0f &&
                    drawn.height > 0f &&
                    if (dragRect != null) drawn.overlaps(dragRect) else drawn.contains(stagePoint)
            }
            .minByOrNull { it.drawnStageBounds.width * it.drawnStageBounds.height }
            ?.elementId
    }
    reviewStageCoordinator.fallbackNodeBoundsResolver = { nodeId ->
        stageInspectionRegistry.nodes[nodeId]?.takeIf {
            nodeId !in stageInspectionRegistry.offStageIds &&
                it.effectiveAlpha > 0.01f && it.drawnStageBounds.width > 0f && it.drawnStageBounds.height > 0f
        }?.drawnStageBounds
    }
    studioWorkspace.onCaptureReviewTargetNodeId = { nodeId -> reviewStageCoordinator.preferredTargetNodeId = nodeId }
    studioWorkspace.onActiveSlideChanged = { reviewStageCoordinator.preferredTargetNodeId = null }
    studioWorkspace.onPinReviewComment = { reviewStageCoordinator.pinCommentAtCurrentTarget(appScope) }
    wireAskAgent(studioWorkspace, reviewStageCoordinator, appScope) { reviewWindowHolderProvider()?.animatic }
    studioWorkspace.setReviewInspectMode = { enabled ->
        reviewStageCoordinator.inspectModeEnabled = enabled
        if (enabled) reviewStageCoordinator.showStageBadges = true else reviewStageCoordinator.dismissActivePopups()
    }
    // F3 switches to and from Review mode, from Studio and from the review window alike (#197).
    studioWorkspace.onToggleReviewInspect = studioWorkspace::toggleReviewMode
    reviewStageCoordinator.keyboardToggleOverride = studioWorkspace::toggleReviewMode
    studioWorkspace.onOpenReviewPanel = { reviewWindowHolderProvider()?.visible = true }
    studioWorkspace.onToggleReviewPanel = { reviewWindowHolderProvider()?.let { it.visible = !it.visible } }
    studioWorkspace.isReviewPanelOpenProvider = { reviewWindowHolderProvider()?.visible == true }
    reviewStageCoordinator.commandGate = studioWorkspace.commandGate
    studioWorkspace.onEnterCleanShowMode = closeAuthoringChrome
    studioWorkspace.onRestoreStageFocus = restoreStageFocus
}

/**
 * Wires every "Ask Agent…" to the review composer: about the stage selection (all selected
 * elements, primary first) and about one timeline animation ([wireAskAgentAboutAnimation]).
 */
internal fun wireAskAgent(
    studioWorkspace: StudioWorkspaceController,
    reviewStageCoordinator: ReviewStageCoordinator,
    appScope: CoroutineScope,
    animaticProvider: () -> Animatic?,
) {
    studioWorkspace.onAskAgentAbout = { nodeIds -> reviewStageCoordinator.openComposerForElements(appScope, nodeIds) }
    wireAskAgentAboutAnimation(studioWorkspace, reviewStageCoordinator, appScope, animaticProvider)
}

/**
 * Wires "Ask Agent…" on timeline bars and beat ticks to the review composer. The composer takes a
 * stage screenshot only of the moment asked about: the stage must rest on the animation's slide and
 * Build Step.
 */
internal fun wireAskAgentAboutAnimation(
    studioWorkspace: StudioWorkspaceController,
    reviewStageCoordinator: ReviewStageCoordinator,
    appScope: CoroutineScope,
    animaticProvider: () -> Animatic?,
) {
    studioWorkspace.onAskAgentAboutAnimation = { request ->
        val animatic = animaticProvider()
        val atRest = animatic != null && (animatic.activeFraction <= 0f || animatic.activeFraction >= 1f)
        val stageShowsStart = atRest && animatic.presentedLocation() == (request.sceneIndex to request.frameIndex)
        reviewStageCoordinator.openComposerForAnimation(appScope, request, stageShowsStart)
    }
}

/**
 * Whether a press on the stage takes the keyboard (in Studio): from the timeline, the Layers tree
 * or an inspector field, which commits its value as it loses focus. So the arrows nudge, and Delete
 * deletes, the element the press selects. Only what the stage itself shows keeps the keyboard: the
 * inline text editor, the review composer or an open review pin, and an entered keyboard specimen.
 */
internal fun stagePressTakesKeyboard(workspace: StudioWorkspaceController, review: ReviewStageCoordinator): Boolean =
    workspace.isStudioOpen &&
        workspace.elementController.inlineEditingNodeId == null &&
        review.pendingSelection == null &&
        review.selectedPinCommentId == null &&
        workspace.keyboardController?.isCaptured != true
