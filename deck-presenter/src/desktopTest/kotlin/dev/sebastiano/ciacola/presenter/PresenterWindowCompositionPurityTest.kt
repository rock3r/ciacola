package dev.sebastiano.ciacola.presenter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.theme.DeckThemePreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The Presenter controller and window take their arguments once each frame is applied, never while
 * composing (#228). Each test reads a field in the same composition, right after the call that used
 * to set it there: it must still hold the value from before.
 */
@OptIn(ExperimentalTestApi::class)
class PresenterWindowCompositionPurityTest {

    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private fun deck(title: String) = Storyboard.build(title = title) { scene(frames = listOf(0)) {} }

    @Test
    fun theControllerAndWindowTakeTheirArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        var deckTitle by mutableStateOf("First")
        var preset by mutableStateOf(DeckThemePreset.StageDark)
        val animaticWhileComposing = mutableListOf<String>()
        val presetWhileComposing = mutableListOf<DeckThemePreset>()
        lateinit var window: PresenterWindow
        lateinit var latest: Animatic
        setContent {
            val title = deckTitle
            val board = remember(title) { deck(title) }
            val animatic = rememberAnimatic(storyboard = { board })
            latest = animatic
            val current = preset
            window = rememberPresenterWindow(
                animatic = animatic,
                currentPresetProvider = { current },
                displayRouter = noScreens,
            )
            Snapshot.withoutReadObservation {
                animaticWhileComposing += window.controller.animatic.storyboard.title
                presetWhileComposing += window.currentPresetProvider()
            }
        }
        waitForIdle()
        runOnIdle {
            deckTitle = "Second"
            preset = DeckThemePreset.KeynoteLight
        }
        waitForIdle()

        assertEquals(listOf("First", "First"), animaticWhileComposing.take(2), "the deck changes after the frame is applied")
        assertEquals(
            listOf(DeckThemePreset.StageDark, DeckThemePreset.StageDark),
            presetWhileComposing.take(2),
            "the window changes after the frame is applied",
        )
        assertSame(latest, window.controller.animatic)
        assertEquals(DeckThemePreset.KeynoteLight, window.currentPresetProvider())
    }

    @Test
    fun theScreenMemoryIsThereFromTheFirstFrame() = runComposeUiTest {
        val memory = InMemoryPresentScreenMemory()
        lateinit var window: PresenterWindow
        setContent {
            val board = remember { deck("Deck") }
            window = rememberPresenterWindow(
                animatic = rememberAnimatic(storyboard = { board }),
                displayRouter = noScreens,
                presentScreenMemory = memory,
            )
        }
        waitForIdle()

        assertSame(memory, window.controller.presentScreenMemory)
    }
}
