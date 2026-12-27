@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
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
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/** Edit ▸ Delete Point is on only for a motion path point that it can delete, like the point's own menu. */
@OptIn(ExperimentalTestApi::class)
class DeletePathPointMenuTest {

    /** The path starts at the element's centre, (140, 120) on the 1920 x 1080 stage. */
    private val deck = DeckDocument(
        id = "points",
        title = "Points",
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
    )

    private val workspace: StudioWorkspaceController = run {
        val store = createLoadedTestDeckStore(deck)
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
    }
    private val bar = JMenuBar()

    private fun ComposeUiTest.showStudio() {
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
        )
        val sections = StudioMenuSections(
            stageWindowItems = {},
            deckItems = {},
            showItems = {},
            timelineItems = {},
            reviewItems = {},
            themeItems = {},
            linterItems = {},
            insightsSettingsItem = {},
            inspectorTabItems = {},
        )
        workspace.isStageFocusedProvider = { true }
        workspace.timelineController.updatePresentedLocation("s0", 0, 0)
        workspace.elementController.selectLocation("s0", 0)
        workspace.elementController.selectNode("a")
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
            CompositionLocalProvider(LocalSceneMode provides SceneMode.Story) {
                Box(Modifier.size(960.dp, 540.dp).studioKeyTestHost(workspace)) {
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

    /** Clicks the handle at ([x], [y]) from the start of the path, in stage units. */
    private fun ComposeUiTest.clickHandle(x: Float, y: Float) {
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            click(percentOffset((140f + x) / 1920f, (120f + y) / 1080f))
        }
        waitForIdle()
    }

    private fun deletePoint(): JMenuItem {
        val edit = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "Edit" }
        return (0 until edit.itemCount).mapNotNull { edit.getItem(it) }.single { it.text == "Delete Point" }
    }

    @Test
    fun deletePointIsOffForACurveControlAndForTheEndOfTheMove() = runComposeUiTest {
        showStudio()

        clickHandle(300f, 400f)
        assertTrue(deletePoint().isEnabled, "a point between the ends can go")

        clickHandle(100f, 200f)
        assertFalse(deletePoint().isEnabled, "a curve control stays")

        clickHandle(400f, 0f)
        assertFalse(deletePoint().isEnabled, "the end of the move stays")
    }
}
