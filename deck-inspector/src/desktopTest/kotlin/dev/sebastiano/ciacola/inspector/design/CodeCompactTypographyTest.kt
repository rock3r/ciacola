package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Type tab shows Code Compact as the stage draws it: with the font and axes of Code until it sets its own. */
@OptIn(ExperimentalTestApi::class)
class CodeCompactTypographyTest {

    private val catalog = FontAxisCatalog { family, _ ->
        if (family == "Google Sans Code") {
            listOf(
                VariationAxisRange("wght", 300f, 400f, 800f, nameId = 266, name = "Weight"),
                VariationAxisRange("GRAD", -50f, 0f, 200f, nameId = 267, name = "Grade"),
            )
        } else {
            emptyList()
        }
    }

    private val code = TextStyleOverride(
        font = "Google Sans Code",
        size = 44.0,
        weight = 700,
        italic = true,
        lineHeight = 70.0,
        tracking = 3.0,
        axes = mapOf("wght" to 650.0, "GRAD" to 120.0),
    )

    private fun theme(vararg typography: Pair<String, TextStyleOverride>) = DeckThemeSpec(preset = "stageDark", typography = mapOf(*typography))

    private fun store(theme: DeckThemeSpec) = DeckDocumentStore(
        DeckDocument(id = "compact", defaultTheme = "dark", themes = mapOf("dark" to theme), slides = listOf(SlideSpec(id = "s1"))),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun ComposeUiTest.showTypeTab(store: DeckDocumentStore): DocumentThemeInspectorController {
        val controller = DocumentThemeInspectorController(store).apply {
            fontAxisCatalog = catalog
            selectedTypographyRole = "codeCompact"
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 2400.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.node(tag: String) = onNodeWithTag("ciacola-doc-theme-$tag", useUnmergedTree = true)

    @Test
    fun `only the font comes from Code`() {
        val preset = themeRoleStyle("codeCompact", theme())
        assertEquals(preset.copy(font = "Google Sans Code"), themeRoleStyle("codeCompact", theme("code" to code)))
        val own = theme("code" to code, "codeCompact" to TextStyleOverride(font = "Roboto Mono"))
        assertEquals("Roboto Mono", themeRoleStyle("codeCompact", own).font)
        assertEquals("JetBrains Mono", themeRoleStyle("codeEmphasis", theme("code" to code)).font, "no other role uses the font of Code")
    }

    @Test
    fun `a font that comes from Code is not a change of Code Compact`() {
        val inherited = theme("code" to code, "codeCompact" to TextStyleOverride())
        assertEquals(setOf("code"), modifiedTypographyRoles(inherited))
        // The preset's own font is a change here, because the stage would draw the font of Code without it.
        val preset = theme("code" to code, "codeCompact" to TextStyleOverride(font = "JetBrains Mono"))
        assertEquals(setOf("code", "codeCompact"), modifiedTypographyRoles(preset))
    }

    @Test
    fun `the Type tab shows the font of Code, says so, and offers its axes`() = runComposeUiTest {
        showTypeTab(store(theme("code" to code)))
        node("type-role-summary-codeCompact").assertTextContains("Google Sans Code", substring = true)
        node("typo-family-label").assertTextContains("Google Sans Code")
        node("typo-family-reset-modified-dot").assertDoesNotExist()
        node("typo-weight").assertDoesNotExist()
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("650")
        onNodeWithTag("ciacola-doc-theme-typo-axis-GRAD-value").assertTextEquals("120")
        node("typo-axis-GRAD-modified-dot").assertDoesNotExist()

        node("typo-family").performMouseInput { click() }
        waitForIdle()
        node("typo-family-item-default").assertTextContains("Google Sans Code (from Code)")
    }

    @Test
    fun `an axis change writes only that axis to Code Compact`() = runComposeUiTest {
        val store = store(theme("code" to code))
        val controller = showTypeTab(store)
        node("typo-axis-GRAD-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        waitForIdle()
        runOnIdle { if (controller.hasActiveTransaction) controller.commitGesture() }
        waitForIdle()

        val typography = store.document.themes.getValue("dark").typography
        assertEquals(code, typography["code"])
        val own = typography.getValue("codeCompact")
        assertEquals(setOf("GRAD"), own.axes.keys)
        assertTrue(own.axes.getValue("GRAD") in 30.0..50.0, "expected GRAD near 40, got ${own.axes}")
        assertNull(own.font, "the font still comes from Code")
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("650")
    }

    @Test
    fun `the role list shows the weight that the Weight slider sets`() = runComposeUiTest {
        val store = store(theme("code" to code))
        val controller = showTypeTab(store)
        node("typo-axis-wght-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(750f) }
        waitForIdle()
        runOnIdle { if (controller.hasActiveTransaction) controller.commitGesture() }
        waitForIdle()

        val weight = store.document.themes.getValue("dark").typography.getValue("codeCompact").axes.getValue("wght").roundToInt()
        assertTrue(weight in 710..790, "expected a weight near 750, got $weight")
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("$weight")
        node("type-role-summary-codeCompact").assertTextContains(" · $weight", substring = true)
    }

    @Test
    fun `the role list leaves out a weight axis that the font does not have`() = runComposeUiTest {
        val left = TextStyleOverride(font = "Roboto Mono", weight = 500, axes = mapOf("wght" to 750.0))
        showTypeTab(store(theme("codeCompact" to left)))
        node("typo-weight").assertExists()
        node("type-role-summary-codeCompact").assertTextContains(" · 500", substring = true)
    }

    @Test
    fun `a weight of Code Compact wins over the weight axis of Code`() = runComposeUiTest {
        showTypeTab(store(theme("code" to code, "codeCompact" to TextStyleOverride(weight = 500))))
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("500")
        onNodeWithTag("ciacola-doc-theme-typo-axis-GRAD-value").assertTextEquals("120")
    }

    @Test
    fun `the Weight slider resets a weight of Code Compact`() = runComposeUiTest {
        // The preset's own weight still replaces the weight axis of Code, so it counts as a change too.
        val presetWeight = themeRoleStyle("codeCompact", theme()).weight
        val store = store(theme("code" to code, "codeCompact" to TextStyleOverride(size = 30.0, weight = presetWeight)))
        showTypeTab(store)
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("$presetWeight")
        node("typo-axis-GRAD-modified-dot").assertDoesNotExist()
        node("typo-axis-wght-modified-dot").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()

        assertEquals(TextStyleOverride(size = 30.0), store.document.themes.getValue("dark").typography["codeCompact"])
        onNodeWithTag("ciacola-doc-theme-typo-axis-wght-value").assertTextEquals("650")
        node("typo-axis-wght-modified-dot").assertDoesNotExist()
    }

    @Test
    fun `a weight that replaces the weight axis of Code is a change of Code Compact`() {
        val presetWeight = themeRoleStyle("codeCompact", theme()).weight
        val own = theme("code" to code, "codeCompact" to TextStyleOverride(weight = presetWeight))
        assertEquals(setOf("code", "codeCompact"), modifiedTypographyRoles(own))
        val noAxis = theme("code" to code.copy(axes = emptyMap()), "codeCompact" to TextStyleOverride(weight = presetWeight))
        assertEquals(setOf("code"), modifiedTypographyRoles(noAxis))
    }

    @Test
    fun `without a font in Code the menu says default`() = runComposeUiTest {
        showTypeTab(store(theme("code" to TextStyleOverride(size = 40.0))))
        node("typo-family").performMouseInput { click() }
        waitForIdle()
        node("typo-family-item-default").assertTextContains("JetBrains Mono (default)")
    }
}
