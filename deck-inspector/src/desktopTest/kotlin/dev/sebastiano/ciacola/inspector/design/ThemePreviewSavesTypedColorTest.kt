package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Dark and Light switch takes no focus, so a colour typed for one theme is still unsaved when it is clicked. */
@OptIn(ExperimentalTestApi::class)
class ThemePreviewSavesTypedColorTest {
    @Test
    fun `switching to Light saves the colour typed for Dark`() = runComposeUiTest {
        val store = DeckDocumentStore(
            DeckDocument(
                id = "preview",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
                slides = listOf(SlideSpec(id = "s1")),
            ),
            initialLoad = DeckLoadState.Loaded,
        )
        fun accent(theme: String) = store.document.themes.getValue(theme).colors["accent"]
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides PendingTextEdits()) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(440.dp, 1200.dp)) { DocumentThemeInspectorUi(controller = controller) }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("00ff88")
        waitForIdle()
        assertNull(accent("dark"), "nothing is saved while typing")

        onNodeWithTag("ciacola-doc-theme-preview-light", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals("light", controller.activeThemeName)
        assertEquals("#00FF88", accent("dark"), "the colour is saved in the theme it was typed for")
        assertNull(accent("light"), "the other theme keeps its colour")
    }
}
