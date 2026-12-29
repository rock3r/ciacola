package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `by` delivery support, its whole-node fallback and `stagger.reverse` across units and orders. */
class PieceDeliveryTest {

    private fun doc(node: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "delivery",
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun text(value: String, vararg builds: Build) = NodeSpec(
        id = "t",
        frame = FrameSpec(0.0, 0.0, 800.0, 400.0),
        text = TextPayload(value = RichTextValue.Plain(value)),
        builds = builds.toList(),
    )

    private fun stack(vararg builds: Build) = NodeSpec(
        id = "box",
        frame = FrameSpec(0.0, 0.0, 800.0, 600.0),
        stack = ContainerPayload(
            children = listOf(
            // Document order a, b, c; on stage c is top-left, a top-right, b bottom.
            NodeSpec(id = "a", frame = FrameSpec(500.0, 0.0, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain("A"))),
            NodeSpec(id = "b", frame = FrameSpec(0.0, 400.0, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain("B"))),
            NodeSpec(id = "c", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain("C"))),
            ),
        ),
        builds = builds.toList(),
    )

    private fun track(node: NodeSpec): TrackPlan = SegmentPlanner.planSegment(doc(node), "s0", beat = 1).tracks.single { it.nodeId == node.id }

    private fun starts(node: NodeSpec): Map<String, Int> = track(node).pieces!!.slots.associate { it.address to it.startMs }

    private fun build(kind: String, by: DeliveryBy, stagger: Stagger?, effect: String = "dissolve"): Build = when (kind) {
        "enter" -> Build.Enter(beat = 1, effect = effect, by = by, stagger = stagger, durationMs = 300)
        "exit" -> Build.Exit(beat = 1, effect = effect, by = by, stagger = stagger, durationMs = 300)
        else -> Build.Emphasis(beat = 1, effect = effect, by = by, stagger = stagger, durationMs = 300)
    }

    @Test
    fun `reverse mirrors piece offsets for enter, exit and emphasis across text units`() {
        val units = mapOf(
            DeliveryBy.Word to "one two three four",
            DeliveryBy.Character to "abcd",
            DeliveryBy.Paragraph to "first\nsecond\nthird\nfourth",
        )
        for (kind in listOf("enter", "exit", "emphasis")) {
            for ((by, value) in units) {
                val forward = starts(text(value, build(kind, by, Stagger(ms = 50))))
                val reversed = starts(text(value, build(kind, by, Stagger(ms = 50, reverse = true))))
                assertEquals(forward.keys, reversed.keys)
                val n = forward.size
                assertEquals(listOf(0, 50, 100, 150), forward.values.toList().take(4), "$kind $by")
                for ((i, address) in forward.keys.withIndex()) {
                    assertEquals((n - 1 - i) * 50, reversed.getValue(address), "$kind $by $address")
                }
            }
        }
    }

    @Test
    fun `reverse flips line ranks for top-to-bottom text`() {
        val value = "a b\nc d"
        val forward = starts(text(value, build("enter", DeliveryBy.Word, Stagger(ms = 100, order = StaggerOrder.TopToBottom))))
        val reversed = starts(text(value, build("enter", DeliveryBy.Word, Stagger(ms = 100, order = StaggerOrder.TopToBottom, reverse = true))))
        assertEquals(listOf(0, 0, 100, 100), forward.values.toList())
        assertEquals(listOf(100, 100, 0, 0), reversed.values.toList())
    }

