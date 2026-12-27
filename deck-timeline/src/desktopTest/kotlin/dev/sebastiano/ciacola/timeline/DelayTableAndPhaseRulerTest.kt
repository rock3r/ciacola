package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The build step's delay table has one `Auto | Manual` choice on every row under a `Timing`
 * header (#517), and the Phases ruler picks a label step from its width, so labels never overlap.
 */
@OptIn(ExperimentalTestApi::class)
class DelayTableAndPhaseRulerTest {

    private fun card(id: String, y: Double, after: String? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 400.0, h = 120.0),
        text = TextPayload(value = RichTextValue.Plain(id), style = "body"),
        builds = listOf(Build.Enter(beat = 1, id = "enter-$id", effect = "fadeMove", durationMs = 300, after = after)),
    )

    /** A build step with two cards, a 120 ms stagger and an Enter phase that ends at 28350 ms. `card-b` waits for [secondAfter]. */
    private fun deck(manual: Map<String, Int> = emptyMap(), secondAfter: String? = null) = DeckDocument(
        id = "delay-table",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Long build",
                beats = listOf(
                    BeatSpec(),
                    BeatSpec(
                        stagger = Stagger(ms = 120, manual = manual),
                        phases = Phases(
                            exit = Timing(delayMs = 0, durationMs = 400, curve = Curve.EaseInOut),
                            move = Timing(delayMs = 200, durationMs = 900, curve = Curve.EaseInOut),
                            enter = Timing(delayMs = 350, durationMs = 28_000, curve = Curve.EaseInOut),
                        ),
                    ),
                ),
                nodes = listOf(card("card-a", 200.0), card("card-b", 400.0, secondAfter)),
            ),
        ),
    )

    @Test
    fun `every delay row has the same Auto or Manual choice under a Timing header`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(manual = mapOf("card-b" to 640)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1_100.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-stagger-delay-header", useUnmergedTree = true).assertIsDisplayed()
        for (id in listOf("card-a", "card-b")) {
            // The same two-way control on both rows, whatever the row's state.
            onNodeWithTag("ciacola-stagger-delay-mode-$id-segments", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-stagger-delay-mode-$id-auto", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-stagger-delay-mode-$id-manual", useUnmergedTree = true).assertIsDisplayed()
        }

        // Auto -> Manual pins the start where the stagger rule put it.
        val planned = controller.plannedNodeDelayMs("s", 1, "card-a")
        onNodeWithTag("ciacola-stagger-delay-mode-card-a-manual", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(planned, store.document.slides[0].beats[1].stagger?.manual?.get("card-a"))

        // Manual -> Auto drops the typed start.
        onNodeWithTag("ciacola-stagger-delay-mode-card-b-auto", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.document.slides[0].beats[1].stagger?.manual?.get("card-b"))
    }

    @Test
    fun `dragging the Stagger label keeps a start that was typed and not saved yet`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides PendingTextEdits()) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(360.dp, 1_100.dp)) {
                        DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                    }
                }
            }
        }
        waitForIdle()
        fun stagger() = store.document.slides[0].beats[1].stagger
        val start = onNodeWithTag("ciacola-scrub-input-node-card-b", useUnmergedTree = true)
        start.performClick()
        waitForIdle()
        start.performTextReplacement("300")
        waitForIdle()
        assertNull(stagger()?.manual?.get("card-b"), "nothing is saved while typing")

        val label = onNodeWithTag("ciacola-scrub-label-beat-stagger", useUnmergedTree = true)
        label.performMouseInput {
            moveTo(center)
            press()
        }
        repeat(4) {
            label.performMouseInput { moveBy(Offset(10.dp.toPx(), 0f)) }
            waitForIdle()
        }
        label.performMouseInput { release() }
        waitForIdle()

        assertTrue(stagger()!!.ms > 120, "the drag changes the stagger: ${stagger()}")
        assertEquals(300, stagger()?.manual?.get("card-b"), "the typed start is saved")
        runOnIdle { store.undo() }
        assertEquals(120, stagger()?.ms, "the drag is one undo step")
        assertEquals(300, stagger()?.manual?.get("card-b"), "the typed start is its own undo step")
    }

    @Test
    fun `a card that waits for another one shows its real start and cannot be set by hand`() = runComposeUiTest {
        val document = deck(manual = mapOf("card-a" to 200, "card-b" to 640), secondAfter = "card-a")
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1_100.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                }
            }
        }
        waitForIdle()
        fun field(id: String) = onNodeWithTag("ciacola-scrub-input-node-$id", useUnmergedTree = true)
        fun shown(id: String) = field(id).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

        // The first card starts 350 (phase) + 200 (by hand) into the step and takes 300 ms.
        assertEquals(850, SegmentPlanner.planSegment(document, "s", 1).tracks.single { it.nodeId == "card-b" }.startMs)
        assertEquals("850", shown("card-b"))
        field("card-b").assertIsNotEnabled()
        for (choice in listOf("auto", "manual")) {
            onNodeWithTag("ciacola-stagger-delay-mode-card-b-$choice", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(document, store.document, "$choice does nothing")
        }

        assertEquals("200", shown("card-a"), "the first card waits for nothing")
        field("card-a").assertIsEnabled()
        onNodeWithTag("ciacola-stagger-delay-mode-card-a-auto", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(mapOf("card-b" to 640), store.document.slides[0].beats[1].stagger?.manual)
    }

    @Test
    fun `phase ruler labels never overlap at any width or total`() = runComposeUiTest {
        var widthDp by mutableStateOf(320)
        var totalMs by mutableStateOf(1_000)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(widthDp.dp)) {
                    InteractivePhaseBarsEditor(
                        resolvedPhases = ResolvedPhaseTimings(
                            exit = Timing(delayMs = 0, durationMs = totalMs / 4, curve = Curve.EaseInOut),
                            move = Timing(delayMs = 0, durationMs = totalMs / 2, curve = Curve.EaseInOut),
                            enter = Timing(delayMs = totalMs / 4, durationMs = totalMs - totalMs / 4, curve = Curve.EaseInOut),
                        ),
                        tagPrefix = "ruler",
                        onBeginGesture = {},
                        onCommitGesture = {},
                        onCancelGesture = {},
                        onPhaseUpdated = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        val labelPrefix = "ciacola-ruler-phase-ruler-label-"
        val isRulerLabel = SemanticsMatcher("ruler label") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(labelPrefix) == true
        }
        for (width in listOf(200, 260, 320, 420, 640)) {
            for (total in listOf(400, 1_150, 2_400, 9_000, 28_350, 125_000)) {
                widthDp = width
                totalMs = total
                waitForIdle()
                val ruler = onNodeWithTag("ciacola-ruler-phase-ruler", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val labels: List<Pair<String, Rect>> = onAllNodes(isRulerLabel, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .map { it.config[SemanticsProperties.TestTag] to it.boundsInRoot }
                    .sortedBy { it.second.left }
                val case = "width $width dp, total $total ms"
                assertTrue(labels.size >= 2, "$case: the ruler shows at least two labels, got ${labels.map { it.first }}")
                assertEquals("${labelPrefix}0", labels.first().first, "$case: the ruler starts at 0")
                for ((left, right) in labels.zipWithNext()) {
                    assertTrue(
                        left.second.right <= right.second.left,
                        "$case: ${left.first} ${left.second} overlaps ${right.first} ${right.second}",
                    )
                }
                assertTrue(labels.last().second.right <= ruler.right + 0.5f, "$case: the last label stays inside the ruler")
            }
        }
    }

    @Test
    fun `the phase ruler step grows with the span instead of crowding labels`() {
        // Every label 20 px wide, 6 px apart: 28350 ms on 280 px needs a step of 5 s.
        assertEquals(5_000, phaseRulerStepMs(maxMs = 28_350, widthPx = 280f, gapPx = 6f) { _, _ -> 20f })
        // A short span keeps the fine grid it had.
        assertEquals(250, phaseRulerStepMs(maxMs = 1_000, widthPx = 600f, gapPx = 6f) { _, _ -> 20f })
    }

    /** Saves the Animate pane for the build step when `CIACOLA_SHOTS_DIR` is set (#517 evidence). */
    @Test
    fun `save delay table and phase ruler screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(true, false)) runComposeUiTest {
            val store = DeckDocumentStore(deck(manual = mapOf("card-b" to 640)), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentTimelineController(store)
            setKeymapContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(340.dp, 1_000.dp)) {
                        DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                    }
                }
            }
            waitForIdle()
            val theme = if (dark) "dark" else "light"
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "animate-build-step-$theme-$suffix.png"))
        }
    }
}
