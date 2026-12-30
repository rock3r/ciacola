package dev.sebastiano.ciacola.presenter

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import dev.bnorm.storyboard.SceneEnterTransition
import dev.bnorm.storyboard.SceneExitTransition
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.document.rememberDocumentAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class PresenterReloadAndCloseTest {

    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private fun slide(
        id: String,
        title: String = "Title $id",
        beats: List<BeatSpec> = listOf(BeatSpec()),
    ): SlideSpec = SlideSpec(id = id, title = title, beats = beats)

    private fun deck(
        id: String = "deck",
        slides: List<SlideSpec>,
    ): DeckDocument = DeckDocument(id = id, title = "Deck $id", slides = slides)

    private fun longNotes(prefix: String = "Line"): String =
        (1..200).joinToString("\n") { "$prefix $it" }

    private fun storyboardFor(doc: DeckDocument, transitionDurationMs: Int): Storyboard =
        Storyboard.build(title = doc.title) {
            for (slide in doc.slides.filterNot { it.skipped }) {
                val enter = if (transitionDurationMs > 0) {
                    SceneEnterTransition { fadeIn(tween(transitionDurationMs, easing = LinearEasing)) }
                } else {
                    SceneEnterTransition.None
                }
                val exit = if (transitionDurationMs > 0) {
                    SceneExitTransition { fadeOut(tween(transitionDurationMs, easing = LinearEasing)) }
                } else {
                    SceneExitTransition.None
                }
                scene(
                    frames = slide.beats.indices.toList(),
                    enterTransition = enter,
                    exitTransition = exit,
                ) {
                    if (transitionDurationMs > 0) {
                        val progress by transition.animateFloat(
                            transitionSpec = { tween(transitionDurationMs, easing = LinearEasing) },
                            label = "progress",
                        ) { frame ->
                            when (frame) {
                                is Frame.Value -> frame.value.toFloat()
                                is Frame.Start -> -1f
                                is Frame.End -> slide.beats.size.toFloat()
                            }
                        }
                        if (progress >= -2f) {
                            Box(Modifier.fillMaxSize())
                        }
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

    private fun speakerNotesFor(doc: DeckDocument): DeckSpeakerNotes = buildDeckSpeakerNotes {
        doc.slides.filterNot { it.skipped }.forEachIndexed { index, slide ->
            scene(index, slide.title ?: "Title ${slide.id}") {
                slide.beats.forEachIndexed { beatIndex, beat ->
                    beat.notes?.let { beat(beatIndex, it) }
                }
            }
        }
    }

    private class Harness(initialDoc: DeckDocument) {
        var document by mutableStateOf(initialDoc)
        val savedNotes = mutableListOf<String?>()
        val savedOn = mutableListOf<String>()
        lateinit var animatic: Animatic
        lateinit var window: PresenterWindow
        lateinit var controller: PresenterController
        lateinit var scope: CoroutineScope
    }

    private fun ComposeUiTest.showDeck(
        initialDoc: DeckDocument,
        transitionDurationMs: Int = 0,
    ): Harness {
        val harness = Harness(initialDoc)
        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                CiacolaJewelTheme(isDark = true) {
                    harness.scope = rememberCoroutineScope()
                    val current = harness.document
                    val storyboard = remember(current, transitionDurationMs) {
                        storyboardFor(current, transitionDurationMs)
                    }
                    val animatic = rememberDocumentAnimatic(storyboard, current)
                    harness.animatic = animatic
                    val window = rememberPresenterWindow(
                        animatic = animatic,
                        speakerNotesProvider = { speakerNotesFor(current) },
                        documentProvider = { current },
                        onSaveSpeakerNote = { slideId, _, note ->
                            harness.savedOn.add(slideId)
                            harness.savedNotes.add(note)
                            true
                        },
                        displayRouter = noScreens,
                    )
                    harness.window = window
                    harness.controller = window.controller
                    Column {
                        Box(Modifier.size(320.dp, 180.dp)) {
                            window.decorator.decorate {
                                Easel(animatic)
                            }
                        }
                        Box(Modifier.size(1_000.dp, 560.dp)) {
                            StudioPopupShortcutRoot {
                                if (window.visible) window.Content()
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { harness.window.visible = true }
        waitForIdle()
        return harness
    }

    private fun ComposeUiTest.jumpTo(harness: Harness, index: Storyboard.Index) {
        runOnIdle {
            harness.scope.launch { harness.animatic.jumpTo(index) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.parkBeforeLeavingFirstSlide(harness: Harness) {
        val end = harness.animatic.stateDescriptors.first { it.sceneIndex == 0 && it.isBoundaryEnd }.stateIndex
        runOnIdle {
            harness.scope.launch { harness.animatic.seekToSegment(end, 0f) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.notesScrollOffset(): Float =
        onNodeWithTag("ciacola-presenter-notes-content")
            .fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
            .value()

    @Test
    fun stepStartedInPresenterWindowFinishesAfterClosingIt() = runComposeUiTest {
        val harness = showDeck(
            deck(slides = listOf(slide("a", beats = List(3) { BeatSpec() }))),
            transitionDurationMs = SLOW_TRANSITION_MS,
        )

        mainClock.autoAdvance = false
        try {
            onNodeWithTag("ciacola-presenter-next-beat").performClick()
            repeat(3) { mainClock.advanceTimeByFrame() }
            assertEquals(Storyboard.Index(0, 0), harness.animatic.currentIndex)
            assertEquals(Storyboard.Index(0, 1), harness.animatic.targetIndex)

            runOnIdle { harness.window.visible = false }
            mainClock.advanceTimeByFrame()
            assertEquals(Storyboard.Index(0, 0), harness.animatic.currentIndex)
            mainClock.advanceTimeBy(SLOW_TRANSITION_MS + 200L)
        } finally {
            mainClock.autoAdvance = true
        }
        waitForIdle()

        assertEquals(Storyboard.Index(0, 1), harness.animatic.currentIndex)
        assertFalse(harness.controller.isTransitioning)
    }

    @Test
    fun closingPresenterWindowClosesItsJumpDialog() = runComposeUiTest {
        val harness = showDeck(deck(slides = listOf(slide("a"), slide("b"))))

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()

        runOnIdle { harness.window.visible = false }
        waitForIdle()
        assertFalse(harness.controller.jumpDialogOpen)
        assertTrue(harness.controller.isShowModeActive())

        runOnIdle { harness.window.visible = true }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()
    }

    @Test
    fun reloadRenumberingCurrentSlideKeepsBlackout() = runComposeUiTest {
        val harness = showDeck(deck(slides = listOf(slide("a"), slide("b"), slide("c"))))
        jumpTo(harness, Storyboard.Index(1, 0))

        runOnIdle { harness.controller.toggleCurtain(StageCurtain.Blackout) }
        waitForIdle()
        assertEquals(StageCurtain.Blackout, harness.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()

        runOnIdle {
            harness.document = deck(slides = listOf(slide("new"), slide("a"), slide("b"), slide("c")))
        }
        waitForIdle()
        assertEquals(Storyboard.Index(2, 0), harness.animatic.targetIndex)
        assertEquals(StageCurtain.Blackout, harness.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()

        runOnIdle { harness.controller.step(harness.scope, AdvanceDirection.Forward) }
        waitForIdle()
        assertEquals(StageCurtain.None, harness.controller.curtain)
    }

    @Test
    fun switchingToAnotherDeckLiftsBlackout() = runComposeUiTest {
        val harness = showDeck(deck(id = "deck", slides = listOf(slide("a"), slide("b"))))
        jumpTo(harness, Storyboard.Index(1, 0))

        runOnIdle { harness.controller.toggleCurtain(StageCurtain.Blackout) }
        waitForIdle()
        assertEquals(StageCurtain.Blackout, harness.controller.curtain)

        runOnIdle {
            harness.document = deck(id = "other", slides = listOf(slide("z")))
        }
        waitForIdle()
        assertEquals(Storyboard.Index(0, 0), harness.animatic.targetIndex)
        assertEquals(StageCurtain.None, harness.controller.curtain)
    }

    @Test
    fun reloadRenumberingCurrentSlideKeepsNotesScrolled() = runComposeUiTest {
        val notes = longNotes()
        val harness = showDeck(
            deck(
                id = "deck",
                slides = listOf(
                    slide("a"),
                    slide("b", beats = listOf(BeatSpec(notes = notes))),
                ),
            ),
        )
        jumpTo(harness, Storyboard.Index(1, 0))

        onNodeWithTag("ciacola-presenter-notes-content")
            .performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, 400f) }
        waitForIdle()
        val scrolledOffset = notesScrollOffset()
        assertTrue(scrolledOffset > 0f, "Expected positive scroll offset, got $scrolledOffset")

        runOnIdle {
            harness.document = deck(
                id = "deck",
                slides = listOf(
                    slide("new"),
                    slide("a"),
                    slide("b", beats = listOf(BeatSpec(notes = notes))),
                ),
            )
        }
        waitForIdle()

        assertEquals("b", harness.controller.currentNoteTarget()?.slideId)
        assertEquals(scrolledOffset, notesScrollOffset())
    }

    @Test
    fun notesOfAnotherDeckStartAtTop() = runComposeUiTest {
        val notes = longNotes()
        val harness = showDeck(
            deck(id = "deck", slides = listOf(slide("a", beats = listOf(BeatSpec(notes = notes))))),
        )

        onNodeWithTag("ciacola-presenter-notes-content")
            .performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, 400f) }
        waitForIdle()
        assertTrue(notesScrollOffset() > 0f)

        runOnIdle {
            harness.document = deck(id = "other", slides = listOf(slide("z", beats = listOf(BeatSpec(notes = notes)))))
        }
        waitForIdle()

        assertEquals("z", harness.controller.currentNoteTarget()?.slideId)
        assertEquals(0f, notesScrollOffset())
    }

    @Test
    fun jumpDialogFollowsReloadThatMovesSlides() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("apple", title = "Apple"),
                    slide("banana", title = "Banana"),
                    slide("cherry", title = "Cherry"),
                ),
            ),
        )

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        runOnIdle {
            harness.document = deck(
                slides = listOf(
                    slide("apple", title = "Apple"),
                    slide("cherry", title = "Cherry"),
                    slide("banana", title = "Banana"),
                ),
            )
        }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("Cherry")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        waitForIdle()

        assertEquals("cherry", harness.controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun jumpDialogFindsTitleByNumberInIt() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("intro", title = "Intro"),
                    slide("plan", title = "2026 roadmap"),
                    slide("thanks", title = "Thanks"),
                ),
            ),
        )

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("2026")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-option-2").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        waitForIdle()

        assertEquals("plan", harness.controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun jumpDialogFindsTitleByWordBeforeDot() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("intro", title = "Intro"),
                    slide("node", title = "node.js"),
                    slide("thanks", title = "Thanks"),
                ),
            ),
        )

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("node")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-option-2").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-confirm").performClick()
        waitForIdle()

        assertEquals("node", harness.controller.currentNoteTarget()?.slideId)
    }

    @Test
    fun jumpDialogStartsAtCurrentSlide() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a"),
                    slide("b", beats = List(3) { BeatSpec() }),
                    slide("c"),
                ),
            ),
        )
        jumpTo(harness, Storyboard.Index(1, 2))

        // Enter on the current slide keeps its build step and closes the dialog.
        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertFalse(harness.controller.jumpDialogOpen)
        assertEquals(Storyboard.Index(1, 2), harness.animatic.currentIndex)

        // Down, Up, Enter stays on (1, 2).
        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionUp)
            pressKey(Key.Enter)
        }
        waitForIdle()
        assertEquals(Storyboard.Index(1, 2), harness.animatic.currentIndex)

        // Down, Enter moves to (2, 0).
        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.Enter)
        }
        waitForIdle()
        assertEquals(Storyboard.Index(2, 0), harness.animatic.currentIndex)

        // From (1, 2), Up, Up, Enter moves to (0, 0).
        jumpTo(harness, Storyboard.Index(1, 2))
        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionUp)
            pressKey(Key.Enter)
        }
        waitForIdle()
        assertEquals(Storyboard.Index(0, 0), harness.animatic.currentIndex)
    }

    @Test
    fun enterOnCancelButtonOfJumpDialogLeavesStageAlone() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a", beats = List(2) { BeatSpec() }),
                    slide("b"),
                ),
            ),
        )
        jumpTo(harness, Storyboard.Index(0, 1))

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-cancel").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-cancel").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertFalse(harness.controller.jumpDialogOpen)
        assertEquals(Storyboard.Index(0, 1), harness.animatic.currentIndex)
    }

    @Test
    fun aSlideNumberStillComesBeforeATitleThatHoldsIt() {
        val entries = listOf(1 to "Intro", 2 to "3 rules", 3 to "Thanks")
        assertEquals(listOf(3 to "Thanks"), filterJumpEntries("3", entries))
        assertEquals(emptyList(), filterJumpEntries("99", entries))
    }

    @Test
    fun jumpToSlideIgnoresAccentsInTheQueryAndTheTitle() {
        val entries = listOf(
            1 to "Perché Compose",
            2 to "Perche\u0301 no",
            3 to "Perche si",
            4 to "Altro",
        )
        for (query in listOf("perche", "perché", "perche\u0301", "PERCHÉ")) {
            assertEquals(listOf(1, 2, 3), filterJumpEntries(query, entries).map { it.first }, "query=$query")
        }
    }

    @Test
    fun savingUneditedNotesKeepsANewerNoteFromReload() = runComposeUiTest {
        val harness = showDeck(deck(slides = listOf(slide("a", beats = listOf(BeatSpec(notes = "Old"))))))

        assertTrue(runOnIdle { harness.controller.beginEditingNotes() })
        waitForIdle()

        runOnIdle {
            harness.document = deck(slides = listOf(slide("a", beats = listOf(BeatSpec(notes = "New")))))
        }
        waitForIdle()
        assertTrue(harness.controller.isEditingNotes)

        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        waitForIdle()
        assertFalse(harness.controller.isEditingNotes)
        assertTrue(harness.savedNotes.isEmpty())

        assertTrue(runOnIdle { harness.controller.beginEditingNotes() })
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement("Newer")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        waitForIdle()
        assertEquals(listOf<String?>("Newer"), harness.savedNotes)
    }

    @Test
    fun otherLineBreaksInNotesAreSavedAsLf() = runComposeUiTest {
        val harness = showDeck(deck(slides = listOf(slide("a", beats = listOf(BeatSpec(notes = "Old"))))))

        assertTrue(runOnIdle { harness.controller.beginEditingNotes() })
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement("one\r\ntwo\rthree")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        waitForIdle()

        assertEquals(listOf<String?>("one\ntwo\nthree"), harness.savedNotes)
    }

    @Test
    fun stageParkedBeforeTransitionShowsAndSavesNotesOfItsSlide() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a", beats = List(2) { BeatSpec() }),
                    slide("b", beats = List(2) { BeatSpec() }),
                ),
            ),
        )
        parkBeforeLeavingFirstSlide(harness)

        assertEquals(0, harness.animatic.presentedStageIndex().sceneIndex)
        assertEquals(Storyboard.Index(1, 0), harness.animatic.targetIndex)
        assertEquals(Storyboard.Index(0, 1), harness.controller.currentIndex)
        assertEquals("Title a", harness.controller.currentSlideTitle())
        assertEquals("Title a", harness.controller.resolvedCurrentNotes().sceneTitle)
        assertEquals("a", harness.controller.currentNoteTarget()?.slideId)
        assertEquals(Storyboard.Index(1, 0), harness.controller.nextPreviewIndex)
        assertFalse(harness.controller.isTransitioning)

        assertTrue(runOnIdle { harness.controller.beginEditingNotes() })
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-input").performTextReplacement("Typed")
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-save").performClick()
        waitForIdle()

        assertEquals(listOf<String?>("Typed"), harness.savedNotes)
        assertEquals(listOf("a"), harness.savedOn)
    }

    @Test
    fun nextIsEnabledBeforeLastSlideWhileStageParkedBeforeIt() = runComposeUiTest {
        val harness = showDeck(deck(slides = listOf(slide("a"), slide("b"))))
        parkBeforeLeavingFirstSlide(harness)

        assertTrue(harness.controller.canStepForward)
        assertFalse(harness.controller.canStepBackward)

        onNodeWithTag("ciacola-presenter-next-beat").performClick()
        waitForIdle()

        assertEquals(Storyboard.Index(1, 0), harness.animatic.currentIndex)
        assertFalse(harness.controller.canStepForward)
    }

    @Test
    fun notesChangeAtPressOfNext() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a", beats = List(2) { BeatSpec() }),
                    slide("b", beats = List(2) { BeatSpec() }),
                ),
            ),
            transitionDurationMs = SLOW_TRANSITION_MS,
        )
        jumpTo(harness, Storyboard.Index(0, 1))

        mainClock.autoAdvance = false
        try {
            runOnIdle {
                harness.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    harness.animatic.advance(AdvanceDirection.Forward)
                }
            }
            assertEquals(Storyboard.Index(1, 0), harness.controller.currentIndex)
            assertEquals("b", harness.controller.currentNoteTarget()?.slideId)

            var frames = 0
            while (harness.animatic.currentIndex != Storyboard.Index(1, 0) && frames < MAX_TRANSITION_FRAMES) {
                mainClock.advanceTimeByFrame()
                frames++
                assertEquals(
                    Storyboard.Index(1, 0),
                    harness.controller.currentIndex,
                    "Notes index regressed on frame $frames",
                )
            }
            assertEquals(Storyboard.Index(1, 0), harness.animatic.currentIndex)
        } finally {
            mainClock.autoAdvance = true
        }
        waitForIdle()
        assertFalse(harness.controller.isTransitioning)
    }

    @Test
    fun notesChangeAtPressOfNextFromParkedStage() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a", beats = List(2) { BeatSpec() }),
                    slide("b", beats = List(2) { BeatSpec() }),
                ),
            ),
            transitionDurationMs = SLOW_TRANSITION_MS,
        )
        parkBeforeLeavingFirstSlide(harness)
        assertEquals("a", harness.controller.currentNoteTarget()?.slideId)

        mainClock.autoAdvance = false
        try {
            runOnIdle {
                harness.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    harness.animatic.advance(AdvanceDirection.Forward)
                }
            }
            assertEquals(Storyboard.Index(1, 0), harness.controller.currentIndex)
            assertEquals("b", harness.controller.currentNoteTarget()?.slideId)

            var frames = 0
            while (harness.animatic.currentIndex != Storyboard.Index(1, 0) && frames < MAX_TRANSITION_FRAMES) {
                mainClock.advanceTimeByFrame()
                frames++
                assertEquals(
                    Storyboard.Index(1, 0),
                    harness.controller.currentIndex,
                    "Notes index regressed on frame $frames",
                )
            }
            assertEquals(Storyboard.Index(1, 0), harness.animatic.currentIndex)
        } finally {
            mainClock.autoAdvance = true
        }
        waitForIdle()
        assertFalse(harness.controller.isTransitioning)
    }

    @Test
    fun nextCardShowsSlideAfterBridgeStageWentBackTo() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a"),
                    slide("b", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 0))),
                    slide("c"),
                    slide("d"),
                ),
            ),
        )
        jumpTo(harness, Storyboard.Index(2, 0))

        runOnIdle {
            harness.scope.launch { harness.animatic.advance(AdvanceDirection.Backward) }
        }
        waitForIdle()

        assertEquals(Storyboard.Index(1, 1), harness.animatic.currentIndex)
        assertEquals(Storyboard.Index(2, 0), harness.controller.nextPreviewIndex)
        assertTrue("#3" in harness.controller.nextStepLabel(), "Expected #3 in '${harness.controller.nextStepLabel()}'")

        onNodeWithTag("ciacola-presenter-next-beat").performClick()
        waitForIdle()
        assertEquals(Storyboard.Index(2, 0), harness.animatic.currentIndex)
    }

    @Test
    fun nextCardLooksPastSlideThatBridgeMovesOnTo() = runComposeUiTest {
        val harness = showDeck(
            deck(
                slides = listOf(
                    slide("a"),
                    slide("b", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 0))),
                    slide("c"),
                    slide("d"),
                ),
            ),
            transitionDurationMs = SLOW_TRANSITION_MS,
        )
        jumpTo(harness, Storyboard.Index(1, 0))

        mainClock.autoAdvance = false
        try {
            runOnIdle {
                harness.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    harness.animatic.advance(AdvanceDirection.Forward)
                }
            }
            repeat(3) { mainClock.advanceTimeByFrame() }

            assertEquals(Storyboard.Index(1, 0), harness.animatic.currentIndex)
            assertEquals(Storyboard.Index(3, 0), harness.controller.nextPreviewIndex)
        } finally {
            mainClock.autoAdvance = true
        }
        waitForIdle()
    }

    private companion object {
        const val SLOW_TRANSITION_MS = 240
        const val MAX_TRANSITION_FRAMES = 120
    }
}
