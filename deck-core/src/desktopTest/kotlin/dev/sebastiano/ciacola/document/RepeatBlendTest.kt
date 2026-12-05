package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [RepeaterMath.blend]: the copies a Magic Move draws between two slides' repeats. */
class RepeatBlendTest {

    private fun line(count: Int, step: Double, opacity: RepeatRamp? = null, colors: RepeatColorRamp? = null) =
        RepeaterMath.layout(RepeatSpec(count = count, step = Vec2(step, 0.0), opacity = opacity, colors = colors), 100f, 50f)

    @Test
    fun `the ends of the move are the two slides' own copies`() {
        val from = line(3, 10.0)
        val to = line(5, 20.0)
        assertSame(from, RepeaterMath.blend(from, to, 0f))
        assertSame(to, RepeaterMath.blend(from, to, 1f))
        assertSame(to, RepeaterMath.blend(from, to, 1.5f))
    }

    @Test
    fun `paired copies move halfway and keep the farthest-first order`() {
        val mid = RepeaterMath.blend(line(3, 10.0), line(3, 20.0), 0.5f)
        assertEquals(listOf(45f, 30f, 15f), mid.map { it.dx })
        assertTrue(mid.all { it.alpha == 1f })
    }

    @Test
    fun `copies only the larger count has fade where they stand`() {
        // From 2 copies to 4: copies 3 and 4 fade in at their own places; 1 and 2 move.
        val grow = RepeaterMath.blend(line(2, 10.0), line(4, 20.0), 0.25f)
        assertEquals(4, grow.size)
        assertEquals(listOf(80f, 60f), grow.take(2).map { it.dx })
        assertEquals(listOf(0.25f, 0.25f), grow.take(2).map { it.alpha })
        assertEquals(listOf(25f, 12.5f), grow.drop(2).map { it.dx })
        assertEquals(listOf(1f, 1f), grow.drop(2).map { it.alpha })

        // From 4 copies to 2: copies 3 and 4 fade out.
        val shrink = RepeaterMath.blend(line(4, 20.0), line(2, 10.0), 0.25f)
        assertEquals(listOf(80f, 60f), shrink.take(2).map { it.dx })
        assertEquals(listOf(0.75f, 0.75f), shrink.take(2).map { it.alpha })
    }

    @Test
    fun `a side without a repeat fades every copy of the other side`() {
        val copies = line(3, 10.0)
        val out = RepeaterMath.blend(copies, emptyList(), 0.4f)
        assertEquals(copies.map { it.dx }, out.map { it.dx })
        assertTrue(out.all { abs(it.alpha - 0.6f) < 1e-5f })
        val `in` = RepeaterMath.blend(emptyList(), copies, 0.4f)
        assertTrue(`in`.all { abs(it.alpha - 0.4f) < 1e-5f })
        assertTrue(RepeaterMath.blend(emptyList(), emptyList(), 0.5f).isEmpty())
    }

    @Test
    fun `ramps blend between the two specs and a tint switches at halfway`() {
        val faded = line(2, 10.0, opacity = RepeatRamp(from = 1.0, to = 0.0))
        val solid = line(2, 10.0)
        // Farthest copy: alpha 0 on one side, 1 on the other.
        assertEquals(0.5f, RepeaterMath.blend(faded, solid, 0.5f).first().alpha, 1e-5f)

        val tinted = line(2, 10.0, colors = RepeatColorRamp("#000000", "#FFFFFF"))
        assertEquals(1f, RepeaterMath.blend(tinted, solid, 0.4f).first().colorT, 1e-5f)
        assertTrue(RepeaterMath.blend(tinted, solid, 0.6f).first().colorT.isNaN())
    }

    @Test
    fun `a grid and a line pair copies by nearness`() {
        val grid = RepeaterMath.layout(RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 1, spacing = Vec2(40.0, 0.0)), 10f, 10f)
        val out = RepeaterMath.blend(grid, line(2, 10.0), 0.5f)
        assertEquals(2, out.size)
        // The grid's cells (-40, then +40) meet the line's copies (20, then 10) halfway.
        assertEquals(listOf(-10f, 25f), out.map { it.dx })
    }

    private fun abs(x: Float) = kotlin.math.abs(x)
}
