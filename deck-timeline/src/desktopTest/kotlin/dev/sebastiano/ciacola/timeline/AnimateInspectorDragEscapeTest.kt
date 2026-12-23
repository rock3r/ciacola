package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Esc while an Animate inspector drag is still held down: the Bezier curve canvas, a slider (spring
 * damping, loop period) and a text morph phase bar. Esc cancels the drag: the document goes back to
 * how it was at the press, and the rest of the drag, up to the release, changes nothing and adds no
 * undo step. Before the fix each later move was saved as an undo step of its own.
 */
@OptIn(ExperimentalTestApi::class)
class AnimateInspectorDragEscapeTest {

    private fun text(id: String, value: String, y: Double, build: Build, morph: TextMorphSpec? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain(value), style = "body", morph = morph),
        builds = listOf(build),
    )

    private fun deck(): DeckDocument = DeckDocument(
        id = "animate-drag-escape",
        title = "Animate drag escape",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text(
                        "bez", "Bezier", 100.0,
                        Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300, curve = Curve.Bezier(0.25, 0.1, 0.25, 1.0)),
                    ),
                    text(
                        "spr", "Spring", 250.0,
                        Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300, curve = Curve.Spring(damping = 0.6, stiffness = 300.0)),
                    ),
                    text(
                        "morph", "What is a shader?", 400.0,
                        Build.Change(
                            beat = 1,
                            id = "morph-change",
                            set = buildJsonObject { putJsonObject("text") { put("value", "A shader is a function") } },
                            morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 20)),
                        ),
                        morph = TextMorphSpec(by = MorphBy.Word),
                    ),
                    NodeSpec(
                        id = "pulse",
                        frame = FrameSpec(x = 1100.0, y = 200.0, w = 400.0, h = 300.0),
                        specimen = SpecimenPayload(ref = "demo.pulse"),
                    ),
                ),
            ),
        ),
    )

    private class Fixture(val store: DeckDocumentStore, val controller: DocumentTimelineController, val initial: DeckDocument)

    private fun fixture(): Fixture {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        return Fixture(store, DocumentTimelineController(store = store, specimens = TimelineFixtures.specimens()), store.document)
    }

    private fun DocumentTimelineController.trackOf(nodeId: String): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == nodeId }

    /** The Animate inspector of [nodeId]'s build, or of the first loop when [nodeId] is `null`. */
    private fun ComposeUiTest.mountInspector(nodeId: String?): Fixture {
        val f = fixture()
        if (nodeId != null) {
            f.controller.selectTrack(f.controller.trackOf(nodeId).trackId)
        } else {
            f.controller.selectLoop(loopId(f))
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = f.controller) }
            }
        }
        waitForIdle()
        return f
    }

    private fun loopId(f: Fixture): String = f.controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId

    /** Drags [tag] along +x from [start], presses Esc while the pointer is down, drags on and releases. */
    private fun ComposeUiTest.dragWithEscape(f: Fixture, tag: String, start: Offset, step: Offset = Offset(12f, -4f)) {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        node.performTouchInput {
            down(Offset(width * start.x, height * start.y))
            repeat(4) { moveBy(step, delayMillis = 16L) }
        }
        waitForIdle()
        assertTrue(f.controller.hasActiveGesture, "the drag is open before Esc")
        assertNotEquals(f.initial, f.store.document, "the drag edits before Esc")

        runOnIdle {
            assertTrue(f.controller.cancelInnermost())
        }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "Esc puts the document back as it was at the press")

        node.performTouchInput { repeat(5) { moveBy(step, delayMillis = 16L) } }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "the drag after Esc edits nothing while the pointer is still down")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the drag after Esc saves no edits")
        node.performTouchInput { up() }
        waitForIdle()

        assertFalse(f.store.hasOpenTransaction, "no transaction stays open")
        assertFalse(f.controller.hasActiveGesture, "no gesture stays open")
        assertEquals(f.initial, f.store.document, "the release changes nothing")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the cancelled drag adds no undo step")
    }

    private fun ComposeUiTest.dragToTheEnd(f: Fixture, tag: String, start: Offset, step: Offset = Offset(12f, -4f)) {
        onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(Offset(width * start.x, height * start.y))
            repeat(6) { moveBy(step, delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertFalse(f.store.hasOpenTransaction)
        assertNotEquals(f.initial, f.store.document, "the drag edits")
        assertEquals(1, f.store.undoHistoryLabels().size, "one drag is one undo step")
    }

    @Test
    fun escCancelsABezierHandleDrag() = runComposeUiTest {
        val f = mountInspector("bez")
        dragWithEscape(f, "ciacola-bezier-editor", start = Offset(0.25f, 0.6f))
    }

    @Test
    fun aBezierHandleDragWithoutEscIsOneUndoStep() = runComposeUiTest {
        val f = mountInspector("bez")
        dragToTheEnd(f, "ciacola-bezier-editor", start = Offset(0.25f, 0.6f))
    }

    @Test
    fun escCancelsASpringDampingSliderDrag() = runComposeUiTest {
        val f = mountInspector("spr")
        dragWithEscape(f, "ciacola-inspector-damping-slider", start = Offset(0.3f, 0.5f), step = Offset(15f, 0f))
    }

    @Test
    fun aSpringDampingSliderDragWithoutEscIsOneUndoStep() = runComposeUiTest {
        val f = mountInspector("spr")
        dragToTheEnd(f, "ciacola-inspector-damping-slider", start = Offset(0.3f, 0.5f), step = Offset(15f, 0f))
    }

    @Test
    fun escCancelsALoopPeriodSliderDrag() = runComposeUiTest {
        val f = mountInspector(null)
        dragWithEscape(f, "ciacola-loop-period-slider-${loopId(f)}", start = Offset(0.3f, 0.5f), step = Offset(15f, 0f))
    }

    private fun ComposeUiTest.mountMorphPhases(): Fixture {
        val f = fixture()
        val ref = f.controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.isTextMorph }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 400.dp)) { TextMorphPhasesEditor(controller = f.controller, trackRef = ref) }
            }
        }
        waitForIdle()
        return f
    }

    @Test
    fun escCancelsATextMorphPhaseBarDrag() = runComposeUiTest {
        val f = mountMorphPhases()
        dragWithEscape(f, "ciacola-text-morph-phase-move-bar", start = Offset(0.5f, 0.5f), step = Offset(10f, 0f))
    }

    @Test
    fun aPhaseBarDraggedBackToItsStartChangesNothing() = runComposeUiTest {
        val f = mountMorphPhases()
        for (part in listOf("bar", "resize")) {
            // A mouse, as the drag threshold of a touch would leave the bar short of its start.
            onNodeWithTag("ciacola-text-morph-phase-move-$part", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press()
                repeat(4) { moveBy(Offset(10f, 0f)) }
                repeat(4) { moveBy(Offset(-10f, 0f)) }
                release()
            }
            waitForIdle()
            assertFalse(f.store.hasOpenTransaction, "$part: no transaction stays open")
            assertEquals(f.initial, f.store.document, "$part: a drag that ends where it began changes nothing")
            assertEquals(emptyList(), f.store.undoHistoryLabels(), "$part: it adds no undo step")
        }
    }
}
