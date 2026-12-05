package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Resizing a Magic Move text morph bar in the timeline ends at the requested length, whatever owns
 * its timing: the element's own duration (`transition.elements`), an explicit shared move phase, or
 * an explicit exit phase. Both resize paths are covered: changing the base duration `D`, and the
 * fallback that writes explicit morph phases when no `D` reaches the request.
 */
class MagicMoveTextMorphResizeTableTest {

    private enum class Path { Base, Fallback }

    private data class Case(val element: Boolean, val move: Boolean, val exit: Boolean) {
        override fun toString() = "element=$element, move phase=$move, exit phase=$exit"
    }

    private fun textNode(text: String) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(text)),
    )

    private fun deck(case: Case): DeckDocument {
        val phases = if (case.move || case.exit) {
            Phases(
                exit = if (case.exit) Timing(durationMs = 2_000) else null,
                move = if (case.move) Timing(durationMs = 5_000, curve = Curve.Linear) else null,
            )
        } else {
            null
        }
        return DeckDocument(
            id = "mm-resize-table",
            title = "Magic Move resize table",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(textNode("one two")),
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        durationMs = 600,
                        curve = Curve.Linear,
                        phases = phases,
                        elements = if (case.element) mapOf("t" to MagicMoveElementSpec(durationMs = 1_000)) else emptyMap(),
                    ),
                ),
                SlideSpec(id = "s2", nodes = listOf(textNode("one three"))),
            ),
        )
    }

    private fun DocumentTimelineController.morphRef() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.fromSlideId == "s1" && it.nodeId == "t" && it.isTextMorph }

    /** Resizes the bar to [requestMs] on a fresh deck; returns the path taken and the final length. */
    private fun resize(case: Case, requestMs: Int): Pair<Path, Int> {
        val store = DeckDocumentStore(deck(case), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val plan = DocumentTimelineMutationSupport.planTransitionTextMorphResize(
            store.document, controller.activeThemeName, controller.snapshot, controller.morphRef(), requestMs,
        )
        val path = if (plan?.morphPhaseDurations.orEmpty().isNotEmpty()) Path.Fallback else Path.Base
        assertTrue(controller.resizeTrackBarDuration(controller.morphRef(), requestMs, useActiveGesture = false), "$case: resized")
        return path to controller.morphRef().trackPlan.durationMs
    }

    private fun currentLength(case: Case): Int {
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck(case), initialLoad = DeckLoadState.Loaded))
        return controller.morphRef().trackPlan.durationMs
    }

    @Test
    fun everyResizeEndsAtTheRequestedLength() {
        val cases = listOf(false, true).flatMap { element ->
            listOf(false, true).flatMap { move -> listOf(false, true).map { exit -> Case(element, move, exit) } }
        }
        for (case in cases) {
            val current = currentLength(case)
            // Growing and shrinking by changing `D`.
            for (request in listOf(current + 700, (current * 3) / 4)) {
                if (case.exit && request < 2_000) continue // The fixed exit floors every `D`.
                val (path, length) = resize(case, request)
                assertEquals(Path.Base, path, "$case → $request ms takes the base path")
                assertEquals(request, length, "$case: base path ends at the request (was $current ms)")
            }
            // Below the fixed 2000 ms exit, no `D` reaches the request: explicit phases are written.
            if (case.exit) {
                val (path, length) = resize(case, 1_900)
                assertEquals(Path.Fallback, path, "$case → 1900 ms takes the fallback")
                assertEquals(1_900, length, "$case: fallback ends at the request (was $current ms)")
            }
        }
    }
}
