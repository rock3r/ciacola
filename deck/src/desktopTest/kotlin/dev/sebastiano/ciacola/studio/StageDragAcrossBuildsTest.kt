package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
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
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The build changes (playback, or a playhead shortcut) while the button is down on a stage drag.
 * The drag is saved to the build it began on, and the new build is selected once the drag ends.
 */
@OptIn(ExperimentalTestApi::class)
class StageDragAcrossBuildsTest {

    /** The build on stage, as the Studio passes it to its sync effects. */
    private var stageBuild by mutableIntStateOf(1)

    private val start = FrameSpec(x = 200.0, y = 200.0, w = 300.0, h = 200.0)

    private fun doc() = DeckDocument(
        id = "drag-across-builds",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = start,
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject {
                                    putJsonObject("frame") {
                                        put("x", 600.0)
                                        put("w", 600.0)
                                    }
                                },
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DeckDocumentStore.frameAt(build: Int): FrameSpec =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.single(), build).frame!!

    private fun ComposeUiTest.mount(thisBuildOnly: Boolean): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val elements = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = elements,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                StudioWorkspaceSyncEffects(
                    workspace = workspace,
                    activeSlideId = "s1",
                    activeBeatIndex = stageBuild,
                    activeSceneIndex = 0,
                )
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = elements, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        runOnIdle {
            assertEquals(1, elements.activeBeat)
            elements.selectNode("box")
            if (thisBuildOnly) elements.editAllBuilds = false
        }
        waitForIdle()
        return store to elements
    }

    /** Drags from [from] by `(48, 24)` px on build 1, shows [nextBuild] with the button down, drags on as far again and releases. */
    private fun ComposeUiTest.dragAcross(elements: DocumentElementInspectorController, from: Offset, nextBuild: Int) {
        val overlay = onNodeWithTag(OVERLAY)
        overlay.performMouseInput {
            moveTo(from)
            press()
            for (i in 1..4) moveTo(from + Offset(i * 12f, i * 6f))
        }
        waitForIdle()
        runOnIdle { stageBuild = nextBuild }
        waitForIdle()
        overlay.performMouseInput { for (i in 5..8) moveTo(from + Offset(i * 12f, i * 6f)) }
        waitForIdle()
        overlay.performMouseInput { release() }
        waitForIdle()
        assertEquals(nextBuild, elements.activeBeat, "the build on stage is selected once the drag ends")
    }

    private fun ComposeUiTest.resizeHandle(): Offset {
        val overlay = onNodeWithTag(OVERLAY).fetchSemanticsNode().boundsInRoot
        return onNodeWithTag("ciacola-stage-resize-handle-box-SE", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center - overlay.topLeft
    }

    @Test
    fun `a resize of all builds that ends on the first build keeps each build's own size`() = runComposeUiTest {
        val (store, elements) = mount(thisBuildOnly = false)
        dragAcross(elements, resizeHandle(), nextBuild = 0)

        val grown = store.frameAt(1).w!! - 600.0
        assertTrue(grown > 0.0, "the drag resized the build it began on")
        assertEquals(300.0 + grown, store.frameAt(0).w!!, 0.01, "the first build grows by the same amount")
        assertEquals(200.0, store.frameAt(0).x!!, 0.01, "the first build stays where it was")
        assertEquals(1, store.undoHistoryLabels().size)
        assertFalse(store.hasOpenTransaction)
    }

    @Test
    fun `a resize of one build that ends on the next build changes only the build it began on`() = runComposeUiTest {
        val (store, elements) = mount(thisBuildOnly = true)
        dragAcross(elements, resizeHandle(), nextBuild = 2)

        assertNotEquals(600.0, store.frameAt(1).w, "the drag resized the build it began on")
        assertEquals(start, store.frameAt(0), "the first build is unchanged")
        assertEquals(1, store.undoHistoryLabels().size)
    }

    @Test
    fun `a move of one build that ends on the next build changes only the build it began on`() = runComposeUiTest {
        val (store, elements) = mount(thisBuildOnly = true)
        val scale = density.density * 0.5f
        dragAcross(elements, Offset(900f, 300f) * scale, nextBuild = 2)

        assertNotEquals(600.0, store.frameAt(1).x, "the drag moved the build it began on")
        assertEquals(start, store.frameAt(0), "the first build is unchanged")
        assertEquals(1, store.undoHistoryLabels().size)
    }

    @Test
    fun `the build changes at once when no drag is open`() = runComposeUiTest {
        val (_, elements) = mount(thisBuildOnly = false)
        runOnIdle { stageBuild = 2 }
        waitForIdle()
        assertEquals(2, elements.activeBeat)
    }

    private companion object {
        const val OVERLAY = "ciacola-doc-stage-direct-edit"
    }
}
