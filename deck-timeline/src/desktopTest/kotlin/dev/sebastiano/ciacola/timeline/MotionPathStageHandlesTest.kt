package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Stage path handles always edit the build that is selected now. */
@OptIn(ExperimentalTestApi::class)
class MotionPathStageHandlesTest {

    private fun mover(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, y, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", y) }) },
                path = "M 0 0 L 400 0",
            ),
        ),
    )

    private val doc = DeckDocument(
        id = "two-paths",
        title = "Two paths",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(mover("a", 100.0), mover("b", 600.0)))),
    )

    private fun DeckDocument.path(nodeId: String) =
        (slides.single().nodes.single { it.id == nodeId }.builds.single() as Build.Change).path

    @Test
    fun `switching builds then dragging edits only the newly selected build`() = runComposeUiTest {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        fun trackOf(nodeId: String) = controller.snapshot.trackRefsByTrackId.entries
            .single { (_, ref) -> ref is DocumentTimelineTrackRef.SlideBuildTrack && ref.nodeId == nodeId }.key
        controller.selectTrack(trackOf("a"))
        setContent {
            // The stage at half size: 1920x1080 slide units in 960x540 dp.
            Box(Modifier.size(960.dp, 540.dp)) { MotionPathStageHandles(controller) }
        }
        waitForIdle()
        // Both builds share the path shape, so their end anchors share an index (and a test tag).
        val endIndex = MotionPath.parse(doc.path("b")!!)!!.handles().last().index
        fun dragEndAnchor() {
            onNodeWithTag("ciacola-motion-path-handle-$endIndex", useUnmergedTree = true).performTouchInput {
                down(center)
                repeat(12) { moveBy(Offset(0f, 8f), delayMillis = 16L) }
                up()
            }
            waitForIdle()
        }
        // A first drag starts the handle's gesture coroutine while build A is selected.
        dragEndAnchor()
        val aAfterItsDrag = store.document.path("a")
        assertNotEquals(doc.path("a"), aAfterItsDrag, "dragging A's handle moves A")

        controller.selectTrack(trackOf("b"))
        waitForIdle()
        dragEndAnchor()
        assertEquals(aAfterItsDrag, store.document.path("a"), "the previously selected build is untouched")
        assertNotEquals(doc.path("b"), store.document.path("b"), "the selected build moved")
    }
}
