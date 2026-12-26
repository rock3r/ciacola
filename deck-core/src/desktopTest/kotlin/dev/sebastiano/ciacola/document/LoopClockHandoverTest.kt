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

    /** Three slides with two steps each. "a" and "b" show the same loop, which starts on the second step. */
    private fun carriedDoc(): DeckDocument {
        fun slide(id: String, ref: String?) = SlideSpec(
            id = id,
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOfNotNull(ref?.let { NodeSpec(id = "$id-loop", specimen = SpecimenPayload(ref = it)) }),
        )
        return DeckDocument(
            id = "loop-carried",
            loopPeriodsMs = mapOf("shader/ambient" to 2000L),
            loopConfigs = mapOf("shader/ambient" to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1))),
            slides = listOf(slide("a", "shader"), slide("b", "shader"), slide("c", null)),
        )
    }

    /** The loop's progress after a scrub to 1300 ms ends with [segment] on stage, at once and 100 ms later. */
    private fun progressAfterScrub(segment: DocSegment, thenAt: DocSegment? = null): List<Long> = runBlocking {
        val store = DeckDocumentStore()
        store.loadInitial(carriedDoc())
        var freeMs = 300L
        var masterMs: Long? = 1300L
        val present = RenderSession.forPresent(
            store = store,
            freeClockMillis = { freeMs },
            masterPlayheadMillis = { masterMs },
            loopActivationOriginMillis = { _, _ -> if (masterMs != null) 0L else null },
        )
        present.onLoopMounted("shader/ambient", stillSegment = segment)
        assertEquals(1300L, present.loopMillis("shader/ambient", 5000L))
        masterMs = null
        freeMs = 9000L
        val first = present.loopMillis("shader/ambient", 5000L)
        if (thenAt != null) present.onLoopMounted("shader/ambient", stillSegment = thenAt)
        freeMs = 9100L
        listOf(first, present.loopMillis("shader/ambient", 5000L))
    }

    @Test
    fun aLoopCarriedOverFromTheSlideBeforeKeepsRunningAfterAScrub() {
        // Slide "b" has not reached the loop's own start step, but the loop already runs since slide "a".
        assertEquals(listOf(1300L, 1400L), progressAfterScrub(DocSegment.Rest("b", beat = 0)))
    }

    @Test
    fun aStepBackToBeforeTheStartOnTheLoopsFirstSlideStillResetsItAfterAScrub() {
        assertEquals(listOf(1300L, 0L), progressAfterScrub(DocSegment.Rest("a", beat = 1), thenAt = DocSegment.Rest("a", beat = 0)))
        assertEquals(listOf(1300L, 0L), progressAfterScrub(DocSegment.Rest("b", beat = 0), thenAt = DocSegment.Rest("a", beat = 0)))
    }
}
