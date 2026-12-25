package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test

class DefaultFontRenderTest {
    private val frame = FrameSpec(x = 20.0, y = 20.0, w = 360.0, h = 200.0)

    private fun deck(node: NodeSpec, fonts: List<DeckFontDeclaration> = emptyList(), codeFont: String? = null) = DeckDocument(
        id = "default-font",
        title = "Default font",
        stage = compactStage(),
        fonts = fonts,
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = if (codeFont == null) emptyMap() else mapOf("code" to TextStyleOverride(font = codeFont)),
            ),
        ),
        slides = listOf(SlideSpec(id = "s1", title = "S1", nodes = listOf(node))),
    )

    private fun text(font: String?) =
        NodeSpec(id = "t", frame = frame, text = TextPayload(value = RichTextValue.Plain("Ragged 147"), style = "heading", font = font))

    private fun DeckDocument.render(): RenderedFrame =
        DocumentStageHarness(this).use { it.settle() }

    @Test
    fun textWithoutAFontIsDrawnInInter() {
        assertFramesEqual(deck(text("Inter"), BundledFontCatalog.Inter).render(), deck(text(null)).render())
    }

    @Test
    fun codeWithoutAFontIsDrawnInJetBrainsMono() {
        val code = NodeSpec(id = "c", frame = frame, code = CodePayload(value = "val a = 10", language = "kotlin"))
        assertFramesEqual(
            deck(code, BundledFontCatalog.JetBrainsMono, codeFont = "JetBrains Mono").render(),
            deck(code).render(),
        )
    }
}
