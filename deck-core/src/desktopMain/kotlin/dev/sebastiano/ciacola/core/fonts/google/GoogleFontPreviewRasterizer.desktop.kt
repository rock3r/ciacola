package dev.sebastiano.ciacola.core.fonts.google

import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.skia.Color
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.jetbrains.skia.TextLine
import org.jetbrains.skia.Typeface

/**
 * Draws a preview text in a font straight with Skia, into a white alpha-mask PNG.
 *
 * The font never goes through Compose: no `PlatformFont`, no `FontFamily` and no entry in Compose's
 * typeface caches. The Skia [Typeface] lives only for one call and is closed before it returns.
 *
 * The PNG is white text on a transparent background, drawn at [SCALE] times its size in dp. A
 * caller tints it with any colour, so one file serves the dark and the light theme, and it stays
 * crisp on a HiDPI screen.
 */
object GoogleFontPreviewRasterizer {
    /** The pixel density of the PNG: [SCALE] pixels for each dp. */
    const val SCALE: Float = 2f

    /** The text size of a preview, in dp. */
    const val FONT_SIZE_DP: Float = 15f

    /** The widest preview, in dp. A longer text is cut at this width. */
    const val MAX_WIDTH_DP: Float = 320f

    /** The tallest preview, as a multiple of [FONT_SIZE_DP], for fonts with very tall metrics. */
    private const val MAX_HEIGHT_FACTOR: Float = 2.2f

    /**
     * The PNG bytes of [text] drawn in the font [fontBytes], or `null` when Skia cannot read the
     * font or the font has no glyph for one of the visible characters of [text]. A preview with a
     * missing glyph would show empty boxes, so the caller shows plain text instead.
     *
     * [onTypeface] receives the temporary typeface, for tests that check it is closed afterwards.
     */
    fun rasterize(fontBytes: ByteArray, text: String, onTypeface: (Typeface) -> Unit = {}): ByteArray? {
        if (fontBytes.isEmpty() || text.isBlank()) return null
        Data.makeFromBytes(fontBytes).use { data ->
            val typeface = FontMgr.default.makeFromData(data) ?: return null
            try {
                onTypeface(typeface)
                if (!hasAllGlyphs(typeface, text)) return null
                return draw(typeface, text)
            } finally {
                typeface.close()
            }
        }
    }

    private fun hasAllGlyphs(typeface: Typeface, text: String): Boolean {
        val visible = text.codePoints().filter { !Character.isWhitespace(it) && !Character.isISOControl(it) }.toArray()
        if (visible.isEmpty()) return false
        return typeface.getUTF32Glyphs(visible).none { it.toInt() == 0 }
    }

    private fun draw(typeface: Typeface, text: String): ByteArray? =
        Font(typeface, FONT_SIZE_DP * SCALE).use { font ->
            font.edging = FontEdging.ANTI_ALIAS
            font.hinting = FontHinting.SLIGHT
            font.isSubpixel = true
            TextLine.make(text, font).use { line ->
                val metrics = font.metrics
                val ascent = -metrics.ascent
                val fullHeight = ascent + metrics.descent
                val maxHeight = FONT_SIZE_DP * SCALE * MAX_HEIGHT_FACTOR
                val fit = if (fullHeight > maxHeight) maxHeight / fullHeight else 1f
                val height = ceil(fullHeight * fit).toInt().coerceAtLeast(1)
                val baseline = ascent * fit
                val width = ceil(line.width).toInt().coerceIn(1, (MAX_WIDTH_DP * SCALE).roundToInt())
                Surface.makeRasterN32Premul(width, height).use { surface ->
                    val canvas = surface.canvas
                    canvas.clear(Color.TRANSPARENT)
                    Paint().use { paint ->
                        paint.color = Color.WHITE
                        paint.isAntiAlias = true
                        canvas.drawTextLine(line, 0f, baseline, paint)
                    }
                    surface.makeImageSnapshot().use { image ->
                        image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
                    }
                }
            }
        }
}