    @Test
    fun `children follow every stagger order and reverse flips it`() {
        fun order(o: StaggerOrder, reverse: Boolean = false) =
            starts(stack(build("enter", DeliveryBy.Child, Stagger(ms = 100, order = o, reverse = reverse))))
        assertEquals(mapOf("a" to 0, "b" to 100, "c" to 200), order(StaggerOrder.Document))
        assertEquals(mapOf("a" to 200, "b" to 100, "c" to 0), order(StaggerOrder.Document, reverse = true))
        // Top row (a, c share y) before b.
        assertEquals(mapOf("a" to 0, "b" to 100, "c" to 0), order(StaggerOrder.TopToBottom))
        assertEquals(mapOf("a" to 100, "b" to 0, "c" to 100), order(StaggerOrder.TopToBottom, reverse = true))
        // Left column (b, c share x) before a.
        assertEquals(mapOf("a" to 100, "b" to 0, "c" to 0), order(StaggerOrder.LeftToRight))
        assertEquals(mapOf("a" to 0, "b" to 100, "c" to 100), order(StaggerOrder.LeftToRight, reverse = true))
        // Rows top to bottom, each left to right: c, a, b.
        assertEquals(mapOf("a" to 100, "b" to 200, "c" to 0), order(StaggerOrder.ReadingOrder))
        assertEquals(mapOf("a" to 100, "b" to 0, "c" to 200), order(StaggerOrder.ReadingOrder, reverse = true))
        // The same holds for exits and emphasis.
        for (kind in listOf("exit", "emphasis")) {
            assertEquals(
                mapOf("a" to 100, "b" to 0, "c" to 200),
                starts(stack(build(kind, DeliveryBy.Child, Stagger(ms = 100, order = StaggerOrder.ReadingOrder, reverse = true)))),
            )
        }
    }

    private fun NodeSpec.withChildren(change: (NodeSpec) -> NodeSpec): NodeSpec =
        copy(stack = stack!!.copy(children = stack!!.children.map(change)))

