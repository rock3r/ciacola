package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineStudioPanel
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.selectAllTracks
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A drag in the timeline while an inspector field holds typed text. With the timeline in its own
 * window the press takes no focus from the field, so the drag saves the text, as its own undo step.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineDragSavesTypedTextTest {
    private val morph = Build.Change(
        beat = 1,
        set = buildJsonObject { putJsonObject("text") { put("value", "Hello again") } },
        durationMs = 500,
        morph = TextMorphSpec(by = MorphBy.Word),
    )

    private fun workspace(vararg builds: Build): StudioWorkspaceController {
        val document = DeckDocument(
            format = 1,
            id = "timeline-drag-saves-typed-text",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Hello")),
                            builds = builds.toList(),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
    }

    private val StudioWorkspaceController.title: NodeSpec get() = store.document.slides.single().nodes.single()

    private fun StudioWorkspaceController.onlyTrackId(): String =
        timelineController.snapshot.trackRefsByTrackId.entries.single { it.value is DocumentTimelineTrackRef.SlideBuildTrack }.key

    /** Shows the inspectors and the timeline at [step]. */
    private fun ComposeUiTest.show(ws: StudioWorkspaceController, step: Int) {
        ws.timelineController.updatePresentedLocation("s1", 0, step)
        ws.elementController.selectLocation("s1", step)
        ws.elementController.selectNode("title")
        setContent {
            CompositionLocalProvider(LocalPendingTextEdits provides ws.pendingTextEdits) {
                StudioWorkspaceSyncEffects(ws, activeSlideId = "s1", activeBeatIndex = step)
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(1_000.dp, 1_500.dp)) {
                        Box(Modifier.size(380.dp, 400.dp)) {
                            DocumentElementInspectorUi(controller = ws.elementController, onCopyText = { true })
                        }
                        Box(Modifier.size(380.dp, 600.dp)) { DocumentTimelineMotionInspector(controller = ws.timelineController) }
                        // A layer of its own keeps its own focus, as the timeline's own window does.
                        Popup(alignment = Alignment.BottomStart) {
                            Box(Modifier.size(1_000.dp, 500.dp)) {
                                DocumentTimelineStudioPanel(ws.timelineController, showInlineInspector = false)
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    /** Types [text] in the field [tag] without confirming it. */
    private fun ComposeUiTest.type(ws: StudioWorkspaceController, tag: String, text: String) {
        val before = ws.title
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
        assertEquals(before, ws.title, "the typed value is not confirmed yet")
    }

    /** Drags the middle of [tag], or its right edge with [fromEnd]. */
    private fun ComposeUiTest.drag(tag: String, fromEnd: Boolean = false) {
        onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(if (fromEnd) centerRight - Offset(2f, 0f) else center)
            repeat(4) { moveBy(Offset(20f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
    }

    @Test
    fun undoOfATimelineDragKeepsTheNumberJustTyped() {
        val handles = listOf<(String) -> String>(
            { "ciacola-doc-track-bar-$it" },
            { "ciacola-timeline-phase-bar-$it-enter" },
            { "ciacola-timeline-fragment-tick-again#0" },
        )
        for (handle in handles) runComposeUiTest {
            val ws = workspace(morph)
            val track = ws.onlyTrackId()
            ws.timelineController.toggleExpandTextTrack(track)
            show(ws, step = 0)
            type(ws, X_FIELD, "321")

            drag(handle(track))

            val dragged = handle(track)
            assertEquals(321.0, ws.title.frame?.x, "$dragged: the typed value is saved")
            assertEquals(2, ws.store.undoHistoryLabels().size, "$dragged: the value and the drag are two steps: ${ws.store.undoHistoryLabels()}")
            runOnUiThread { ws.undo() }
            assertEquals(321.0, ws.title.frame?.x, "$dragged: the first undo keeps the typed value")
            assertEquals(listOf<Build>(morph), ws.title.builds, "$dragged: the first undo takes back the drag")
        }
    }

    /** The typed value adds a Change at step 1, so the dragged animation is not the second one any more. */
    @Test
    fun aDragLeavesTheOtherAnimationsAloneWhenTheNumberJustTypedAddsOne() = runComposeUiTest {
        val move = Build.Change(beat = 2, set = buildJsonObject { putJsonObject("frame") { put("x", 300) } }, durationMs = 400)
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 300)
        val ws = workspace(move, pulse)
        show(ws, step = 1)
        runOnUiThread { ws.elementController.editAllBuilds = false }
        type(ws, X_FIELD, "321")

        drag("ciacola-doc-track-resize-doc:s1:b2:title:1")

        assertEquals(listOf("Change" to 1, "Change" to 2, "Emphasis" to 2), ws.title.builds.map { it::class.simpleName to it.beat })
        assertEquals(listOf<Build>(move, pulse), ws.title.builds.drop(1), "neither animation of step 2 changes")
        assertEquals(1, ws.store.undoHistoryLabels().size, "only the typed value is a step: ${ws.store.undoHistoryLabels()}")
    }

    /** A drag of [handle] after [typed] ms is typed in [field]. The typing alone adds [adds] ms to each time that [read] reads. */
    private class TimingDrag(
        val name: String,
        val builds: List<Build>,
        val field: String,
        val adds: List<Int>,
        val typed: Int,
        val handle: String,
        val fromEnd: Boolean = false,
        val select: DocumentTimelineController.() -> Unit = { selectTrack("$TRACK:0") },
        val read: (SlideSpec) -> List<Int?>,
    )

    private fun timingsAfter(case: TimingDrag, type: Boolean): List<Int> {
        var timings = emptyList<Int?>()
        runComposeUiTest {
            val ws = workspace(*case.builds.toTypedArray())
            show(ws, step = 1)
            runOnUiThread { ws.timelineController.apply(case.select) }
            waitForIdle()
            if (type) type(ws, case.field, case.typed.toString())
            drag(case.handle, case.fromEnd)
            timings = case.read(ws.store.document.slides.single())
        }
        return timings.map { assertNotNull(it, "${case.name}: the drag sets a time") }
    }

    /** The drag adds the pointer's travel to the time just typed, as much as it adds to the old time when nothing is typed. */
    @Test
    fun aDragStartsFromTheTimeJustTyped() {
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 500)
        val move = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { put("x", 300) } }, durationMs = 400)
        val phased = morph.copy(morph = TextMorphSpec(by = MorphBy.Word, phases = Phases(enter = Timing(delayMs = 200, durationMs = 300))))
        val expandWords: DocumentTimelineController.() -> Unit = {
            selectTrack("$TRACK:0")
            toggleExpandTextTrack("$TRACK:0")
        }
        val enterDelay = "text-morph-phase-enter-delay"
        val cases = listOf(
            TimingDrag("length of one bar", listOf(pulse), "track-duration", listOf(500), 1_000, "ciacola-doc-track-resize-$TRACK:0") { s ->
                s.builds.map { it.durationMs }
            },
            TimingDrag("start of one bar", listOf(move), "track-delay", listOf(400), 400, "ciacola-doc-track-bar-$TRACK:0") { s ->
                // The drag keeps the bar's own delay and puts the rest on the build step.
                s.builds.map { (it.delayMs ?: 0) + (s.beats[1].stagger?.manual?.get("title") ?: 0) }
            },
            TimingDrag(
                "length of two bars", listOf(pulse, pulse.copy(durationMs = 300)), "multi-duration", listOf(500, 700), 1_000,
                "ciacola-doc-track-resize-$TRACK:0", select = { selectAllTracks(listOf("$TRACK:0", "$TRACK:1")) },
            ) { s -> s.builds.map { it.durationMs } },
            TimingDrag("start of a phase", listOf(phased), enterDelay, listOf(500), 700, "ciacola-timeline-phase-bar-$TRACK:0-enter") { s ->
                listOf((s.builds.single() as Build.Change).morph?.phases?.enter?.delayMs)
            },
            TimingDrag("start of a word", listOf(phased), enterDelay, listOf(500), 700, "ciacola-timeline-fragment-tick-again#0", select = expandWords) { s ->
                listOf((s.builds.single() as Build.Change).morph?.stagger?.manual?.values?.single())
            },
            // The delay of the animation moves its bar, and the phases under it, away from the pointer.
            TimingDrag("start of a phase under a bar that moves", listOf(phased), "track-delay", listOf(0), 400, "ciacola-timeline-phase-bar-$TRACK:0-enter") { s ->
                listOf((s.builds.single() as Build.Change).morph?.phases?.enter?.delayMs)
            },
            TimingDrag("length of a phase under a bar that moves", listOf(phased), "track-delay", listOf(0), 400, "ciacola-timeline-phase-bar-$TRACK:0-enter", fromEnd = true) { s ->
                listOf((s.builds.single() as Build.Change).morph?.phases?.enter?.durationMs)
            },
        )
        for (case in cases) {
            val untyped = timingsAfter(case, type = false)
            val typed = timingsAfter(case, type = true)
            untyped.zip(case.adds).forEachIndexed { i, (dragged, added) ->
                assertEquals((dragged + added).toDouble(), typed[i].toDouble(), 1.0, "${case.name} ($i): $dragged when nothing is typed, and the typing adds $added")
            }
        }
    }

    private val SlideSpec.builds: List<Build> get() = nodes.single().builds

    private companion object {
        const val X_FIELD = "ciacola-doc-frame-x"
        const val TRACK = "doc:s1:b1:title"
    }
}
