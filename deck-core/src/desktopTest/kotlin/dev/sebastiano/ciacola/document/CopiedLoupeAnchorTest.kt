package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The anchor of a glass loupe is a point on the slide: the lens of a moved copy is over the copy, not over the original. */
class CopiedLoupeAnchorTest {

    private val target = NodeSpec(
        id = "target",
        frame = FrameSpec(100.0, 100.0, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    /** Its anchor is (320, 220), then (400, 260) on step 1, then the centre of its target on step 2. */
    private val lens = NodeSpec(
        id = "lens",
        frame = FrameSpec(200.0, 100.0, 300.0, 300.0),
        loupe = LoupePayload(target = "target", mode = LoupeModes.GLASS, anchor = Vec2(320.0, 220.0), children = listOf(target)),
        builds = listOf(anchorOn(1, """{"x":400,"y":260}"""), anchorOn(2, "null")),
    )

    private fun anchorOn(beat: Int, anchor: String) =
        Build.Change(beat = beat, set = Json.parseToJsonElement("""{"loupe":{"anchor":$anchor}}""").jsonObject)

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "copied-loupe",
        slides = listOf("s0", "s1").map { id ->
            SlideSpec(id = id, beats = List(3) { BeatSpec() }, nodes = if (id == "s0") nodes.toList() else emptyList())
        },
    )

    private fun NodeSpec.anchors(): List<Vec2?> = (0..2).map { JsonMergePatch.resolveNodeAtBeat(this, it).loupe?.anchor }

    private fun DeckDocument.copy(id: String, slideId: String = "s0") = slides.single { it.id == slideId }.nodes.single { it.id == id }

    @Test
    fun `the lens of a duplicate moves with it on every step`() {
        val copy = DeckStructureEdits.duplicateNodes(deck(lens), "s0", listOf("lens"), 24.0, 10.0).first.copy("lens-copy")
        assertEquals(listOf(Vec2(344.0, 230.0), Vec2(424.0, 270.0), null), copy.anchors())
    }

    @Test
    fun `the lens of a pasted loupe moves with it on every step`() {
        // The loupe is 300 by 300 around (350, 250), so the paste moves it by (50, 150).
        val pasted = DeckStructureEdits.insertCopiedNodes(deck(lens), "s1", listOf(lens), targetStagePoint = 400.0 to 400.0, sourceSlideId = "s0")
        assertEquals(listOf(Vec2(370.0, 370.0), Vec2(450.0, 410.0), null), pasted.first.copy("lens", "s1").anchors())
    }

    @Test
    fun `the lens stays when the copy is pasted in the same place`() {
        val pasted = DeckStructureEdits.insertCopiedNodes(deck(lens), "s1", listOf(lens), sourceSlideId = "s0")
        assertEquals(lens.anchors(), pasted.first.copy("lens", "s1").anchors())
    }

    @Test
    fun `the lens of a loupe in a copied group moves with the group`() {
        val group = NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 600.0, 600.0), stack = ContainerPayload(children = listOf(lens)))
        val copy = DeckStructureEdits.duplicateNodes(deck(group), "s0", listOf("group"), 24.0, 10.0).first.copy("group-copy")
        assertEquals(listOf(Vec2(344.0, 230.0), Vec2(424.0, 270.0), null), copy.children.single().anchors())
    }

    @Test
    fun `the lens of a duplicate moves with it when its alignment places it`() {
        // It is drawn at the centre of the slide, and a later step aligns it elsewhere, so the copy moves by its offset.
        val aligned = lens.copy(
            frame = FrameSpec(w = 300.0, h = 300.0),
            align = "center",
            builds = lens.builds + Build.Change(beat = 2, set = Json.parseToJsonElement("""{"align":"topStart"}""").jsonObject),
        )
        val drawn = mapOf("lens" to FrameSpec(810.0, 390.0, 300.0, 300.0))
        val copy = DeckStructureEdits.duplicateNodes(deck(aligned), "s0", listOf("lens"), 24.0, 10.0, drawnFrames = drawn).first.copy("lens-copy")
        assertEquals(Vec2(24.0, 10.0), copy.offset)
        assertEquals(listOf(Vec2(344.0, 230.0), Vec2(424.0, 270.0), null), copy.anchors())
    }

    @Test
    fun `the lens of a duplicate stays when a row places the copy`() {
        val inRow = lens.copy(frame = FrameSpec(w = 300.0, h = 300.0))
        val row = NodeSpec(id = "row", frame = FrameSpec(0.0, 0.0, 900.0, 300.0), row = ContainerPayload(children = listOf(inRow)))
        val copied = DeckStructureEdits.duplicateNodes(deck(row), "s0", listOf("lens"), 24.0, 10.0).first
        assertEquals(lens.anchors(), copied.copy("row").children.single { it.id == "lens-copy" }.anchors())
    }
}
