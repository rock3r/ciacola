package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Renaming a node id with its references, and the Magic Move `match` key edits and suggestions. */
class NodeKeyEditsTest {

    private fun box(id: String, match: String? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds,
    )

    private fun zoomNode(id: String, target: String) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 400.0, 225.0),
        zoom = ZoomPayload(target = target),
    )

    /** A hub with a zoom node and a box referenced from everywhere a node id can be referenced. */
    private fun referenceDeck(): DeckDocument = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "refs",
        loopPeriodsMs = mapOf("hub/old/time" to 4000L, "hub/other/time" to 3000L),
        loopConfigs = mapOf("hub/old/time" to LoopConfigSpec(pauseMs = 100L)),
        slides = listOf(
            SlideSpec(
                id = "hub",
                beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 40, manual = mapOf("old" to 120)))),
                nodes = listOf(
                    box("old", builds = listOf(Build.Enter(beat = 1, id = "in", effect = "dissolve"))),
                    box("other", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "old#in"))),
                    box("third", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "old"))),
                    NodeSpec(id = "link", connector = ConnectorPayload(from = "old", to = "other")),
                    NodeSpec(id = "lens", loupe = LoupePayload(target = "inner", children = listOf(box("inner")))),
                    zoomNode("old-zoom", target = "section"),
                ),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "old-zoom"),
            ),
            SlideSpec(
                id = "section",
                nodes = listOf(box("body")),
                transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "old-zoom"),
            ),
            SlideSpec(
                id = "hub-2",
                reprise = "hub",
                overrides = mapOf("old-zoom" to kotlinx.serialization.json.buildJsonObject { }),
                transition = TransitionSpec(type = TransitionType.MagicMove, text = emptyMap()),
            ),
        ),
    )

    @Test
    fun `rename updates after links, connectors, manual stagger and loop keys in one document`() {
        val doc = referenceDeck()
        val renamed = NodeKeyEdits.renameNode(doc, "hub", "old", "hero")
        val hub = renamed.slides.first { it.id == "hub" }
        val ids = hub.nodes.map { it.id }
        assertTrue("hero" in ids && "old" !in ids)
        assertEquals("hero#in", hub.nodes.first { it.id == "other" }.builds.single().after)
        assertEquals("hero", hub.nodes.first { it.id == "third" }.builds.single().after)
        assertEquals("hero", hub.nodes.first { it.id == "link" }.connector!!.from)
        assertEquals(mapOf("hero" to 120), hub.beats[1].stagger!!.manual)
        assertEquals(setOf("hub/hero/time", "hub/other/time"), renamed.loopPeriodsMs.keys)
        assertEquals(setOf("hub/hero/time"), renamed.loopConfigs.keys)
        // The renamed deck still validates without dangling references.
        val codes = DeckDocumentCodec.validate(renamed).map { it.code }
        assertFalse(codes.any { it.startsWith("DANGLING") }, "unexpected issues: $codes")
    }

    @Test
    fun `rename follows zoom via on the hub, the zoom out into it, and reprise overrides`() {
        val renamed = NodeKeyEdits.renameNode(referenceDeck(), "hub", "old-zoom", "to-section")
        val hub = renamed.slides.first { it.id == "hub" }
        assertEquals("to-section", hub.transition!!.via)
        // The section zooms out into the reprise, which shows the hub's nodes.
        assertEquals("to-section", renamed.slides.first { it.id == "section" }.transition!!.via)
        assertEquals(setOf("to-section"), renamed.slides.first { it.id == "hub-2" }.overrides.keys)
    }

    @Test
    fun `rename follows a loupe target and nested children`() {
        val renamed = NodeKeyEdits.renameNode(referenceDeck(), "hub", "inner", "detail")
        val lens = renamed.slides.first().nodes.first { it.id == "lens" }
        assertEquals("detail", lens.loupe!!.target)
        assertEquals(listOf("detail"), lens.children.map { it.id })
    }

    @Test
    fun `id problems are blank, reserved characters and duplicates on the slide only`() {
        val doc = referenceDeck()
        assertEquals(NodeIdProblem.Blank, NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "  "))
        assertEquals(NodeIdProblem.ReservedCharacter, NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "a#b"))
        assertEquals(NodeIdProblem.ReservedCharacter, NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "a/b"))
        assertEquals(NodeIdProblem.Duplicate, NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "other"))
        // Nested ids count too.
        assertEquals(NodeIdProblem.Duplicate, NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "inner"))
        // The same id on another slide is allowed: that is how unkeyed nodes pair.
        assertNull(NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "body"))
        assertNull(NodeKeyEdits.nodeIdProblem(doc, "hub", "old", "old"))
        // An invalid rename leaves the document as it is.
        assertSame(doc, NodeKeyEdits.renameNode(doc, "hub", "old", "other"))
    }

    @Test
    fun `a rename and its undo are recognised, with the reprises that show the element`() {
        val doc = referenceDeck()
        for ((from, to) in listOf("old" to "hero", "old-zoom" to "to-section", "inner" to "detail")) {
            val renamed = NodeKeyEdits.renameNode(doc, "hub", from, to)
            assertEquals(NodeRename(setOf("hub", "hub-2"), from, to), NodeKeyEdits.renameBetween(doc, renamed))
            assertEquals(NodeRename(setOf("hub", "hub-2"), to, from), NodeKeyEdits.renameBetween(renamed, doc))
        }
    }

    @Test
    fun `the undo of a rename is recognised when a reference already had the new id`() {
        val base = referenceDeck()
        // A delay that a deleted element left behind: the way back does not make this document again.
        val doc = base.copy(
            slides = base.slides.map { s ->
                if (s.id == "hub") s.copy(beats = s.beats + BeatSpec(stagger = Stagger(ms = 40, manual = mapOf("hero" to 7)))) else s
            },
        )
        val renamed = NodeKeyEdits.renameNode(doc, "hub", "old", "hero")
        assertEquals(NodeRename(setOf("hub", "hub-2"), "hero", "old"), NodeKeyEdits.renameBetween(renamed, doc))
    }

    @Test
    fun `one id that goes while another comes is not always a rename`() {
        val doc = referenceDeck()
        fun DeckDocument.withHub(edit: (SlideSpec) -> SlideSpec) = copy(slides = slides.map { if (it.id == "hub") edit(it) else it })
        val replaced = doc.withHub { s -> s.copy(nodes = s.nodes.filter { it.id != "third" } + box("new")) }
        assertNull(NodeKeyEdits.renameBetween(doc, replaced), "another element took its place")
        val renamedAndMore = NodeKeyEdits.renameNode(doc, "hub", "old", "hero").withHub { it.copy(title = "New title") }
        assertNull(NodeKeyEdits.renameBetween(doc, renamedAndMore), "the change did more than rename")
        assertNull(NodeKeyEdits.renameBetween(doc, doc))
    }

    @Test
    fun `rename is one undoable store edit`() {
        val store = DeckDocumentStore(initialDocument = referenceDeck(), initialLoad = DeckLoadState.Loaded)
        assertTrue(store.edit("Rename element id") { NodeKeyEdits.renameNode(it, "hub", "old", "hero") })
        assertEquals(listOf("Rename element id"), store.undoHistoryLabels())
        store.undo()
        assertTrue(store.document.slides.first().nodes.any { it.id == "old" })
        assertEquals(setOf("hub/old/time", "hub/other/time"), store.document.loopPeriodsMs.keys)
    }

    private fun pairingDeck(): DeckDocument = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "pairs",
        slides = listOf(
            SlideSpec(id = "a", nodes = listOf(box("logo"), box("title", match = "hero")), transition = TransitionSpec(type = TransitionType.MagicMove)),
            SlideSpec(id = "skip", skipped = true, nodes = listOf(box("hidden"))),
            SlideSpec(id = "b", nodes = listOf(box("card"), box("logo")), transition = TransitionSpec(type = TransitionType.Dissolve)),
            SlideSpec(id = "c", nodes = listOf(box("footer", match = "foot"))),
        ),
    )

    @Test
    fun `suggestions list neighbour keys and ids, Magic Move first, without the pair it already has`() {
        val suggestions = NodeKeyEdits.matchSuggestions(pairingDeck(), "b", "card")
        assertEquals(listOf("hero", "logo", "foot"), suggestions.map { it.key })
        val hero = suggestions.first()
        assertTrue(hero.keyed && hero.magicMove && hero.neighbour == MatchNeighbour.Previous && hero.slideIndex == 0)
        val foot = suggestions.last()
        assertTrue(foot.keyed && !foot.magicMove && foot.neighbour == MatchNeighbour.Next)
        // The skipped slide is not a neighbour.
        assertFalse(suggestions.any { it.slideId == "skip" })
        // "logo" on b already pairs with "logo" on a by id, so it is not offered to itself. "foot" on c
        // is not offered either: keying "logo" as "foot" would break that working pair with slide a.
        // "hero" replaces it, in the same transition, which is what picking a partner means.
        assertEquals(listOf("hero"), NodeKeyEdits.matchSuggestions(pairingDeck(), "b", "logo").map { it.key })
    }

    @Test
    fun `suggestions number their slide among the slides that play`() {
        val fromB = NodeKeyEdits.matchSuggestions(pairingDeck(), "c", "footer").filter { it.slideId == "b" }
        assertTrue(fromB.isNotEmpty())
        // b is the second slide that plays: the skipped slide before it has no number.
        assertEquals(setOf(1), fromB.map { it.slideIndex }.toSet())
    }

    @Test
    fun `picking a keyed suggestion sets the key, an unkeyed one keys both nodes so they pair`() {
        val doc = pairingDeck()
        val suggestions = NodeKeyEdits.matchSuggestions(doc, "b", "card")
        val keyed = NodeKeyEdits.pairWith(doc, "b", "card", suggestions.first { it.key == "hero" })
        assertEquals("hero", keyed.slides[2].nodes.first { it.id == "card" }.match)
        assertEquals(CrossSlideGeometry.matchCrossSlidePairs(keyed.slides[0], keyed.slides[2]).pairs.map { it.fromNodeId to it.nodeId }.toSet(), setOf("title" to "card", "logo" to "logo"))

        val byId = NodeKeyEdits.pairWith(doc, "b", "card", suggestions.first { it.key == "logo" })
        assertEquals("logo", byId.slides[2].nodes.first { it.id == "card" }.match)
        assertEquals("logo", byId.slides[0].nodes.first { it.id == "logo" }.match)
        assertTrue(CrossSlideGeometry.matchCrossSlidePairs(byId.slides[0], byId.slides[2]).pairs.any { it.fromNodeId == "logo" && it.nodeId == "card" })
    }

    @Test
    fun `rename moves an incoming text morph by its destination id even when the source has the same id`() {
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "morph",
            slides = listOf(
                SlideSpec(
                    id = "from",
                    nodes = listOf(box("old", match = "k")),
                    transition = TransitionSpec(type = TransitionType.MagicMove, text = mapOf("old" to TextMorphSpec())),
                ),
                SlideSpec(id = "to", nodes = listOf(box("old", match = "k"))),
            ),
        )
        // Renaming the destination moves the morph settings, which are keyed by the destination id.
        val renamedTo = NodeKeyEdits.renameNode(doc, "to", "old", "hero")
        assertEquals(setOf("hero"), renamedTo.slides[0].transition!!.text.keys)
        assertEquals(listOf("old"), renamedTo.slides[0].nodes.map { it.id })
        // Renaming the source leaves them, because they still name the node on the next slide.
        val renamedFrom = NodeKeyEdits.renameNode(doc, "from", "old", "hero")
        assertEquals(setOf("old"), renamedFrom.slides[0].transition!!.text.keys)
    }

    @Test
    fun `renaming a Magic Move destination keeps its own duration, easing and path`() {
        val own = MagicMoveElementSpec(durationMs = 1600, curve = Curve.EaseOut, path = "M0,0 C100,-80 300,-80 400,0")
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "elements",
            slides = listOf(
                SlideSpec(
                    id = "from",
                    nodes = listOf(box("old", match = "k")),
                    transition = TransitionSpec(type = TransitionType.MagicMove, elements = mapOf("old" to own)),
                ),
                SlideSpec(id = "to", nodes = listOf(box("old", match = "k"))),
            ),
        )
        // The overrides are keyed by the destination id, so they follow a rename on the arriving slide.
        val renamedTo = NodeKeyEdits.renameNode(doc, "to", "old", "hero")
        assertEquals(mapOf("hero" to own), renamedTo.slides[0].transition!!.elements)
        // Renaming the source leaves them, because they still name the node on the next slide.
        val renamedFrom = NodeKeyEdits.renameNode(doc, "from", "old", "hero")
        assertEquals(mapOf("old" to own), renamedFrom.slides[0].transition!!.elements)
    }

    @Test
    fun `a reprise neighbour offers only keys it already has, and pairing never half-applies`() {
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "reprise",
            slides = listOf(
                SlideSpec(id = "hub", nodes = listOf(box("logo"), box("title", match = "hero"))),
                SlideSpec(id = "b", nodes = listOf(box("card")), transition = TransitionSpec(type = TransitionType.MagicMove)),
                SlideSpec(id = "hub-2", reprise = "hub"),
            ),
        )
        val next = NodeKeyEdits.matchSuggestions(doc, "b", "card").filter { it.slideId == "hub-2" }
        assertEquals(listOf("hero"), next.map { it.key })
        assertTrue(next.single().keyed)
        // An unkeyed reprise node cannot take a key, so pairing with one changes nothing.
        val unkeyed = MatchSuggestion("logo", "hub-2", 2, "logo", keyed = false, neighbour = MatchNeighbour.Next, magicMove = true)
        assertSame(doc, NodeKeyEdits.pairWith(doc, "b", "card", unkeyed))
    }

    @Test
    fun `rename follows references inside change patches on later beats`() {
        fun change(set: String) = Build.Change(beat = 1, set = Json.parseToJsonElement(set).jsonObject)
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "patches",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        box("old"),
                        box("other"),
                        NodeSpec(
                            id = "link",
                            connector = ConnectorPayload(from = "other", to = "other"),
                            builds = listOf(change("""{"connector":{"from":"old","to":"other"}}""")),
                        ),
                        NodeSpec(
                            id = "lens",
                            loupe = LoupePayload(target = "inner", children = listOf(box("inner"))),
                            builds = listOf(change("""{"loupe":{"target":"old"},"title":"old"}""")),
                        ),
                        box(
                            "fx",
                            builds = listOf(
                                change(
                                    """{"particles":{"fields":[{"id":"f","kind":"attractor","target":"old"}],""" +
                                        """"physics":{"bodies":[{"id":"b","node":"old","text":"other"}]}}}""",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val renamed = NodeKeyEdits.renameNode(doc, "s", "old", "hero").slides.single().nodes.associateBy { it.id }
        fun set(id: String) = (renamed.getValue(id).builds.single() as Build.Change).set
        val connector = set("link").getValue("connector").jsonObject
        assertEquals("hero", connector.getValue("from").jsonPrimitive.content)
        assertEquals("other", connector.getValue("to").jsonPrimitive.content)
        assertEquals("hero", set("lens").getValue("loupe").jsonObject.getValue("target").jsonPrimitive.content)
        // A value that is not a reference keeps its text.
        assertEquals("old", set("lens").getValue("title").jsonPrimitive.content)
        val particles = set("fx").getValue("particles").jsonObject
        assertEquals("hero", particles.getValue("fields").jsonArray.single().jsonObject.getValue("target").jsonPrimitive.content)
        val body = particles.getValue("physics").jsonObject.getValue("bodies").jsonArray.single().jsonObject
        assertEquals("hero", body.getValue("node").jsonPrimitive.content)
        assertEquals("other", body.getValue("text").jsonPrimitive.content)
    }

    /**
     * Every place the schema can name a node id, all naming "old". After the rename, the only "old"
     * left in the whole document is a `match` key, which is a pairing key and not a reference.
     */
    @Test
    fun `rename reaches every reference site in the schema`() {
        fun json(text: String) = Json.parseToJsonElement(text).jsonObject
        fun change(set: String) = Build.Change(beat = 1, set = json(set))
        val particles = ParticlesPayload(
            fields = listOf(ParticleFieldSpec(id = "f", kind = "goal", target = "old")),
            physics = ParticlePhysics(
                bodies = listOf(PhysicsBodySpec(id = "t", shape = "text", text = "old"), PhysicsBodySpec(id = "n", shape = "node", node = "old")),
            ),
        )
        val nodePatch = """{"connector":{"from":"old","to":"old"},"loupe":{"target":"old"},""" +
            """"particles":{"fields":[{"id":"f","kind":"goal","target":"old"}],"physics":{"bodies":[{"id":"n","shape":"node","node":"old","text":"old"}]}},""" +
            """"builds":[{"kind":"enter","beat":1,"effect":"dissolve","after":"old#in"},{"kind":"change","beat":1,"set":{"connector":{"from":"old","to":"a"}}}],""" +
            """"stack":{"children":[{"id":"kid","connector":{"from":"old","to":"a"}}]}}"""
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "everywhere",
            loopPeriodsMs = mapOf("hub/old/t" to 1000L, "hub-2/old/t" to 1000L),
            loopConfigs = mapOf("hub/old/t" to LoopConfigSpec(pauseMs = 1L)),
            slides = listOf(
                SlideSpec(
                    id = "prev",
                    nodes = listOf(box("p", match = "old")),
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        text = mapOf("old" to TextMorphSpec()),
                        stagger = Stagger(ms = 10, manual = mapOf("old" to 5)),
                    ),
                ),
                SlideSpec(
                    id = "hub",
                    beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 10, manual = mapOf("old" to 5)))),
                    nodes = listOf(
                        zoomNode("old", target = "section").copy(builds = listOf(Build.Enter(beat = 1, id = "in", effect = "dissolve"))),
                        box("a", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "old#in"))),
                        box("b", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "old"), change(nodePatch))),
                        NodeSpec(id = "link", connector = ConnectorPayload(from = "old", to = "a")),
                        NodeSpec(id = "lens", loupe = LoupePayload(target = "old", children = listOf(box("inner")))),
                        NodeSpec(id = "fx", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), particles = particles),
                    ),
                    transition = TransitionSpec(type = TransitionType.Zoom, via = "old", stagger = Stagger(ms = 10, manual = mapOf("old" to 5))),
                ),
                SlideSpec(id = "section", nodes = listOf(box("body")), transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "old")),
                SlideSpec(
                    id = "hub-2",
                    reprise = "hub",
                    beats = listOf(BeatSpec(stagger = Stagger(ms = 10, manual = mapOf("old" to 5)))),
                    overrides = mapOf("old" to json("""{"opacity":0.5}"""), "b" to json(nodePatch)),
                ),
            ),
        )
        val renamed = NodeKeyEdits.renameNode(doc, "hub", "old", "hero")
        val text = JsonMergePatch.strictJson.encodeToJsonElement(DeckDocument.serializer(), renamed).toString()
        val left = Regex("\"old\"|\"old#|/old/").findAll(text).map { it.value }.toList()
        assertEquals(listOf("\"old\""), left, "only the match key stays: $text")
        assertEquals("old", renamed.slides[0].nodes.single().match)
        // And "hero" replaced it at each site.
        val hero = Regex("\"hero\"|\"hero#|/hero/").findAll(text).count()
        val before = Regex("\"old\"|\"old#|/old/").findAll(JsonMergePatch.strictJson.encodeToJsonElement(DeckDocument.serializer(), doc).toString()).count()
        assertEquals(before - 1, hero)
    }

    @Test
    fun `a blank match key removes the key`() {
        val doc = NodeKeyEdits.setMatchKey(pairingDeck(), "a", "title", "   ")
        assertNull(doc.slides[0].nodes.first { it.id == "title" }.match)
        assertEquals("k", NodeKeyEdits.setMatchKey(doc, "a", "title", " k ").slides[0].nodes.first { it.id == "title" }.match)
    }

    @Test
    fun `a refused edit is counted, labelled and dismissable`() {
        val store = DeckDocumentStore(initialDocument = pairingDeck(), initialLoad = DeckLoadState.Loaded)
        assertFalse(store.edit("Break ids") { d -> d.copy(slides = d.slides.map { s -> if (s.id == "a") s.copy(nodes = s.nodes + box("logo")) else s }) })
        assertEquals(1L, store.rejectedEditCount)
        assertEquals("Break ids", store.lastRejectedEditLabel)
        assertTrue(store.lastRejectedEditErrors.any { it.code == "DUPLICATE_NODE_ID" })
        assertFalse(store.edit("Break ids") { d -> d.copy(slides = d.slides + d.slides[0]) })
        assertEquals(2L, store.rejectedEditCount)
        store.dismissRejectedEdit()
        assertTrue(store.lastRejectedEditErrors.isEmpty())
        assertNull(store.lastRejectedEditLabel)
        // An accepted edit clears it too.
        assertFalse(store.edit("Break again") { d -> d.copy(slides = d.slides + d.slides[0]) })
        assertTrue(store.edit("Retitle") { d -> d.copy(title = "ok") })
        assertTrue(store.lastRejectedEditErrors.isEmpty())
    }

    @Test
    fun `renaming a child remaps every map key that names it`() {
        val byChild = """{"by":"child","stagger":{"ms":40,"manual":{"kid":90,"sib":10}}}"""
        fun childStagger() = Stagger(ms = 40, manual = mapOf("kid" to 90, "sib" to 10))
        val patch = Json.parseToJsonElement(
            """{"builds":[{"kind":"enter","beat":2,"effect":"dissolve",${byChild.drop(1).dropLast(1)}}]}""",
        ).jsonObject
        val parent = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 100.0),
            row = ContainerPayload(children = listOf(box("kid"), box("sib"))),
            builds = listOf(
                Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = childStagger()),
                Build.Emphasis(beat = 2, effect = "pulse", by = DeliveryBy.Child, stagger = childStagger()),
                Build.Exit(beat = 3, effect = "dissolve", by = DeliveryBy.Child, stagger = childStagger()),
                Build.Change(beat = 2, set = patch),
            ),
        )
        val doc = DeckDocument(
            id = "keys",
            loopPeriodsMs = mapOf("hub/kid/t" to 1000L, "hub-2/kid/t" to 1000L),
            loopConfigs = mapOf("hub/kid/t" to LoopConfigSpec(pauseMs = 10L)),
            slides = listOf(
                SlideSpec(
                    id = "hub",
                    beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 10, manual = mapOf("kid" to 5))), BeatSpec(), BeatSpec()),
                    nodes = listOf(parent),
                    transition = TransitionSpec(type = TransitionType.Push, stagger = Stagger(ms = 10, manual = mapOf("kid" to 5))),
                ),
                SlideSpec(
                    id = "hub-2",
                    reprise = "hub",
                    beats = listOf(BeatSpec(stagger = Stagger(ms = 10, manual = mapOf("kid" to 5)))),
                    overrides = mapOf(
                        "kid" to Json.parseToJsonElement("""{"opacity":0.5}""").jsonObject,
                        "group" to patch,
                    ),
                ),
            ),
        )
        val renamed = NodeKeyEdits.renameNode(doc, "hub", "kid", "hero")
        val hub = renamed.slides[0]
        val group = hub.nodes.single()
        val renamedManual = mapOf("hero" to 90, "sib" to 10)
        assertEquals(listOf("hero", "sib"), group.children.map { it.id })
        assertEquals(renamedManual, (group.builds[0] as Build.Enter).stagger!!.manual)
        assertEquals(renamedManual, (group.builds[1] as Build.Emphasis).stagger!!.manual)
        assertEquals(renamedManual, (group.builds[2] as Build.Exit).stagger!!.manual)
        fun patchManual(p: kotlinx.serialization.json.JsonObject) =
            p["builds"]!!.jsonArray[0].jsonObject["stagger"]!!.jsonObject["manual"]!!.jsonObject.keys
        assertEquals(setOf("hero", "sib"), patchManual((group.builds[3] as Build.Change).set))
        assertEquals(setOf("hero"), hub.beats[1].stagger!!.manual.keys)
        assertEquals(setOf("hero"), hub.transition!!.stagger!!.manual.keys)
        val reprise = renamed.slides[1]
        assertEquals(setOf("hero"), reprise.beats[0].stagger!!.manual.keys)
        assertEquals(setOf("hero", "group"), reprise.overrides.keys)
        assertEquals(setOf("hero", "sib"), patchManual(reprise.overrides.getValue("group")))
        assertEquals(setOf("hub/hero/t", "hub-2/hero/t"), renamed.loopPeriodsMs.keys)
        assertEquals(setOf("hub/hero/t"), renamed.loopConfigs.keys)
        // Nothing that names the old child is left anywhere in the document.
        val encoded = JsonMergePatch.strictJson.encodeToString(DeckDocument.serializer(), renamed)
        assertFalse(Regex("\"kid\"|/kid/").containsMatchIn(encoded), encoded)
    }

    @Test
    fun `a match key another element on the slide owns is neither suggested nor assigned`() {
        val doc = DeckDocument(
            id = "taken",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    nodes = listOf(box("logo", match = "brand"), box("mark")),
                    transition = TransitionSpec(type = TransitionType.MagicMove),
                ),
                SlideSpec(id = "b", nodes = listOf(box("early", match = "brand"), box("card"), box("mark", match = "other"))),
            ),
        )
        // "brand" belongs to "early" on b, so "card" is not offered it.
        val keys = NodeKeyEdits.matchSuggestions(doc, "b", "card").map { it.key }
        assertFalse("brand" in keys, "suggested: $keys")
        // The unkeyed "mark" on a would take "mark", which is free on a, so it stays on offer.
        assertTrue("mark" in keys, "suggested: $keys")
        assertTrue(NodeKeyEdits.isMatchKeyTaken(doc, "b", "card", "brand"))
        assertFalse(NodeKeyEdits.isMatchKeyTaken(doc, "b", "early", "brand"))
        // Typing the key, or pairing with a stale suggestion, changes nothing.
        assertSame(doc, NodeKeyEdits.setMatchKey(doc, "b", "card", " brand "))
        val stale = MatchSuggestion("brand", "a", 0, "logo", keyed = true, neighbour = MatchNeighbour.Previous, magicMove = true)
        assertSame(doc, NodeKeyEdits.pairWith(doc, "b", "card", stale))
        // An unkeyed neighbour may not take a key already used on its own slide either.
        val onA = MatchSuggestion("free", "a", 0, "mark", keyed = false, neighbour = MatchNeighbour.Previous, magicMove = true)
        val withFreeOnA = NodeKeyEdits.setMatchKey(doc, "a", "logo", "free")
        assertSame(withFreeOnA, NodeKeyEdits.pairWith(withFreeOnA, "b", "card", onA))
    }

    @Test
    fun `pair suggestions offer only elements Magic Move can pair with`() {
        fun text(id: String) = NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(id)))
        fun specimen(id: String, ref: String) = NodeSpec(
            id = id,
            frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
            specimen = SpecimenPayload(ref = ref),
        )
        val doc = DeckDocument(
            id = "kinds",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    nodes = listOf(box("shape"), text("words"), specimen("same-ref", "demo"), specimen("other-ref", "other")),
                    transition = TransitionSpec(type = TransitionType.MagicMove),
                ),
                SlideSpec(id = "b", nodes = listOf(text("title"), specimen("chart", "demo"))),
            ),
        )
        assertEquals(listOf("words"), NodeKeyEdits.matchSuggestions(doc, "b", "title").map { it.key })
        assertEquals(listOf("same-ref"), NodeKeyEdits.matchSuggestions(doc, "b", "chart").map { it.key })
    }

    @Test
    fun `a suggested key with spaces is copied exactly, so picking it really pairs`() {
        // "title" on a keys by " hero " (spaces included); "card" on b pairs with "logo" on a by "prev".
        // "badge" on b has the trimmed key "hero", which is a different key and does not block " hero ".
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "spaced",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    nodes = listOf(box("logo", match = "prev"), box("title", match = " hero ")),
                    transition = TransitionSpec(type = TransitionType.MagicMove),
                ),
                SlideSpec(id = "b", nodes = listOf(box("card", match = "prev"), box("badge", match = "hero"))),
            ),
        )
        fun pairs(d: DeckDocument) = CrossSlideGeometry.matchCrossSlidePairs(d.slides[0], d.slides[1]).pairs.map { it.fromNodeId to it.nodeId }.toSet()
        // Keys compare exactly: " hero " and "hero" do not pair.
        assertEquals(setOf("logo" to "card"), pairs(doc))

        val suggestion = NodeKeyEdits.matchSuggestions(doc, "b", "card").single { it.slideId == "a" && it.nodeId == "title" }
        assertEquals(" hero ", suggestion.key)
        val picked = NodeKeyEdits.pairWith(doc, "b", "card", suggestion)
        assertEquals(" hero ", picked.slides[1].nodes.first { it.id == "card" }.match)
        assertEquals(setOf("title" to "card"), pairs(picked))

        // Text typed in the Match field is trimmed, as before.
        assertEquals("hero", NodeKeyEdits.typedMatchKey(" hero "))
        assertNull(NodeKeyEdits.typedMatchKey("   "))
        // " hero " is taken on a by "title" exactly; its trimmed form is not.
        assertTrue(NodeKeyEdits.isMatchKeyTaken(doc, "a", "logo", " hero "))
        assertFalse(NodeKeyEdits.isMatchKeyTaken(doc, "a", "logo", "hero"))
    }

    @Test
    fun `suggestions offer only elements present where the transition meets them`() {
        val exit = Build.Exit(beat = 1, effect = "dissolve")
        val enter = Build.Enter(beat = 0, effect = "dissolve")
        val magicMove = TransitionSpec(type = TransitionType.MagicMove)
        val twoBeats = listOf(BeatSpec(), BeatSpec())
        fun group(id: String, build: Build, child: NodeSpec) = NodeSpec(
            id = id,
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(child)),
            builds = listOf(build),
        )
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "endpoints",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    beats = twoBeats,
                    transition = magicMove,
                    nodes = listOf(
                        box("stay"),
                        // Exits by the last beat, so the transition never sees it.
                        box("gone", builds = listOf(exit)),
                        // The parent exits, so its child is hidden too.
                        group("frame", exit, box("inner")),
                    ),
                ),
                SlideSpec(
                    id = "b",
                    beats = twoBeats,
                    transition = magicMove,
                    // "late" enters on beat 1: absent when slide a hands over, present when b hands over.
                    nodes = listOf(box("card"), box("late", builds = listOf(Build.Enter(beat = 1, effect = "dissolve")))),
                ),
                SlideSpec(
                    id = "c",
                    nodes = listOf(
                        box("shown"),
                        // Enters on c, so it is not there when the transition from b arrives.
                        box("arriving", builds = listOf(enter)),
                        group("wrap", enter, box("wrapped")),
                    ),
                ),
            ),
        )
        val offered = NodeKeyEdits.matchSuggestions(doc, "b", "card").map { it.nodeId }.toSet()
        assertEquals(setOf("stay", "shown"), offered)
        // What is left out really never pairs: the transitions pair only what is offered (or ids already shared).
        val ab = CrossSlideGeometry.matchCrossSlidePairs(doc.slides[0], doc.slides[1]).pairs.map { it.fromNodeId }
        assertTrue(ab.none { it in setOf("gone", "frame", "inner") })
        // An element absent at its own end of a transition gets nothing from that neighbour.
        val forLate = NodeKeyEdits.matchSuggestions(doc, "b", "late")
        assertTrue(forLate.none { it.neighbour == MatchNeighbour.Previous }, "$forLate")
        assertEquals(setOf("shown"), forLate.filter { it.neighbour == MatchNeighbour.Next }.map { it.nodeId }.toSet())
        // Picking an offered element really forms the pair.
        val picked = NodeKeyEdits.pairWith(doc, "b", "card", NodeKeyEdits.matchSuggestions(doc, "b", "card").single { it.nodeId == "shown" })
        assertTrue(CrossSlideGeometry.matchCrossSlidePairs(picked.slides[1], picked.slides[2]).pairs.any { it.fromNodeId == "card" && it.nodeId == "shown" })
    }

    private fun lens(id: String, target: String, vararg children: NodeSpec) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
        loupe = LoupePayload(target = target, children = children.toList()),
    )

    /** Every case the matcher refuses, side by side with elements it pairs (a → b → c, all Magic Move). */
    private fun mixedDeck(): DeckDocument {
        val exit = Build.Exit(beat = 1, effect = "dissolve")
        val enter = Build.Enter(beat = 0, effect = "dissolve")
        val magicMove = TransitionSpec(type = TransitionType.MagicMove)
        val twoBeats = listOf(BeatSpec(), BeatSpec())
        fun group(id: String, build: Build, child: NodeSpec) = NodeSpec(
            id = id,
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(child)),
            builds = listOf(build),
        )
        fun text(id: String) = NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 100.0, 40.0), text = TextPayload(value = RichTextValue.Plain(id)))
        return DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "mixed",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    beats = twoBeats,
                    transition = magicMove,
                    nodes = listOf(
                        box("stay"),
                        box("keyed", match = "k"),
                        box("gone", builds = listOf(exit)),
                        group("frame", exit, box("inner")),
                        lens("lens", target = "stay", box("zoomed")),
                        text("words"),
                    ),
                ),
                SlideSpec(
                    id = "b",
                    beats = twoBeats,
                    transition = magicMove,
                    nodes = listOf(
                        box("card"),
                        box("late", builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))),
                        text("caption"),
                        lens("glass", target = "card", box("inside")),
                    ),
                ),
                SlideSpec(
                    id = "c",
                    nodes = listOf(
                        box("shown"),
                        box("arriving", builds = listOf(enter)),
                        group("wrap", enter, box("wrapped")),
                        lens("far", target = "shown", box("deep")),
                        text("footer"),
                    ),
                ),
            ),
        )
    }

    private fun pairsOf(doc: DeckDocument, from: Int, to: Int) =
        CrossSlideGeometry.matchCrossSlidePairs(doc.slides[from], doc.slides[to], doc.stage).pairs.map { it.fromNodeId to it.nodeId }.toSet()

    @Test
    fun `a loupe descendant is never suggested, and an element inside a loupe gets no suggestions`() {
        val doc = mixedDeck()
        val offered = NodeKeyEdits.matchSuggestions(doc, "b", "card").map { it.nodeId }.toSet()
        assertFalse("zoomed" in offered, "$offered")
        assertFalse("deep" in offered, "$offered")
        assertTrue("stay" in offered && "shown" in offered, "$offered")
        assertEquals(emptyList(), NodeKeyEdits.matchSuggestions(doc, "b", "inside"))
    }

    @Test
    fun `every suggestion on a mixed deck really forms its pair when picked`() {
        val doc = mixedDeck()
        var checked = 0
        for (nodeId in listOf("card", "late", "caption", "glass", "inside")) {
            for (s in NodeKeyEdits.matchSuggestions(doc, "b", nodeId)) {
                val picked = NodeKeyEdits.pairWith(doc, "b", nodeId, s)
                val pair = if (s.neighbour == MatchNeighbour.Previous) s.nodeId to nodeId else nodeId to s.nodeId
                val pairs = if (s.neighbour == MatchNeighbour.Previous) pairsOf(picked, 0, 1) else pairsOf(picked, 1, 2)
                assertTrue(pair in pairs, "Picking $s for '$nodeId' must pair $pair; pairs are $pairs")
                checked++
            }
        }
        assertTrue(checked >= 4, "The fixture offers suggestions to check ($checked)")
    }

    /** a → b by Magic Move, with one manual stagger delay keyed "old" and a text morph keyed "old". */
    private fun sharedIdDeck(aNode: NodeSpec, bNode: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "shared",
        slides = listOf(
            SlideSpec(
                id = "a",
                nodes = listOf(aNode),
                transition = TransitionSpec(
                    type = TransitionType.MagicMove,
                    stagger = Stagger(ms = 40, manual = mapOf("old" to 120)),
                    text = mapOf("old" to TextMorphSpec(by = MorphBy.Word)),
                ),
            ),
            SlideSpec(id = "b", nodes = listOf(bNode)),
        ),
    )

    private fun transitionStarts(doc: DeckDocument): Map<Pair<TrackKind, String>, Long> =
        SegmentPlanner.planTransition(doc, "a", "b").tracks
            .filter { it.kind == TrackKind.TransitionExit || it.kind == TrackKind.TransitionEnter }
            .associate { (it.kind to it.nodeId) to it.startMs.toLong() }

    @Test
    fun `renaming the arriving element keeps the delay of an exiting element that still has the old id`() {
        // Different match keys: "old" on a exits and "old" on b enters, both delayed by manual["old"].
        val doc = sharedIdDeck(box("old", match = "x"), box("old", match = "y"))
        val before = transitionStarts(doc)
        assertEquals(before[TrackKind.TransitionExit to "old"], before[TrackKind.TransitionEnter to "old"], "$before")

        val renamed = NodeKeyEdits.renameNode(doc, "b", "old", "hero")
        val t = renamed.slides[0].transition!!
        // The exiting "old" still needs its key; the arriving element's delay follows it to "hero".
        assertEquals(mapOf("old" to 120, "hero" to 120), t.stagger!!.manual)
        val after = transitionStarts(renamed)
        assertEquals(before[TrackKind.TransitionExit to "old"], after[TrackKind.TransitionExit to "old"], "$after")
        assertEquals(before[TrackKind.TransitionEnter to "old"], after[TrackKind.TransitionEnter to "hero"], "$after")
        // A text morph names only the arriving element, so its key moves and the old one goes.
        assertEquals(setOf("hero"), t.text.keys)
    }

    @Test
    fun `renaming an element whose id nothing else shares moves the delay and drops the old key`() {
        val doc = sharedIdDeck(box("other"), box("old"))
        val t = NodeKeyEdits.renameNode(doc, "b", "old", "hero").slides[0].transition!!
        assertEquals(mapOf("hero" to 120), t.stagger!!.manual)
        assertEquals(setOf("hero"), t.text.keys)
    }

    @Test
    fun `renaming the leaving element keeps the key the arriving element with the old id needs`() {
        val doc = sharedIdDeck(box("old", match = "x"), box("old", match = "y"))
        val t = NodeKeyEdits.renameNode(doc, "a", "old", "hero").slides[0].transition!!
        assertEquals(mapOf("old" to 120, "hero" to 120), t.stagger!!.manual)
        // The text morph names the arriving "old" on b, which was not renamed.
        assertEquals(setOf("old"), t.text.keys)
    }

    @Test
    fun `renaming keeps the transition keys of a skipped slide right for when it plays again`() {
        val (a, b) = sharedIdDeck(box("old", match = "x"), box("old", match = "y")).slides
        fun deck(vararg slides: SlideSpec) = DeckDocument(format = CURRENT_DECK_FORMAT_VERSION, id = "skipped", slides = slides.toList())
        fun DeckDocument.renamed(slideId: String) = NodeKeyEdits.renameNode(this, slideId, "old", "hero").slides[0].transition!!
        val both = mapOf("old" to 120, "hero" to 120)

        // The element on the slide that a skipped slide would lead to, past another skipped one.
        val into = deck(a.copy(skipped = true), SlideSpec(id = "between", skipped = true), b).renamed("b")
        assertEquals(both, into.stagger!!.manual)
        assertEquals(setOf("hero"), into.text.keys)

        // The element on the skipped slide itself: the delay also belongs to the arriving "old".
        val leaving = deck(a.copy(skipped = true), b).renamed("a")
        assertEquals(both, leaving.stagger!!.manual)
        assertEquals(setOf("old"), leaving.text.keys)

        // A slide that plays leads past a skipped one, so its keys name the elements of the slide after it.
        val past = deck(a, b.copy(skipped = true), b.copy(id = "c"))
        assertEquals(a.transition, past.renamed("b"))
    }

    @Test
    fun `a reprise override follows the rename and leaves no old key`() {
        val doc = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "reprise",
            slides = listOf(
                SlideSpec(id = "hub", nodes = listOf(box("old"))),
                SlideSpec(id = "again", reprise = "hub", overrides = mapOf("old" to Json.parseToJsonElement("{\"opacity\":0.5}").jsonObject)),
            ),
        )
        val renamed = NodeKeyEdits.renameNode(doc, "hub", "old", "hero")
        assertEquals(setOf("hero"), renamed.slides[1].overrides.keys)
    }

    @Test
    fun `rename reads the zoom direction trimmed and without case`() {
        for (direction in listOf("OUT", " out ")) {
            val doc = referenceDeck().let { d ->
                d.copy(slides = d.slides.map { s -> if (s.id == "section") s.copy(transition = s.transition!!.copy(direction = direction)) else s })
            }
            val renamed = NodeKeyEdits.renameNode(doc, "hub", "old-zoom", "to-section")
            assertEquals("to-section", renamed.slides.first { it.id == "section" }.transition!!.via, "direction '$direction'")
            assertTrue(ZoomNavigation.isZoomOut(renamed.slides.first { it.id == "section" }.transition!!))
        }
        // A zoom in whose direction reads "out" only after trimming must not rename its own via as a zoom in.
        val leaving = TransitionSpec(type = TransitionType.Zoom, direction = " Out", via = "old-zoom")
        val hubOut = referenceDeck().let { d ->
            d.copy(slides = d.slides.map { s -> if (s.id == "hub") s.copy(transition = leaving) else s })
        }
        assertEquals("old-zoom", NodeKeyEdits.renameNode(hubOut, "hub", "old-zoom", "x").slides.first { it.id == "hub" }.transition!!.via)
    }
}
