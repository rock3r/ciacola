package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.TextInk
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Paint

/** Letters that fall as physics bodies must look like the text they come from. */
class PhysicsGlyphSyntheticStyleTest {

    private val density = Density(2f)
    private val resolver = MagicTextV2TestSupport.createBundledFontResolver()

    private fun layout(family: String, style: TextStyle): TextLayoutResult {
        // The family is set directly: the resolver would clamp the weight to the faces it has.
        val fontFamily = assertNotNull(resolver.resolveFamily(family)).fontFamily
        return MagicTextV2TestSupport.createMeasurer(density)
            .measure(TEXT, style.copy(color = Color.White, fontSize = 64.sp, fontFamily = fontFamily))
    }

    private fun ink(layout: TextLayoutResult, block: DrawScope.() -> Unit): TextInk {
        val w = layout.size.width + 2 * PAD
        val h = layout.size.height + 2 * PAD
        val rgba = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
            drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
            block()
        }
        return TextInk.of(rgba, w, h)
    }

    private fun restInk(layout: TextLayoutResult): TextInk = ink(layout) { drawText(layout) }

    private fun outlineInk(layout: TextLayoutResult): TextInk {
        val outline = assertNotNull(glyphOutline(layout, TEXT.indices, resolver))
        return Paint().use { paint ->
            paint.isAntiAlias = true
            paint.color = -1
            ink(layout) { drawIntoCanvas { it.nativeCanvas.drawPath(outline, paint) } }
        }
    }

    @Test
    fun syntheticItalicKeepsItsSlant() {
        val layout = layout("Inter", TextStyle(fontStyle = FontStyle.Italic))
        val rest = restInk(layout).slant
        assertTrue(rest > 0.15, "Inter italic must be a synthetic slant at rest: $rest")
        val outline = outlineInk(layout).slant
        assertTrue(abs(outline - rest) <= MAX_SLANT_GAP, "the outline has slant $outline, the text $rest")
    }

    @Test
    fun realItalicIsNotSlantedTwice() {
        val layout = layout("HankenGrotesk", TextStyle(fontStyle = FontStyle.Italic))
        val rest = restInk(layout).slant
        val outline = outlineInk(layout).slant
        assertTrue(abs(outline - rest) <= MAX_SLANT_GAP, "the outline has slant $outline, the text $rest")
    }

    @Test
    fun syntheticBoldIsHeavierThanTheHeaviestFace() {
        // The resolver's heaviest Inter is 700, so the text at 900 is that face with a synthetic bold.
        val synthetic = outlineInk(layout("Inter", TextStyle(fontWeight = FontWeight.Black))).sum
        val face = outlineInk(layout("Inter", TextStyle(fontWeight = FontWeight.Bold))).sum
        assertTrue(synthetic > face * 1.05, "ink $synthetic at weight 900, $face at 700")
    }

    private companion object {
        const val TEXT = "lllll"
        const val PAD = 64
        const val MAX_SLANT_GAP = 0.03
    }
}
