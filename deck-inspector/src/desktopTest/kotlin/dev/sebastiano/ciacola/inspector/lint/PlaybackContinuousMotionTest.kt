package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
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
        isPlayableClip = isPlayableClip,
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
}
