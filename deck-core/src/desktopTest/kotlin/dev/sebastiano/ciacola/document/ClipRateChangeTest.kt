package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A clip whose rate changes on the beat it already shows changes its speed and keeps its frame. */
class ClipRateChangeTest {
    private val image = ImagePayload(src = "clip.webp")
    private val window = ClipWindow(startMs = 0.0, endMs = 9000.0, loop = false)
    private val head = ClipPlayhead()

    private fun enter(beat: Int, rate: Double = 1.0, builds: List<Build> = emptyList(), startMs: Int? = null) =
        head.enterBeat(beat, ClipPlayback.stateAtBeat(image.copy(playbackRate = rate, startMs = startMs), builds, beat), window)

    /** Plays beat 0 for a second, then half a second of the step into beat 1. */
    private fun playIntoBeatOne() {
        enter(0)
        head.advance(1000.0, window)
        enter(1)
        head.advance(500.0, window)
    }

    @Test
    fun `a clip plays on from its frame when its rate changes`() {
        playIntoBeatOne()
        enter(1, rate = 2.0)
        assertEquals(1500.0, head.positionMs, "the frame it is on")
        assertTrue(head.playing)
        head.advance(100.0, window)
        assertEquals(1700.0, head.positionMs, "at the new speed")
    }

    @Test
    fun `a beat that sets the position does not set it again when the rate changes`() {
        val builds = listOf(Build.Playback(beat = 1, action = PlaybackAction.Play, atMs = 3000))
        enter(0, builds = builds)
        enter(1, builds = builds)
        head.advance(500.0, window)
        enter(1, rate = 2.0, builds = builds)
        assertEquals(3500.0, head.positionMs)
    }

    @Test
    fun `a clip that the presenter paused stays paused on its frame when the rate changes`() {
        playIntoBeatOne()
        head.togglePause(window)
        enter(1, rate = 2.0)
        assertFalse(head.playing)
        assertEquals(1500.0, head.positionMs)
        head.togglePause(window)
        head.advance(100.0, window)
        assertEquals(1700.0, head.positionMs, "it resumes at the new speed")
    }

    @Test
    fun `a finished clip stays on its last frame when the rate changes`() {
        playIntoBeatOne()
        head.advance(20_000.0, window)
        enter(1, rate = 2.0)
        assertEquals(window.endMs, head.positionMs)
        assertTrue(head.atEnd)
    }

    @Test
    fun `a scrub in progress keeps the frame under the pointer when the rate changes`() {
        playIntoBeatOne()
        head.beginScrub()
        head.seek(4000.0, window)
        enter(1, rate = 2.0)
        assertTrue(head.scrubbing)
        assertEquals(4000.0, head.positionMs)
        head.endScrub()
        head.advance(100.0, window)
        assertEquals(4200.0, head.positionMs)
    }

    @Test
    fun `restart after a rate change goes to where the beat was entered`() {
        playIntoBeatOne()
        enter(1, rate = 2.0)
        head.advance(100.0, window)
        head.restart(window)
        assertEquals(1000.0, head.positionMs)
        head.advance(100.0, window)
        assertEquals(1200.0, head.positionMs, "still at the new speed")
    }

    @Test
    fun `a clip on its poster stays there when the rate changes`() {
        val builds = listOf(Build.Playback(beat = 2, action = PlaybackAction.Play))
        enter(0, builds = builds)
        enter(1, builds = builds)
        enter(1, rate = 2.0, builds = builds)
        assertTrue(head.showPoster)
        assertEquals(2.0, head.rate)
        assertEquals(0.0, head.positionMs)
    }

    @Test
    fun `a new trim start still moves the clip when the rate changes with it`() {
        playIntoBeatOne()
        enter(1, rate = 2.0, startMs = 3000)
        assertEquals(3000.0, head.positionMs)
    }

    @Test
    fun `stepping back after a rate change restores the earlier beat`() {
        playIntoBeatOne()
        enter(1, rate = 2.0)
        enter(0)
        assertEquals(0.0, head.positionMs)
        assertEquals(1.0, head.rate)
    }
}
