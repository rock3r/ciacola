@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** The slide commands with several slides selected in the Overview. */
class StudioSeveralSlidesTest {
    private val document = DeckDocument(
        id = "d",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(id = "a", title = "First"),
            SlideSpec(id = "b"),
            SlideSpec(id = "off", skipped = true),
            SlideSpec(id = "c"),
            SlideSpec(id = "e"),
        ),
    )

    @BeforeTest
    @AfterTest
    fun emptyClipboard() {
        StudioSlideClipboard.content = null
    }

    private fun open(document: DeckDocument = this.document): StudioWorkspaceController {
        val store = createLoadedTestDeckStore(document)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store).also { it.selectLocation("a", 0) },
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    /** Opens the Overview with [slideIds] selected. */
    private fun StudioWorkspaceController.select(vararg slideIds: String) {
        overview.isVisible = true
        overview.selection.select(slideIds.toList())
    }

    private fun StudioWorkspaceController.ids() = store.document.slides.map { it.id }

    /** The menu of the card at [sceneIndex], by label. */
    private fun StudioWorkspaceController.cardMenu(sceneIndex: Int) =
        slideMenuEntriesForScene(sceneIndex).filterIsInstance<CiacolaContextMenuEntry.Action>().associateBy { it.label }

    /** Runs [action] on `a` and `c`, and checks that one Undo takes all of it back. */
    private fun runOnTwo(action: JewelAction, label: String): StudioWorkspaceController {
        val workspace = open()
        workspace.select("c", "a")
        workspace.runSlideOperation(action)
        val after = workspace.store.document
        assertEquals(label, workspace.store.undoLabel)

        workspace.store.undo()
        assertEquals(document, workspace.store.document)
        assertFalse(workspace.store.canUndo, "one undo step")
        workspace.store.redo()
        assertEquals(after, workspace.store.document)
        return workspace
    }

    @Test
    fun duplicatePutsTheCopiesAfterTheLastSelectedSlide() {
        val workspace = runOnTwo(StudioActions.DuplicateSlide, "Duplicate 2 slides")
        assertEquals(listOf("a", "b", "off", "c", "a-copy", "c-copy", "e"), workspace.ids())
        assertEquals(setOf<Any>("a-copy", "c-copy"), workspace.overview.selection.keys)
        assertEquals("a-copy", workspace.presentedSlideId)
    }

    @Test
    fun deleteRemovesThemAndShowsTheNextSlide() {
        val workspace = runOnTwo(StudioActions.DeleteSlide, "Delete 2 slides")
        assertEquals(listOf("b", "off", "e"), workspace.ids())
        assertEquals("e", workspace.presentedSlideId)
        assertEquals(emptySet(), workspace.overview.selection.keys)
        assertNull(workspace.notice, "nothing else changed")
    }

    @Test
    fun cutRemovesThemAndPasteBringsThemBackWithTheirIds() {
        val workspace = runOnTwo(StudioActions.CutSlide, "Cut 2 slides")
        assertEquals(listOf("b", "off", "e"), workspace.ids())
        assertEquals(listOf("a", "c"), StudioSlideClipboard.content?.copied?.map { it.slide.id })

        workspace.pasteSlide("b")
        assertEquals(listOf("b", "a", "c", "off", "e"), workspace.ids())
        assertEquals("Paste 2 slides", workspace.store.undoLabel)
    }

    @Test
    fun skipSkipsThem() {
        val workspace = runOnTwo(StudioActions.SkipSlide, "Skip 2 slides")
        assertEquals(listOf("a", "off", "c"), workspace.store.document.slides.filter { it.skipped }.map { it.id })
        assertEquals("e", workspace.presentedSlideId)
        assertEquals(emptySet(), workspace.overview.selection.keys)
    }

    @Test
    fun moveKeepsThemSelected() {
        val workspace = runOnTwo(StudioActions.MoveSlideDown, "Move 2 slides down")
        assertEquals(listOf("b", "a", "off", "e", "c"), workspace.ids())
        assertEquals(setOf<Any>("a", "c"), workspace.overview.selection.keys)
        assertEquals("a", workspace.presentedSlideId)
        assertFalse(workspace.canRunSlideOperation(StudioActions.MoveSlideDown), "c is the last slide")
        assertTrue(workspace.canRunSlideOperation(StudioActions.MoveSlideUp))
    }

    @Test
    fun copyAndPastePutAllOfThemAfterTheLastSelectedSlide() {
        val workspace = open()
        workspace.select("c", "a")
        workspace.runSlideOperation(StudioActions.CopySlide)
        assertFalse(workspace.store.canUndo, "a copy changes nothing")

        workspace.select("a", "b")
        workspace.runSlideOperation(StudioActions.PasteSlide)
        assertEquals(listOf("a", "b", "a-copy", "c-copy", "off", "c", "e"), workspace.ids())
        assertEquals(setOf<Any>("a-copy", "c-copy"), workspace.overview.selection.keys)
        assertEquals("a-copy", workspace.presentedSlideId)
        assertNull(workspace.notice)

        workspace.store.undo()
        assertEquals(document, workspace.store.document)
        assertFalse(workspace.store.canUndo, "one undo step")
    }

    @Test
    fun theMenuOfASelectedCardIsForAllOfThemAndTheOthersAreForOneSlide() {
        val workspace = open()
        workspace.select("a", "c")
        assertEquals(
            listOf(
                "Insert Slide", "Duplicate 2 Slides", "Rename Slide…", "Cut 2 Slides", "Copy 2 Slides", "Paste Slide",
                "Skip 2 Slides", "Move 2 Slides Up", "Move 2 Slides Down", "Delete 2 Slides",
            ),
            workspace.cardMenu(0).keys.toList(),
        )
        assertFalse(workspace.cardMenu(0).getValue("Move 2 Slides Up").enabled, "a is the first slide")
        assertTrue(workspace.cardMenu(0).getValue("Move 2 Slides Down").enabled)

        workspace.cardMenu(1).getValue("Delete Slide").onClick()
        assertEquals(listOf("a", "off", "c", "e"), workspace.ids())
        assertEquals("Delete slide", workspace.store.undoLabel)
        assertEquals(setOf<Any>("a", "c"), workspace.overview.selection.keys, "the selection stays")

        workspace.cardMenu(1).getValue("Copy 2 Slides").onClick()
        assertTrue("Paste 2 Slides" in workspace.cardMenu(2), "paste counts the copied slides")
        workspace.cardMenu(0).getValue("Delete 2 Slides").onClick()
        assertEquals(listOf("off", "e"), workspace.ids())
    }

    @Test
    fun withoutASelectionTheCommandsActOnOneSlide() {
        val workspace = open()
        workspace.overview.isVisible = true
        assertEquals(listOf("a"), workspace.slideCommandTargets())
        assertTrue("Copy Slide" in workspace.cardMenu(0))
        workspace.runSlideOperation(StudioActions.DeleteSlide)
        assertEquals(listOf("b", "off", "c", "e"), workspace.ids())
        assertEquals("Delete slide", workspace.store.undoLabel)
        assertEquals("b", workspace.presentedSlideId)
    }

    @Test
    fun onlySelectedSlidesThatStillPlayAreTargets() {
        val workspace = open()
        workspace.select("a", "c", "off", "gone")
        assertEquals(listOf("a", "c"), workspace.slideCommandTargets())
        workspace.selectAllSlides()
        assertEquals(listOf("a", "b", "c", "e"), workspace.slideCommandTargets(), "the Overview shows no skipped slide")
        workspace.overview.close()
        assertEquals(listOf("a"), workspace.slideCommandTargets())
    }

    @Test
    fun undoTakesTheCopiesOutAtOnceAndRedoBringsThemBack() {
        val workspace = open()
        workspace.select("a", "c")
        workspace.runSlideOperation(StudioActions.DuplicateSlide)
        assertEquals(listOf("a-copy", "c-copy"), workspace.slideCommandTargets())
        workspace.store.undo()
        workspace.showSlide("c")
        assertEquals(listOf("c"), workspace.slideCommandTargets())
        workspace.store.redo()
        workspace.showSlide("a-copy")
        assertEquals(listOf("a-copy", "c-copy"), workspace.slideCommandTargets())
    }

    @Test
    fun aSelectionThatTheCurrentSlideHasLeftIsNotATarget() {
        val workspace = open()
        workspace.select("a", "c")
        workspace.showSlide("b")
        assertEquals(listOf("b"), workspace.slideCommandTargets())
        assertFalse(workspace.endSeveralSlidesSelection(), "Esc closes the Overview")
        workspace.showSlide("c")
        assertTrue(workspace.endSeveralSlidesSelection())
        assertEquals(listOf("c"), workspace.slideCommandTargets())
    }

    @Test
    fun oneSlideMustStillPlay() {
        for (action in listOf(StudioActions.DeleteSlide, StudioActions.CutSlide, StudioActions.SkipSlide)) {
            val workspace = open()
            workspace.overview.isVisible = true
            workspace.selectAllSlides()
            workspace.runSlideOperation(action)
            assertEquals(document, workspace.store.document)
            assertEquals(LAST_PLAYING_SLIDE_MESSAGE, workspace.notice?.message)
            assertNull(StudioSlideClipboard.content)
            assertEquals(4, workspace.slideCommandTargets().size, "the slides stay selected")
        }
    }

    @Test
    fun theMessageCountsTheSlidesOnce() {
        val zoom = NodeSpec(id = "z", frame = FrameSpec(0.0, 0.0, 100.0, 40.0), zoom = ZoomPayload(target = "b"))
        val workspace = open(document.copy(slides = document.slides.map { if (it.id == "a") it.copy(nodes = listOf(zoom)) else it }))
        workspace.showSlide("b")
        workspace.select("b", "c")
        workspace.runSlideOperation(StudioActions.DeleteSlide)
        val message = workspace.notice?.message.orEmpty()
        assertTrue(message.startsWith("Deleted 2 slides. 1 zoom(s) now show a later slide"), message)
        assertEquals("e", workspace.store.document.slides.first().nodes.single().zoom?.target)
        assertEquals("e", workspace.presentedSlideId)
    }

    @Test
    fun aReadOnlyDeckOnlyCopies() {
        val workspace = open()
        workspace.store.loadInitial(document, readOnlyReason = "An example")
        workspace.select("a", "c")
        assertEquals(setOf("Copy 2 Slides"), workspace.cardMenu(0).keys)
        assertEquals(listOf(StudioActions.CopySlide), StudioActions.SlideOperations.filter(workspace::canRunSlideOperation))
        workspace.runSlideOperation(StudioActions.CopySlide)
        assertEquals(2, StudioSlideClipboard.content?.copied?.size)
        workspace.runSlideOperation(StudioActions.PasteSlide)
        workspace.runSlideOperation(StudioActions.DeleteSlide)
        assertEquals(document, workspace.store.document)
    }

    @Test
    fun draggingASelectedCardMovesAllOfThem() {
        val workspace = open()
        workspace.select("a", "c")
        assertFalse(workspace.moveSlideInOverview(from = 0, to = 2), "c is selected too")
        assertTrue(workspace.moveSlideInOverview(from = 0, to = 3))
        assertEquals(listOf("b", "off", "e", "a", "c"), workspace.ids())
        assertEquals("Move 2 slides", workspace.store.undoLabel)

        assertTrue(workspace.moveSlideInOverview(from = 1, to = 0))
        assertEquals(listOf("e", "b", "off", "a", "c"), workspace.ids())
        assertEquals("Move slide", workspace.store.undoLabel, "e is not selected")
    }

    @Test
    fun anotherDeckStartsWithoutASelection() {
        val workspace = open()
        workspace.select("a", "c")
        val other = open()
        workspace.updateBindings(
            other.store,
            other.timelineController,
            other.elementController,
            other.themeController,
            other.lintController,
            newSyncController = null,
        )
        assertEquals(emptySet(), workspace.overview.selection.keys)
    }
}
