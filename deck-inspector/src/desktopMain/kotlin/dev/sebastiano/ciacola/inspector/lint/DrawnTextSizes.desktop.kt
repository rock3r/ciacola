package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.math.round

/** The font sizes of a text as the stage draws them: the [largest] one, and the one that [most] of its letters have. */
internal data class DrawnTextSizes(val largest: Double, val most: Double)

/**
 * The sizes that the words of this text are drawn in, with their own sizes and with the scale of the element
 * and its containers. Words in a transparent color do not count. `null` when no letter shows.
 */
internal fun LaidOutNode.drawnTextSizes(slide: SlideSpec, document: DeckDocument, themeSpec: DeckThemeSpec): DrawnTextSizes? {
    val text = node.text ?: return null
    val scale = drawnTextScale()
    val ownSize = text.size ?: DocumentThemeResolver.resolveTextStyle(text.style, themeSpec).size
    // The scale of a turned text is not exact in binary.
    fun drawn(size: Double) = round(size * scale * 1000.0) / 1000.0

    val letters = HashMap<Double, Int>()
    fun count(part: String, size: Double) {
        val shown = part.count { !it.isWhitespace() }
        if (shown > 0 && size > 0.0) letters.merge(size, shown, Int::plus)
    }
    when (val value = text.value) {
        is RichTextValue.Plain -> count(value.text, drawn(ownSize))
        is RichTextValue.Runs ->
            DocumentDeckLintLayout.drawnTextColors(text, Color.White, slide, document, themeSpec)
                .flatMap { it.runs }
                .forEach { index -> value.runs[index].let { count(it.text, drawn(it.size ?: ownSize)) } }
    }
    val most = letters.entries.maxWithOrNull(compareBy({ it.value }, { it.key })) ?: return null
    return DrawnTextSizes(largest = letters.keys.max(), most = most.key)
}
