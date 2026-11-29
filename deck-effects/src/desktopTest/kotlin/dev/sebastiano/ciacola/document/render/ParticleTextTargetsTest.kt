package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class ParticleTextTargetsTest {

    private fun layout(text: String): TextLayoutResult {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        return measurer.measure(text, TextStyle(fontSize = 120.sp))
    }

    private fun FloatArray.points(): List<Pair<Float, Float>> = (indices step 2).map { this[it] to this[it + 1] }

    @Test
    fun goalPointsFormTheLettersNotTheLineBox() {
        val layout = layout("O  O")
        val points = sampleGlyphs(layout, spacing = 3f, dx = 0f, dy = 0f).points()
        assertTrue(points.isNotEmpty())
        val lineCells = (layout.size.width / 3) * (layout.size.height / 3)
        assertTrue(points.size < lineCells / 3, "${points.size} of $lineCells cells: sampled the line box")
        // The spaces between the letters stay empty.
        val gap = layout.getBoundingBox(1).left to layout.getBoundingBox(2).right
        assertTrue(points.none { (x, _) -> x > gap.first + 2f && x < gap.second - 2f }, "points in the spaces")
        // So does the counter of the first O.
        val o = layout.getBoundingBox(0)
        val cx = o.center.x
        val cy = o.center.y
        assertTrue(points.none { (x, y) -> kotlin.math.abs(x - cx) < 6f && kotlin.math.abs(y - cy) < 6f }, "points in the counter")
    }

    @Test
    fun goalPointsAreOffsetAndRepeatable() {
        val layout = layout("Hi")
        val a = sampleGlyphs(layout, spacing = 4f, dx = 10f, dy = 20f)
        val b = sampleGlyphs(layout, spacing = 4f, dx = 0f, dy = 0f)
        assertContentEquals(a, sampleGlyphs(layout, spacing = 4f, dx = 10f, dy = 20f))
        assertContentEquals(b.mapIndexed { i, v -> v + if (i % 2 == 0) 10f else 20f }.toFloatArray(), a)
    }
}
