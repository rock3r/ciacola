package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.element.MagicMoveSectionTags
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Slide, Build Step and element commands run while a field still holds typed text: speaker notes wait for a
 * pause, and an inspector field waits for Enter or a lost focus. The text is saved first, to the slide
 * and step it was typed for, as its own undo step.
 */
@OptIn(ExperimentalTestApi::class)
class StudioCommandsSaveTypedTextTest {
    private val document = DeckDocument(
        format = 1,
        id = "commands-save-typed-text",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(notes = "First"), BeatSpec(notes = "Second"), BeatSpec(notes = "Third")),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello")),
                    ),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec())),
        ),
    )

    private fun workspace(document: DeckDocument = this.document): StudioWorkspaceController {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
    }

    private fun StudioWorkspaceController.notes(slide: String = "s1"): List<String?> =
        store.document.slides.first { it.id == slide }.beats.map { it.notes }

    private fun StudioWorkspaceController.x(slide: Int): Double? =
        store.document.slides[slide].nodes.first().frame?.x

    private fun StudioWorkspaceController.x(node: String): Double? =
        store.document.slides.first().nodes.firstOrNull { it.id == node }?.frame?.x

    /** Types [text] in the notes of [step] on `s1`; the pause that saves them has not passed. */
    private fun ComposeUiTest.typeNotes(ws: StudioWorkspaceController, step: Int, text: String, above: @Composable () -> Unit = {}) {
        ws.timelineController.updatePresentedLocation("s1", 0, step)
        ws.elementController.selectLocation("s1", step)
        val before = ws.notes()
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides ws.pendingTextEdits,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(480.dp, 1_600.dp)) {
                        above()
                        StudioSpeakerNotesPanel(ws.store, ws.elementController.activeSlideId, ws.elementController.activeBeat)
                    }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        mainClock.advanceTimeByFrame()
        field.performTextReplacement(text)
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(before, ws.notes(), "the typed notes still wait for the pause")
    }

    /** Runs [command], then lets the pause pass that would save the notes. */
    private fun <T> ComposeUiTest.runCommand(command: () -> T): T {
        val result = runOnUiThread(command)
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        return result
    }

    /** Shows the inspector of the title. */
    private fun ComposeUiTest.showInspector(ws: StudioWorkspaceController) {
        ws.timelineController.updatePresentedLocation("s1", 0, 0)
        ws.elementController.selectLocation("s1", 0)
        ws.elementController.selectNode("title")
        setContent {
            CompositionLocalProvider(LocalPendingTextEdits provides ws.pendingTextEdits) {
                StudioWorkspaceSyncEffects(ws, activeSlideId = "s1", activeBeatIndex = 0)
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(380.dp, 1_400.dp)) {
                        DocumentElementInspectorUi(controller = ws.elementController, onCopyText = { true })
                    }
                }
            }
        }
        waitForIdle()
    }

    /** Types [value] in the X field of the title; nothing has confirmed it. */
    private fun ComposeUiTest.typeX(ws: StudioWorkspaceController, value: String) {
        showInspector(ws)
        val before = ws.x("title")
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(value)
        waitForIdle()
        assertEquals(before, ws.x("title"), "the typed value is not confirmed yet")
    }

    @Test
    fun duplicateSlideCopiesTheNotesJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeNotes(ws, step = 0, "Typed")

        val copy = assertNotNull(runCommand { ws.duplicateSlide() })

        assertEquals("Typed", ws.notes(copy).first(), "the copy has the last words")
        assertEquals("Typed", ws.notes().first())
        assertEquals(listOf("Edit speaker notes", "Duplicate slide"), ws.store.undoHistoryLabels())
    }

    @Test
    fun undoOfDeleteSlideBringsBackTheNotesJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeNotes(ws, step = 0, "Typed")

        assertTrue(runCommand { ws.deleteSlide() })
        runCommand { ws.undo() }

        assertEquals("Typed", ws.notes().first())
    }

    @Test
    fun undoOfInsertSlideKeepsTheNotesJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeNotes(ws, step = 0, "Typed")

        assertNotNull(runCommand { ws.insertSlideAfter() })
        assertEquals(listOf("Edit speaker notes", "Insert slide"), ws.store.undoHistoryLabels())
        runCommand { ws.undo() }

        assertEquals(listOf("s1", "s2"), ws.store.document.slides.map { it.id }, "the first undo removes the new slide")
        assertEquals("Typed", ws.notes().first())
    }

    @Test
    fun aRefusedDeleteSlideDoesNotSaveTheTypedNotes() = runComposeUiTest {
        val ws = workspace(document.copy(slides = document.slides.take(1)))
        typeNotes(ws, step = 0, "Typed")

        assertFalse(runOnUiThread { ws.deleteSlide() })

        assertEquals("First", ws.notes().first())
        assertEquals(emptyList(), ws.store.undoHistoryLabels())
    }

    @Test
    fun duplicateSlideCopiesTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertNotNull(runCommand { ws.duplicateSlide() })

        assertEquals(321.0, ws.x(1), "the copy has the typed value")
        assertEquals(321.0, ws.x(0))
    }

    @Test
    fun deletingTheStepWhoseNotesAreTypedLeavesTheNextStepAlone() = runComposeUiTest {
        val ws = workspace()
        typeNotes(ws, step = 1, "Typed")

        assertTrue(runCommand { ws.timelineController.deleteBeat("s1", 1) })

        assertEquals(listOf<String?>("First\nTyped", "Third"), ws.notes())
        assertEquals(listOf("Edit speaker notes", "Delete build step"), ws.store.undoHistoryLabels())
    }

    @Test
    fun aStepInsertedBeforeTheTypedNotesStaysEmpty() = runComposeUiTest {
        val ws = workspace()
        typeNotes(ws, step = 1, "Typed")

        assertTrue(runCommand { ws.timelineController.insertBeat("s1", 1) })

        assertEquals(listOf("First", null, "Typed", "Third"), ws.notes())
    }

    /** Types notes on step 1, then clicks [start] in the Start row of `subtitle`'s animation, on [subtitleStep]. */
    private fun ComposeUiTest.typeNotesThenSetStart(subtitleStep: Int, start: String): StudioWorkspaceController {
        val slide = document.slides.first()
        val title = slide.nodes.single()
        val animated = slide.copy(
            nodes = listOf(
                title.copy(builds = listOf(Build.Emphasis(beat = 0, effect = "pulse"))),
                title.copy(id = "subtitle", builds = listOf(Build.Emphasis(beat = subtitleStep, effect = "pulse"))),
            ),
        )
        val ws = workspace(document.copy(slides = listOf(animated) + document.slides.drop(1)))
        val timeline = ws.timelineController
        timeline.refreshSnapshot()
        val track = timeline.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "subtitle" }
        timeline.selectTrack(track.trackId)
        typeNotes(ws, step = 1, "Typed") {
            Column(Modifier.size(480.dp, 1_200.dp)) { DocumentTimelineMotionInspector(controller = timeline) }
        }
        onNodeWithTag("ciacola-track-start-$start", useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        return ws
    }

    @Test
    fun anAnimationThatJoinsTheStepBeforeTakesTheTypedNotesAlong() = runComposeUiTest {
        val ws = typeNotesThenSetStart(subtitleStep = 1, start = "withprevious")

        assertEquals(listOf<String?>("First\nTyped", "Third"), ws.notes())
    }

    @Test
    fun anAnimationThatOpensAStepBeforeTheTypedNotesLeavesItEmpty() = runComposeUiTest {
        val ws = typeNotesThenSetStart(subtitleStep = 0, start = "onclick")

        assertEquals(listOf("First", null, "Typed", "Third"), ws.notes())
    }

    @Test
    fun duplicateElementCopiesTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertTrue(runCommand { DocumentElementArrangeOps.duplicateSelectedNodes(ws.elementController) })

        val copy = assertNotNull(ws.elementController.selectedNodeId)
        assertEquals(321.0 + 24.0, ws.x(copy), "the copy is offset from the typed value")
        assertEquals(321.0, ws.x("title"))
        assertEquals(listOf("Edit X", "Duplicate Hello"), ws.store.undoHistoryLabels())
    }

    @Test
    fun undoOfDeleteElementBringsBackTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertTrue(runCommand { DocumentElementArrangeOps.deleteSelectedNodes(ws.elementController) })
        runCommand { ws.undo() }

        assertEquals(321.0, ws.x("title"))
    }

    @Test
    fun undoOfCutElementBringsBackTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertTrue(runCommand { DocumentElementArrangeOps.cutSelectedNodes(ws.elementController) })
        runCommand { ws.undo() }

        assertEquals(321.0, ws.x("title"))
    }

    @Test
    fun copyElementTakesTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertTrue(runCommand { DocumentElementArrangeOps.copySelectedNodes(ws.elementController) })
        assertTrue(runCommand { DocumentElementArrangeOps.pasteNodes(ws.elementController) })

        val pasted = assertNotNull(ws.elementController.selectedNodeId)
        assertEquals(321.0 + 24.0, ws.x(pasted), "the pasted element is offset from the typed value")
    }

    @Test
    fun undoOfBringForwardKeepsTheNumberJustTyped() = undoOfALayerMoveKeepsTheTypedNumber(titleInFront = false) {
        DocumentElementArrangeOps.bringSelectedNodesForward(it)
    }

    @Test
    fun undoOfBringToFrontKeepsTheNumberJustTyped() = undoOfALayerMoveKeepsTheTypedNumber(titleInFront = false) {
        DocumentElementArrangeOps.bringSelectedNodesToFront(it)
    }

    @Test
    fun undoOfSendBackwardKeepsTheNumberJustTyped() = undoOfALayerMoveKeepsTheTypedNumber(titleInFront = true) {
        DocumentElementArrangeOps.sendSelectedNodesBackward(it)
    }

    @Test
    fun undoOfSendToBackKeepsTheNumberJustTyped() = undoOfALayerMoveKeepsTheTypedNumber(titleInFront = true) {
        DocumentElementArrangeOps.sendSelectedNodesToBack(it)
    }

    /** The first undo takes back the layer move, not the number typed before it. */
    private fun undoOfALayerMoveKeepsTheTypedNumber(
        titleInFront: Boolean,
        move: (DocumentElementInspectorController) -> Boolean,
    ) = runComposeUiTest {
        val slide = document.slides.first()
        val title = slide.nodes.single()
        val order = listOf(title, title.copy(id = "subtitle")).let { if (titleInFront) it.reversed() else it }
        val ws = workspace(document.copy(slides = listOf(slide.copy(nodes = order))))
        typeX(ws, "321")

        assertTrue(runCommand { move(ws.elementController) })
        assertEquals(order.reversed().map { it.id }, ws.store.document.slides.single().nodes.map { it.id })
        runCommand { ws.undo() }

        assertEquals(order.map { it.id }, ws.store.document.slides.single().nodes.map { it.id })
        assertEquals(321.0, ws.x("title"))
    }

    @Test
    fun aRefusedElementCommandDoesNotSaveTheTypedNumber() = runComposeUiTest {
        val ws = workspace()
        ws.imageAssetPicker = { null }
        typeX(ws, "321")
        val el = ws.elementController
        val missing = setOf("gone")

        // The only element has nothing to pass, four commands name an element that is not there, nothing
        // was copied, and no image is picked.
        val ran = runOnUiThread {
            listOf(
                DocumentElementArrangeOps.bringSelectedNodesForward(el),
                DocumentElementArrangeOps.bringSelectedNodesToFront(el),
                DocumentElementArrangeOps.sendSelectedNodesBackward(el),
                DocumentElementArrangeOps.sendSelectedNodesToBack(el),
                DocumentElementArrangeOps.copySelectedNodes(el, missing),
                DocumentElementArrangeOps.cutSelectedNodes(el, missing),
                DocumentElementArrangeOps.deleteSelectedNodes(el, missing),
                DocumentElementArrangeOps.duplicateSelectedNodes(el, missing),
                DocumentElementArrangeOps.pasteNodes(el),
                DocumentElementArrangeOps.insertNode(el, InsertElementKind.Image) != null,
            )
        }

        assertFalse(ran.any { it }, "every command is refused: $ran")
        assertEquals(100.0, ws.x("title"))
        assertEquals(emptyList(), ws.store.undoHistoryLabels())
    }

    @Test
    fun undoOfPasteKeepsTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        ws.elementController.selectLocation("s1", 0)
        ws.elementController.selectNode("title")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(ws.elementController))
        typeX(ws, "321")

        assertTrue(runCommand { DocumentElementArrangeOps.pasteNodes(ws.elementController) })
        runCommand { ws.undo() }

        assertEquals(listOf("title"), ws.nodeIds(), "the first undo removes the pasted element")
        assertEquals(321.0, ws.x("title"))
    }

    @Test
    fun undoOfInsertElementKeepsTheNumberJustTyped() = runComposeUiTest {
        val ws = workspace()
        typeX(ws, "321")

        assertNotNull(runCommand { DocumentElementArrangeOps.insertNode(ws.elementController, InsertElementKind.Shape) })
        runCommand { ws.undo() }

        assertEquals(listOf("title"), ws.nodeIds(), "the first undo removes the new element")
        assertEquals(321.0, ws.x("title"))
    }

    @Test
    fun deleteFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        command = DocumentElementArrangeOps::deleteSelectedNodes,
    ) { ws -> assertEquals(listOf("subtitle"), ws.nodeIds()) }

    @Test
    fun cutFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        command = DocumentElementArrangeOps::cutSelectedNodes,
    ) { ws -> assertEquals(listOf("subtitle"), ws.nodeIds()) }

    @Test
    fun duplicateFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        command = DocumentElementArrangeOps::duplicateSelectedNodes,
    ) { ws ->
        assertEquals(3, ws.nodeIds().size)
        assertTrue("hero" in ws.nodeIds())
    }

    @Test
    fun copyFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        command = DocumentElementArrangeOps::copySelectedNodes,
    ) { ws ->
        assertTrue(DocumentElementArrangeOps.pasteNodes(ws.elementController))
        assertEquals(3, ws.nodeIds().size)
    }

    @Test
    fun bringForwardFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        command = DocumentElementArrangeOps::bringSelectedNodesForward,
    ) { ws -> assertEquals(listOf("subtitle", "hero"), ws.nodeIds()) }

    @Test
    fun sendBackwardFindsTheElementUnderTheIdJustTyped() = onTheElementWhoseIdIsTyped(
        titleInFront = true,
        command = DocumentElementArrangeOps::sendSelectedNodesBackward,
    ) { ws -> assertEquals(listOf("hero", "subtitle"), ws.nodeIds()) }

    private fun StudioWorkspaceController.nodeIds(): List<String> = store.document.slides.first().nodes.map { it.id }

    /**
     * Types the id `hero` for the title without confirming it, then runs [command] on the title: on the
     * selection, as the keys do, and on the ids that a right-click menu took when it opened.
     */
    private fun onTheElementWhoseIdIsTyped(
        titleInFront: Boolean = false,
        command: (DocumentElementInspectorController, Set<String>?) -> Boolean,
        check: (StudioWorkspaceController) -> Unit,
    ) {
        val slide = document.slides.first()
        val title = slide.nodes.single()
        val order = listOf(title, title.copy(id = "subtitle")).let { if (titleInFront) it.reversed() else it }
        for (menuTargets in listOf(null, setOf("title"))) runComposeUiTest {
            val ws = workspace(document.copy(slides = listOf(slide.copy(nodes = order))))
            showInspector(ws)
            onNodeWithTag("${MagicMoveSectionTags.SECTION}-header").performScrollTo().performClick()
            waitForIdle()
            val field = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
            field.performScrollTo().performClick()
            field.performTextReplacement("hero")
            waitForIdle()
            assertEquals(order.map { it.id }, ws.nodeIds(), "the typed id is not confirmed yet")

            assertTrue(runCommand { command(ws.elementController, menuTargets) }, "the command runs on $menuTargets")

            check(ws)
        }
    }
}
