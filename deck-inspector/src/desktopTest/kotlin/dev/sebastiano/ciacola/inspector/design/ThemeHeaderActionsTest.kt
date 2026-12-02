package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Section header actions in the theme editor are icon buttons, never `Reset` / `Add` text buttons (#149). */
@OptIn(ExperimentalTestApi::class)
class ThemeHeaderActionsTest {

    @Test
    fun theTypeRoleResetAndThePaletteAddAreIconButtonsThatStillWork() = runComposeUiTest {
        val store = DeckDocumentStore(
            DeckDocument(
                id = "theme-doc",
                title = "Theme",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to TextStyleOverride(size = 60.0)))),
                slides = listOf(SlideSpec(id = "s1")),
            ),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store).apply { selectedTypographyRole = "title" }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        // Merged: the button carries its icon's description.
        val reset = onNodeWithTag("ciacola-doc-theme-typo-reset")
        assertIconButton(reset.fetchSemanticsNode().config, "Reset role")
        reset.performClick()
        waitForIdle()
        assertTrue("title" !in store.document.themes.getValue("dark").typography, "the icon still resets the role")

        onNodeWithTag("ciacola-doc-theme-tab-palettes", useUnmergedTree = true).performClick()
        waitForIdle()
        val add = onNodeWithTag("ciacola-doc-palette-add")
        assertIconButton(add.fetchSemanticsNode().config, "Add palette")
        add.performClick()
        waitForIdle()
        assertEquals(1, store.document.palettes.size, "the icon still adds a palette")
    }

    private fun assertIconButton(config: androidx.compose.ui.semantics.SemanticsConfiguration, description: String) {
        assertEquals(listOf(description), config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(config.getOrNull(SemanticsProperties.Text), "an icon button, not a text button")
    }
}
