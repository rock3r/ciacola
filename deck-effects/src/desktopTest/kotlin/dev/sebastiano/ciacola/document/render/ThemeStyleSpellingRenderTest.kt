package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Code cards, tables and charts find a built-in text style in any letter case, as texts do. */
class ThemeStyleSpellingRenderTest {
    private fun resolver(vararg typography: Pair<String, TextStyleOverride>, fonts: Any? = null): DocumentColorResolver {
        val spec = DeckThemeSpec(preset = "stageDark", typography = mapOf(*typography))
        val deck = DeckDocument(id = "d", defaultTheme = "dark", themes = mapOf("dark" to spec), slides = listOf(SlideSpec(id = "s1")))
        return DocumentColorResolver(spec, resolveDeckTheme(deck, "dark"), fontResolverHandle = fonts)
    }

    private fun codeStyle(resolver: DocumentColorResolver, fit: String?) =
        resolveDocumentCodeTextStyle(resolver.baseTheme, resolver, fit, Density(density = 2f, fontScale = 1f))

    @Test
    fun `a code card uses the size of its style`() {
        val code = TextStyleOverride(size = 30.0)
        val compact = TextStyleOverride(size = 24.0)
        for (resolver in listOf(resolver("Code" to code, "CodeCompact" to compact), resolver("code" to code, "codeCompact" to compact))) {
            assertEquals(15.sp, codeStyle(resolver, fit = null).fontSize)
            assertEquals(12.sp, codeStyle(resolver, fit = "compact").fontSize)
        }
    }

    @Test
    fun `a table and a chart use the font of Body`() {
        val fonts = MagicTextV2TestSupport.createBundledFontResolver()
        val body = TextStyleOverride(font = "JetBrainsMono")
        val plain = TextStyle(fontSize = 20.sp)
        val usual = resolver("body" to body, fonts = fonts).inBodyRoleFont(plain)
        assertNotEquals(plain.fontFamily, usual.fontFamily)
        assertEquals(usual.fontFamily, resolver("Body" to body, fonts = fonts).inBodyRoleFont(plain).fontFamily)
    }
}
