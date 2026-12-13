package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The transition type is one picker with previews, a stage preview, and play-on-choose. */
@OptIn(ExperimentalTestApi::class)
class TransitionPickerTest {

    private fun ComposeUiTest.show(): DocumentTimelineController {
        val doc = DeckDocument(
            id = "transitions",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "a", transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500)), SlideSpec(id = "b")),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.TransitionHeader("a", "b"))
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.transitionOfA() = store.document.slides.first { it.id == "a" }.transition

    @Test
    fun `the browser lists every transition type`() {
        val listed = TransitionCatalog.groups("", TransitionType.None).flatMap { it.items }.map { it.value }
        assertEquals(TransitionType.entries.toSet(), listed.toSet())
        assertEquals(listed.size, listed.toSet().size, "each type once")
        assertEquals(listOf(TransitionType.Iris), TransitionCatalog.groups("circle", TransitionType.None).flatMap { it.items }.map { it.value })
    }

    @Test
    fun `hovering a type previews it on the real slides, and choosing it is one undo step that plays once`() = runComposeUiTest {
        val controller = show()
        onNodeWithTag("ciacola-transition-type-dropdown").assertTextContains("Dissolve", substring = true)
        val before = controller.store.document
        onNodeWithTag("ciacola-transition-type-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-transition-browser", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true).performTextInput("push")
        waitForIdle()
        onNodeWithTag("ciacola-transition-browser-push", useUnmergedTree = true).performMouseInput { moveTo(center) }
        waitForIdle()
        // The stage plays a choice once the pointer or the keys rest on it.
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS + 50)
        waitForIdle()
        val hovered = assertIs<StageTransitionPreview>(controller.stagePreview)
        assertEquals(TransitionType.Push, hovered.transition.type)
        assertEquals("a" to "b", hovered.fromSlideId to hovered.toSlideId)
        assertEquals(500, hovered.transition.durationMs, "the preview keeps the slide's timing")
        assertEquals(before, controller.store.document, "a preview never edits the document")

        onNodeWithTag("ciacola-transition-browser-push", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(TransitionType.Push, controller.transitionOfA()?.type)
        val played = assertIs<StageTransitionPreview>(controller.stagePreview)
        assertTrue(played.once)
        assertEquals(TransitionType.Push, played.transition.type)
        assertTrue(onAllNodesWithTag("ciacola-transition-browser", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        runOnIdle { controller.store.undo() }
        assertEquals(TransitionType.Dissolve, controller.transitionOfA()?.type)
    }

    @Test
    fun `the stage plays only the row the pointer rests on, and keeps it while the pointer crosses to the next`() = runComposeUiTest {
        val controller = show()
        onNodeWithTag("ciacola-transition-type-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        fun hover(type: TransitionType) {
            onNodeWithTag("ciacola-transition-browser-${type.name.lowercase()}", useUnmergedTree = true).performMouseInput { moveTo(center) }
        }
        fun shownType() = (controller.stagePreview as? StageTransitionPreview)?.transition?.type

        // Passing over Dissolve on the way to Fade Through Colour does not start Dissolve.
        hover(TransitionType.Dissolve)
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS / 3)
        assertEquals(null, shownType())
        hover(TransitionType.FadeThroughColor)
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS + 50)
        waitForIdle()
        assertEquals(TransitionType.FadeThroughColor, shownType())

        // Moving to Magic Move keeps Fade Through Colour on stage until the pointer settles.
        hover(TransitionType.MagicMove)
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS / 3)
        assertEquals(TransitionType.FadeThroughColor, shownType())
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS)
        waitForIdle()
        assertEquals(TransitionType.MagicMove, shownType())
    }

    @Test
    fun `Enter opens the browser, typing filters and Enter picks the first match`() = runComposeUiTest {
        val controller = show()
        onNodeWithTag("ciacola-transition-type-dropdown").requestFocus()
        onNodeWithTag("ciacola-transition-type-dropdown").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true).performTextInput("cube")
        waitForIdle()
        onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(TransitionType.Cube, controller.transitionOfA()?.type)
    }

    @Test
    fun `transition tiles rest mid-transition, so each type looks different at rest`() {
        val requests = allTransitionPreviewRequests()
        for ((name, request) in requests) {
            if (name == TransitionType.None.name) {
                assertEquals(1f, request.stillFraction, "a cut has no middle")
            } else {
                assertTrue(request.stillFraction > 0.2f && request.stillFraction < 0.8f, "$name rests at ${request.stillFraction}")
            }
        }
    }

    @Test
    fun `only the zoom preview names the sample thumbnail it flies through`() {
        val requests = allTransitionPreviewRequests()
        assertEquals(TRANSITION_PREVIEW_ZOOM_VIA, requests.getValue(TransitionType.Zoom.name).transition.via)
        assertTrue(requests.filterKeys { it != TransitionType.Zoom.name }.values.all { it.transition.via == null })
    }
}
