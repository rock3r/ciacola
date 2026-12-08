package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.warmup.WarmUpPhase
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.StagePreview
import dev.sebastiano.ciacola.timeline.StageTransitionPreview
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The on-stage transition preview while the pointer moves over the transition browser, the way a
 * person does: it glides across rows, rests on one, then moves to another. A frame probe in the
 * Story window logs every frame and which preview the stage plays. The test prints frame-time
 * percentiles (`STAGE_PREVIEW_FRAMES`) for the first, cold previews with the presentation warm-up
 * paused, then with the warm-up running, and after it has finished. It also records a clip
 * (`STAGE_PREVIEW_EVIDENCE`).
 *
 * It checks the behaviour that does not depend on the machine's speed: crossing rows never leaves
 * the stage without a preview, and the preview only switches once the pointer settles.
 */
class StagePreviewSmoothnessSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    /** Frames the Story window drew, with the preview the stage played on each. */
    private class FrameProbe {
        @Volatile var recording = false
        @Volatile var previewOf: () -> StagePreview? = { null }
        val frames = ConcurrentLinkedQueue<Pair<Long, StagePreview?>>()

        @Composable
        fun Content() {
            LaunchedEffect(Unit) {
                while (true) {
                    withFrameNanos { now -> if (recording) frames += now to previewOf() }
                }
            }
        }

        fun take(): List<Pair<Long, StagePreview?>> = frames.toList().also { frames.clear() }
    }

    private fun particles(id: String, seed: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0),
        particles = ParticlesPayload(
            seed = seed,
            lifespanMs = 5000,
            preRollMs = 4000,
            clip = true,
            emitters = listOf(
                ParticleEmitterSpec(
                    id = "e",
                    shape = "rect",
                    at = Vec2(960.0, 540.0),
                    w = 1900.0,
                    h = 1060.0,
                    rate = 120.0,
                    speed = 8.0,
                    size = 12.0,
                    colors = listOf("#8899AA"),
                ),
            ),
        ),
    )

    private fun words(id: String, text: String, y: Double, size: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 1680.0, h = size * 1.3),
        text = TextPayload(value = RichTextValue.Plain(text), size = size, weight = 800, align = "center"),
    )

    /**
     * Many busy slides, so the warm-up has work, then "Questions?" and "Thanks!" with no
     * transition between them: the slide change the browser previews.
     */
    private fun fixture(): DeckDocument {
        val filler = (1..FILLER_SLIDES).map { i ->
            SlideSpec(
                id = "f$i",
                title = "Filler $i",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(particles("f$i-bg", i), words("f$i-title", "Section $i", 400.0, 160.0)),
            )
        }
        val questions = SlideSpec(
            id = "q",
            title = "Q&A",
            transition = TransitionSpec(type = TransitionType.None),
            nodes = listOf(particles("q-bg", 99), words("ask", "Questions?", 420.0, 180.0)),
        )
        val thanks = SlideSpec(
            id = "t",
            title = "Thanks",
            background = Fill.Solid("#E5484D"),
            nodes = listOf(words("thanks", "THANKS!", 300.0, 240.0), words("ask", "Questions?", 640.0, 120.0)),
        )
        return DeckDocument(id = "stage-preview-smoothness", title = "Stage preview smoothness", slides = filler + questions + thanks)
    }

    @Test
    fun hoveringTransitionRowsPlaysSmoothlyOnStage(): Unit = runSpectreTest(timeout = 600.seconds) {
        val probe = FrameProbe()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.KeynoteLight,
            worker = "stage-preview-smoothness",
            nativePopups = true,
            presentationWarmUp = true,
            storyWindowOverlay = { probe.Content() },
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
        )
        with(studio) {
            probe.previewOf = { controller.stagePreview }
            restOnBeat(sceneIndex = FILLER_SLIDES, frameIndex = 0)
            onUi {
                studioWorkspace.inspectorWidthDp = 400f
                controller.selectTransitionHeader("q", "t")
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds)
            settle()

            val failures = mutableListOf<Throwable>()
            // First with the warm-up paused, so the cost of the first, cold previews shows alone;
            // then with it running, then after it has finished.
            onUi { warmUpController.togglePause() }
            failures += hoverPass(probe, "cold-warm-up-paused", warmUpRunning = false)
            onUi { warmUpController.togglePause() }
            settle()
            val warming = onUi { warmUpController.phase } == WarmUpPhase.Warming
            failures += hoverPass(probe, "warm-up-running", warmUpRunning = warming)

            automator.waitUntil(description = "warm-up finished", timeout = 300.seconds) {
                warmUpController.phase == WarmUpPhase.Ready
            }
            settle()
            failures += hoverPass(probe, "warm-up-finished", warmUpRunning = false)

            val clip = record(name = "stage-preview-hover-rows", fps = 30) {
                hoverSequence(probe = null)
            }
            println("STAGE_PREVIEW_EVIDENCE ${clip.mp4.absolutePath} ${clip.gif.absolutePath}")
            failures.firstOrNull()?.let { throw it }
        }
    }

    /** One measured pass; returns what it found wrong, so both passes always print their numbers. */
    private suspend fun QaStudio.hoverPass(probe: FrameProbe, label: String, warmUpRunning: Boolean): List<Throwable> {
        val frames = hoverSequence(probe)
        val csv = File(evidenceDir.apply { mkdirs() }, "stage-preview-frames-$label.csv")
        val report = FrameReport.of(frames)
        csv.writeText(report.csv())
        println("STAGE_PREVIEW_FRAMES $label warmUpRunning=$warmUpRunning ${report.summary()} csv=${csv.absolutePath}")

        return listOfNotNull(runCatching { checkPass(frames, label) }.exceptionOrNull())
    }

    private fun checkPass(frames: List<Pair<Long, StagePreview?>>, label: String) {
        // Crossing rows never leaves the stage without a preview between two of them.
        val shown = frames.map { it.second }
        val firstShown = shown.indexOfFirst { it != null }
        val lastShown = shown.indexOfLast { it != null }
        assertTrue(firstShown >= 0, "the stage plays a preview while a row is hovered")
        assertTrue(
            shown.subList(firstShown, lastShown + 1).all { it != null },
            "the preview never drops out while the pointer moves between rows",
        )
        // Each rest plays one preview: passing over a row on the way does not start it.
        val types = shown.filterNotNull().map { (it as StageTransitionPreview).transition.type }
        val runs = types.fold(mutableListOf<TransitionType>()) { acc, t -> acc.also { if (acc.lastOrNull() != t) it += t } }
        assertEquals(REST_ORDER, runs, "only the rows the pointer rests on play ($label)")
    }

    /** Opens the browser, glides to and rests on each row of [REST_ORDER], then closes it. */
    private suspend fun QaStudio.hoverSequence(probe: FrameProbe?): List<Pair<Long, StagePreview?>> {
        automator.click(automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds))
        automator.waitForNode(tag = "ciacola-transition-browser", timeout = 5.seconds)
        settle()
        delay(400)
        val anchor = checkNotNull(automator.waitForNode(tag = "ciacola-transition-browser-none", timeout = 5.seconds).boundsOnScreen)
        var x = anchor.x + anchor.width / 2
        var y = anchor.y - 30
        automator.moveTo(x, y)
        delay(200)
        probe?.take()
        probe?.recording = true
        for (type in REST_ORDER) {
            val box = checkNotNull(
                automator.waitForNode(tag = "ciacola-transition-browser-${type.name.lowercase()}", timeout = 5.seconds).boundsOnScreen,
            )
            val tx = box.x + box.width / 2
            val ty = box.y + box.height / 2
            // A hand-speed glide: about 250 ms, one pointer event per 60 Hz frame.
            val steps = 15
            for (i in 1..steps) {
                automator.moveTo(x + (tx - x) * i / steps, y + (ty - y) * i / steps)
                delay(16)
            }
            x = tx
            y = ty
            delay(REST_MS)
        }
        probe?.recording = false
        val frames = probe?.take().orEmpty()
        assertIs<StageTransitionPreview>(onUi { controller.stagePreview })
        inputFor(window).run {
            keyPress(java.awt.event.KeyEvent.VK_ESCAPE)
            keyRelease(java.awt.event.KeyEvent.VK_ESCAPE)
        }
        settle()
        delay(300)
        return frames
    }

    /** Frame intervals of one pass, and how long each new preview took to show its first frame. */
    private class FrameReport(val intervalsMs: List<Double>, val switchIntervalsMs: List<Double>, val frames: List<Pair<Long, StagePreview?>>) {
        fun percentile(p: Double, of: List<Double> = intervalsMs): Double {
            if (of.isEmpty()) return 0.0
            val sorted = of.sorted()
            return sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        }

        fun summary(): String = String.format(
            Locale.ROOT,
            "frames=%d p50=%.1fms p95=%.1fms p99=%.1fms max=%.1fms over25ms=%d over50ms=%d switches=%d switchMax=%.1fms",
            intervalsMs.size + 1,
            percentile(0.50),
            percentile(0.95),
            percentile(0.99),
            intervalsMs.maxOrNull() ?: 0.0,
            intervalsMs.count { it > 25.0 },
            intervalsMs.count { it > 50.0 },
            switchIntervalsMs.size,
            switchIntervalsMs.maxOrNull() ?: 0.0,
        )

        fun csv(): String = buildString {
            appendLine("index,tMs,intervalMs,preview")
            val t0 = frames.firstOrNull()?.first ?: 0L
            frames.forEachIndexed { i, (t, preview) ->
                val interval = if (i == 0) 0.0 else (t - frames[i - 1].first) / 1e6
                val type = (preview as? StageTransitionPreview)?.transition?.type?.name ?: "-"
                appendLine(String.format(Locale.ROOT, "%d,%.2f,%.2f,%s", i, (t - t0) / 1e6, interval, type))
            }
        }

        companion object {
            fun of(frames: List<Pair<Long, StagePreview?>>): FrameReport {
                val intervals = frames.zipWithNext { a, b -> (b.first - a.first) / 1e6 }
                // The frame after a preview changed is the one that builds and draws the new preview.
                val switches = frames.zipWithNext().mapIndexedNotNull { i, (a, b) ->
                    if (a.second != b.second && b.second != null) frames.getOrNull(i + 2)?.let { (it.first - b.first) / 1e6 } else null
                }
                return FrameReport(intervals, switches, frames)
            }
        }
    }

    private companion object {
        const val FILLER_SLIDES = 40
        const val REST_MS = 1_400L

        /** Seb's path: down to Magic Move, up to Fade Through Colour, back to Magic Move. */
        val REST_ORDER = listOf(TransitionType.MagicMove, TransitionType.FadeThroughColor, TransitionType.MagicMove)
    }
}
