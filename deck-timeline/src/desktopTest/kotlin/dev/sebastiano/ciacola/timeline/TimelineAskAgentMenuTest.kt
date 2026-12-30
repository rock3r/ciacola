package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.review.ReviewAgentRequester
import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.ciacola.review.ReviewAnimationRequest
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Ask Agent…" on timeline bars and beat ticks asks about that exact animation. */
class TimelineAskAgentMenuTest {

    private class RecordingRequester : ReviewAgentRequester {
        val asked = mutableListOf<ReviewAnimationRequest>()
        override fun askAbout(nodeId: String?): Boolean = true
        override fun askAboutAnimation(request: ReviewAnimationRequest): Boolean {
            asked += request
            return true
        }
    }

    private val anchor = TimelineMenuAnchor(Rect(400f, 600f, 520f, 624f), windowToken = "window")

    private fun proseController(): Pair<DocumentTimelineController, DocumentTimelineTrackRef.SlideBuildTrack> {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        return controller to controller.selectedTrackRef() as DocumentTimelineTrackRef.SlideBuildTrack
    }

    private fun List<CiacolaContextMenuEntry>.labels() =
        map { (it as? CiacolaContextMenuEntry.Action)?.label ?: "—" }

    private fun List<CiacolaContextMenuEntry>.action(label: String) =
        filterIsInstance<CiacolaContextMenuEntry.Action>().single { it.label == label }

    @Test
    fun `a build bar's menu ends with Ask Agent about that build`() {
        val (controller, ref) = proseController()
        val requester = RecordingRequester()

        val entries = trackRowMenuEntries(controller, ref, requester, elementLabel = "Prose", anchor = anchor)
        assertEquals(listOf("Duplicate", "—", "Delete", "—", "Ask Agent…"), entries.labels())

        entries.action("Ask Agent…").onClick()
        val request = requester.asked.single()
        val animation = request.animation
        assertEquals(ReviewAnimationKind.Build, animation.kind)
        assertEquals("s001", animation.slideId)
        assertEquals("s1:prose", animation.nodeId)
        assertEquals(ref.buildIndex, animation.buildIndex)
        assertEquals(1, animation.beat)
        assertEquals("Prose", animation.elementLabel)
        assertTrue(animation.summary.startsWith("enter fadeMove"), animation.summary)
        assertTrue("duration 300 ms" in animation.summary, animation.summary)
        assertEquals(0, request.sceneIndex)
        assertEquals(1, request.frameIndex, "the comment sits on the Build Step the build starts on")
        assertEquals(anchor.boundsInRoot, request.anchorBoundsInRoot)
        assertEquals("window", request.anchorWindowToken)
    }

    @Test
    fun `without a requester the build menu is unchanged`() {
        val (controller, ref) = proseController()
        assertEquals(listOf("Duplicate", "—", "Delete"), trackRowMenuEntries(controller, ref).labels())
    }

    @Test
    fun `a read-only deck offers only Ask Agent on bars and ticks`() {
        val (_, ref) = proseController()
        val controller = DocumentTimelineController(
            store = DeckDocumentStore(
                TimelineFixtures.deck(),
                initialLoad = DeckLoadState.Loaded,
                initialSync = SyncState.ReadOnly("Read-only fixture"),
            ),
            specimens = TimelineFixtures.specimens(),
        )
        val requester = RecordingRequester()
        // The agent edits the file, not Studio, so the stage and Layers menus offer it here too.
        assertEquals(listOf("Ask Agent…"), trackRowMenuEntries(controller, ref, requester, "Prose", anchor).labels())
        assertEquals(listOf("Ask Agent…"), beatTickMenuEntries(controller, ref.slideId, 1, requester, 0, anchor).labels())
    }

    @Test
    fun `a beat tick asks about its Build Step`() {
        val (controller, ref) = proseController()
        val requester = RecordingRequester()
        val entries = beatTickMenuEntries(controller, ref.slideId, beatIndex = 1, askAgent = requester, sceneIndex = 0, anchor = anchor)
        assertEquals(listOf("Add Build Step After", "—", "Delete Build Step", "—", "Ask Agent…"), entries.labels())

        entries.action("Ask Agent…").onClick()
        val animation = requester.asked.single().animation
        assertEquals(ReviewAnimationKind.BuildStep, animation.kind)
        assertEquals(1, animation.beat)
        assertNull(animation.nodeId)
        assertEquals("2 animations start on this Build Step", animation.summary)
        assertEquals("""slides[id="s001"].beats[1]""", animation.deckPath)
    }

    @Test
    fun `a transition bar asks about the slide's transition`() {
        val controller = TimelineFixtures.controller()
        val ref = DocumentTimelineTrackRef.TransitionTrackBar(
            trackId = "tr:s002->s003:s2:body",
            fromSlideId = "s002",
            toSlideId = "s003",
            fromSceneIndex = 1,
            toSceneIndex = 2,
            nodeId = "s2:body",
            nodeKind = null,
            segmentStartMs = 0,
            trackPlan = TrackPlan(nodeId = "s2:body", buildId = null, startMs = 0, endMs = 400, curve = Curve.Linear),
            isTextMorph = false,
        )
        val requester = RecordingRequester()
        val entries = trackRowMenuEntries(controller, ref, requester, "Body", anchor)
        assertEquals(listOf("Ask Agent…"), entries.labels())

        entries.action("Ask Agent…").onClick()
        val request = requester.asked.single()
        assertEquals(ReviewAnimationKind.Transition, request.animation.kind)
        assertEquals("s002", request.animation.slideId)
        assertEquals("s003", request.animation.toSlideId)
        assertEquals(1, request.sceneIndex)
        assertEquals(1, request.frameIndex, "the transition leaves from the slide's last Build Step")
        assertEquals("dissolve · delay default (0 ms) · duration 400 ms · easing default", request.animation.summary)
        assertEquals("""slides[id="s002"].transition""", request.animation.deckPath)
    }

