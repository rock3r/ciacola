package dev.sebastiano.ciacola.studio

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
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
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

/** An export from the menu bar while a field still holds typed text that is not saved yet. */
@OptIn(ExperimentalTestApi::class)
class StudioExportWhileTypingTest {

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

    private fun StudioWorkspaceController.eyebrowX(): Double? =
        store.document.slides.first { it.id == SLIDE }.nodes.first { it.id == EYEBROW }.frame?.x

    @Test
    fun `the exported deck has the value typed in a field that still has the keyboard`() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation(SLIDE, 0)
        ws.elementController.selectNode(EYEBROW)
        setContent {
            CompositionLocalProvider(LocalPendingTextEdits provides ws.pendingTextEdits) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(380.dp, 1_400.dp)) {
                        DocumentElementInspectorUi(controller = ws.elementController, onCopyText = { true })
                    }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("321")
        waitForIdle()

        var exportedX: Double? = null
        val actions = DesktopExportActions(isExporting = { false }, exportPdf = { exportedX = ws.eyebrowX() }, exportVideo = {})
        // The system menu bar does not take the keyboard from the field.
        runOnUiThread { exportWithTypedText(ws, actions) { it.exportPdf() } }

        assertEquals(321.0, exportedX)
    }

    @Test
    fun `nothing is exported or saved while another export runs`() {
        val ws = workspace()
        var flushed = 0
        ws.pendingTextEdits.register(flush = { flushed++ })
        var exports = 0
        val busy = DesktopExportActions(isExporting = { true }, exportPdf = { exports++ }, exportVideo = {})
        exportWithTypedText(ws, busy) { it.exportPdf() }
        exportWithTypedText(ws, null) { it.exportPdf() }
        assertEquals(0 to 0, exports to flushed)
    }

    private companion object {
        const val SLIDE = "beats"
        const val EYEBROW = "s1:eyebrow"
    }
}
