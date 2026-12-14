package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Captures the real Studio window at fixed scrub positions on a slide with many nodes, in the dark
 * and the light theme, with nothing selected, one node selected and two nodes selected. It writes
 * the frames to `CIACOLA_STAGE_FRAMES_DIR` (or the QA evidence directory), so a change that must not
 * change pixels can compare the frames from before and after it byte for byte.
 */
class StageScrubFramesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument {
        val containers = (0 until CONTAINERS).map { c ->
            NodeSpec(
                id = "c$c",
                frame = FrameSpec(x = 40.0 + (c % 5) * 370.0, y = 60.0 + (c / 5) * 500.0, w = 340.0, h = 460.0),
                stack = ContainerPayload(
                    clip = true,
                    children = (0 until PER_CONTAINER).map { i ->
                        val frame = FrameSpec(x = (i % 5) * 66.0, y = (i / 5) * 110.0, w = 60.0, h = 100.0)
                        val build = listOf(Build.Enter(beat = 1 + (i % BEATS), effect = "fade", durationMs = 300))
                        if (i % 7 == 3) {
                            NodeSpec(
                                id = "c$c-n$i",
                                frame = frame,
                                text = TextPayload(value = RichTextValue.Plain("N$i")),
                                builds = build,
                            )
                        } else {
                            NodeSpec(
                                id = "c$c-n$i",
                                frame = frame,
                                rotation = if (i % 5 == 2) 12.0 else 0.0,
                                shape = ShapePayload(
                                    geometry = if (i % 3 == 0) ShapeGeometry.Ellipse else ShapeGeometry.Rect,
                                    fill = Fill.Solid(COLORS[(c + i) % COLORS.size]),
                                ),
                                builds = build,
                            )
                        }
                    },
                ),
            )
        }
        return DeckDocument(
            id = "stage-scrub-frames",
            title = "Stage scrub frames",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "s0", title = "Empty"),
                SlideSpec(id = "s1", title = "Many nodes", beats = List(BEATS + 1) { BeatSpec() }, nodes = containers),
            ),
        )
    }

    @Test
    fun darkFrames(): Unit = runSpectreTest(timeout = 300.seconds) { captureFrames(DeckThemePreset.StageDark, "dark") }

    @Test
    fun lightFrames(): Unit = runSpectreTest(timeout = 300.seconds) { captureFrames(DeckThemePreset.KeynoteLight, "light") }

    private suspend fun captureFrames(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            worker = "stage-scrub-frames-$theme",
        )
        with(studio) {
            val outDir = (System.getenv("CIACOLA_STAGE_FRAMES_DIR")?.let(::File) ?: File(evidenceDir, "frames")).apply { mkdirs() }
            openTimeline()
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()
            val (startMs, endMs) = onUi {
                val snapshot = controller.snapshot
                checkNotNull(snapshot.beatHeader("s1", 0)).startMs to snapshot.snapshot.totalDurationMs
            }
            val selections = listOf(
                "none" to emptySet(),
                "one" to setOf("c2-n7"),
                "two" to setOf("c0-n1", "c6-n12"),
            )
            var written = 0
            for ((label, ids) in selections) {
                onUi { elementController.selectNodes(ids, primaryId = ids.firstOrNull()) }
                for ((index, fraction) in POSITIONS.withIndex()) {
                    val ms = startMs + ((endMs - startMs) * fraction).toInt()
                    onUi {
                        controller.isScrubbingRuler = true
                        controller.seekToMs(ms, isTimelineScrub = true)
                        controller.isScrubbingRuler = false
                    }
                    settle()
                    waitForWindowVisualIdle()
                    val file = File(outDir, "stage-$theme-$label-$index.png")
                    ImageIO.write(screenshot(), "png", file)
                    written++
                }
            }
            println("STAGE_FRAMES $theme $written ${outDir.absolutePath}")
            assertTrue(written == selections.size * POSITIONS.size)
        }
    }

    private companion object {
        const val CONTAINERS = 10
        const val PER_CONTAINER = 20
        const val BEATS = 4
        val POSITIONS = listOf(0.0, 0.12, 0.31, 0.5, 0.69, 0.88, 1.0)
        val COLORS = listOf("#38BDF8", "#F59E0B", "#10B981", "#F472B6", "#A78BFA")
    }
}
