package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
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
import dev.sebastiano.ciacola.document.MotionPath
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
import dev.sebastiano.ciacola.timeline.hasSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A selected motion path point goes away with its path, so the keys act on the element that is selected next. */
@OptIn(ExperimentalTestApi::class)
class MotionPathPointFollowsSelectionTest {

    private fun box(id: String, y: Double, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = FrameSpec(100.0, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds)

    /** The path starts at the centre of `a`, (140, 120) on the 1920 x 1080 stage. */
    private val store = createLoadedTestDeckStore(
        DeckDocument(
            id = "points",
            title = "Points",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        box(
                            "a",
                            100.0,
                            listOf(
                                Build.Change(
                                    beat = 1,
                                    set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 100) }) },
                                    path = "M 0 0 C 100 200 100 400 300 400 L 400 0",
                                ),
                            ),
                        ),
                        box("b", 800.0),
                    ),
                ),
                SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(box("c", 100.0))),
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
    private var slideOnStage by mutableStateOf("s0")
    private val nodes: List<NodeSpec> get() = store.document.slides.first().nodes

    /** The place of the point between the two parts of the path, as a part of the stage. */
    private val pointX = (140f + 300f) / 1920f
    private val pointY = (120f + 400f) / 1080f

    @Test
    fun deleteAfterAnotherElementWasSelectedDeletesTheElement() = runComposeUiTest {
        showStage()
        clickPoint()

        select("b")
        select("a")
        press(Key.Delete)

        assertEquals(listOf("b"), nodes.map { it.id }, "the selected element goes, not a point of its path")
    }

    @Test
    fun anArrowAfterAVisitToAnotherSlideMovesTheElement() = runComposeUiTest {
        showStage()
        clickPoint()

        goTo("s1", 1)
        goTo("s0", 0)
        select("a")
        press(Key.DirectionRight)

        val x = assertNotNull(nodes.first().frame?.x)
        assertTrue(x > 100.0, "the selected element moves, not a point of its path: $x")
    }

    @Test
    fun aDraggedPointStaysSelected() = runComposeUiTest {
        showStage()
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(percentOffset(pointX, pointY))
            repeat(6) { moveBy(Offset(5f, 5f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        press(Key.Delete)

        assertEquals(listOf("a", "b"), nodes.map { it.id }, "the elements stay")
        val path = assertNotNull(MotionPath.parse(assertNotNull((nodes.first().builds.single() as Build.Change).path)))
        assertEquals(1 + 1, path.segments.size, "the dragged point is gone")
    }

    private fun ComposeUiTest.showStage() {
        workspace.isStageFocusedProvider = { true }
        workspace.timelineController.updatePresentedLocation("s0", 0, 0)
        workspace.elementController.selectLocation("s0", 0)
        workspace.elementController.selectNode("a")
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            StudioSelectionSyncEffect(workspace, activeSlideId = slideOnStage, activeBeatIndex = 0)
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

    private fun ComposeUiTest.clickPoint() {
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput { click(percentOffset(pointX, pointY)) }
        waitForIdle()
        assertTrue(workspace.timelineController.hasSelectedMotionPathPoint(setOf("a")), "precondition: the click selected the point")
    }

    /** Selects an element as a click on its row in Layers does. */
    private fun ComposeUiTest.select(nodeId: String) {
        runOnIdle { workspace.elementController.selectNode(nodeId) }
        waitForIdle()
    }

    private fun ComposeUiTest.goTo(slideId: String, index: Int) {
        runOnIdle {
            slideOnStage = slideId
            workspace.elementController.selectLocation(slideId, 0)
            workspace.timelineController.updatePresentedLocation(slideId, index, 0)
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        val stage = onNodeWithTag("stage")
        stage.requestFocus()
        stage.performKeyInput { pressKey(key) }
        waitForIdle()
    }
}
