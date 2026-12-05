package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DocumentSlideSectionTest {

    private fun setup(slides: Int = 2): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val base = arrangeTestDocument()
        val extra = (2..slides).map { SlideSpec(id = "s$it", beats = listOf(BeatSpec())) }
        val store = DeckDocumentStore(base.copy(slides = base.slides + extra), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        return store to c
    }

    private fun androidx.compose.ui.test.ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1200.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun theSlideSectionShowsWhenNothingIsSelectedAndHidesForAnElement() = runComposeUiTest {
        val (_, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-slide-section", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-slide-background-kind", useUnmergedTree = true).assertExists()
        // No root palettes: the picker has nothing to offer.
        onNodeWithTag("ciacola-doc-slide-palette", useUnmergedTree = true).assertIsNotEnabled()

        runOnIdle { c.selectNode("a") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-slide-section", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun renamingTheSlideIsOneUndoStep() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val title = onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true)
        title.performClick()
        title.performTextReplacement("Opening")
        title.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Opening", store.document.slides.first().title)
        runOnIdle { store.undo() }
        assertNull(store.document.slides.first().title)
    }

    @Test
    fun skippedAndAutoAdvanceAreUndoableEdits() = runComposeUiTest {
        val (store, c) = setup()
        show(c)

        onNodeWithTag("ciacola-doc-slide-auto-advance", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2000, store.document.slides.first().beats[0].autoAdvanceMs)
        val ms = onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-auto-advance-ms", useUnmergedTree = true)
        ms.performClick()
        ms.performTextReplacement("1500")
        ms.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1500, store.document.slides.first().beats[0].autoAdvanceMs)
        runOnIdle { store.undo() }
        assertEquals(2000, store.document.slides.first().beats[0].autoAdvanceMs)

        onNodeWithTag("ciacola-doc-slide-skipped", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(store.document.slides.first().skipped)
        runOnIdle { store.undo() }
        assertFalse(store.document.slides.first().skipped)
    }

    @Test
    fun theOnlyPlayingSlideCannotBeSkipped() = runComposeUiTest {
        val (_, c) = setup(slides = 1)
        show(c)
        onNodeWithTag("ciacola-doc-slide-skipped", useUnmergedTree = true).assertIsNotEnabled()
    }
}
