package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The free loop clock window and decorator take their arguments once each frame is applied, never
 * while composing (#228). The tests read the fields in the same composition, before and right after
 * the call that used to set them there: the call must not change them.
 */
@OptIn(ExperimentalTestApi::class)
class FreeLoopClockCompositionPurityTest {

    private data class Fields(val clock: FreeLoopClock?, val animate: Boolean)

    private fun FreeLoopClockDecorator.fields() = Snapshot.withoutReadObservation { Fields(clock, animate) }

    @Test
    fun theWindowTakesItsArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val first = FreeLoopClock()
        val second = FreeLoopClock()
        var clock by mutableStateOf(first)
        var animate by mutableStateOf(true)
        var unrelated by mutableIntStateOf(0)
        val passes = mutableListOf<Pair<Fields?, Fields>>()
        var window: FreeLoopClockWindow? = null
        setContent {
            unrelated
            val before = window?.ticker?.fields()
            val current = rememberFreeLoopClockWindow(clock, animate)
            window = current
            passes += before to current.ticker.fields()
        }
        waitForIdle()
        runOnIdle {
            clock = second
            animate = false
        }
        waitForIdle()
        runOnIdle { unrelated++ }
        waitForIdle()

        assertComposedWithoutWrites(passes, first)
        assertEquals(Fields(second, animate = false), window!!.ticker.fields(), "the fields follow once the frame is applied")
    }

    @Test
    fun theDecoratorTakesItsArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val first = FreeLoopClock()
        val second = FreeLoopClock()
        var clock by mutableStateOf(first)
        var animate by mutableStateOf(true)
        var unrelated by mutableIntStateOf(0)
        val passes = mutableListOf<Pair<Fields?, Fields>>()
        var decorator: FreeLoopClockDecorator? = null
        setContent {
            unrelated
            val before = decorator?.fields()
            val current = rememberFreeLoopClockDecorator(clock, animate)
            decorator = current
            passes += before to current.fields()
        }
        waitForIdle()
        runOnIdle {
            clock = second
            animate = false
        }
        waitForIdle()
        runOnIdle { unrelated++ }
        waitForIdle()

        assertComposedWithoutWrites(passes, first)
        assertEquals(Fields(second, animate = false), decorator!!.fields(), "the fields follow once the frame is applied")
    }

    private fun assertComposedWithoutWrites(passes: List<Pair<Fields?, Fields>>, first: FreeLoopClock) {
        assertEquals(3, passes.size, "one composition and two recompositions: $passes")
        val (_, initial) = passes[0]
        assertSame(first, initial.clock, "the first composition's arguments come from the constructor")
        assertEquals(true, initial.animate)
        for ((index, pass) in passes.withIndex().drop(1)) {
            assertEquals(pass.first, pass.second, "composition pass $index must not write the fields")
        }
        assertEquals(Fields(first, animate = true), passes[1].second, "the new arguments wait for the frame to be applied")
    }
}
