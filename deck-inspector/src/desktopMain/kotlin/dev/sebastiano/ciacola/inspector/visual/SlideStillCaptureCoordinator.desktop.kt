package dev.sebastiano.ciacola.inspector.visual

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Captures the slide stills a visual critique needs, rendering only slides whose content hash
 * changed since the last persisted capture.
 *
 * Every rendered still is written and recorded in the manifest before the next one starts, so a
 * cancellation (user cancel, Present mode) keeps all completed work and the next run resumes from
 * it. The manifest only ever references fully written PNGs.
 */
class SlideStillCaptureCoordinator(
    private val store: VisualCaptureStore,
    private val rendererFactory: SlideStillRendererFactory,
    private val specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    private val assetFingerprints: (document: DeckDocument, documentSlideIndex: Int) -> Map<String, String> =
        { _, _ -> emptyMap() },
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    /** Plans the capture without rendering anything. */
    fun plan(document: DeckDocument, request: VisualCaptureRequest): VisualCapturePlan {
        val shaped = request.shapedLike(document.stage)
        val targets = VisualCapturePlanner.computeContentHashes(document, shaped, specimens, assetFingerprints)
        return VisualCapturePlanner.plan(document, shaped, targets, store.load(), store::pngExists)
    }

    /**
     * Renders every changed still for [document] and returns the stills a critique pass should
     * read. Cancellable between stills; [onProgress] receives `(done, total)` after each one. A still that
     * cannot be drawn is in [VisualCaptureResult.failed]; when there is no still at all, its error is thrown.
     */
    suspend fun capture(
        document: DeckDocument,
        request: VisualCaptureRequest,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): VisualCaptureResult =
        // A cancelled run can still be finishing its current still; serialize whole runs per deck
        // directory so it can never overwrite the manifest or prune the PNGs of its replacement.
        captureMutexFor(store).withLock { captureLocked(document, request.shapedLike(document.stage), onProgress) }

    private suspend fun captureLocked(
        document: DeckDocument,
        request: VisualCaptureRequest,
        onProgress: (done: Int, total: Int) -> Unit,
    ): VisualCaptureResult {
        // Frozen with the stills, so findings judged on them can be fingerprinted with what was rendered.
        val frozenFingerprints = HashMap<Int, Map<String, String>>()
        val targets = VisualCapturePlanner.computeContentHashes(document, request, specimens) { doc, index ->
            frozenFingerprints.getOrPut(index) { assetFingerprints(doc, index) }
        }
        val previous = store.load()
        val plan = VisualCapturePlanner.plan(document, request, targets, previous, store::pngExists)

        val sameShape = previous != null && previous.deckId == document.id &&
            previous.width == request.width && previous.height == request.height
        // Keep prior entries for stills this request does not cover (e.g. the other theme), so
        // alternating requests do not thrash each other's cache.
        val entries = LinkedHashMap<SlideStillKey, VisualCaptureEntry>()
        if (sameShape) previous?.entries?.forEach { entries[it.key] = it }
        val liveSlideIds = document.slides.filterNot { it.skipped }.mapTo(HashSet()) { it.id }
        entries.keys.retainAll { it.slideId in liveSlideIds }

        fun persist() {
            val manifest = VisualCaptureManifest(
                deckId = document.id,
                width = request.width,
                height = request.height,
                entries = entries.values.toList(),
            )
            store.save(manifest)
        }

        val total = plan.toCapture.size
        onProgress(0, total)
        var done = 0
        val fresh = HashSet<SlideStillKey>()
        val failed = LinkedHashMap<SlideStillKey, Exception>()
        val byTheme = plan.toCapture.groupBy { it.key.themeName }
        for ((theme, themeTargets) in byTheme) {
            var session: SlideStillRenderSession? = null
            try {
                for (target in themeTargets) {
                    currentCoroutineContext().ensureActive()
                    val png = try {
                        val open = session ?: rendererFactory.open(document, theme, request.width, request.height).also { session = it }
                        open.renderPng(target.sceneIndex, target.key.beatIndex)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // A slide that crashed stops its session, so the next slide gets a new one.
                        session?.close()
                        session = null
                        failed[target.key] = e
                        onProgress(done + failed.size, total)
                        continue
                    }
                    // Checked again so a cancel during a slow render never records a new still.
                    currentCoroutineContext().ensureActive()
                    val name = store.writePng(target, png)
                    entries[target.key] = VisualCaptureEntry(
                        key = target.key,
                        contentHash = target.contentHash,
                        png = name,
                        capturedAtEpochMs = clockMillis(),
                    )
                    fresh += target.key
                    // Persist after every still so a later cancel keeps all completed work.
                    persist()
                    done++
                    onProgress(done + failed.size, total)
                }
            } finally {
                session?.close()
            }
        }
        // Also records removed slides and size changes when nothing needed rendering.
        persist()
        store.pruneUnreferenced(
            VisualCaptureManifest(
                deckId = document.id,
                width = request.width,
                height = request.height,
                entries = entries.values.toList(),
            ),
        )

        val critiqueSet = plan.critiqueSlideIds.toHashSet()
        val all = targets.values
            .mapNotNull { target ->
                val entry = entries[target.key] ?: return@mapNotNull null
                if (entry.contentHash != target.contentHash) return@mapNotNull null
                CapturedStill(
                    key = target.key,
                    contentHash = entry.contentHash,
                    pngPath = store.pngPath(entry.png),
                    freshlyCaptured = target.key in fresh,
                )
            }
        // Without any picture there is nothing to look at.
        if (all.isEmpty()) failed.values.firstOrNull()?.let { throw it }
        return VisualCaptureResult(
            plan = plan,
            critiqueStills = all.filter { it.key.slideId in critiqueSet },
            capturedCount = done,
            reusedCount = plan.reused.size,
            allStills = all,
            assetFingerprints = frozenFingerprints,
            failed = failed.mapValues { (_, error) -> error.message ?: error::class.simpleName.orEmpty() },
        )
    }

    private companion object {
        private val captureMutexes = ConcurrentHashMap<java.nio.file.Path, Mutex>()

        fun captureMutexFor(store: VisualCaptureStore): Mutex =
            captureMutexes.computeIfAbsent(store.deckDir.toAbsolutePath().normalize()) { Mutex() }
    }
}

