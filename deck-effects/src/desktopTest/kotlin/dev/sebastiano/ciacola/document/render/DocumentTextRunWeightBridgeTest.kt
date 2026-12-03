package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.theme.DeckThemes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Runs without a `weight` inherit the resolved weight in the order role, then node, then run. */
class DocumentTextRunWeightBridgeTest {

    private val resolver: DeckFontResolver by lazy {
        val fontsDir = File(assertNotNull(bundledFontsDirPath(), "bundled fonts dir"))
        DeckFontResolver(
            declarations = listOf(BundledFontCatalog.Fredoka),
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    private val theme = DeckThemes.stageDark()
    private val themeSpec = DeckThemeSpec(
        typography = mapOf("heading" to TextStyleOverride(font = "Fredoka", weight = 600)),
    )

    private fun spanWeights(payload: TextPayload): List<FontWeight?> {
        val styled = buildStyledTextV2(
            payload = payload,
            theme = theme,
            themeTypography = themeSpec.typography,
            colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, slidePaletteSpec = null),
            fontResolver = resolver,
            density = Density(1f),
            maxWidthPx = 1600,
            disableLigatures = false,
        )
        return styled.text.spanStyles.sortedBy { it.start }.map { it.item.fontWeight ?: styled.style.fontWeight }
    }

    @Test
    fun runsWithoutWeightInheritTheRoleWeight() {
        val payload = TextPayload(
            value = RichTextValue.Runs(
                listOf(TextRun(text = "You "), TextRun(text = "may", italic = true), TextRun(text = " need the force")),
            ),
            style = "heading",
        )
        assertEquals(List(3) { FontWeight(600) }, spanWeights(payload))
    }

    @Test
    fun nodeWeightOverridesTheRoleForRunsWithoutWeight() {
        val payload = TextPayload(
            value = RichTextValue.Runs(listOf(TextRun(text = "Node "), TextRun(text = "weight"))),
            style = "heading",
            weight = 400,
        )
        assertEquals(List(2) { FontWeight(400) }, spanWeights(payload))
    }

    @Test
    fun explicitRunWeightStillWins() {
        val payload = TextPayload(
            value = RichTextValue.Runs(listOf(TextRun(text = "Inherit "), TextRun(text = "light", weight = 300))),
            style = "heading",
        )
        assertEquals(listOf(FontWeight(600), FontWeight(300)), spanWeights(payload))
    }
}
