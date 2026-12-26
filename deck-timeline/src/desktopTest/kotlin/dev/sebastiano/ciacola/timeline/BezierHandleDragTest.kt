package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A control point can be dragged from where its handle is drawn, also above 1 and below 0. */
@OptIn(ExperimentalTestApi::class)
class BezierHandleDragTest {

    /** The curve after [handle] of [start] is pressed at its centre and dragged to the middle of the canvas. */
    private fun draggedToTheMiddle(start: Curve.Bezier, handle: String): Curve = dragged(start, handle) { _, middle -> listOf(middle) }

    /** The curve after [handle] of [start] is pressed [grip] from its centre and moved to each point of [path]. */
    private fun dragged(
        start: Curve.Bezier,
        handle: String,
        grip: Offset = Offset.Zero,
        path: (press: Offset, middle: Offset) -> List<Offset>,
    ): Curve {
        var curve: Curve by mutableStateOf(start)
        runComposeUiTest {
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                        Box(Modifier.size(360.dp, 640.dp)) {
                            DocumentTimelineCurveEditor(
                                targetKey = "test",
                                curve = curve,
                                onBeginGesture = {},
                                onCommitGesture = {},
                                onCancelGesture = {},
                                onCurveChanged = { next, _ -> curve = next },
                            )
                        }
                    }
                }
            }
            waitForIdle()
            val target = onNodeWithTag("ciacola-bezier-handle-$handle", useUnmergedTree = true).fetchSemanticsNode()
            val canvas = onNodeWithTag("ciacola-bezier-editor", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val press = target.positionInRoot + Offset(target.size.width / 2f, target.size.height / 2f) + grip
            onRoot().performMouseInput {
                moveTo(press)
                press()
                path(press, canvas.center).forEach { moveTo(it) }
                release()
            }
            waitForIdle()
        }
        return curve
    }

    @Test
    fun `each handle can be dragged from where it is drawn`() {
        val moved = mapOf(
            "p1 at 0.9" to draggedToTheMiddle(Curve.Bezier(0.3, 0.9, 0.7, 0.4), "p1"),
            "p1 at 1.2" to draggedToTheMiddle(Curve.Bezier(0.3, 1.2, 0.7, 0.4), "p1"),
            "p1 at 1.6" to draggedToTheMiddle(Curve.Bezier(0.3, 1.6, 0.7, 0.4), "p1"),
            "p1 at -0.2" to draggedToTheMiddle(Curve.Bezier(0.3, -0.2, 0.7, 0.4), "p1"),
            "p2 at 1.05 over p1" to draggedToTheMiddle(Curve.Bezier(0.6, 1.0, 0.6, 1.05), "p2"),
            "p2 at 1.2 over p1" to draggedToTheMiddle(Curve.Bezier(0.6, 1.0, 0.6, 1.2), "p2"),
        )
        val p1 = Curve.Bezier(0.5, 0.5, 0.7, 0.4)
        val p2 = Curve.Bezier(0.6, 1.0, 0.5, 0.5)
        assertEquals<Map<String, Curve>>(
            mapOf(
                "p1 at 0.9" to p1,
                "p1 at 1.2" to p1,
                "p1 at 1.6" to p1,
                "p1 at -0.2" to p1,
                "p2 at 1.05 over p1" to p2,
                "p2 at 1.2 over p1" to p2,
            ),
            moved,
        )
    }

    @Test
    fun `a sideways drag keeps the exact Y`() {
        for (y in listOf(1.6, 1.56, -0.6, 0.905)) {
            for (grip in listOf(Offset.Zero, Offset(0f, 5f))) {
                val curve = dragged(Curve.Bezier(0.3, y, 0.7, 0.4), "p1", grip) { press, _ -> listOf(press + Offset(20f, 0f), press + Offset(40f, 0f)) }
                val bezier = curve as Curve.Bezier
                assertEquals(y, bezier.y1, "Y $y, pressed at $grip")
                assertTrue(bezier.x1 > 0.35, "X follows the pointer: ${bezier.x1}")
                assertEquals(0.4, bezier.y2)
            }
        }
    }

    @Test
    fun `a vertical drag keeps the exact X`() {
        val curve = dragged(Curve.Bezier(0.3, 0.9, 0.675, 0.4), "p2", Offset(5f, 0f)) { press, _ -> listOf(press + Offset(0f, -20f)) }
        val bezier = curve as Curve.Bezier
        assertEquals(0.675, bezier.x2)
        assertTrue(bezier.y2 > 0.6, "Y follows the pointer: ${bezier.y2}")
    }

    @Test
    fun `a handle pressed beside its centre does not jump`() {
        val curve = dragged(Curve.Bezier(0.3, 0.9, 0.7, 0.4), "p1", Offset(6f, 6f)) { press, _ -> listOf(press + Offset(1f, 1f)) }
        val bezier = curve as Curve.Bezier
        assertEquals(0.3, bezier.x1, absoluteTolerance = 0.015)
        assertEquals(0.9, bezier.y1, absoluteTolerance = 0.035)
    }

    @Test
    fun `a drag on past the edge does not lower a higher Y`() {
        val up = dragged(Curve.Bezier(0.3, 1.6, 0.7, 0.4), "p1") { press, _ -> listOf(press + Offset(0f, -3f)) }
        assertEquals(1.6, (up as Curve.Bezier).y1)
        val down = dragged(Curve.Bezier(0.3, 1.6, 0.7, 0.4), "p1") { press, _ -> listOf(press + Offset(0f, 15f)) }
        assertTrue((down as Curve.Bezier).y1 < 1.1, "back inside, it follows the pointer: ${down.y1}")
    }

    @Test
    fun `a pointer back at the press gives the curve of the start`() {
        val start = Curve.Bezier(0.305, 1.6, 0.7, 0.4)
        assertEquals<Curve>(start, dragged(start, "p1") { press, middle -> listOf(middle, press) })
    }
}
