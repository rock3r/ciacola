package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.text.magic.MagicTextDiff
import dev.bnorm.storyboard.text.magic.MorphBy
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.theme.DeckThemes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MagicText fixtures for morphs that only change style (#162, phase 2). A format edit made on the
 * stage keeps the text, so a build step that bolds one word must morph every word in place, and the
 * bolded word cross-fades its style.
 */
class StyleOnlyMorphFixtureTest {

    private val resolver: DeckFontResolver by lazy {
        val fontsDir = File(assertNotNull(bundledFontsDirPath(), "bundled fonts dir"))
        DeckFontResolver(
            declarations = listOf(BundledFontCatalog.Fredoka),
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    private val theme = DeckThemes.stageDark()
    private val themeSpec = DeckThemeSpec(typography = mapOf("heading" to TextStyleOverride(font = "Fredoka", weight = 400)))

    private fun styled(payload: TextPayload): AnnotatedString = buildStyledTextV2(
        payload = payload,
        theme = theme,
        themeTypography = themeSpec.typography,
        colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, slidePaletteSpec = null),
        fontResolver = resolver,
        density = Density(1f),
        maxWidthPx = 1600,
        disableLigatures = false,
    ).text

    private fun word(text: AnnotatedString, range: TextRange) = text.text.substring(range.start, range.end)

    @Test
    fun boldingOneWordInStyledTextKeepsEveryWordAndChangesTheStyleOfThatWordOnly() {
        val before = TextPayload(
            value = RichTextValue.Runs(listOf(TextRun(text = "You may need the "), TextRun(text = "force", italic = true))),
            style = "heading",
        )
        val after = RichTextFormatEdits.applyToRange(before, 4, 7, TextFormat.Bold(true))
        val from = styled(before)
        val to = styled(after)
        assertEquals(from.text, to.text, "a format edit keeps the text")
        assertTrue(to.spanStyles.any { it.item.fontWeight == FontWeight.Bold && word(to, TextRange(it.start, it.end)) == "may" })

        val plan = MagicTextDiff.plan(from, to, MorphBy.Word)
        assertTrue(plan.all { it.before != null && it.after != null }, "no word enters or exits: $plan")
        assertEquals(setOf("You", "may", "need", "the", "force"), plan.map { word(to, it.after!!) }.toSet())
        assertEquals(listOf("may"), plan.filter { it.styleChanged }.map { word(to, it.after!!) }, "only the bolded word changes style")
    }

    /**
     * The first format edit on plain text turns it into runs. Today the bridge gives every run its
     * own span, so the plan marks every word as a style change, not only the bolded one. The words
     * still match in place (none enters or exits). Recorded here as found; see #162.
     */
    @Test
    fun theFirstFormatOnPlainTextKeepsEveryWordInPlace() {
        val before = TextPayload(value = RichTextValue.Plain("You may need the force"), style = "heading")
        val after = RichTextFormatEdits.applyToRange(before, 4, 7, TextFormat.Bold(true))
        val from = styled(before)
        val to = styled(after)
        val plan = MagicTextDiff.plan(from, to, MorphBy.Word)
        assertTrue(plan.all { it.before != null && it.after != null }, "no word enters or exits: $plan")
        assertTrue(plan.single { word(to, it.after!!) == "may" }.styleChanged)
        assertEquals(5, plan.count { it.styleChanged }, "every run has its own span after the first format edit")
    }

    @Test
    fun aWholeBlockFormatKeepsEveryWordAndChangesNoRunStyle() {
        val before = TextPayload(value = RichTextValue.Plain("May the force"), style = "heading")
        val after = RichTextFormatEdits.applyToBlock(before, TextFormat.Italic(true))
        val plan = MagicTextDiff.plan(styled(before), styled(after), MorphBy.Word)
        assertTrue(plan.all { it.before != null && it.after != null }, "no word enters or exits: $plan")
        // A whole-block format is a paragraph style change, not a span change: the paragraph style
        // animates, and no word is a style-only cross-fade.
        assertTrue(plan.none { it.styleChanged }, "$plan")
    }
}
