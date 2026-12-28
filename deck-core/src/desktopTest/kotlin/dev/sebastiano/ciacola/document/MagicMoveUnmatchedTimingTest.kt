package dev.sebastiano.ciacola.document

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A node's own `magicMove` exit / enter timing: JSON shape, planning, lint and node edits. */
class MagicMoveUnmatchedTimingTest {

    private fun box(id: String, x: Double, y: Double = 100.0, motion: MagicMoveNodeMotion? = null) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 200.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), magicMove = motion)

    private val transition = TransitionSpec(
        type = TransitionType.MagicMove,
        durationMs = 740,
        curve = Curve.EaseInOut,
        phases = Phases(
            exit = Timing(durationMs = 270, curve = Curve.Preset("keynote.fadeMoveExit")),
            enter = Timing(delayMs = 280, durationMs = 400, curve = Curve.Preset("keynote.fadeMovePos")),
        ),
        stagger = Stagger(order = StaggerOrder.ReadingOrder, totalMs = 100),
        unmatchedExit = "fadeMove",
        unmatchedEnter = "fadeMove",
        direction = "up",
    )

    /** The talk deck's s64 → s65 shape: one shared node, two leaving, two arriving. */
    private fun deck(
        t: TransitionSpec = transition,
        hook: MagicMoveNodeMotion? = null,
        old: MagicMoveNodeMotion? = null,
    ) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "unmatched-timing",
        slides = listOf(
            SlideSpec(
                id = "s64",
                beats = listOf(BeatSpec()),
                transition = t,
                nodes = listOf(box("shared", 100.0), box("old", 600.0, motion = old), box("old2", 600.0, 400.0)),
            ),
            SlideSpec(
                id = "s65",
                beats = listOf(BeatSpec()),
                nodes = listOf(box("shared", 900.0), box("hook", 128.0, 200.0, motion = hook), box("twin", 460.0, 430.0)),
            ),
        ),
    )

    private fun plan(d: DeckDocument) = SegmentPlanner.planTransition(d, "s64", "s65")

    private fun SegmentPlan.track(id: String, kind: TrackKind) = tracks.single { it.nodeId == id && it.kind == kind }

    @Test
    fun `a node without its own timing keeps the transition's phase exactly`() {
        val bare = plan(deck())
        // An effect-only override (the talk deck's shape) changes the look, never the timing.
        val effectOnly = plan(
            deck(
                hook = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "fadeMove", direction = "up")),
                old = MagicMoveNodeMotion(exit = UnmatchedMotion(effect = "moveIn", direction = "left")),
            ),
        )
        assertEquals(bare, effectOnly)
        val hook = bare.track("hook", TrackKind.TransitionEnter)
        assertEquals(280, hook.startMs, "Enter phase delay plus the first stagger rank")
        assertEquals(400, hook.durationMs)
        assertEquals(Curve.Preset("keynote.fadeMovePos"), hook.curve)
        assertEquals(270, bare.track("old", TrackKind.TransitionExit).durationMs)
    }

    @Test
    fun `the children of a container take no place in the stagger order`() {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(100.0, 100.0, 300.0, 300.0),
            column = ContainerPayload(children = listOf("one", "two", "three").map { NodeSpec(id = it, shape = ShapePayload(geometry = ShapeGeometry.Rect)) }),
        )
        fun plan(from: List<NodeSpec>, to: List<NodeSpec>, stagger: Stagger) = SegmentPlanner.planTransition(
            DeckDocument(
                format = CURRENT_DECK_FORMAT_VERSION,
                id = "nested-stagger",
                slides = listOf(
                    SlideSpec(id = "s64", transition = transition.copy(stagger = stagger), nodes = from),
                    SlideSpec(id = "s65", nodes = to),
                ),
            ),
            "s64",
            "s65",
        )
        val withCard = listOf(card, box("after", 900.0))
        for (stagger in listOf(Stagger(ms = 100), Stagger(totalMs = 100))) {
            for ((kind, planned) in listOf(
                TrackKind.TransitionEnter to plan(emptyList(), withCard, stagger),
                TrackKind.TransitionExit to plan(withCard, emptyList(), stagger),
            )) {
                val start = planned.track("card", kind).startMs
                assertEquals(start + 100, planned.track("after", kind).startMs, "$kind, $stagger")
                for (child in listOf("one", "two", "three")) assertEquals(start, planned.track(child, kind).startMs, "$kind of $child")
            }
        }
    }

    @Test
    fun `own delay duration and curve replace the phase for that node only`() {
        val own = UnmatchedMotion(delayMs = 500, durationMs = 900, curve = Curve.EaseOut)
        val bare = plan(deck())
        val planned = plan(deck(hook = MagicMoveNodeMotion(enter = own)))
        val hook = planned.track("hook", TrackKind.TransitionEnter)
        val stagger = bare.track("hook", TrackKind.TransitionEnter).startMs - 280
        assertEquals(500 + stagger, hook.startMs, "Its own delay replaces the phase delay; the stagger offset still adds")
        assertEquals(900, hook.durationMs)
        assertEquals(Curve.EaseOut, hook.curve)
        // The other newcomer and the leaving objects keep the transition's timing.
        assertEquals(bare.track("twin", TrackKind.TransitionEnter), planned.track("twin", TrackKind.TransitionEnter))
        assertEquals(bare.track("old", TrackKind.TransitionExit), planned.track("old", TrackKind.TransitionExit))
        // A segment ends when its last object does.
        assertEquals(planned.tracks.maxOf { it.endMs }, planned.segmentMs)
    }

    @Test
    fun `each own field is optional and stagger manual still places the node`() {
        val delayOnly = plan(deck(old = MagicMoveNodeMotion(exit = UnmatchedMotion(delayMs = 120))))
        val old = delayOnly.track("old", TrackKind.TransitionExit)
        assertEquals(270, old.durationMs, "Duration stays the phase's")
        assertEquals(Curve.Preset("keynote.fadeMoveExit"), old.curve)

        val manual = transition.copy(stagger = transition.stagger!!.copy(manual = mapOf("old" to 60)))
        val placed = plan(deck(t = manual, old = MagicMoveNodeMotion(exit = UnmatchedMotion(delayMs = 120, curve = Curve.Linear))))
        assertEquals(180, placed.track("old", TrackKind.TransitionExit).startMs, "Own delay 120 + manual stagger offset 60")
        assertEquals(Curve.Linear, placed.track("old", TrackKind.TransitionExit).curve)

        // A transition delay still comes first.
        val delayed = plan(deck(t = transition.copy(delayMs = 50), hook = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 0))))
        assertEquals(50, delayed.track("hook", TrackKind.TransitionEnter).startMs)
    }

    @Test
    fun `a spring settles in its own time and a cut ignores own timing`() {
        val spring = Curve.Spring(damping = 0.7, stiffness = 300.0)
        val sprung = plan(deck(hook = MagicMoveNodeMotion(enter = UnmatchedMotion(curve = spring, durationMs = 50))))
        assertEquals(CurveEvaluator.springSettleDurationMs(0.7, 300.0), sprung.track("hook", TrackKind.TransitionEnter).durationMs)

        val cut = transition.copy(fadeUnmatched = false)
        assertEquals(
            plan(deck(t = cut)),
            plan(deck(t = cut, hook = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 400, durationMs = 900)))),
            "Without fadeUnmatched every unmatched object cuts at the same moments",
        )
    }

    @Test
    fun `the talk deck's magicMove shape and the new timing fields round-trip`() {
        val talkShape = """
            {"format":$CURRENT_DECK_FORMAT_VERSION,"id":"talk","slides":[{"id":"s65","beats":[{}],"nodes":[
             {"id":"s65:hook","magicMove":{"enter":{"effect":"fadeMove","direction":"up","args":{"distance":80}}},
              "frame":{"x":128,"y":200,"w":1664,"h":110},"text":{"value":"Remember the hidden twin?"}}]}]}
        """.trimIndent()
        val talk = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(talkShape)).document
        val motion = assertNotNull(talk.slides.single().nodes.single().magicMove?.enter)
        assertEquals("fadeMove", motion.effect)
        assertEquals(null, motion.delayMs)
        val reprinted = CanonicalJson.print(talk)
        assertFalse("delayMs" in reprinted || "durationMs" in reprinted || "curve" in reprinted, "Unset fields stay out of the JSON: $reprinted")
        assertEquals(talk, assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(reprinted)).document)

        val timed = deck(hook = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 90, durationMs = 300, curve = Curve.EaseIn)))
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(timed))).document
        assertEquals(timed.slides[1].nodes[1].magicMove, decoded.slides[1].nodes[1].magicMove)
        // A timing-only side (no effect of its own) is valid.
        val timingOnly = deck(hook = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 90)))
        assertTrue(DeckDocumentCodec.validate(timingOnly).none { it.code.startsWith("NODE_MAGIC_MOVE") })
    }

    @Test
    fun `own timing is linted like any other timing`() {
        fun codes(m: UnmatchedMotion) = DeckDocumentCodec.validate(deck(hook = MagicMoveNodeMotion(enter = m))).map { it.code }
        assertTrue("NEGATIVE_DELAY_MS" in codes(UnmatchedMotion(delayMs = -1)))
        assertTrue("NEGATIVE_DURATION_MS" in codes(UnmatchedMotion(durationMs = -5)))
        assertTrue("UNKNOWN_CURVE_PRESET" in codes(UnmatchedMotion(curve = Curve.Preset("wobbly"))))
    }

    @Test
    fun `existing decks load and re-encode without any magicMove field`() {
        val dir = listOf(File("docs/decks"), File("../docs/decks")).first { it.isDirectory }
        val decks = dir.listFiles { f -> f.name.endsWith(".deck.json") }.orEmpty()
        assertTrue(decks.isNotEmpty())
        for (file in decks) {
            val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()), file.name).document
            val printed = CanonicalJson.print(doc)
            assertFalse(Regex("\"magicMove\"\\s*:").containsMatchIn(printed), "${file.name} gained a magicMove field")
            val again = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), file.name).document
            assertEquals(printed, CanonicalJson.print(again), file.name)
        }
    }

    @Test
    fun `renaming or rekeying a node keeps its own motion and stagger offset`() {
        val own = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "moveIn", delayMs = 200))
        val manual = transition.copy(stagger = transition.stagger!!.copy(manual = mapOf("hook" to 40)))
        val renamed = NodeKeyEdits.renameNode(deck(t = manual, hook = own), "s65", "hook", "title")
        val title = renamed.slides[1].nodes.single { it.id == "title" }
        assertEquals(own, title.magicMove)
        assertEquals(mapOf("title" to 40), renamed.slides[0].transition?.stagger?.manual)
        assertEquals(240, plan(renamed).track("title", TrackKind.TransitionEnter).startMs)

        val keyed = NodeKeyEdits.setMatchKey(deck(hook = own), "s65", "hook", "hero")
        assertEquals(own, keyed.slides[1].nodes.single { it.id == "hook" }.magicMove)

        val (duplicated, copyId) = DeckSlideEdits.duplicateSlide(deck(hook = own), "s65")
        assertEquals(own, duplicated.slides.single { it.id == copyId }.nodes[1].magicMove)
    }

    @Test
    fun `a node nested in an unmatched container ignores its own motion and follows the container`() {
        // An unmatched column arrives on s65 holding a child with a 1000 ms delay of its own. Playback
        // draws the child with the column, so the planner must not give its bar a timing of its own.
        val child = box("child", 0.0, motion = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 1000, durationMs = 900)))
        val column = NodeSpec(id = "column", frame = FrameSpec(1200.0, 600.0, 300.0, 300.0), stack = ContainerPayload(children = listOf(child)))
        val withColumn = deck().let { d -> d.copy(slides = listOf(d.slides[0], d.slides[1].copy(nodes = d.slides[1].nodes + column))) }
        val planned = plan(withColumn)
        val bare = plan(withColumn.copy(slides = listOf(withColumn.slides[0], withColumn.slides[1].copy(nodes = d1Nodes(withColumn)))))
        assertEquals(bare.track("child", TrackKind.TransitionEnter), planned.track("child", TrackKind.TransitionEnter))
        assertEquals(bare.segmentMs, planned.segmentMs, "A nested override never lengthens the transition")
        assertEquals(
            planned.track("column", TrackKind.TransitionEnter).copy(nodeId = "child"),
            planned.track("child", TrackKind.TransitionEnter),
            "The child's bar is the column's, as playback carries it",
        )
        assertFalse(MagicMoveUnmatchedTiming.playsOwnMotion(withColumn.slides[1], "child"))
        assertTrue(MagicMoveUnmatchedTiming.playsOwnMotion(withColumn.slides[1], "column"))

        val issues = DeckDocumentCodec.validate(withColumn).filter { it.code.startsWith("NODE_MAGIC_MOVE") }
        assertEquals(listOf("NODE_MAGIC_MOVE_NESTED"), issues.map { it.code })
        assertEquals("s65/child/magicMove/enter", issues.single().address)
    }

    /** s65's nodes with the nested child's own motion removed. */
    private fun d1Nodes(d: DeckDocument): List<NodeSpec> = d.slides[1].nodes.map { n ->
        if (n.id != "column") n else n.copy(stack = n.stack!!.copy(children = n.stack!!.children.map { it.copy(magicMove = null) }))
    }

    @Test
    fun `a carried descendant takes its container's own timing and never outlasts it`() {
        // From an empty slide to a stack arriving in 100 ms with one plain child: the child arrives
        // with the stack, so its bar matches the stack's and the transition ends at 100 ms.
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
            stack = ContainerPayload(children = listOf(box("child", 0.0))),
            magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(durationMs = 100)),
        )
        val d = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "carried",
            slides = listOf(
                SlideSpec(id = "s64", beats = listOf(BeatSpec()), transition = TransitionSpec(type = TransitionType.MagicMove)),
                SlideSpec(id = "s65", beats = listOf(BeatSpec()), nodes = listOf(stack)),
            ),
        )
        val planned = plan(d)
        val container = planned.track("stack", TrackKind.TransitionEnter)
        assertEquals(100, container.durationMs)
        assertEquals(container.copy(nodeId = "child"), planned.track("child", TrackKind.TransitionEnter))
        assertEquals(100, planned.segmentMs)

        // Exits too: a leaving stack with a 900 ms delay carries its child out with it.
        val leaving = stack.copy(magicMove = MagicMoveNodeMotion(exit = UnmatchedMotion(delayMs = 900)))
        val out = plan(d.copy(slides = listOf(d.slides[0].copy(nodes = listOf(leaving)), d.slides[1].copy(nodes = emptyList()))))
        assertEquals(900, out.track("stack", TrackKind.TransitionExit).startMs)
        assertEquals(out.track("stack", TrackKind.TransitionExit).copy(nodeId = "child"), out.track("child", TrackKind.TransitionExit))
    }

    @Test
    fun `the segment waits for new code inside a moving container, not for code that changes`() {
        fun slide(id: String, code: String, t: TransitionSpec? = null, codeId: String = "code") = SlideSpec(
            id = id,
            beats = listOf(BeatSpec()),
            transition = t,
            nodes = listOf(
                NodeSpec(
                    id = "group",
                    frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
                    stack = ContainerPayload(
                        children = listOf(NodeSpec(id = codeId, frame = FrameSpec(0.0, 0.0, 200.0, 100.0), code = CodePayload(value = code))),
                    ),
                ),
            ),
        )
        val late = transition.copy(phases = Phases(enter = Timing(delayMs = 900, durationMs = 400)))
        fun segmentMs(toCode: String, toId: String = "code") =
            plan(DeckDocument(id = "code", slides = listOf(slide("s64", "a", late), slide("s65", toCode, codeId = toId)))).segmentMs
        assertEquals(740, segmentMs("a"), "the same code travels with the container")
        assertEquals(740, segmentMs("b"), "code that changes travels with it too")
        assertEquals(1300, segmentMs("b", toId = "other"), "another code element fades in on the enter phase")
    }
}
