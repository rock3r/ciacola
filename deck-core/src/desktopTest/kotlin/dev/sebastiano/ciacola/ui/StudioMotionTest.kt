package dev.sebastiano.ciacola.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.theme.SystemReducedMotionDetector
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** The shared motion values of Studio chrome and the Reduce motion rule (#507). */
@OptIn(ExperimentalTestApi::class, DelicateCoroutinesApi::class)
class StudioMotionTest {

    @AfterTest
    fun resetDetector() = SystemReducedMotionDetector.resetForTesting()

    @Test
    fun `with Reduce motion on every value is snap`() {
        val reduced = StudioMotion.values(reducedMotion = true)
        assertSame(StudioMotion.Reduced, reduced)
        assertTrue(reduced.isReduced)
        assertEquals(4, reduced.specs.size)
        reduced.specs.forEach { assertIs<SnapSpec<Float>>(it) }
        assertIs<SnapSpec<Float>>(reduced.instant)
        assertIs<SnapSpec<Float>>(reduced.quick)
        assertIs<SnapSpec<Float>>(reduced.layout)
        assertIs<SnapSpec<Float>>(reduced.affordance)
        assertEquals(0, (reduced.quick as SnapSpec<Float>).delay, "snap() starts at once")
        assertEquals(StudioMotion.HoverIntentMs, reduced.hoverIntentMs, "hover intent is a delay, not a motion")
    }

    @Test
    fun `with Reduce motion off the values are the ones Studio was designed with`() {
        val full = StudioMotion.values(reducedMotion = false)
        assertSame(StudioMotion.Full, full)
        assertFalse(full.isReduced)
        assertIs<SnapSpec<Float>>(full.instant)
        val quick = assertIs<TweenSpec<Float>>(full.quick)
        assertEquals(125, quick.durationMillis)
        assertSame(LinearEasing, quick.easing)
        val layout = assertIs<TweenSpec<Float>>(full.layout)
        assertEquals(200, layout.durationMillis)
        assertSame(FastOutSlowInEasing, layout.easing)
        val affordance = assertIs<SpringSpec<Float>>(full.affordance)
        assertEquals(0.56f, affordance.dampingRatio)
        assertEquals(420f, affordance.stiffness)
        assertEquals(150L, full.hoverIntentMs)
    }

    @Test
    fun `a window provides the values that match the app's Reduce motion choice`() = runComposeUiTest {
        var reduced by mutableStateOf(true)
        var seen: StudioMotionValues? = null
        setContent {
            CompositionLocalProvider(LocalStudioReducedMotion provides reduced) {
                ProvideStudioMotion { seen = LocalStudioMotion.current }
            }
        }
        waitForIdle()
        assertSame(StudioMotion.Reduced, seen)
        reduced = false
        waitForIdle()
        assertSame(StudioMotion.Full, seen, "the window follows a change while it is open")
    }

    @Test
    fun `with no app choice a window follows the macOS setting, read again on refresh`() = runComposeUiTest {
        runBlocking { SystemReducedMotionDetector.detectOnce { false } }
        var seen: StudioMotionValues? = null
        setContent { ProvideStudioMotion { seen = LocalStudioMotion.current } }
        waitForIdle()
        assertSame(StudioMotion.Full, seen)

        // Off the test thread: the window's own refresh runs on the test thread and shares the lock.
        GlobalScope.launch(Dispatchers.Default) { SystemReducedMotionDetector.refresh(minIntervalMillis = 0) { true } }
        waitUntil(timeoutMillis = 5_000) { seen === StudioMotion.Reduced }
        assertSame(StudioMotion.Reduced, seen, "turning Reduce motion on reaches an open window")
    }

    @Test
    fun `refresh reads the setting again only after its interval`() = runBlocking {
        var calls = 0
        assertFalse(SystemReducedMotionDetector.refresh(minIntervalMillis = 0) { calls++; false })
        assertFalse(SystemReducedMotionDetector.refresh(minIntervalMillis = 60_000) { calls++; true })
        assertEquals(1, calls, "a second focus within the interval reuses the value")
        assertTrue(SystemReducedMotionDetector.refresh(minIntervalMillis = 0) { calls++; true })
        assertTrue(SystemReducedMotionDetector.current)
        assertEquals(2, calls)
    }
}
