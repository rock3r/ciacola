package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Arrow steps of a number field whose host saves to a deck, in half units. */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFieldStepTest {
    private val node = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 100.0, y = 0.0, w = 200.0, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )
    private val store = DeckDocumentStore(
        DeckDocument(id = "steps", slides = listOf(SlideSpec(id = "s1", nodes = listOf(node)))),
        initialLoad = DeckLoadState.Loaded,
    )
    private val start = store.document
    private var nowMs = 1_000L

    /** Added to the time at each step. */
    private var msPerStep = 0L

    private fun x(): Double = store.document.slides.single().nodes.single().frame!!.x!!

    private fun save(x: Double) = store.edit("Edit X") { doc ->
        val saved = (x * 2).roundToInt() / 2.0
        doc.copy(slides = doc.slides.map { slide -> slide.copy(nodes = slide.nodes.map { it.copy(frame = it.frame?.copy(x = saved)) }) })
    }

    private fun ComposeUiTest.show(smallestStep: Double? = null) {
        val clock = { nowMs.also { nowMs += msPerStep } }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalNumberStepClock provides clock) {
                    InspectorNumberField(
                        label = "X",
                        value = x(),
                        onValueChange = { next, _ -> save(next) },
                        tag = "x",
                        range = -1e6..1e6,
                        format = InspectorNumberFormat(decimals = 1, trimTrailingZeros = true),
                        smallestStep = smallestStep,
                        modifier = Modifier.width(240.dp),
                    )
                }
            }
        }
        input().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.input() = onNodeWithTag("ciacola-scrub-input-x", useUnmergedTree = true)

    private fun ComposeUiTest.press(key: Key) {
        input().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun assertOneUndoBackToTheStart() {
        assertEquals(1, store.undoHistoryLabels().size)
        store.undo()
        assertEquals(start, store.document)
        assertFalse(store.canUndo)
    }

    @Test
    fun `quick arrow presses are one undo step`() = runComposeUiTest {
        show()
        repeat(5) {
            press(Key.DirectionUp)
            nowMs += 300
        }
        assertEquals(105.0, x())
        runOnIdle { assertOneUndoBackToTheStart() }
    }

    @Test
    fun `a held arrow is one undo step, also when its repeats start late`() = runComposeUiTest {
        msPerStep = NUMBER_STEP_BURST_GAP_MS + 800
        show()
        input().performKeyInput { keyDown(Key.DirectionUp) }
        waitForIdle()
        // The test keyboard repeats a held key after 500 ms, then every 50 ms.
        for (heldMs in listOf(500L, 50L, 50L)) {
            input().performKeyInput { advanceEventTime(heldMs) }
            waitForIdle()
        }
        input().performKeyInput { keyUp(Key.DirectionUp) }
        waitForIdle()
        assertTrue(x() > 101.0, "the key repeated: ${x()}")
        runOnIdle { assertOneUndoBackToTheStart() }
    }

    @Test
    fun `a pause starts a new undo step`() = runComposeUiTest {
        msPerStep = NUMBER_STEP_BURST_GAP_MS + 1
        show()
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        runOnIdle { store.undo() }
        assertEquals(101.0, x())
    }

    @Test
    fun `a value typed between steps starts a new undo step`() = runComposeUiTest {
        show()
        press(Key.DirectionUp)
        input().performTextReplacement("50")
        press(Key.DirectionUp)
        assertEquals(51.0, x())
        runOnIdle { store.undo() }
        assertEquals(101.0, x())
    }

    @Test
    fun `a step after an undo can be undone alone`() = runComposeUiTest {
        show()
        press(Key.DirectionUp)
        runOnIdle { store.undo() }
        waitForIdle()
        press(Key.DirectionDown)
        assertEquals(99.0, x())
        runOnIdle { assertOneUndoBackToTheStart() }
    }

    @Test
    fun `a typed value that the host rounds to the one it had shows as saved`() = runComposeUiTest {
        show()
        input().performTextReplacement("100.2")
        press(Key.Enter)
        assertEquals(100.0, x())
        input().assertTextEquals("100")
    }

    @Test
    fun `an Alt step that the host rounds away shows as saved`() = runComposeUiTest {
        show()
        input().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionUp) } }
        waitForIdle()
        assertEquals(100.0, x())
        input().assertTextEquals("100")
    }

    @Test
    fun `an Alt step is at least the smallest step of the host`() = runComposeUiTest {
        show(smallestStep = 0.5)
        input().performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionUp) } }
        waitForIdle()
        assertEquals(100.5, x())
        input().assertTextEquals("100.5")
    }
}
