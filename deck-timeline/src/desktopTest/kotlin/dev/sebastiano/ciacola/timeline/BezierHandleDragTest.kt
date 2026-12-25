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

/** A control point can be dragged from where its handle is drawn, also above 1 and below 0. */
@OptIn(ExperimentalTestApi::class)
class BezierHandleDragTest {

    /** The curve after [handle] of [start] is pressed at its centre and dragged to the middle of the canvas. */
    private fun draggedToTheMiddle(start: Curve.Bezier, handle: String): Curve {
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
            onRoot().performMouseInput {
                moveTo(target.positionInRoot + Offset(target.size.width / 2f, target.size.height / 2f))
                press()
                moveTo(canvas.center)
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
}
