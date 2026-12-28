package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.LocalDeckClock
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.preloadDocumentClip
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckPlaybackInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetSampler
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Playback findings plus the backend that measured them. */
internal data class PlaybackProfileResult(
    val issues: List<DocumentLintIssue>,
    /** Backend that drew the frames, for example `raster` or `gpu (Metal)`. */
    val backend: String,
    /** Why a requested GPU backend fell back to raster, when it did. */
    val fallbackReason: String? = null,
)

/**
 * Headless mechanical-playback frame-budget profiler backed by an offscreen Compose scene
 * driving [Animatic] through active transitions, animated/looping beats, and slides. The scene
 * draws with CPU raster (`ImageComposeScene`) by default, or into an offscreen GPU render target
 * when [PlaybackBackend.Gpu] is requested; see [createPlaybackFrameRenderer].
 *
 * Static resting beats (`0 Hz`) do not enter active motion sampling and are never flagged; beats
 * with active transitions (`Entrance`, `Beat`, `Cross`) or continuous motion (mounted specimen
 * loops, live particles, or playing animated clips) are measured via the real frame render
 * wall-clock work duration against [frameBudgetMs] (skipping warmup frames). On the GPU backend
 * that wall time includes waiting for the GPU to finish the frame.
 */
internal object DeckPlaybackPerformanceCli {

    private const val CONTINUOUS_LOOP_SAMPLE_FRAMES = 14
    private const val MAX_SEGMENT_FRAMES = 1_800
    private const val MAX_INITIAL_SETTLE_PASSES = 6
    private const val WARMUP_MAX_SEGMENTS = 8
    private const val WARMUP_MAX_FRAMES = 64
    private const val WARMUP_SINGLE_BEAT_FRAMES = 6
    private const val WARMUP_STEP_FPS = 8
    private const val WARMUP_MAX_WALL_NANOS = 3_000_000_000L