    @Test
    fun `a Magic Move bar tells which slide has its element`() {
        fun box(id: String, match: String? = null) = NodeSpec(
            id = id,
            match = match,
            frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        val document = DeckDocument(
            id = "talk",
            slides = listOf(
                SlideSpec(
                    id = "one",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(box("old", match = "k"), box("leaves")),
                    transition = TransitionSpec(type = TransitionType.MagicMove),
                ),
                SlideSpec(id = "two", beats = listOf(BeatSpec()), nodes = listOf(box("new", match = "k"), box("arrives"))),
            ),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        val requester = RecordingRequester()
        val bars = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        for (bar in bars) trackRowMenuEntries(controller, bar, requester, "Box", anchor).action("Ask Agent…").onClick()

        assertEquals(
            mapOf<String?, String?>("leaves" to null, "new" to "two", "arrives" to "two"),
            requester.asked.associate { it.animation.nodeId to it.animation.nodeSlideId },
        )
        assertEquals(setOf("one"), requester.asked.map { it.animation.slideId }.toSet())
    }

    @Test
    fun `a header-band transition pill asks about the whole slide transition`() {
        val controller = TimelineFixtures.controller()
        val info = controller.snapshot.transitionHeaders.single { it.fromSlideId == "s002" }
        val requester = RecordingRequester()

        val entries = transitionPillMenuEntries(controller, info, requester, anchor)
        assertEquals(listOf("Ask Agent…"), entries.labels())
        assertEquals("ciacola-context-ask-agent-animation", entries.action("Ask Agent…").testTag)

        entries.action("Ask Agent…").onClick()
        val request = requester.asked.single()
        val animation = request.animation
        assertEquals(ReviewAnimationKind.Transition, animation.kind)
        assertEquals("s002", animation.slideId)
        assertEquals("s003", animation.toSlideId)
        assertNull(animation.nodeId, "the pill is the whole transition, not one element of it")
        assertEquals("Slide 2 → Slide 3", animation.elementLabel)
        assertEquals("dissolve · delay default (0 ms) · duration 400 ms · easing default", animation.summary)
        assertEquals("""slides[id="s002"].transition""", animation.deckPath)
        assertEquals(1, request.sceneIndex)
        assertEquals(1, request.frameIndex, "the transition leaves from the slide's last Build Step")
        assertEquals(anchor.boundsInRoot, request.anchorBoundsInRoot)
        assertEquals("window", request.anchorWindowToken)
    }

    @Test
    fun `a seam without a transition or no requester give the pill no menu, and a read-only deck keeps it`() {
        val controller = TimelineFixtures.controller()
        val requester = RecordingRequester()
        val none = controller.snapshot.transitionHeaders.single { it.fromSlideId == "s001" }
        assertEquals(emptyList(), transitionPillMenuEntries(controller, none, requester, anchor))

        val dissolve = controller.snapshot.transitionHeaders.single { it.fromSlideId == "s002" }
        assertEquals(emptyList(), transitionPillMenuEntries(controller, dissolve, askAgent = null, anchor = anchor))

        val readOnly = DocumentTimelineController(
            store = DeckDocumentStore(
                TimelineFixtures.deck(),
                initialLoad = DeckLoadState.Loaded,
                initialSync = SyncState.ReadOnly("Read-only fixture"),
            ),
            specimens = TimelineFixtures.specimens(),
        )
        assertEquals(listOf("Ask Agent…"), transitionPillMenuEntries(readOnly, dissolve, requester, anchor).labels())
        assertTrue(requester.asked.isEmpty())
    }

    @Test
    fun `the build summary names kind, effect, delay, duration and easing`() {
        val authored = Build.Exit(beat = 2, effect = "dissolve", delayMs = 120, durationMs = 640, curve = Curve.EaseOut, after = "b1")
        assertEquals(
            "exit dissolve · after b1 · delay 120 ms · duration 640 ms · easing easeOut",
            buildAnimationSummary(authored, plan = null),
        )
        val defaults = Build.Enter(beat = 1, effect = "fadeMove")
        val plan = TrackPlan(nodeId = "n", buildId = null, startMs = 100, endMs = 600, curve = Curve.EaseInOut)
        assertEquals(
            "enter fadeMove · delay default (0 ms) · duration default (500 ms) · easing default (easeInOut)",
            buildAnimationSummary(defaults, plan),
        )
        assertEquals("cubicBezier(0.2, 0.0, 0.0, 1.0)", curveLabel(Curve.Bezier(0.2, 0.0, 0.0, 1.0)))
    }
}
