package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** Phase delay and duration are editable fields in one aligned grid, on a scale that ends at the total (#173). */
@OptIn(ExperimentalTestApi::class)
class PhaseEditorGridTest {

    private val phases = ResolvedPhaseTimings(
        exit = Timing(delayMs = 0, durationMs = 200, curve = Curve.EaseInOut),
        move = Timing(delayMs = 0, durationMs = 400, curve = Curve.EaseInOut),
        enter = Timing(delayMs = 100, durationMs = 300, curve = Curve.EaseInOut),
    )

    @Test
    fun `typing a delay or a duration sends only that value, and the fields line up`() = runComposeUiTest {
        val updates = mutableListOf<Triple<SlotPhase, Int?, Int?>>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(340.dp, 500.dp)) {
                    InteractivePhaseBarsEditor(
                        resolvedPhases = phases,
                        tagPrefix = "test",
                        onBeginGesture = {},
                        onCommitGesture = {},
                        onCancelGesture = {},
                        onPhaseUpdated = { phase, delay, duration, _, _ -> updates += Triple(phase, delay, duration) },
                    )
                }
            }
        }
        waitForIdle()
        val enterDelay = onNodeWithTag("ciacola-scrub-input-test-phase-enter-delay", useUnmergedTree = true)
        enterDelay.performTextReplacement("150")
        enterDelay.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(Triple(SlotPhase.Enter, 150, null), updates.last())

        val exitDuration = onNodeWithTag("ciacola-scrub-input-test-phase-exit-duration", useUnmergedTree = true)
        exitDuration.performTextReplacement("250")
        exitDuration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(Triple(SlotPhase.Exit, null, 250), updates.last())

        // One grid: every phase's delay field starts at the same x, and so does every duration field.
        for (column in listOf("delay", "duration")) {
            val lefts = listOf("exit", "move", "enter").map {
                onNodeWithTag("ciacola-scrub-field-test-phase-$it-$column", useUnmergedTree = true)
                    .assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left
            }
            assertEquals(1, lefts.distinct().size, "$column fields are aligned: $lefts")
        }
    }

    /** The value a drag of the Enter phase leaves, [distancePx] in moves of 5 px; the press is at [grabFromRightPx]. */
    private fun ComposeUiTest.dragEnterPhase(grabFromRightPx: Float, distancePx: Int): Pair<Timing, Float> {
        val start = Timing(delayMs = 200, durationMs = 300, curve = Curve.EaseInOut)
        var shown by mutableStateOf(phases.copy(move = Timing(delayMs = 0, durationMs = 200, curve = Curve.EaseInOut), enter = start))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(340.dp, 500.dp)) {
                    InteractivePhaseBarsEditor(
                        resolvedPhases = shown,
                        tagPrefix = "test",
                        onBeginGesture = {},
                        onCommitGesture = {},
                        onCancelGesture = {},
                        onPhaseUpdated = { _, delay, duration, _, _ ->
                            val enter = shown.enter
                            shown = shown.copy(
                                enter = enter.copy(delayMs = delay ?: enter.delayMs, durationMs = duration ?: enter.durationMs),
                            )
                        },
                    )
                }
            }
        }
        waitForIdle()
        // The lane stays where it is; the bar moves and changes its size during the drag.
        val lane = onNodeWithTag("ciacola-test-phase-enter-lane", useUnmergedTree = true)
        val laneWidthPx = lane.fetchSemanticsNode().size.width
        lane.performMouseInput {
            moveTo(Offset(width - grabFromRightPx, height / 2f))
            press()
        }
        repeat(abs(distancePx) / 5) {
            lane.performMouseInput { moveBy(Offset(if (distancePx > 0) 5f else -5f, 0f)) }
            waitForIdle()
        }
        lane.performMouseInput { release() }
        waitForIdle()
        return shown.enter to distancePx * 500f / laneWidthPx
    }

    @Test
    fun `the last phase's bar follows the pointer to the right`() = runComposeUiTest {
        val (enter, movedMs) = dragEnterPhase(grabFromRightPx = 40f, distancePx = 60)
        assertEquals(200f + movedMs, enter.delayMs!!.toFloat(), 8f)
        assertEquals(300, enter.durationMs)
    }

    @Test
    fun `the last phase's bar follows the pointer to the left`() = runComposeUiTest {
        val (enter, movedMs) = dragEnterPhase(grabFromRightPx = 40f, distancePx = -60)
        assertEquals(200f + movedMs, enter.delayMs!!.toFloat(), 8f)
        assertEquals(300, enter.durationMs)
    }

    @Test
    fun `the end of the last phase's bar follows the pointer`() = runComposeUiTest {
        val (enter, movedMs) = dragEnterPhase(grabFromRightPx = 4f, distancePx = 60)
        assertEquals(300f + movedMs, enter.durationMs!!.toFloat(), 8f)
        assertEquals(200, enter.delayMs)
    }

    @Test
    fun `the scale ends at the total, not past it`() {
        assertEquals(500, phaseScaleMaxMs(totalSpanMs = 500))
        assertEquals(100, phaseScaleMaxMs(totalSpanMs = 0), "an empty span still has a visible scale")
    }

    @Test
    fun `a build step with nothing in it shows an empty state instead of the form`() = runComposeUiTest {
        val doc = DeckDocument(
            id = "empty-step",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()))),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 700.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-beat-empty", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-beat-phase-bars", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an empty build step offers to animate one of the slide's elements on it`() = runComposeUiTest {
        val text = { id: String -> NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 100.0, 40.0), text = TextPayload(RichTextValue.Plain(id))) }
        val doc = DeckDocument(
            id = "empty-step",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("title"), text("body")))),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val requested = mutableListOf<String>()
        controller.onAddAnimationRequest = { requested += it }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 700.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.BeatHeader("s", 1))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-beat-empty-pick", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-beat-empty-pick-body", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("body"), requested)
    }
}
