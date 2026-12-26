package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Opening a loop shows it: the stage goes to a slide and a build step with the loop's element, when it is not on one. */
class LoopOpensOnStageTest {

    private val specimens = deckSpecimens {
        specimen("demo.shared", "Shared") {
            loop(name = "spin", label = "Spin", periodMs = 2_000L)
            content {}
        }
        specimen("demo.own", "Own") {
            loop(name = "spin", label = "Own spin", periodMs = 2_000L, perNode = true)
            content {}
        }
    }

    private fun loopNode(id: String, vararg builds: Build, ref: String = "demo.shared") = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 200.0),
        specimen = SpecimenPayload(ref = ref),
        builds = builds.toList(),
    )

    private fun slide(id: String, vararg nodes: NodeSpec, skipped: Boolean = false) =
        SlideSpec(id = id, beats = List(3) { BeatSpec() }, nodes = nodes.toList(), skipped = skipped)

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)

    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", durationMs = 300)

    private fun controller(vararg slides: SlideSpec) = DocumentTimelineController(
        store = DeckDocumentStore(DeckDocument(id = "loops", slides = slides.toList()), initialLoad = DeckLoadState.Loaded),
        specimens = specimens,
    )

    /** The playhead at rest on [beat] of the slide at [scene], as after a click on its header. */
    private fun DocumentTimelineController.goTo(scene: Int, beat: Int) {
        seekToMs(snapshot.snapshot.eventBeats.first { it.sceneIndex == scene && it.frameIndex == beat }.timeMs, allowCrossSlide = true)
        assertPresents(scene, beat, "precondition")
    }

    private fun DocumentTimelineController.assertPresents(scene: Int, beat: Int, message: String) {
        assertEquals(scene to beat, currentPresentedSceneIndex to currentPresentedBeatIndex, message)
        val rest = snapshot.snapshot.eventBeats.first { it.sceneIndex == scene && it.frameIndex == beat }.timeMs
        assertEquals(rest, playheadMs, "$message: the playhead is where the build step rests")
    }

    /** Opens the loop and returns the times the stage was sent to. */
    private fun DocumentTimelineController.open(loopId: String = SHARED): List<Int> {
        val seeks = mutableListOf<Int>()
        onPlayheadChanged = { seeks += it }
        enterLoopSubComp(loopId)
        onPlayheadChanged = null
        assertEquals(loopId, activeSubCompLoopId, "the loop is open")
        assertEquals(DocumentTimelineSelection.Loop(loopId), selection, "the loop is selected")
        assertFalse(isPlaying)
        return seeks
    }

    @Test
    fun `a loop of another slide takes the stage there`() {
        val c = controller(slide("s1"), slide("s2", loopNode("a")))
        c.goTo(0, 1)
        assertEquals(1, c.open().size, "the stage moves once")
        c.assertPresents(1, 0, "after")
        val scenes = c.activeSubCompLoopRef()!!.sceneIndices
        assertEquals("Slide 2 › Spin loop", loopSubCompBreadcrumb(scenes, c.currentPresentedSceneIndex, "Spin"))
    }

    @Test
    fun `a loop that enters later takes the stage to the step that shows it`() {
        val c = controller(slide("s1", loopNode("a", enter(2))))
        c.goTo(0, 0)
        c.open()
        c.assertPresents(0, 2, "after")
    }

    @Test
    fun `a loop inside a group that enters later goes to the step that shows both`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 500.0, h = 500.0),
            stack = ContainerPayload(children = listOf(loopNode("a"))),
            builds = listOf(enter(1)),
        )
        val c = controller(slide("s1", group))
        c.goTo(0, 0)
        c.open()
        c.assertPresents(0, 1, "after")
    }

    @Test
    fun `a return slide shows the loops of its hub`() {
        val hub = slide("hub", loopNode("a", enter(2)), loopNode("own", ref = "demo.own"))
        val back = SlideSpec(id = "back", beats = listOf(BeatSpec()), reprise = "hub")
        val c = controller(hub, slide("s2"), back, slide("s4"))
        c.goTo(2, 0)
        assertEquals(emptyList(), c.open(), "the return slide shows the loop already")
        c.assertPresents(2, 0, "after")

        c.goTo(3, 0)
        c.open()
        c.assertPresents(2, 0, "the return slide is the nearest one that shows the loop")

        val own = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first { it.perNode && it.slideId == "back" }
        c.goTo(3, 0)
        c.open(own.loopId)
        c.assertPresents(2, 0, "a loop of one element of the return slide")
    }

    @Test
    fun `a loop that has left goes back to its first step`() {
        val c = controller(slide("s1", loopNode("a", exit(1))))
        c.goTo(0, 2)
        c.open()
        c.assertPresents(0, 0, "after")
    }

    @Test
    fun `a loop on the stage keeps the build step and the playhead`() {
        val c = controller(slide("s1", loopNode("a")), slide("s2", loopNode("b", enter(1))))
        c.goTo(1, 2)
        val between = c.playheadMs - 1
        c.seekToMs(between, allowCrossSlide = true)
        val before = c.currentPresentedSceneIndex to c.currentPresentedBeatIndex
        assertEquals(emptyList(), c.open(), "the stage does not move")
        assertEquals(between, c.playheadMs)
        assertEquals(before, c.currentPresentedSceneIndex to c.currentPresentedBeatIndex)
    }

    @Test
    fun `a shared loop stays on the presented slide, at the step that shows it`() {
        val c = controller(slide("s1", loopNode("a")), slide("s2", loopNode("b", enter(1))), slide("s3", loopNode("c")))
        c.goTo(1, 0)
        c.open()
        c.assertPresents(1, 1, "after")
    }

    @Test
    fun `a shared loop goes to the nearest slide that has it`() {
        val slides = arrayOf(slide("s1", loopNode("a")), slide("s2"), slide("s3"), slide("s4", loopNode("b")))
        val near = controller(*slides)
        near.goTo(2, 0)
        near.open()
        near.assertPresents(3, 0, "the next slide is nearer than the first")

        val tie = controller(slides[0], slides[1], slides[3])
        tie.goTo(1, 0)
        tie.open()
        tie.assertPresents(0, 0, "the earlier one of two at the same distance")
    }

    @Test
    fun `one element of several on the stage is enough`() {
        val c = controller(slide("s1", loopNode("a", enter(2)), loopNode("b", exit(2))))
        c.goTo(0, 1)
        assertEquals(emptyList(), c.open())
        c.assertPresents(0, 1, "after")
    }

    @Test
    fun `a loop of one element goes to that element, not to another one of the same kind`() {
        val c = controller(
            slide("s1", loopNode("a", ref = "demo.own"), loopNode("b", enter(2), ref = "demo.own")),
            slide("s2", loopNode("b", ref = "demo.own")),
        )
        c.goTo(0, 0)
        c.open("s1/b/spin")
        c.assertPresents(0, 2, "after")
    }

    @Test
    fun `a skipped slide is never the target`() {
        val c = controller(slide("s1"), slide("skipped", loopNode("a"), skipped = true), slide("s3"), slide("s4", loopNode("b")))
        c.goTo(0, 0)
        c.open()
        assertEquals("s4", c.currentPresentedSlideId)
        c.assertPresents(2, 0, "after, counted without the skipped slide")
    }

    @Test
    fun `playback locked to one slide does not hold the stage back`() {
        val c = controller(slide("s1"), slide("s2", loopNode("a")))
        c.goTo(0, 0)
        c.playCurrentSlideOnly = true
        c.open()
        c.assertPresents(1, 0, "after")
    }

    @Test
    fun `the stage moves before the loop is open, so a running playback ends`() {
        val c = controller(slide("s1"), slide("s2", loopNode("a")))
        c.goTo(0, 0)
        c.isPlaying = true
        var openLoopAtSeek: String? = "none"
        c.onPlayheadChanged = { openLoopAtSeek = c.activeSubCompLoopId }
        c.enterLoopSubComp(SHARED)
        assertNull(openLoopAtSeek)
        assertFalse(c.isPlaying)
    }

    @Test
    fun `an element of the slide that goes away is deselected, and one of the same slide is not`() {
        val c = controller(slide("s1", loopNode("a", enter(1))), slide("s2", loopNode("x", ref = "demo.own")))
        val picked = mutableListOf<String?>()
        c.goTo(0, 0)
        c.onSelectedNodeChanged = { picked += it }
        c.open()
        c.assertPresents(0, 1, "same slide")
        assertTrue(picked.isEmpty(), "a step of the same slide keeps the selected element")

        c.exitLoopSubComp()
        c.open("s2/x/spin")
        c.assertPresents(1, 0, "other slide")
        assertEquals(listOf<String?>(null), picked)
        assertNull(c.highlightedNodeId)
    }

    @Test
    fun `an unknown loop changes nothing`() {
        val c = controller(slide("s1"), slide("s2", loopNode("a")))
        c.goTo(0, 1)
        c.enterLoopSubComp("gone/spin")
        c.assertPresents(0, 1, "after")
        assertNull(c.activeSubCompLoopId)
    }

    private companion object {
        const val SHARED = "demo.shared/spin"
    }
}
