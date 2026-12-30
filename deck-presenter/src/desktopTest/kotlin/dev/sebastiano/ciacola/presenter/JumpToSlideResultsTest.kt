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
import androidx.compose.ui.test.assertIsDisplayed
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

@OptIn(ExperimentalTestApi::class)
class JumpToSlideResultsTest {

    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private fun deckOf(titles: List<String>): DeckDocument = DeckDocument(
        id = "jump-results",
        title = "Jump Results",
        slides = titles.map { title ->
            SlideSpec(
                id = title.lowercase(),
                title = title,
                beats = listOf(BeatSpec()),
            )
        },
    )

    private fun storyboardFor(doc: DeckDocument): Storyboard = Storyboard.build(title = doc.title) {
        for (slide in doc.slides.filterNot { it.skipped }) {
            scene(frames = slide.beats.indices.toList()) {
                Box(Modifier.fillMaxSize())
            }
        }
    }

    private fun speakerNotesFor(doc: DeckDocument): DeckSpeakerNotes = buildDeckSpeakerNotes {
        doc.slides.filterNot { it.skipped }.forEachIndexed { index, slide ->
            scene(index, slide.title.orEmpty()) {
                slide.beats.forEachIndexed { beatIndex, beat ->
                    beat.notes?.let { beat(beatIndex, it) }
                }
            }
        }
    }

    private class Harness(initialDoc: DeckDocument) {
        var document by mutableStateOf(initialDoc)
        lateinit var animatic: Animatic
        lateinit var window: PresenterWindow
        lateinit var controller: PresenterController
    }

    private fun ComposeUiTest.showPresenter(initialTitles: List<String>): Harness {
        val harness = Harness(deckOf(initialTitles))
        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                CiacolaJewelTheme(isDark = true) {
                    val current = harness.document
                    val storyboard = remember(current) { storyboardFor(current) }
                    val animatic = rememberDocumentAnimatic(storyboard, current)
                    harness.animatic = animatic
                    val window = rememberPresenterWindow(
                        animatic = animatic,
                        speakerNotesProvider = { speakerNotesFor(current) },
                        documentProvider = { current },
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

    @Test
    fun aPickedSlideStaysPickedWhenAnotherProgramInsertsASlideBeforeIt() = runComposeUiTest {
        val harness = showPresenter(listOf("Apple", "Banana", "Cherry", "Date"))

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()

        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionDown)
        }
        waitForIdle()

        runOnIdle {
            harness.document = deckOf(listOf("Apple", "New", "Banana", "Cherry", "Date"))
        }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(Storyboard.Index(3, 0), harness.animatic.currentIndex)
    }

    @Test
    fun enterRightAfterAChangeOfTheTextUsesTheNewText() = runComposeUiTest {
        val harness = showPresenter(listOf("Start", "Cedar", "Cherry"))

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("ch")
        waitForIdle()

        // Send Backspace and Enter in the same frame so Enter reads the updated field text immediately.
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.Backspace)
            pressKey(Key.Enter)
        }
        waitForIdle()
        assertEquals(Storyboard.Index(1, 0), harness.animatic.currentIndex)
    }

    @Test
    fun tabGoesFromTheFieldToTheButtons() = runComposeUiTest {
        val harness = showPresenter(listOf("Apple", "Banana", "Cherry"))

        runOnIdle { harness.controller.openJumpDialog(JumpDialogHost.Presenter) }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-cancel").assertIsFocused()
    }
}
