package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.element.pick
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Font picker of Deck Theme → Type, and Browse Google Fonts from it, keep the weight of the role. */
@OptIn(ExperimentalTestApi::class)
class ThemeFontChangeTest {

    private val variable = TextStyleOverride(font = "Roboto", size = 90.0, axes = mapOf("wght" to 650.0, "wdth" to 80.0))
    private val catalog = FontAxisCatalog { family, _ ->
        when (family) {
            "Roboto" -> listOf(VariationAxisRange("wdth", 75f, 100f, 100f), VariationAxisRange("wght", 100f, 400f, 900f))
            "Unnamed Variable" -> listOf(VariationAxisRange("wght", 100f, 400f, 900f))
            else -> emptyList()
        }
    }

    private fun controller(title: TextStyleOverride): DocumentThemeInspectorController {
        val deck = DeckDocument(
            id = "d",
            defaultTheme = "dark",
            fonts = BundledFontCatalog.Inter + BundledFontCatalog.Roboto +
                DeckFontDeclaration("Unnamed Variable", src = "fonts/Unnamed.ttf", variable = true) +
                DeckFontDeclaration("Not Known", src = "fonts/NotKnown.ttf", variable = true),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to title))),
            slides = listOf(SlideSpec(id = "s1")),
        )
        return DocumentThemeInspectorController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)).apply {
            fontAxisCatalog = catalog
            selectedTypographyRole = "title"
        }
    }

    private val DocumentThemeInspectorController.title get() = store.document.themes.getValue("dark").typography.getValue("title")

    @Test
    fun `a static font gets the weight that the axis had`() {
        val c = controller(variable)
        assertTrue(c.setTypographyFamily("title", "Inter"))
        assertEquals(TextStyleOverride(font = "Inter", size = 90.0, weight = 650), c.title)
        c.store.undo()
        assertEquals(variable, c.title, "one undo step")
    }

    @Test
    fun `a font with only some of the axes keeps those`() {
        val c = controller(variable)
        assertTrue(c.setTypographyFamily("title", "Unnamed Variable"))
        assertEquals(TextStyleOverride(font = "Unnamed Variable", size = 90.0, axes = mapOf("wght" to 650.0)), c.title)
    }

    @Test
    fun `a built-in font that the pick adds to the deck counts too`() {
        val c = controller(variable)
        assertTrue(c.setTypographyFamily("title", "Nanum Pen Script", BundledFontCatalog.AllBundled.filter { it.family == "Nanum Pen Script" }))
        assertEquals(TextStyleOverride(font = "Nanum Pen Script", size = 90.0, weight = 650), c.title)
    }

    @Test
    fun `the theme's default font gets the weight`() {
        val c = controller(variable)
        assertTrue(c.setTypographyFamily("title", null))
        assertEquals(TextStyleOverride(size = 90.0, weight = 650), c.title)
    }

    @Test
    fun `a weight set on a static font counts in the next variable font`() {
        val c = controller(TextStyleOverride(font = "Inter", weight = 300, axes = mapOf("wght" to 800.0)))
        assertTrue(c.setTypographyFamily("title", "Roboto"))
        assertEquals(TextStyleOverride(font = "Roboto", weight = 300), c.title)
    }

    @Test
    fun `only the font changes when the axes of the new font are not known`() {
        val c = controller(variable)
        assertTrue(c.setTypographyFamily("title", "Not Known"))
        assertEquals(variable.copy(font = "Not Known"), c.title)
    }

    @Test
    fun `Browse Google Fonts sets the font of the role the same way`() {
        val c = controller(variable)
        val after = checkNotNull(c.fontSheetTarget("title").apply)(c.store.document, "Inter")
        assertEquals(TextStyleOverride(font = "Inter", size = 90.0, weight = 650), after.themes.getValue("dark").typography["title"])
    }

    @Test
    fun `a pick in the Weight menu leaves no older weight axis behind`() = runComposeUiTest {
        val c = controller(TextStyleOverride(font = "Inter", axes = mapOf("wght" to 800.0, "wdth" to 80.0)))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        pick("ciacola-doc-theme-typo-weight", "300")
        assertEquals(TextStyleOverride(font = "Inter", weight = 300, axes = mapOf("wdth" to 80.0)), c.title)
    }
}
