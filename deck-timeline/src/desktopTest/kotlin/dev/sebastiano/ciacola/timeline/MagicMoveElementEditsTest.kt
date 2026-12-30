package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio edits that give one Magic Move element its own delay, duration, easing and path. */
class MagicMoveElementEditsTest {

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun deck(transition: TransitionSpec = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear)) =
        DeckDocument(
            id = "mm",
            title = "Magic Move",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "a", transition = transition, nodes = listOf(box("one", 0.0, 100.0), box("two", 0.0, 200.0), box("three", 0.0, 300.0))),
                SlideSpec(id = "b", nodes = listOf(box("one", 400.0, 100.0), box("two", 400.0, 200.0), box("three", 400.0, 300.0))),
            ),
        )

    private fun DocumentTimelineController.moveRef(id: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.fromSlideId == "a" && it.nodeId == id && it.magicMoveElement() != null }

    private fun setup(doc: DeckDocument = deck()): Pair<DeckDocumentStore, DocumentTimelineController> {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        return store to DocumentTimelineController(store = store)
    }

    private val DeckDocumentStore.transition get() = document.slides[0].transition!!

    @Test
    fun resizingOneMoveBarWritesOnlyThatElement() {
        val (store, c) = setup()
        assertTrue(c.resizeTrackBarDuration(c.moveRef("two"), 900, useActiveGesture = false))
        assertEquals(600, store.transition.durationMs, "The shared duration is untouched")
        assertEquals(mapOf("two" to MagicMoveElementSpec(durationMs = 900)), store.transition.elements)
        assertEquals(900, c.moveRef("two").trackPlan.durationMs)
        assertEquals(600, c.moveRef("one").trackPlan.durationMs)
        assertTrue("· Own move ·" in c.snapshot.snapshot.tracks.single { it.trackId == c.moveRef("two").trackId }.label)

        store.undo()
        assertEquals(emptyMap(), store.transition.elements, "One resize is one undo step")
    }

    @Test
    fun changingOneMoveBarsCurveWritesOnlyThatElement() {
        val (store, c) = setup()
        assertTrue(c.updateTrackCurve(c.moveRef("one"), Curve.EaseOut, useActiveGesture = false))
        assertEquals(Curve.Linear, store.transition.curve)
        assertEquals(MagicMoveElementSpec(curve = Curve.EaseOut), store.transition.elements["one"])
        assertEquals(Curve.EaseOut, c.moveRef("one").trackPlan.curve)
        assertEquals(Curve.Linear, c.moveRef("three").trackPlan.curve)
    }

    @Test
    fun draggingAMoveBarWritesTheManualDelay() {
        val (store, c) = setup()
        assertTrue(c.dragTrackBarStart(c.moveRef("three"), 250, useActiveGesture = false))
        assertEquals(250, store.transition.stagger?.manual?.get("three"))
        assertEquals(emptyMap(), store.transition.elements, "A delay is not a second field")
        assertEquals(250, c.moveRef("three").trackPlan.startMs)
    }

    @Test
    fun resetRemovesDelayAndOverridesInOneStep() {
        val (store, c) = setup()
        c.dragTrackBarStart(c.moveRef("two"), 200, useActiveGesture = false)
        c.resizeTrackBarDuration(c.moveRef("two"), 800, useActiveGesture = false)
        MagicMoveElementEdits.setPath(c, c.moveRef("two"), "M 0 0 L 400 0", useActiveGesture = false)
        assertTrue(hasOwnMoveTiming(store.transition, "two"))

        assertTrue(MagicMoveElementEdits.resetToTransition(c, c.moveRef("two")))
        assertNull(store.transition.elements["two"])
        assertNull(store.transition.stagger?.manual?.get("two"))
        assertTrue("· Move ·" in c.snapshot.snapshot.tracks.single { it.trackId == c.moveRef("two").trackId }.label)

        store.undo()
        assertEquals(200, store.transition.stagger?.manual?.get("two"), "Undo restores everything at once")
        assertEquals(MagicMoveElementSpec(durationMs = 800, path = "M 0 0 L 400 0"), store.transition.elements["two"])
    }

    @Test
    fun clearingTheLastOverrideRemovesTheEntry() {
        val (store, c) = setup()
        MagicMoveElementEdits.setCurve(c, c.moveRef("one"), Curve.EaseIn, useActiveGesture = false)
        MagicMoveElementEdits.setCurve(c, c.moveRef("one"), null, useActiveGesture = false)
        assertEquals(emptyMap(), store.transition.elements, "An empty entry is never saved")
    }

    @Test
    fun arcPresetsPeakAtTheirHeightAndReadBack() {
        for ((dx, dy) in listOf(400.0 to 0.0, 300.0 to -200.0, 0.0 to 250.0)) {
            for (preset in listOf(MagicMovePathPreset.ArcUp, MagicMovePathPreset.ArcDown)) {
                val path = assertNotNull(MagicMovePathPresets.build(preset, dx, dy, 90))
                val cubic = MotionPath.parse(path)!!.segments.filterIsInstance<MotionPath.Segment.Cubic>().single()
                assertEquals(dx, cubic.end.x, 0.05)
                assertEquals(dy, cubic.end.y, 0.05)
                // The cubic's middle point: (c1 + c2) · 3/8 + end / 8, starting at the origin.
                val midX = (cubic.c1.x + cubic.c2.x) * 3 / 8 + cubic.end.x / 8
                val midY = (cubic.c1.y + cubic.c2.y) * 3 / 8 + cubic.end.y / 8
                val len = kotlin.math.hypot(dx, dy)
                val distance = abs(midX * dy - midY * dx) / len
                assertEquals(90.0, distance, 0.2, "$preset ($dx, $dy)")
                assertEquals(MagicMovePathShape(preset, 90), MagicMovePathPresets.read(path, dx, dy))
            }
        }
        // "Up" bends towards the top of the stage for a horizontal move.
        val up = MotionPath.parse(MagicMovePathPresets.build(MagicMovePathPreset.ArcUp, 400.0, 0.0, 100)!!)!!
        assertTrue(up.segments.filterIsInstance<MotionPath.Segment.Cubic>().single().c1.y < 0)
    }

    @Test
    fun anArcKeepsItsPresetAndHeightWhenTheElementMovesAfterwards() {
        for (preset in listOf(MagicMovePathPreset.ArcUp, MagicMovePathPreset.ArcDown)) {
            val path = assertNotNull(MagicMovePathPresets.build(preset, 400.0, 0.0, 150))
            assertEquals(MagicMovePathShape(preset, 150), magicMovePathShape(path, 400.0, 0.0))
            assertEquals(MagicMovePathShape(preset, 150), magicMovePathShape(path, 600.0, 200.0), "The element moved later")
        }
        assertEquals(MagicMovePathPreset.Straight, magicMovePathShape(null, 600.0, 200.0).preset)
        assertEquals(MagicMovePathPreset.Custom, magicMovePathShape("M 0 0 L 200 50 L 400 0", 600.0, 200.0).preset)
        assertEquals(MagicMovePathPreset.Custom, magicMovePathShape("garbage", 600.0, 200.0).preset)
    }

    @Test
    fun pathsThePaneDidNotWriteReadAsCustom() {
        assertEquals(MagicMovePathPreset.Straight, MagicMovePathPresets.read(null, 400.0, 0.0).preset)
        assertEquals(MagicMovePathPreset.Custom, MagicMovePathPresets.read("M 0 0 L 200 50 L 400 0", 400.0, 0.0).preset)
        assertEquals(MagicMovePathPreset.Custom, MagicMovePathPresets.read("garbage", 400.0, 0.0).preset)
        assertNull(MagicMovePathPresets.build(MagicMovePathPreset.ArcUp, 0.0, 0.0, 100), "No arc for an element that does not move")
        assertNull(MagicMovePathPresets.build(MagicMovePathPreset.Straight, 400.0, 0.0, 100))
    }

    @Test
    fun aTurnedTextBoxHasTheMoveThatItsFramesGive() {
        // A text box stores no height, so only the layout knows the point it turns about.
        fun title(x: Double, y: Double) = NodeSpec(
            id = "one",
            frame = FrameSpec(x = x, y = y, w = 300.0),
            rotation = 30.0,
            text = TextPayload(value = RichTextValue.Plain("Title"), layout = TextLayouts.BOX),
        )
        val doc = deck().let { d ->
            d.copy(slides = listOf(d.slides[0].copy(nodes = listOf(title(100.0, 50.0))), d.slides[1].copy(nodes = listOf(title(500.0, 250.0)))))
        }
        val (dx, dy) = assertNotNull(MagicMovePathPresets.displacement(doc, "a", "b", "one"))
        assertEquals(400.0, dx, 1e-6)
        assertEquals(200.0, dy, 1e-6)
        val (_, c) = setup(doc)
        val preview = assertNotNull(magicMoveStagePreview(c.store.document, c.activeThemeName, c.moveRef("one")))
        assertEquals(400f, preview.end.x - preview.start.x, 0.01f)
        assertEquals(200f, preview.end.y - preview.start.y, 0.01f)
        // The stage editor offers the same move.
        val end = assertNotNull(magicMoveEditTarget(c.store.document, c.activeThemeName, MagicMovePathRef("a", "b", "one"), readOnly = false)?.straightEnd)
        assertEquals(400.0, end.x, 1e-6)
        assertEquals(200.0, end.y, 1e-6)
    }

    private fun previewOf(from: NodeSpec, to: NodeSpec): MagicMoveStagePreview? {
        val doc = deck().let { d -> d.copy(slides = listOf(d.slides[0].copy(nodes = listOf(from)), d.slides[1].copy(nodes = listOf(to)))) }
        val (_, c) = setup(doc)
        return magicMoveStagePreview(c.store.document, c.activeThemeName, c.moveRef("one"))
    }

    @Test
    fun anElementThatOnlyLayoutPlacesHasNoStagePreview() {
        val placed = box("one", 400.0, 100.0)
        val centred = placed.copy(frame = FrameSpec(w = 80.0, h = 40.0), align = "center")
        assertNull(previewOf(placed, centred), "The end is unknown")
        assertNull(previewOf(centred, placed), "The start is unknown")
        assertNull(previewOf(placed, centred.copy(align = null, offset = Vec2(60.0, 0.0))), "The offset moves it out of the corner")
    }

    @Test
    fun anElementWithoutAPositionInTheCornerOfTheSlideKeepsItsStagePreview() {
        // A full-slide element often has a size only: the default place is the top left corner.
        val full = box("one", 0.0, 0.0).copy(frame = FrameSpec(w = 1920.0, h = 1080.0))
        val preview = assertNotNull(previewOf(full, box("one", 400.0, 100.0)))
        assertEquals(Offset(960f, 540f), preview.start)
        assertEquals(Offset(440f, 120f), preview.end)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun stagePreviewUsesLaidOutCentresAndTheRealPath() = runComposeUiTest {
        // "one" sits in a padded column on slide a, so its raw frame is not where it is drawn.
        val nested = deck().let { d ->
            val group = NodeSpec(
                id = "group",
                frame = FrameSpec(100.0, 50.0, 300.0, 200.0),
                stack = ContainerPayload(children = listOf(box("one", 20.0, 10.0))),
            )
            d.copy(slides = listOf(d.slides[0].copy(nodes = listOf(group)), d.slides[1].copy(nodes = listOf(box("one", 400.0, 100.0)))))
        }
        val (_, c) = setup(nested)
        val preview = assertNotNull(magicMoveStagePreview(c.store.document, c.activeThemeName, c.moveRef("one")), "preview")
        assertEquals(Offset(160f, 80f), preview.start, "Group origin + child frame + half the size")
        assertEquals(Offset(440f, 120f), preview.end)
        assertNull(preview.pathData)

        assertNull(stagePathFrom("not a path", preview.start, preview.end, 1f, 1f), "A bad path draws straight")
        val arc = assertNotNull(stagePathFrom("M 0 0 C 0 -200 280 -160 280 40", preview.start, preview.end, 1f, 1f), "arc")
        val bounds = arc.getBounds()
        assertTrue(bounds.top < preview.start.y - 100f, "The preview bends upward: $bounds")
    }
}
