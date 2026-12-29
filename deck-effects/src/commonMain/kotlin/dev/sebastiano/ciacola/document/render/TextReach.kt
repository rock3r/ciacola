package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.drawn
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.theme.DeckTypography
import kotlin.math.ceil
import kotlin.math.max

/**
 * Estimates how far text runs past its frame, without a layout. A layer that is a little too large only
 * costs some memory, and one that is too small cuts the text off, so every guess here is on the large side.
 *
 * [pxPerSp] turns the sizes of [typography] into stage pixels. [overrides] are the text styles of the deck's theme.
 */
internal data class TextReach(
    val typography: DeckTypography,
    val overrides: Map<String, TextStyleOverride>,
    val pxPerSp: Float,
) {
    /** How far the text of [node] reaches past the frame of [node]: too many lines, or lines that are very close. */
    fun pastFrame(node: NodeSpec): Float {
        val text = node.text ?: return 0f
        val tight = tightLinesPx(text)
        val height = node.layoutFrameHeight
        if (height == null || text.shrinksToFit) return tight
        return max(tight, (heightOf(node, text, node.frame?.w) - height).toFloat())
    }

    /** The height of the text of [node] in a container that leaves [room] for its width. 0 for other elements. */
    fun naturalHeight(node: NodeSpec, room: Double): Double =
        node.text?.let { heightOf(node, it, node.frame?.w ?: room) } ?: 0.0

    private fun heightOf(node: NodeSpec, text: TextPayload, width: Double?): Double {
        val size = largestSize(text)
        val padding = text.surface?.padding?.drawn()
        val wrapWidth = width?.takeUnless { node.isWidthlessTextBox }
            ?.let { (it - (padding?.left ?: 0.0) - (padding?.right ?: 0.0)).coerceAtLeast(size) }
        val tracking = max(0.0, text.tracking ?: override(text)?.tracking ?: 0.0)
        val lines = text.value.plainText.split('\n').sumOf { line ->
            val length = line.sumOf { (if (it.code >= FIRST_WIDE_CHAR) WIDE_LETTER_EM else LETTER_EM) * size + tracking }
            if (wrapWidth == null) 1.0 else ceil(length / wrapWidth).coerceAtLeast(1.0)
        }
        return lines * lineHeight(text, size) + (padding?.top ?: 0.0) + (padding?.bottom ?: 0.0)
    }

    /** What the letters of the first and the last line draw past lines that are lower than the letters. */
    private fun tightLinesPx(text: TextPayload): Float {
        val size = largestSize(text)
        val missing = size * LETTER_HEIGHT_EM - lineHeight(text, size)
        return if (missing > 0.0) missing.toFloat() else 0f
    }

    private fun override(text: TextPayload): TextStyleOverride? = overrides.forStyle(text.style)

    private fun largestSize(text: TextPayload): Double {
        val base = text.size ?: override(text)?.size ?: (typography.roleStyle(text.style).fontSize.value * pxPerSp).toDouble()
        val runs = (text.value as? RichTextValue.Runs)?.runs.orEmpty()
        return runs.maxOfOrNull { it.size ?: base }?.let { max(it, base) } ?: base
    }

    /** As `resolveEffectiveLineHeight` does it: a value below 6 counts font sizes. */
    private fun lineHeight(text: TextPayload, size: Double): Double {
        val authored = text.lineHeight ?: override(text)?.lineHeight?.takeIf { text.size == null }
        return when {
            authored == null -> size * FONT_LINE_EM
            authored < 6.0 -> authored * size
            else -> authored
        }
    }
}

internal val DocumentNodeRenderContext.textReach: TextReach
    get() = TextReach(theme.typography, colorResolver.themeSpec?.typography.orEmpty(), config.baseDensity * config.fontScale)

/** The width of a letter, with the space that wrapping leaves at the end of a line. */
private const val LETTER_EM = 0.7

/** The width of a letter of a script with square letters, such as Chinese or Japanese. */
private const val WIDE_LETTER_EM = 1.1

private const val FIRST_WIDE_CHAR = 0x2E80

/** The line height of a font with tall lines. */
private const val FONT_LINE_EM = 1.4

/** From the top of an accent on a capital letter to the bottom of a `g`. */
private const val LETTER_HEIGHT_EM = 1.2
