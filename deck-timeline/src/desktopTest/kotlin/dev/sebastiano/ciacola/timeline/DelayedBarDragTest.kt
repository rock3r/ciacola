package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A drag of a bar whose build has its own delay (a "With previous" build that waits 200 ms). Every
 * move of one drag is written onto the document as it was when the drag began, so the drag must
 * also read the delay from that document. When it read the delay from the live preview instead,
 * the bar jumped between two positions while the pointer stayed still, and the drop could keep
 * nothing of what the author saw.
 */
class DelayedBarDragTest {

    private fun deck(): DeckDocument = DeckDocument(
        id = "delayed-bar-drag",
        title = "Delayed bar drag",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "One step",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "first",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
                        text = TextPayload(value = RichTextValue.Plain("First"), style = "body"),
                        builds = listOf(Build.Enter(beat = 1, id = "first-in", effect = "dissolve", durationMs = 300)),
                    ),
                    NodeSpec(
                        id = "delayed",
                        frame = FrameSpec(x = 100.0, y = 300.0, w = 400.0, h = 100.0),
                        text = TextPayload(value = RichTextValue.Plain("Delayed"), style = "body"),
                        builds = listOf(
                            Build.Enter(beat = 1, id = "delayed-in", effect = "dissolve", durationMs = 300, delayMs = 200),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DocumentTimelineController.delayedRef(): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "delayed" }

    @Test
    fun theBarStaysUnderThePointerAndTheDropKeepsWhatWasShown() {
        val store = DeckDocumentStore()
        store.loadInitial(deck())
        val controller = DocumentTimelineController(store = store, specimens = deckSpecimens { })
        val ref = controller.delayedRef()
        assertTrue(ref.isUnsequenced, "the delayed build plays with the first one")
        assertEquals(200, ref.trackPlan.startMs, "the bar starts after its own 200 ms delay")

        // One drag: the pointer goes to the step's start, stays there for two more events, then moves 40 ms on.
        assertTrue(controller.beginGesture("Move Delayed"))
        val starts = listOf(0, 0, 0, 40).map { target ->
            assertTrue(controller.dragTrackBarStart(controller.delayedRef(), target, useActiveGesture = true))
            controller.delayedRef().trackPlan.startMs
        }
        assertEquals(listOf(0, 0, 0, 40), starts, "the bar follows the pointer and never jumps")
        controller.commitActiveGesture()

        assertFalse(store.hasOpenTransaction)
        assertEquals(40, controller.delayedRef().trackPlan.startMs, "the drop keeps the position the drag showed")
        assertEquals(1, store.undoHistoryLabels().size, "the drag is one undo step")
        store.undo()
        assertEquals(deck(), store.document, "undo puts the bar back")
    }

    @Test
    fun aDragBackPastTheDelayStillFollowsThePointer() {
        val store = DeckDocumentStore()
        store.loadInitial(deck())
        val controller = DocumentTimelineController(store = store, specimens = deckSpecimens { })

        assertTrue(controller.beginGesture("Move Delayed"))
        val starts = listOf(50, 300, 120, 300, 300).map { target ->
            assertTrue(controller.dragTrackBarStart(controller.delayedRef(), target, useActiveGesture = true))
            controller.delayedRef().trackPlan.startMs
        }
        assertEquals(listOf(50, 300, 120, 300, 300), starts)
        controller.commitActiveGesture()
        assertEquals(300, controller.delayedRef().trackPlan.startMs)
        assertEquals(1, store.undoHistoryLabels().size)
    }
}
