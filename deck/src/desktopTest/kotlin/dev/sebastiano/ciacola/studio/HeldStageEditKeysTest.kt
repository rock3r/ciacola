package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineStageOverlay
import dev.sebastiano.ciacola.timeline.MOTION_PATH_OVERLAY_TAG
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A held Delete or Duplicate on the stage changes the deck once, until the key is released. */
@OptIn(ExperimentalTestApi::class)
class HeldStageEditKeysTest {

    /** The path starts at the element's centre, (140, 120) on the 1920 x 1080 stage. */
    private val store = createLoadedTestDeckStore(
        DeckDocument(
            id = "held",
            title = "Held",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "a",
                            frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 100) }) },
                                    path = "M 0 0 C 100 200 100 400 300 400 L 400 0",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store = store),
        elementController = DocumentElementInspectorController(store = store),
        themeController = DocumentThemeInspectorController(store = store),
        lintController = DocumentDeckLintController(store = store),
    )
    private val nodes: List<NodeSpec> get() = store.document.slides.single().nodes

    @Test
    fun aHeldDuplicateMakesOneCopy() = runComposeUiTest {
        showStage()
        hold(Key.D, primary = true)
        assertEquals(2, nodes.size)
        hold(Key.D, primary = true)
        assertEquals(3, nodes.size, "a new press makes another copy")
    }

    @Test
    fun aHeldDeleteOfAPathPointKeepsTheElement() = runComposeUiTest {
        showStage()
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            click(percentOffset((140f + 300f) / 1920f, (120f + 400f) / 1080f))
        }
        waitForIdle()

        hold(Key.Delete)
        val path = (nodes.singleOrNull()?.builds?.single() as? Build.Change)?.path
        assertEquals(listOf("a"), nodes.map { it.id }, "the element stays")
        assertEquals(false, path?.contains("300 400"), "the point is gone: $path")

        hold(Key.Delete)
        assertEquals(emptyList(), nodes, "a new press deletes the element")
    }

    private fun ComposeUiTest.showStage() {
        workspace.isStageFocusedProvider = { true }
        workspace.timelineController.updatePresentedLocation("s0", 0, 0)
        workspace.elementController.selectLocation("s0", 0)
        workspace.elementController.selectNode("a")
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            CompositionLocalProvider(LocalSceneMode provides SceneMode.Story) {
                Box(Modifier.size(960.dp, 540.dp).studioKeyTestHost(workspace).testTag("stage").focusable()) {
                    DocumentTimelineStageOverlay(
                        controller = workspace.timelineController,
                        enabled = true,
                        stageSelectedNodeIds = workspace.elementController.selectedNodeIds,
                    )
                }
            }
        }
        waitForIdle()
    }

    /** Holds [key] for a second, which sends repeats, and releases it. */
    private fun ComposeUiTest.hold(key: Key, primary: Boolean = false) {
        val stage = onNodeWithTag("stage")
        stage.requestFocus()
        stage.performKeyInput {
            if (primary) keyDown(PrimaryModifierKey)
            keyDown(key)
            advanceEventTime(1_000)
            keyUp(key)
            if (primary) keyUp(PrimaryModifierKey)
        }
        waitForIdle()
    }
}
