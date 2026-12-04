package dev.sebastiano.ciacola.decks

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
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
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.LocalDeckClock
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.RenderSession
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
        val preparedDoc = if (selectedDocIndices != null) {
            val filteredSlides = document.slides.filterIndexed { idx, slide ->
                !slide.skipped && idx in selectedDocIndices
            }
            if (filteredSlides.isEmpty()) return empty
            document.copy(slides = filteredSlides)
        } else {
            document
        }

        val thresholds = PlaybackFrameBudgetThresholds(targetFrameBudgetMs = frameBudgetMs)
        val sampler = PlaybackFrameBudgetSampler(thresholds)

        // Observable, like the live free-loop clock, so specimens that read it during composition
        // recompose on every simulated frame instead of rendering cached content.
        val simTimeMillis = mutableLongStateOf(0L)
        val session = RenderSession.forPresent(
            store = DeckDocumentStore(preparedDoc),
            freeClockMillis = { simTimeMillis.longValue },
            masterPlayheadMillis = { null },
            subCompositionScrubMillis = { null },
            loopActivationOriginMillis = { _, _ -> null },
        )

        val hostTheme = resolveDeckTheme(preparedDoc, themeName)
        val materialColors = hostTheme.toMaterialColors()
        val materialTypography = hostTheme.toMaterialTypography()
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
                    MaterialTheme(
                        colors = materialColors,
                        typography = materialTypography,
                    ) {
                        inner()
                    }
                }
            }
        }
        val assetsRootDir = when (source) {
            is DeckSource.File -> (source.assetsDir ?: source.file.toAbsolutePath().normalize().parent)?.toString()
            is DeckSource.Resource -> entry.assetsResourceDir
        }
        // Probe clips like the renderer does, so single-frame GIF/WebP files and finished clips
        // count as stills.
        val playableClip = DocumentDeckPlaybackInsights.playableClipProbe(document.id, assetsRootDir, session)
        val lastBeatOf = DocumentDeckPlaybackInsights.lastBeatIn(preparedDoc)
        // A Present mount decodes clip frames in the background and shows a still until they are
        // ready, which could outlast a sampling window. Decode them all up front instead.
        for (clip in DocumentDeckPlaybackInsights.animatedClipPayloads(preparedDoc)) {
            preloadDocumentClip(document.id, clip.src, assetsRootDir, clip.maxPixels)
        }
        val fontsDir = when (source) {
            is DeckSource.File -> source.file.toAbsolutePath().normalize().parent?.toString()
            is DeckSource.Resource -> decksDir?.toString()
        }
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
        val storyboard: Storyboard = buildDocumentStoryboard(session = session, config = config)
        val indices = storyboard.indices
        if (indices.isEmpty()) return empty

        val frameDurationNanos = (1_000_000_000L / targetFps.coerceAtLeast(1)).coerceAtLeast(1L)
        val frameStepMillis = (1_000L / targetFps.coerceAtLeast(1)).coerceAtLeast(1L)
        var clockNanos = 0L
        var animatic: Animatic? = null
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
            val activeAnimatic = rememberAnimatic(
                initialIndex = indices.first(),
                storyboard = { storyboard },
            )
            animatic = activeAnimatic
            Easel(activeAnimatic)
        }
        val scene = selection.renderer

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
            )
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
            val firstSlide = preparedDoc.slides.first { !it.skipped }
            scene.renderFrame(clockNanos)
            var settlePasses = 0
            while (scene.hasInvalidations() && settlePasses < MAX_INITIAL_SETTLE_PASSES) {
                clockNanos += frameDurationNanos
                scene.renderFrame(clockNanos)
                settlePasses++
            }
            val activeAnimatic = animatic ?: return empty

            // Sample continuous loops on Beat 0 only when the beat genuinely has active continuous motion.
            val firstHasContinuous = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                slide = firstSlide,
                beatIndex = indices[0].frameIndex,
                specimens = entry.specimens,
                session = session,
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
            val nonSkippedPrepared = preparedDoc.slides.filterNot { it.skipped }
            for (idxPos in 1 until indices.size) {
                val targetIndex = indices[idxPos]
                val targetSlide = nonSkippedPrepared.getOrNull(targetIndex.sceneIndex) ?: continue
                val advanceJob = sceneScope.launch {
                    activeAnimatic.advance(AdvanceDirection.Forward)
                }
                try {
                    var safety = 0
                    while (!advanceJob.isCompleted && safety++ < MAX_SEGMENT_FRAMES) {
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
                        "Playback profiling did not reach slide ${targetIndex.sceneIndex + 1} beat " +
                            "${targetIndex.frameIndex} within $MAX_SEGMENT_FRAMES frames"
                    }
                } finally {
                    advanceJob.cancel()
                }
                sampler.endMotionSegment()

                val beatHasContinuous = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                    slide = targetSlide,
                    beatIndex = targetIndex.frameIndex,
                    specimens = entry.specimens,
                    session = session,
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