    /**
     * Profiles the deck. All scene work, including the snapshot changes that drive playback, runs
     * on the AWT event thread; see [OffscreenSceneThread].
     */
    fun profileDeckPlayback(
        entry: DeckEntry,
        source: DeckSource,
        document: DeckDocument,
        themeName: String,
        slideIndices0Based: List<Int>?,
        decksDir: Path?,
        ignoreStore: InsightsIgnoreStore?,
        targetFps: Int = 60,
        frameBudgetMs: Double = PlaybackFrameBudgetThresholds.DEFAULT_FRAME_BUDGET_MS,
        widthPx: Int = 1280,
        heightPx: Int = 720,
        backend: PlaybackBackend = PlaybackBackend.Raster,
    ): PlaybackProfileResult = OffscreenSceneThread.invokeAndWait {
        profileOnEventThread(
            entry = entry,
            source = source,
            document = document,
            themeName = themeName,
            slideIndices0Based = slideIndices0Based,
            decksDir = decksDir,
            ignoreStore = ignoreStore,
            targetFps = targetFps,
            frameBudgetMs = frameBudgetMs,
            widthPx = widthPx,
            heightPx = heightPx,
            backend = backend,
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun profileOnEventThread(
        entry: DeckEntry,
        source: DeckSource,
        document: DeckDocument,
        themeName: String,
        slideIndices0Based: List<Int>?,
        decksDir: Path?,
        ignoreStore: InsightsIgnoreStore?,
        targetFps: Int,
        frameBudgetMs: Double,
        widthPx: Int,
        heightPx: Int,
        backend: PlaybackBackend,
    ): PlaybackProfileResult {
        val empty = PlaybackProfileResult(emptyList(), backend.id)
        val nonSkippedSlides = document.slides.filterNot { it.skipped }
        if (nonSkippedSlides.isEmpty()) return empty

        val selectedDocIndices = slideIndices0Based?.toSet()
        // Return slides get their hub's elements here, as on the stage, so their motion is measured too.
        val playedDoc = ZoomNavigation.resolveReprises(document)
        // The slides that only lead in: playback comes from them to a selected slide, and does not measure them.
        val leadIns = HashSet<String>()
        val preparedDoc = if (selectedDocIndices != null) {
            val played = playedDoc.slides.indices.filterNot { playedDoc.slides[it].skipped }
            if (played.none { it in selectedDocIndices }) return empty
            played.zipWithNext { before, idx ->
                if (idx in selectedDocIndices && before !in selectedDocIndices) leadIns += playedDoc.slides[before].id
            }
            // Slides outside the range stay in the deck as skipped ones: a zoom node can draw them.
            val slides = playedDoc.slides.mapIndexed { idx, slide ->
                if (idx in selectedDocIndices || slide.id in leadIns) slide else slide.copy(skipped = true)
            }
            playedDoc.copy(slides = slides)
        } else {
            playedDoc
        }
        val nonSkippedPrepared = preparedDoc.slides.filterNot { it.skipped }

        val thresholds = PlaybackFrameBudgetThresholds(targetFrameBudgetMs = frameBudgetMs)
        val sampler = PlaybackFrameBudgetSampler(thresholds)

        // Observable, like the live free-loop clock, so specimens that read it during composition
        // recompose on every simulated frame instead of rendering cached content.
        val simTimeMillis = mutableLongStateOf(0L)
        fun createSession(): RenderSession = RenderSession.forPresent(
            store = DeckDocumentStore(preparedDoc),
            freeClockMillis = { simTimeMillis.longValue },
            masterPlayheadMillis = { null },
            subCompositionScrubMillis = { null },
            loopActivationOriginMillis = { _, _ -> null },
        )

        val hostTheme = resolveDeckTheme(preparedDoc, themeName)
        val isDark = !hostTheme.isLight
        var structuralClock: dev.sebastiano.ciacola.document.DeckClock? = null
        var clockProvider: (() -> dev.sebastiano.ciacola.document.DeckClock?)? = null

        val stageDecorator = ContentDecorator { inner ->
            val sc = LocalDeckClock.current
            val cp = LocalDeckClockProvider.current
            SideEffect {
                structuralClock = sc
                clockProvider = cp
            }
            DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                CiacolaJewelTheme(isDark = isDark) {
                    DeckHostTheme(hostTheme) {
                        inner()
                    }
                }
            }
        }
        val assetsRootDir = when (source) {
            is DeckSource.File -> (source.assetsDir ?: source.file.toAbsolutePath().normalize().parent)?.toString()
            is DeckSource.Resource -> entry.assetsResourceDir
        }
        val lastBeatOf = DocumentDeckPlaybackInsights.lastBeatIn(preparedDoc)
        // A Present mount decodes clip frames in the background and shows a still until they are
        // ready, which could outlast a sampling window. Decode them all up front instead.
        for (clip in DocumentDeckPlaybackInsights.animatedClipPayloads(preparedDoc)) {
            preloadDocumentClip(document.id, clip.src, assetsRootDir, clip.maxPixels)
        }
        val fontsDir = resolveDeckFontsDir(source) ?: decksDir?.toString()
        val config = DocumentRenderConfig(
            themeName = themeName,
            specimens = entry.specimens,
            reducedMotion = false,
            assetsRootDir = assetsRootDir,
            fontsDir = fontsDir,
            isEditMode = false,
            keyboardController = null,
            stageDecorator = stageDecorator,
        )
        val warmupSession = createSession()
        val warmupStoryboard: Storyboard = buildDocumentStoryboard(session = warmupSession, config = config)
        val measuredSession = createSession()
        val storyboard: Storyboard = buildDocumentStoryboard(session = measuredSession, config = config)
        // Probe clips like the renderer does, so single-frame GIF/WebP files and finished clips
        // count as stills.
        val playableClip = DocumentDeckPlaybackInsights.playableClipProbe(document.id, assetsRootDir, measuredSession)
        fun isLeadIn(index: Storyboard.Index) = nonSkippedPrepared.getOrNull(index.sceneIndex)?.id in leadIns
        // A slide that only leads in rests on its last beat, where the next slide starts from.
        val indices = storyboard.indices.let { all ->
            all.filterIndexed { i, index -> !isLeadIn(index) || all.getOrNull(i + 1)?.sceneIndex != index.sceneIndex }
        }
        if (indices.isEmpty()) return empty
        suspend fun Animatic.moveTo(index: Storyboard.Index) = if (isLeadIn(index)) jumpTo(index) else advance(AdvanceDirection.Forward)

        val frameDurationNanos = (1_000_000_000L / targetFps.coerceAtLeast(1)).coerceAtLeast(1L)
        val frameStepMillis = (1_000L / targetFps.coerceAtLeast(1)).coerceAtLeast(1L)
        var clockNanos = 0L
        var animatic: Animatic? = null
        val passIdState = mutableIntStateOf(0)
        val activeStoryboardState = mutableStateOf(warmupStoryboard)
        val sceneScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        val scale = minOf(
            widthPx.toFloat() / preparedDoc.stage.width.toFloat(),
            heightPx.toFloat() / preparedDoc.stage.height.toFloat(),
        ).coerceAtLeast(0.1f)

        val selection = createPlaybackFrameRenderer(
            requested = backend,
            widthPx = widthPx,
            heightPx = heightPx,
            density = Density(scale),
        ) {
            val currentPassId = passIdState.intValue
            val currentStoryboard = activeStoryboardState.value
            key(currentPassId) {
                val activeAnimatic = rememberAnimatic(
                    initialIndex = indices.first(),
                    storyboard = { currentStoryboard },
                )
                animatic = activeAnimatic
                Easel(activeAnimatic)
            }
        }
        val scene = selection.renderer

        fun settleInitialFrames() {
            scene.renderFrame(clockNanos)
            var settlePasses = 0
            while (scene.hasInvalidations() && settlePasses < MAX_INITIAL_SETTLE_PASSES) {
                clockNanos += frameDurationNanos
                scene.renderFrame(clockNanos)
                settlePasses++
            }
        }

        fun runHiddenWarmupSweep() {
            // Exercise JIT, font/glyph atlases, MagicMove overlays, connectors, and GPU shader
            // pipelines on a disposable session before switching to the fresh measured session.
            settleInitialFrames()
            val warmupAnimatic = animatic ?: return
            val warmupFrameNanos = (1_000_000_000L / WARMUP_STEP_FPS).coerceAtLeast(frameDurationNanos)
            val warmupStepMillis = (1_000L / WARMUP_STEP_FPS).coerceAtLeast(frameStepMillis)
            val deadlineNanos = System.nanoTime() + WARMUP_MAX_WALL_NANOS
            var warmupFrames = 0

            fun stepWarmupFrame() {
                clockNanos += warmupFrameNanos
                simTimeMillis.longValue += warmupStepMillis
                Snapshot.sendApplyNotifications()
                scene.renderFrame(clockNanos)
                warmupFrames++
            }

            if (indices.size > 1) {
                val warmupScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                try {
                    val segmentCount = minOf(indices.size - 1, WARMUP_MAX_SEGMENTS)
                    for (segIdx in 1..segmentCount) {
                        if (warmupFrames >= WARMUP_MAX_FRAMES || System.nanoTime() >= deadlineNanos) break
                        val advanceJob = warmupScope.launch {
                            warmupAnimatic.moveTo(indices[segIdx])
                        }
                        try {
                            while (!advanceJob.isCompleted &&
                                warmupFrames < WARMUP_MAX_FRAMES &&
                                System.nanoTime() < deadlineNanos
                            ) {
                                stepWarmupFrame()
                            }
                        } finally {
                            advanceJob.cancel()
                        }
                    }
                } finally {
                    warmupScope.cancel()
                }
            } else {
                while (warmupFrames < WARMUP_SINGLE_BEAT_FRAMES && System.nanoTime() < deadlineNanos) {
                    stepWarmupFrame()
                }
            }
        }

        fun renderAndRecord(
            isMotionActive: Boolean,
            fallbackSlideId: String,
            fallbackBeatIndex: Int,
            isSettling: Boolean,
        ) {
            clockNanos += frameDurationNanos
            simTimeMillis.longValue += frameStepMillis
            Snapshot.sendApplyNotifications()
            val renderWorkNanos = scene.renderFrame(clockNanos).coerceAtLeast(0L)

            val clk = clockProvider?.invoke() ?: structuralClock
            val loc = DocumentDeckPlaybackInsights.activeLocationForSegment(
                segment = clk?.segment,
                progress = clk?.progress() ?: 0f,
                lastBeatOf = lastBeatOf,
            )?.takeUnless { it.slideId in leadIns }
            val slideId = loc?.slideId ?: fallbackSlideId
            val beatIdx = loc?.beatIndex ?: fallbackBeatIndex
            sampler.recordFrame(
                slideId = slideId,
                beatIndex = beatIdx,
                frameTimestampNanos = clockNanos,
                renderWorkNanos = renderWorkNanos,
                isMotionActive = isMotionActive,
                isWindowFocused = true,
                isWindowMinimized = false,
                isScrubSettling = isSettling,
                stageWidthPx = widthPx,
                stageHeightPx = heightPx,
                evaluateIntervalCadence = false,
            )
        }

        try {
            val firstSlide = nonSkippedPrepared.first()
            runHiddenWarmupSweep()

            // Mount a fresh session + storyboard for the measured sweep while keeping the warm
            // Compose scene, font/glyph caches, and GPU context alive (monotonic clockNanos).
            simTimeMillis.longValue = 0L
            structuralClock = null
            clockProvider = null
            animatic = null
            activeStoryboardState.value = storyboard
            passIdState.intValue = 1
            Snapshot.sendApplyNotifications()
            clockNanos += frameDurationNanos
            settleInitialFrames()
            val activeAnimatic = animatic ?: return empty

            // Sample continuous loops on Beat 0 only when the beat genuinely has active continuous motion.
            val firstHasContinuous = !isLeadIn(indices[0]) && DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                slide = firstSlide,
                beatIndex = indices[0].frameIndex,
                specimens = entry.specimens,
                session = measuredSession,
                reducedMotion = false,
                ambientLoopsPaused = false,
                isPlayableClip = playableClip,
            )
            if (firstHasContinuous) {
                repeat(CONTINUOUS_LOOP_SAMPLE_FRAMES) {
                    renderAndRecord(
                        isMotionActive = true,
                        fallbackSlideId = firstSlide.id,
                        fallbackBeatIndex = indices[0].frameIndex,
                        isSettling = activeAnimatic.scrubSettling,
                    )
                }
                sampler.endMotionSegment()
            }

            // Sweep every transition segment + sample continuous-motion resting beats.
            for (idxPos in 1 until indices.size) {
                val targetIndex = indices[idxPos]
                val targetSlide = nonSkippedPrepared.getOrNull(targetIndex.sceneIndex) ?: continue
                val leadsIn = isLeadIn(targetIndex)
                val advanceJob = sceneScope.launch { activeAnimatic.moveTo(targetIndex) }
                try {
                    var safety = 0
                    while (!advanceJob.isCompleted && safety++ < MAX_SEGMENT_FRAMES) {
                        if (leadsIn) {
                            clockNanos += frameDurationNanos
                            settleInitialFrames()
                            continue
                        }
                        val settling = activeAnimatic.scrubSettling
                        val clk = clockProvider?.invoke() ?: structuralClock
                        val seg = clk?.segment
                        val clockIsActiveMotion = clk != null && clk.isActive && clk.effMs > 0f && seg != null
                        renderAndRecord(
                            isMotionActive = !settling && clockIsActiveMotion,
                            fallbackSlideId = targetSlide.id,
                            fallbackBeatIndex = targetIndex.frameIndex,
                            isSettling = settling,
                        )
                    }
                    // Advancing past an unfinished segment would attribute later frames to the wrong
                    // beats and return a silently incomplete report, so fail like the video exporter.
                    check(advanceJob.isCompleted) {
                        val slideNumber = nonSkippedSlides.indexOfFirst { it.id == targetSlide.id } + 1
                        "Playback profiling did not reach slide $slideNumber beat " +
                            "${targetIndex.frameIndex} within $MAX_SEGMENT_FRAMES frames"
                    }
                } finally {
                    advanceJob.cancel()
                }
                if (leadsIn) {
                    settleInitialFrames()
                    continue
                }
                sampler.endMotionSegment()

                val beatHasContinuous = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                    slide = targetSlide,
                    beatIndex = targetIndex.frameIndex,
                    specimens = entry.specimens,
                    session = measuredSession,
                    reducedMotion = false,
                    ambientLoopsPaused = false,
                    isPlayableClip = playableClip,
                )
                if (beatHasContinuous) {
                    repeat(CONTINUOUS_LOOP_SAMPLE_FRAMES) {
                        renderAndRecord(
                            isMotionActive = true,
                            fallbackSlideId = targetSlide.id,
                            fallbackBeatIndex = targetIndex.frameIndex,
                            isSettling = activeAnimatic.scrubSettling,
                        )
                    }
                    sampler.endMotionSegment()
                }
            }
        } finally {
            sceneScope.cancel()
            scene.close()
        }

        val hotspots = sampler.evaluateHotspots()
        val issues = DocumentDeckPlaybackInsights.buildIssues(
            document = document,
            hotspots = hotspots,
            specimens = entry.specimens,
            themeName = themeName,
            ignoreStore = ignoreStore,
            thresholds = thresholds,
        )
        return PlaybackProfileResult(issues, scene.label, selection.fallbackReason)
    }
}
