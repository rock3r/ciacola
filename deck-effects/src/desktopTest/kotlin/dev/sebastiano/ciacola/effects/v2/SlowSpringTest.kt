package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A spring that needs more than a second plays to its rest, and does not jump there on the last frame. */
class SlowSpringTest {

    private val slow = CurveV2.Spring(damping = 0.2f, stiffness = 50f)
    private val context = EffectEvalContext(
        nodeBounds = Rect(400f, 300f, 720f, 420f),
        stageSize = Size(1920f, 1080f),
        density = 1f,
    )

    @Test
    fun aSlowSpringIsAtRestJustBeforeItsEnd() {
        assertTrue(slow.settleTimeMs() > 3000, "The spring takes ${slow.settleTimeMs()} ms")
        assertEquals(1f, slow.sample(0.999f), 0.002f)
        assertEquals(slow.evaluateAtMs(slow.settleTimeMs() / 4f), slow.sample(0.25f), 0.002f)
    }

    @Test
    fun anElementThatMovesInOnASlowSpringDoesNotJumpToItsPlace() {
        for (effect in listOf(BuildEffects.MOVE_IN, BuildEffects.FADE_MOVE, BuildEffects.ZOOM)) {
            val last = BuildEffects.evaluateLayer(effect, EffectBuildKind.Enter, 0.999f, context, EffectArgs.Empty, slow)
            val jump = maxOf(abs(last.translationX), abs(last.translationY), abs(last.scaleX - 1f) * 320f)
            assertTrue(jump < 2f, "$effect jumps by $jump px on its last frame")
        }
    }

    @Test
    fun aSpringWithAShorterTimeStillStopsThere() {
        assertEquals(slow.evaluateAtMs(250f), slow.sample(0.5f, 500f), 1e-4f)
    }
}
