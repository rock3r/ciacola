package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stage preview plays a copy of the deck; these check the copies. */
class StagePreviewDocumentsTest {
    private val doc = DeckDocument(
        id = "d",
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "n", builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))))),
            SlideSpec(id = "b", skipped = true, nodes = listOf(NodeSpec(id = "m"))),
        ),
    )

    /** The slides the preview plays: the animatic leaves skipped slides out. */
    private fun StagePreviewScene.played(): List<SlideSpec> = document.slides.filterNot { it.skipped }

    @Test
    fun `an effect preview swaps the build and plays it on a step of its own, on the slide alone`() {
        val build = Build.Enter(beat = 1, effect = "zoom")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", 0, build, 500)))
        assertEquals(listOf("a"), scene.played().map { it.id })
        assertEquals(listOf(build.copy(beat = 2)), scene.played().single().nodes.single().builds)
        assertEquals(PreviewPoint(0, 1), scene.from)
        assertEquals(PreviewPoint(0, 2), scene.to)
    }

    @Test
    fun `a build on step 0 plays from the rest on step 0, and a new build is added`() {
        val build = Build.Emphasis(beat = 0, effect = "pulse")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", null, build, 500)))
        val builds = scene.played().single().nodes.single().builds
        // The node's builds are listed in play order: the previewed build, then the later one.
        assertEquals(listOf("pulse", "dissolve"), builds.map { (it as? Build.Enter)?.effect ?: (it as Build.Emphasis).effect })
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(0, 1), scene.to)
        assertEquals(1, (builds.first() as Build.Emphasis).beat)
        assertEquals(2, (builds.last() as Build.Enter).beat, "the existing step-1 build stays after the preview")
    }

    private fun single(vararg builds: Build) = DeckDocument(
        id = "single",
        slides = listOf(SlideSpec(id = "a", beats = List(4) { BeatSpec() }, nodes = listOf(NodeSpec(id = "n", builds = builds.toList())))),
    )

    private fun StagePreviewScene.buildsOf(nodeId: String): List<Build> = played().single().nodes.single { it.id == nodeId }.builds

    @Test
    fun `a stage resting after a later change on the node previews the change from its own start`() {
        val first = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 100) }) })
        val second = Build.Change(beat = 2, set = buildJsonObject { put("frame", buildJsonObject { put("x", 200) }) })
        val scene = assertNotNull(StagePreviewDocuments.scene(single(first, second), StageEffectPreview("a", "n", 0, first, 500, restStep = 2)))
        assertEquals(PreviewPoint(0, 2), scene.from)
        assertEquals(PreviewPoint(0, 3), scene.to)
        // The later change waits until after the preview, so it never sets the start of the previewed change.
        assertEquals(listOf(first.copy(beat = 3), second.copy(beat = 4)), scene.buildsOf("n"))
        assertEquals(5, scene.played().single().beats.size)
    }

    @Test
    fun `an emphasis previewed after the node's exit plays while the node is still on stage`() {
        val enter = Build.Enter(beat = 0, effect = "dissolve")
        val emphasis = Build.Emphasis(beat = 1, effect = "pulse")
        val exit = Build.Exit(beat = 2, effect = "dissolve")
        val scene = assertNotNull(StagePreviewDocuments.scene(single(enter, emphasis, exit), StageEffectPreview("a", "n", 1, emphasis, 500, restStep = 2)))
        assertEquals(listOf(enter, emphasis.copy(beat = 3), exit.copy(beat = 4)), scene.buildsOf("n"))
    }

    @Test
    fun `the preview step keeps the phase timing and stagger of the build's own step`() {
        val build = Build.Enter(beat = 1, effect = "fadeMove")
        val phases = Phases(enter = Timing(durationMs = 2000))
        val stagger = Stagger(ms = 120)
        val timed = single(build).let { d ->
            d.copy(slides = d.slides.map { s -> s.copy(beats = s.beats.toMutableList().also { it[1] = BeatSpec(notes = "say it", phases = phases, stagger = stagger, autoAdvanceMs = 300) }) })
        }
        val scene = assertNotNull(StagePreviewDocuments.scene(timed, StageEffectPreview("a", "n", 0, build, 500, restStep = 2)))
        assertEquals(PreviewPoint(0, 3), scene.to)
        assertEquals(BeatSpec(phases = phases, stagger = stagger), scene.played().single().beats[3])
    }

    @Test
    fun `builds that play before the previewed one keep their order when they settle on the rest step`() {
        val late = Build.Change(beat = 3, set = buildJsonObject { put("opacity", 1.0) })
        val early = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })
        val target = Build.Emphasis(beat = 3, effect = "pulse")
        val scene = assertNotNull(StagePreviewDocuments.scene(single(late, early, target), StageEffectPreview("a", "n", 2, target, 500, restStep = 1)))
        assertEquals(listOf(early, late.copy(beat = 1), target.copy(beat = 2)), scene.buildsOf("n"))
    }

    @Test
    fun `a build on a step the slide lacks gets the step`() {
        val build = Build.Exit(beat = 3, effect = "dissolve")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", null, build, 500)))
        assertEquals(5, scene.played().single().beats.size)
        assertEquals(PreviewPoint(0, 3), scene.from)
        assertEquals(PreviewPoint(0, 4), scene.to)
    }

    private val crowded = DeckDocument(
        id = "crowded",
        slides = listOf(
            SlideSpec(
                id = "a",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "early", builds = listOf(Build.Enter(beat = 0, effect = "dissolve"))),
                    NodeSpec(id = "target", builds = listOf(Build.Enter(beat = 1, effect = "fadeMove"))),
                    NodeSpec(id = "sibling", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "x"))),
                    NodeSpec(id = "late", builds = listOf(Build.Enter(beat = 2, effect = "dissolve"))),
                ),
            ),
        ),
    )

    private fun StagePreviewScene.beatOf(nodeId: String): Int =
        played().single().nodes.single { it.id == nodeId }.builds.single().beat

    @Test
    fun `only the previewed build moves, every other element rests as on the stage's step`() {
        val build = Build.Enter(beat = 1, effect = "fadeMove", after = "sibling")
        val scene = assertNotNull(StagePreviewDocuments.scene(crowded, StageEffectPreview("a", "target", 0, build, 500, restStep = 1)))
        assertEquals(PreviewPoint(0, 1), scene.from)
        assertEquals(PreviewPoint(0, 2), scene.to)
        // The only build between the two points is the previewed one.
        assertEquals(2, scene.beatOf("target"))
        assertEquals(null, (scene.played().single().nodes.single { it.id == "target" }.builds.single() as Build.Enter).after)
        // The same-step sibling and the earlier build are done at the start; the later build is still to come.
        assertEquals(1, scene.beatOf("sibling"))
        assertEquals(0, scene.beatOf("early"))
        assertEquals(3, scene.beatOf("late"))
    }

    @Test
    fun `a stage resting before the build keeps the same-step sibling unbuilt`() {
        val build = Build.Enter(beat = 1, effect = "fadeMove")
        val scene = assertNotNull(StagePreviewDocuments.scene(crowded, StageEffectPreview("a", "target", 0, build, 500, restStep = 0)))
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(0, 1), scene.to)
        assertEquals(1, scene.beatOf("target"))
        assertEquals(2, scene.beatOf("sibling"), "it builds only after the preview ends, as on the stage")
        assertEquals(0, scene.beatOf("early"))
    }

    @Test
    fun `a hovered effect without a rest step of its own rests on the step the stage shows`() {
        val build = Build.Enter(beat = 1, effect = "fadeMove")
        val hovered = StageEffectPreview("a", "target", 0, build, 500)
        val onStage = assertNotNull(StagePreviewDocuments.scene(crowded, hovered, presentedStep = 2))
        assertEquals(PreviewPoint(0, 2), onStage.from)
        assertEquals(PreviewPoint(0, 3), onStage.to)
        assertEquals(2, onStage.beatOf("late"), "the later build has played, as the stage shows it")
        // A rest step of its own wins over the stage's step; with neither, the build's own step.
        val own = assertNotNull(StagePreviewDocuments.scene(crowded, hovered.copy(restStep = 0), presentedStep = 2))
        assertEquals(PreviewPoint(0, 0), own.from)
        assertEquals(PreviewPoint(0, 1), assertNotNull(StagePreviewDocuments.scene(crowded, hovered)).from)
    }

    @Test
    fun `a chart flushed on the last step stays whole while another element plays there`() {
        // Four bars over two steps: bar 1 on step 0, then bars 2 to 4 in one flush on the last step.
        val chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B", "C", "D"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0, 4.0))))
        val enter = Build.Enter(beat = 0, effect = "dissolve", by = DeliveryBy.Set, perBeat = true)
        val deck = DeckDocument(
            id = "charts",
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(
                NodeSpec(id = "c", frame = FrameSpec(0.0, 0.0, 800.0, 450.0), chart = chart, builds = listOf(enter)),
                NodeSpec(id = "target", frame = FrameSpec(1200.0, 300.0, 200.0, 200.0)),
            ))),
        )
        val emphasis = Build.Emphasis(beat = 0, effect = "pulse")
        val scene = assertNotNull(StagePreviewDocuments.scene(deck, StageEffectPreview("s", "target", null, emphasis, 500, restStep = 1)))
        val plan = SegmentPlanner.planSegment(scene.document, "s", scene.to.frame)
        assertTrue(plan.tracks.none { it.nodeId == "c" }, "the chart plays nothing on the previewed step")
        assertTrue(plan.tracks.any { it.nodeId == "target" }, "the target plays")
        // Whole from its entrance on, the chart shows every bar at rest too, as the flush left it.
        assertEquals(listOf(enter.copy(perBeat = false)), scene.buildsOf("c"))
        // Resting before the last step, the chart keeps stepping through its bars as in the deck.
        val earlier = assertNotNull(StagePreviewDocuments.scene(deck, StageEffectPreview("s", "target", null, emphasis, 500, restStep = 0)))
        assertEquals(listOf(enter), earlier.buildsOf("c"))
    }

    @Test
    fun `a specimen track that defaults to a later step stays still while another element plays`() {
        val specimens = DeckSpecimenRegistry(listOf(SpecimenDeclaration(
            id = "grower",
            label = "Grower",
            params = emptyList(),
            tracks = listOf(TrackHandle(name = "grow", beat = 1, durationMs = 300), TrackHandle(name = "fade", beat = 0, durationMs = 300)),
            loops = emptyList(),
            content = {},
        )))
        val deck = DeckDocument(
            id = "specimens",
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = listOf(
                NodeSpec(id = "sp", frame = FrameSpec(0.0, 0.0, 400.0, 400.0), specimen = SpecimenPayload(ref = "grower")),
                NodeSpec(id = "target", frame = FrameSpec(1200.0, 300.0, 200.0, 200.0)),
            ))),
        )
        val emphasis = Build.Emphasis(beat = 0, effect = "pulse")
        val preview = StageEffectPreview("s", "target", null, emphasis, 500, restStep = 0)
        val scene = assertNotNull(StagePreviewDocuments.scene(deck, preview, specimens = specimens))
        val plan = SegmentPlanner.planSegment(scene.document, "s", scene.to.frame, specimens = specimens)
        assertTrue(plan.tracks.none { it.nodeId == "sp" }, "the specimen plays nothing on the previewed step")
        assertTrue(plan.tracks.any { it.nodeId == "target" }, "the target plays")
        // The track that already played keeps its step; the one still to come moves on with the slide.
        val tracks = assertNotNull(scene.played().single().nodes.single { it.id == "sp" }.specimen).tracks
        assertEquals(mapOf("grow" to 2, "fade" to 0), tracks.mapValues { it.value.beat })
    }

    @Test
    fun `a transition preview plays the two real slides, unskipped, with the previewed transition`() {
        val transition = TransitionSpec(type = TransitionType.Push)
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageTransitionPreview("a", "b", transition, 500)))
        assertEquals(listOf("a", "b"), scene.played().map { it.id })
        assertEquals(transition, scene.played().first().transition)
        assertEquals(PreviewPoint(0, 1), scene.from)
        assertEquals(PreviewPoint(1, 0), scene.to)
    }

    @Test
    fun `a preview of a deleted slide or node plays nothing`() {
        assertNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "gone", 0, Build.Enter(beat = 1, effect = "dissolve"), 500)))
        assertNull(StagePreviewDocuments.scene(doc, StageTransitionPreview("a", "gone", TransitionSpec(), 500)))
    }

    @Test
    fun `a zoom thumbnail on the previewed slide still finds its target on a third slide`() {
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(
                    NodeSpec(id = "thumb", frame = FrameSpec(100.0, 200.0, 480.0, 270.0), zoom = ZoomPayload(target = "detail")),
                    NodeSpec(id = "n", builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))),
                )),
                SlideSpec(id = "next"),
                SlideSpec(id = "detail", nodes = listOf(NodeSpec(id = "inside"))),
            ),
        )
        val build = Build.Enter(beat = 1, effect = "zoom")
        val effect = assertNotNull(StagePreviewDocuments.scene(deck, StageEffectPreview("hub", "n", 1, build, 500)))
        val transition = assertNotNull(StagePreviewDocuments.scene(deck, StageTransitionPreview("hub", "next", TransitionSpec(), 500)))
        for (scene in listOf(effect, transition)) {
            // The thumbnail looks its target up among all slides of the document it renders.
            val target = assertNotNull(scene.document.slides.firstOrNull { it.id == "detail" })
            assertEquals(listOf("inside"), target.nodes.map { it.id })
            assertEquals(true, target.skipped)
        }
        assertEquals(listOf("hub"), effect.played().map { it.id })
        assertEquals(listOf("hub", "next"), transition.played().map { it.id })
    }

    @Test
    fun `a reprise in the previewed pair still inherits from a hub outside it`() {
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(id = "hub", nodes = listOf(NodeSpec(id = "title"), NodeSpec(id = "body"))),
                SlideSpec(id = "detail"),
                SlideSpec(id = "back", reprise = "hub"),
                SlideSpec(id = "end"),
            ),
        )
        val transition = TransitionSpec(type = TransitionType.Push)
        val scene = assertNotNull(StagePreviewDocuments.scene(deck, StageTransitionPreview("back", "end", transition, 500)))
        assertEquals(listOf("back", "end"), scene.played().map { it.id })
        // The render session resolves reprises against the document it plays.
        val resolved = ZoomNavigation.resolveReprises(scene.document).slides.first { it.id == "back" }
        assertEquals(listOf("title", "body"), resolved.nodes.map { it.id })
        assertEquals(transition, resolved.transition)
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(1, 0), scene.to)
    }

    @Test
    fun `a transition preview out of a return slide starts on its only step, whatever its beats list`() {
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "title"))),
                SlideSpec(id = "back", reprise = "hub", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec())),
                SlideSpec(id = "end"),
            ),
        )
        val scene = assertNotNull(StagePreviewDocuments.scene(deck, StageTransitionPreview("back", "end", TransitionSpec(type = TransitionType.Push), 500)))
        // The preview plays nothing when its start is not a step of the storyboard.
        val playedSteps = ZoomNavigation.playedSlides(scene.document).map { it.beats.size }
        assertEquals(listOf(1, 1), playedSteps)
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(1, 0), scene.to)
    }
}
