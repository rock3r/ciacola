package dev.sebastiano.ciacola.studio

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.qa.screenshot
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check for #517 and the Phases ruler: the Issues and Timeline tabs of the bottom dock
 * close with the same control in the same place, and the Phases ruler of a build step that lasts
 * 28350 ms shows labels that never overlap. Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the Animate
 * pane and both dock tabs.
 */
class BottomDockAndPhaseRulerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun card(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 160.0, y = y, w = 900.0, h = 120.0),
        text = TextPayload(value = RichTextValue.Plain("Card $id"), style = "body"),
        builds = listOf(Build.Enter(beat = 1, id = "enter-$id", effect = "fadeMove", durationMs = 300)),
    )

    private val deck = DeckDocument(
        id = "dock-and-phase-ruler",
        title = "Dock and phase ruler",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Long build",
                beats = listOf(
                    BeatSpec(),
                    BeatSpec(
                        stagger = Stagger(ms = 120, manual = mapOf("b" to 640)),
                        phases = Phases(
                            exit = Timing(delayMs = 0, durationMs = 400, curve = Curve.EaseInOut),
                            move = Timing(delayMs = 200, durationMs = 900, curve = Curve.EaseInOut),
                            enter = Timing(delayMs = 350, durationMs = 28_000, curve = Curve.EaseInOut),
                        ),
                    ),
                ),
                nodes = listOf(card("a", 240.0), card("b", 480.0), card("c", 720.0)),
            ),
        ),
    )

    /** Saves the part of the window under [tag] when `CIACOLA_SPECTRE_CAPTURE_DIR` is set. */
    private suspend fun QaStudio.captureTagged(name: String, tag: String) {
        val dir = captureDir ?: return
        val image = screenshot(window, settleDelayMs = 40L)
        val panel = automator.findOneByTestTag(tag)?.boundsOnScreen ?: return
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = image.width.toDouble() / layerWidth
        val x = ((panel.x - origin.x) * scale).roundToInt().coerceIn(0, image.width - 1)
        val y = ((panel.y - origin.y) * scale).roundToInt().coerceIn(0, image.height - 1)
        val w = (panel.width * scale).roundToInt().coerceAtMost(image.width - x)
        val h = (panel.height * scale).roundToInt().coerceAtMost(image.height - y)
        ImageIO.write(image.getSubimage(x, y, w, h), "png", File(dir, "$name.png"))
    }

    @Test
    fun dockTabsCloseTheSameWayAndPhaseRulerLabelsStayApart(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1360.dp, 900.dp),
            timelineDocked = true,
            timelineExpanded = true,
            worker = "dock-and-phase-ruler",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()

            // The build step in the Animate pane: delay table and Phases ruler.
            onUi {
                controller.selectBeatHeader("s", 1)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-beat-phase-bars", timeout = 5.seconds)
            settle()
            waitForWindowVisualIdle()
            captureTagged("animate-build-step", "ciacola-studio-unified-inspector")
            val rulerLabels = (0..28_350 step 250).mapNotNull { tick ->
                automator.findOneByTestTag("ciacola-beat-phase-ruler-label-$tick")?.boundsOnScreen?.let { tick to it }
            }

            // The Timeline tab, then the Issues tab, of the same dock.
            val timelineToggle = checkNotNull(automator.findOneByTestTag("ciacola-timeline-expand-toggle")?.boundsOnScreen)
            captureTagged("dock-timeline-tab", "ciacola-timeline-studio")
            onUi { studioWorkspace.showIssuesDock() }
            settle()
            automator.waitForNode(tag = "ciacola-issues-dock", timeout = 5.seconds)
            settle()
            waitForWindowVisualIdle()
            captureTagged("dock-issues-tab", "ciacola-bottom-dock-alternate")
            val issuesNode = checkNotNull(automator.findOneByTestTag("ciacola-issues-dock-close"))
            val issuesControl = checkNotNull(issuesNode.boundsOnScreen)

            assertTrue(rulerLabels.size >= 2, "The Phases ruler shows labels: ${rulerLabels.map { it.first }}")
            for ((left, right) in rulerLabels.sortedBy { it.second.x }.zipWithNext()) {
                assertTrue(
                    left.second.x + left.second.width <= right.second.x,
                    "Ruler label ${left.first} ms ${left.second} overlaps ${right.first} ms ${right.second}",
                )
            }

            assertSameControl(timelineToggle, issuesControl)
            automator.click(issuesNode)
            settle()
            assertFalse(studioWorkspace.issuesDockOpen, "The Issues tab's control closes Issues")
            assertFalse(timelineWindow.timelineExpanded, "and collapses the dock, as the Timeline tab's control does")
        }
    }

    /** Both tabs' controls are the same size and sit at the same right edge of the dock header. */
    private fun assertSameControl(timeline: Rectangle, issues: Rectangle) {
        assertTrue(
            abs(timeline.width - issues.width) <= 1 && abs(timeline.height - issues.height) <= 1,
            "Same control size: timeline $timeline, issues $issues",
        )
        val timelineRight = timeline.x + timeline.width
        val issuesRight = issues.x + issues.width
        assertTrue(abs(timelineRight - issuesRight) <= 8, "Same place at the right of the dock: timeline $timeline, issues $issues")
    }
}
