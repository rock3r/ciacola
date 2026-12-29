package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The builds of a loupe hide only its lens, so what it wraps travels in a Magic Move also while the lens is hidden. */
class HiddenLensMagicMoveTest {

    private val enters = Build.Enter(beat = 1, effect = "dissolve")
    private val exits = Build.Exit(beat = 1, effect = "dissolve")

    private fun box(id: String, x: Double, y: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** A loupe over the whole stage. Its lens is on a dot at the bottom left, away from [content]. */
    private fun loupe(content: NodeSpec, vararg builds: Build) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
        loupe = LoupePayload(
            mode = LoupeModes.GLASS,
            target = "dot",
            size = 40.0,
            children = listOf(content, box("dot", 20.0, 190.0, "#0000FF")),
        ),
        builds = builds.toList(),
    )

    private fun deck(from: NodeSpec, to: NodeSpec): DeckDocument {
        fun slide(id: String, node: NodeSpec, transition: TransitionSpec? = null) = SlideSpec(
            id = id,
            background = Fill.Solid("#000000"),
            transition = transition,
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(node),
        )
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        return DeckDocument(id = "hidden-lens", stage = compactStage(400, 240), slides = listOf(slide("a", from, move), slide("b", to)))
    }

    private fun assertBoxTravels(fromBuilds: Array<Build>, toBuilds: Array<Build>, label: String) {
        val doc = deck(loupe(box("red", 40.0, 60.0, "#FF0000"), *fromBuilds), loupe(box("red", 320.0, 60.0, "#FF0000"), *toBuilds))
        val frame = DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), 0.5f)
        }
        assertColorNear(frame.pixelColor(200, 80), 255, 0, 0, label = "$label: halfway")
        assertColorNear(frame.pixelColor(60, 80), 0, 0, 0, label = "$label: the old place")
        assertColorNear(frame.pixelColor(340, 80), 0, 0, 0, label = "$label: the new place")
    }

    @Test
    fun `what a loupe wraps travels when the lens enters on a later step`() =
        assertBoxTravels(arrayOf(enters), arrayOf(enters), "a lens that enters")

    @Test
    fun `what a loupe wraps travels when the lens has left`() =
        assertBoxTravels(arrayOf(exits), emptyArray(), "a lens that has left")

    private fun assertSpecimenKeepsItsSlot(node: NodeSpec) {
        val cache = DocumentRenderCache(deck(node, node), reducedMotion = false, specimens = DeckSpecimenRegistry.Empty, themeName = null)
        val slots = listOf("a", "b").map { cache.movableSpecimenSlotKeys[MovableSpecimenKey(it, "s", "demo")] }
        assertNotNull(slots[0], "the specimen has a slot")
        assertEquals(slots[0], slots[1], "the specimen keeps its slot")
    }

    private val specimenLoupe =
        loupe(NodeSpec(id = "s", frame = FrameSpec(40.0, 60.0, 100.0, 80.0), specimen = SpecimenPayload(ref = "demo")), enters)

    @Test
    fun `a specimen in a loupe with a hidden lens keeps its state`() = assertSpecimenKeepsItsSlot(specimenLoupe)

    @Test
    fun `a specimen in a loupe with a hidden lens in a travelling group keeps its state`() = assertSpecimenKeepsItsSlot(
        NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = listOf(specimenLoupe))),
    )
}
