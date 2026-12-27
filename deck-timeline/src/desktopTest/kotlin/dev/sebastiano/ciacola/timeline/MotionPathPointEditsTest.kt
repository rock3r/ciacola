package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adding, deleting, retyping, nudging and snapping motion path points, each as one undo step. */
@OptIn(ExperimentalTestApi::class)
class MotionPathPointEditsTest {

    private fun mover(id: String, path: String?) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Change(
                beat = 1,
                set = buildJsonObject { put("frame", buildJsonObject { put("x", 500); put("y", 100) }) },
                path = path,
            ),
        ),
    )

    private fun doc(path: String?) = DeckDocument(
        id = "points",
        title = "Points",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(mover("a", path)))),
    )

    private fun setup(path: String?): Pair<DeckDocumentStore, DocumentTimelineController> {
        val store = DeckDocumentStore(doc(path), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        return store to controller
    }

    private val selected = setOf("a")

    private fun DeckDocumentStore.path() = (document.slides.single().nodes.single().builds.single() as Build.Change).path

    private fun DocumentTimelineController.target() = assertNotNull(motionPathEditTargetFor(selected))

    private fun DocumentTimelineController.selectHandle(index: Int) {
        val t = target()
        selectMotionPathPoint(t, motionPathHandles(t).single { it.handleIndex == index })
    }

    @Test
    fun `adding a point splits the path as one undo step and selects the new anchor`() {
        val (store, c) = setup("M 0 0 C 100 0 300 100 400 0")
        val before = store.undoHistoryLabels().size
        assertTrue(c.insertMotionPathPoint(c.target(), 1, 0.5))
        val split = assertNotNull(MotionPath.parse(assertNotNull(store.path())))
        assertEquals(3, split.segments.size)
        assertEquals(before + 1, store.undoHistoryLabels().size)
        assertEquals("Add path point", store.undoHistoryLabels().last())
        assertTrue(c.hasSelectedMotionPathPoint(selected))
        assertEquals(MotionPathEditing.anchorIndexOf(split, 1), c.motionPathPoints.point?.handleIndex)
        store.undo()
        assertEquals("M 0 0 C 100 0 300 100 400 0", store.path())
    }

    @Test
    fun `adding a point to a straight move writes its first path`() {
        val (store, c) = setup(null)
        assertTrue(c.insertMotionPathPoint(c.target(), 1, 0.25))
        assertEquals("M 0 0 L 100 0 L 400 0", store.path())
        store.undo()
        assertNull(store.path())
    }

    @Test
    fun `Delete removes the selected anchor, and never the end of the move or a control`() {
        val (store, c) = setup("M 0 0 C 100 0 300 100 400 0")
        assertTrue(c.insertMotionPathPoint(c.target(), 1, 0.3))
        val split = store.path()
        assertTrue(c.canDeleteSelectedMotionPathPoint(selected))
        assertTrue(c.deleteSelectedMotionPathPoint(selected))
        assertFalse(c.hasMotionPathPointSelection, "the deleted point is no longer selected")
        val joined = assertNotNull(MotionPath.parse(assertNotNull(store.path())))
        val original = assertNotNull(MotionPath.parse("M 0 0 C 100 0 300 100 400 0"))
        for (k in 0..10) {
            val t = k / 10.0
            val e = MotionPathEditing.pointAt(MotionPath.Point(0.0, 0.0), original.segments[1], t)
            val a = MotionPathEditing.pointAt(MotionPath.Point(0.0, 0.0), joined.segments[1], t)
            assertTrue(kotlin.math.hypot(e.x - a.x, e.y - a.y) < 0.01, "back to the original shape at $t")
        }
        store.undo()
        assertEquals(split, store.path(), "one undo brings the point back")

        val end = MotionPath.parse(assertNotNull(store.path()))!!.handles().last().index
        c.selectHandle(end)
        val beforeEnd = store.document
        assertFalse(c.canDeleteSelectedMotionPathPoint(selected))
        assertFalse(c.deleteSelectedMotionPathPoint(selected), "the end of the move stays")
        assertTrue(beforeEnd === store.document)

        c.selectHandle(c.target().path!!.handles().first().index)
        assertFalse(c.canDeleteSelectedMotionPathPoint(selected))
        assertFalse(c.deleteSelectedMotionPathPoint(selected), "a control is not deleted")
        assertTrue(beforeEnd === store.document)
    }

    @Test
    fun `the point menu offers Smooth, Corner and Delete with the keymap hint`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 100")
        val t = c.target()
        val anchor = t.path!!.handles().first().index
        val entries = motionPathPointMenuEntries(c, t, anchor).filterIsInstance<CiacolaContextMenuEntry.Action>()
        assertEquals(listOf("Smooth Point", "Corner Point", "Delete Point"), entries.map { it.label })
        assertEquals(listOf(true, false, true), entries.map { it.enabled }, "straight sides are a corner already")
        assertEquals(StudioKeymap.Default.shortcutText(StudioActions.DeletePathPoint), entries[2].shortcutHint)

        entries[0].onClick()
        val smooth = assertNotNull(MotionPath.parse(assertNotNull(store.path())))
        val smoothAnchor = MotionPathEditing.anchorIndexOf(smooth, 1)
        assertTrue(MotionPathEditing.isSmooth(smooth, smoothAnchor))
        assertEquals("Smooth path point", store.undoHistoryLabels().last())
        assertEquals(smoothAnchor, c.motionPathPoints.point?.handleIndex, "the point stays selected")

        val again = motionPathPointMenuEntries(c, c.target(), smoothAnchor).filterIsInstance<CiacolaContextMenuEntry.Action>()
        assertEquals(listOf(false, true, true), again.map { it.enabled })
        again[1].onClick()
        assertFalse(MotionPathEditing.isSmooth(MotionPath.parse(store.path()!!)!!, smoothAnchor))
        assertEquals("Corner path point", store.undoHistoryLabels().last())

        val endEntries = motionPathPointMenuEntries(c, c.target(), MotionPath.parse(store.path()!!)!!.handles().last().index)
            .filterIsInstance<CiacolaContextMenuEntry.Action>()
        assertEquals(listOf(false, false, false), endEntries.map { it.enabled }, "the end of the move only moves")
    }

    @Test
    fun `a burst of nudges is one undo step`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0")
        val original = store.path()
        c.selectHandle(c.target().path!!.handles().first().index)
        val before = store.undoHistoryLabels().size
        assertTrue(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_000))
        assertTrue(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_200))
        assertTrue(c.nudgeSelectedMotionPathPoint(selected, 0.0, 10.0, nowMs = 1_900))
        assertEquals("M 0 0 L 202 10 L 400 0", store.path())
        assertEquals(before + 1, store.undoHistoryLabels().size, "one burst, one undo step")
        store.undo()
        assertEquals(original, store.path())
    }

    @Test
    fun `a pause or another edit starts a new nudge step`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0")
        c.selectHandle(c.target().path!!.handles().first().index)
        val before = store.undoHistoryLabels().size
        c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_000)
        c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_000 + NUDGE_BURST_GAP_MS + 1)
        assertEquals(before + 2, store.undoHistoryLabels().size, "a pause splits the burst")
        store.edit("Unrelated") { it.copy(title = "Renamed") }
        assertFalse(
            c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_000 + NUDGE_BURST_GAP_MS + 2),
            "any other edit drops the point selection, so the arrows wait for a new click",
        )
        c.selectHandle(c.target().path!!.handles().first().index)
        c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 1_000 + NUDGE_BURST_GAP_MS + 3)
        assertEquals(before + 4, store.undoHistoryLabels().size, "an edit in between splits the burst")
        assertEquals("M 0 0 L 203 0 L 400 0", store.path())
        store.undo()
        assertEquals("M 0 0 L 202 0 L 400 0", store.path())
    }

    @Test
    fun `nothing selected means the arrows and Delete leave the path alone`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0")
        assertFalse(c.hasSelectedMotionPathPoint(selected))
        assertFalse(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0))
        assertFalse(c.deleteSelectedMotionPathPoint(selected))
        c.selectHandle(c.target().path!!.handles().first().index)
        assertFalse(c.hasSelectedMotionPathPoint(emptySet()), "the point only counts while its path shows")
        c.clearMotionPathPointSelection()
        assertFalse(c.hasMotionPathPointSelection)
        assertEquals("M 0 0 L 200 0 L 400 0", store.path())
    }

    // ── A selection never outlives its path ─────────────────────────────────────────────────────

    @Test
    fun `a drag on the stage keeps the dragged point selected for Delete`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0 L 600 0")
        val actions = ControllerMotionPathActions(c)
        val t = c.target()
        val hit = motionPathHandles(t).single { it.handleIndex == 1 }
        assertTrue(actions.begin())
        actions.select(t, hit)
        actions.drag(t, hit, MotionPath.Point(200.0, 50.0), keepOnTangent = false)
        actions.drag(t, hit, MotionPath.Point(200.0, 80.0), keepOnTangent = false)
        actions.end()
        assertEquals("M 0 0 L 200 80 L 400 0 L 600 0", store.path())
        assertTrue(c.hasSelectedMotionPathPoint(selected), "the dragged point stays selected")
        assertTrue(c.deleteSelectedMotionPathPoint(selected))
        assertEquals("M 0 0 L 400 0 L 600 0", store.path())
    }

    @Test
    fun `undo and redo after adding a point drop the selection, so Delete and the arrows do nothing`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0 L 600 0")
        assertTrue(c.insertMotionPathPoint(c.target(), 1, 0.5))
        assertTrue(c.hasSelectedMotionPathPoint(selected))
        store.undo()
        val original = store.path()
        assertEquals("M 0 0 L 200 0 L 400 0 L 600 0", original)
        assertFalse(c.hasSelectedMotionPathPoint(selected), "the index would now name the (200, 0) point")
        assertFalse(c.deleteSelectedMotionPathPoint(selected))
        assertFalse(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0))
        assertEquals(original, store.path())

        store.redo()
        val redone = store.path()
        assertFalse(c.hasSelectedMotionPathPoint(selected), "redo does not bring a stale index back")
        assertFalse(c.deleteSelectedMotionPathPoint(selected))
        assertFalse(c.nudgeSelectedMotionPathPoint(selected, 0.0, 1.0))
        assertEquals(redone, store.path())
    }

    @Test
    fun `undo and redo after deleting a point drop the selection too`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0 L 600 0")
        c.selectHandle(c.target().path!!.handles().first().index)
        assertTrue(c.deleteSelectedMotionPathPoint(selected))
        c.selectHandle(c.target().path!!.handles().first().index)
        store.undo()
        assertFalse(c.hasSelectedMotionPathPoint(selected))
        assertFalse(c.deleteSelectedMotionPathPoint(selected))
        assertFalse(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0))
        assertEquals("M 0 0 L 200 0 L 400 0 L 600 0", store.path())
        store.redo()
        assertFalse(c.hasSelectedMotionPathPoint(selected))
        assertFalse(c.deleteSelectedMotionPathPoint(selected))
        assertEquals("M 0 0 L 400 0 L 600 0", store.path())
    }

    @Test
    fun `a selected control is dropped when the path changes outside the editor`() {
        val (store, c) = setup("M 0 0 C 100 0 300 100 400 0")
        c.selectHandle(c.target().path!!.handles().first().index)
        assertTrue(c.hasSelectedMotionPathPoint(selected))
        store.edit("Inspector edit") { d ->
            d.copy(slides = d.slides.map { sl -> sl.copy(nodes = sl.nodes.map { n -> n.copy(builds = n.builds.map { (it as Build.Change).copy(path = "M 0 0 L 100 0 C 150 0 300 100 400 0") }) }) })
        }
        assertFalse(c.hasSelectedMotionPathPoint(selected))
        assertFalse(c.nudgeSelectedMotionPathPoint(selected, 5.0, 5.0))
        assertEquals("M 0 0 L 100 0 C 150 0 300 100 400 0", store.path())
    }

    @Test
    fun `the editor's own edits keep the selection, including a whole nudge burst`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0")
        c.selectHandle(c.target().path!!.handles().first().index)
        repeat(3) { assertTrue(c.nudgeSelectedMotionPathPoint(selected, 1.0, 0.0, nowMs = 100L + it)) }
        assertTrue(c.hasSelectedMotionPathPoint(selected))
        assertEquals("M 0 0 L 203 0 L 400 0", store.path())
    }

    @Test
    fun `a menu item aimed at an old version of the path changes nothing`() {
        val (store, c) = setup("M 0 0 L 200 0 L 400 0 L 600 0")
        val stale = c.target()
        val anchor = stale.path!!.handles().first().index
        val entries = motionPathPointMenuEntries(c, stale, anchor).filterIsInstance<CiacolaContextMenuEntry.Action>()
        assertTrue(c.insertMotionPathPoint(c.target(), 0 + 1, 0.5))
        val now = store.path()
        entries.last().onClick()
        assertEquals(now, store.path(), "Delete Point from the old menu removes nothing")
    }

    // ── Snapping ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a dragged point snaps per axis to the targets within reach`() {
        val targets = listOf(MotionPath.Point(0.0, 0.0), MotionPath.Point(400.0, 0.0), MotionPath.Point(860.0, 440.0))
        val both = snapMotionPathPoint(MotionPath.Point(403.0, -2.0), targets, 6.0)
        assertEquals(MotionPath.Point(400.0, 0.0), both.point)
        val oneAxis = snapMotionPathPoint(MotionPath.Point(250.0, 4.0), targets, 6.0)
        assertEquals(MotionPath.Point(250.0, 0.0), oneAxis.point)
        assertNull(oneAxis.x)
        assertEquals(0.0, oneAxis.y)
        val free = snapMotionPathPoint(MotionPath.Point(250.0, 100.0), targets, 6.0)
        assertEquals(MotionPath.Point(250.0, 100.0), free.point)
        assertNull(free.x)
        assertNull(free.y)
    }

    @Test
    fun `snap targets are the start, the end, the slide centre and the other anchors`() {
        val (_, c) = setup("M 0 0 L 200 50 L 400 0")
        val t = c.target()
        val mid = motionPathHandles(t).single { it.handleIndex == t.path!!.handles().first().index }
        val targets = motionPathSnapTargets(t, mid)
        // The node's centre is (140, 120); the stage centre is (960, 540).
        assertTrue(MotionPath.Point(0.0, 0.0) in targets)
        assertTrue(MotionPath.Point(400.0, 0.0) in targets)
        assertTrue(MotionPath.Point(820.0, 420.0) in targets)
        assertFalse(MotionPath.Point(200.0, 50.0) in targets, "the dragged point does not snap to where it was")
    }

    @Test
    fun `the snap modifier is Command on macOS and Control elsewhere`() {
        assertTrue(isMotionPathSnapSuppressed(isMetaPressed = true, isCtrlPressed = false, isMac = true))
        assertFalse(isMotionPathSnapSuppressed(isMetaPressed = false, isCtrlPressed = true, isMac = true))
        assertTrue(isMotionPathSnapSuppressed(isMetaPressed = false, isCtrlPressed = true, isMac = false))
        assertFalse(isMotionPathSnapSuppressed(isMetaPressed = true, isCtrlPressed = false, isMac = false))
        assertFalse(isMotionPathSnapSuppressed(isMetaPressed = false, isCtrlPressed = false, isMac = true))
    }

    // ── Magic Move ──────────────────────────────────────────────────────────────────────────────

    private fun box(id: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 100.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun magicMoveDeck() = DeckDocument(
        id = "mm",
        title = "Magic Move",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "a",
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
                nodes = listOf(box("one", 0.0)),
            ),
            SlideSpec(id = "b", nodes = listOf(box("one", 400.0))),
        ),
    )

    @Test
    fun `a Magic Move element path is edited the same way, with its end locked`() {
        val store = DeckDocumentStore(magicMoveDeck(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentTimelineController(store = store)
        c.updatePresentedLocation("a", 0, 0)
        val bar = c.snapshot.trackRefsByTrackId.entries.single { (_, ref) ->
            ref is DocumentTimelineTrackRef.TransitionTrackBar && ref.nodeId == "one" && ref.magicMoveElement() != null
        }.key
        c.selectTrack(bar)
        val t = assertNotNull(c.motionPathEditTargetFor(emptySet()))
        assertTrue(t.endLocked)
        assertEquals(MotionPath.Point(400.0, 0.0), t.straightEnd)
        assertEquals(listOf(MotionPathHit.Kind.Bend), motionPathHandles(t).map { it.kind }, "a straight move bends")

        assertTrue(c.insertMotionPathPoint(t, 1, 0.5))
        assertEquals(MagicMoveElementSpec(path = "M 0 0 L 200 0 L 400 0"), store.document.slides[0].transition!!.elements["one"])
        val edited = assertNotNull(c.motionPathEditTargetFor(emptySet()))
        assertEquals(listOf(1), motionPathHandles(edited).map { it.handleIndex }, "the end is locked, so it shows no handle")

        assertTrue(c.nudgeSelectedMotionPathPoint(emptySet(), 0.0, -10.0, nowMs = 0))
        assertEquals("M 0 0 L 200 -10 L 400 0", store.document.slides[0].transition!!.elements["one"]?.path)
        assertTrue(c.deleteSelectedMotionPathPoint(emptySet()))
        assertEquals("M 0 0 L 400 0", store.document.slides[0].transition!!.elements["one"]?.path)
        store.undo()
        store.undo()
        store.undo()
        assertEquals(emptyMap(), store.document.slides[0].transition!!.elements, "every edit was its own undo step")
    }

    @Test
    // Playback measures the path with Compose graphics, so this test runs inside a Compose test.
    fun `a Magic Move path whose destination moved is edited as it plays`() = runComposeUiTest {
        // The path was authored for a move of 400; the destination has since moved to 600.
        val deck = magicMoveDeck().let { d ->
            d.copy(
                slides = listOf(
                    d.slides[0].copy(
                        transition = d.slides[0].transition!!.copy(
                            elements = mapOf("one" to MagicMoveElementSpec(path = "M 0 0 L 200 -100 L 400 0")),
                        ),
                    ),
                    d.slides[1].copy(nodes = listOf(box("one", 600.0))),
                ),
            )
        }
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val c = DocumentTimelineController(store = store)
        c.updatePresentedLocation("a", 0, 0)
        val bar = c.snapshot.trackRefsByTrackId.entries.single { (_, ref) ->
            ref is DocumentTimelineTrackRef.TransitionTrackBar && ref.nodeId == "one" && ref.magicMoveElement() != null
        }.key
        c.selectTrack(bar)
        val t = assertNotNull(c.motionPathEditTargetFor(emptySet()))
        val shown = assertNotNull(t.path)
        assertEquals(MotionPath.Point(600.0, 0.0), shown.end, "the locked end is where the element lands")

        // Every point the editor draws is where playback puts the element at that point.
        val raw = "M 0 0 L 200 -100 L 400 0"
        val trajectory = assertNotNull(MagicMoveTrajectory.of(raw))
        val chord = androidx.compose.ui.geometry.Offset(600f, 0f)
        val rawPath = assertNotNull(MotionPath.parse(raw))
        for ((i, seg) in shown.segments.withIndex()) {
            if (i == 0) continue
            val fraction = trajectory.fractionOf(MotionPath.of(rawPath.segments.take(i + 1)).toSvg())
            val played = trajectory.at(fraction, chord)
            assertTrue(kotlin.math.hypot(played.x - seg.end.x, played.y - seg.end.y) < 0.5, "point $i: drawn ${seg.end}, played $played")
        }
        // The straight segments stay exact, so the drawn line is the played line.
        for (k in 0..20) {
            val p = k / 20f
            val played = trajectory.at(p, chord)
            val near = assertNotNull(MotionPathEditing.nearest(shown, MotionPath.Point(played.x.toDouble(), played.y.toDouble())))
            assertTrue(near.distance < 0.5, "playback at $p lies on the drawn path (off by ${near.distance})")
        }

        // An edit writes the corrected path back, so the stored path and playback now agree.
        val mid = shown.handles().first { it.isAnchor }.index
        c.selectMotionPathPoint(t, motionPathHandles(t).single { it.handleIndex == mid })
        assertTrue(c.nudgeSelectedMotionPathPoint(emptySet(), 0.0, -10.0, nowMs = 0))
        val stored = assertNotNull(MotionPath.parse(store.document.slides[0].transition!!.elements["one"]!!.path!!))
        assertEquals(MotionPath.Point(600.0, 0.0), stored.end)
        assertEquals(shown.segments[1].end.y - 10.0, stored.segments[1].end.y, 1e-6)
    }
}