/**
 * Runs [SlideStillCaptureCoordinator] captures from a long-lived scope (Studio's app scope) with
 * observable [state], user cancel, and a silent pause when Present mode starts.
 */
class VisualCaptureJobController(
    private val scope: CoroutineScope,
    private val coordinator: SlideStillCaptureCoordinator,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    var state: VisualCaptureState by mutableStateOf(VisualCaptureState.Idle)
        private set

    private var job: Job? = null
    private var cancelledByPresentMode = false
    private var lastDone = 0

    val isRunning: Boolean
        get() = job?.isActive == true

    /** Starts a capture, replacing any running one. Ignored while [isPresenting] is `true`. */
    fun start(
        document: DeckDocument,
        request: VisualCaptureRequest,
        isPresenting: Boolean = false,
        onCompleted: (VisualCaptureResult) -> Unit = {},
    ) {
        if (isPresenting) return
        job?.cancel()
        cancelledByPresentMode = false
        lastDone = 0
        state = VisualCaptureState.Running(0, 0)
        val runJob = scope.launch(start = CoroutineStart.LAZY) {
            // A replaced run must never overwrite the state of the run that replaced it.
            fun isCurrent() = job === coroutineContext[Job]
            try {
                val result = withContext(dispatcher) {
                    coordinator.capture(document, request) { done, total ->
                        // Snapshot state writes are safe from the capture thread.
                        if (isCurrent()) {
                            lastDone = done
                            state = VisualCaptureState.Running(done, total)
                        }
                    }
                }
                if (isCurrent()) {
                    state = VisualCaptureState.Completed(result)
                    onCompleted(result)
                }
            } catch (e: CancellationException) {
                if (isCurrent()) state = VisualCaptureState.Cancelled(lastDone, cancelledByPresentMode)
                throw e
            } catch (e: Exception) {
                if (isCurrent()) state = VisualCaptureState.Failed(e.message ?: e::class.simpleName.orEmpty())
            }
        }
        job = runJob
        runJob.start()
    }

    /** User cancel. Completed stills stay cached. */
    fun cancel() {
        job?.cancel()
    }

    /** Cancels silently when Present mode starts; call with the current presenting flag. */
    fun onPresentingChanged(isPresenting: Boolean) {
        if (isPresenting && isRunning) {
            cancelledByPresentMode = true
            job?.cancel()
        }
    }
}
