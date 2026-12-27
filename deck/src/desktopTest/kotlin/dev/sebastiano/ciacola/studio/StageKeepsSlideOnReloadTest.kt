package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LocalDeckClock
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StudioSessionState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.document.rememberDocumentAnimatic
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterDashboard
import dev.sebastiano.ciacola.rememberMainPresenterWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Another program changes the deck file, or the author changes another slide, while a slide is on
 * stage. The stage stays on that slide, found by its id, and no other slide is composed on the way.
 */
@OptIn(ExperimentalTestApi::class)
class StageKeepsSlideOnReloadTest {

    /** The slides whose content was composed, and those the stage said it was on, in order. */
    private val composed = mutableListOf<String>()
    private val onStage = mutableListOf<String>()

    /** What Studio's root saw as the slide on stage, each time it composed. */
    private val presented = mutableListOf<String?>()

    /** The slides the Presenter window previewed as current and as next, titled its notes with, and would edit notes of. */
    private val previewed = mutableListOf<String>()
    private val previewedNext = mutableListOf<String>()
    private val presenterNotes = mutableListOf<String>()
    private val presenterTargets = mutableListOf<String?>()
    private lateinit var presenter: PresenterController
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope
    private lateinit var workspace: StudioWorkspaceController

    private fun slide(id: String, beats: Int = 3) = SlideSpec(
        id = id,
        title = "Title $id",
        transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 600),
        beats = List(beats) { BeatSpec(notes = "Notes of $id") },
        nodes = listOf(
            NodeSpec(
                id = "$id-text",
                frame = FrameSpec(100.0, 100.0, 1600.0, 300.0),
                text = TextPayload(value = RichTextValue.Plain("Text of $id")),
            ),
            NodeSpec(
                id = "$id-probe",
                frame = FrameSpec(100.0, 500.0, 400.0, 100.0),
                specimen = SpecimenPayload(ref = "probe.$id"),
            ),
        ),
    )

    private val slides = listOf(slide("a"), slide("b"), slide("c"), slide("d"))

    /** One specimen for each slide a test can show. It records that its slide was composed. */
    private val probes = probes(composed)
    private val previewProbes = probes(previewed)
    private val nextProbes = probes(previewedNext)

    private fun probes(record: MutableList<String>) = deckSpecimens {
        for (id in listOf("a", "b", "c", "d", "new")) {
            specimen("probe.$id") { content { record += id } }
        }
    }

    private val recordStage = ContentDecorator { content ->
        when (val segment = LocalDeckClock.current?.segment) {
            is DocSegment.Rest -> onStage += segment.slideId
            is DocSegment.AtStart -> onStage += segment.slideId
            is DocSegment.Entrance -> onStage += segment.slideId
            is DocSegment.Beat -> onStage += segment.slideId
            is DocSegment.Cross -> onStage += listOf(segment.fromSlideId, segment.toSlideId)
            null -> Unit
        }
        content()
    }

    /** Composes the parts of Studio's root that decide which slide is on stage and what is selected. */
    private fun ComposeUiTest.showStudio(
        slides: List<SlideSpec> = this@StageKeepsSlideOnReloadTest.slides,
        mode: StudioMode = StudioMode.Edit,
        session: DeckSessionNavigationController? = null,
        withPresenter: Boolean = false,
        withNotesPanel: Boolean = false,
        withInspector: Boolean = false,
    ): DeckDocumentStore {
        val store = DeckDocumentStore(DeckDocument(id = "reload", title = "Reload", slides = slides), initialLoad = DeckLoadState.Loaded)
        val lintController = DocumentDeckLintController(store = store, specimens = DeckSpecimenRegistry.Empty)
        mainClock.autoAdvance = false
        setContent {
            scope = rememberCoroutineScope()
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store),
                    elementController = DocumentElementInspectorController(store = store),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = lintController,
                )
            }
            val document = store.document
            val storyboard = rememberDocumentStoryboard(
                session = remember { RenderSession.forPresent(store = store, freeClockMillis = { 0L }) },
                config = remember { DocumentRenderConfig(specimens = probes, stageDecorator = recordStage) },
            )
            animatic = rememberDocumentAnimatic(storyboard, document)
            if (session != null) {
                DeckSessionNavigationEffect(session, animatic, document, document.id, restoreOnEnter = true)
            }
            TimelineAnimaticSyncEffects(
                timelineController = workspace.timelineController,
                animatic = animatic,
                appScope = scope,
                paused = workspace.isTimelineBackgroundSyncPaused,
                pendingSlideJump = workspace.pendingSlideJump,
            )
            val shown = remember(document) { document.slides.filterNot { it.skipped } }
            PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
                val slideId = shown.getOrNull(sceneIndex)?.id
                presented += slideId
                StudioWorkspaceSyncEffects(workspace, slideId, beatIndex, animatic, sceneIndex, scope)
            }
            Box(Modifier.size(960.dp, 540.dp)) { Easel(animatic) }
            if (withPresenter) Presenter(store)
            if (withNotesPanel) NotesPanel(store)
            if (withInspector) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.shortcutTestHost().size(380.dp, 2_400.dp)) {
                        DocumentElementInspectorUi(controller = workspace.elementController, onCopyText = { true })
                    }
                }
            }
        }
        settle()
        if (mode != StudioMode.Edit) {
            runOnIdle { workspace.switchMode(mode) }
            settle()
        }
        return store
    }

    /** The Presenter window's content, with Studio's own wiring and previews that record their slides. */
    @Composable
    private fun Presenter(store: DeckDocumentStore) {
        val (current, next) = listOf(previewProbes, nextProbes).map { probes ->
            rememberDocumentStoryboard(
                session = remember { RenderSession.forPresent(store = store, freeClockMillis = { 0L }) },
                config = remember { DocumentRenderConfig(specimens = probes) },
            )
        }
        val timelineWindow = remember { DocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true) }
        val window = rememberMainPresenterWindow(
            animatic = animatic,
            store = store,
            activeDeck = remember { DeckEntry(id = "reload", title = "Reload") },
            currentPreset = DeckThemePreset.StageDark,
            studioWorkspace = workspace,
            elementController = workspace.elementController,
            reviewStageCoordinator = rememberReviewStageCoordinator(),
            keyboardController = remember { DocumentKeyboardCaptureController() },
            textInputTracker = remember { AuthoringTextInputFocusTracker() },
            timelineWindow = timelineWindow,
            presenterWindowProvider = { null },
            previewStoryboardProvider = { current },
            nextPreviewStoryboardProvider = { next },
        )
        presenter = window.controller
        CiacolaJewelTheme(isDark = true) {
            Box(Modifier.size(1_100.dp, 720.dp)) {
                PresenterDashboard(controller = window.controller, modifier = Modifier.shortcutTestHost())
            }
            presenterNotes += window.controller.resolvedCurrentNotes().sceneTitle
            presenterTargets += window.controller.currentNoteTarget()?.slideId
        }
    }

    /** Studio's Speaker Notes, placed as the inspector places them. */
    @Composable
    private fun NotesPanel(store: DeckDocumentStore) {
        CompositionLocalProvider(LocalAuthoringTextInputTracker provides remember { AuthoringTextInputFocusTracker() }) {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 400.dp)) {
                    val element = workspace.elementController
                    StudioSpeakerNotesPanel(store = store, slideId = element.activeSlideId, beatIndex = element.activeBeat)
                }
            }
        }
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
    }

    private fun ComposeUiTest.goTo(sceneIndex: Int, beatIndex: Int) {
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(sceneIndex, beatIndex)) } }
        settle()
        assertEquals(Storyboard.Index(sceneIndex, beatIndex), animatic.currentIndex)
    }

    /** Changes the slides as a reload of the deck file does, and records only what is composed after that. */
    private fun ComposeUiTest.reload(store: DeckDocumentStore, slides: List<SlideSpec>) {
        runOnIdle {
            composed.clear()
            onStage.clear()
            presented.clear()
            previewed.clear()
            previewedNext.clear()
            presenterNotes.clear()
            presenterTargets.clear()
            store.applyExternalChange(store.document.copy(slides = slides))
        }
        settle()
    }

    /** The stage rests on [slideId] at [beatIndex], and showed no other slide since the reload. */
    private fun assertStayedOn(slideId: String, sceneIndex: Int, beatIndex: Int, what: String = "") {
        assertEquals(Storyboard.Index(sceneIndex, beatIndex), animatic.currentIndex, "$what: position")
        assertEquals(Storyboard.Index(sceneIndex, beatIndex), animatic.targetIndex, "$what: at rest")
        assertEquals(setOf(slideId), composed.toSet(), "$what: slides composed")
        assertEquals(setOf(slideId), onStage.toSet(), "$what: slides on stage")
        assertEquals(setOf<String?>(slideId), presented.toSet(), "$what: slides Studio saw")
    }

    private fun assertStays(sceneIndex: Int, change: (List<SlideSpec>) -> List<SlideSpec>) {
        for (mode in listOf(StudioMode.Edit, StudioMode.Present)) {
            runComposeUiTest {
                val store = showStudio(mode = mode)
                goTo(sceneIndex = 1, beatIndex = 2)

                reload(store, change(slides))

                assertStayedOn("b", sceneIndex, beatIndex = 2, what = mode.name)
            }
        }
    }

    @Test
    fun `a slide inserted before the one on stage leaves the stage on it`() =
        assertStays(sceneIndex = 2) { listOf(slide("new")) + it }

    @Test
    fun `a slide removed before the one on stage leaves the stage on it`() =
        assertStays(sceneIndex = 0) { it.drop(1) }

    @Test
    fun `a slide moved before the one on stage leaves the stage on it`() =
        assertStays(sceneIndex = 2) { listOf(it[3], it[0], it[1], it[2]) }

    @Test
    fun `the slide on stage moved to another place stays on stage`() =
        assertStays(sceneIndex = 3) { listOf(it[0], it[2], it[3], it[1]) }

    @Test
    fun `a slide skipped before the one on stage leaves the stage on it`() =
        assertStays(sceneIndex = 0) { listOf(it[0].copy(skipped = true)) + it.drop(1) }

    /** As [assertStays], but Studio's own slide command makes the change. */
    private fun assertCommandStays(sceneIndex: Int, command: StudioWorkspaceController.() -> Boolean) = runComposeUiTest {
        showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)
        runOnIdle { workspace.elementController.selectNode("b-text") }
        settle()
        runOnIdle {
            composed.clear()
            onStage.clear()
            presented.clear()
            assertTrue(workspace.command())
        }
        settle()

        assertStayedOn("b", sceneIndex, beatIndex = 2)
        assertEquals("b-text", workspace.elementController.selectedNodeId, "the selection stays")
        assertEquals(2, workspace.elementController.activeBeat)
        assertEquals("b", workspace.timelineController.currentPresentedSlideId)
    }

    @Test
    fun `deleting another slide leaves the stage where it is`() = assertCommandStays(sceneIndex = 0) { deleteSlide("a") }

    @Test
    fun `skipping another slide leaves the stage where it is`() = assertCommandStays(sceneIndex = 0) { setSlideSkipped(true, "a") }

    @Test
    fun `moving another slide leaves the stage where it is`() = assertCommandStays(sceneIndex = 0) { moveSlide(1, "a") }

    @Test
    fun `dragging another slide in the Overview leaves the stage where it is`() =
        assertCommandStays(sceneIndex = 2) { moveSlideInOverview(from = 3, to = 0) }

    @Test
    fun `deleting or skipping the slide on stage shows the next one`() {
        val commands = listOf<StudioWorkspaceController.() -> Boolean>({ deleteSlide("b") }, { setSlideSkipped(true, "b") })
        for (command in commands) runComposeUiTest {
            showStudio()
            goTo(sceneIndex = 1, beatIndex = 2)
            runOnIdle { assertTrue(workspace.command()) }
            settle()
            assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)
            assertEquals("c", workspace.elementController.activeSlideId)
        }
    }

    @Test
    fun `when the slide on stage is removed the next one shows from its first step`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)

        // A slide before it goes too, so the same number would show "d".
        reload(store, slides.drop(2))

        assertStayedOn("c", sceneIndex = 0, beatIndex = 0)
    }

    @Test
    fun `when the last slide is on stage and is removed the new last one shows`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 3, beatIndex = 1)

        reload(store, listOf(slide("new")) + slides.dropLast(1))

        assertStayedOn("c", sceneIndex = 3, beatIndex = 0)
    }

    @Test
    fun `a step the slide no longer has becomes its last step`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)

        reload(store, listOf(slide("new"), slides[0], slide("b", beats = 2), slides[2], slides[3]))

        assertStayedOn("b", sceneIndex = 2, beatIndex = 1)
    }

    @Test
    fun `a slide on stage whose id alone changes stays on stage`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)

        reload(store, slides.map { if (it.id == "b") it.copy(id = "b-renamed") else it })

        assertEquals(Storyboard.Index(1, 2), animatic.currentIndex)
        assertEquals(setOf<String?>("b-renamed"), presented.toSet())
    }

    @Test
    fun `a change that keeps the slides in place keeps the same animatic`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)
        val before = animatic

        reload(store, slides.map { it.copy(title = "${it.title} edited") })

        assertSame(before, animatic)
        assertEquals(Storyboard.Index(1, 2), animatic.currentIndex)
    }

    @Test
    fun `the selection stays while its element exists`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)
        runOnIdle { workspace.elementController.selectNode("b-text") }
        settle()

        reload(store, listOf(slide("new")) + slides)

        assertEquals("b", workspace.elementController.activeSlideId)
        assertEquals(2, workspace.elementController.activeBeat)
        assertEquals(setOf("b-text"), workspace.elementController.selectedNodeIds)
        assertEquals("b-text", workspace.elementController.selectedNodeId)
    }

    @Test
    fun `a transition playing during the reload ends on the slide it was going to`() = runComposeUiTest {
        val store = showStudio()
        goTo(sceneIndex = 1, beatIndex = 2)
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        mainClock.advanceTimeBy(250)
        runOnIdle {
            assertEquals(Storyboard.Index(1, 2), animatic.currentIndex, "still playing")
            assertEquals(Storyboard.Index(2, 0), animatic.targetIndex)
        }

        reload(store, listOf(slide("new")) + slides)

        assertStayedOn("c", sceneIndex = 3, beatIndex = 0)
        // The stage still moves on from there.
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        settle()
        assertEquals(Storyboard.Index(3, 1), animatic.currentIndex)
    }

    /** Drags the timeline's playhead to the middle of the transition from slide "b" to slide "c". */
    private fun ComposeUiTest.scrubBetweenBAndC(): Float {
        val timeline = workspace.timelineController
        val segment = animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryEnd }.stateIndex
        val span = timeline.snapshot.snapshot.stateSpans.first { it.stateIndex == segment && !it.isHold }
        runOnIdle { timeline.seekToMs(span.startMs + span.durationMs / 2, isTimelineScrub = true) }
        settle()
        assertEquals(segment to segment + 1, animatic.activeFromStateIndex to animatic.activeToStateIndex, "between the slides")
        assertEquals(0.5f, animatic.activeFraction, 0.05f, "half way")
        return animatic.activeFraction
    }

    @Test
    fun `a playhead parked between two slides stays between them`() = runComposeUiTest {
        val store = showStudio()
        val fraction = scrubBetweenBAndC()

        reload(store, listOf(slide("new")) + slides)

        val from = animatic.stateDescriptors[animatic.activeFromStateIndex]
        assertEquals(2, from.sceneIndex)
        assertEquals(true, from.isBoundaryEnd, "between the slides")
        assertEquals(fraction, animatic.activeFraction, 0.05f)
        assertEquals(setOf("b", "c"), composed.toSet())
        assertEquals(setOf("b", "c"), onStage.toSet())
    }

    @Test
    fun `a playhead parked between two slides rests on the second when a slide comes between them`() = runComposeUiTest {
        val store = showStudio()
        scrubBetweenBAndC()

        reload(store, slides.take(2) + slide("new") + slides.drop(2))

        assertStayedOn("c", sceneIndex = 3, beatIndex = 0)
        assertEquals(animatic.activeFromStateIndex, animatic.activeToStateIndex, "at rest")
    }

    @Test
    fun `the Presenter window stays on the same slide and notes`() = runComposeUiTest {
        val store = showStudio(withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)

        reload(store, listOf(slide("new")) + slides)

        assertStayedOn("b", sceneIndex = 2, beatIndex = 2)
        assertSame(animatic, presenter.animatic)
        assertEquals(setOf("b"), previewed.toSet(), "slides previewed as current")
        assertEquals(setOf("c"), previewedNext.toSet(), "slides previewed as next")
        assertEquals(setOf("Title b"), presenterNotes.toSet(), "slides whose notes showed")
        assertEquals(setOf<String?>("b"), presenterTargets.toSet(), "slides whose notes Edit would change")
    }

    @Test
    fun `the Presenter window shows the slide on stage after an edit and a reload while the playhead is parked`() = runComposeUiTest {
        val store = showStudio(withPresenter = true)
        val timeline = workspace.timelineController
        val segment = animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryEnd }.stateIndex
        val span = timeline.snapshot.snapshot.stateSpans.first { it.stateIndex == segment && !it.isHold }
        runOnIdle { timeline.seekToMs(span.startMs, isTimelineScrub = true) }
        settle()
        assertEquals(Storyboard.Index(1, 2), animatic.presentedStageIndex(), "the stage shows b, before the transition to c")
        assertEquals("b", presenter.currentNoteTarget()?.slideId)

        val edited = slides.map { slide -> if (slide.id == "b") slide.copy(title = "New title") else slide }
        reload(store, edited)
        assertEquals(Storyboard.Index(1, 2), animatic.presentedStageIndex(), "the edit moves nothing")
        assertEquals("b", presenter.currentNoteTarget()?.slideId, "after an edit")

        reload(store, listOf(slide("new")) + edited)
        assertEquals(animatic.presentedStageIndex(), presenter.currentIndex, "after a reload that adds a slide")
        assertFalse(presenter.isTransitioning)
    }

    @Test
    fun `a slide added while the playhead is parked before a transition keeps the slide on stage`() = runComposeUiTest {
        val store = showStudio()
        val leaveB = animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryEnd }.stateIndex
        runOnIdle { scope.launch { animatic.seekToSegment(leaveB, 0f) } }
        settle()
        assertEquals(Storyboard.Index(1, 2), animatic.presentedStageIndex(), "the stage shows the end of b")

        reload(store, listOf(slide("new")) + slides)
        assertEquals(Storyboard.Index(2, 2), animatic.presentedStageIndex(), "the stage still shows the end of b")
    }

    @Test
    fun `a slide added while the playhead is parked before the first step of a slide keeps that slide on stage`() = runComposeUiTest {
        val store = showStudio()
        val startB = animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryStart }.stateIndex
        runOnIdle { scope.launch { animatic.seekToSegment(startB, 0f) } }
        settle()
        assertEquals(1, animatic.presentedStageIndex().sceneIndex, "the stage shows the start of b")

        reload(store, listOf(slide("new")) + slides)
        assertEquals(2, animatic.presentedStageIndex().sceneIndex, "the stage still shows b")
    }

    @Test
    fun `notes being edited in the Presenter window stay open`() = runComposeUiTest {
        val store = showStudio(withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        runOnIdle { assertEquals(true, presenter.beginEditingNotes()) }
        settle()

        reload(store, listOf(slide("new")) + slides)

        assertEquals(true, presenter.isEditingNotes)
        assertEquals("b", presenter.currentNoteTarget()?.slideId)
    }

    private fun numberedNotes() = slides.map { slide ->
        if (slide.id == "b") slide.copy(beats = List(4) { BeatSpec(notes = "Note ${it + 1}") }) else slide
    }

    private fun DeckDocumentStore.notesOfB(): List<String?> = document.slides.first { it.id == "b" }.beats.map { it.notes }

    /** Opens the note of the step on stage in the Presenter window, and types [text] over it. */
    private fun ComposeUiTest.typeNote(text: String) {
        runOnIdle { assertEquals(true, presenter.beginEditingNotes()) }
        settle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement(text)
        settle()
    }

    @Test
    fun `a note typed in the Presenter window stays with its step when an earlier step is deleted`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        runOnIdle { assertEquals(true, workspace.timelineController.deleteBeat("b", 1)) }
        settle()
        runOnIdle { presenter.commitEditingNotesIfDirty() }

        assertEquals(listOf("Typed", "Note 4"), store.notesOfB().takeLast(2))
        runOnIdle { workspace.undo() }
        assertEquals(listOf("Note 1", "Note 2", "Typed", "Note 4"), store.notesOfB(), "one undo brings the step back")
    }

    @Test
    fun `undo in Studio takes back a note typed in the Presenter window before older edits`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        runOnIdle { assertEquals(true, workspace.timelineController.insertBeat("b", 1)) }
        settle()
        goTo(sceneIndex = 1, beatIndex = 3)
        val before = store.notesOfB()
        typeNote("Typed")

        runOnIdle { workspace.undo() }
        settle()
        runOnIdle { presenter.commitEditingNotesIfDirty() }

        assertEquals(before, store.notesOfB())
        runOnIdle { workspace.redo() }
        assertEquals(before.toMutableList().also { it[3] = "Typed" }, store.notesOfB())
    }

    /** Undo and Redo of the typed note show step [beatIndex] of "b", where the note is. */
    private fun ComposeUiTest.assertHistoryShowsTheNote(store: DeckDocumentStore, beatIndex: Int, elsewhere: Storyboard.Index) {
        val typed = store.notesOfB()
        runOnIdle { workspace.undo() }
        settle()
        assertEquals(listOf("Note 1", "Note 2", "Note 3", "Note 4"), store.notesOfB())
        assertEquals(1 to beatIndex, animatic.presentedLocation(), "Undo shows the step of the note")

        goTo(elsewhere.sceneIndex, elsewhere.frameIndex)
        runOnIdle { workspace.redo() }
        settle()
        assertEquals(typed, store.notesOfB())
        assertEquals(1 to beatIndex, animatic.presentedLocation(), "Redo shows it too")
    }

    /** Presents from [start], types a note on step 3 of "b" and steps on, then goes back to Edit. */
    private fun assertUndoShowsANoteTypedWhilePresenting(start: Storyboard.Index) = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(start.sceneIndex, start.frameIndex)
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        settle()
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")
        runOnIdle { presenter.step(scope, AdvanceDirection.Forward) }
        settle()
        assertEquals(listOf("Note 1", "Note 2", "Typed", "Note 4"), store.notesOfB(), "the step saves the note")
        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        settle()

        assertHistoryShowsTheNote(store, beatIndex = 2, elsewhere = Storyboard.Index(3, 0))
    }

    /** Undoes, or undoes and redoes, an edit on "b" while "c" is presented, then goes back to Edit. */
    private fun assertPresentingEndsOnTheSlideOnStage(redo: Boolean) = runComposeUiTest {
        val store = showStudio(slides = numberedNotes())
        goTo(sceneIndex = 1, beatIndex = 0)
        val before = store.document
        runOnIdle {
            workspace.elementController.selectNode("b-text")
            assertTrue(workspace.elementController.setOpacity(0.5))
        }
        settle()
        val edited = store.document
        goTo(sceneIndex = 3, beatIndex = 0)
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        settle()
        goTo(sceneIndex = 2, beatIndex = 1)
        runOnIdle {
            workspace.undo()
            if (redo) workspace.redo()
        }
        settle()
        assertEquals(if (redo) edited.slides else before.slides, store.document.slides)
        assertEquals(2 to 1, animatic.presentedLocation(), "the show goes on")

        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        settle()
        assertEquals(2 to 1, animatic.presentedLocation(), "Edit starts where the show ended")
        assertEquals("c" to 1, workspace.elementController.activeSlideId to workspace.elementController.activeBeat)
    }

    /** Fades the first text of [slideId] while its step [beat] is on stage, so Undo comes back to that step. */
    private fun ComposeUiTest.editOn(slideId: String, sceneIndex: Int, beat: Int, opacity: Double) {
        goTo(sceneIndex, beat)
        runOnIdle {
            workspace.elementController.selectNode("$slideId-text")
            assertTrue(workspace.elementController.setOpacity(opacity))
        }
        settle()
    }

    @Test
    fun `the last of several quick undos decides where the stage goes`() {
        for (framesBetween in 0..8) {
            for ((sceneIndex, beat) in listOf(1 to 2, 2 to 2)) { // Another slide, or another step of the same one.
                runComposeUiTest {
                    val store = showStudio()
                    val before = store.document
                    editOn(listOf("a", "b", "c", "d")[sceneIndex], sceneIndex, beat, opacity = 0.5)
                    editOn("c", sceneIndex = 2, beat = 1, opacity = 0.4)
                    goTo(sceneIndex = 3, beatIndex = 0)

                    runOnIdle { workspace.undo() }
                    repeat(framesBetween) { mainClock.advanceTimeByFrame() }
                    runOnIdle { workspace.undo() }
                    settle()

                    assertEquals(before.slides, store.document.slides)
                    val place = "$framesBetween frames between the two"
                    assertEquals(sceneIndex to beat, animatic.presentedLocation(), place)
                    assertEquals(beat, workspace.elementController.activeBeat, place)
                }
            }
        }
    }

    @Test
    fun `undo while presenting does not move the stage when the show ends`() = assertPresentingEndsOnTheSlideOnStage(redo = false)

    @Test
    fun `redo while presenting does not move the stage when the show ends`() = assertPresentingEndsOnTheSlideOnStage(redo = true)

    // Studio does not follow the stage while presenting, so its own place is still where the show began.
    @Test
    fun `undo shows the step of a note typed while presenting from another slide`() =
        assertUndoShowsANoteTypedWhilePresenting(start = Storyboard.Index(0, 0))

    @Test
    fun `undo shows the step of a note typed while presenting from another step of its slide`() =
        assertUndoShowsANoteTypedWhilePresenting(start = Storyboard.Index(1, 0))

    // A click on a slide in the timeline moves Studio's place at once, before the Presenter window can save.
    @Test
    fun `undo shows the step of a Presenter note that a click in the timeline saved`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        runOnIdle {
            val timeline = workspace.timelineController
            timeline.seekToMs(timeline.snapshot.snapshot.slides.first { it.sceneIndex == 3 }.startMs, allowCrossSlide = true)
        }
        settle()
        assertEquals(false, presenter.isEditingNotes, "the move saves the note")
        assertEquals(listOf("Note 1", "Note 2", "Typed", "Note 4"), store.notesOfB())

        assertHistoryShowsTheNote(store, beatIndex = 2, elsewhere = Storyboard.Index(0, 0))
    }

    // The notes field saves when it goes away, which is after Studio's place moved to the next step.
    @Test
    fun `undo shows the step of a Speaker Notes edit that timeline playback saved`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withNotesPanel = true)
        goTo(sceneIndex = 1, beatIndex = 1)
        val timeline = workspace.timelineController
        val element = workspace.elementController
        fun onTheStep() = element.activeSlideId == "b" && element.activeBeat == 1
        fun type(text: String) = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).performTextReplacement(text)
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).performClick()
        mainClock.advanceTimeByFrame()
        var letters = 1
        type("x")
        mainClock.advanceTimeByFrame()
        runOnIdle {
            timeline.playCurrentSlideOnly = false
            timeline.togglePlayback()
        }
        // The author keeps typing, with no pause that would save, until playback leaves the step.
        mainClock.advanceTimeBy(100)
        while (onTheStep() && letters < 100) {
            type("x".repeat(++letters))
            mainClock.advanceTimeBy(100)
        }
        assertEquals(false, onTheStep(), "playback left the step")
        runOnIdle { if (timeline.isPlaying) timeline.togglePlayback() }
        settle()
        assertEquals(listOf("Note 1", "x".repeat(letters), "Note 3", "Note 4"), store.notesOfB())

        assertHistoryShowsTheNote(store, beatIndex = 1, elsewhere = Storyboard.Index(3, 0))
    }

    @Test
    fun `a note typed in the Presenter window is saved when presenting starts during a drag`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        runOnIdle {
            assertEquals(true, workspace.timelineController.beginGesture("Drag"))
            workspace.switchMode(StudioMode.Present)
        }
        settle()

        assertEquals(false, store.hasOpenTransaction)
        assertEquals(listOf("Note 1", "Note 2", "Typed", "Note 4"), store.notesOfB())
    }

    @Test
    fun `a note typed in the Presenter window stays open when a drag refuses its save`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        runOnIdle {
            assertEquals(true, workspace.timelineController.beginGesture("Drag"))
            workspace.redo()
        }
        settle()

        assertEquals(true, presenter.isEditingNotes)
        onNodeWithTag("ciacola-presenter-notes-input").assertTextContains("Typed")
        runOnIdle {
            store.cancelActiveTransaction()
            presenter.commitEditingNotesIfDirty()
        }
        assertEquals("Typed", store.notesOfB()[2])
    }

    @Test
    fun `an unchanged note stays open in the Presenter window when an earlier step is deleted`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        runOnIdle { assertEquals(true, presenter.beginEditingNotes()) }
        settle()

        runOnIdle { assertEquals(true, workspace.timelineController.deleteBeat("b", 1)) }
        settle()

        assertEquals(true, presenter.isEditingNotes)
        onNodeWithTag("ciacola-presenter-notes-input").assertTextContains(store.notesOfB()[presenter.editingNoteTarget!!.beatIndex]!!)
    }

    /** Goes to step 3 of "b", changes the slides with [change], and checks the step then on stage. */
    private fun assertStepStays(sceneIndex: Int, beatIndex: Int, change: (List<SlideSpec>) -> List<SlideSpec>) {
        for (mode in listOf(StudioMode.Edit, StudioMode.Present)) runComposeUiTest {
            val store = showStudio(slides = numberedNotes(), mode = mode)
            goTo(sceneIndex = 1, beatIndex = 2)

            reload(store, change(store.document.slides))

            assertStayedOn("b", sceneIndex, beatIndex, what = mode.name)
            assertEquals("Note 3", store.notesOfB()[beatIndex], mode.name)
            val (scene, beat) = runOnIdle { workspace.timelineController.run { currentPresentedSceneIndex to currentPresentedBeatIndex } }
            if (mode == StudioMode.Edit) assertEquals(sceneIndex to beatIndex, scene to beat, "the playhead")
        }
    }

    private fun List<SlideSpec>.changeStepsOfB(change: (List<BeatSpec>) -> List<BeatSpec>) =
        map { if (it.id == "b") it.copy(beats = change(it.beats)) else it }

    @Test
    fun `a step added before the one on stage leaves the stage on it`() =
        assertStepStays(sceneIndex = 1, beatIndex = 3) { all -> all.changeStepsOfB { it.take(2) + BeatSpec(notes = "New") + it.drop(2) } }

    @Test
    fun `a step removed before the one on stage leaves the stage on it`() =
        assertStepStays(sceneIndex = 1, beatIndex = 1) { all -> all.changeStepsOfB { it.take(1) + it.drop(2) } }

    @Test
    fun `a slide and a step added before the ones on stage leave the stage on them`() =
        assertStepStays(sceneIndex = 2, beatIndex = 3) { all ->
            listOf(slide("new")) + all.changeStepsOfB { it.take(1) + BeatSpec(notes = "New") + it.drop(1) }
        }

    /** A guard: this also holds when the stage keeps the number. */
    @Test
    fun `a step added after the one on stage leaves the stage on it`() =
        assertStepStays(sceneIndex = 1, beatIndex = 2) { all -> all.changeStepsOfB { it.take(3) + BeatSpec(notes = "New") + it.drop(3) } }

    /** The slides after another program added a step after the first one of "b". */
    private fun DeckDocumentStore.withNewStep() = document.slides.map { slide ->
        if (slide.id == "b") slide.copy(beats = slide.beats.take(1) + BeatSpec(notes = "New") + slide.beats.drop(1)) else slide
    }

    @Test
    fun `a note typed in the Presenter window stays with its step when a reload adds an earlier step`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        reload(store, store.withNewStep())
        runOnIdle { presenter.commitEditingNotesIfDirty() }

        assertEquals(listOf("Note 1", "New", "Note 2", "Typed", "Note 4"), store.notesOfB())
    }

    @Test
    fun `typing in the Presenter window goes on when a reload adds an earlier step`() = runComposeUiTest {
        // Only the last step has a note, so the notes alone do not tell the steps apart.
        val noted = numberedNotes().changeStepsOfB { steps ->
            steps.mapIndexed { i, step -> step.copy(notes = step.notes.takeIf { i == 3 }, autoAdvanceMs = 60_000 + i) }
        }
        val store = showStudio(slides = noted, withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        reload(store, store.withNewStep().changeStepsOfB { steps -> steps.map { if (it.notes == "New") BeatSpec() else it } })

        assertEquals(true, presenter.isEditingNotes)
        onNodeWithTag("ciacola-presenter-notes-input").assertTextContains("Typed")
        assertEquals(3, presenter.editingNoteTarget?.beatIndex)
        runOnIdle { presenter.commitEditingNotes("Typed more") }
        assertEquals(listOf(null, null, null, "Typed more", "Note 4"), store.notesOfB())
    }

    @Test
    fun `a note typed in the Presenter window does not replace another one when a reload removes its step`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withPresenter = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        typeNote("Typed")

        reload(store, store.document.slides.map { if (it.id == "b") it.copy(beats = it.beats.filter { beat -> beat.notes != "Note 3" }) else it })
        runOnIdle { presenter.commitEditingNotes("Typed") }
        settle()

        assertEquals(listOf<String?>("Note 1", "Note 2", "Note 4"), store.notesOfB())
        onNodeWithTag("ciacola-presenter-notes-input").assertTextContains("Typed")
    }

    @Test
    fun `a note typed in Studio stays with its step when a reload adds an earlier step`() = runComposeUiTest {
        val store = showStudio(slides = numberedNotes(), withNotesPanel = true)
        goTo(sceneIndex = 1, beatIndex = 2)
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        settle()
        field.performTextReplacement("Typed")
        mainClock.advanceTimeByFrame()
        assertEquals("Note 3", store.notesOfB()[2], "not saved yet")

        reload(store, store.withNewStep())
        assertEquals(listOf("Note 1", "New", "Note 2", "Typed", "Note 4"), store.notesOfB())

        field.performTextReplacement("Typed more")
        settle()
        assertEquals(listOf("Note 1", "New", "Note 2", "Typed more", "Note 4"), store.notesOfB(), "the author goes on")
    }

    /** A field of the Design inspector that writes to one step: what to type in it, and what a step then has. */
    private class StepField(val tag: String, val typed: String, val ofCode: Boolean = true, val read: (SlideSpec, Int) -> Any?)

    private fun codeOf(slide: SlideSpec, step: Int) = JsonMergePatch.resolveNodeAtBeat(slide.nodes.first { it.id == "b-code" }, step)

    private val stepFields = mapOf(
        "source" to StepField("ciacola-doc-code-source", "typed") { slide, step -> if (codeOf(slide, step).code?.value == "typed") "typed" else "-" },
        "highlight" to StepField("ciacola-doc-code-highlight", "2") { slide, step -> if (codeOf(slide, step).code?.highlightLines == listOf(1)) "typed" else "-" },
        "rotation" to StepField("ciacola-scrub-input-ciacola-doc-rotation", "45") { slide, step -> if (codeOf(slide, step).rotation == 45.0) "typed" else "-" },
        "auto-advance" to StepField("ciacola-scrub-input-ciacola-doc-slide-auto-advance-ms", "90000", ofCode = false) { slide, step ->
            if (slide.beats[step].autoAdvanceMs == 90_000) "typed" else "-"
        },
    )

    /**
     * Types in [field] for the step [at] of "b" with `This build`, reloads with [change], and then leaves the
     * slide, which saves the text. Says which steps have the typed value.
     */
    private fun stepsTypedAfterReload(field: StepField, at: Int, change: (List<BeatSpec>) -> List<BeatSpec>): List<Any?> {
        var typed: List<Any?> = emptyList()
        runComposeUiTest {
            val code = NodeSpec(id = "b-code", frame = FrameSpec(100.0, 700.0, 800.0, 200.0), code = CodePayload(value = "one\ntwo\nthree"))
            val slides = numberedNotes().changeStepsOfB { steps -> steps.map { it.copy(autoAdvanceMs = 60_000) } }
                .map { if (it.id == "b") it.copy(nodes = it.nodes + code) else it }
            val store = showStudio(slides = slides, withInspector = true)
            goTo(sceneIndex = 1, beatIndex = at)
            if (field.ofCode) runOnIdle { workspace.elementController.selectNode("b-code") }
            settle()
            runOnIdle { workspace.elementController.editAllBuilds = false }
            settle()
            val input = onNodeWithTag(field.tag, useUnmergedTree = true)
            input.performTextReplacement(field.typed)
            mainClock.advanceTimeByFrame()
            assertEquals(slides, store.document.slides, "not saved yet")

            reload(store, store.document.slides.changeStepsOfB(change))
            goTo(sceneIndex = 0, beatIndex = 0)

            val slide = store.document.slides.first { it.id == "b" }
            typed = slide.beats.indices.map { field.read(slide, it) }
        }
        return typed
    }

    /** A later step takes the value of an element from the step before it, but every step has its own auto-advance. */
    private fun assertTypedSteps(from: Int?, count: Int, change: (List<BeatSpec>) -> List<BeatSpec>) {
        val typed = stepFields.mapValues { (_, field) -> stepsTypedAfterReload(field, at = 2, change) }
        val expected = stepFields.mapValues { (_, field) ->
            List(count) { step -> if (from != null && (step == from || field.ofCode && step > from)) "typed" else "-" }
        }
        assertEquals<Map<String, List<Any?>>>(expected, typed)
    }

    @Test
    fun `a value typed in the inspector stays with its step when a reload adds an earlier step`() =
        assertTypedSteps(from = 3, count = 5) { it.take(1) + BeatSpec(notes = "New", autoAdvanceMs = 60_000) + it.drop(1) }

    @Test
    fun `a value typed in the inspector stays with its step when a reload removes an earlier step`() =
        assertTypedSteps(from = 1, count = 3) { it.take(1) + it.drop(2) }

    @Test
    fun `a value typed in the inspector is not saved on another step when a reload removes its step`() =
        assertTypedSteps(from = null, count = 3) { it.take(2) + it.drop(3) }

    @Test
    fun `a value typed on the first step stays the element's own when a reload adds a step before it`() {
        val withFirst = { steps: List<BeatSpec> -> listOf(BeatSpec(notes = "New", autoAdvanceMs = 60_000)) + steps }
        assertEquals(List(5) { "typed" }, stepsTypedAfterReload(stepFields.getValue("rotation"), at = 0, withFirst))
        assertEquals(listOf("-", "typed", "-", "-", "-"), stepsTypedAfterReload(stepFields.getValue("auto-advance"), at = 0, withFirst))
    }

    @Test
    fun `a jump while playback enters the next slide stays on its slide`() = runComposeUiTest {
        showStudio()
        val timeline = workspace.timelineController
        // Playback asks for a newer place on every frame while the scene of the next slide is built, so
        // the jump comes at each of these frames once.
        val lost = (1..16).filter { frames ->
            goTo(sceneIndex = 0, beatIndex = 0)
            runOnIdle {
                timeline.playCurrentSlideOnly = false
                val next = timeline.snapshot.snapshot.slides.first { it.sceneIndex == 1 }
                timeline.seekToMs(next.startMs - 40, allowCrossSlide = true)
            }
            settle()
            runOnIdle { timeline.togglePlayback() }
            repeat(frames) { mainClock.advanceTimeByFrame() }
            runOnIdle {
                assertEquals(true, timeline.isPlaying, "still playing after $frames frames")
                scope.launch { animatic.jumpTo(Storyboard.Index(3, 1)) }
            }
            settle()
            val playheadState = timeline.snapshot.snapshot.stateFractionForTimeMs(timeline.playheadMs).first
            assertEquals(false, timeline.isPlaying, "the jump stops playback, after $frames frames")
            animatic.currentIndex != Storyboard.Index(3, 1) || playheadState != animatic.activeFromStateIndex
        }
        assertEquals(emptyList(), lost, "frames of playback after which the jump was lost")
    }

    @Test
    fun `the saved position is restored once and not again after a reload`() = runComposeUiTest {
        val saved = StudioSessionState(lastSlideIdByDeck = mapOf("reload" to "b"), lastBeatByDeck = mapOf("reload" to 1))
        var loads = 0
        val session = DeckSessionNavigationController(
            loadSession = { saved.also { loads++ } },
            savePosition = {},
            ioDispatcher = Dispatchers.Unconfined,
        )
        val store = showStudio(session = session)
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex, "restored at launch")
        goTo(sceneIndex = 2, beatIndex = 2)
        val before = animatic

        reload(store, listOf(slide("new")) + slides)

        assertNotSame(before, animatic)
        assertStayedOn("c", sceneIndex = 3, beatIndex = 2)
        assertEquals(1, loads, "session.json is read once")
    }
}
