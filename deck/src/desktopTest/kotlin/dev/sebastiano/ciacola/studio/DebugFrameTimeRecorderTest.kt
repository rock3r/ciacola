package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class DebugFrameTimeRecorderTest {

    @Test
    fun `summary reports nearest-rank percentiles, max and dropped frames`() {
        val window = FrameTimeWindow("rest slide 1 beat 0", frameBudgetMs = 1_000.0 / 60.0)
        // 18 on-time frames, one frame that took two budgets and one that took three.
        repeat(18) { window.add(16.7) }
        window.add(33.3)
        window.add(50.0)

        val summary = window.summary()!!

        assertEquals(20, summary.frames)
        assertEquals(16.7, summary.p50Ms)
        assertEquals(33.3, summary.p95Ms)
        assertEquals(50.0, summary.maxMs)
        assertEquals(3, summary.droppedFrames)
        assertEquals(2, summary.overBudget)
        assertEquals(1, summary.overTwoBudgets)
        assertEquals(
            "rest slide 1 beat 0: frames=20 p50=16.7ms p95=33.3ms max=50.0ms dropped=3 over1x=2 over2x=1",
            summary.format(),
        )
    }

    @Test
    fun `an empty window has no summary`() {
        assertNull(FrameTimeWindow("empty", frameBudgetMs = 16.67).summary())
    }

    @Test
    fun `labels name the resting beat or the transition target with its slide id`() {
        val ids = listOf("intro", "outro")
        val slideIdAt = { scene: Int -> ids.getOrNull(scene) }

        assertEquals(
            "rest slide 1 (intro) beat 2",
            frameTimeWindowLabel(Storyboard.Index(0, 2), Storyboard.Index(0, 2), slideIdAt),
        )
        assertEquals(
            "transition to slide 2 (outro) beat 0",
            frameTimeWindowLabel(Storyboard.Index(0, 2), Storyboard.Index(1, 0), slideIdAt),
        )
        assertEquals(
            "rest slide 3 beat 0",
            frameTimeWindowLabel(Storyboard.Index(2, 0), Storyboard.Index(2, 0), slideIdAt),
        )
    }

    @Test
    fun `only one stage records, and frames are grouped by label`() {
        val recorder = DebugFrameTimeRecorder(
            budgetMs = 1_000.0 / 60.0,
            logger = org.slf4j.LoggerFactory.getLogger("test"),
        )
        var label = "rest slide 1 beat 0"
        recorder.labelProvider = { label }
        val stage = Any()
        val otherStage = Any()
        val ms = 1_000_000L

        recorder.onFrame(stage, 0L)
        recorder.onFrame(otherStage, 5 * ms)
        recorder.onFrame(stage, 16 * ms)
        recorder.onFrame(stage, 32 * ms)
        label = "transition to slide 2 beat 0"
        recorder.onFrame(stage, 82 * ms)
        recorder.release(stage)
        recorder.onFrame(otherStage, 100 * ms)
        recorder.onFrame(otherStage, 116 * ms)

        val windows = runBlocking { recorder.finish() }

        assertEquals(listOf(2, 2), windows.map { it.frames })
        assertEquals(16.0, windows[0].maxMs)
        assertEquals(50.0, windows[1].maxMs)
        assertEquals(2, windows[1].droppedFrames)
    }

    @Test
    fun `reset drops earlier frames, and the csv keeps every interval with its pass`() {
        val recorder = DebugFrameTimeRecorder(
            budgetMs = 1_000.0 / 60.0,
            logger = org.slf4j.LoggerFactory.getLogger("test"),
            keepRawIntervals = true,
        )
        recorder.labelProvider = { "rest slide 1 beat 0" }
        val stage = Any()
        val ms = 1_000_000L

        // Frames before the run starts, for example while the warm-up draws.
        recorder.onFrame(stage, 0L)
        recorder.onFrame(stage, 500 * ms)
        recorder.reset()
        recorder.onFrame(stage, 600 * ms)
        recorder.onFrame(stage, 610 * ms)
        recorder.pass = DebugFrameTimeRecorder.BACKWARD_PASS
        recorder.onFrame(stage, 630 * ms)
        val csv = kotlin.io.path.createTempFile("frame-times", ".csv")
        try {
            recorder.writeCsv(csv)
            assertEquals(
                listOf(
                    "pass,window,intervalMs",
                    "fwd,rest slide 1 beat 0,10.000",
                    "back,back rest slide 1 beat 0,20.000",
                ),
                java.nio.file.Files.readAllLines(csv),
            )
        } finally {
            java.nio.file.Files.deleteIfExists(csv)
        }
        assertEquals(listOf(1, 1), runBlocking { recorder.finish() }.map { it.frames })
    }

    @Test
    fun `a run after reset is forward again, with nothing left from the run before`() {
        val recorder = DebugFrameTimeRecorder(
            budgetMs = 1_000.0 / 60.0,
            logger = org.slf4j.LoggerFactory.getLogger("test"),
            keepRawIntervals = true,
        )
        recorder.labelProvider = { "rest slide 1 beat 0" }
        val stage = Any()
        val ms = 1_000_000L

        // First run: forward, then backward, then finished without quitting the app.
        recorder.onFrame(stage, 0L)
        recorder.onFrame(stage, 10 * ms)
        recorder.pass = DebugFrameTimeRecorder.BACKWARD_PASS
        recorder.onFrame(stage, 20 * ms)
        recorder.onFrame(stage, 30 * ms)
        assertEquals(listOf("rest slide 1 beat 0", "back rest slide 1 beat 0"), runBlocking { recorder.finish() }.map { it.label })

        // Second run, for example after switching decks.
        recorder.reset()
        assertEquals(DebugFrameTimeRecorder.FORWARD_PASS, recorder.pass)
        recorder.onFrame(stage, 1_000 * ms)
        recorder.onFrame(stage, 1_012 * ms)
        recorder.onFrame(stage, 1_024 * ms)
        val csv = kotlin.io.path.createTempFile("frame-times", ".csv")
        try {
            recorder.writeCsv(csv)
            assertEquals(
                listOf("pass,window,intervalMs", "fwd,rest slide 1 beat 0,12.000", "fwd,rest slide 1 beat 0,12.000"),
                java.nio.file.Files.readAllLines(csv),
            )
        } finally {
            java.nio.file.Files.deleteIfExists(csv)
        }
        val windows = runBlocking { recorder.finish() }
        assertEquals(listOf("rest slide 1 beat 0"), windows.map { it.label })
        assertEquals(2, windows.single().frames)
    }

    @Test
    fun `csv escapes window labels whose slide id holds commas, quotes or line breaks`() {
        val slideId = "intro,\"x\"\nnext"
        val label = frameTimeWindowLabel(Storyboard.Index(0, 0), Storyboard.Index(0, 0)) { slideId }
        val recorder = DebugFrameTimeRecorder(
            budgetMs = 1_000.0 / 60.0,
            logger = org.slf4j.LoggerFactory.getLogger("test"),
            keepRawIntervals = true,
        )
        recorder.labelProvider = { label }
        val stage = Any()
        val ms = 1_000_000L
        recorder.onFrame(stage, 0L)
        recorder.onFrame(stage, 10 * ms)
        recorder.onFrame(stage, 30 * ms)
        val csv = kotlin.io.path.createTempFile("frame-times", ".csv")
        try {
            recorder.writeCsv(csv)
            val records = parseCsv(java.nio.file.Files.readString(csv))
            assertEquals(3, records.size)
            records.forEach { assertEquals(3, it.size, "record $it") }
            assertEquals(listOf("pass", "window", "intervalMs"), records[0])
            assertEquals(listOf("fwd", label, "10.000"), records[1])
            assertEquals(listOf("fwd", label, "20.000"), records[2])
        } finally {
            java.nio.file.Files.deleteIfExists(csv)
        }
        assertEquals("plain", csvField("plain"))
        assertEquals("\"a,\"\"b\"\"\"", csvField("a,\"b\""))
    }

    /** A small RFC 4180 reader: quoted fields may hold commas, doubled quotes and line breaks. */
    private fun parseCsv(text: String): List<List<String>> {
        val records = ArrayList<List<String>>()
        var fields = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inQuotes && c == '"' && text.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                inQuotes && c == '"' -> inQuotes = false
                inQuotes -> field.append(c)
                c == '"' -> inQuotes = true
                c == ',' -> { fields += field.toString(); field.clear() }
                c == '\n' -> { fields += field.toString(); field.clear(); records += fields; fields = ArrayList() }
                c != '\r' -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || fields.isNotEmpty()) { fields += field.toString(); records += fields }
        return records
    }

    @Test
    fun `without the csv export no raw intervals are kept, and the summaries are the same`() {
        fun record(keepRaw: Boolean): Pair<DebugFrameTimeRecorder, List<FrameTimeSummary>> {
            val recorder = DebugFrameTimeRecorder(
                budgetMs = 1_000.0 / 60.0,
                logger = org.slf4j.LoggerFactory.getLogger("test"),
                keepRawIntervals = keepRaw,
            )
            var label = "rest slide 1 beat 0"
            recorder.labelProvider = { label }
            val stage = Any()
            val ms = 1_000_000L
            // More frames than the window's first array holds, so it has to grow.
            var t = 0L
            repeat(600) {
                recorder.onFrame(stage, t)
                t += if (it % 100 == 99) 40 * ms else 8 * ms
            }
            label = "transition to slide 2 beat 0"
            repeat(10) {
                recorder.onFrame(stage, t)
                t += 8 * ms
            }
            return recorder to runBlocking { recorder.finish() }
        }

        val (withoutExport, plainWindows) = record(keepRaw = false)
        val (withExport, exportWindows) = record(keepRaw = true)

        assertEquals(0, withoutExport.keptWindowCount)
        assertEquals(2, withExport.keptWindowCount)
        assertEquals(exportWindows, plainWindows)
        assertEquals(listOf(599, 10), plainWindows.map { it.frames })
        assertEquals(40.0, plainWindows[0].maxMs)
        assertEquals(5, plainWindows[0].overBudget)
        val csv = kotlin.io.path.createTempFile("frame-times", ".csv")
        try {
            assertFailsWith<IllegalStateException> { withoutExport.writeCsv(csv) }
            withExport.writeCsv(csv)
            assertEquals(1 + 599 + 10, java.nio.file.Files.readAllLines(csv).size)
        } finally {
            java.nio.file.Files.deleteIfExists(csv)
        }
    }

    @Test
    fun `recording is off unless a debug property is set`() {
        val keys = listOf(DebugFrameTimes.ENABLED_PROPERTY, DebugFrameTimes.AUTO_ADVANCE_PROPERTY)
        val saved = keys.associateWith { System.getProperty(it) }
        try {
            keys.forEach { System.clearProperty(it) }
            assertFalse(DebugFrameTimes.enabled)
            assertNull(DebugFrameTimes.autoAdvanceDwellMs)
            assertEquals(DebugFrameTimes.DEFAULT_FRAME_BUDGET_MS, DebugFrameTimes.frameBudgetMs)
        } finally {
            saved.forEach { (key, value) -> if (value != null) System.setProperty(key, value) }
        }
    }
}
