package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Dark and Light switch and the Theme menu take no focus, so a colour typed for one theme is still unsaved when they are clicked. */
@OptIn(ExperimentalTestApi::class)
class ThemePreviewSavesTypedColorTest {
    private val store = DeckDocumentStore(
        DeckDocument(
            id = "preview",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
            slides = listOf(SlideSpec(id = "s1")),
        ),
        initialLoad = DeckLoadState.Loaded,
    )
    private val controller = DocumentThemeInspectorController(store)

    private fun accent(theme: String) = store.document.themes.getValue(theme).colors["accent"]

    /** Shows the Deck Theme editor, with the Theme menu in [bar], and types an accent colour for the dark theme. */
    private fun ComposeUiTest.typeAccent(bar: JMenuBar) {
        val window = DocumentThemeInspectorWindow(controller = controller)
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides PendingTextEdits()) {
                val parent = rememberCompositionContext()
                DisposableEffect(Unit) {
                    val menus = bar.setContent(parent) { Menu("Theme") { with(window) { Menu() } } }
                    onDispose { menus.dispose() }
                }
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
    }

    private fun assertSavedForDark() {
        assertEquals("light", controller.activeThemeName)
        assertEquals("#00FF88", accent("dark"), "the colour is saved in the theme it was typed for")
        assertNull(accent("light"), "the other theme keeps its colour")
    }

    @Test
    fun `switching to Light saves the colour typed for Dark`() = runComposeUiTest {
        typeAccent(JMenuBar())
        onNodeWithTag("ciacola-doc-theme-preview-light", useUnmergedTree = true).performClick()
        waitForIdle()
        assertSavedForDark()
    }

    @Test
    fun `picking a theme in the menu bar saves the colour typed for the theme before`() = runComposeUiTest {
        val bar = JMenuBar()
        typeAccent(bar)
        runOnIdle {
            val menu = bar.getMenu(0)
            (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.single { it.text == "light" }.doClick()
        }
        waitForIdle()
        assertSavedForDark()
    }
}
