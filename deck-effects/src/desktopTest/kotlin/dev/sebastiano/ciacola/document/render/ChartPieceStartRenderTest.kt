package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.TrackKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Halfway through a piece of a pie or a stacked bar, the piece grows in its own place, next to the pieces
 * around it. A pie or a stack that is one piece grows as a whole.
 */
class ChartPieceStartRenderTest {

    private fun document(chart: String, builds: String, beats: Int = 2): DeckDocument = assertIs<DeckDecodeResult.Success>(
        DeckDocumentCodec.decode(
            """
            {
              "format": 1, "id": "chart-piece-start", "title": "Chart piece start",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [${List(beats) { "{}" }.joinToString(", ")}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": { $chart, "colors": ["#FF0000", "#00FF00", "#0000FF"] },
                  "builds": [$builds]
                }]
              }]
            }
            """.trimIndent(),
        ),
    ).document

    private fun build(kind: String, by: String, beat: Int = 1, extra: String = "") =
        """{ "kind": "$kind", "beat": $beat, "effect": "fadeMove", "by": "$by", "durationMs": 1000, "curve": "linear"$extra }"""

    /** The chart at rest, with all its pieces. */
    private fun rest(chart: String): RenderedFrame =
        DocumentStageHarness(document(chart, "")).use { it.jumpAndSettle(Storyboard.Index(0, 0)) }

    /** The frame in the middle of the piece [address] of the [kind] build on [beat]. */
    private fun midway(document: DeckDocument, address: String, kind: TrackKind, beat: Int = 1): RenderedFrame {
        val plan = SegmentPlanner.planSegment(document, "s", beat)
        val track = plan.tracks.single { it.kind == kind }
        val slot = track.pieces!!.slots.single { it.address == address }
        val fraction = (track.startMs + slot.startMs + slot.durationMs / 2f) / plan.segmentMs
        return DocumentStageHarness(document).use { h -> h.seekSegment(h.valueStateIndex(0, beat - 1), fraction) }
    }

    private fun entering(chart: String, by: String, address: String, extra: String = "") =
        midway(document(chart, build("enter", by, extra = extra)), address, TrackKind.Enter)

    private fun exiting(chart: String, by: String, address: String, extra: String = "") =
        midway(document(chart, build("exit", by, extra = extra)), address, TrackKind.Exit)

    private fun RenderedFrame.has(x: Int, y: Int, channel: Int): Boolean {
        val p = pixelRgba(x, y)
        return (0..2).all { if (it == channel) p[it] > 160 else p[it] < 80 }
    }

    private fun RenderedFrame.rows(x: Int, channel: Int): List<Int> = (0 until height).filter { has(x, it, channel) }

    /** The middle column of the bar in the colour of [channel]. */
    private fun RenderedFrame.center(channel: Int): Int =
        (0 until width).filter { rows(it, channel).isNotEmpty() }.let { (it.first() + it.last()) / 2 }

    // Stacked bars: one category, one value for each series, in red, green and blue.

    private fun bars(type: String, vararg values: Int) = """"type": "$type", "categories": ["A"], "series": [${
        values.withIndex().joinToString { (i, v) -> """{ "name": "s$i", "values": [$v] }""" }
    }]"""

    private fun stack(vararg values: Int) = bars("stackedBar", *values)

    /**
     * In [frame] the parts [inPlace] are complete, and [growing] is half its size, from its end nearest the
     * axis: the lower one, or the upper one [belowZero]. The other parts are not there.
     */
    private fun assertGrowsInStack(chart: String, frame: RenderedFrame, growing: Int, inPlace: Set<Int>, belowZero: Boolean = false) {
        val whole = rest(chart)
        for (channel in RED..BLUE) {
            val x = whole.center(channel)
            val all = whole.rows(x, channel)
            val now = frame.rows(x, channel)
            assertTrue(all.size > 30, "part $channel is large enough to measure: ${all.size}")
            when (channel) {
                growing -> {
                    assertTrue(abs(now.size - all.size / 2) <= 3, "part $channel is half its size: ${now.size} of ${all.size}")
                    val (base, expected) = if (belowZero) now.first() to all.first() else now.last() to all.last()
                    assertTrue(abs(base - expected) <= 1, "part $channel starts at its own end: row $base, not $expected")
                }
                in inPlace -> assertEquals(all, now, "nothing covers part $channel")
                else -> assertEquals(emptyList(), now, "part $channel is not there")
            }
        }
    }

