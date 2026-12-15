package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The change cue's timing, with and without Reduce motion, and its driver (#514). */
@OptIn(ExperimentalTestApi::class)
class StudioChangeCueTest {

    private val full = StudioMotion.Full
    private val reduced = StudioMotion.Reduced

    @Test
    fun `the cue fades in with Quick, holds, and fades out with Quick`() {
        assertEquals(125L + StudioMotion.ChangeCueHoldMs + 125L, StudioChangeCue.durationMs(full))
        assertEquals(0f, StudioChangeCue.alphaAt(0, full))
        assertEquals(0.5f, StudioChangeCue.alphaAt(62, full), 0.02f)
        assertEquals(1f, StudioChangeCue.alphaAt(125, full))
        assertEquals(1f, StudioChangeCue.alphaAt(125 + StudioMotion.ChangeCueHoldMs - 1, full))
        assertEquals(0.5f, StudioChangeCue.alphaAt(125 + StudioMotion.ChangeCueHoldMs + 62, full), 0.02f)
        assertEquals(0f, StudioChangeCue.alphaAt(StudioChangeCue.durationMs(full), full))
        assertEquals(0f, StudioChangeCue.alphaAt(10_000, full))
    }

    @Test
    fun `with Reduce motion the cue shows still for the hold time, with no fade`() {
        assertEquals(StudioMotion.ChangeCueHoldMs, StudioChangeCue.durationMs(reduced))
        assertEquals(StudioMotion.ChangeCueHoldMs, reduced.changeCueHoldMs, "the hold is a duration, not a motion")
        val samples = (0L..StudioMotion.ChangeCueHoldMs + 200L step 5L).map { StudioChangeCue.alphaAt(it, reduced) }
        assertTrue(samples.all { it == 0f || it == 1f }, "no value between off and full strength: $samples")
        assertEquals(1f, StudioChangeCue.alphaAt(0, reduced), "the cue is at full strength at once")
        assertEquals(1f, StudioChangeCue.alphaAt(StudioMotion.ChangeCueHoldMs - 1, reduced))
        assertEquals(0f, StudioChangeCue.alphaAt(StudioMotion.ChangeCueHoldMs, reduced))
    }

    @Test
    fun `show keeps the target and counts the request, and each request runs once`() {
        val cue = StudioChangeCue<String>()
        assertEquals(null, cue.target)
        cue.show("a")
        cue.show("b")
        assertEquals("b", cue.target)
        assertEquals(2, cue.requestCount)
        assertTrue(cue.claim(2))
        assertFalse(cue.claim(2), "a driver that joins the composition again does not replay the cue")
        assertFalse(cue.claim(1))
    }

    @Test
    fun `the driver runs a cue and leaves it at zero`() = runComposeUiTest {
        val cue = StudioChangeCue<String>()
        mainClock.autoAdvance = false
        setContent { CompositionLocalProvider(LocalStudioMotion provides full) { StudioChangeCueDriver(cue) } }
        mainClock.advanceTimeByFrame()
        assertEquals(0f, cue.alpha, "no cue before show")

        cue.show("tab")
        mainClock.advanceTimeBy(400)
        assertEquals(1f, cue.alpha, "full strength during the hold")
        mainClock.advanceTimeBy(StudioChangeCue.durationMs(full))
        assertEquals(0f, cue.alpha, "gone after the fade out")
        assertEquals("tab", cue.target, "the target stays for the next draw")
    }

    @Test
    fun `with Reduce motion the driver shows the cue still`() = runComposeUiTest {
        val cue = StudioChangeCue<String>()
        mainClock.autoAdvance = false
        setContent { CompositionLocalProvider(LocalStudioMotion provides reduced) { StudioChangeCueDriver(cue) } }
        mainClock.advanceTimeByFrame()
        cue.show("step")
        val seen = mutableListOf<Float>()
        repeat(50) {
            mainClock.advanceTimeByFrame()
            seen += cue.alpha
        }
        assertTrue(seen.all { it == 0f || it == 1f }, "no fade with Reduce motion: $seen")
        assertTrue(1f in seen, "the cue shows")
        assertEquals(0f, seen.last(), "and goes after the hold")
    }
}
