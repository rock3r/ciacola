package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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
        assertEquals(listOf("dissolve", "pulse"), builds.map { (it as? Build.Enter)?.effect ?: (it as Build.Emphasis).effect })
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(0, 1), scene.to)
        assertEquals(1, (builds.last() as Build.Emphasis).beat)
        assertEquals(2, (builds.first() as Build.Enter).beat, "the existing step-1 build stays after the preview")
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
}
