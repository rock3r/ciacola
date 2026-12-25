package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.SpanStyle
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
import dev.sebastiano.ciacola.text.v2.StyledTextV2
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.DeckThemes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Static `axes` flow from theme typography roles through text nodes into inline runs when the
 * document text bridge builds MagicText v2 styled text.
 */
class DocumentTextAxesBridgeTest {

    private val resolver: DeckFontResolver by lazy {
        val fontsDir = File(assertNotNull(bundledFontsDirPath(), "bundled fonts dir"))
        DeckFontResolver(
            declarations = listOf(BundledFontCatalog.Fredoka),
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    @Test
    fun roleNodeAndRunAxesMergePerTagAndClamp() {
        val theme = DeckThemes.stageDark()
        val themeSpec = DeckThemeSpec(
            typography = mapOf("body" to TextStyleOverride(font = "Fredoka", axes = mapOf("wdth" to 90.0, "wght" to 450.0))),
        )
        val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, slidePaletteSpec = null)
        val payload = TextPayload(
            value = RichTextValue.Runs(
                listOf(
                    TextRun(text = "inherits "),
                    TextRun(text = "overrides", axes = mapOf("wdth" to 500.0)),
                ),
            ),
            style = "body",
            axes = mapOf("wdth" to 80.0),
        )
        val styled = buildStyledTextV2(
            payload = payload,
            theme = theme,
            themeTypography = themeSpec.typography,
            colorResolver = colorResolver,
            fontResolver = resolver,
            density = Density(1f),
            maxWidthPx = 1600,
            disableLigatures = false,
        )

        val paragraphFamily = assertNotNull(resolver.findResolvedFamily(styled.style.fontFamily))
        // Node wdth replaces the role's wdth; the role's wght is inherited.
        assertEquals(mapOf("wdth" to 80f, "wght" to 450f), paragraphFamily.faces.first().axisCoordinates)

        val spans = styled.text.spanStyles.sortedBy { it.start }
        val inheriting = spans.first { it.start == 0 }
        assertEquals(paragraphFamily, resolver.findResolvedFamily(inheriting.item.fontFamily))

        val overriding = spans.first { it.start == "inherits ".length }
        val runFamily = assertNotNull(resolver.findResolvedFamily(overriding.item.fontFamily))
        // Run wdth clamps to Fredoka's 125 maximum and keeps the inherited wght.
        assertEquals(mapOf("wdth" to 125f, "wght" to 450f), runFamily.faces.first().axisCoordinates)
    }

    @Test
    fun payloadWithoutAxesKeepsTheBaseFamily() {
        val theme = DeckThemes.stageDark()
        val colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = theme, slidePaletteSpec = null)
        val styled = buildStyledTextV2(
            payload = TextPayload(value = RichTextValue.Plain("No axes"), font = "Fredoka"),
            theme = theme,
            themeTypography = emptyMap(),
            colorResolver = colorResolver,
            fontResolver = resolver,
            density = Density(1f),
            maxWidthPx = 1600,
            disableLigatures = false,
        )
        assertEquals(resolver.resolveFamily("Fredoka")!!.fontFamily, styled.style.fontFamily)
    }

    private val regularAndBold = RichTextValue.Runs(listOf(TextRun(text = "regular "), TextRun(text = "bold", weight = 700)))

