package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Undo and Redo from the App Bar or the Edit menu while an inspector field holds typed text that is
 * not saved yet. They behave as `⌘Z` / `Ctrl+Z` and `⇧⌘Z` / `Ctrl+Shift+Z` in that field: Undo puts
 * the field's text back and adds no undo step, and Redo does not step the document under the typed
 * text. The click then moves the keyboard to the stage, which the tests do with `clearFocus`.
 */
@OptIn(ExperimentalTestApi::class)
class StudioUndoWhileTypingTest {

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private lateinit var focus: FocusManager

    private fun ComposeUiTest.showInspector(ws: StudioWorkspaceController) {
        setContent {
            focus = LocalFocusManager.current
            CompositionLocalProvider(LocalPendingTextEdits provides ws.pendingTextEdits) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(380.dp, 1_400.dp)) {
                        DocumentElementInspectorUi(controller = ws.elementController, onCopyText = { true })
                    }
                }
            }
        }
        waitForIdle()
    }

    /** A click on the App Bar's Undo or Redo: the action, then the keyboard goes back to the stage. */
    private fun ComposeUiTest.clickAppBar(action: () -> Unit) {
        runOnUiThread {
            action()
            focus.clearFocus(force = true)
        }
        waitForIdle()
    }

    private fun StudioWorkspaceController.text(id: String): String? = store.document.slides
        .flatMap { it.nodes }.first { it.id == id }.text?.value?.plainText

    private fun StudioWorkspaceController.slideTitle(id: String): String? =
        store.document.slides.first { it.id == id }.title

    @Test
    fun `App Bar Undo while typing in the Text field puts the text back and adds no undo step`() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation(SLIDE, 0)
        ws.elementController.selectNode(EYEBROW)
        val original = ws.text(EYEBROW)
        showInspector(ws)
        val field = onNodeWithTag("ciacola-doc-text-value-input", useUnmergedTree = true)
        field.requestFocus()
        field.performTextInput(" XY")
        waitForIdle()
        assertEquals("$original XY", ws.text(EYEBROW), "typing edits live")

        clickAppBar { ws.undo() }

        assertEquals(original, ws.text(EYEBROW), "Undo puts the text back")
        assertEquals(emptyList(), ws.store.undoHistoryLabels(), "Undo adds no undo step")
        assertFalse(ws.store.hasOpenTransaction)
        field.assertTextEquals(original!!)
    }

    @Test
    fun `App Bar Undo while typing a slide title puts the title back and adds no undo step`() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation(SLIDE, 0)
        val original = ws.slideTitle(SLIDE)
        showInspector(ws)
        val title = onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true)
        title.performClick()
        title.performTextReplacement("Renamed")
        waitForIdle()

        clickAppBar { ws.undo() }

        assertEquals(original, ws.slideTitle(SLIDE))
        assertEquals(emptyList(), ws.store.undoHistoryLabels())
        title.assertTextEquals(original!!)
    }

    @Test
    fun `App Bar Undo while typing in a number field puts the value back and adds no undo step`() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation(SLIDE, 0)
        ws.elementController.selectNode(EYEBROW)
        val originalX = ws.store.document.slides.first { it.id == SLIDE }.nodes.first { it.id == EYEBROW }.frame?.x
        showInspector(ws)
        val x = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        x.performClick()
        x.performTextReplacement("321")
        waitForIdle()

        clickAppBar { ws.undo() }

        assertEquals(originalX, ws.store.document.slides.first { it.id == SLIDE }.nodes.first { it.id == EYEBROW }.frame?.x)
        assertEquals(emptyList(), ws.store.undoHistoryLabels())
    }

    @Test
    fun `App Bar Redo while typing a slide title does not redo under the typed title`() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation(SLIDE, 0)
        val other = ws.store.document.slides.first { it.id != SLIDE }.id
        ws.store.edit("Rename slide") { d -> DeckSlideEdits.setTitle(d, other, "Undone title") }
        ws.undo()
        // Undo showed the other slide; come back to type this one's title.
        ws.elementController.selectLocation(SLIDE, 0)
        val otherTitle = ws.slideTitle(other)
        showInspector(ws)
        val title = onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true)
        title.performClick()
        title.performTextReplacement("Typed")
        waitForIdle()

        clickAppBar { ws.redo() }

        assertEquals(otherTitle, ws.slideTitle(other), "Redo does not step the document under the typed text")
        assertEquals("Typed", ws.slideTitle(SLIDE), "leaving the field saves the typed title, as after ⇧⌘Z in the field")
        assertEquals(listOf("Rename slide"), ws.store.undoHistoryLabels())
    }

    private companion object {
        const val SLIDE = "beats"
        const val EYEBROW = "s1:eyebrow"
    }
}
