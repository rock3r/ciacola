package dev.sebastiano.ciacola.studio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The app log gets at most one frame-budget warning per beat or transition that misses the budget,
 * never one per frame, with the slide id, the beat, the worst frame and the frames dropped (#378).
 */
class FrameBudgetLogWatcherTest {
    private val lines = mutableListOf<String>()
    private val watcher = FrameBudgetLogWatcher(warn = { line -> lines += line() })
    private var nowNanos = 1_000_000_000L

    private fun frames(slideId: String?, beat: Int, count: Int, intervalMs: Double, motion: Boolean = true) {
        repeat(count) {
            nowNanos += (intervalMs * 1_000_000).toLong()
            watcher.onFrame(
                slideId = slideId,
                beatIndex = beat,
                timestampNanos = nowNanos,
                drawWorkNanos = 1_000_000L,
                isMotionActive = motion,
                isWindowFocused = true,
                isWindowMinimized = false,
                isScrubSettling = false,
            )
        }
    }

    @Test
    fun aSlowBeatLogsOneLineWhenItEnds() {
        frames("s68", beat = 1, count = 30, intervalMs = 50.0)
        assertTrue(lines.isEmpty(), "Nothing is logged while the beat is still playing: $lines")

        frames("s68", beat = 2, count = 1, intervalMs = 16.7)

        assertEquals(1, lines.size, "One line for the whole beat, not one per frame: $lines")
        val line = lines.single()
        assertTrue("slide s68" in line && "beat 1" in line, line)
        assertTrue("worst frame 50.0 ms" in line, line)
        assertTrue("frames dropped" in line, line)
    }

    @Test
    fun aSmoothBeatLogsNothing() {
        frames("s02", beat = 0, count = 60, intervalMs = 16.7)
        watcher.flush()
        assertTrue(lines.isEmpty(), "$lines")
    }

    @Test
    fun aSingleHiccupInAnOtherwiseSmoothBeatLogsNothing() {
        frames("s02", beat = 0, count = 30, intervalMs = 16.7)
        frames("s02", beat = 0, count = 1, intervalMs = 80.0)
        frames("s02", beat = 0, count = 30, intervalMs = 16.7)
        watcher.flush()
        assertTrue(lines.isEmpty(), "$lines")
    }

    @Test
    fun theBeatEndsWhenMotionStops() {
        frames("s17", beat = 0, count = 20, intervalMs = 60.0)
        frames("s17", beat = 0, count = 1, intervalMs = 16.7, motion = false)
        assertEquals(1, lines.size, "$lines")
        assertTrue("slide s17" in lines.single() && "beat 0" in lines.single(), lines.single())
    }

    @Test
    fun aSessionEndingWithInsightsOffStillLogsTheBeatInProgress() {
        val trackerLines = mutableListOf<String>()
        val tracker = StudioPlaybackPerformanceTracker(logWarn = { trackerLines += it })
        repeat(20) { i ->
            tracker.logWatcher.onFrame(
                slideId = "s72",
                beatIndex = 0,
                timestampNanos = 1_000_000_000L + i * 120_000_000L,
                drawWorkNanos = 110_000_000L,
                isMotionActive = true,
                isWindowFocused = true,
                isWindowMinimized = false,
                isScrubSettling = false,
            )
        }

        tracker.syncSessionState(deckId = "talk", sessionActive = false, insightsEnabled = false, onPublishIssues = {})

        assertEquals(1, trackerLines.size, "$trackerLines")
        assertTrue("slide s72" in trackerLines.single(), trackerLines.single())
    }
}