    private fun styled(
        payload: TextPayload,
        roleAxes: Map<String, Double> = emptyMap(),
        roleFont: String? = "Fredoka",
        theme: DeckTheme = DeckThemes.stageDark(),
    ): StyledTextV2 {
        val themeSpec = DeckThemeSpec(typography = mapOf("body" to TextStyleOverride(font = roleFont, weight = 400, axes = roleAxes)))
        return buildStyledTextV2(
            payload = payload.copy(style = "body"),
            theme = theme,
            themeTypography = themeSpec.typography,
            colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, slidePaletteSpec = null),
            fontResolver = resolver,
            density = Density(1f),
            maxWidthPx = 1600,
            disableLigatures = false,
        )
    }

    /** The `wght` and `wdth` coordinates of the face that draws the character at [offset]; `wdth` is `null` when not set. */
    private fun StyledTextV2.drawnAt(offset: Int): Pair<Float, Float?> {
        val span = text.spanStyles.filter { offset >= it.start && offset < it.end }
            .fold(style.toSpanStyle()) { merged: SpanStyle, range -> merged.merge(range.item) }
        val family = assertNotNull(resolver.findResolvedFamily(span.fontFamily))
        val weight = assertNotNull(span.fontWeight)
        val face = assertNotNull(family.resolveFace(weight))
        val wght = face.axisCoordinates["wght"] ?: face.weight.toFloat()
        assertEquals(wght, weight.weight.toFloat(), "the requested weight matches the face, so Skia adds no synthetic bold")
        return wght to face.axisCoordinates["wdth"]
    }

    private val boldOffset = "regular ".length

    @Test
    fun boldRunKeepsItsWeightUnderARoleWeightAxis() {
        val text = styled(TextPayload(value = regularAndBold), roleAxes = mapOf("wght" to 350.0, "wdth" to 90.0))
        assertEquals(350f to 90f, text.drawnAt(0), "text without a weight follows the axis")
        assertEquals(700f to 90f, text.drawnAt(boldOffset), "the bold run keeps its weight and inherits the width")
    }

    @Test
    fun boldRunKeepsItsWeightUnderANodeWeightAxis() {
        val text = styled(TextPayload(value = regularAndBold, axes = mapOf("wght" to 350.0)), roleAxes = mapOf("wdth" to 90.0))
        assertEquals(350f to 90f, text.drawnAt(0))
        assertEquals(700f to 90f, text.drawnAt(boldOffset))
    }

    @Test
    fun boldRunKeepsItsWeightWhenWghtIsTheOnlyInheritedAxis() {
        val text = styled(TextPayload(value = regularAndBold), roleAxes = mapOf("wght" to 350.0))
        assertEquals(350f to null, text.drawnAt(0))
        assertEquals(700f to null, text.drawnAt(boldOffset))
    }

    @Test
    fun boldRunKeepsItsWeightWhenTheThemePresetSuppliesTheFont() {
        val fredoka = assertNotNull(resolver.resolveFamily("Fredoka"))
        val theme = DeckThemes.stageDark().let { base ->
            base.copy(typography = base.typography.copy(body = base.typography.body.copy(fontFamily = fredoka.fontFamily)))
        }
        for (axes in listOf(mapOf("wght" to 350.0), mapOf("wght" to 350.0, "wdth" to 90.0))) {
            val text = styled(TextPayload(value = regularAndBold), roleAxes = axes, roleFont = null, theme = theme)
            assertEquals(350f to axes["wdth"]?.toFloat(), text.drawnAt(0))
            assertEquals(700f to axes["wdth"]?.toFloat(), text.drawnAt(boldOffset))
        }
    }

    @Test
    fun boldNodeKeepsItsWeightUnderARoleWeightAxis() {
        val roleAxes = mapOf("wght" to 350.0, "wdth" to 90.0)
        assertEquals(700f to 90f, styled(TextPayload(value = RichTextValue.Plain("bold"), weight = 700), roleAxes).drawnAt(0))
        assertEquals(350f to 90f, styled(TextPayload(value = RichTextValue.Plain("regular")), roleAxes).drawnAt(0))
        val runs = RichTextValue.Runs(listOf(TextRun(text = "node "), TextRun(text = "light", weight = 300)))
        val withRuns = styled(TextPayload(value = runs, weight = 700), roleAxes)
        assertEquals(700f to 90f, withRuns.drawnAt(0), "a run without a weight follows the node")
        assertEquals(300f to 90f, withRuns.drawnAt("node ".length))
    }

    @Test
    fun weightAxisWinsOverAWeightAtTheSameLevel() {
        val roleAxes = mapOf("wght" to 350.0)
        val node = TextPayload(value = RichTextValue.Plain("node"), weight = 700, axes = mapOf("wght" to 450.0))
        assertEquals(450f to null, styled(node, roleAxes).drawnAt(0))
        val run = TextRun(text = "run", weight = 700, axes = mapOf("wght" to 450.0))
        assertEquals(450f to null, styled(TextPayload(value = RichTextValue.Runs(listOf(run))), roleAxes).drawnAt(0))
    }
}
