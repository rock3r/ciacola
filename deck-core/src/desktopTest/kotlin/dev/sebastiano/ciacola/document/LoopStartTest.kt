package dev.sebastiano.ciacola.document

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Scene
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `loopConfigs[loopId].start`: JSON round trip, validation, and the live (Present / Video) loop clock. */
@OptIn(ExperimentalTestApi::class)
class LoopStartTest {

    private val slides = listOf(
        SlideSpec(id = "s1", beats = listOf(BeatSpec())),
        SlideSpec(id = "s2", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec())),
    )

    private fun doc(configs: Map<String, LoopConfigSpec>) = DeckDocument(
        id = "loop-start",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        loopConfigs = configs,
        slides = slides,
    )

    @Test
    fun `start round-trips, validates, and is omitted when absent`() {
        val on = doc(
            mapOf(
                "demo/a" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.TransitionEnd, delayMs = 300L)),
                "demo/b" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1)),
            ),
        )
        val printed = CanonicalJson.print(on)
        assertTrue(printed.contains("\"after\": \"transition\""), printed)
        assertTrue(printed.contains("\"after\": \"beat\""), printed)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed))
        assertEquals(on.loopConfigs, decoded.document.loopConfigs)
        assertEquals(printed, CanonicalJson.print(decoded.document))
        assertTrue(DeckDocumentCodec.validate(on).none { it.code == "INVALID_LOOP_START" })

        val negative = doc(mapOf("demo/a" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = -1, delayMs = -5L))))
        assertEquals(2, DeckDocumentCodec.validate(negative).count { it.code == "INVALID_LOOP_START" })

        // The longest delay is allowed; one millisecond more is rejected.
        fun delayIssues(delayMs: Long) = DeckDocumentCodec.validate(doc(mapOf("demo/a" to LoopConfigSpec(start = LoopStartSpec(delayMs = delayMs)))))
            .count { it.code == "INVALID_LOOP_START" }
        assertEquals(0, delayIssues(LoopStartSpec.MAX_DELAY_MS))
        assertEquals(1, delayIssues(LoopStartSpec.MAX_DELAY_MS + 1L))

        // A deck without the field prints exactly as before.
        val legacy = doc(mapOf("demo/time" to LoopConfigSpec(pauseMs = 200L)))
        val legacyPrinted = CanonicalJson.print(legacy)
        assertFalse(legacyPrinted.contains("\"start\""), legacyPrinted)
        val legacyDecoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(legacyPrinted))
        assertEquals(null, legacyDecoded.document.loopConfigs.getValue("demo/time").start)
        assertEquals(legacyPrinted, CanonicalJson.print(legacyDecoded.document))
    }

    private class FakeState(override val index: Storyboard.Index) : Animatic.State<Int> {
        override val scene: Scene<Int> get() = error("unused")
        override val frame: Frame<Int> get() = error("unused")
    }

    private val periodMs = 10_000L

    @Test
    fun `loops wait for their anchor, add their delay, and reset on a step back`() = runComposeUiTest {
        val store = DeckDocumentStore(
            doc(
                mapOf(
                    "demo/transition" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.TransitionEnd)),
                    "demo/delayed" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.TransitionEnd, delayMs = 200L)),
                    "demo/beat" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1)),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        )
        var freeMs = 0L
        val session = RenderSession.forPresent(store = store, freeClockMillis = { freeMs })
        fun ms(loopId: String) = session.loopMillis(loopId, declaredPeriodMs = periodMs)

        val s1End = FakeState(Storyboard.Index(0, 1))
        val s2Start = FakeState(Storyboard.Index(1, -1))
        val s2Beat0 = FakeState(Storyboard.Index(1, 0))
        val s2Beat1 = FakeState(Storyboard.Index(1, 1))
        var target: Animatic.State<Int> by mutableStateOf(s1End)
        mainClock.autoAdvance = false
        setContent {
            val transition: Transition<Animatic.State<Int>> = updateTransition(target, label = "root")
            transition.animateFloat(transitionSpec = { tween(1_000, easing = LinearEasing) }, label = "t") {
                it.index.sceneIndex * 10f + it.index.frameIndex
            }.value
            SideEffect { session.bindRootTransition(transition) }
        }
        waitForIdle()
        fun goTo(state: Animatic.State<Int>) {
            target = state
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        fun settle() {
            mainClock.advanceTimeBy(2_000L)
            waitForIdle()
            assertTrue(session.currentClock().isResting, "Not settled: ${session.currentClock()}")
        }

        // "demo/carried" runs before the transition, like a shared loop carried over from s1.
        freeMs = 5_000L
        session.onLoopMounted("demo/carried")
        assertEquals(0L, ms("demo/carried"))

        goTo(s2Start)
        assertEquals(DocSegment.Cross("s1", "s2"), session.currentClock().segment)
        freeMs = 6_000L
        for (id in listOf("demo/transition", "demo/delayed", "demo/beat", "demo/with")) {
            session.onLoopMounted(id)
            assertEquals(0L, ms(id))
        }
        freeMs = 6_500L
        assertEquals(0L, ms("demo/transition"), "Waits during the transition")
        assertEquals(500L, ms("demo/with"), "Default: runs with the slide")
        assertEquals(1_500L, ms("demo/carried"), "A running loop keeps running")
        settle()

        // The first frame after the transition is the origin of the transition-anchored loops.
        freeMs = 7_000L
        assertEquals(0L, ms("demo/transition"))
        assertEquals(0L, ms("demo/delayed"))
        freeMs = 7_150L
        assertEquals(150L, ms("demo/transition"))
        assertEquals(0L, ms("demo/delayed"), "Still inside its 200 ms delay")
        freeMs = 7_300L
        assertEquals(100L, ms("demo/delayed"))

        // Beat 0 entrance and rest: the beat-1 loop still waits.
        goTo(s2Beat0)
        settle()
        freeMs = 8_000L
        assertEquals(0L, ms("demo/beat"))

        // The click into beat 1 starts it.
        goTo(s2Beat1)
        freeMs = 8_100L
        assertEquals(0L, ms("demo/beat"))
        freeMs = 8_600L
        assertEquals(500L, ms("demo/beat"))
        settle()
        freeMs = 9_100L
        assertEquals(1_000L, ms("demo/beat"))

        // Stepping back to beat 0 resets it to its first frame; reaching beat 1 again restarts it.
        goTo(s2Beat0)
        settle()
        freeMs = 9_500L
        assertEquals(0L, ms("demo/beat"))
        assertEquals(2_500L, ms("demo/transition"), "Loops already past their start keep running")
        goTo(s2Beat1)
        freeMs = 9_600L
        assertEquals(0L, ms("demo/beat"))
        freeMs = 9_800L
        assertEquals(200L, ms("demo/beat"))
    }

    @Test
    fun `editing the start of a running loop applies the new start`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(emptyMap()), initialLoad = DeckLoadState.Loaded)
        var freeMs = 0L
        val session = RenderSession.forPresent(store = store, freeClockMillis = { freeMs })
        fun ms() = session.loopMillis("demo/live", declaredPeriodMs = periodMs)
        fun setStart(start: LoopStartSpec) {
            store.edit("Set loop start") { it.copy(loopConfigs = mapOf("demo/live" to LoopConfigSpec(start = start))) }
        }

        val s2Beat0 = FakeState(Storyboard.Index(1, 0))
        val s2Beat1 = FakeState(Storyboard.Index(1, 1))
        var target: Animatic.State<Int> by mutableStateOf(s2Beat0)
        mainClock.autoAdvance = false
        setContent {
            val transition: Transition<Animatic.State<Int>> = updateTransition(target, label = "root")
            transition.animateFloat(transitionSpec = { tween(1_000, easing = LinearEasing) }, label = "t") {
                it.index.frameIndex.toFloat()
            }.value
            SideEffect { session.bindRootTransition(transition) }
        }
        waitForIdle()
        fun goTo(state: Animatic.State<Int>) {
            target = state
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(2_000L)
            waitForIdle()
            assertTrue(session.currentClock().isResting, "Not settled: ${session.currentClock()}")
        }

        // A loop with the default start runs on s2, beat 0 (as in Studio's live loop preview).
        freeMs = 1_000L
        session.onLoopMounted("demo/live")
        assertEquals(0L, ms())
        freeMs = 1_400L
        assertEquals(400L, ms())

        // Editing it to start at beat 1 makes it wait, with the same session and mount.
        setStart(LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1))
        freeMs = 1_600L
        assertEquals(0L, ms(), "Waits for beat 1 after the edit")
        goTo(s2Beat1)
        freeMs = 4_000L
        assertEquals(0L, ms())
        freeMs = 4_300L
        assertEquals(300L, ms())

        // Stepping back before beat 1 resets it.
        goTo(s2Beat0)
        freeMs = 6_000L
        assertEquals(0L, ms())

        // A delay edit restarts the activation too.
        goTo(s2Beat1)
        freeMs = 7_000L
        assertEquals(0L, ms())
        setStart(LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1, delayMs = 100L))
        freeMs = 7_500L
        assertEquals(0L, ms())
        freeMs = 7_750L
        assertEquals(150L, ms())

        // At the longest delay, and past it (a deck that failed validation), the loop waits exactly
        // LoopStartSpec.MAX_DELAY_MS: the same wait the Timeline bar shows.
        for (delayMs in listOf(LoopStartSpec.MAX_DELAY_MS, LoopStartSpec.MAX_DELAY_MS * 3)) {
            setStart(LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1, delayMs = delayMs))
            freeMs = 10_000L
            assertEquals(0L, ms())
            freeMs = 10_000L + LoopStartSpec.MAX_DELAY_MS
            assertEquals(0L, ms(), "Still waiting at the end of the delay ($delayMs ms)")
            freeMs = 10_000L + LoopStartSpec.MAX_DELAY_MS + 250L
            assertEquals(250L, ms(), "Runs right after the longest delay ($delayMs ms)")
        }
    }
}
