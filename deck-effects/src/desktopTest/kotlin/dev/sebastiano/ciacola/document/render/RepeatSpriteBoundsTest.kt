package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One copy drawn from the bitmap (48 copies or more) matches the same copy drawn as vectors (fewer
 * copies), for content that draws far past its node frame. The bitmap is sized from what the
 * content actually draws, so it keeps the overflow, as the original and the vector copies do.
 *
 * Copy 1 sits [STEP] to the right of the node; copy 2 and later are off the stage, so the right half
 * of the stage shows copy 1 alone in both renders. Every check reads only that half.
 */
class RepeatSpriteBoundsTest {

    private fun doc(node: NodeSpec, beats: Int = 1, height: Int = STAGE_H) = DeckDocument(
        id = "repeat-sprite-bounds",
        stage = compactStage(STAGE_W, height),
        slides = listOf(
            SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = List(beats) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun repeat(count: Int) = RepeatSpec(count = count, step = Vec2(STEP, 0.0))

    private val RenderedFrame.copyColumns: IntRange get() = width / 2 until width

    /** Pixels of the right half of the stage (copy 1) that differ by more than [tolerance]. */
    private fun differingCopyPixels(a: RenderedFrame, b: RenderedFrame, tolerance: Int = 6): Int {
        var count = 0
        for (y in 0 until a.height) {
            for (x in a.copyColumns) {
                val pa = a.pixelRgba(x, y)
                val pb = b.pixelRgba(x, y)
                if ((0..2).any { abs(pa[it] - pb[it]) > tolerance }) count++
            }
        }
        return count
    }

    /** The largest difference, over every 8×8 block of the right half, of the blocks' mean red. */
    private fun maxBlockDelta(a: RenderedFrame, b: RenderedFrame): Int {
        var worst = 0
        for (by in 0 until a.height step BLOCK) {
            for (bx in a.copyColumns step BLOCK) {
                var sa = 0
                var sb = 0
                var n = 0
                for (y in by until minOf(by + BLOCK, a.height)) {
                    for (x in bx until minOf(bx + BLOCK, a.width)) {
                        sa += a.pixelRgba(x, y)[0]
                        sb += b.pixelRgba(x, y)[0]
                        n++
                    }
                }
                worst = maxOf(worst, abs(sa - sb) / n)
            }
        }
        return worst
    }

    private fun ink(frame: RenderedFrame, xs: IntRange, ys: IntRange = 0 until frame.height): Int {
        var count = 0
        for (y in ys) for (x in xs) if (frame.pixelRgba(x, y)[0] > 128) count++
        return count
    }

    /**
     * Pixels of the right half of [a] that [counts] (given [a]'s and [b]'s pixel at the same place),
     * as "x,y" cells of 40×40 pixels with their counts, most first.
     */
    private fun cells(a: RenderedFrame, b: RenderedFrame, counts: (x: Int, y: Int) -> Boolean): Map<String, Int> {
        val cells = HashMap<String, Int>()
        for (y in 0 until a.height) {
            for (x in a.copyColumns) {
                if (counts(x, y)) cells.merge("${x / 40 * 40},${y / 40 * 40}", 1, Int::plus)
            }
        }
        return cells.entries.sortedByDescending { it.value }.associate { it.key to it.value }
    }

    /** Ink pixels (red above 128) of [a] with no pixel of [b] above 64 within [MATCH_RADIUS] pixels. */
    private fun unmatchedInk(a: RenderedFrame, b: RenderedFrame): Map<String, Int> = cells(a, b) { x, y ->
        a.pixelRgba(x, y)[0] > 128 && (y - MATCH_RADIUS..y + MATCH_RADIUS).none { ny ->
            (maxOf(a.width / 2, x - MATCH_RADIUS)..x + MATCH_RADIUS).any { nx -> b.pixelRgba(nx, ny)[0] > 64 }
        }
    }

    /** Left, top, right and bottom of the pixels in the right half of [frame] with red above 64. */
    private fun inkExtent(frame: RenderedFrame): List<Int> {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = -1
        var b = -1
        for (y in 0 until frame.height) {
            for (x in frame.copyColumns) {
                if (frame.pixelRgba(x, y)[0] <= 64) continue
                l = minOf(l, x)
                t = minOf(t, y)
                r = maxOf(r, x)
                b = maxOf(b, y)
            }
        }
        return listOf(l, t, r, b)
    }

    /**
     * Compares the text copies. The glyphs are drawn larger than 256 device pixels at 1× and at
     * the bitmap's [SPRITE_SCALE]×, so Skia draws them as paths without hinting on every platform.
     * Smaller glyphs are drawn from hinted masks where the platform hints (Linux, by default), and
     * hinted outlines depend on the size the glyphs are drawn at, so a bitmap copy could not match a
     * vector copy there.
     *
     * The copies therefore match as closely as the path copies: no pixel differs by more than half,
     * and no 8×8 block differs by more than [MAX_BLOCK_DELTA] on average (the bitmap is filtered
     * down from 2×, so antialiased edges differ a little). On top of that, the ink of both copies
     * reaches the same edges within [EXTENT_SLACK] pixels, and no ink of either copy is more than
     * [MATCH_RADIUS] pixels from ink of the other, where a part that was cut off would show.
     * Every failure prints all the measurements.
     */
    private fun assertTextCopiesMatch(sprite: RenderedFrame, vector: RenderedFrame, what: String) {
        val spriteExtent = inkExtent(sprite)
        val vectorExtent = inkExtent(vector)
        val missing = unmatchedInk(vector, sprite)
        val extra = unmatchedInk(sprite, vector)
        val overHalf = cells(sprite, vector) { x, y -> abs(sprite.pixelRgba(x, y)[0] - vector.pixelRgba(x, y)[0]) > 128 }
        val block = maxBlockDelta(sprite, vector)
        val report = "$what: ink edges (left, top, right, bottom) bitmap $spriteExtent, vector $vectorExtent; " +
            "${ink(vector, vector.copyColumns)} vector ink pixels; " +
            "${differingCopyPixels(sprite, vector, tolerance = 32)} pixels differ by more than 32; " +
            "differing by more than half, by 40px cell: $overHalf; worst 8x8 block mean $block; " +
            "vector ink far from bitmap ink: $missing; bitmap ink far from vector ink: $extra"
        assertTrue(spriteExtent.zip(vectorExtent).all { (s, v) -> abs(s - v) <= EXTENT_SLACK }, report)
        assertTrue(missing.isEmpty() && extra.isEmpty(), report)
        assertTrue(overHalf.isEmpty(), report)
        assertTrue(block <= MAX_BLOCK_DELTA, report)
    }

    @Test
    fun `a path that leaves its frame looks the same on a bitmap copy as on a vector copy`() {
        // A 100x100 node at x=20 whose filled path reaches x=300: 200 units past the frame.
        fun node(count: Int) = NodeSpec(
            id = "wide",
            frame = FrameSpec(20.0, 40.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Path("M0 0 L300 0 L300 100 L0 100 Z"), fill = Fill.Solid("#FFFFFF")),
            repeat = repeat(count),
        )
        val before = RepeatSpriteStats.rasters
        val sprite = DocumentStageHarness(doc(node(48))).use { it.settle(4) }
        assertTrue(RepeatSpriteStats.rasters > before, "48 copies draw from the bitmap")
        val vector = DocumentStageHarness(doc(node(2))).use { it.settle(4) }
        // Copy 1 spans x = 20 + 480 .. 300 + 480: the part past the frame is x > 600.
        assertTrue(ink(vector, 700..770) > 5_000, "the vector copy keeps the path past its frame")
        assertEquals(0, differingCopyPixels(sprite, vector), "the bitmap copy matches the vector copy pixel by pixel")
    }

    @Test
    fun `an outline drawing on overflowing text looks the same on a bitmap copy as on a vector copy`() {
        // One glyph per line: the second line sits far below the 40-unit frame, and the thick outline
        // reaches past the glyphs. See assertTextCopiesMatch for why the glyphs are this large.
        fun node(count: Int) = NodeSpec(
            id = "word",
            frame = FrameSpec(20.0, 60.0, 120.0, 40.0),
            text = TextPayload(RichTextValue.Plain("Ow"), size = TEXT_SIZE, color = "#FFFFFF"),
            repeat = repeat(count),
            builds = listOf(
                Build.Enter(
                    beat = 1,
                    effect = TextGlyphPresetDeclarations.OUTLINE_DRAW,
                    by = DeliveryBy.Word,
                    args = mapOf("strokeColor" to JsonPrimitive("#FFFFFF"), "strokeWidth" to JsonPrimitive(0.04)),
                    durationMs = 1_000,
                ),
            ),
        )

        /** The frame 40% into the outline drawing, and the frame at rest after it. */
        fun capture(count: Int): Pair<RenderedFrame, RenderedFrame> =
            DocumentStageHarness(doc(node(count), beats = 2, height = TEXT_STAGE_H)).use { h ->
                h.settle(2)
                val mid = h.advanceAndCaptureAt(AdvanceDirection.Forward, 0.4f).first
                mid to h.settle(4)
            }
        val before = RepeatSpriteStats.rasters
        val (sprite, spriteRest) = capture(48)
        assertTrue(RepeatSpriteStats.rasters > before, "48 copies draw from the bitmap")
        val (vector, vectorRest) = capture(2)
        // Copy 1's frame ends at y = 100; the second line and its outline go far below it.
        assertTrue(ink(vector, vector.copyColumns, 450 until TEXT_STAGE_H) > 5_000, "the vector copy keeps the text past its frame")
        assertTextCopiesMatch(sprite, vector, "mid-build")
        assertTextCopiesMatch(spriteRest, vectorRest, "at rest")
    }

    @Test
    fun `a dimmed copy at scale -1 draws mirrored on both paths`() {
        // A right triangle in the top-left corner of its frame. Scale -1 about the centre mirrors it on
        // both axes, so the copy is the triangle in the bottom-right corner.
        fun node(count: Int) = NodeSpec(
            id = "flip",
            frame = FrameSpec(20.0, 40.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Path("M0 0 L100 0 L0 100 Z"), fill = Fill.Solid("#FFFFFF")),
            repeat = repeat(count).copy(
                scale = RepeatRamp(-1.0, -1.0),
                opacity = RepeatRamp(0.5, 0.5),
            ),
        )
        // The reference: the mirrored triangle drawn directly where copy 1 lands, at the same opacity.
        val reference = DocumentStageHarness(
            doc(
                NodeSpec(
                    id = "mirrored",
                    frame = FrameSpec(20.0 + STEP, 40.0, 100.0, 100.0),
                    opacity = 0.5,
                    shape = ShapePayload(geometry = ShapeGeometry.Path("M100 100 L0 100 L100 0 Z"), fill = Fill.Solid("#FFFFFF")),
                ),
            ),
        ).use { it.settle(4) }
        val vector = DocumentStageHarness(doc(node(1))).use { it.settle(4) }
        val before = RepeatSpriteStats.rasters
        val sprite = DocumentStageHarness(doc(node(48))).use { it.settle(4) }
        assertTrue(RepeatSpriteStats.rasters > before, "48 copies draw from the bitmap")

        // Copy 1's frame spans x 500..600, y 40..140. The mirrored triangle fills its bottom-right half.
        for ((frame, what) in listOf(vector to "vector", sprite to "bitmap")) {
            val dim = frame.pixelRgba(580, 120)[0]
            assertTrue(dim in 100..156, "$what: the mirrored corner is drawn at half opacity, got $dim")
            assertEquals(0, frame.pixelRgba(520, 60)[0], "$what: the unmirrored corner stays empty")
        }
        assertEquals(0, differingCopyPixels(vector, reference), "the vector copy matches the mirrored reference pixel by pixel")
        val edges = differingCopyPixels(sprite, reference)
        assertTrue(edges <= 300, "the bitmap copy matches the mirrored reference except along the diagonal edge: $edges pixels")
        val block = maxBlockDelta(sprite, reference)
        assertTrue(block <= 12, "the bitmap copy matches the mirrored reference: an 8x8 block differs by $block")
    }

    @Test
    fun `a copy at scale 0 draws nothing and does not throw`() {
        fun node(count: Int) = NodeSpec(
            id = "point",
            frame = FrameSpec(20.0, 40.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Path("M0 0 L100 0 L100 100 L0 100 Z"), fill = Fill.Solid("#FFFFFF")),
            repeat = repeat(count).copy(scale = RepeatRamp(0.0, 0.0), opacity = RepeatRamp(0.5, 0.5)),
        )
        for (count in listOf(1, 48)) {
            val frame = DocumentStageHarness(doc(node(count))).use { it.settle(4) }
            assertEquals(0, ink(frame, frame.copyColumns), "$count copies: nothing is drawn")
            var lit = 0
            for (y in 0 until frame.height) for (x in frame.copyColumns) if (frame.pixelRgba(x, y)[0] > 0) lit++
            assertEquals(0, lit, "$count copies: not even a faint pixel")
            assertTrue(ink(frame, 20 until 120, 40 until 140) > 9_000, "$count copies: the original still draws")
        }
    }

    private companion object {
        const val STAGE_W = 950
        const val STAGE_H = 480
        const val STEP = 480.0
        const val BLOCK = 8

        /** Above Skia's 256-pixel limit for glyph masks, so glyphs draw as unhinted paths. */
        const val TEXT_SIZE = 300.0
        const val TEXT_STAGE_H = 800
        const val MAX_BLOCK_DELTA = 12
        const val MATCH_RADIUS = 4
        const val EXTENT_SLACK = 2
    }
}
