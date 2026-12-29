package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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

/** Enter in the Jump to Slide dialog opens the slide that the speaker picked. */
@OptIn(ExperimentalTestApi::class)
class JumpToSlideResultsTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private var document by mutableStateOf(DeckDocument(id = "deck"))
    private lateinit var window: PresenterWindow
    private lateinit var animatic: Animatic

    private fun deckOf(vararg titles: String) =
        DeckDocument(id = "deck", slides = titles.map { SlideSpec(id = it, title = it, beats = listOf(BeatSpec())) })

    private fun ComposeUiTest.openDialog(deck: DeckDocument) {
        document = deck
        setContent {
            val current = document
            val storyboard = remember(current) {
                Storyboard.build(title = "Deck") {
                    repeat(current.slides.size) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
                }
            }
            animatic = rememberDocumentAnimatic(storyboard, current)
            window = rememberPresenterWindow(
                animatic = animatic,
                speakerNotesProvider = {
                    buildDeckSpeakerNotes {
                        current.slides.forEachIndexed { index, slide -> scene(index, slide.title.orEmpty()) { beat(0, "") } }
                    }
                },
                documentProvider = { current },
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
        runOnIdle { window.controller.openJumpDialog(JumpDialogHost.Presenter) }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
    }

    private fun ComposeUiTest.input() = onNodeWithTag("ciacola-presenter-jump-input")

    @Test
    fun aPickedSlideStaysPickedWhenAnotherProgramInsertsASlideBeforeIt() = runComposeUiTest {
        openDialog(deckOf("Apple", "Banana", "Cherry", "Date"))
        input().performKeyInput { repeat(2) { pressKey(Key.DirectionDown) } }
        settle()
        runOnIdle { document = deckOf("Apple", "New", "Banana", "Cherry", "Date") }
        settle()
        input().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertEquals(Storyboard.Index(3, 0), animatic.currentIndex, "Cherry, which is slide 4 now")
    }

    /** Both keys arrive in one frame, so the dialog still shows the results of the longer text. */
    @Test
    fun enterRightAfterAChangeOfTheTextUsesTheNewText() = runComposeUiTest {
        openDialog(deckOf("Start", "Cedar", "Cherry"))
        input().performTextReplacement("ch")
        settle()
        input().performKeyInput {
            keyDown(Key.Backspace)
            keyUp(Key.Backspace)
            keyDown(Key.Enter)
            keyUp(Key.Enter)
        }
        settle()
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex, "Cedar is the first result of \"c\"")
    }

    @Test
    fun tabGoesFromTheFieldToTheButtons() = runComposeUiTest {
        openDialog(deckOf("Apple", "Banana", "Cherry"))
        input().performKeyInput { pressKey(Key.Tab) }
        settle()
        onNodeWithTag("ciacola-presenter-jump-cancel").assertIsFocused()
    }
}
