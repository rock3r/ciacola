package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.PlaybackAction
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackContinuousMotionTest {
    private val beats = listOf(BeatSpec(), BeatSpec(), BeatSpec())

    private fun clip(builds: List<Build> = emptyList()) =
        NodeSpec(id = "clip", image = ImagePayload(src = "loop.webp"), builds = builds)

    private fun motionAt(
        slide: SlideSpec,
        beat: Int,
        isPlayableClip: (ImagePayload) -> Boolean = { true },
    ) = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
        slide = slide,
        beatIndex = beat,
        specimens = DeckSpecimenRegistry.Empty,
        isPlayableClip = PlayableClipProbe { _, _, image -> if (isPlayableClip(image)) null else false },
    )

    @Test
    fun autoplayClipOnStageIsContinuousMotion() {
        val slide = SlideSpec(id = "s", beats = beats, nodes = listOf(clip()))
        assertTrue(motionAt(slide, 0))
    }

    @Test
    fun clipBeforeEnterOrAfterExitIsNotContinuousMotion() {
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                clip(listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Exit(beat = 2, effect = "dissolve"))),
            ),
        )
        assertFalse(motionAt(slide, 0))
        assertTrue(motionAt(slide, 1))
        assertFalse(motionAt(slide, 2))
    }

    @Test
    fun clipInsideAbsentContainerIsNotContinuousMotion() {
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                NodeSpec(
                    id = "group",
                    stack = ContainerPayload(children = listOf(clip())),
                    builds = listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Exit(beat = 2, effect = "dissolve")),
                ),
            ),
        )
        assertFalse(motionAt(slide, 0))
        assertTrue(motionAt(slide, 1))
        assertFalse(motionAt(slide, 2))
    }

    @Test
    fun singleFrameClipIsAStill() {
        val slide = SlideSpec(id = "s", beats = beats, nodes = listOf(clip()))
        assertFalse(motionAt(slide, 0, isPlayableClip = { false }))
    }

    @Test
    fun loopingEmphasisHoldsMotionOnlyOnItsBeat() {
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                NodeSpec(
                    id = "title",
                    builds = listOf(
                        Build.Emphasis(beat = 1, effect = "pulse", repeat = BuildRepeat.Loop),
                        Build.Emphasis(beat = 2, effect = "pulse"),
                    ),
                ),
            ),
        )
        assertFalse(motionAt(slide, 0))
        assertTrue(motionAt(slide, 1))
        assertFalse(motionAt(slide, 2))
    }

    @Test
    fun changeBuildSwappingInAClipIsJudgedOnTheResolvedImage() {
        val toClip = buildJsonObject { put("image", buildJsonObject { put("src", JsonPrimitive("loop.webp")) }) }
        val toStill = buildJsonObject { put("image", buildJsonObject { put("src", JsonPrimitive("still.png")) }) }
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                NodeSpec(
                    id = "swap",
                    image = ImagePayload(src = "still.png"),
                    builds = listOf(Build.Change(beat = 1, set = toClip), Build.Change(beat = 2, set = toStill)),
                ),
            ),
        )
        assertFalse(motionAt(slide, 0))
        assertTrue(motionAt(slide, 1))
        assertFalse(motionAt(slide, 2))
    }

    @Test
    fun liveProbeSeesTheResolvedNodeIdentity() {
        val seen = mutableListOf<Triple<String, String, String>>()
        val slide = SlideSpec(id = "s", beats = beats, nodes = listOf(clip()))
        DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
            slide = slide,
            beatIndex = 0,
            specimens = DeckSpecimenRegistry.Empty,
            isPlayableClip = PlayableClipProbe { slideId, nodeId, image ->
                seen += Triple(slideId, nodeId, image.src)
                null
            },
        )
        assertEquals(listOf(Triple("s", "clip", "loop.webp")), seen)
    }

    @Test
    fun outgoingCrossHalfBelongsToTheFinalBeat() {
        val cross = DocSegment.Cross(fromSlideId = "a", toSlideId = "b")
        val lastBeat = { id: String -> if (id == "a") 2 else 0 }
        val outgoing = DocumentDeckPlaybackInsights.activeLocationForSegment(cross, 0.25f, lastBeat)
        assertEquals("a", outgoing?.slideId)
        assertEquals(2, outgoing?.beatIndex)
        val incoming = DocumentDeckPlaybackInsights.activeLocationForSegment(cross, 0.75f, lastBeat)
        assertEquals("b", incoming?.slideId)
        assertEquals(0, incoming?.beatIndex)
    }

    @Test
    fun animatedClipPayloadsIncludeClipsSwappedInByChangeBuilds() {
        val toClip = buildJsonObject { put("image", buildJsonObject { put("src", JsonPrimitive("later.gif")) }) }
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                clip(),
                NodeSpec(id = "photo", image = ImagePayload(src = "photo.png")),
                NodeSpec(id = "swap", image = ImagePayload(src = "still.png"), builds = listOf(Build.Change(beat = 1, set = toClip))),
            ),
        )
        val sources = DocumentDeckPlaybackInsights.animatedClipPayloads(DeckDocument(id = "d", slides = listOf(slide)))
            .map { it.src }.toSet()
        assertEquals(setOf("loop.webp", "later.gif"), sources)
    }

    @Test
    fun liveClipPlayheadOverridesTheBeatCommands() {
        val paused = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(clip(listOf(Build.Playback(beat = 0, action = PlaybackAction.Pause)))),
        )
        assertFalse(motionAt(paused, 0))
        fun withLive(slide: SlideSpec, live: Boolean?) = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
            slide = slide,
            beatIndex = 0,
            specimens = DeckSpecimenRegistry.Empty,
            isPlayableClip = PlayableClipProbe { _, _, _ -> live },
        )
        assertTrue(withLive(paused, live = true), "a clip the presenter resumed plays")
        val autoplay = SlideSpec(id = "s", beats = beats, nodes = listOf(clip()))
        assertFalse(withLive(autoplay, live = false), "a finished or paused playhead is still")
        assertTrue(withLive(autoplay, live = null), "without a playhead the beat commands decide")
    }

    @Test
    fun hotspotAttributionIgnoresContentThatIsNotOnStage() {
        val slide = SlideSpec(
            id = "s",
            beats = beats,
            nodes = listOf(
                NodeSpec(
                    id = "sparks",
                    particles = ParticlesPayload(),
                    builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
                ),
                clip(),
            ),
        )
        // On beat 0 the particles outweigh the clip; on beat 1 they are exiting, so they still count.
        assertEquals("sparks", DocumentDeckPlaybackInsights.attributeHotspotNode(slide, 0, DeckSpecimenRegistry.Empty)?.id)
        assertEquals("sparks", DocumentDeckPlaybackInsights.attributeHotspotNode(slide, 1, DeckSpecimenRegistry.Empty)?.id)
        // Once gone, only the clip is left to blame.
        assertEquals("clip", DocumentDeckPlaybackInsights.attributeHotspotNode(slide, 2, DeckSpecimenRegistry.Empty)?.id)
    }

    @Test
    fun pausedAmbientMotionStopsLoopsButNotClips() {
        val particles = SlideSpec(id = "s", beats = beats, nodes = listOf(NodeSpec(id = "sparks", particles = ParticlesPayload())))
        val clipSlide = SlideSpec(id = "s", beats = beats, nodes = listOf(clip()))
        for ((reduced, paused) in listOf(true to false, false to true)) {
            fun motion(slide: SlideSpec) = DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                slide = slide,
                beatIndex = 0,
                specimens = DeckSpecimenRegistry.Empty,
                reducedMotion = reduced,
                ambientLoopsPaused = paused,
            )
            assertFalse(motion(particles))
            assertTrue(motion(clipSlide))
        }
        assertTrue(motionAt(particles, 0))
    }
}
