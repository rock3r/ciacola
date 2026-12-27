package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A rotation typed but not saved yet, when the author goes on with an arrow key, a label drag or a slider. */
@OptIn(ExperimentalTestApi::class)
class TypedValueThenStepOrScrubTest {
    private val nodes = listOf("a" to 10.0, "b" to 20.0).map { (id, rotation) ->
        NodeSpec(
            id = id,
            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
            rotation = rotation,
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
    }
    private val store = DeckDocumentStore(
        DeckDocument(id = "typed", slides = listOf(SlideSpec(id = "s1", nodes = nodes))),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun rotations() = store.document.slides.single().nodes.map { it.rotation }

    /** Selects [ids] and types 50 in the Rotation field, without saving. */
    private fun ComposeUiTest.typeRotation(vararg ids: String) {
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNodes(ids.toSet(), primaryId = ids.first())
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-rotation", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("50")
        waitForIdle()
        assertEquals(listOf(10.0, 20.0), rotations(), "nothing is saved while typing")
    }

    @Test
    fun `an arrow steps every selected element from the typed value, in one undo step`() = runComposeUiTest {
        typeRotation("a", "b")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-rotation", useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(listOf(51.0, 51.0), rotations())
        runOnIdle { store.undo() }
        assertEquals(listOf(10.0, 20.0), rotations())
    }

    @Test
    fun `a label drag starts from the typed value`() = runComposeUiTest {
        typeRotation("a")
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-rotation", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(30.dp.toPx(), 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertTrue(rotations().first() in 50.5..70.0, "the drag went on from 50: ${rotations()}")
        runOnIdle { store.undo() }
        assertEquals(50.0, rotations().first(), "the typed value is its own undo step")
    }

    private fun opacity() = store.document.slides.single().nodes.first().opacity

    private fun assertTypedValueThenSlider() {
        assertTrue(opacity() in 0.3..0.8, "the slider changed the opacity: ${opacity()}")
        assertEquals(50.0, rotations().first(), "the typed value is saved")
        store.undo()
        assertEquals(1.0, opacity(), "the slider is one undo step")
        assertEquals(50.0, rotations().first(), "the typed value is its own undo step")
    }

    @Test
    fun `dragging a slider saves the typed value first`() = runComposeUiTest {
        typeRotation("a")
        onNodeWithTag("ciacola-doc-opacity-slider", useUnmergedTree = true).performMouseInput {
            moveTo(centerRight - Offset(8.dp.toPx(), 0f))
            press()
            advanceEventTime(50)
            repeat(5) {
                moveBy(Offset(-width / 10f, 0f))
                advanceEventTime(50)
            }
            release()
        }
        waitForIdle()
        runOnIdle { assertTypedValueThenSlider() }
    }

    @Test
    fun `clicking a slider saves the typed value first`() = runComposeUiTest {
        typeRotation("a")
        onNodeWithTag("ciacola-doc-opacity-slider", useUnmergedTree = true).performMouseInput { click(center) }
        waitForIdle()
        runOnIdle { assertTypedValueThenSlider() }
    }

    @Test
    fun `a drag of the X or W label starts from the typed value`() = runComposeUiTest {
        typeRotation("a")
        for ((name, read) in listOf<Pair<String, (FrameSpec) -> Double?>>("x" to { it.x }, "w" to { it.w })) {
            val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-$name", useUnmergedTree = true)
            field.performClick()
            waitForIdle()
            field.performTextReplacement("500")
            waitForIdle()
            onNodeWithTag("ciacola-scrub-label-ciacola-doc-frame-$name", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press()
                advanceEventTime(50)
                moveTo(center + Offset(30.dp.toPx(), 0f))
                advanceEventTime(50)
                release()
            }
            waitForIdle()
            val value = store.document.slides.single().nodes.first().frame?.let(read)
            assertTrue(value != null && value in 500.5..560.0, "$name went on from 500: $value")
        }
    }
}
