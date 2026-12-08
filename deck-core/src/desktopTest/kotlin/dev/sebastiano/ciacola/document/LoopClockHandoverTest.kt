package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** How a mounted loop behaves when the Timeline playhead hands it over to the free clock. */
class LoopClockHandoverTest {

    private fun loopDoc(): DeckDocument = DeckDocument(
        id = "loop-handover",
        loopPeriodsMs = mapOf("shader/ambient" to 2000L),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))),
    )

    @Test
    fun aMountedLoopKeepsItsProgressWhenThePlayheadHandsOverToTheFreeClock() = runBlocking {
        val store = DeckDocumentStore()
        store.loadInitial(loopDoc())
        var freeMs = 300L
        var masterMs: Long? = null
        val present = RenderSession.forPresent(
            store = store,
            freeClockMillis = { freeMs },
            masterPlayheadMillis = { masterMs },
            // The Timeline places the loop's bar at 0 while its playhead drives the stage.
            loopActivationOriginMillis = { _, _ -> if (masterMs != null) 0L else null },
        )
        present.onLoopMounted("shader/ambient") // effective period 2000 ms
        assertEquals(0L, present.loopMillis("shader/ambient", 5000L))
        // A scrub (or playback) drives the loop from the playhead...
        masterMs = 1300L
        assertEquals(1300L, present.loopMillis("shader/ambient", 5000L))
        // ...then lets go: the free clock takes over from the same point instead of restarting.
        masterMs = null
        freeMs = 9000L
        assertEquals(1300L, present.loopMillis("shader/ambient", 5000L))
        freeMs = 9100L
        assertEquals(1400L, present.loopMillis("shader/ambient", 5000L))
        // An unmounted loop has nothing to carry on.
        present.onLoopUnmounted("shader/ambient")
        masterMs = 500L
        assertEquals(500L, present.loopMillis("shader/ambient", 5000L))
    }

    @Test
    fun aLoopReleasedDuringItsStartDelayWaitsOutTheRestOfTheDelay() = runBlocking {
        val store = DeckDocumentStore()
        store.loadInitial(
            loopDoc().copy(
                loopConfigs = mapOf("shader/ambient" to LoopConfigSpec(start = LoopStartSpec(delayMs = 1000L))),
            ),
        )
        var freeMs = 300L
        var masterMs: Long? = 0L
        val present = RenderSession.forPresent(
            store = store,
            freeClockMillis = { freeMs },
            masterPlayheadMillis = { masterMs },
        )
        present.onLoopMounted("shader/ambient") // effective period 2000 ms, 1000 ms start delay
        assertEquals(0L, present.loopMillis("shader/ambient", 5000L))
        // The playhead is 200 ms into the 1000 ms delay when it lets go.
        masterMs = 200L
        assertEquals(0L, present.loopMillis("shader/ambient", 5000L))
        masterMs = null
        freeMs = 9000L
        assertEquals(0L, present.loopMillis("shader/ambient", 5000L))
        // The remaining 800 ms of the delay still apply on the free clock.
        freeMs = 9700L
        assertEquals(0L, present.loopMillis("shader/ambient", 5000L))
        freeMs = 10000L
        assertEquals(200L, present.loopMillis("shader/ambient", 5000L))
    }
}
