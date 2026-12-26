package dev.sebastiano.ciacola.studio

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.render.DocumentColorResolver
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.document.render.measureDocumentTextLayoutForAudit
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** [DocumentThemeResolver.resolveTextStyle] gives the style that the stage draws a text with, for each style name and for none. */
class ResolvedTextStyleMatchesStageTest {

    /** Rendering a scene registers the Compose text engine, so the test does not depend on another class running first. */
    @OptIn(ExperimentalComposeUiApi::class)
    @BeforeTest
    fun registerTextEngine() = OffscreenSceneThread.invokeAndWait {
        val scene = ImageComposeScene(width = 1, height = 1, density = Density(1f)) {}
        try {
            scene.render(0L)
        } finally {
            scene.close()
        }
        Unit
    }

    private val density = Density(DocumentRenderConfig().baseDensity)
    private val measurer by lazy { TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr) }

    private val fonts by lazy { DeckFontResolver(listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.NanumPenScript)) }

    /** Every role, no style, the other names that the preset knows, and names that it does not know. */
    private val styles: List<String?> = DOCUMENT_TYPOGRAPHY_ROLES + listOf(null, "headline", "subtitle", "label", "TITLE", "quote", "codeFoo")

    private val strong = TextStyleOverride(
        font = "Fredoka", size = 34.0, weight = 650, italic = true, color = "#FF0000", lineHeight = 70.0, tracking = 5.0, align = "center",
    )

    private val typographies: Map<String, Map<String, TextStyleOverride>> = mapOf(
        "no values" to emptyMap(),
        "body only" to mapOf("body" to strong),
        "code only" to mapOf("code" to strong),
        "a name that the preset does not know" to mapOf("quote" to strong, "body" to strong.copy(font = "Nanum Pen Script", size = 90.0)),
        "every role" to DOCUMENT_TYPOGRAPHY_ROLES.withIndex().associate { (i, role) ->
            role to strong.copy(font = if (i % 2 == 0) "Fredoka" else "Nanum Pen Script", size = 40.0 + i * 2, weight = 300 + i * 10, color = "#0000" + (16 + i).toString(16))
        },
    )

    private fun drawn(style: String?, theme: DeckThemeSpec, fonts: DeckFontResolver?): TextStyle {
        val document = DeckDocument(id = "styles", defaultTheme = "main", themes = mapOf("main" to theme))
        val deckTheme = resolveDeckTheme(document)
        return measureDocumentTextLayoutForAudit(
            payload = TextPayload(value = RichTextValue.Plain("Words"), style = style),
            document = document,
            theme = deckTheme,
            colorResolver = DocumentColorResolver(themeSpec = theme, baseTheme = deckTheme),
            fontResolver = fonts,
            density = density,
            measurer = measurer,
            maxWidthPx = 1600,
        ).layoutInput.style
    }

    private fun forEachCase(check: (style: String?, theme: DeckThemeSpec, case: String) -> Unit) {
        for (preset in listOf("stageDark", "keynoteLight")) {
            for ((name, typography) in typographies) {
                for (style in styles) check(style, DeckThemeSpec(preset = preset, typography = typography), "style $style, theme with $name, $preset")
            }
        }
    }

    @Test
    fun `the values are those that the stage draws`() = forEachCase { style, theme, case ->
        val resolved = DocumentThemeResolver.resolveTextStyle(style, theme)
        val stage = drawn(style, theme, fonts = null)
        fun units(sp: Float) = sp * density.density
        assertEquals(resolved.size, units(stage.fontSize.value).toDouble(), 0.01, "size: $case")
        assertEquals(resolved.lineHeight, units(stage.lineHeight.value).toDouble(), 0.01, "line height: $case")
        val tracking = if (stage.letterSpacing.isSp) units(stage.letterSpacing.value).toDouble() else 0.0
        assertEquals(resolved.tracking, tracking, 0.01, "tracking: $case")
        assertEquals(resolved.weight, stage.fontWeight?.weight, "weight: $case")
        assertEquals(resolved.italic, stage.fontStyle == FontStyle.Italic, "italic: $case")
        assertEquals(resolved.align, if (stage.textAlign == TextAlign.Center) "center" else "start", "alignment: $case")
        val deckTheme = resolveDeckTheme(DeckDocument(id = "styles", defaultTheme = "main", themes = mapOf("main" to theme)))
        val color: Color = DocumentColorResolver(themeSpec = theme, baseTheme = deckTheme).resolve(resolved.color ?: "ink", deckTheme.colors.foreground)
        assertEquals(color, stage.color, "colour: $case")
    }

    @Test
    fun `the font is the one that the stage draws`() = forEachCase { style, theme, case ->
        val expected = when (val font = DocumentThemeResolver.resolveTextStyle(style, theme).font) {
            DefaultDeckFonts.SANS_NAME -> DefaultDeckFonts.sans
            DefaultDeckFonts.MONO_NAME -> DefaultDeckFonts.mono
            else -> fonts.resolveFamily(font)?.fontFamily
        }
        assertEquals(expected, drawn(style, theme, fonts).fontFamily, "font: $case")
    }
}
