package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** File ▸ Open Recovery Copy… works for each open deck with a file, also for a file that did not load. */
@OptIn(ExperimentalTestApi::class)
class OpenRecoveryCopyMenuItemTest {

    @Test
    fun theItemFollowsTheDeckAndRunsItsCommand() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
        var available by mutableStateOf(false)
        var opened = 0
        val actions = StudioMenuActions(
            onOpenDeck = {},
            onExportPdf = {},
            onExportVideo = {},
            onExportSlideImage = {},
            isExporting = false,
            reducedMotion = false,
            onToggleReducedMotion = {},
            ambientLoopsPaused = false,
            onToggleAmbientLoopsPaused = {},
            canOpenRecoveryCopy = { available },
            onOpenRecoveryCopy = { opened++ },
        )
        val sections = StudioMenuSections({}, {}, {}, {}, {}, {}, {}, {}, {})
        val bar = JMenuBar()
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        val file = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "File" }
        fun item() = (0 until file.itemCount).mapNotNull { file.getItem(it) }.single { it.text == "Open Recovery Copy…" }

        assertFalse(item().isEnabled, "no deck file, or a sync action runs")
        assertNull(item().accelerator)

        available = true
        waitForIdle()
        assertTrue(item().isEnabled)
        item().doClick()
        waitForIdle()
        assertEquals(1, opened)
    }

    @Test
    fun aFileThatDidNotLoadStillReachesItsCopies() {
        assertTrue(StudioNoUsableDeck.Unreadable(emptyList()).allows(StudioActions.OpenRecoveryCopy))
        assertTrue(StudioNoUsableDeck.NewerFormat("newer").allows(StudioActions.OpenRecoveryCopy))
    }
}
