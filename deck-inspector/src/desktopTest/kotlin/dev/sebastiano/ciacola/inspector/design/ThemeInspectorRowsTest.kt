package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Deck Theme rows: hex field names, the Motion defaults grid and reset, and the palettes empty state. */
@OptIn(ExperimentalTestApi::class)
class ThemeInspectorRowsTest {

    private fun ComposeUiTest.show(theme: DeckThemeSpec = DeckThemeSpec(preset = "stageDark")): Pair<DeckDocumentStore, DocumentThemeInspectorController> {
        val doc = DeckDocument(id = "rows", title = "Rows", defaultTheme = "dark", themes = mapOf("dark" to theme), slides = listOf(SlideSpec(id = "s1")))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        return store to controller
    }

    private fun ComposeUiTest.openTab(tab: String) {
        onNodeWithTag("ciacola-doc-theme-tab-$tab", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.left(tag: String): Float = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    @Test
    fun everyThemeColourHexFieldIsNamedByItsRow() = runComposeUiTest {
        show()
        for ((token, name) in listOf("accent" to "Accent hex", "elevatedSurface" to "Elevated Surface hex", "onAccent" to "On Accent hex")) {
            val description = onNodeWithTag("ciacola-doc-theme-color-$token", useUnmergedTree = true)
                .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
            assertEquals(listOf(name), description, token)
        }
    }

    @Test
    fun motionDefaultsShareOneLabelColumnAndTheDurationDotResets() = runComposeUiTest {
        val (store, _) = show(DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(durationMs = 350)))
        openTab("motion")
        val slider = left("ciacola-doc-theme-motion-duration-slider")
        val curve = left("ciacola-doc-theme-motion-curve")
        val transition = left("ciacola-doc-theme-motion-transition")
        assertTrue(abs(slider - curve) < 0.5f, "Duration ($slider) and Curve ($curve) start at the same x")
        assertTrue(abs(transition - curve) < 0.5f, "Transition ($transition) and Curve ($curve) start at the same x")

        onNodeWithTag("ciacola-doc-theme-motion-duration-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.document.themes.getValue("dark").motion?.durationMs, "the dot resets the duration")
        assertEquals("Reset theme motion duration", store.undoLabel)
        onNodeWithTag("ciacola-doc-theme-motion-duration-modified-dot", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun thePalettesEmptyStateHasAnAddPaletteButton() = runComposeUiTest {
        val (store, controller) = show()
        openTab("palettes")
        onNodeWithTag("ciacola-doc-palette-empty-add", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("palette-1"), store.document.palettes.keys.toList())
        assertEquals("palette-1", controller.selectedPaletteName)
        onNodeWithTag("ciacola-doc-palette-empty-add", useUnmergedTree = true).assertDoesNotExist()
        // The button that had the keyboard is gone: the new palette's selector takes it.
        onNodeWithTag("ciacola-doc-palette-selector", useUnmergedTree = true).assertIsFocused()
    }
}
