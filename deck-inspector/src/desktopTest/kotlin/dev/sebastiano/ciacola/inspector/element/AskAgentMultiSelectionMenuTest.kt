package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.review.ReviewAgentRequester
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * "Ask Agent…" in the element context menu on an element of a multi-selection keeps the selection
 * and asks about the whole selection. On an element outside the selection it selects that element
 * and asks about it alone, as before.
 */
@OptIn(ExperimentalTestApi::class)
class AskAgentMultiSelectionMenuTest {

    private fun doc(): DeckDocument = DeckDocument(
        id = "ask-multi",
        title = "Ask multi",
        stage = StageSize(960, 540),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(100.0, 80.0, 320.0, 64.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello Stage")),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(100.0, 200.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                    NodeSpec(
                        id = "badge",
                        frame = FrameSpec(600.0, 200.0, 120.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                ),
            ),
        ),
    )

    /** Records each request: the ids asked about, primary first. */
    private class RecordingRequester : ReviewAgentRequester {
        val asked = mutableListOf<List<String>>()

        override fun askAbout(nodeId: String?): Boolean {
            asked += listOfNotNull(nodeId)
            return true
        }

        override fun askAboutElements(nodeIds: List<String>): Boolean {
            asked += nodeIds
            return true
        }
    }

    @Test
    fun theMenuOnAMultiSelectionAsksAboutEveryElementPrimaryFirst() {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        controller.selectNodes(linkedSetOf("card", "headline", "badge"), primaryId = "headline")
        val requester = RecordingRequester()
        DocumentElementArrangeOps.registerHostCallbacks(controller, StageHostCallbacks(onAskAgent = requester))
        try {
            val ask = DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, controller.selectedNodeIds)
                .filterIsInstance<CiacolaContextMenuEntry.Action>()
                .single { it.label == "Ask Agent…" }
            ask.onClick()
            assertEquals(listOf(listOf("headline", "card", "badge")), requester.asked)
            assertEquals(setOf("card", "headline", "badge"), controller.selectedNodeIds, "the selection is unchanged")
            assertEquals("headline", controller.selectedNodeId)
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    @Test
    fun rightClickingAnElementInsideOrOutsideTheSelection() = runComposeUiTest {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        controller.selectNodes(linkedSetOf("headline", "card"), primaryId = "headline")
        val requester = RecordingRequester()
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(isStageFocused = { true }, onAskAgent = requester),
        )
        val stageFocus = FocusRequester()
        try {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = density.density) {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable())
                        }
                    }
                }
            }
            waitForIdle()
            val px = density.density

            // Inside the selection: the card, which is not the primary element.
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(200f * px, 260f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            assertEquals(setOf("headline", "card"), controller.selectedNodeIds, "right-click keeps the selection")
            onNodeWithText("Ask Agent…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("headline", "card"), requester.asked.single())
            assertEquals(setOf("headline", "card"), controller.selectedNodeIds, "asking keeps the selection")
            assertEquals("headline", controller.selectedNodeId)

            // Outside the selection: the badge becomes the selection and the request is about it alone.
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(660f * px, 260f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            assertEquals(setOf("badge"), controller.selectedNodeIds)
            onNodeWithText("Ask Agent…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("badge"), requester.asked.last())
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }
}
