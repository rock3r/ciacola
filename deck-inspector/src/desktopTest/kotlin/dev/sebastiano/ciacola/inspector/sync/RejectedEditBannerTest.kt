package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A refused edit shows a stock error banner with a plain reason and a dismiss action. */
@OptIn(ExperimentalTestApi::class)
class RejectedEditBannerTest {

    private fun box(id: String) = NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 10.0, 10.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun store() = DeckDocumentStore(
        DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s1", title = "Intro", nodes = listOf(box("a"), box("b"))))),
        initialLoad = DeckLoadState.Loaded,
    )

    /** Renames `b` to `a` behind the inspector's back, which the store refuses. */
    private fun DeckDocumentStore.refuseDuplicateId(): Boolean = edit("Rename element id") { d ->
        d.copy(slides = d.slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "b") it.copy(id = "a") else it }) })
    }

    @Test
    fun theMessageNamesTheEditAndAPlainReason() {
        val store = store()
        assertFalse(store.refuseDuplicateId())
        val message = rejectedEditMessage(store.lastRejectedEditLabel, store.lastRejectedEditErrors, store.committedDocument)
        assertTrue(message.startsWith("“Rename element id” was not applied: two elements on the slide would share one id"), message)
        assertTrue("Slide 1" in message, message)
    }

    @Test
    fun aRefusedEditShowsTheBannerUntilDismissed() = runComposeUiTest {
        val store = store()
        setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentRejectedEditBanner(store = store) } }
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertDoesNotExist()

        runOnIdle { assertFalse(store.refuseDuplicateId()) }
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertExists()

        onNodeWithContentDescription(RejectedEditBannerLabels.DISMISS_DESCRIPTION, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertDoesNotExist()
        assertTrue(store.lastRejectedEditErrors.isEmpty())

        // A second refusal shows it again, and an accepted edit clears it.
        runOnIdle { assertFalse(store.refuseDuplicateId()) }
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertExists()
        runOnIdle { assertTrue(store.edit("Retitle") { it.copy(title = "ok") }) }
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertDoesNotExist()
        assertEquals(2L, store.rejectedEditCount)
    }

    @Test
    fun theBannerStaysHiddenWhilePresenting() = runComposeUiTest {
        val store = store()
        assertFalse(store.refuseDuplicateId())
        setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentRejectedEditBanner(store = store, isAudiencePresenting = true) } }
        waitForIdle()
        onNodeWithTag(RejectedEditBannerLabels.TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun `the refused edit is named in words, as in Edit Undo`() {
        assertEquals("“Edit text vertical align” was not applied.", rejectedEditMessage("Edit text.verticalAlign", emptyList(), null))
    }
}
