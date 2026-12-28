package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class NodeGroupEditsTest {

    private fun box(id: String, x: Double, y: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun text(id: String, frame: FrameSpec, layout: String? = null) =
        NodeSpec(id = id, frame = frame, text = TextPayload(value = RichTextValue.Plain(id), layout = layout))

    private fun line(id: String, from: String, to: String, vararg builds: Build) =
        NodeSpec(id = id, connector = ConnectorPayload(from = from, to = to), builds = builds.toList())

    private fun stack(id: String, vararg children: NodeSpec) =
        NodeSpec(id = id, frame = FrameSpec(100.0, 50.0, 400.0, 300.0), stack = ContainerPayload(children = children.toList()))

    private fun move(beat: Int, x: JsonPrimitive, y: JsonPrimitive) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("frame") { put("x", x); put("y", y) } })

    private fun deck(vararg nodes: NodeSpec, more: List<SlideSpec> = emptyList()) = DeckDocument(
        id = "groups",
        slides = listOf(SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = nodes.toList())) + more,
    )

    private val DeckDocument.nodes: List<NodeSpec> get() = slides.first().nodes

    private fun DeckDocument.group(vararg ids: String, drawn: Map<String, FrameSpec> = emptyMap()): DeckDocument =
        assertNotNull(NodeGroupEdits.group(this, "s", ids.toSet(), drawn), "can group ${ids.toList()}").first

    private fun DeckDocument.ungroup(vararg ids: String): DeckDocument =
        assertNotNull(NodeGroupEdits.ungroup(this, "s", ids.toSet()), "can ungroup ${ids.toList()}").first

    private fun DeckDocument.canGroup(vararg ids: String) = NodeGroupEdits.canGroup(this, "s", ids.toSet())

    private fun DeckDocument.canUngroup(vararg ids: String) = NodeGroupEdits.canUngroup(this, "s", ids.toSet())

    /** Where the slide shows the element on each step. */
    private fun DeckDocument.places(id: String): List<Vec2> = (0..2).map { step ->
        val chain = assertNotNull(CrossSlideGeometry.findNodeChain(nodes, id)).map { JsonMergePatch.resolveNodeAtBeat(it, step) }
        val places = chain.map { assertNotNull(it.frame.explicitPosition) }
        Vec2(places.sumOf { it.x }, places.sumOf { it.y })
    }

    @Test
    fun `a group is the box around its elements, and they stay where they are on every step`() {
        val doc = deck(
            box("a", 100.0, 60.0, move(1, JsonPrimitive(300), JsonPrimitive(10.5)), move(2, JsonPrimitive(20), JsonPrimitive(0))),
            box("b", 200.0, 90.0, Build.Enter(beat = 1, effect = "dissolve")),
        )
        val grouped = doc.group("a", "b")
        val group = grouped.nodes.single()
        assertEquals(FrameSpec(100.0, 60.0, 180.0, 70.0), group.frame)
        assertEquals(ContainerPayload(children = group.children), group.stack, "the group draws nothing itself")
        assertTrue(group.builds.isEmpty())
        assertEquals(listOf("a", "b"), group.children.map { it.id })
        assertEquals(doc.nodes[1].builds, group.children[1].builds)
        for (id in listOf("a", "b")) assertEquals(doc.places(id), grouped.places(id), id)
    }

    @Test
    fun `the position of a group is a whole number`() {
        val group = deck(box("a", 100.4, -10.5), box("b", 200.0, 90.0)).group("a", "b").nodes.single()
        assertEquals(FrameSpec(100.0, -11.0, 180.0, 141.0), group.frame)
        assertEquals(0.4, group.children.first().frame?.x)
        assertEquals(0.5, group.children.first().frame?.y)
    }

    @Test
    fun `group and ungroup give the same document`() {
        val back = SlideSpec(
            id = "back",
            reprise = "s",
            overrides = mapOf("a" to buildJsonObject { putJsonObject("frame") { put("x", 5) } }),
        )
        val after = Build.Enter(beat = 1, effect = "dissolve", after = "a")
        val doc = deck(
            box("under", 0.0, 0.0),
            box("a", 100.4, 60.7, move(1, JsonPrimitive(300), JsonPrimitive(10.25))).copy(match = "hero"),
            box("b", 200.0, 90.0, after),
            line("ab", "a", "b"),
            box("over", 0.0, 0.0),
            more = listOf(back),
        )
        val grouped = doc.group("a", "b", "ab")
        assertEquals(JsonPrimitive(-95), (grouped.slides[1].overrides.getValue("a")["frame"] as JsonObject)["x"])
        assertEquals(doc, grouped.ungroup("group-1"))
    }

    @Test
    fun `a group takes the layer place of its topmost element`() {
        val doc = deck(box("a", 0.0, 0.0), box("between", 0.0, 0.0), box("b", 0.0, 0.0), box("top", 0.0, 0.0))
        val grouped = doc.group("b", "a")
        assertEquals(listOf("between", "group-1", "top"), grouped.nodes.map { it.id })
        assertEquals(listOf("a", "b"), grouped.nodes[1].children.map { it.id })
        assertEquals(listOf("between", "a", "b", "top"), grouped.ungroup("group-1").nodes.map { it.id })
    }

    @Test
    fun `the id of a group is new in the whole deck`() {
        val other = SlideSpec(id = "t", nodes = listOf(box("group-1", 0.0, 0.0)))
        val doc = deck(box("a", 0.0, 0.0), box("b", 0.0, 0.0), more = listOf(other))
        assertEquals("group-3", NodeGroupEdits.group(doc, "s", setOf("a", "b"), reservedIds = setOf("group-2"))?.second)
    }

    @Test
    fun `groups can be nested`() {
        val doc = deck(box("a", 100.0, 60.0), box("b", 200.0, 90.0), box("c", 20.0, 30.0))
        val nested = doc.group("a", "b").group("group-1", "c")
        assertEquals(listOf("group-1", "c"), nested.nodes.single().children.map { it.id })
        for (id in listOf("a", "b", "c")) assertEquals(doc.places(id), nested.places(id), id)
        assertEquals(doc, nested.ungroup("group-2").ungroup("group-1"))

        val inStack = deck(stack("card", box("a", 10.0, 10.0), box("b", 20.0, 20.0)))
        val grouped = inStack.group("a", "b")
        assertEquals("group-1", grouped.nodes.single().children.single().id)
        assertEquals(inStack, grouped.ungroup("group-1"))
    }

    @Test
    fun `elements without a shared free parent cannot be grouped`() {
        val doc = deck(box("a", 0.0, 0.0), stack("card", box("b", 0.0, 0.0), box("c", 0.0, 0.0)))
        assertFalse(doc.canGroup("a"))
        assertFalse(doc.canGroup("a", "b"))
        assertFalse(doc.canGroup("a", "gone"))
        assertTrue(doc.canGroup("b", "c"))
        val children = ContainerPayload(children = listOf(box("b", 0.0, 0.0), box("c", 0.0, 0.0)))
        val frame = FrameSpec(0.0, 0.0, 400.0, 300.0)
        assertFalse(deck(NodeSpec(id = "row", frame = frame, row = children)).canGroup("b", "c"))
        assertFalse(deck(NodeSpec(id = "column", frame = frame, column = children)).canGroup("b", "c"))
        assertFalse(deck(NodeSpec(id = "hugs", frame = FrameSpec(0.0, 0.0), stack = children)).canGroup("b", "c"))
        val oneByOne = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Child)
        assertFalse(deck(NodeSpec(id = "list", frame = frame, stack = children, builds = listOf(oneByOne))).canGroup("b", "c"))
    }

    @Test
    fun `an element that its parent places or sizes cannot be grouped`() {
        val b = box("b", 0.0, 0.0)
        fun canGroup(node: NodeSpec) = deck(node, b).canGroup("a", "b")
        assertTrue(canGroup(box("a", 0.0, 0.0)))
        assertFalse(canGroup(box("a", 0.0, 0.0).copy(frame = null, align = "center")))
        assertFalse(canGroup(box("a", 0.0, 0.0).copy(frame = FrameSpec(0.0, 0.0, 80.0))))
        val unplaced = Build.Change(beat = 1, set = buildJsonObject { put("frame", JsonNull) })
        assertFalse(canGroup(box("a", 0.0, 0.0, unplaced)))
        assertFalse(canGroup(box("a", 0.0, 0.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "pop")))))
        val zoomed = SlideSpec(id = "t", transition = TransitionSpec(type = TransitionType.Zoom, via = "a"))
        assertFalse(deck(box("a", 0.0, 0.0), b, more = listOf(zoomed)).canGroup("a", "b"))
    }

    @Test
    fun `text without a stored size uses its measured size`() {
        val doc = deck(text("a", FrameSpec(10.0, 10.0), TextLayouts.BOX), text("area", FrameSpec(10.0, 50.0, 100.0)))
        assertFalse(doc.canGroup("a", "area"), "the height of the text area is not known")
        val drawn = mapOf("a" to FrameSpec(w = 200.2, h = 30.0), "area" to FrameSpec(w = 100.0, h = 60.0))
        val grouped = doc.group("a", "area", drawn = drawn)
        assertEquals(FrameSpec(10.0, 10.0, 201.0, 100.0), grouped.nodes.single().frame)
        assertFalse(grouped.canUngroup("group-1"), "the height of the text area is not known")
        val (ungrouped) = assertNotNull(NodeGroupEdits.ungroup(grouped, "s", setOf("group-1"), drawn))
        assertEquals(doc.nodes[0], ungrouped.nodes[0], "a text box always follows its text")
        // It ends at the edge of the group, which can limit its height.
        assertEquals(FrameSpec(10.0, 50.0, 100.0, 60.0), ungrouped.nodes[1].frame)
    }

    @Test
    fun `a text area that the group does not limit stays without a height`() {
        val area = text("area", FrameSpec(10.0, 50.0, 100.0))
        fun ungrouped(area: NodeSpec, height: Double) =
            NodeGroupEdits.ungroup(deck(stack("g", area)), "s", setOf("g"), mapOf("area" to FrameSpec(w = 100.0, h = height)))
        assertEquals(FrameSpec(110.0, 100.0, 100.0), ungrouped(area, 60.0)?.first?.nodes?.single()?.frame)
        val changes = area.copy(builds = listOf(Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("value", "More") } })))
        assertNull(ungrouped(changes, 60.0), "its height on the other step is not known")

        val shrinks = area.copy(text = area.text?.copy(autofit = true))
        assertEquals(FrameSpec(110.0, 100.0, 100.0), ungrouped(shrinks, 60.0)?.first?.nodes?.single()?.frame)
        assertEquals(250.0, ungrouped(area, 250.0)?.first?.nodes?.single()?.frame?.h)
        val between = area.copy(frame = FrameSpec(10.0, 50.6, 100.0))
        assertEquals(249.0, ungrouped(between, 249.0)?.first?.nodes?.single()?.frame?.h, "the layout puts it at 51, so 249 are left")
        assertNull(ungrouped(shrinks, 250.0), "with a height its text would shrink")
    }

    @Test
    fun `a text area that its container limits keeps its height in a taller group`() {
        val area = text("area", FrameSpec(10.0, 0.0, 100.0))
        val low = box("low", 200.0, 150.0)
        fun grouped(area: NodeSpec, height: Double, inset: PaddingSpec? = null) = NodeGroupEdits.group(
            deck(
                stack("parent", area, low).let {
                    val padded = it.stack?.copy(padding = inset, surface = inset?.let { padding -> SurfaceSpec(padding = padding) })
                    it.copy(frame = it.frame?.copy(h = 100.0), stack = padded)
                },
            ),
            "s",
            setOf("area", "low"),
            mapOf("area" to FrameSpec(w = 100.0, h = height)),
        )?.first?.let { doc -> assertNotNull(doc.slides.single().nodes.single().children.single().children.first { it.id == "area" }.frame) }
        assertEquals(100.0, assertNotNull(grouped(area, 100.0)).h, "the container ends at 100 and the group lower")
        assertNull(assertNotNull(grouped(area, 60.0)).h, "nothing limits it")
        val between = area.copy(frame = FrameSpec(10.0, 0.6, 100.0))
        assertEquals(99.0, assertNotNull(grouped(between, 99.0)).h, "the layout puts it at 1, so 99 are left")
        val inset = PaddingSpec(top = 0.4, bottom = 0.4)
        assertEquals(98.0, assertNotNull(grouped(area, 98.0, inset)).h, "two paddings of 0.4 take 1 at the top and 1 at the bottom")
        val shrinks = area.copy(text = area.text?.copy(autofit = true))
        assertNull(grouped(shrinks, 100.0), "with a height its text would shrink")
    }

    @Test
    fun `a text area stays where it is when its container gets another height`() {
        val area = text("area", FrameSpec(10.0, 50.0, 100.0))
        val measured = mapOf("area" to FrameSpec(w = 100.0, h = 60.0))
        fun resize(vararg frame: Pair<String, Double>) =
            Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { frame.forEach { (key, value) -> put(key, value) } } })
        fun canGroup(build: Build, member: NodeSpec = area) =
            NodeGroupEdits.canGroup(deck(stack("parent", member, box("b", 200.0, 0.0)).copy(builds = listOf(build))), "s", setOf(member.id, "b"), measured)
        fun canUngroup(build: Build) =
            NodeGroupEdits.canUngroup(deck(stack("parent", stack("g", area)).copy(builds = listOf(build))), "s", setOf("g"), measured)
        assertTrue(canGroup(resize("w" to 500.0)) && canUngroup(resize("w" to 500.0)), "only another width")
        assertFalse(canGroup(resize("h" to 80.0)))
        assertFalse(canUngroup(resize("h" to 80.0)))
        assertTrue(canGroup(resize("h" to 80.0), member = box("a", 0.0, 0.0)), "an element with a height does not follow its container")
    }

    @Test
    fun `a connector whose animation depends on the size of its parent keeps the group`() {
        fun canUngroup(effect: String, to: String = "b") = deck(
            stack("g", box("a", 0.0, 0.0), box("b", 200.0, 0.0), line("l", "a", to, Build.Enter(beat = 1, effect = effect))),
            box("c", 600.0, 0.0),
        ).canUngroup("g")
        assertTrue(canUngroup("dissolve"))
        assertFalse(canUngroup("wipe"))
        assertFalse(canUngroup("dissolve", to = "c"))
    }

    @Test
    fun `a mark goes into the group with its text`() {
        val mark = NodeSpec(id = "mark", mark = MarkPayload(anchor = "a", style = MarkStyles.HIGHLIGHTER))
        val doc = deck(text("a", FrameSpec(0.0, 0.0, 100.0, 40.0)), mark, box("b", 200.0, 0.0))
        val grouped = doc.group("a", "b")
        assertEquals(listOf("a", "mark", "b"), grouped.nodes.single().children.map { it.id })
        assertEquals(doc, grouped.ungroup("group-1"))
    }

    @Test
    fun `a connector outside keeps its ends, and one inside must stay in the group while it fades`() {
        val a = box("a", 0.0, 0.0)
        val b = box("b", 200.0, 0.0)
        val c = box("c", 500.0, 0.0)
        val outside = deck(a, b, c, line("ac", "a", "c")).group("a", "b")
        assertEquals("a", outside.nodes.last().connector?.from)

        val fade = Build.Enter(beat = 1, effect = "dissolve")
        assertTrue(deck(a, b, c, line("l", "a", "b", fade)).canGroup("a", "b", "l"))
        assertTrue(deck(a, b, c, line("l", "a", "c")).canGroup("a", "b", "l"))
        assertFalse(deck(a, b, c, line("l", "a", "c", fade)).canGroup("a", "b", "l"))
        assertFalse(deck(a, b, c, line("l", "a", "b", Build.Enter(beat = 1, effect = "wipe"))).canGroup("a", "b", "l"))
        assertFalse(deck(a, b, line("l", "a", "b").copy(rotation = 10.0)).canGroup("a", "b", "l"))
    }

    @Test
    fun `a fading connector between elements outside of their frames cannot be grouped`() {
        val fade = Build.Enter(beat = 1, effect = "dissolve")
        fun canGroup(end: NodeSpec, vararg builds: Build) = deck(box("a", 0.0, 0.0), end, line("l", "a", end.id, *builds)).canGroup("a", end.id, "l")
        val b = box("b", 200.0, 0.0)
        assertTrue(canGroup(b, fade))
        val moved = listOf(b.copy(offset = Vec2(300.0, 0.0)), b.copy(rotation = 90.0), b.copy(scale = ScaleValue.Uniform(3.0)))
        for (end in moved) {
            assertTrue(canGroup(end), "without a fade nothing cuts the line off")
            assertFalse(canGroup(end, fade), "$end")
        }
    }

    @Test
    fun `a connector cannot be grouped when it fades while one of its elements moves`() {
        val fade = Build.Enter(beat = 1, effect = "dissolve")
        fun canGroup(end: Build) = deck(box("a", 0.0, 0.0), box("b", 200.0, 0.0, end), line("l", "a", "b", fade)).canGroup("a", "b", "l")
        fun path(beat: Int) = Build.Change(beat = beat, set = buildJsonObject { }, path = "M 0 0 L 300 0")
        assertTrue(canGroup(fade), "both only fade")
        assertFalse(canGroup(path(beat = 1)), "a motion path")
        assertFalse(canGroup(Build.Enter(beat = 1, effect = "moveIn")), "an entrance from the side")
        assertTrue(canGroup(path(beat = 2)), "the fade is over by then")
    }

    @Test
    fun `Magic Move still pairs the elements of a group`() {
        val next = SlideSpec(id = "t", nodes = listOf(box("a", 400.0, 0.0), box("b", 500.0, 0.0)))
        val grouped = deck(box("a", 0.0, 0.0), box("b", 100.0, 0.0), more = listOf(next)).group("a", "b")
        val pairs = CrossSlideGeometry.matchCrossSlidePairs(grouped.slides[0], grouped.slides[1], grouped.stage).pairs
        assertEquals(setOf("a", "b"), pairs.mapTo(HashSet()) { it.nodeId })

        val card = stack("card", box("a", 0.0, 0.0), box("b", 0.0, 0.0))
        val sameCard = deck(card, more = listOf(SlideSpec(id = "t", nodes = listOf(card))))
        assertFalse(sameCard.canGroup("a", "b"), "the card carries its children only when both slides have them at the same depth")
    }

    @Test
    fun `a group inside a container stays when a Magic Move carries its elements`() {
        val card = stack("card", stack("g", box("a", 0.0, 0.0)))
        assertTrue(deck(card).canUngroup("g"))
        assertFalse(deck(card, more = listOf(SlideSpec(id = "t", nodes = listOf(card)))).canUngroup("g"), "the elements would lose their partners")
    }

    @Test
    fun `a group that a particle simulation uses cannot be ungrouped`() {
        fun canUngroup(bodyNode: String) = deck(
            stack("g", box("a", 0.0, 0.0)),
            box("b", 600.0, 0.0),
            NodeSpec(
                id = "p",
                frame = FrameSpec(0.0, 0.0, 800.0, 600.0),
                particles = ParticlesPayload(
                    physics = ParticlePhysics(bodies = listOf(PhysicsBodySpec(id = "wall", shape = PhysicsBodyShapes.NODE, node = bodyNode))),
                ),
            ),
        ).canUngroup("g")
        assertTrue(canUngroup("b"))
        assertTrue(canUngroup("a"), "the simulation follows an element out of its group")
        assertFalse(canUngroup("g"), "the simulation would lose its wall")
    }

    @Test
    fun `ungroup adds the padding and the offset of the group`() {
        val group = stack("g", box("a", 10.0, 20.0, move(1, JsonPrimitive(30), JsonPrimitive(40)))).let {
            it.copy(offset = Vec2(3.0, 4.0), stack = it.stack?.copy(padding = PaddingSpec(5.0)))
        }
        val a = deck(group).ungroup("g").nodes.single()
        assertEquals(FrameSpec(118.0, 79.0, 80.0, 40.0), a.frame)
        assertEquals(move(1, JsonPrimitive(138), JsonPrimitive(99)), a.builds.single())
    }

    @Test
    fun `a group with its own looks or motion cannot be ungrouped`() {
        val plain = stack("g", box("a", 10.0, 20.0))
        val payload = assertNotNull(plain.stack)
        assertTrue(deck(plain).canUngroup("g"))
        val others = mapOf(
            "fill" to plain.copy(stack = payload.copy(surface = SurfaceSpec(fill = Fill.Solid("accent")))),
            "clip" to plain.copy(stack = payload.copy(clip = true)),
            "opacity" to plain.copy(opacity = 0.5),
            "rotation" to plain.copy(rotation = 5.0),
            "scale" to plain.copy(scale = ScaleValue.Uniform(2.0)),
            "animation" to plain.copy(builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))),
            "move" to plain.copy(builds = listOf(move(1, JsonPrimitive(1), JsonPrimitive(2)))),
            "aligned group" to plain.copy(frame = FrameSpec(w = 400.0, h = 300.0), align = "center"),
            "aligned child" to stack("g", box("a", 0.0, 0.0).copy(frame = FrameSpec(w = 80.0, h = 40.0))),
            "no stack" to box("g", 0.0, 0.0),
        )
        for ((what, node) in others) {
            assertFalse(deck(node).canUngroup("g"), what)
            assertNull(NodeGroupEdits.ungroup(deck(node), "s", setOf("g")), what)
        }
        assertFalse(deck(plain, box("b", 0.0, 0.0)).canUngroup("g", "b"), "every selected element must be a group")
        val back = SlideSpec(id = "back", reprise = "s", overrides = mapOf("g" to buildJsonObject { put("opacity", 0.5) }))
        assertFalse(deck(plain, more = listOf(back)).canUngroup("g"))
    }

    @Test
    fun `a group with a connector on it cannot be ungrouped, and a connector on its elements stays`() {
        val group = stack("g", box("a", 0.0, 0.0), box("b", 100.0, 0.0))
        val c = box("c", 600.0, 0.0)
        assertFalse(deck(group, c, line("group-line", "g", "c")).canUngroup("g"), "Ungroup would remove the connector")
        val toGroup = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("connector") { put("to", "g") } })
        assertFalse(deck(group, c, line("later", "a", "c", toGroup)).canUngroup("g"), "it ends on the group on a later step")
        assertEquals(listOf("a", "b", "c", "a-line"), deck(group, c, line("a-line", "a", "c")).ungroup("g").nodes.map { it.id })
    }
}