    @Test
    fun `a part of a stacked bar grows from the end of the part below it`() {
        val chart = stack(10, 10, 10)
        for (by in listOf("series", "elementInSeries", "elementInSet")) {
            fun address(series: Int) = if (by == "series") "s$series" else "s${series}c0"
            assertGrowsInStack(chart, entering(chart, by, address(0)), growing = RED, inPlace = emptySet())
            assertGrowsInStack(chart, entering(chart, by, address(1)), growing = GREEN, inPlace = setOf(RED))
            assertGrowsInStack(chart, entering(chart, by, address(2)), growing = BLUE, inPlace = setOf(RED, GREEN))
        }
    }

    @Test
    fun `a part of a stacked bar leaves towards the part below it`() {
        val chart = stack(10, 10, 10)
        assertGrowsInStack(chart, exiting(chart, "series", "s2"), growing = BLUE, inPlace = setOf(RED, GREEN))
        assertGrowsInStack(chart, exiting(chart, "elementInSet", "s1c0"), growing = GREEN, inPlace = setOf(RED))
    }

    @Test
    fun `negative parts grow down from the part above them`() {
        val losses = stack(-10, -10, -10)
        assertGrowsInStack(losses, entering(losses, "series", "s1"), growing = GREEN, inPlace = setOf(RED), belowZero = true)
        assertGrowsInStack(losses, exiting(losses, "series", "s2"), growing = BLUE, inPlace = setOf(RED, GREEN), belowZero = true)
    }

    @Test
    fun `gains and losses of one stacked bar each grow on their own side`() {
        val mixed = stack(10, -10, 10)
        assertGrowsInStack(mixed, entering(mixed, "series", "s1"), growing = GREEN, inPlace = setOf(RED), belowZero = true)
        assertGrowsInStack(mixed, entering(mixed, "series", "s2"), growing = BLUE, inPlace = setOf(RED, GREEN))
    }

    @Test
    fun `a part of a stacked bar has its own place in any order`() {
        val chart = stack(10, 10, 10)
        val reverse = """, "stagger": { "reverse": true }"""
        assertGrowsInStack(chart, entering(chart, "series", "s2", reverse), growing = BLUE, inPlace = emptySet())
        assertGrowsInStack(chart, exiting(chart, "series", "s1", reverse), growing = GREEN, inPlace = setOf(BLUE))
        // By hand, the last part comes first, together with the axes.
        val byHand = """, "stagger": { "manual": { "s2": 0 } }"""
        assertGrowsInStack(chart, entering(chart, "series", "s2", byHand), growing = BLUE, inPlace = emptySet())
    }

    /** In [frame] each of the parts [shown] is half its size, and the stack is smaller as a whole. */
    private fun assertGrowsAsOneStack(chart: String, frame: RenderedFrame, shown: IntRange) {
        val whole = rest(chart)
        val x = whole.center(RED)
        for (channel in shown) {
            val all = whole.rows(x, channel)
            val now = frame.rows(x, channel)
            assertTrue(abs(now.size - all.size / 2) <= 3, "part $channel is half its size: ${now.size} of ${all.size}")
        }
        assertTrue(abs(frame.rows(x, RED).last() - whole.rows(x, RED).last()) <= 1, "the stack stands on the axis")
        val gap = frame.rows(x, RED).first() - frame.rows(x, GREEN).last()
        assertTrue(gap in 1..6, "the second part stays on the first one: $gap")
    }

    @Test
    fun `a stacked bar that is one piece grows from the axis as a whole`() {
        val chart = stack(10, 10, 10)
        assertGrowsAsOneStack(chart, entering(chart, "set", "c0"), RED..BLUE)
        assertGrowsAsOneStack(chart, exiting(chart, "set", "c0"), RED..BLUE)
    }

