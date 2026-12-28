package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.selectAllTracks
import dev.sebastiano.ciacola.timeline.selectedTrackIds
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Add Animation is offered while several elements are selected. It opens its menu for the primary one,
 * which is then the only selected element, instead of doing nothing.
 */
@OptIn(ExperimentalTestApi::class)
class AddAnimationWithSeveralElementsTest {

    private fun text(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 600.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Text $id")),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
    )

    private val document = DeckDocument(
        id = "add-animation",
        title = "Add animation",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("a", 100.0), text("b", 300.0))),
        ),
    )

    /** Studio's Animate inspector on slide `s1`, kept in step with the stage selection as in the app. */
    private fun ComposeUiTest.studio(): StudioWorkspaceController {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val timeline = DocumentTimelineController(store = store)
        val element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        workspace.switchMode(StudioMode.Edit)
        element.selectLocation("s1", 1)
        timeline.updatePresentedLocation(slideId = "s1", sceneIndex = 0, beatIndex = 1)
        setContent {
            StudioSelectionSyncEffect(workspace, "s1", 1)
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(400.dp, 700.dp)) {
                    DocumentTimelineMotionInspector(controller = remember { timeline })
                }
            }
        }
        waitForIdle()
        return workspace
    }

    private fun ComposeUiTest.addAnimationOpensFor(workspace: StudioWorkspaceController, nodeId: String) {
        // What the Edit menu item calls. The shortcut and the element's menu pass the same element.
        runOnIdle { workspace.openAddAnimationForNode() }
        waitForIdle()

        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
        runOnIdle {
            assertEquals(setOf(nodeId), workspace.elementController.selectedNodeIds)
            assertEquals(listOf(nodeId), workspace.timelineController.stageSelectionIds)
        }
    }

    @Test
    fun `with several elements selected on the stage the menu opens for the primary one`() = runComposeUiTest {
        val workspace = studio()
        runOnIdle { workspace.elementController.selectNodes(setOf("a", "b"), "b") }
        waitForIdle()
        assertEquals(listOf("b", "a"), workspace.timelineController.stageSelectionIds, "precondition: Animate shows both")

        addAnimationOpensFor(workspace, "b")
    }

    @Test
    fun `with several rows selected in the timeline the menu opens for the primary one`() = runComposeUiTest {
        val workspace = studio()
        val timeline = workspace.timelineController
        val rows = timeline.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .map { it.trackId }
        runOnIdle { timeline.selectAllTracks(rows) }
        waitForIdle()
        assertEquals(2, timeline.selectedTrackIds.size, "precondition: both rows are selected")
        val primary = checkNotNull(workspace.elementController.selectedNodeId)

        addAnimationOpensFor(workspace, primary)
    }
}