    @Test
    fun `a child that is off the slide for the whole step takes no turn`() {
        val order = Stagger(ms = 100)
        // `b` comes in on a later step, so `c` follows `a` with no gap.
        val later = stack(build("enter", DeliveryBy.Child, order))
            .withChildren { if (it.id == "b") it.copy(builds = listOf(Build.Enter(beat = 2, effect = "dissolve"))) else it }
        assertEquals(mapOf("a" to 0, "c" to 100), starts(later))
        assertEquals(400, track(later).durationMs)
        // `a` left on an earlier step, so the others start at once, in every order.
        for (o in listOf(StaggerOrder.Document, StaggerOrder.ReadingOrder)) {
            val left = stack(build("exit", DeliveryBy.Child, order.copy(order = o)))
                .withChildren { if (it.id == "a") it.copy(builds = listOf(Build.Exit(beat = 0, effect = "dissolve"))) else it }
            assertEquals(setOf(0, 100), starts(left).values.toSet(), "$o")
            assertEquals(setOf("b", "c"), starts(left).keys, "$o")
        }
        // A child that comes in or leaves on the step itself keeps its turn.
        for (own in listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Exit(beat = 1, effect = "dissolve"))) {
            val same = stack(build("enter", DeliveryBy.Child, order)).withChildren { if (it.id == "b") it.copy(builds = listOf(own)) else it }
            assertEquals(mapOf("a" to 0, "b" to 100, "c" to 200), starts(same))
        }
    }

    @Test
    fun `a connector and a mark take their turn at the elements they belong to`() {
        fun box(id: String, x: Double, y: Double) =
            NodeSpec(id = id, frame = FrameSpec(x, y, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain(id)))
        fun order(o: StaggerOrder, vararg children: NodeSpec) = starts(
            NodeSpec(
                id = "box",
                frame = FrameSpec(50.0, 50.0, 800.0, 600.0),
                stack = ContainerPayload(children = children.toList()),
                builds = listOf(build("enter", DeliveryBy.Child, Stagger(ms = 100, order = o))),
            ),
        )
        val line = NodeSpec(id = "line", connector = ConnectorPayload(from = "one", to = "two"))
        val mark = NodeSpec(id = "mark", mark = MarkPayload(anchor = "two"))

        val row = arrayOf(line, mark, box("one", 100.0, 100.0), box("two", 500.0, 100.0))
        val inOrder = mapOf("one" to 0, "line" to 100, "two" to 200, "mark" to 200)
        assertEquals(inOrder, order(StaggerOrder.LeftToRight, *row))
        assertEquals(inOrder, order(StaggerOrder.ReadingOrder, *row))
        val column = arrayOf(line, mark, box("one", 100.0, 100.0), box("two", 100.0, 400.0))
        assertEquals(inOrder, order(StaggerOrder.TopToBottom, *column))
        // With one end outside the group, the line goes with the end inside it.
        val oneEnd = line.copy(connector = ConnectorPayload(from = "one", to = "elsewhere"))
        assertEquals(
            mapOf("line" to 0, "one" to 0, "two" to 100),
            order(StaggerOrder.LeftToRight, oneEnd, box("one", 100.0, 100.0), box("two", 500.0, 100.0)),
        )
    }

    @Test
    fun `a connector and a mark on the slide take their turn at the elements they belong to`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)
        val nodes = listOf(
            NodeSpec(id = "line", connector = ConnectorPayload(from = "one", to = "two")),
            NodeSpec(id = "mark", mark = MarkPayload(anchor = "two")),
            NodeSpec(id = "one", frame = FrameSpec(100.0, 100.0, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain("1"))),
            NodeSpec(id = "two", frame = FrameSpec(500.0, 100.0, 100.0, 100.0), text = TextPayload(value = RichTextValue.Plain("2"))),
        )
        val order = Stagger(ms = 100, order = StaggerOrder.LeftToRight)
        val inOrder = mapOf("one" to 0, "line" to 100, "two" to 200, "mark" to 200)
        fun startsOf(plan: SegmentPlan) = plan.tracks.associate { it.nodeId to it.startMs }

        val steps = DeckDocument(
            id = "d",
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec(stagger = order)), nodes = nodes.map { it.copy(builds = listOf(enter)) })),
        )
        assertEquals(inOrder, startsOf(SegmentPlanner.planSegment(steps, "s0", beat = 1)))

        // In a Magic Move, the elements without a partner arrive, or leave, one after the other.
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 300, stagger = order)
        fun slides(first: List<NodeSpec>, second: List<NodeSpec>) = DeckDocument(
            id = "d",
            slides = listOf(SlideSpec(id = "s0", transition = move, nodes = first), SlideSpec(id = "s1", nodes = second)),
        )
        for (deck in listOf(slides(emptyList(), nodes), slides(nodes, emptyList()))) {
            val starts = startsOf(SegmentPlanner.planTransition(deck, "s0", "s1"))
            assertEquals(inOrder, starts.mapValues { it.value - starts.values.min() })
        }
    }

    @Test
    fun `an element that is placed by its align takes its turn where the stage shows it`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)
        fun label(id: String, frame: FrameSpec?, align: String? = null) =
            NodeSpec(id = id, frame = frame, align = align, text = TextPayload(value = RichTextValue.Plain(id)))
        // The footer is first in the list, at the bottom of the slide, and its frame has no position.
        val nodes = listOf(
            label("footer", FrameSpec(w = 600.0, h = 60.0), align = "bottomCenter"),
            label("title", FrameSpec(120.0, 80.0, 1000.0, 120.0)),
            label("body", FrameSpec(120.0, 300.0, 1000.0, 400.0)),
        )
        val inOrder = mapOf("title" to 0, "body" to 100, "footer" to 200)
        for (order in listOf(StaggerOrder.TopToBottom, StaggerOrder.ReadingOrder)) {
            val stagger = Stagger(ms = 100, order = order)
            val steps = DeckDocument(
                id = "d",
                slides = listOf(
                    SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec(stagger = stagger)), nodes = nodes.map { it.copy(builds = listOf(enter)) }),
                ),
            )
            assertEquals(inOrder, SegmentPlanner.planSegment(steps, "s0", beat = 1).tracks.associate { it.nodeId to it.startMs }, "$order")

            // The same three in a stack that brings its children in one by one. The stack fills the slide.
            val group = NodeSpec(
                id = "box",
                stack = ContainerPayload(children = nodes),
                builds = listOf(build("enter", DeliveryBy.Child, stagger)),
            )
            assertEquals(inOrder, starts(group), "$order in a stack")
        }
    }

    @Test
    fun `an aligned element takes its turn in the room that its stack has`() {
        fun label(id: String, frame: FrameSpec, align: String? = null, builds: List<Build> = emptyList()) =
            NodeSpec(id = id, frame = frame, align = align, text = TextPayload(value = RichTextValue.Plain(id)), builds = builds)
        // The stack starts at y 800 and has no height, so it ends at the bottom of the slide and its middle is at y 940.
        val enter = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300))
        val low = NodeSpec(
            id = "low",
            frame = FrameSpec(x = 0.0, y = 800.0, w = 600.0),
            stack = ContainerPayload(children = listOf(label("middle", FrameSpec(w = 100.0, h = 60.0), align = "center", builds = enter))),
        )
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 100, order = StaggerOrder.TopToBottom))),
                    nodes = listOf(label("bottom", FrameSpec(700.0, 1000.0, 200.0, 60.0), builds = enter), low),
                ),
            ),
        )
        assertEquals(mapOf("middle" to 0, "bottom" to 100), SegmentPlanner.planSegment(deck, "s0", beat = 1).tracks.associate { it.nodeId to it.startMs })

        // The inner stack fills the outer one, which is 400 wide. So its middle is left of x 200.
        val inner = NodeSpec(
            id = "inner",
            stack = ContainerPayload(children = listOf(label("right", FrameSpec(200.0, 0.0, 100.0, 60.0)), label("center", FrameSpec(w = 100.0, h = 60.0), align = "center"))),
            builds = listOf(build("enter", DeliveryBy.Child, Stagger(ms = 100, order = StaggerOrder.LeftToRight))),
        )
        val outer = NodeSpec(id = "outer", frame = FrameSpec(0.0, 0.0, 400.0, 400.0), stack = ContainerPayload(children = listOf(inner)))
        val nested = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(outer))))
        val pieces = SegmentPlanner.planSegment(nested, "s0", beat = 1).tracks.single { it.nodeId == "inner" }.pieces!!
        assertEquals(mapOf("center" to 0, "right" to 100), pieces.slots.associate { it.address to it.startMs })
    }

    @Test
    fun `reverse flips ranks before the distribution`() {
        val value = "a b c d e"
        fun offsets(distribution: StaggerDistribution, reverse: Boolean, seed: Int = 1) = starts(
            text(value, build("enter", DeliveryBy.Word, Stagger(ms = 100, distribution = distribution, reverse = reverse, seed = seed))),
        ).values.toList()
        // Symmetric distributions look the same either way.
        assertEquals(offsets(StaggerDistribution.FromCenter, false), offsets(StaggerDistribution.FromCenter, true))
        assertEquals(offsets(StaggerDistribution.FromEdges, false), offsets(StaggerDistribution.FromEdges, true))
        assertEquals(listOf(400, 300, 200, 100, 0), offsets(StaggerDistribution.Linear, true))
        // Random + reverse mirrors the seeded offsets and stays deterministic.
        val random = offsets(StaggerDistribution.Random, false, seed = 7)
        val randomReversed = offsets(StaggerDistribution.Random, true, seed = 7)
        assertEquals(random.reversed(), randomReversed)
        assertEquals(randomReversed, offsets(StaggerDistribution.Random, true, seed = 7))
        assertNotEquals(randomReversed, offsets(StaggerDistribution.Random, true, seed = 8))
    }

    @Test
    fun `keyboard exits still backspace and reverse types them away from the start`() {
        val exit = starts(text("abc", build("exit", DeliveryBy.Character, null, effect = "keyboard")))
        // Backspacing: the last character goes first.
        assertTrue(exit.values.first() > exit.values.last(), "$exit")
        assertEquals(0, exit.values.last())
        val reversedExit = starts(text("abc", build("exit", DeliveryBy.Character, Stagger(reverse = true), effect = "keyboard")))
        assertEquals(0, reversedExit.values.first())
    }

    @Test
    fun `keyboard on whole text is typed character by character`() {
        // Without a duration the typing speed sets the length: one keystroke per character.
        val typed = track(text("abcd", Build.Enter(beat = 1, effect = "keyboard")))
        val slots = typed.pieces!!.slots
        assertEquals(4, slots.size)
        assertEquals(0, slots.first().startMs)
        assertTrue(slots.zipWithNext().all { (a, b) -> b.startMs > a.startMs }, "$slots")
        // A duration fits the keystrokes into it: the last one ends with the build.
        val fitted = track(text("abcd", Build.Enter(beat = 1, effect = "keyboard", durationMs = 1000)))
        assertEquals(1000, fitted.pieces!!.spanMs)
        assertEquals(1000, fitted.endMs - fitted.startMs)
        // A single character has one keystroke at 0: it still lasts the whole duration.
        val single = track(text("a", Build.Enter(beat = 1, effect = "keyboard", durationMs = 1000)))
        assertEquals(1000, single.pieces!!.spanMs)
        assertEquals(1000, single.endMs - single.startMs)
    }

    @Test
    fun `repeater presets play on the whole node`() {
        for (by in listOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character)) {
            val depth = track(text("ab cd", Build.Emphasis(beat = 1, effect = "depthStack", by = by)))
            assertNull(depth.pieces, "$by")
        }
    }

    @Test
    fun `units a node or effect cannot split fall back to whole-node timing`() {
        val shape = NodeSpec(id = "s", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val wordOnShape = track(shape.copy(builds = listOf(build("enter", DeliveryBy.Word, Stagger(ms = 50)))))
        assertNull(wordOnShape.pieces)
        assertEquals(300, wordOnShape.durationMs)

        val childOnText = track(text("abc", build("enter", DeliveryBy.Child, Stagger(ms = 50))))
        assertNull(childOnText.pieces)
        assertEquals(300, childOnText.durationMs)

        val sparkleByWord = track(text("one two", build("enter", DeliveryBy.Word, Stagger(ms = 50), effect = "sparkle")))
        assertNull(sparkleByWord.pieces)
        assertEquals(300, sparkleByWord.durationMs)

        val emptyText = track(text("", build("enter", DeliveryBy.Word, Stagger(ms = 50))))
        assertNull(emptyText.pieces)
        assertEquals(300, emptyText.durationMs)

        // Content effects still play per child.
        assertEquals(3, track(stack(build("enter", DeliveryBy.Child, Stagger(ms = 50), effect = "sparkle"))).pieces!!.slots.size)
    }

    @Test
    fun `lint names unsupported units and reverse without a spread`() {
        fun issues(node: NodeSpec) = DeckDocumentCodec.validate(doc(node))
        val shape = NodeSpec(
            id = "s",
            frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(build("enter", DeliveryBy.Word, null)),
        )
        val unsupported = issues(shape).single { it.code == "BUILD_BY_UNSUPPORTED" }
        assertEquals(IssueSeverity.LintWarning, unsupported.severity)
        assertTrue("whole node" in unsupported.message, unsupported.message)
        assertTrue(issues(text("a b", build("enter", DeliveryBy.Word, null, effect = "shimmer"))).any { it.code == "BUILD_BY_UNSUPPORTED" })
        assertTrue(issues(text("a b", build("enter", DeliveryBy.Word, null))).none { it.code == "BUILD_BY_UNSUPPORTED" })
        assertTrue(issues(stack(build("enter", DeliveryBy.Child, null))).none { it.code == "BUILD_BY_UNSUPPORTED" })

        val noSpread = issues(text("a b", build("enter", DeliveryBy.Word, Stagger(reverse = true))))
        assertTrue(noSpread.any { it.code == "STAGGER_REVERSE_NO_SPREAD" && it.severity == IssueSeverity.LintWarning }, "$noSpread")
        assertTrue(issues(text("a b", build("enter", DeliveryBy.Word, Stagger(totalMs = 200, reverse = true)))).none { it.code == "STAGGER_REVERSE_NO_SPREAD" })
        // `keyboard` spaces its own keystrokes, so reverse alone still means something.
        assertTrue(issues(text("ab", build("exit", DeliveryBy.Character, Stagger(reverse = true), effect = "keyboard"))).none { it.code == "STAGGER_REVERSE_NO_SPREAD" })
    }

    @Test
    fun `text pieces are those of the text when the build starts`() {
        fun change(value: String) = Build.Change(beat = 1, set = JsonObject(mapOf("text" to JsonObject(mapOf("value" to JsonPrimitive(value))))))
        fun words(kind: String, vararg builds: Build): Int {
            val plan = SegmentPlanner.planSegment(doc(text("one two", *builds)), "s0", beat = 1)
            val expected = mapOf("enter" to TrackKind.Enter, "exit" to TrackKind.Exit, "emphasis" to TrackKind.Emphasis).getValue(kind)
            return plan.tracks.single { it.kind == expected }.pieces!!.slots.size
        }
        for (kind in listOf("enter", "exit", "emphasis")) {
            val byWord = build(kind, DeliveryBy.Word, Stagger(ms = 50))
            assertEquals(4, words(kind, change("a b c d"), byWord), "$kind after the change")
            assertEquals(2, words(kind, byWord, change("a b c d")), "$kind before the change")
        }
    }
}
