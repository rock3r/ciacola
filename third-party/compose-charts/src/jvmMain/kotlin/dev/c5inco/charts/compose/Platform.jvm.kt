package dev.c5inco.charts.compose

import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.Font
import kotlin.math.min

/**
 * The Skia counterpart of Android's `Paint.getTextBounds`, on the typeface Compose resolved. Skia's
 * `Font` has no fallback: text with a glyph that typeface lacks is drawn by a fallback font this
 * cannot see, so it measures as the whole line box, which keeps such labels from overlapping.
 */
internal actual fun InkMeter(): InkMeter {
    val font = Font()
    return InkMeter { text, style, layout ->
        val box = layout.size.height.toFloat()
        if (text.isEmpty() || box <= 0f) return@InkMeter box
        val input = layout.layoutInput
        val resolved = resolveDefaults(style, input.layoutDirection)
        val loaded = input.fontFamilyResolver.resolve(
            resolved.fontFamily,
            resolved.fontWeight ?: FontWeight.Normal,
            resolved.fontStyle ?: FontStyle.Normal,
            resolved.fontSynthesis ?: FontSynthesis.All,
        ).value as? FontLoadResult
        font.setTypeface(loaded?.typeface)
        font.size = with(input.density) { if (resolved.fontSize.isSp) resolved.fontSize.toPx() else 14.sp.toPx() }
        if (font.getStringGlyphs(text).any { it == 0.toShort() }) return@InkMeter box
        val ink = font.measureText(text).height
        if (ink > 0f) min(ink, box) else box
    }
}

internal actual fun beginTraceSection(name: String) {}

internal actual fun endTraceSection() {}

internal actual fun strokeOutline(path: Path, stroke: Stroke, out: Path): Boolean = false

internal actual val outlinesDenseLines: Boolean = false

// Skia on desktop paints an offscreen layer again on every draw: it would only add a pass.
internal actual val layerCachesPixels: Boolean = false
