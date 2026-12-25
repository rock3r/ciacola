package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two kinds of unmatched Magic Move objects start at a time they do not choose: one nested in an
 * unmatched container, which carries it, and any object on a transition that cuts unmatched objects.
 * No control offers a start for them, because playback would ignore it.
 */
@OptIn(ExperimentalTestApi::class)
class UnmatchedStartIgnoredTest {

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** `shared` moves for 600 ms, `old` leaves, `hook` and `column` arrive. `column` starts at 200 ms and holds `child`. */
    private fun deck(fade: Boolean = true, manual: Map<String, Int> = emptyMap()) = DeckDocument(
        id = "mm-ignored-start",
        title = "Magic Move",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "a",
                transition = TransitionSpec(
                    type = TransitionType.MagicMove,
                    durationMs = 600,
                    curve = Curve.Linear,
                    fadeUnmatched = fade,
                    stagger = if (manual.isEmpty()) null else Stagger(manual = manual),
                ),
                nodes = listOf(box("shared", 0.0, 100.0), box("old", 0.0, 300.0)),
            ),
            SlideSpec(
                id = "b",
                nodes = listOf(
                    box("shared", 400.0, 100.0),
                    box("hook", 400.0, 300.0),
                    NodeSpec(
                        id = "column",
                        frame = FrameSpec(800.0, 300.0, 200.0, 200.0),
                        magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 200)),
                        stack = ContainerPayload(children = listOf(box("child", 0.0, 0.0))),
                    ),
                ),
            ),
        ),
    )

    private fun controller(doc: DeckDocument): DocumentTimelineController {
        val controller = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 0)
        return controller
    }

    /** The deck with [change] made to its column, and a second step on that slide. */
    private fun DeckDocument.withColumn(change: (NodeSpec) -> NodeSpec) = copy(
        slides = listOf(
            slides[0],
            slides[1].copy(beats = List(2) { BeatSpec() }, nodes = slides[1].nodes.map { if (it.id == "column") change(it) else it }),
        ),
    )

    private fun DocumentTimelineController.bars(id: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .filter { it.fromSlideId == "a" && it.nodeId == id }

    private fun DocumentTimelineController.bar(id: String) = bars(id).single()

    private val DocumentTimelineController.transitionLength get() = snapshot.transitionPlans.getValue("a" to "b").segmentMs

    /** When the element starts in the transition, as playback has it. */
    private fun DocumentTimelineController.playedStart(id: String) = bar(id).trackPlan.startMs

    private val DocumentTimelineController.manual get() = store.document.slides[0].transition?.stagger?.manual.orEmpty()

    private fun ComposeUiTest.showPanel(c: DocumentTimelineController) = show(1_280, 680) { DocumentTimelineStudioPanel(controller = c) }

    private fun ComposeUiTest.showTable(c: DocumentTimelineController) =
        show(360, 700) {
            Box(Modifier.verticalScroll(rememberScrollState())) {
                DocumentMotionStaggerInspector(controller = c, selection = DocumentTimelineSelection.TransitionHeader("a", "b"))
            }
        }

    /** Clicks the Auto or Manual choice of the row of [id], which must be in view: a click outside the window does nothing. */
    private fun ComposeUiTest.choose(id: String, choice: String) {
        tag("ciacola-stagger-delay-mode-$id-$choice").performScrollTo().assertIsDisplayed().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.showInspector(c: DocumentTimelineController) = show(360, 1_400) { DocumentTimelineMotionInspector(controller = c) }

    private fun ComposeUiTest.show(width: Int, height: Int, content: @Composable () -> Unit) {
        setKeymapContent { CiacolaJewelTheme(isDark = true) { Box(Modifier.size(width.dp, height.dp)) { content() } } }
        waitForIdle()
    }

    private fun ComposeUiTest.tag(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)

    private fun ComposeUiTest.shown(field: String) =
        tag("ciacola-scrub-input-$field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.dragBar(c: DocumentTimelineController, id: String) {
        tag("ciacola-doc-track-bar-${c.bar(id).trackId}").performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(20f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
    }

    @Test
    fun `an edit of the start of a nested object writes nothing`() {
        val c = controller(deck())
        val before = c.store.document
        assertEquals(200, c.playedStart("child"), "it starts with its container")

        assertFalse(c.dragTrackBarStart(c.bar("child"), 700, useActiveGesture = false))
        assertEquals(before, c.store.document)
    }

    @Test
    fun `an edit of the length of a nested object leaves every other object as it was`() {
        val c = controller(deck())
        val before = c.store.document

        assertFalse(c.resizeTrackBarDuration(c.bar("child"), 1_400, useActiveGesture = false))
        assertEquals(before, c.store.document)
        assertEquals(listOf(600, 600), listOf("hook", "column").map { c.bar(it).trackPlan.durationMs })
    }

    @Test
    fun `an edit of the start of a cut object writes nothing`() {
        val c = controller(deck(fade = false))
        val before = c.store.document
        for (id in listOf("old", "hook", "child")) {
            assertFalse(c.dragTrackBarStart(c.bar(id), c.playedStart(id) + 350, useActiveGesture = false), id)
            assertEquals(before, c.store.document, id)
        }
    }

    @Test
    fun `a gesture on a start that playback ignores leaves no undo step`() {
        val c = controller(deck())
        assertTrue(c.beginGesture("Move start"))
        c.dragTrackBarStart(c.bar("child"), 500, useActiveGesture = true)
        c.dragTrackBarStart(c.bar("child"), 700, useActiveGesture = true)
        c.commitActiveGesture()
        assertFalse(c.store.canUndo)
        assertFalse(c.store.hasOpenTransaction)
    }

    @Test
    fun `dragging the bar of a nested object changes nothing and selects it`() = runComposeUiTest {
        val c = controller(deck())
        val before = c.store.document
        showPanel(c)

        dragBar(c, "child")
        assertEquals(before, c.store.document)
        assertFalse(c.store.canUndo)
        assertFalse(c.hasActiveGesture)
        assertEquals(c.bar("child").trackId, (c.selection as? DocumentTimelineSelection.Track)?.trackId)
    }

    @Test
    fun `the bar of a nested object has no handle and its container's bar has one`() = runComposeUiTest {
        val c = controller(deck())
        showPanel(c)
        tag("ciacola-doc-track-resize-${c.bar("column").trackId}").assertExists()
        tag("ciacola-doc-track-bar-${c.bar("child").trackId}").assertExists()
        tag("ciacola-doc-track-resize-${c.bar("child").trackId}").assertDoesNotExist()
    }

    /** Guard: passes without the fix too. */
    @Test
    fun `dragging the container's bar still moves it with the object in it`() = runComposeUiTest {
        val c = controller(deck())
        showPanel(c)
        dragBar(c, "column")
        assertEquals(setOf("column"), c.manual.keys)
        assertTrue(c.playedStart("column") > 200, "it starts later: ${c.playedStart("column")} ms")
        assertEquals(c.playedStart("column"), c.playedStart("child"))
    }

    /** Guard: passes without the fix too. */
    @Test
    fun `a click still selects the bar of a nested object`() = runComposeUiTest {
        val c = controller(deck())
        showPanel(c)
        tag("ciacola-doc-track-bar-${c.bar("child").trackId}").performClick()
        waitForIdle()
        assertEquals(c.bar("child").trackId, (c.selection as? DocumentTimelineSelection.Track)?.trackId)
    }

    @Test
    fun `the Elements table shows the real start of a nested object and does not change it`() = runComposeUiTest {
        val c = controller(deck(manual = mapOf("child" to 640)))
        showTable(c)
        assertRowIsFixed(c, "child")

        // The container has a start of its own.
        tag("ciacola-scrub-input-node-column").assertIsEnabled()
        choose("column", "manual")
        assertEquals(setOf("child", "column"), c.manual.keys)
    }

    @Test
    fun `the Elements table shows the real start of cut objects and does not change it`() = runComposeUiTest {
        val c = controller(deck(fade = false, manual = mapOf("old" to 150, "hook" to 170)))
        showTable(c)
        assertRowIsFixed(c, "old")
        assertRowIsFixed(c, "hook")
        // The matched element still moves on its own time.
        tag("ciacola-scrub-input-node-shared").assertIsEnabled()
    }

    private fun ComposeUiTest.assertRowIsFixed(c: DocumentTimelineController, id: String) {
        val before = c.store.document
        assertEquals(c.playedStart(id).toString(), shown("node-$id"), "$id shows when it starts")
        tag("ciacola-scrub-input-node-$id").assertIsNotEnabled()
        for (choice in listOf("auto", "manual")) {
            choose(id, choice)
            assertEquals(before, c.store.document, "$id: $choice does nothing")
        }
    }

    @Test
    fun `the Animate pane of a nested object offers no start and no length`() = runComposeUiTest {
        val c = controller(deck())
        c.selectTrack(c.bar("child").trackId)
        showInspector(c)
        tag("ciacola-scrub-input-track-start").assertIsNotEnabled()
        tag("ciacola-scrub-input-track-duration").assertIsNotEnabled()
    }

    /** The column enters on a click, so the transition does not draw it. The planner still gives its child a bar. */
    @Test
    fun `an object in a container that is not there yet takes no start`() {
        val c = controller(deck().withColumn { it.copy(magicMove = null, builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300))) })
        val before = c.store.document
        assertTrue(c.bars("column").isEmpty(), "the transition does not play the column")
        val length = c.transitionLength

        assertFalse(c.dragTrackBarStart(c.bar("child"), 700, useActiveGesture = false))
        assertEquals(before, c.store.document)
        assertEquals(length, c.transitionLength, "nothing that is not drawn makes the transition longer")
    }

    /**
     * Guard: passes without the fix too. A container on both slides travels, and it fades a child that
     * only one slide has. So the child has no bar to drag and no row to type in.
     */
    @Test
    fun `an object that arrives in a travelling container has no bar and no row`() = runComposeUiTest {
        val c = controller(
            deck().withColumn { it.copy(magicMove = null) }.let { d ->
                val leaving = d.slides[1].nodes.single { it.id == "column" }.copy(frame = FrameSpec(0.0, 400.0, 200.0, 200.0), stack = ContainerPayload(children = listOf(box("other", 0.0, 0.0))))
                d.copy(slides = listOf(d.slides[0].copy(nodes = d.slides[0].nodes + leaving), d.slides[1]))
            },
        )
        assertEquals(TrackKind.TransitionMove, c.bar("column").trackPlan.kind)
        assertTrue(c.bars("child").isEmpty() && c.bars("other").isEmpty())

        showTable(c)
        tag("ciacola-stagger-node-row-column").assertExists()
        tag("ciacola-stagger-node-row-child").assertDoesNotExist()
        tag("ciacola-stagger-node-row-other").assertDoesNotExist()
    }

    /** Guard: passes without the fix too. */
    @Test
    fun `an old start of a nested object can still be removed`() = runComposeUiTest {
        val c = controller(deck(manual = mapOf("child" to 640)))
        c.selectTrack(c.bar("child").trackId)
        showInspector(c)
        tag("ciacola-track-manual-reset").performScrollTo().performClick()
        waitForIdle()
        assertNull(c.manual["child"])
    }

    /** Guard: passes without the fix too. */
    @Test
    fun `a cut object keeps its Duration field and an old start can still be removed`() = runComposeUiTest {
        val c = controller(deck(fade = false, manual = mapOf("hook" to 170)))
        c.selectTrack(c.bar("hook").trackId)
        showInspector(c)
        tag("ciacola-mm-unmatched-stagger-modified-dot").performScrollTo().performClick()
        waitForIdle()
        assertNull(c.manual["hook"])

        val field = tag("ciacola-scrub-input-mm-unmatched-duration")
        field.performScrollTo().performClick()
        waitForIdle()
        field.performTextReplacement("900")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(900, c.store.document.slides[1].nodes.single { it.id == "hook" }.magicMove?.enter?.durationMs)
    }
}
