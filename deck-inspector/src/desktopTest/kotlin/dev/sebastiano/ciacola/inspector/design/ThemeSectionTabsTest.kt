package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Deck Theme sections are Jewel's stock tab strip (#152): one Tab stop, `←` / `→` move between
 * sections, the selection is a state and never part of a tab's name, and a click still picks.
 */
@OptIn(ExperimentalTestApi::class)
class ThemeSectionTabsTest {

    private val sections = listOf("colors" to "Colors", "typography" to "Type", "motion" to "Motion defaults", "palettes" to "Palettes")

    private fun store() = DeckDocumentStore(
        DeckDocument(
            id = "theme-tabs",
            title = "Theme tabs",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1")),
        ),
        initialLoad = DeckLoadState.Loaded,
    )

    @Test
    fun theSectionsAreJewelTabsInOneTabStopAndTheArrowsMoveBetweenThem() {
        for (dark in listOf(true, false)) {
            runComposeUiTest {
                val controller = DocumentThemeInspectorController(store())
                val before = FocusRequester()
                setContent {
                    CiacolaJewelTheme(isDark = dark) {
                        Column(Modifier.size(420.dp, 900.dp)) {
                            Box(Modifier.size(10.dp).focusRequester(before).focusable())
                            DocumentThemeInspectorUi(controller = controller)
                        }
                    }
                }
                runOnIdle { before.requestFocus() }
                waitForIdle()

                // Each section is a Jewel tab, named by its label only.
                for ((_, label) in sections) {
                    val node = onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNode()
                    assertEquals(listOf(label), node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }, "the tab's name is its label")
                    assertEquals(label == "Colors", node.config.getOrNull(SemanticsProperties.Selected))
                }
                val strip = onNodeWithTag("ciacola-doc-theme-tabs")
                assertEquals("Theme sections", strip.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single())

                // Tab from the control before the dialog content reaches the strip, past the theme header.
                var presses = 0
                while (presses < 12 && runCatching { strip.assertIsFocused() }.isFailure) {
                    onRoot().performKeyInput { pressKey(Key.Tab) }
                    waitForIdle()
                    presses++
                }
                strip.assertIsFocused()

                // The arrows walk all four sections and keep the focus on the strip: one Tab stop.
                for (index in 1 until sections.size) {
                    strip.performKeyInput { pressKey(Key.DirectionRight) }
                    waitForIdle()
                    onNodeWithTag("ciacola-doc-theme-tab-${sections[index].first}", useUnmergedTree = true).assertIsSelected()
                    onNodeWithTag("ciacola-doc-theme-tab-${sections[index - 1].first}", useUnmergedTree = true).assertIsNotSelected()
                    strip.assertIsFocused()
                    assertEquals(
                        "${sections[index].second}, ${index + 1} of ${sections.size}",
                        strip.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
                    )
                }
                strip.performKeyInput { pressKey(Key.DirectionLeft) }
                waitForIdle()
                onNodeWithTag("ciacola-doc-theme-tab-motion", useUnmergedTree = true).assertIsSelected()
                onNodeWithTag("ciacola-doc-theme-motion-curve").assertExists()

                // A click still picks a section, and its content replaces the previous one.
                onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
                waitForIdle()
                onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).assertIsSelected()
                onNodeWithTag("ciacola-doc-theme-tab-colors", useUnmergedTree = true).assertIsNotSelected()
                onNodeWithTag("ciacola-doc-theme-type-roles").assertExists()
                onNodeWithTag("ciacola-doc-theme-motion-curve").assertDoesNotExist()
            }
        }
    }
}
