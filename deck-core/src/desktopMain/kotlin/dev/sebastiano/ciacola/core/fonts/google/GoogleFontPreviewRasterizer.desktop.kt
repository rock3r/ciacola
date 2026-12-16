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
    internal const val MAX_HEIGHT_FACTOR: Float = 2.2f

    /** Empty pixels above and below the line, so anti-aliased edges are never cut. */
    private const val PAD_PX: Int = 1

    /**
     * The PNG bytes of [text] drawn in the font [fontBytes], or `null` when Skia cannot read the
     * font or the font has no glyph for one of the visible characters of [text]. A preview with a
     * missing glyph would show empty boxes, so the caller shows plain text instead.
     *
     * A font whose ascent and descent are taller than [maxHeightFactor] times the text size is
     * drawn smaller, so the whole line fits. A line wider than [MAX_WIDTH_DP] is cut at the right.
     *
     * [onTypeface] receives the temporary typeface, for tests that check it is closed afterwards.
     */
    fun rasterize(
        fontBytes: ByteArray,
        text: String,
        maxHeightFactor: Float = MAX_HEIGHT_FACTOR,
        onTypeface: (Typeface) -> Unit = {},
    ): ByteArray? {
        if (fontBytes.isEmpty() || text.isBlank()) return null
        Data.makeFromBytes(fontBytes).use { data ->
            val typeface = FontMgr.default.makeFromData(data) ?: return null
            try {
                onTypeface(typeface)
                if (!hasAllGlyphs(typeface, text)) return null
                return draw(typeface, text, maxHeightFactor)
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

    private fun draw(typeface: Typeface, text: String, maxHeightFactor: Float): ByteArray? =
        Font(typeface, FONT_SIZE_DP * SCALE).use { font ->
            font.edging = FontEdging.ANTI_ALIAS
            font.hinting = FontHinting.SLIGHT
            font.isSubpixel = true
            // A font with very tall metrics or ink is drawn at a smaller size, so the line, its
            // measurements and the surface all use the same size and nothing is cut at the top or
            // bottom. Hinted sizes round, so the height is measured again after each resize.
            val maxHeight = FONT_SIZE_DP * SCALE * maxHeightFactor
            repeat(4) {
                val height = contentHeight(font, text)
                if (height <= maxHeight) return@repeat
                font.size = font.size * (maxHeight - 0.5f).coerceAtLeast(1f) / height
            }
            TextLine.make(text, font).use { line ->
                val metrics = font.metrics
                Paint().use { paint ->
                    paint.color = Color.WHITE
                    paint.isAntiAlias = true
                    // The ink can reach past the advance (an italic overhang) or above and below
                    // the metrics (a tall accent), so the surface covers both.
                    val ink = font.measureText(text, paint)
                    val top = minOf(metrics.ascent, ink.top)
                    val bottom = maxOf(metrics.descent, ink.bottom)
                    val left = minOf(0f, ink.left)
                    val right = maxOf(line.width, ink.right)
                    val width = ceil(right - left).toInt().coerceIn(1, (MAX_WIDTH_DP * SCALE).roundToInt())
                    val height = ceil(bottom - top).toInt().coerceAtLeast(1) + 2 * PAD_PX
                    Surface.makeRasterN32Premul(width, height).use { surface ->
                        val canvas = surface.canvas
                        canvas.clear(Color.TRANSPARENT)
                        canvas.drawTextLine(line, -left, PAD_PX - top, paint)
                        surface.makeImageSnapshot().use { image ->
                            image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
                        }
                    }
                }
            }
        }

    /** The height that [text] needs in [font]: its ascent and descent, or its ink when that is taller. */
    private fun contentHeight(font: Font, text: String): Float {
        val metrics = font.metrics
        val ink = font.measureText(text)
        return ceil(maxOf(metrics.descent, ink.bottom) - minOf(metrics.ascent, ink.top))
    }
}
