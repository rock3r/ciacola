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
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineStudioPanel
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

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

    /** Shows the inspector and the timeline at [step], and types 321 in the X field without confirming it. */
    private fun ComposeUiTest.typeX(ws: StudioWorkspaceController, step: Int, onlyThisStep: Boolean = false) {
        ws.timelineController.updatePresentedLocation("s1", 0, step)
        ws.elementController.selectLocation("s1", step)
        ws.elementController.selectNode("title")
        setContent {
            CompositionLocalProvider(LocalPendingTextEdits provides ws.pendingTextEdits) {
                StudioWorkspaceSyncEffects(ws, activeSlideId = "s1", activeBeatIndex = step)
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(1_000.dp, 1_000.dp)) {
                        Box(Modifier.size(380.dp, 400.dp)) {
                            DocumentElementInspectorUi(controller = ws.elementController, onCopyText = { true })
                        }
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
        if (onlyThisStep) runOnUiThread { ws.elementController.editAllBuilds = false }
        val before = ws.title
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("321")
        waitForIdle()
        assertEquals(before, ws.title, "the typed value is not confirmed yet")
    }

    private fun ComposeUiTest.drag(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(center)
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
            typeX(ws, step = 0)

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
        typeX(ws, step = 1, onlyThisStep = true)

        drag("ciacola-doc-track-resize-doc:s1:b2:title:1")

        assertEquals(listOf("Change" to 1, "Change" to 2, "Emphasis" to 2), ws.title.builds.map { it::class.simpleName to it.beat })
        assertEquals(listOf<Build>(move, pulse), ws.title.builds.drop(1), "neither animation of step 2 changes")
        assertEquals(1, ws.store.undoHistoryLabels().size, "only the typed value is a step: ${ws.store.undoHistoryLabels()}")
    }
}
