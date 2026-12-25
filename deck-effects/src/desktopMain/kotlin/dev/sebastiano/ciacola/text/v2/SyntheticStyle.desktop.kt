package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle as SkiaFontStyle
import org.jetbrains.skia.Typeface as SkiaTypeface

/**
 * The synthetic italic slant and bold stroke that the paragraph renderer adds when the resolved
 * face has no face for the requested style or weight. Drawing paths that bypass the paragraph use
 * it so their glyphs keep the look of the text at rest.
 *
 * The rules match Skia's paragraph shaper: a skew of -1/4 when italic is requested from a face that
 * is not italic, and emboldening when the requested weight is at least 600 and at least 200 above
 * the face's own weight.
 *
 * Skia applies the skew around each glyph's baseline origin, so each glyph keeps its position.
 *
 * Decide it from the resting face, as the paragraph does. A clone of that face at an animated weight
 * reports its own weight, so asking the clone could turn the bold on or off in the middle of a move.
 */
internal class SyntheticStyle private constructor(val skewX: Float, val embolden: Boolean) {
    /** Sets the slant and bold on [font]. Both are always written, so a reused font is reset too. */
    fun applyTo(font: SkiaFont) {
        font.skewX = skewX
        font.isEmboldened = embolden
    }

    companion object {
        /** No slant and no bold: the glyphs as the face has them. */
        val None: SyntheticStyle = SyntheticStyle(skewX = 0f, embolden = false)

        internal const val ITALIC_SKEW_X = -0.25f
        private const val BOLD_MIN_WEIGHT = 600
        private const val BOLD_MIN_WEIGHT_GAP = 200

        /** The synthetic style for [weight] and [style] drawn from the resolved [face]. */
        fun of(face: SkiaTypeface, weight: FontWeight, style: FontStyle): SyntheticStyle =
            of(face.fontStyle, weight, style)

        /** The synthetic style for [weight] and [style] drawn from a face with [faceStyle]. */
        fun of(faceStyle: SkiaFontStyle, weight: FontWeight, style: FontStyle): SyntheticStyle {
            val italic = style == FontStyle.Italic && faceStyle.slant != FontSlant.ITALIC
            val bold = weight.weight >= BOLD_MIN_WEIGHT && weight.weight - faceStyle.weight.value >= BOLD_MIN_WEIGHT_GAP
            return SyntheticStyle(if (italic) ITALIC_SKEW_X else 0f, bold)
        }
    }
}
