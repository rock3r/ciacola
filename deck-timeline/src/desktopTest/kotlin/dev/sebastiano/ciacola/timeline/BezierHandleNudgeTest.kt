package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** An arrow key on the curve handles moves the active control point along that arrow's axis only. */
@OptIn(ExperimentalTestApi::class)
class BezierHandleNudgeTest {

    /** The curve after [key] is pressed once on the first handle of [start]. */
    private fun nudged(start: Curve.Bezier, key: Key): Curve {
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
            val handles = onNodeWithTag("ciacola-bezier-handles", useUnmergedTree = true)
            handles.requestFocus()
            waitForIdle()
            handles.performKeyInput { pressKey(key) }
            waitForIdle()
        }
        return curve
    }

    @Test
    fun rightKeepsAnOvershootTypedInTheYField() {
        assertEquals(Curve.Bezier(0.35, 1.56, 0.64, 1.0), nudged(Curve.Bezier(0.3, 1.56, 0.64, 1.0), Key.DirectionRight))
    }

    @Test
    fun upRaisesAnOvershootInsteadOfLoweringIt() {
        assertEquals(Curve.Bezier(0.3, 1.55, 0.64, 1.0), nudged(Curve.Bezier(0.3, 1.5, 0.64, 1.0), Key.DirectionUp))
    }

    @Test
    fun upKeepsTheThirdDecimalOfX() {
        assertEquals(Curve.Bezier(0.175, 0.95, 0.32, 1.0), nudged(Curve.Bezier(0.175, 0.9, 0.32, 1.0), Key.DirectionUp))
    }
}
