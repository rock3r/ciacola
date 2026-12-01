package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** With nothing selected, Design shows the shared inspector empty state (#175). */
@OptIn(ExperimentalTestApi::class)
class DesignEmptyStateTest {

    @Test
    fun `no selection shows the shared empty state`() = runComposeUiTest {
        val c = DocumentElementInspectorController(DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded))
        c.selectLocation("s1", 0)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inspector-empty", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Select an element on the stage", substring = true)
    }
}
