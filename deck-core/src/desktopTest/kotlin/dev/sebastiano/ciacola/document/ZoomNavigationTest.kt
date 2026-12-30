package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Zoom nodes, the zoom transition and reprise slides: model, resolution and lint. */
class ZoomNavigationTest {

    private fun zoomNode(id: String, target: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 300.0, 480.0, 270.0),
        zoom = ZoomPayload(target = target),
    )

    private fun hubDeck(returnToHub: Boolean = true, mismatch: Boolean = false) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "zoom-deck",
        slides = buildList {
            add(
                SlideSpec(
                    id = "hub",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(100.0, 80.0, 800.0, 120.0),
                            text = TextPayload(RichTextValue.Plain("Agenda")),
                            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.6) })),
                        ),
                        NodeSpec(
                            id = "later",
                            frame = FrameSpec(100.0, 900.0, 400.0, 80.0),
                            text = TextPayload(RichTextValue.Plain("gone")),
                            builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
                        ),
                        zoomNode("toBasics", "basics", 160.0),
                        zoomNode("toAdvanced", "advanced", 1000.0),
                    ),
                    transition = TransitionSpec(type = TransitionType.Zoom, via = if (mismatch) "toAdvanced" else "toBasics"),
                ),
            )
            add(SlideSpec(id = "basics", transition = if (returnToHub) TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toBasics") else null))
            if (returnToHub) {
                add(
                    SlideSpec(
                        id = "hub-2",
                        reprise = "hub",
                        overrides = mapOf("toBasics" to buildJsonObject { put("opacity", 0.4) }),
                        transition = TransitionSpec(type = TransitionType.Zoom, via = "toAdvanced"),
                    ),
                )
            }
            add(SlideSpec(id = "advanced"))
        },
    )

    @Test
    fun `reprises take the hub's settled nodes under their own id`() {
        val d = hubDeck()
        val resolved = ZoomNavigation.resolveReprises(d)
        val reprise = resolved.slides.single { it.id == "hub-2" }
        assertEquals(listOf("title", "toBasics", "toAdvanced"), reprise.nodes.map { it.id }, "exited nodes stay gone")
        assertEquals(0.6, reprise.nodes.first { it.id == "title" }.opacity, 1e-9)
        assertTrue(reprise.nodes.all { it.builds.isEmpty() })
        assertEquals(0.4, reprise.nodes.first { it.id == "toBasics" }.opacity, 1e-9)
        assertEquals(1, reprise.beats.size)
        assertEquals(TransitionType.Zoom, reprise.transition?.type)
        // Decks without reprises come back as they are, so callers can memoize on identity.
        val plain = d.copy(slides = d.slides.filter { it.reprise == null })
        assertSame(plain, ZoomNavigation.resolveReprises(plain))
    }

    @Test
    fun `zoom fields round-trip canonically and a linked hub lints clean`() {
        val d = hubDeck()
        val printed = CanonicalJson.print(d)
        assertTrue("\"reprise\": \"hub\"" in printed && "\"zoom\": { \"target\": \"basics\" }" in printed && "\"via\": \"toBasics\"" in printed, printed)
        assertEquals(printed, CanonicalJson.print(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document))
        val issues = DeckDocumentCodec.validate(d).filter { it.code.startsWith("ZOOM_") || it.code.startsWith("REPRISE_") }
        assertTrue(issues.isEmpty(), "$issues")
        assertEquals(DeckDocumentCodec.validate(d).map { it.code }.sorted(), IncrementalDeckValidator().validate(d).map { it.code }.sorted())
    }

    @Test
    fun `lint catches broken zoom navigation`() {
        fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }
        assertTrue("ZOOM_RETURN_MISSING" in codes(hubDeck(returnToHub = false)))
        val skippedReturn = hubDeck().let { d -> d.copy(slides = d.slides.map { if (it.id == "hub-2") it.copy(skipped = true) else it }) }
        assertTrue("ZOOM_RETURN_MISSING" in codes(skippedReturn), "a skipped return does not play: ${codes(skippedReturn)}")
        assertTrue("ZOOM_TARGET_MISMATCH" in codes(hubDeck(mismatch = true)))
        val noVia = hubDeck().let { d -> d.copy(slides = d.slides.map { if (it.id == "hub") it.copy(transition = TransitionSpec(type = TransitionType.Zoom, via = "nope")) else it }) }
        assertTrue("ZOOM_VIA_UNKNOWN" in codes(noVia))
        val badTarget = hubDeck().let { d -> d.copy(slides = d.slides.map { if (it.id == "advanced") it.copy(skipped = true) else it }) }
        assertTrue("ZOOM_TARGET_UNKNOWN" in codes(badTarget))
        val badReprises = hubDeck().let { d ->
            d.copy(
                slides = d.slides + listOf(
                    SlideSpec(id = "r1", reprise = "missing"),
                    SlideSpec(id = "r2", reprise = "hub-2"),
                    SlideSpec(id = "r3", reprise = "hub", nodes = listOf(NodeSpec(id = "x", text = TextPayload(RichTextValue.Plain("x"))))),
                    SlideSpec(id = "r4", reprise = "hub", overrides = mapOf("ghost" to buildJsonObject { put("opacity", JsonPrimitive(0.5)) })),
                ),
            )
        }
        val c = codes(badReprises)
        for (code in listOf("REPRISE_UNKNOWN", "REPRISE_CHAIN", "REPRISE_HAS_NODES", "REPRISE_OVERRIDE_UNKNOWN")) assertTrue(code in c, "$code in $c")
    }

    @Test
    fun `zoom out stacks the section above the hub`() {
        assertEquals(SlideLayerOrder.AOverB, CrossSlideGeometry.transitionLayerOrder(TransitionSpec(type = TransitionType.Zoom, direction = "out")))
        assertEquals(SlideLayerOrder.BOverA, CrossSlideGeometry.transitionLayerOrder(TransitionSpec(type = TransitionType.Zoom)))
    }

    @Test
    fun `overview badges and presenter lines name the hub and the target`() {
        val d = hubDeck().let { d -> d.copy(slides = d.slides.map { if (it.id == "hub") it.copy(title = "Agenda") else it }) }
        val byId = d.slides.associateBy { it.id }
        fun next(id: String) = d.slides.getOrNull(d.slides.indexOfFirst { it.id == id } + 1)
        assertEquals("Return to Agenda", ZoomNavigation.repriseBadge(byId.getValue("hub-2"), d.slides))
        assertEquals(null, ZoomNavigation.repriseBadge(byId.getValue("hub"), d.slides))
        assertEquals("Zooms into Slide 2", ZoomNavigation.departureLine(byId.getValue("hub"), next("hub"), d.slides))
        assertEquals("Returns to Agenda", ZoomNavigation.departureLine(byId.getValue("basics"), next("basics"), d.slides))
        // A reprise zooms through the hub's nodes it shows.
        assertEquals("Zooms into Slide 4", ZoomNavigation.departureLine(byId.getValue("hub-2"), next("hub-2"), d.slides))
        assertEquals(null, ZoomNavigation.departureLine(byId.getValue("advanced"), null, d.slides))
    }

    @Test
    fun `the presenter line names the slide that plays next when the zoom target does not`() {
        val titled = hubDeck(returnToHub = false).let { d -> d.copy(slides = d.slides.map { it.copy(title = it.id) }) }
        fun hubLine(d: DeckDocument): String? {
            val playing = d.slides.filterNot { it.skipped }
            val hub = playing.indexOfFirst { it.id == "hub" }
            return ZoomNavigation.departureLine(playing[hub], playing.getOrNull(hub + 1), d.slides)
        }
        assertEquals("Zooms into basics", hubLine(titled))
        val skipped = DeckSlideEdits.setSkipped(titled, "basics", skipped = true)
        assertEquals("Zooms into advanced", hubLine(skipped), "the target is skipped")
        val moved = titled.copy(slides = listOf("hub", "advanced", "basics").map { id -> titled.slides.single { it.id == id } })
        assertEquals("Zooms into advanced", hubLine(moved), "the target plays later")
        val hubLast = titled.copy(slides = titled.slides.filter { it.id != "hub" } + titled.slides.single { it.id == "hub" })
        assertEquals(null, hubLine(hubLast), "nothing plays after the hub")
    }

    /** The author picks the target on the hub's last build step, so the pick is a change build. */
    @Test
    fun `a target picked on the last build step is the one the zoom goes to`() {
        val retarget = Build.Change(beat = 1, set = buildJsonObject { put("zoom", buildJsonObject { put("target", "basics") }) })
        val d = hubDeck().let { d ->
            d.copy(
                slides = d.slides.map { s ->
                    if (s.id != "hub") return@map s.copy(title = s.id)
                    s.copy(nodes = s.nodes.map { if (it.id == "toBasics") it.copy(zoom = ZoomPayload(target = "advanced"), builds = listOf(retarget)) else it })
                },
            )
        }
        val (hub, basics) = d.slides
        assertEquals("Zooms into basics", ZoomNavigation.departureLine(hub, basics, d.slides))
        val codes = DeckDocumentCodec.validate(d).map { it.code }
        assertTrue(codes.none { it.startsWith("ZOOM_") }, "$codes")
        // A change on the last step to a slide that does not play next is still reported.
        val wrong = retarget.copy(set = buildJsonObject { put("zoom", buildJsonObject { put("target", "advanced") }) })
        val away = hubDeck().let { h ->
            h.copy(slides = h.slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "toBasics") it.copy(builds = listOf(wrong)) else it }) })
        }
        assertTrue("ZOOM_TARGET_MISMATCH" in DeckDocumentCodec.validate(away).map { it.code })
    }

    @Test
    fun `an untitled hub is named by its place and never by its id`() {
        val d = hubDeck()
        fun badge(doc: DeckDocument) = ZoomNavigation.repriseBadge(doc.slides.single { it.id == "hub-2" }, doc.slides)
        val later = d.copy(slides = listOf(SlideSpec(id = "off", skipped = true), SlideSpec(id = "cover")) + d.slides)
        assertEquals("Return to Slide 1", badge(d))
        assertEquals("Return to Slide 2", badge(later), "a skipped slide does not count")
        val skippedHub = later.copy(slides = later.slides.map { if (it.id == "hub") it.copy(skipped = true) else it })
        assertEquals("Return to Slide 3 (skipped)", badge(skippedHub))
    }

    @Test
    fun `a rotated via node warns that the zoom dissolves`() {
        val d = hubDeck().let { d ->
            d.copy(slides = d.slides.map { s -> if (s.id == "hub") s.copy(nodes = s.nodes.map { if (it.id == "toBasics") it.copy(rotation = 10.0) else it }) else s })
        }
        assertTrue("ZOOM_VIA_ROTATED" in DeckDocumentCodec.validate(d).map { it.code })
        assertTrue("ZOOM_VIA_ROTATED" !in DeckDocumentCodec.validate(hubDeck()).map { it.code })
    }

    @Test
    fun `only top-level zoom nodes can be flown through`() {
        val nested = NodeSpec(id = "inner", frame = FrameSpec(0.0, 0.0, 480.0, 270.0), zoom = ZoomPayload(target = "basics"))
        val slide = SlideSpec(
            id = "hub",
            nodes = listOf(NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 600.0, 400.0), stack = ContainerPayload(children = listOf(nested)))),
            transition = TransitionSpec(type = TransitionType.Zoom, via = "inner"),
        )
        assertEquals(null, ZoomNavigation.zoomNode(slide, "inner"))
        // The Presenter line then names the next slide rather than the nested node's target.
        val next = SlideSpec(id = "advanced", title = "Advanced")
        assertEquals("Zooms into Advanced", ZoomNavigation.departureLine(slide, next, listOf(slide, next)))
        assertEquals("toBasics", ZoomNavigation.zoomNode(hubDeck().slides.first(), "toBasics")?.id)
    }

    @Test
    fun `an empty or hidden via node warns that the zoom dissolves`() {
        fun withToBasics(change: (NodeSpec) -> NodeSpec) = hubDeck().let { d ->
            d.copy(slides = d.slides.map { s -> if (s.id == "hub") s.copy(nodes = s.nodes.map { if (it.id == "toBasics") change(it) else it }) else s })
        }
        val empty = withToBasics { it.copy(frame = FrameSpec(160.0, 300.0, 0.0, 270.0)) }
        assertTrue("ZOOM_VIA_UNKNOWN" in DeckDocumentCodec.validate(empty).map { it.code })
        // Gone by the hub's last beat, where the zoom flies through it.
        val hidden = withToBasics { it.copy(builds = listOf(Build.Exit(beat = 1, effect = "dissolve"))) }
        assertTrue("ZOOM_VIA_HIDDEN" in DeckDocumentCodec.validate(hidden).map { it.code })
        assertTrue("ZOOM_VIA_HIDDEN" !in DeckDocumentCodec.validate(hubDeck()).map { it.code })
    }

    @Test
    fun `a return slide plans no time for specimen tracks, which it shows finished`() {
        val specimens = DeckSpecimenRegistry(
            listOf(
                SpecimenDeclaration(
                    id = "grower",
                    label = "Grower",
                    params = emptyList(),
                    tracks = listOf(TrackHandle(name = "grow", beat = 0, durationMs = 300)),
                    loops = emptyList(),
                    content = {},
                ),
            ),
        )
        val d = ZoomNavigation.resolveReprises(
            DeckDocument(
                id = "specimen-return",
                slides = listOf(
                    SlideSpec(
                        id = "hub",
                        nodes = listOf(NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload(ref = "grower"))),
                    ),
                    SlideSpec(id = "back", reprise = "hub"),
                ),
            ),
        )
        assertEquals(300, SegmentPlanner.planSegment(d, "hub", beat = 0, specimens = specimens).segmentMs)
        assertEquals(0, SegmentPlanner.planSegment(d, "back", beat = 0, specimens = specimens).segmentMs)
    }

    @Test
    fun `a reprise keeps clip and simulation timelines and records the hub's settled beat`() {
        val d = hubDeck().let { d ->
            d.copy(
                slides = d.slides.map { s ->
                    if (s.id != "hub") {
                        s
                    } else {
                        s.copy(
                            nodes = s.nodes + NodeSpec(
                                id = "fx",
                                frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
                                particles = ParticlesPayload(emitters = listOf(ParticleEmitterSpec(id = "e", rate = 10.0))),
                                builds = listOf(
                                    Build.Sim(beat = 1, action = SimAction.Stop, target = "e"),
                                    Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }),
                                ),
                            ),
                        )
                    }
                },
            )
        }
        val reprise = ZoomNavigation.resolveReprises(d).slides.single { it.id == "hub-2" }
        assertEquals(1, reprise.settledFromBeat)
        val fx = reprise.nodes.single { it.id == "fx" }
        assertEquals(listOf(Build.Sim(beat = 1, action = SimAction.Stop, target = "e")), fx.builds, "the timeline build stays on its beat")
        assertEquals(0.5, fx.opacity, 1e-9)
        assertEquals(null, ZoomNavigation.resolveReprises(d).slides.single { it.id == "hub" }.settledFromBeat)
        // Never serialized.
        val saved = CanonicalJson.print(ZoomNavigation.resolveReprises(d))
        assertTrue("settledFromBeat" !in saved)
        assertTrue("simulation" !in saved)
    }

    @Test
    fun `zooming out to a via node that enters with a build warns that it dissolves`() {
        // An ordinary hub (not a reprise) arriving through a zoom out has not run its entrance yet.
        val d = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "zoom-out-enter",
            slides = listOf(
                SlideSpec(id = "basics", transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toBasics")),
                SlideSpec(
                    id = "hub",
                    nodes = listOf(zoomNode("toBasics", "basics", 160.0).copy(builds = listOf(Build.Enter(beat = 0, effect = "dissolve")))),
                ),
            ),
        )
        assertTrue("ZOOM_VIA_HIDDEN" in DeckDocumentCodec.validate(d).map { it.code })
    }

    @Test
    fun `a loupe whose lens has left keeps its children on the reprise`() {
        fun hubWith(builds: List<Build>): NodeSpec {
            val child = NodeSpec(id = "under", frame = FrameSpec(0.0, 0.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
            val loupe = NodeSpec(id = "loupe", loupe = LoupePayload(target = "under", children = listOf(child)), builds = builds)
            val hub = SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(loupe))
            val reprise = SlideSpec(id = "hub-2", reprise = "hub")
            return ZoomNavigation.resolveReprise(reprise, listOf(hub, reprise).associateBy { it.id }).nodes.single()
        }
        val withLens = hubWith(emptyList())
        assertEquals(NodeKind.Loupe, withLens.kind)
        val withoutLens = hubWith(listOf(Build.Exit(beat = 1, effect = "melt")))
        assertEquals(NodeKind.Stack, withoutLens.kind, "no lens")
        assertEquals(withLens.children, withoutLens.children)
    }

    @Test
    fun `a property removed by a reprise override stays removed after a save`() {
        // The hub's title rests at 0.6; the reprise removes its opacity, so it goes back to 1.
        val d = hubDeck().let { d ->
            d.copy(
                slides = d.slides.map {
                    if (it.id == "hub-2") it.copy(overrides = mapOf("title" to buildJsonObject { put("opacity", JsonNull) })) else it
                },
            )
        }
        fun titleOpacity(doc: DeckDocument) =
            ZoomNavigation.resolveReprises(doc).slides.single { it.id == "hub-2" }.nodes.single { it.id == "title" }.opacity
        assertEquals(1.0, titleOpacity(d), 1e-9)

        val reopened = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(d))).document
        assertEquals(1.0, titleOpacity(reopened), 1e-9)
        assertEquals(d.slides.map { it.overrides }, reopened.slides.map { it.overrides })
    }
}
