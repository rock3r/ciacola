package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

class DocumentCodeSizeMeasurerTest {
    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private val document = DeckDocument(
        id = "code-size",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1")),
    )

    /** The width of each token rounds up to a whole pixel, so the last one could be cut off. */
    @Test
    fun `code that shrinks to the width of its frame fits with many tokens`() {
        val measurer = documentCodeSizeMeasurer(document, fontResolverHandle = null)
        val lines = listOf(
            "val answer = listOf(1, 2, 3)" to 800.0,
            "val a = b + c * (d - e) / f(g, h)" to 900.0,
            "fun main() { println(\"hello\") }" to 900.0,
            "a, b, c, d, e, f, g, h, i, j, k, l" to 908.0,
        )
        for ((line, frameWidth) in lines) {
            assertTrue(measurer.sizeAt(CodePayload(value = line), frameWidth).width > frameWidth, "at full size, '$line' is too wide")
            val shrunk = measurer.sizeAt(CodePayload(value = line, fit = "shrinkToWidth"), frameWidth).width
            assertTrue(shrunk <= frameWidth, "'$line' needs $shrunk of $frameWidth")
        }
    }
}
