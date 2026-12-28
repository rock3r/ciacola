package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.ComposeUiTest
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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stage motion path editor: which path it shows, what a press grabs, and what a drag writes. */
@OptIn(ExperimentalTestApi::class)
class MotionPathStageEditorTest {

    private fun mover(id: String, y: Double, path: String? = "M 0 0 L 400 0") = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, y, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", y) }) },
                path = path,
            ),
        ),
    )

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        id = "paths",
        title = "Paths",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
    )

    private val twoPaths = doc(mover("a", 100.0), mover("b", 600.0))

    private fun DeckDocument.path(nodeId: String) =
        (slides.single().nodes.single { it.id == nodeId }.builds.single() as Build.Change).path

    private fun DocumentTimelineController.trackOf(nodeId: String) = snapshot.trackRefsByTrackId.entries
        .single { (_, ref) -> ref is DocumentTimelineTrackRef.SlideBuildTrack && ref.nodeId == nodeId }.key

    private fun target(doc: DeckDocument, selected: Set<String>, readOnly: Boolean = false) =
        assertNotNull(motionPathEditTarget(doc, "s0", null, selected, readOnly))

    // A 960 x 540 px overlay: half the 1920 x 1080 stage.
    private val half = Size(960f, 540f)

    // ── Hit testing (pure) ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a press grabs the nearest handle and anchors win over controls`() {
        // Node centre (140, 120); the end anchor sits on its last control.
        val t = target(doc(mover("a", 100.0, path = "M 0 0 C 100 -100 300 0 400 0")), setOf("a"))
        val screen = MotionPathScreen(t, half)
        val end = screen.toScreen(MotionPath.Point(400.0, 0.0))
        val c1 = screen.toScreen(MotionPath.Point(100.0, -100.0))
        val hitEnd = assertNotNull(hitTestMotionPath(t, half, end + Offset(3f, 0f), 12f))
        assertEquals(MotionPathHit.Kind.Anchor, hitEnd.kind)
        val hitC1 = assertNotNull(hitTestMotionPath(t, half, c1, 12f))
        assertEquals(MotionPathHit.Kind.Control, hitC1.kind)
        assertEquals(MotionPath.Point(100.0, -100.0), hitC1.point)
        assertNull(hitTestMotionPath(t, half, c1 + Offset(20f, 20f), 12f), "a miss grabs nothing")
        assertNull(hitTestMotionPath(t, half, screen.toScreen(MotionPath.Point(0.0, 0.0)), 12f), "the start is the node itself")
    }

    @Test
    fun `a read-only deck shows the path but grabs nothing`() {
        val t = target(twoPaths, setOf("a"), readOnly = true)
        val end = MotionPathScreen(t, half).toScreen(MotionPath.Point(400.0, 0.0))
        assertNull(hitTestMotionPath(t, half, end, 12f))
    }

    @Test
    fun `a straight move shows one bend handle halfway along`() {
        val t = target(doc(mover("a", 100.0, path = null)), setOf("a"))
        assertNull(t.path)
        val mid = MotionPathScreen(t, half).toScreen(MotionPath.Point(200.0, 0.0))
        val hit = assertNotNull(hitTestMotionPath(t, half, mid, 12f))
        assertEquals(MotionPathHit.Kind.Bend, hit.kind)
    }

    @Test
    fun `the stage selection picks the node, and a node without a move shows nothing`() {
        val still = NodeSpec(id = "still", frame = FrameSpec(10.0, 10.0, 10.0, 10.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val d = doc(mover("a", 100.0), mover("b", 600.0), still)
        assertEquals("b", target(d, setOf("b")).ref.nodeId)
        assertNull(motionPathEditTarget(d, "s0", null, setOf("still"), readOnly = false))
        assertNull(motionPathEditTarget(d, "s0", null, setOf("a", "b"), readOnly = false), "several selected: no path")
        assertNull(motionPathEditTarget(d, "other", null, setOf("a"), readOnly = false), "another slide shows nothing")
    }

    // ── The overlay under a pointer ─────────────────────────────────────────────────────────────

    private fun ComposeUiTest.overlayDrag(from: Offset, by: Offset) {
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(from)
            repeat(12) { moveBy(Offset(by.x / 12f, by.y / 12f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.overlaySize(): Size {
        val s = onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).fetchSemanticsNode().size
        return Size(s.width.toFloat(), s.height.toFloat())
    }

    @Test
    fun `switching builds then dragging edits only the newly selected build`() = runComposeUiTest {
        val store = DeckDocumentStore(twoPaths, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        controller.selectTrack(controller.trackOf("a"))
        setContent {
            Box(Modifier.size(960.dp, 540.dp)) { MotionPathStageEditor(controller, emptySet()) }
        }
        waitForIdle()
        fun dragEndOf(nodeId: String) {
            val t = target(store.document, setOf(nodeId))
            overlayDrag(MotionPathScreen(t, overlaySize()).toScreen(MotionPath.Point(400.0, 0.0)), Offset(0f, 96f))
        }
        dragEndOf("a")
        val aAfterItsDrag = store.document.path("a")
        assertNotEquals(twoPaths.path("a"), aAfterItsDrag, "dragging A's handle moves A")

        controller.selectTrack(controller.trackOf("b"))
        waitForIdle()
        dragEndOf("b")
        assertEquals(aAfterItsDrag, store.document.path("a"), "the previously selected build is untouched")
        assertNotEquals(twoPaths.path("b"), store.document.path("b"), "the selected build moved")
    }

    @Test
    fun `selecting the element on stage shows its handles, and bending is one undo step`() = runComposeUiTest {
        val straight = doc(mover("a", 100.0, path = null))
        val store = DeckDocumentStore(straight, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        val selection = mutableStateOf(emptySet<String>())
        setContent {
            Box(Modifier.size(960.dp, 540.dp)) { MotionPathStageEditor(controller, selection.value) }
        }
        waitForIdle()
        val t = target(straight, setOf("a"))
        val mid = MotionPathScreen(t, overlaySize()).toScreen(MotionPath.Point(200.0, 0.0))
        overlayDrag(mid, Offset(0f, -60f))
        assertNull(store.document.path("a"), "nothing selected: no handles, so the drag edits nothing")

        selection.value = setOf("a")
        waitForIdle()
        overlayDrag(mid, Offset(0f, -60f))
        val bent = assertNotNull(MotionPath.parse(assertNotNull(store.document.path("a"))))
        assertEquals(MotionPath.Point(400.0, 0.0), bent.end, "the move keeps its end")
        store.undo()
        assertNull(store.document.path("a"), "one undo restores the straight move")
        store.redo()
        assertEquals(bent.toSvg(), store.document.path("a"))
    }

    @Test
    fun `presses that miss every handle reach the stage below`() = runComposeUiTest {
        val store = DeckDocumentStore(twoPaths, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        var stagePresses = 0
        setContent {
            Box(
                Modifier.size(960.dp, 540.dp).pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press && e.changes.none { it.isConsumed }) stagePresses++
                        }
                    }
                },
            ) {
                Box(Modifier.fillMaxSize())
                MotionPathStageEditor(controller, setOf("a"))
            }
        }
        waitForIdle()
        val t = target(twoPaths, setOf("a"))
        val screen = MotionPathScreen(t, overlaySize())
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(Offset(600f, 400f))
            up()
        }
        waitForIdle()
        assertEquals(1, stagePresses, "a press on empty stage passes through")
        val before = store.document
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(screen.toScreen(MotionPath.Point(400.0, 0.0)))
            up()
        }
        waitForIdle()
        assertEquals(1, stagePresses, "a press on a handle stays with the handle")
        assertTrue(before === store.document, "a click without a drag edits nothing")
    }

    @Test
    fun `a double-click on the path adds a point there, and a single press edits nothing`() = runComposeUiTest {
        val curved = doc(mover("a", 100.0, path = "M 0 0 C 100 -100 300 -100 400 0"))
        val store = DeckDocumentStore(curved, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        setContent {
            Box(Modifier.size(960.dp, 540.dp)) { MotionPathStageEditor(controller, setOf("a")) }
        }
        waitForIdle()
        val t = target(curved, setOf("a"))
        // Halfway along the curve: (200, -75) from the start.
        val mid = MotionPathScreen(t, overlaySize()).toScreen(MotionPath.Point(200.0, -75.0))
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(mid)
            up()
        }
        waitForIdle()
        assertTrue(curved === store.document, "a single press on the line edits nothing")
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(mid)
            up()
            advanceEventTime(80)
            down(mid)
            up()
        }
        waitForIdle()
        val split = assertNotNull(MotionPath.parse(assertNotNull(store.document.path("a"))))
        assertEquals(3, split.segments.size, "the double-click split the curve")
        val added = split.segments[1].end
        assertTrue(kotlin.math.hypot(added.x - 200.0, added.y + 75.0) < 2.0, "the point lands under the pointer ($added)")
        assertTrue(controller.hasSelectedMotionPathPoint(setOf("a")), "the new point is selected")
        assertTrue(controller.deleteSelectedMotionPathPoint(setOf("a")))
        assertEquals(1 + 1, MotionPath.parse(store.document.path("a")!!)!!.segments.size, "Delete joins it again")
    }

    @Test
    fun `a Magic Move bar of a pair with two ids shows its path while the start element is selected`() = runComposeUiTest {
        fun box(id: String, x: Double, y: Double, match: String? = null) =
            NodeSpec(id = id, match = match, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val paired = doc().copy(
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
                    nodes = listOf(box("logo", 100.0, 100.0, match = "brand"), box("other", 100.0, 600.0)),
                ),
                SlideSpec(id = "s1", nodes = listOf(box("mark", 500.0, 100.0, match = "brand"))),
            ),
        )
        val store = DeckDocumentStore(paired, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        val bar = controller.snapshot.trackRefsByTrackId.values.mapNotNull { it.magicMoveElement() }.single()
        controller.selectTrack(bar.trackId)
        val selection = mutableStateOf(setOf("other"))
        setContent {
            Box(Modifier.size(960.dp, 540.dp)) { MotionPathStageEditor(controller, selection.value) }
        }
        waitForIdle()
        fun ownPath() = store.document.slides.first().transition?.elements?.get("mark")?.path
        // The bend handle: halfway along the straight move, from (140, 120) to (540, 120) on the stage.
        val size = overlaySize()
        val mid = Offset(size.width * 340f / 1920f, size.height * 120f / 1080f)
        overlayDrag(mid, Offset(0f, 60f))
        assertNull(ownPath(), "another element is selected: no handles")

        selection.value = setOf("logo")
        waitForIdle()
        overlayDrag(mid, Offset(0f, 60f))
        assertNotNull(ownPath(), "the selected element is the start of this move, so its path has handles")
    }
}
