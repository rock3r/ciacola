package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import kotlin.test.Test
import kotlin.test.assertEquals

/** The note about a shared duration counts only the elements that follow it. */
class SharedDurationNoteTest {

    private fun box(id: String, x: Double = 0.0, exit: UnmatchedMotion? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        magicMove = exit?.let { MagicMoveNodeMotion(exit = it) },
    )

    private fun group(id: String, child: NodeSpec, exit: UnmatchedMotion? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 300.0, 400.0, 200.0),
        stack = ContainerPayload(children = listOf(child)),
        magicMove = exit?.let { MagicMoveNodeMotion(exit = it) },
    )

    private fun controller(from: List<NodeSpec>, to: List<NodeSpec>, elements: Map<String, MagicMoveElementSpec> = emptyMap(), fadeUnmatched: Boolean = true) =
        DocumentTimelineController(
            store = DeckDocumentStore(
                DeckDocument(
                    id = "shared",
                    defaultTheme = "dark",
                    themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                    slides = listOf(
                        SlideSpec(
                            id = "a",
                            transition = TransitionSpec(
                                type = TransitionType.MagicMove,
                                durationMs = 600,
                                curve = Curve.Linear,
                                elements = elements,
                                fadeUnmatched = fadeUnmatched,
                            ),
                            nodes = from,
                        ),
                        SlideSpec(id = "b", nodes = to),
                    ),
                ),
                initialLoad = DeckLoadState.Loaded,
            ),
        )

    private fun DocumentTimelineController.note(id: String): String? {
        val bar = snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>().single { it.nodeId == id }
        return selectedTrackFacts(this, bar, id).sharedPhaseNote
    }

    /** The notes of three elements that travel, with their own timing in [elements]. */
    private fun moveNotes(vararg elements: Pair<String, MagicMoveElementSpec>): List<String?> {
        val ids = listOf("one", "two", "three")
        val c = controller(ids.map { box(it) }, ids.map { box(it, x = 400.0) }, elements.toMap())
        return ids.map { c.note(it) }
    }

    private fun moves(count: Int) = "Move duration is shared by $count elements"

    private fun exits(count: Int) = "Exit duration is shared by $count elements"

    @Test
    fun `elements without a duration of their own all share it`() {
        assertEquals(List(3) { moves(3) }, moveNotes())
        val noLength = MagicMoveElementSpec(curve = Curve.EaseOut, path = "M 0 0 L 400 0")
        assertEquals(List(3) { moves(3) }, moveNotes("two" to noLength), "its own easing keeps the shared duration")
        val leaving = controller(listOf(box("x"), box("y", exit = UnmatchedMotion(delayMs = 100))), listOf(box("z")))
        assertEquals(listOf(exits(2), exits(2)), listOf("x", "y").map { leaving.note(it) })
    }

    @Test
    fun `an element that travels for its own time is not counted`() {
        assertEquals(listOf(moves(2), moves(2)), moveNotes("two" to MagicMoveElementSpec(durationMs = 900)).let { listOf(it[0], it[2]) })
        assertEquals(moves(2), moveNotes("two" to MagicMoveElementSpec(curve = Curve.Spring(damping = 0.8, stiffness = 200.0))).first(), "a spring settles in its own time")
        val alone = moveNotes("two" to MagicMoveElementSpec(durationMs = 900), "three" to MagicMoveElementSpec(durationMs = 700))
        assertEquals(null, alone.first(), "nothing else shares it")
    }

    @Test
    fun `a selected element with its own time has no note`() {
        assertEquals(null, moveNotes("two" to MagicMoveElementSpec(durationMs = 900))[1])
    }

    @Test
    fun `an element that leaves in its own time is not counted`() {
        val c = controller(listOf(box("x"), box("y"), box("own", exit = UnmatchedMotion(durationMs = 900))), listOf(box("z")))
        assertEquals(listOf(exits(2), exits(2), null), listOf("x", "y", "own").map { c.note(it) })
    }

    @Test
    fun `an element in a container that leaves has the time of the container`() {
        val group = group("group", box("inner"), exit = UnmatchedMotion(durationMs = 900))
        val own = controller(listOf(box("x"), box("y"), group), listOf(box("z")))
        assertEquals(listOf(exits(2), null, null), listOf("x", "group", "inner").map { own.note(it) })

        // A time on the element inside never plays.
        val ignored = controller(listOf(box("x"), group("group", box("inner", exit = UnmatchedMotion(durationMs = 900)))), listOf(box("z")))
        assertEquals(List(3) { exits(3) }, listOf("x", "group", "inner").map { ignored.note(it) })
    }

    @Test
    fun `a time of its own that never plays does not count`() {
        val leaving = listOf(box("x"), box("own", exit = UnmatchedMotion(durationMs = 900)))
        val c = controller(leaving, listOf(box("z")), fadeUnmatched = false)
        assertEquals(listOf(exits(2), exits(2)), listOf("x", "own").map { c.note(it) }, "the transition cuts both")
    }

    @Test
    fun `a text with a move phase of its own is not counted`() {
        fun title(x: Double, morph: TextMorphSpec?) = NodeSpec(
            id = "title",
            frame = FrameSpec(x, 200.0, 400.0, 80.0),
            text = TextPayload(value = RichTextValue.Plain("Hello"), morph = morph),
        )
        fun notes(morph: TextMorphSpec?): List<String?> {
            val c = controller(
                listOf(box("one"), box("two"), title(0.0, morph)),
                listOf(box("one", x = 400.0), box("two", x = 400.0), title(400.0, morph)),
            )
            return listOf("one", "title").map { c.note(it) }
        }
        assertEquals(listOf(moves(3), moves(3)), notes(TextMorphSpec()))
        assertEquals(listOf(moves(2), null), notes(TextMorphSpec(phases = Phases(move = Timing(durationMs = 900)))))
    }
}
