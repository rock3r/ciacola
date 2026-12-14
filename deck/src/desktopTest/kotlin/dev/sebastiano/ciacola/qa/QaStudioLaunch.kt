package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.resolveInitialDeckId
import dev.sebastiano.ciacola.studio.warmup.PresentationWarmUpController
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.spectre.core.ComposeAutomator
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope

/**
 * Launches a real-window document-backed Ciacola Studio session configured not to request OS focus.
 */
fun launchStudio(
    automator: ComposeAutomator,
    preset: DeckThemePreset = DeckThemePreset.StageDark,
    windowSize: DpSize = DpSize(1360.dp, 900.dp),
    windowPosition: WindowPosition = WindowPosition(80.dp, 60.dp),
    timelineDocked: Boolean = true,
    timelineDetached: Boolean = false,
    timelineExpanded: Boolean = false,
    initialMode: StudioMode? = null,
    detachedWindowSize: DpSize = DpSize(1180.dp, 460.dp),
    detachedWindowPosition: WindowPosition = WindowPosition(120.dp, 520.dp),
    presenterWindowSize: DpSize = DpSize(1120.dp, 680.dp),
    presenterWindowPosition: WindowPosition = WindowPosition(140.dp, 90.dp),
    includeOverlayNavigation: Boolean = false,
    deckId: String? = null,
    documentFactory: QaDocumentFactory? = null,
    decksDir: Path? = null,
    useDeckDefaultTheme: Boolean = false,
    storyWindowOverlay: (@Composable (ComposeWindow) -> Unit)? = null,
    presenterWindowOverlay: (@Composable (ComposeWindow) -> Unit)? = null,
    worker: String? = null,
    qaRoot: File = QaPaths.qaRoot(),
    evidenceDir: File? = null,
    findingsFile: File? = null,
    captureDir: File? = defaultSpectreCaptureDir(),
    presentationWarmUp: Boolean = false,
    /** Mounts the app's sync gate (banners and the reload border sweep) for a file-backed deck. */
    mountSyncGate: Boolean = false,
    /** Opens the Story window as the app does, so Jewel popups get their own native windows. */
    nativePopups: Boolean = false,
    /** Runs Studio as if Reduce Motion were on, without touching the system setting. */
    reducedMotion: Boolean = false,
    /** The Insights settings sheet, as the app mounts it; QA hosts none unless a test passes one. */
    insightsSheet: (@Composable (StudioWorkspaceController) -> Unit)? = null,
): QaStudio {
    val resolvedWorker = QaPaths.resolveWorker(worker)
    val resolvedEvidenceDir = evidenceDir ?: QaPaths.evidenceDir(worker = resolvedWorker, qaRoot = qaRoot)
    val resolvedFindingsFile = findingsFile ?: QaPaths.findingsFile(worker = resolvedWorker, qaRoot = qaRoot)

    val tempRoot = Files.createTempDirectory("ciacola-qa-studio-")
    val storyboardDir = tempRoot.resolve(".storyboard").also { Files.createDirectories(it) }

    val initialDeckId = resolveInitialDeckId(
        rootStoryboardDir = storyboardDir,
        systemPropertyOverride = deckId ?: System.getProperty("ciacola.deck"),
    )
    val refs = QaStudioHostRefs(
        preset = preset,
        initialDeck = DeckCatalog.byId(initialDeckId),
        timelineDetached = timelineDetached,
    )
    val options = QaStudioLaunchOptions(
        preset = preset,
        windowSize = windowSize,
        windowPosition = windowPosition,
        timelineDocked = timelineDocked,
        timelineDetached = timelineDetached,
        timelineExpanded = timelineExpanded,
        initialMode = initialMode,
        detachedWindowSize = detachedWindowSize,
        detachedWindowPosition = detachedWindowPosition,
        presenterWindowSize = presenterWindowSize,
        presenterWindowPosition = presenterWindowPosition,
        includeOverlayNavigation = includeOverlayNavigation,
        documentFactory = documentFactory,
        decksDir = decksDir,
        useDeckDefaultTheme = useDeckDefaultTheme,
        storyWindowOverlay = storyWindowOverlay,
        presenterWindowOverlay = presenterWindowOverlay,
        presentationWarmUp = presentationWarmUp,
        mountSyncGate = mountSyncGate,
        nativePopups = nativePopups,
        reducedMotion = reducedMotion,
        insightsSheet = insightsSheet,
        tempRoot = tempRoot,
        storyboardDir = storyboardDir,
        initialDeckId = initialDeckId,
    )

    val hostThread = thread(name = "ciacola-qa-studio-host", isDaemon = true) {
        application(exitProcessOnExit = false) {
            QaStudioApplication(options = options, refs = refs)
        }
    }

    try {
        awaitStartup(refs.readyLatch, hostThread, what = "the Ciacola Story window")
        if (timelineDetached) {
            awaitStartup(refs.detachedReadyLatch, hostThread, what = "the detached Timeline window")
        }
    } catch (failure: Throwable) {
        // Close what did start, so a slow start does not leave windows for the next test.
        val started = listOfNotNull(refs.detachedTimelineWindowRef.get(), refs.storyWindowRef.get())
        runCatching { closeQaWindowsSafely(started, refs.exitAppRef.getAndSet(null), hostThread) }
            .exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
    }

    return QaStudio(
        automator = automator,
        window = checkNotNull(refs.storyWindowRef.get()),
        storeRef = refs.storeRef,
        controllerRef = refs.controllerRef,
        stageInspectionRegistryRef = refs.inspectionRegistryRef,
        elementControllerRef = refs.elementControllerRef,
        themeControllerRef = refs.themeControllerRef,
        lintControllerRef = refs.lintControllerRef,
        studioWorkspace = checkNotNull(refs.workspaceRef.get()),
        presenterWindow = checkNotNull(refs.presenterWindowRef.get()),
        presenter = checkNotNull(refs.presenterWindowRef.get()).controller,
        review = checkNotNull(refs.reviewRef.get()),
        reviewStoreRef = refs.reviewStoreRef,
        timelineWindow = checkNotNull(refs.timelineWindowRef.get()),
        reviewWindowRef = refs.reviewWindowRef,
        animaticRef = refs.animaticRef,
        textInputTracker = checkNotNull(refs.textInputTrackerRef.get()),
        workspaceRoot = tempRoot,
        storyboardDir = storyboardDir,
        worker = resolvedWorker,
        qaRoot = qaRoot,
        evidenceDir = resolvedEvidenceDir,
        findingsFile = resolvedFindingsFile,
        captureDir = captureDir,
        uiScopeRef = refs.uiScopeRef,
        storyWindowRef = refs.storyWindowRef,
        detachedTimelineWindowRef = refs.detachedTimelineWindowRef,
        reviewPanelWindowRef = refs.reviewPanelWindowRef,
        presenterComposeWindowRef = refs.presenterComposeWindowRef,
        presetReader = refs.presetHolder::get,
        presetUpdater = { next -> refs.presetSetterRef.get()?.invoke(next) },
        activeDeckReader = refs.activeDeckHolder::get,
        deckSwitcher = { entry -> refs.deckSwitcherRef.get()?.invoke(entry) },
        exitAppRef = refs.exitAppRef,
        appThread = hostThread,
        deckId = deckId,
        warmUpControllerRef = refs.warmUpControllerRef,
    )
}

