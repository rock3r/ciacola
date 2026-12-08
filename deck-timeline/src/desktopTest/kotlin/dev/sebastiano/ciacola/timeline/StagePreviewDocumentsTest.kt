package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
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

    @Test
    fun `an effect preview swaps the build and plays its step on the slide alone`() {
        val build = Build.Enter(beat = 1, effect = "zoom")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", 0, build, 500)))
        assertEquals(listOf("a"), scene.document.slides.map { it.id })
        assertEquals(listOf(build), scene.document.slides.single().nodes.single().builds)
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(0, 1), scene.to)
    }

    @Test
    fun `a build on step 0 gets an empty step in front, and a new build is added`() {
        val build = Build.Emphasis(beat = 0, effect = "pulse")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", null, build, 500)))
        val builds = scene.document.slides.single().nodes.single().builds
        assertEquals(listOf("dissolve", "pulse"), builds.map { (it as? Build.Enter)?.effect ?: (it as Build.Emphasis).effect })
        assertEquals(PreviewPoint(0, 0), scene.from)
        assertEquals(PreviewPoint(0, 1), scene.to)
        assertEquals(1, (builds.last() as Build.Emphasis).beat)
    }

    @Test
    fun `a build on a step the slide lacks gets the step`() {
        val build = Build.Exit(beat = 3, effect = "dissolve")
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "n", null, build, 500)))
        assertEquals(4, scene.document.slides.single().beats.size)
        assertEquals(PreviewPoint(0, 3), scene.to)
    }

    @Test
    fun `a transition preview plays the two real slides, unskipped, with the previewed transition`() {
        val transition = TransitionSpec(type = TransitionType.Push)
        val scene = assertNotNull(StagePreviewDocuments.scene(doc, StageTransitionPreview("a", "b", transition, 500)))
        assertEquals(listOf("a", "b"), scene.document.slides.map { it.id })
        assertEquals(transition, scene.document.slides.first().transition)
        assertEquals(false, scene.document.slides.last().skipped)
        assertEquals(PreviewPoint(0, 1), scene.from)
        assertEquals(PreviewPoint(1, 0), scene.to)
    }

    @Test
    fun `a preview of a deleted slide or node plays nothing`() {
        assertNull(StagePreviewDocuments.scene(doc, StageEffectPreview("a", "gone", 0, Build.Enter(beat = 1, effect = "dissolve"), 500)))
        assertNull(StagePreviewDocuments.scene(doc, StageTransitionPreview("a", "gone", TransitionSpec(), 500)))
    }
}
