package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A node that is off stage at the playhead (its build-in has not started, or its build-out has
 * finished) has no outline or handles on the stage and takes no clicks, drags or marquee. The pointer
 * reaches what is visible under it. The Layers list still selects it, for the inspector.
 *
 * The renderer's timeline is stood in for by a registry whose on-stage providers read [Playhead].
 */
@OptIn(ExperimentalTestApi::class)
class StageOffStageInteractionTest {

    private enum class Playhead { BeforeEntry, DuringBuildIn, AfterExit }

    private fun doc() = DeckDocument(
        id = "off-stage",
        title = "Off stage",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    // The backdrop: large, always on stage.
                    rect("backdrop", 100.0, 100.0, 800.0, 500.0),
                    // Enters on Build 1; sits on the backdrop.
                    rect("late", 200.0, 200.0, 100.0, 100.0, Build.Enter(beat = 1, effect = "dissolve", delayMs = 400, durationMs = 400)),
                    // Exits on Build 1; sits on the backdrop.
                    rect("leaving", 500.0, 200.0, 100.0, 100.0, Build.Exit(beat = 1, effect = "dissolve", durationMs = 400)),
                ),
            ),
        ),
    )

    private fun rect(id: String, x: Double, y: Double, w: Double, h: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = w, h = h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
        builds = builds.toList(),
    )

    private class Scene(val controller: DocumentElementInspectorController) {
        var playhead by mutableStateOf(Playhead.BeforeEntry)
    }

    private fun ComposeUiTest.launch(withLayers: Boolean = false): Scene {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        // The playhead sits inside Build 1 throughout: before the delayed build-in, during it, or
        // after the build-out has finished.
        controller.selectLocation("s1", 1)
        val scene = Scene(controller)
        val registry = StageInspectionRegistry()
        fun register(id: String, onStage: () -> Boolean) {
            val f = doc().slides.single().nodes.single { it.id == id }.frame!!
            val bounds = Rect(f.x!!.toFloat(), f.y!!.toFloat(), (f.x!! + f.w!!).toFloat(), (f.y!! + f.h!!).toFloat())
            registry.record(
                StageNodeSnapshot(elementId = id, kind = "shape", label = id, sceneIndex = 0, beatIndex = 1, stageBounds = bounds),
                onStageProvider = onStage,
            )
        }
        register("backdrop") { true }
        register("late") { scene.playhead != Playhead.BeforeEntry }
        register("leaving") { scene.playhead != Playhead.AfterExit }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Row {
                        if (withLayers) Box(Modifier.size(240.dp, 300.dp)) { DocumentLayersTree(controller = controller) }
                        Box(Modifier.size(960.dp, 540.dp)) {
                            DocumentStageDirectEditOverlay(controller = controller, stageScale = density.density * 0.5f)
                        }
                    }
                }
            }
        }
        waitForIdle()
        return scene
    }

    /** Clicks the stage at stage point ([x], [y]) (half scale). */
    private fun ComposeUiTest.clickStage(x: Float, y: Float) {
        val px = density.density
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { click(Offset(x * 0.5f * px, y * 0.5f * px)) }
        waitForIdle()
    }

    private fun ComposeUiTest.assertNoChrome(id: String) {
        onNodeWithTag("ciacola-doc-stage-node-$id", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-stage-handles-$id", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-stage-resize-handle-$id-SE", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun beforeEntryANodeHasNoOutlineAndAClickSelectsWhatIsUnderIt() = runComposeUiTest {
        val scene = launch()
        assertNoChrome("late")
        clickStage(250f, 250f)
        assertEquals(setOf("backdrop"), scene.controller.selectedNodeIds, "the click reaches the backdrop under the node")
        assertNoChrome("late")
    }

    @Test
    fun duringTheBuildInANodeIsInteractiveAgain() = runComposeUiTest {
        val scene = launch()
        scene.playhead = Playhead.DuringBuildIn
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-node-late", useUnmergedTree = true).assertExists()
        clickStage(250f, 250f)
        assertEquals(setOf("late"), scene.controller.selectedNodeIds)
        onNodeWithTag("ciacola-stage-resize-handle-late-SE", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-stage-selection-outline", useUnmergedTree = true).assertExists()
    }

    @Test
    fun afterExitANodeHasNoOutlineAndAClickSelectsWhatIsUnderIt() = runComposeUiTest {
        val scene = launch()
        // While it leaves, it is still on stage.
        clickStage(550f, 250f)
        assertEquals(setOf("leaving"), scene.controller.selectedNodeIds)
        onNodeWithTag("ciacola-stage-resize-handle-leaving-SE", useUnmergedTree = true).assertExists()

        // Once the build-out has finished, its outline and handles go away, live.
        scene.playhead = Playhead.AfterExit
        waitForIdle()
        assertNoChrome("leaving")
        onNodeWithTag("ciacola-doc-stage-selection-outline", useUnmergedTree = true).assertDoesNotExist()
        clickStage(550f, 250f)
        assertEquals(setOf("backdrop"), scene.controller.selectedNodeIds)
    }

    @Test
    fun marqueeSelectionSkipsOffStageNodes() = runComposeUiTest {
        val scene = launch()
        scene.playhead = Playhead.AfterExit
        waitForIdle()
        // "late" is on stage now (its build-in has started), "leaving" has exited. Start the drag
        // on empty stage and cover all three nodes.
        val px = density.density
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
            moveTo(Offset(20f * px, 20f * px))
            press()
            repeat(10) { moveBy(Offset(46f * px, 32f * px)) }
            release()
        }
        waitForIdle()
        assertEquals(setOf("backdrop", "late"), scene.controller.selectedNodeIds)
    }

    @Test
    fun selectingAnOffStageNodeFromLayersSelectsItWithoutStageChrome() = runComposeUiTest {
        val scene = launch(withLayers = true)
        onNodeWithTag("ciacola-doc-node-item-late", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("late", scene.controller.selectedNodeId, "the inspector shows the node")
        assertNoChrome("late")
        onNodeWithTag("ciacola-doc-stage-selection-outline", useUnmergedTree = true).assertDoesNotExist()

        // Once the playhead reaches its build-in, the selected node gets its outline and handles.
        scene.playhead = Playhead.DuringBuildIn
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-handles-late", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-stage-resize-handle-late-SE", useUnmergedTree = true).assertExists()
    }
}