    @Test
    fun `a stacked bar leaves as a whole before all its parts are there`() {
        val chart = stack(10, 10, 10)
        val builds = build("enter", "series", extra = """, "perBeat": true""") + ", " + build("exit", "set", beat = 2)
        val leaving = midway(document(chart, builds, beats = 4), "c0", TrackKind.Exit, beat = 2)
        assertGrowsAsOneStack(chart, leaving, RED..GREEN)
        assertEquals(emptyList(), leaving.rows(rest(chart).center(RED), BLUE), "the third part never came")
    }

    @Test
    fun `bars side by side still grow from the axis`() {
        val chart = bars("bar", 10, 10, 10)
        assertGrowsInStack(chart, entering(chart, "series", "s1"), growing = GREEN, inPlace = setOf(RED))
    }

    // Pies: slices in red, green and blue.

    private fun pie(vararg values: Int) = """"type": "pie", "categories": ${values.indices.map { "\"${'A' + it}\"" }}, """ +
        """"series": [{ "name": "s", "values": ${values.toList()} }]"""

    /** The colours of [frame]'s ring at each of [expected]'s fractions of a turn from twelve o'clock. */
    private fun assertRing(frame: RenderedFrame, vararg expected: Pair<Double, Int?>) {
        for ((turn, channel) in expected) {
            val x = (240 + 104 * sin(turn * 2 * PI)).roundToInt()
            val y = (135 - 104 * cos(turn * 2 * PI)).roundToInt()
            val pixel = frame.pixelRgba(x, y).toList()
            assertTrue(if (channel == null) pixel.take(3).all { it < 80 } else frame.has(x, y, channel), "at $turn of a turn: $pixel, not $channel")
        }
    }

    // Red has the first quarter, green the second one, and blue the other half.
    private val quarters = pie(1, 1, 2)
    private val greenOpens = arrayOf(0.05 to RED, 0.15 to RED, 0.2 to RED, 0.28 to GREEN, 0.35 to GREEN, 0.42 to null, 0.6 to null, 0.9 to null)
    private val blueOpens = arrayOf(0.05 to RED, 0.2 to RED, 0.3 to GREEN, 0.45 to GREEN, 0.55 to BLUE, 0.7 to BLUE, 0.8 to null, 0.95 to null)

    @Test
    fun `a slice opens in its own place`() {
        assertRing(entering(quarters, "set", "c0"), 0.03 to RED, 0.1 to RED, 0.16 to null, 0.35 to null, 0.75 to null)
        assertRing(entering(quarters, "set", "c1"), *greenOpens)
        assertRing(entering(quarters, "set", "c2"), *blueOpens)
        assertRing(entering(quarters, "elementInSeries", "c1"), *greenOpens)
    }

    @Test
    fun `a slice closes in its own place`() {
        assertRing(exiting(quarters, "set", "c2"), *blueOpens)
        assertRing(exiting(quarters, "set", "c1"), *greenOpens)
    }

    @Test
    fun `a slice has its own place in any order`() {
        val alone = arrayOf(0.1 to null, 0.35 to null, 0.55 to BLUE, 0.7 to BLUE, 0.8 to null, 0.95 to null)
        assertRing(entering(quarters, "set", "c2", """, "stagger": { "reverse": true }"""), *alone)
        assertRing(entering(quarters, "set", "c2", """, "stagger": { "manual": { "c0": 5000, "c1": 5000, "c2": 0 } }"""), *alone)
    }

    @Test
    fun `a pie that is one piece opens from twelve o'clock`() {
        assertRing(entering(pie(1), "set", "c0"), 0.05 to RED, 0.25 to RED, 0.45 to RED, 0.55 to null, 0.95 to null)
        assertRing(exiting(pie(1), "set", "c0"), 0.05 to RED, 0.25 to RED, 0.45 to RED, 0.55 to null, 0.95 to null)
    }

    private companion object {
        const val RED = 0
        const val GREEN = 1
        const val BLUE = 2
    }
}
