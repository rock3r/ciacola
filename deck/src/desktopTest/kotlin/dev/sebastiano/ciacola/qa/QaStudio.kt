package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.storyboardDirForDeck
import dev.sebastiano.ciacola.studio.warmup.PresentationWarmUpController
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.TimelineSurface
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import java.awt.Point
import java.awt.Window as AwtWindow
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Live handle to an isolated document-backed Ciacola Studio session running inside a real
 * [ComposeWindow] without stealing OS focus.
 */
class QaStudio internal constructor(
    val automator: ComposeAutomator,
    val window: ComposeWindow,
    private val storeRef: AtomicReference<DeckDocumentStore?>,
    private val controllerRef: AtomicReference<DocumentTimelineController?>,
    private val stageInspectionRegistryRef: AtomicReference<StageInspectionRegistry?>,
    private val elementControllerRef: AtomicReference<DocumentElementInspectorController?>,
    private val themeControllerRef: AtomicReference<DocumentThemeInspectorController?>,
    private val lintControllerRef: AtomicReference<DocumentDeckLintController?>,
    val studioWorkspace: StudioWorkspaceController,
    val presenterWindow: PresenterWindow,
    val presenter: PresenterController,
    val review: ReviewStageCoordinator,
    private val reviewStoreRef: AtomicReference<ReviewCommentStore?>,
    val timelineWindow: DocumentTimelineWindow,
    private val reviewWindowRef: AtomicReference<SlideReviewWindow?>,
    private val animaticRef: AtomicReference<Animatic?>,
    val textInputTracker: AuthoringTextInputFocusTracker,
    val workspaceRoot: Path,
    val storyboardDir: Path,
    val worker: String,
    val qaRoot: File,
    val evidenceDir: File,
    val findingsFile: File,
    val captureDir: File?,
    private val uiScopeRef: AtomicReference<CoroutineScope?>,
    private val storyWindowRef: AtomicReference<ComposeWindow?>,
    private val detachedTimelineWindowRef: AtomicReference<ComposeWindow?>,
    private val reviewPanelWindowRef: AtomicReference<ComposeWindow?>,
    private val presenterComposeWindowRef: AtomicReference<ComposeWindow?>,
    private val presetReader: () -> DeckThemePreset,
    private val presetUpdater: (DeckThemePreset) -> Unit,
    private val activeDeckReader: () -> DeckEntry,
    private val deckSwitcher: (DeckEntry) -> Unit,
    private val exitAppRef: AtomicReference<(() -> Unit)?>,
    private val appThread: Thread,
    val deckId: String? = null,
    private val warmUpControllerRef: AtomicReference<PresentationWarmUpController?> = AtomicReference(null),
) : AutoCloseable {

    private val closed = AtomicBoolean(false)

    val store: DeckDocumentStore
        get() = checkNotNull(storeRef.get()) { "DeckDocumentStore is not active" }

    val controller: DocumentTimelineController
        get() = checkNotNull(controllerRef.get()) { "DocumentTimelineController is not active" }

    val stageInspectionRegistry: StageInspectionRegistry
        get() = checkNotNull(stageInspectionRegistryRef.get()) { "StageInspectionRegistry is not active" }

    val elementController: DocumentElementInspectorController
        get() = checkNotNull(elementControllerRef.get()) { "DocumentElementInspectorController is not active" }

    val themeController: DocumentThemeInspectorController
        get() = checkNotNull(themeControllerRef.get()) { "DocumentThemeInspectorController is not active" }

    val lintController: DocumentDeckLintController
        get() = checkNotNull(lintControllerRef.get()) { "DocumentDeckLintController is not active" }

    val reviewStore: ReviewCommentStore
        get() = checkNotNull(reviewStoreRef.get()) { "ReviewCommentStore is not active" }

    val reviewWindow: SlideReviewWindow
        get() = checkNotNull(reviewWindowRef.get()) { "SlideReviewWindow is not active" }

    val activeDeck: DeckEntry
        get() = activeDeckReader()

    val activeDeckStoryboardDir: Path
        get() = storyboardDirForDeck(storyboardDir, activeDeck.id)

    val animatic: Animatic
        get() = checkNotNull(animaticRef.get()) { "Animatic is not active" }

    /** The presentation warm-up, when the studio was launched with `presentationWarmUp = true`. */
    val warmUpController: PresentationWarmUpController
        get() = checkNotNull(warmUpControllerRef.get()) { "Presentation warm-up is not wired" }

    /** Input for the Story window: keys that no focused element takes go to it, as to the key window. */
    val input: SyntheticInput by lazy { SyntheticInput(window) }

    val detachedTimelineWindow: ComposeWindow?
        get() = detachedTimelineWindowRef.get()

    val reviewPanelWindow: ComposeWindow?
        get() = reviewPanelWindowRef.get()

    val presenterComposeWindow: ComposeWindow?
        get() = presenterComposeWindowRef.get()

    val presenterPanelWindow: ComposeWindow?
        get() = presenterComposeWindowRef.get()

    val preset: DeckThemePreset
        get() = presetReader()

    fun inputFor(targetWindow: AwtWindow): SyntheticInput = SyntheticInput(targetWindow)

    suspend fun <T> onUi(block: suspend () -> T): T {
        val scope = checkNotNull(uiScopeRef.get()) { "Compose UI scope is not active" }
        val deferred = CompletableDeferred<T>()
        scope.launch {
            runCatching { block() }.fold(deferred::complete, deferred::completeExceptionally)
        }
        return deferred.await()
    }

    suspend fun setThemePreset(newPreset: DeckThemePreset) {
        onUi { presetUpdater(newPreset) }
        settle()
    }

    suspend fun selectDeck(targetDeckId: String) {
        val entry = DeckCatalog.byId(targetDeckId)
        onUi { deckSwitcher(entry) }
        settle()
    }

    suspend fun settle() {
        automator.waitForIdle()
        delay(120)
        automator.waitForIdle()
        waitForTimelineMotion()
    }

    /**
     * Waits for a timeline zoom or scroll that Studio started to finish its Layout animation (#506),
     * so a test reads the zoom the user sees at rest. It does not shorten or skip the animation.
     */
    suspend fun waitForTimelineMotion(timeout: Duration = 2.seconds) {
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (onUi { controllerRef.get()?.viewport?.isMovingAnywhere == true }) {
            check(System.nanoTime() < deadline) { "The timeline was still moving after $timeout" }
            delay(16)
        }
        automator.waitForIdle()
    }

    suspend fun waitForWindowVisualIdle(
        targetWindow: ComposeWindow = window,
        stableFrames: Int = 3,
        sampleIntervalMs: Long = 40L,
        timeout: Duration = 5.seconds,
    ) {
        automator.waitForIdle()
        var previous: BufferedImage? = null
        var streak = 0
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        while (System.nanoTime() < deadline) {
            val current = runCatching { runOnEdt { captureSkiaWindowFrameOnEdt(targetWindow) } }.getOrNull()
            if (current != null) {
                val prev = previous
                if (
                    prev != null &&
                    prev.width == current.width &&
                    prev.height == current.height &&
                    differingFraction(prev, current, channelTolerance = 2) == 0.0
                ) {
                    streak++
                    if (streak >= stableFrames - 1) return
                } else {
                    streak = 0
                }
                previous = current
            }
            delay(sampleIntervalMs)
        }
    }

    fun pixelScale(targetWindow: AwtWindow = window): Double =
        targetWindow.graphicsConfiguration?.defaultTransform?.scaleX ?: 1.0

    /** Screen point on the timeline ruler (`ciacola-doc-timeline-ruler`) at [timeMs]. */
    fun rulerPoint(
        rulerNode: AutomatorNode,
        timeMs: Int,
        targetWindow: AwtWindow = detachedTimelineWindow ?: window,
        surface: TimelineSurface = if (detachedTimelineWindow != null) TimelineSurface.Detached else TimelineSurface.Docked,
    ): Point {
        val bounds = checkNotNull(rulerNode.boundsOnScreen) { "Timeline ruler has no screen bounds" }
        val px = controller.viewport.xForTime(timeMs.toFloat(), surface)
        val x = (bounds.x + (px / pixelScale(targetWindow)).roundToInt())
            .coerceIn(bounds.x + 4, bounds.x + (bounds.width - 4).coerceAtLeast(4))
        return Point(x, bounds.y + bounds.height / 2)
    }

    fun AutomatorNode.center(): Point = centerOnScreen

    /** Opens the docked & expanded Timeline Studio inside the Story window and returns its ruler node. */
    suspend fun openTimeline(): AutomatorNode {
        if (!timelineWindow.dockedInStoryWindow || !timelineWindow.timelineExpanded || studioWorkspace.issuesDockOpen) {
            onUi {
                if (studioWorkspace.mode != StudioMode.Edit) {
                    studioWorkspace.switchMode(StudioMode.Edit)
                }
                studioWorkspace.issuesDockOpen = false
                timelineWindow.detachedWindowVisible = false
                timelineWindow.dockedInStoryWindow = true
                timelineWindow.timelineExpanded = true
            }
            settle()
        }
        val ruler = automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        settle()
        return ruler
    }

    /** Opens the standalone detached Timeline Studio window (`F6` mode) and returns its [ComposeWindow]. */
    suspend fun openDetachedTimeline(): ComposeWindow {
        onUi {
            timelineWindow.dockedInStoryWindow = false
            timelineWindow.detachedWindowVisible = true
        }
        automator.waitUntil(description = "detached timeline window showing", timeout = 10.seconds) {
            val w = detachedTimelineWindowRef.get()
            w != null && w.isShowing && findSkiaLayer(w) != null
        }
        automator.waitForNode(tag = "ciacola-doc-timeline-ruler", timeout = 5.seconds)
        settle()
        return checkNotNull(detachedTimelineWindowRef.get())
    }

    suspend fun closeDetachedTimeline() {
        onUi { timelineWindow.detachedWindowVisible = false }
        automator.waitUntil(description = "detached timeline window closed", timeout = 5.seconds) {
            detachedTimelineWindowRef.get() == null
        }
        settle()
    }

    suspend fun openReviewPanel(): ComposeWindow {
        onUi { reviewWindow.visible = true }
        automator.waitUntil(description = "review panel window showing", timeout = 10.seconds) {
            val w = reviewPanelWindowRef.get()
            w != null && w.isShowing && findSkiaLayer(w) != null
        }
        settle()
        return checkNotNull(reviewPanelWindowRef.get())
    }

    suspend fun openPresenterWindow(): ComposeWindow {
        onUi { presenterWindow.visible = true }
        automator.waitUntil(description = "presenter window showing", timeout = 10.seconds) {
            val w = presenterComposeWindowRef.get()
            w != null && w.isShowing && findSkiaLayer(w) != null
        }
        settle()
        return checkNotNull(presenterComposeWindowRef.get())
    }

    suspend fun closePresenterWindow() {
        detachWindowSwingListenersOnEdt(presenterComposeWindowRef.get())
        onUi { presenterWindow.visible = false }
        automator.waitUntil(description = "presenter window closed", timeout = 5.seconds) {
            presenterComposeWindowRef.get() == null
        }
        settle()
    }

    /** Scrubs to the settled rest beat `(sceneIndex, frameIndex)` and waits for the stage to match. */
    suspend fun restOnBeat(sceneIndex: Int, frameIndex: Int) {
        val beat = controller.snapshot.snapshot.eventBeats.first {
            it.sceneIndex == sceneIndex && it.frameIndex == frameIndex
        }
        onUi {
            controller.seekToMs(beat.timeMs)
            animatic.jumpTo(Storyboard.Index(sceneIndex, frameIndex))
        }
        automator.waitUntil(
            description = "rest on S${sceneIndex + 1}:B${frameIndex + 1}",
            timeout = 5.seconds,
        ) {
            animatic.currentIndex == Storyboard.Index(sceneIndex, frameIndex)
        }
        settle()
    }

    suspend fun awaitComposerFocus() {
        automator.waitForNode(tag = "ciacola-review-note-input", timeout = 5.seconds)
        automator.waitUntil(description = "composer focused", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-review-note-input")?.isFocused == true
        }
    }

    /** Finds a text node rendered inside the slide stage viewport (never a timeline/inspector label). */
    suspend fun stageText(
        text: String,
        exact: Boolean = true,
        timeout: Duration = 5.seconds,
    ): AutomatorNode {
        var found: AutomatorNode? = null
        automator.waitUntil(description = "stage text '$text'", timeout = timeout) {
            val stage = automator.findOneByTestTag("ciacola-preview-viewport")?.boundsOnScreen
            found = automator.findByText(text, exact).firstOrNull { node ->
                stage != null && stage.contains(node.centerOnScreen)
            }
            found != null
        }
        return checkNotNull(found)
    }

    fun awtWheel(screen: Point, modifierKey: Int, rotation: Int) {
        input.mouseMove(screen.x, screen.y)
        input.keyPress(modifierKey)
        try {
            input.mouseWheel(rotation)
        } finally {
            input.keyRelease(modifierKey)
        }
    }

    fun awtKey(pressed: Boolean, keyCode: Int) {
        if (pressed) input.keyPress(keyCode) else input.keyRelease(keyCode)
    }

    suspend fun <T> withHeldKey(keyCode: Int, block: suspend () -> T): T {
        input.keyPress(keyCode)
        return try {
            delay(30)
            block()
        } finally {
            input.keyRelease(keyCode)
        }
    }

    suspend fun awtClick(
        at: Point,
        buttonMask: Int = InputEvent.BUTTON1_DOWN_MASK,
        modifierKeys: List<Int> = emptyList(),
    ) {
        input.mouseMove(at.x, at.y)
        delay(16)
        modifierKeys.forEach(input::keyPress)
        try {
            input.mousePress(buttonMask)
            delay(16)
            input.mouseRelease(buttonMask)
        } finally {
            modifierKeys.asReversed().forEach(input::keyRelease)
        }
        delay(24)
    }

    suspend fun awtDrag(
        from: Point,
        to: Point,
        buttonMask: Int = InputEvent.BUTTON1_DOWN_MASK,
        steps: Int = 10,
        stepDelayMs: Long = 16L,
        modifierKeys: List<Int> = emptyList(),
    ) {
        input.mouseMove(from.x, from.y)
        delay(20)
        modifierKeys.forEach(input::keyPress)
        try {
            input.mousePress(buttonMask)
            delay(20)
            for (i in 1..steps) {
                input.mouseMove(
                    from.x + (to.x - from.x) * i / steps,
                    from.y + (to.y - from.y) * i / steps,
                )
                delay(stepDelayMs)
            }
            input.mouseRelease(buttonMask)
        } finally {
            modifierKeys.asReversed().forEach(input::keyRelease)
        }
        delay(30)
    }

    suspend fun screenshot(
        targetWindow: ComposeWindow = window,
        settleDelayMs: Long = 60L,
    ): BufferedImage = dev.sebastiano.ciacola.qa.screenshot(
        window = targetWindow,
        settleDelayMs = settleDelayMs,
    )

    suspend fun saveScreenshot(
        name: String,
        targetWindow: ComposeWindow = window,
        dir: File = evidenceDir,
        settleDelayMs: Long = 60L,
    ): File = dev.sebastiano.ciacola.qa.saveScreenshot(
        window = targetWindow,
        name = name,
        evidenceDir = dir,
        settleDelayMs = settleDelayMs,
    )

    fun evidencePath(file: File): String =
        QaPaths.toEvidenceRelativePath(file = file, worker = worker, qaRoot = qaRoot)

    suspend fun capture(name: String, targetWindow: ComposeWindow = window) {
        val dir = captureDir ?: return
        dir.mkdirs()
        val img = screenshot(targetWindow = targetWindow)
        ImageIO.write(img, "png", File(dir, name))
    }

    suspend fun record(
        name: String,
        fps: Int = 20,
        targetWindow: ComposeWindow = window,
        dir: File = evidenceDir,
        maxGifWidthPx: Int = 960,
        block: suspend () -> Unit,
    ): QaRecording = dev.sebastiano.ciacola.qa.record(
        window = targetWindow,
        name = name,
        fps = fps,
        evidenceDir = dir,
        worker = worker,
        qaRoot = qaRoot,
        maxGifWidthPx = maxGifWidthPx,
        block = block,
    )

    fun finding(
        title: String,
        area: String,
        type: String,
        severity: String,
        steps: List<String>,
        expected: String,
        actual: String,
        evidence: List<String> = emptyList(),
        repro: String = QaRepro.Always.wireName,
        confidence: String = QaConfidence.High.wireName,
        notes: String = "",
        id: String? = null,
        seeAlso: List<String>? = null,
    ): QaFinding = dev.sebastiano.ciacola.qa.finding(
        title = title,
        area = area,
        type = type,
        severity = severity,
        steps = steps,
        expected = expected,
        actual = actual,
        evidence = evidence,
        repro = repro,
        confidence = confidence,
        notes = notes,
        id = id,
        seeAlso = seeAlso,
        worker = worker,
        qaRoot = qaRoot,
        findingsFile = findingsFile,
    )

    fun finding(
        title: String,
        area: QaArea,
        type: QaFindingType,
        severity: QaSeverity,
        steps: List<String>,
        expected: String,
        actual: String,
        evidence: List<String> = emptyList(),
        repro: QaRepro = QaRepro.Always,
        confidence: QaConfidence = QaConfidence.High,
        notes: String = "",
        id: String? = null,
        seeAlso: List<String>? = null,
    ): QaFinding = dev.sebastiano.ciacola.qa.finding(
        title = title,
        area = area,
        type = type,
        severity = severity,
        steps = steps,
        expected = expected,
        actual = actual,
        evidence = evidence,
        repro = repro,
        confidence = confidence,
        notes = notes,
        id = id,
        seeAlso = seeAlso,
        worker = worker,
        qaRoot = qaRoot,
        findingsFile = findingsFile,
    )

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { lintControllerRef.get()?.close() }
        uiScopeRef.set(null)
        val exitApp = exitAppRef.getAndSet(null)
        val detached = detachedTimelineWindowRef.getAndSet(null)
        val reviewWin = reviewPanelWindowRef.getAndSet(null)
        val presenterWin = presenterComposeWindowRef.getAndSet(null)
        val story = storyWindowRef.getAndSet(null)
        val windows = listOfNotNull(detached, reviewWin, presenterWin, story)
        closeQaWindowsSafely(windows = windows, exitApp = exitApp, appThread = appThread)
        // Closing the windows may not dispose the composition, so close the store here too, and
        // let its IO finish before its folder goes (#288). close() runs only once per store.
        runCatching { reviewStoreRef.getAndSet(null)?.let { runBlocking { it.closeAndAwait() } } }
        runCatching { workspaceRoot.toFile().deleteRecursively() }
    }
}
