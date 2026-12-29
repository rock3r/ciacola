package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PlaybackFrameBudgetSamplerTest {

    private fun msToNanos(ms: Double): Long = (ms * 1_000_000.0).toLong()

    private fun testDoc(): DeckDocument = DeckDocument(
        id = "fps-sampler-doc",
        title = "FPS Sampler Test",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Static Slide",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "s1:title",
                        frame = FrameSpec(x = 128.0, y = 200.0, w = 800.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Static title"), size = 48.0),
                    ),
                ),
            ),
            SlideSpec(
                id = "s2",
                title = "Shader Slide",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "s2:heavyShader",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 1200.0, h = 600.0),
                        specimen = SpecimenPayload(ref = "test.shader"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun staticIdleSlideProducingZeroFramesNeverFlags() {
        val sampler = PlaybackFrameBudgetSampler()
        // Long idle gaps where motion is inactive produce 0 active frames and must not flag.
        var tNs = 1_000_000_000L
        repeat(20) {
            sampler.recordFrame(
                slideId = "s1",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(2.0),
                isMotionActive = false,
            )
            tNs += msToNanos(500.0)
        }
        assertTrue(sampler.evaluateHotspots().isEmpty(), "Static 0 Hz idle slide must never be flagged")
    }

    @Test
    fun healthy60FpsActiveMotionNeverFlags() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        // Two warmup frames + 20 clean ~16.0 ms frames
        repeat(22) {
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(4.0),
                isMotionActive = true,
            )
            tNs += msToNanos(16.0)
        }
        assertTrue(sampler.evaluateHotspots().isEmpty(), "Clean 60 fps active motion should not flag")
    }

    @Test
    fun idleGapUnderContinuousMotionBeatIsNotAStall() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        fun frame(gapMs: Double, workMs: Double = 4.0) {
            tNs += msToNanos(gapMs)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(workMs),
                isMotionActive = true,
            )
        }
        repeat(12) { frame(16.0) }
        // Nothing drew for 30 s on the same beat (single-beat slide resting, then the next advance),
        // and the first frames back are the usual slow composition warmup.
        frame(30_000.0, workMs = 6.0)
        frame(28.0, workMs = 26.0)
        frame(24.0, workMs = 22.0)
        repeat(12) { frame(16.0) }
        assertTrue(
            sampler.evaluateHotspots().isEmpty(),
            "A long idle gap followed by warmup frames must restart the motion window, not flag a stall",
        )
    }

    @Test
    fun slowFramesInSeparateMotionWindowsNeverPairUp() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        fun frame(gapMs: Double, workMs: Double, active: Boolean = true) {
            tNs += msToNanos(gapMs)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(workMs),
                isMotionActive = active,
            )
        }
        // Window 1 ends on a single stall frame, then motion goes idle.
        repeat(16) { frame(16.0, 4.0) }
        frame(40.0, 40.0)
        frame(16.0, 1.0, active = false)
        // Window 2 on the same beat: warmup, then a single stall frame first thing.
        frame(16.0, 4.0)
        frame(16.0, 4.0)
        frame(40.0, 40.0)
        repeat(16) { frame(16.0, 4.0) }
        assertTrue(
            sampler.evaluateHotspots().isEmpty(),
            "Two isolated stalls in different motion windows must not confirm each other",
        )
    }

    @Test
    fun longDrawWorkStallIsStillFlaggedDespiteGap() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        fun frame(gapMs: Double, workMs: Double) {
            tNs += msToNanos(gapMs)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(workMs),
                isMotionActive = true,
            )
        }
        repeat(6) { frame(16.0, 4.0) }
        // The draw itself took 600 ms twice in a row: that is a real hitch, not idle time.
        frame(600.0, 600.0)
        frame(600.0, 600.0)
        repeat(6) { frame(16.0, 4.0) }
        val hotspots = sampler.evaluateHotspots()
        assertEquals(1, hotspots.size)
        assertEquals(PlaybackDropReason.ConfirmedMultiFrameStall, hotspots.single().reason)
    }

    @Test
    fun ordinaryVsyncJitterAroundTheBudgetNeverFlags() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        val jitter = listOf(16.6, 16.7, 16.8, 16.5, 17.1, 16.3)
        repeat(60) { idx ->
            tNs += msToNanos(jitter[idx % jitter.size])
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(5.0),
                isMotionActive = true,
            )
        }
        assertTrue(sampler.evaluateHotspots().isEmpty(), "Jitter around 16.67 ms is healthy 60 fps playback")
    }

    @Test
    fun steadyFiftyOneFpsCadenceIsStillFlaggedAsSustained() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        repeat(30) {
            tNs += msToNanos(19.5)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(5.0),
                isMotionActive = true,
            )
        }
        assertEquals(PlaybackDropReason.SustainedSlowCadence, sampler.evaluateHotspots().single().reason)
    }

    /** Two lone slow frames in a second of steady playback, for the budget of the default and of `--frame-budget-ms=33.3`. */
    @Test
    fun twoLoneSlowFramesNeverFlagAtAnyBudget() {
        fun hotspots(budgetMs: Double, steadyMs: Double, slowMs: Double): List<PlaybackHotspotReport> {
            val sampler = PlaybackFrameBudgetSampler(PlaybackFrameBudgetThresholds(targetFrameBudgetMs = budgetMs))
            var tNs = 0L
            repeat(62) { idx ->
                val frameMs = if (idx == 20 || idx == 45) slowMs else steadyMs
                tNs += msToNanos(frameMs)
                sampler.recordFrame(
                    slideId = "s2",
                    beatIndex = 0,
                    frameTimestampNanos = tNs,
                    renderWorkNanos = msToNanos(5.0),
                    isMotionActive = true,
                )
            }
            return sampler.evaluateHotspots()
        }
        assertEquals(emptyList(), hotspots(budgetMs = 1_000.0 / 60.0, steadyMs = 15.0, slowMs = 20.0))
        assertEquals(emptyList(), hotspots(budgetMs = 33.3, steadyMs = 30.0, slowMs = 40.0))
        // Playback that is slow all the time is still reported.
        assertEquals(PlaybackDropReason.SustainedSlowCadence, hotspots(budgetMs = 33.3, steadyMs = 38.0, slowMs = 38.0).single().reason)
    }

    @Test
    fun singleFrameOsJitterHiccupIsIgnored() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        // Warmup (2 frames) + clean frames with ONE isolated 28 ms hiccup in the middle
        repeat(20) { idx ->
            val frameMs = if (idx == 10) 28.0 else 15.5
            tNs += msToNanos(frameMs)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = if (idx == 10) msToNanos(28.0) else msToNanos(4.0),
                isMotionActive = true,
            )
        }
        assertTrue(
            sampler.evaluateHotspots().isEmpty(),
            "Single transient OS jitter frame inside an otherwise healthy 60 fps window must not flag",
        )
    }

    @Test
    fun warmupFramesAfterBeatJumpResizeAndRefocusAreExcluded() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        // First 2 frames of beat 0 are slow JIT/compose warmup (45 ms each), then healthy 15.5 ms frames
        val durations = listOf(45.0, 42.0) + List(12) { 15.5 }
        for (ms in durations) {
            tNs += msToNanos(ms)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(ms),
                isMotionActive = true,
                stageWidthPx = 1280,
                stageHeightPx = 720,
            )
        }
        // Trigger a stage resize: first 2 post-resize frames are slow warmup again, then clean 15.5 ms
        val postResize = listOf(50.0, 40.0) + List(12) { 15.5 }
        for (ms in postResize) {
            tNs += msToNanos(ms)
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(ms),
                isMotionActive = true,
                stageWidthPx = 1920,
                stageHeightPx = 1080,
            )
        }
        assertTrue(
            sampler.evaluateHotspots().isEmpty(),
            "Warmup frames after entry and resize must be excluded: ${sampler.evaluateHotspots()}",
        )
    }

    @Test
    fun unfocusedAndMinimizedWindowFramesAreIgnored() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        // Heavy background frames while unfocused or minimized must not trigger drops
        repeat(15) {
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(40.0),
                isMotionActive = true,
                isWindowFocused = false,
            )
            tNs += msToNanos(40.0)
        }
        repeat(15) {
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(40.0),
                isMotionActive = true,
                isWindowFocused = true,
                isWindowMinimized = true,
            )
            tNs += msToNanos(40.0)
        }
        assertTrue(sampler.evaluateHotspots().isEmpty())
    }

    @Test
    fun sustainedDropAndConsecutiveSlowFramesFlagCorrectSlideAndBeat() {
        val sampler = PlaybackFrameBudgetSampler()
        var tNs = 0L
        // Slide s1 healthy
        repeat(12) {
            sampler.recordFrame(
                slideId = "s1",
                beatIndex = 0,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(5.0),
                isMotionActive = true,
            )
            tNs += msToNanos(16.0)
        }
        // Slide s2 beat 1 drops to ~35 fps (~28 ms draw work) across active frames
        repeat(12) {
            sampler.recordFrame(
                slideId = "s2",
                beatIndex = 1,
                frameTimestampNanos = tNs,
                renderWorkNanos = msToNanos(28.0),
                isMotionActive = true,
            )
            tNs += msToNanos(28.0)
        }
        val hotspots = sampler.evaluateHotspots()
        assertEquals(1, hotspots.size, "Only heavy beat should flag: $hotspots")
        assertEquals("s2", hotspots.single().slideId)
        assertEquals(1, hotspots.single().beatIndex)
        assertTrue(hotspots.single().effectiveFps < 55.0)
    }

    @Test
    fun ignoreStoreSuppressesPlaybackHotspotsAndLintControllerPreservesAcrossRelints() {
        runBlocking {
            val tmpDir = Files.createTempDirectory("playback-ignore-test")
            val sidecar = tmpDir.resolve("fps-sampler-doc.insights-ignores.json")
            val store = InsightsIgnoreStore(sidecar)
            val doc = testDoc()
            val specimens = dev.sebastiano.ciacola.document.deckSpecimens {
                specimen("test.shader") {
                    loop(name = "time", label = "Shader loop", periodMs = 2_000L)
                    content { }
                }
            }
            val hotspot = PlaybackHotspotReport(
                slideId = "s2",
                beatIndex = 0,
                sampleCount = 18,
                activeWindowMs = 540.0,
                p95FrameMs = 28.5,
                p95RenderWorkMs = 26.0,
                maxFrameMs = 31.0,
                effectiveFps = 35.1,
                maxConsecutiveSlowFrames = 6,
                reason = PlaybackDropReason.ConsecutiveSlowFrames,
            )

            val built = DocumentDeckPlaybackInsights.buildIssues(
                document = doc,
                hotspots = listOf(hotspot),
                specimens = specimens,
                themeName = "dark",
                ignoreStore = store,
            )
            assertEquals(1, built.size)
            val issue = built.single()
            assertEquals(PlaybackInsightRules.FRAME_BUDGET_DROP, issue.code)
            assertEquals(LintSeverity.Insight, issue.severity)
            assertEquals(DocumentLintSource.PlaybackPerformance, issue.source)
            assertEquals("s2:heavyShader", issue.nodeId)
            assertFalse(plainLintSentence(issue, doc).contains("FRAME_BUDGET_DROP"))

            val lintStore = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
            val lintController = DocumentDeckLintController(
                store = lintStore,
                specimens = specimens,
                ignoreStore = store,
            )
            lintController.mergePlaybackPerformanceInsights(built)
            assertTrue(lintController.issues.any { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP })

            // Single-slide lint on s2 preserves playback insight until suppressed or cleared
            lintController.lintSlideNow(1, listOf("dark"))
            assertTrue(lintController.issues.any { it.code == PlaybackInsightRules.FRAME_BUDGET_DROP })

            // Adding an element-scoped ignore suppresses the finding cleanly
            val entry = InsightsIgnoreEntry(
                rule = PlaybackInsightRules.FRAME_BUDGET_DROP,
                scope = InsightsIgnoreScope.Element,
                slideId = "s2",
                nodeId = "s2:heavyShader",
                note = "Known heavy teaching shader",
            )
            store.update { current -> current.copy(ignores = current.ignores + entry) }
            val afterIgnore = DocumentDeckPlaybackInsights.buildIssues(
                document = doc,
                hotspots = listOf(hotspot),
                specimens = specimens,
                themeName = "dark",
                ignoreStore = store,
            )
            assertTrue(afterIgnore.isEmpty(), "Ignored element hotspot must be suppressed")
        }
    }
}