/** The [launchStudio] options that the QA Studio application reads while it composes. */
internal class QaStudioLaunchOptions(
    val preset: DeckThemePreset,
    val windowSize: DpSize,
    val windowPosition: WindowPosition,
    val timelineDocked: Boolean,
    val timelineDetached: Boolean,
    val timelineExpanded: Boolean,
    val initialMode: StudioMode?,
    val detachedWindowSize: DpSize,
    val detachedWindowPosition: WindowPosition,
    val presenterWindowSize: DpSize,
    val presenterWindowPosition: WindowPosition,
    val includeOverlayNavigation: Boolean,
    val documentFactory: QaDocumentFactory?,
    val decksDir: Path?,
    val useDeckDefaultTheme: Boolean,
    val storyWindowOverlay: (@Composable (ComposeWindow) -> Unit)?,
    val presenterWindowOverlay: (@Composable (ComposeWindow) -> Unit)?,
    val presentationWarmUp: Boolean,
    val mountSyncGate: Boolean,
    val nativePopups: Boolean,
    val reducedMotion: Boolean,
    val insightsSheet: (@Composable (StudioWorkspaceController) -> Unit)?,
    val tempRoot: Path,
    val storyboardDir: Path,
    val initialDeckId: String,
)

/**
 * The references that the QA Studio application fills in while it composes, and the latches that
 * [launchStudio] waits on. [QaStudio] reads its controllers and windows through them.
 */
