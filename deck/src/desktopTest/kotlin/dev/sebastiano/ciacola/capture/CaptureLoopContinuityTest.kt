package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.timeline.DocumentTimelinePlannerCache
import kotlin.test.Test
import kotlin.test.assertTrue

class CaptureLoopContinuityTest {

    @Test
    fun `an outgoing slide's loop keeps advancing through the slide change`() {
        val resolved = DeckAgentCli.resolveAndDecodeDeck("foundation", null)
        val doc = (resolved.decodeResult as DeckDecodeResult.Success).document
        val slides = doc.slides.filterNot { it.skipped }
        val snapshot = DocumentTimelinePlannerCache().buildSnapshot(
            document = doc,
            themeName = DocumentThemeResolver.resolveActiveThemeName(doc),
            specimens = resolved.entry.specimens,
        ).snapshot
        val timeline = CaptureTimeline(snapshot)
        val planner = CapturePlanner(doc, slides, timeline)
        val outgoing = planner.sceneIndexOf("ambient-loop")

        // Loops whose Timeline bar belongs to the outgoing slide.
        val loopIds = snapshot.tracks
            .filter { it.trackId.startsWith("doc:loop:") && it.blocks.any { b -> b.sceneIndex == outgoing } }
            .map { it.trackId.removePrefix("doc:loop:") }
        assertTrue(loopIds.isNotEmpty(), "Expected the ambient-loop slide to declare a loop")

        val plan = planner.plan(
            CaptureRequest(
                deck = "foundation",
                videos = listOf(VideoTarget(from = SlideBeat("ambient-loop"), to = SlideBeat("highlighted-code"), fps = 30)),
            ),
        )
        val frames = plan.clips.single().frames
        assertTrue(frames.any { it.moment.phase == "transition" && it.moment.slideId == "highlighted-code" })
        // Every frame while the outgoing slide is still on stage: its rest, then the slide change.
        val onStage = frames.filter { it.moment.slideId == "ambient-loop" || it.moment.phase == "transition" }
        for (loopId in loopIds) {
            var previous = Long.MIN_VALUE
            for (frame in onStage) {
                val origin = timeline.loopOriginMs(loopId, frame.clockMs) ?: error("No origin for loop $loopId")
                val elapsed = frame.clockMs - origin
                assertTrue(
                    elapsed > previous,
                    "Loop $loopId went from $previous ms to $elapsed ms at deck time ${frame.moment.timeMs} " +
                        "(${frame.moment.phase} into ${frame.moment.slideId})",
                )
                previous = elapsed
            }
        }
    }
}
