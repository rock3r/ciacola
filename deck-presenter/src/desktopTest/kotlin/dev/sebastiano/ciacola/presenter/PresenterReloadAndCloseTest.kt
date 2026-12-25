package dev.sebastiano.ciacola.presenter

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.rememberDocumentAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the Presenter window keeps, and what it lets go, when it closes or the deck changes under it. */
@OptIn(ExperimentalTestApi::class)
class PresenterReloadAndCloseTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private val longNotes = List(200) { "Line $it" }.joinToString("\n")

    private var document by mutableStateOf(DeckDocument(id = "deck"))
    private val savedNotes = mutableListOf<String?>()
    private lateinit var window: PresenterWindow
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    private val controller: PresenterController get() = window.controller

    private fun slide(id: String, title: String = "Title $id", beats: Int = 1, notes: String = "Notes of $id") =
        SlideSpec(id = id, title = title, beats = List(beats) { BeatSpec(notes = notes) })

    /** One scene per slide. Each build step takes five seconds. */
    private fun storyboardOf(document: DeckDocument): Storyboard = Storyboard.build(title = "Deck") {
        for (slide in document.slides) {
            scene(frames = slide.beats.indices.toList()) {
                val x by transition.animateFloat(
                    transitionSpec = { tween(durationMillis = 5_000, easing = LinearEasing) },
                    label = "x",
                ) { frame ->
                    when (frame) {
                        is Frame.Value -> frame.value.toFloat()
                        else -> 0f
                    }
                }
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = x })
            }
        }
    }

    private fun notesOf(document: DeckDocument): DeckSpeakerNotes = buildDeckSpeakerNotes {
        document.slides.forEachIndexed { sceneIndex, slide ->
            scene(sceneIndex, slide.title.orEmpty()) {
                slide.beats.forEachIndexed { beatIndex, spec -> beat(beatIndex, spec.notes.orEmpty()) }
            }
        }
    }

    /** The stage and the Presenter window in one composition, as the app wires them. */
    private fun ComposeUiTest.showStageAndPresenter(vararg slides: SlideSpec) {
        document = DeckDocument(id = "deck", slides = slides.toList())
        setContent {
            scope = rememberCoroutineScope()
            val current = document
            val storyboard = remember(current) { storyboardOf(current) }
            animatic = rememberDocumentAnimatic(storyboard, current)
            window = rememberPresenterWindow(
                animatic = animatic,
                speakerNotesProvider = { notesOf(current) },
                documentProvider = { current },
                onSaveSpeakerNote = { _, _, note -> savedNotes.add(note) },
                displayRouter = noScreens,
            )
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        Box(Modifier.size(320.dp, 180.dp)) { window.decorator.decorate { Easel(animatic) } }
                        Box(Modifier.size(1_000.dp, 560.dp)) {
                            StudioPopupShortcutRoot { if (window.visible) window.Content() }
                        }
                    }
                }
            }
        }
        settle()
        runOnIdle { window.visible = true }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
    }

    private fun ComposeUiTest.goToSlide(sceneIndex: Int) {
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(sceneIndex, 0)) } }
        settle()
        assertEquals(Storyboard.Index(sceneIndex, 0), animatic.currentIndex)
    }

    /** Changes the deck as a reload of its file, or a switch to another deck, does. */
    private fun ComposeUiTest.change(next: DeckDocument) {
        runOnIdle { document = next }
        settle()
    }

    private fun ComposeUiTest.notesScroll(): Float =
        onNodeWithTag("ciacola-presenter-notes-content").fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun ComposeUiTest.scrollNotes(): Float {
        onNodeWithTag("ciacola-presenter-notes-content")
            .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, 400f) }
        settle()
        return notesScroll().also { assertTrue(it > 0f, "the notes scrolled") }
    }

    @Test
    fun aStepStartedInThePresenterWindowFinishesAfterThatWindowCloses() = runComposeUiTest {
        showStageAndPresenter(slide("a", beats = 3))
        mainClock.autoAdvance = false
        onNodeWithTag("ciacola-presenter-next-beat").performClick()
        mainClock.advanceTimeBy(1_000)
        runOnIdle {
            assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "still playing")
            assertEquals(Storyboard.Index(0, 1), animatic.targetIndex)
            window.visible = false
        }
        mainClock.advanceTimeBy(8_000)
        waitForIdle()

        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the step finished")
        assertFalse(controller.isTransitioning)
    }

    @Test
    fun closingThePresenterWindowClosesItsJumpDialog() = runComposeUiTest {
        showStageAndPresenter(slide("a"), slide("b"))
        runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()

        runOnIdle { window.visible = false }
        settle()
        assertFalse(controller.jumpDialogOpen, "no dialog keeps the stage keys off")
        assertTrue(controller.isShowModeActive())

        runOnIdle { window.visible = true }
        settle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()
    }

    @Test
    fun aReloadThatRenumbersTheSlideOnStageKeepsTheBlackout() = runComposeUiTest {
        showStageAndPresenter(slide("a"), slide("b"), slide("c"))
        goToSlide(1)
        runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
        settle()

        change(document.copy(slides = listOf(slide("new")) + document.slides))
        assertEquals(Storyboard.Index(2, 0), animatic.targetIndex, "the same slide has another number")
        assertEquals(StageCurtain.Blackout, controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()

        // Moving on still lifts it.
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        settle()
        assertEquals(StageCurtain.None, controller.curtain)
    }

    @Test
    fun aSwitchToAnotherDeckStillLiftsTheBlackout() = runComposeUiTest {
        showStageAndPresenter(slide("a"), slide("b"))
        goToSlide(1)
        runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
        settle()

        change(DeckDocument(id = "other", slides = listOf(slide("z"))))
        assertEquals(Storyboard.Index(0, 0), animatic.targetIndex)
        assertEquals(StageCurtain.None, controller.curtain)
    }

    @Test
    fun aReloadThatRenumbersTheSlideKeepsTheNotesScrolled() = runComposeUiTest {
        showStageAndPresenter(slide("a"), slide("b", notes = longNotes))
        goToSlide(1)
        val scrolled = scrollNotes()

        change(document.copy(slides = listOf(slide("new")) + document.slides))
        assertEquals("b", controller.currentNoteTarget()?.slideId)
        assertEquals(scrolled, notesScroll(), "the speaker keeps their place")
    }

    @Test
    fun theNotesOfAnotherDeckStartAtTheTop() = runComposeUiTest {
        showStageAndPresenter(slide("a", notes = longNotes))
        scrollNotes()

        change(DeckDocument(id = "other", slides = listOf(slide("z", notes = longNotes))))
        assertEquals("z", controller.currentNoteTarget()?.slideId)
        assertEquals(0f, notesScroll())
    }

    @Test
    fun theJumpDialogFollowsAReloadThatMovesSlides() = runComposeUiTest {
        val (apple, banana, cherry) = listOf("Apple", "Banana", "Cherry").map { slide(it.lowercase(), title = it) }
        showStageAndPresenter(apple, banana, cherry)
        runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()

        change(document.copy(slides = listOf(apple, cherry, banana)))
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("Cherry")
        settle()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        settle()

        assertEquals("cherry", controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun theJumpDialogFindsATitleByTheNumberInIt() = runComposeUiTest {
        showStageAndPresenter(slide("intro", title = "Intro"), slide("plan", title = "2026 roadmap"), slide("end", title = "Thanks"))
        runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("2026")
        settle()
        onNodeWithTag("ciacola-presenter-jump-option-2").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        settle()

        assertEquals("plan", controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun theJumpDialogFindsATitleByTheWordBeforeItsDot() = runComposeUiTest {
        showStageAndPresenter(slide("intro", title = "Intro"), slide("node", title = "node.js"), slide("end", title = "Thanks"))
        runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("node")
        settle()
        onNodeWithTag("ciacola-presenter-jump-option-2").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        settle()

        assertEquals("node", controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun theJumpDialogStartsAtTheCurrentSlide() = runComposeUiTest {
        showStageAndPresenter(slide("a"), slide("b", beats = 3), slide("c"))
        fun pressInTheJumpDialog(keys: List<Key>) {
            runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
            settle()
            onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { keys.forEach { pressKey(it) } }
            settle()
            assertFalse(controller.jumpDialogOpen, "Enter closes the dialog")
        }
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 2)) } }
        settle()

        pressInTheJumpDialog(listOf(Key.Enter))
        assertEquals(Storyboard.Index(1, 2), animatic.currentIndex, "Enter on the current slide keeps its Build Step")
        pressInTheJumpDialog(listOf(Key.DirectionDown, Key.DirectionUp, Key.Enter))
        assertEquals(Storyboard.Index(1, 2), animatic.currentIndex, "back on the current slide")
        pressInTheJumpDialog(listOf(Key.DirectionDown, Key.Enter))
        assertEquals(Storyboard.Index(2, 0), animatic.currentIndex, "the slide after the current one")
        pressInTheJumpDialog(listOf(Key.DirectionUp, Key.DirectionUp, Key.Enter))
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "two slides up")
    }

    @Test
    fun enterOnTheCancelButtonOfTheJumpDialogLeavesTheStageAlone() = runComposeUiTest {
        showStageAndPresenter(slide("a", beats = 2), slide("b"))
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 1)) } }
        settle()
        runOnIdle { controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()

        onNodeWithTag("ciacola-presenter-jump-cancel").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-cancel").performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse(controller.jumpDialogOpen, "Cancel closes the dialog")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the slide stays on its build")
    }

    @Test
    fun aSlideNumberStillComesBeforeATitleThatHoldsIt() {
        val entries = listOf(1 to "Intro", 2 to "3 rules", 3 to "Thanks")
        assertEquals(listOf(3 to "Thanks"), filterJumpEntries("3", entries))
        assertEquals(emptyList(), filterJumpEntries("99", entries))
    }

    @Test
    fun jumpToSlideIgnoresAccentsInTheQueryAndTheTitle() {
        val entries = listOf(1 to "Perché Compose", 2 to "Perche\u0301 no", 3 to "Perche si", 4 to "Altro")
        for (query in listOf("perche", "perché", "perche\u0301", "PERCHÉ")) {
            assertEquals(listOf(1, 2, 3), filterJumpEntries(query, entries).map { it.first }, "query '$query'")
        }
    }

    @Test
    fun savingNotesThatWereNotEditedKeepsANewerNote() = runComposeUiTest {
        showStageAndPresenter(slide("a", notes = "Old"))
        runOnIdle { assertTrue(controller.beginEditingNotes()) }
        settle()

        change(document.copy(slides = listOf(slide("a", notes = "New"))))
        assertTrue(controller.isEditingNotes, "the editor stays open")
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        settle()
        assertFalse(controller.isEditingNotes)
        assertEquals(emptyList(), savedNotes, "the old text is not written over the new note")

        runOnIdle { controller.beginEditingNotes() }
        settle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement("Newer")
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        settle()
        assertEquals(listOf<String?>("Newer"), savedNotes)
    }

    @Test
    fun otherLineBreaksInTheNotesAreSavedAsLineFeeds() = runComposeUiTest {
        showStageAndPresenter(slide("a", notes = "Old"))
        runOnIdle { assertTrue(controller.beginEditingNotes()) }
        settle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement("one\r\ntwo\rthree")
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        settle()
        assertEquals(listOf<String?>("one\ntwo\nthree"), savedNotes)
    }
}
