package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** A font pairing changes the fonts of the theme roles, and keeps the weights and the axes that still count. */
class PairingKeepsRoleStyleTest {

    private val bitter = listOf(
        DeckFontDeclaration(family = "Bitter", src = "fonts/bitter/Bitter[wght].ttf", variable = true),
        DeckFontDeclaration(family = "Bitter", src = "fonts/bitter/Bitter-Italic[wght].ttf", variable = true, italic = true),
    )
    private val fonts = BundledFontCatalog.Inter + BundledFontCatalog.JetBrainsMono + BundledFontCatalog.Roboto

    private fun apply(
        typography: Map<String, TextStyleOverride>,
        roles: Map<FontRole, String>,
        declarations: Map<String, List<DeckFontDeclaration>> = emptyMap(),
        nodes: List<NodeSpec> = emptyList(),
    ): Map<String, TextStyleOverride> {
        val deck = DeckDocument(
            id = "talk",
            defaultTheme = "main",
            themes = mapOf("main" to DeckThemeSpec(typography = typography)),
            fonts = fonts,
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
        )
        return GoogleFontDeckEdit.apply(deck, declarations, roles).themes.getValue("main").typography
    }

    @Test
    fun `a title keeps its weight when the pairing gives it a static font`() {
        val title = TextStyleOverride(font = "Roboto", size = 90.0, axes = mapOf("wght" to 649.6, "wdth" to 80.0))
        val after = apply(mapOf("title" to title), mapOf(FontRole.Display to "Inter"))
        assertEquals(TextStyleOverride(font = "Inter", size = 90.0, weight = 650), after["title"])
    }

    @Test
    fun `a downloaded variable font keeps the axes that it has too`() {
        val title = TextStyleOverride(font = "Roboto", axes = mapOf("wght" to 650.0, "wdth" to 80.0))
        val after = apply(mapOf("title" to title), mapOf(FontRole.Display to "Bitter"), mapOf("Bitter" to bitter))
        assertEquals(TextStyleOverride(font = "Bitter", axes = mapOf("wght" to 650.0)), after["title"])
    }

    @Test
    fun `an axis from before a static font does not win over the weight of the role`() {
        val title = TextStyleOverride(font = "Inter", weight = 300, axes = mapOf("wght" to 800.0))
        assertEquals(TextStyleOverride(font = "Roboto", weight = 300), apply(mapOf("title" to title), mapOf(FontRole.Display to "Roboto"))["title"])
    }

    @Test
    fun `Code Compact follows Code after a pairing`() {
        val before = mapOf(
            "code" to TextStyleOverride(font = "Roboto", weight = 500),
            "codeCompact" to TextStyleOverride(font = "Inter", size = 30.0),
        )
        val after = apply(before, mapOf(FontRole.Code to "JetBrains Mono"))
        assertEquals("JetBrains Mono", after["code"]?.font)
        assertEquals("JetBrains Mono", after["codeEmphasis"]?.font)
        assertEquals(TextStyleOverride(size = 30.0), after["codeCompact"], "its size stays, and its font comes from Code")
        assertFalse("codeCompact" in apply(emptyMap(), mapOf(FontRole.Code to "JetBrains Mono")), "nothing to store")
    }

    @Test
    fun `the axes of Code Compact fit the new font of Code`() {
        val before = mapOf(
            "code" to TextStyleOverride(font = "Roboto", axes = mapOf("wdth" to 80.0)),
            "codeCompact" to TextStyleOverride(axes = mapOf("wght" to 350.0)),
        )
        val after = apply(before, mapOf(FontRole.Code to "JetBrains Mono"))
        assertEquals(TextStyleOverride(font = "JetBrains Mono"), after["code"])
        assertEquals(TextStyleOverride(weight = 350), after["codeCompact"])
    }

    /** Only a code card takes the font of Code. A text in this style would go back to the theme's default font. */
    @Test
    fun `Code Compact gets the font itself when a text uses its style`() {
        val plain = NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("x"), style = "codeCompact"))
        val later = plain.copy(
            text = TextPayload(value = RichTextValue.Plain("x"), style = "body"),
            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("style", "codeCompact") } })),
        )
        for (node in listOf(plain, later)) {
            val after = apply(emptyMap(), mapOf(FontRole.Code to "JetBrains Mono"), nodes = listOf(node))
            assertEquals("JetBrains Mono", after["codeCompact"]?.font)
        }
    }
}
