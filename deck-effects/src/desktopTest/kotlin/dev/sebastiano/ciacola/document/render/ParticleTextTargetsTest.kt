package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class ParticleTextTargetsTest {

    private fun layout(text: String): TextLayoutResult {
        // Register the Compose text stack here: the test must not depend on another class running first.
        MagicTextV2TestSupport.ensureComposeRegistered()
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

    @Test
    fun slideOriginsAddUpThroughContainers() {
        val word = NodeSpec(id = "word", frame = FrameSpec(x = 50.0, y = 10.0))
        val box = NodeSpec(id = "box", frame = FrameSpec(x = 300.0, y = 40.0), stack = ContainerPayload(children = listOf(word), padding = PaddingSpec(left = 8.0, top = 4.0)))
        val nodes = listOf(box, NodeSpec(id = "sys", frame = FrameSpec(x = 20.0, y = 5.0)))
        kotlin.test.assertEquals(358.0 to 54.0, slideOrigin(nodes, "word"))
        kotlin.test.assertEquals(20.0 to 5.0, slideOrigin(nodes, "sys"))
        kotlin.test.assertEquals(null, slideOrigin(nodes, "missing"))
    }

    @Test
    fun centredTextIsSampledWhereItIsDrawn() {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        val style = TextStyle(fontSize = 60.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        val layout = measurer.measure(
            "Hi",
            style,
            constraints = androidx.compose.ui.unit.Constraints(minWidth = 1000, maxWidth = 1000),
        )
        val xs = sampleGlyphs(layout, spacing = 3f, dx = 0f, dy = 0f).filterIndexed { i, _ -> i % 2 == 0 }
        assertTrue(xs.isNotEmpty())
        // Centred in a 1000-wide frame, not packed at the left edge.
        assertTrue(xs.minOrNull()!! > 400f && xs.maxOrNull()!! < 600f, "x from ${xs.minOrNull()} to ${xs.maxOrNull()}")
    }

    @Test
    fun runBackgroundsAndDecorationsAreNotSampled() {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        val text = androidx.compose.ui.text.buildAnnotatedString {
            pushStyle(
                androidx.compose.ui.text.SpanStyle(
                    background = androidx.compose.ui.graphics.Color.Yellow,
                    textDecoration = androidx.compose.ui.text.style.TextDecoration.combine(
                        listOf(androidx.compose.ui.text.style.TextDecoration.Underline, androidx.compose.ui.text.style.TextDecoration.LineThrough),
                    ),
                ),
            )
            append("O  O")
            pop()
        }
        val highlighted = measurer.measure(text, TextStyle(fontSize = 120.sp))
        val plain = layout("O  O")
        assertContentEquals(sampleGlyphs(plain, 3f, 0f, 0f), sampleGlyphs(highlighted, 3f, 0f, 0f))
    }
}