internal class QaStudioHostRefs(preset: DeckThemePreset, initialDeck: DeckEntry, timelineDetached: Boolean) {
    val readyLatch = CountDownLatch(1)
    val detachedReadyLatch = CountDownLatch(if (timelineDetached) 1 else 0)

    val uiScopeRef = AtomicReference<CoroutineScope?>(null)
    val storyWindowRef = AtomicReference<ComposeWindow?>(null)
    val detachedTimelineWindowRef = AtomicReference<ComposeWindow?>(null)
    val reviewPanelWindowRef = AtomicReference<ComposeWindow?>(null)
    val presenterComposeWindowRef = AtomicReference<ComposeWindow?>(null)
    val exitAppRef = AtomicReference<(() -> Unit)?>(null)

    val storeRef = AtomicReference<DeckDocumentStore?>(null)
    val controllerRef = AtomicReference<DocumentTimelineController?>(null)
    val reviewRef = AtomicReference<ReviewStageCoordinator?>(null)
    val timelineWindowRef = AtomicReference<DocumentTimelineWindow?>(null)
    val reviewWindowRef = AtomicReference<SlideReviewWindow?>(null)
    val animaticRef = AtomicReference<Animatic?>(null)
    val warmUpControllerRef = AtomicReference<PresentationWarmUpController?>(null)
    val inspectionRegistryRef = AtomicReference<StageInspectionRegistry?>(null)
    val elementControllerRef = AtomicReference<DocumentElementInspectorController?>(null)
    val themeControllerRef = AtomicReference<DocumentThemeInspectorController?>(null)
    val lintControllerRef = AtomicReference<DocumentDeckLintController?>(null)
    val workspaceRef = AtomicReference<StudioWorkspaceController?>(null)
    val presenterWindowRef = AtomicReference<PresenterWindow?>(null)
    val textInputTrackerRef = AtomicReference<AuthoringTextInputFocusTracker?>(null)
    val reviewStoreRef = AtomicReference<ReviewCommentStore?>(null)
    val presetHolder = AtomicReference(preset)
    val presetSetterRef = AtomicReference<((DeckThemePreset) -> Unit)?>(null)
    val activeDeckHolder = AtomicReference(initialDeck)
    val deckSwitcherRef = AtomicReference<((DeckEntry) -> Unit)?>(null)
}

/**
 * Polls [latch] until the QA application opens [what]. It fails early when the host thread ends,
 * and fails with a clear message after [STARTUP_TIMEOUT_SECONDS] seconds. A loaded Mac can take
 * much longer than usual to open the first window, so the limit is generous.
 */
private fun awaitStartup(latch: CountDownLatch, hostThread: Thread, what: String) {
    val startedAt = System.nanoTime()
    val deadline = startedAt + TimeUnit.SECONDS.toNanos(STARTUP_TIMEOUT_SECONDS)
    while (!latch.await(STARTUP_POLL_MS, TimeUnit.MILLISECONDS)) {
        val waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
        check(hostThread.isAlive) { "The QA Studio host thread ended after $waitedMs ms, before $what opened" }
        check(System.nanoTime() < deadline) {
            "Startup timeout: $what did not open within $STARTUP_TIMEOUT_SECONDS s " +
                "(host thread state ${hostThread.state}). The machine may be under heavy load."
        }
    }
}

private const val STARTUP_TIMEOUT_SECONDS = 45L
private const val STARTUP_POLL_MS = 100L
