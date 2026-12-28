package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Presenter window's Current and Next previews show live slides, but do not let the speaker use them. */
@OptIn(ExperimentalTestApi::class)
class PresenterPreviewInputTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private var slideClicks = 0
    private lateinit var animatic: Animatic

    /** Two slides, each filled by one live control. */
    private fun ComposeUiTest.showPresenter() {
        val deck = Storyboard.build(title = "Deck") {
            repeat(2) { index ->
                scene(frames = listOf(0)) {
                    Box(Modifier.fillMaxSize().testTag("slide-control-$index").clickable { slideClicks++ })
                }
            }
        }
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val window = rememberPresenterWindow(animatic = animatic, displayRouter = noScreens)
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_120.dp, 680.dp)) {
                    StudioPopupShortcutRoot { window.Content() }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.focusedTags(): List<String?> =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { it.config.getOrNull(SemanticsProperties.TestTag) }

    @Test
    fun aClickOnTheCurrentPreviewDoesNotReachTheSlide() = runComposeUiTest {
        showPresenter()
        onNodeWithTag("ciacola-presenter-current-preview").performClick()
        waitForIdle()
        assertEquals(0, slideClicks)
    }

    @Test
    fun aClickOnTheNextPreviewStillStepsForward() = runComposeUiTest {
        showPresenter()
        val before = animatic.currentIndex
        onNodeWithTag("ciacola-presenter-next-preview").performClick()
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
        assertTrue(animatic.currentIndex > before)
        assertEquals(0, slideClicks)
    }

    @Test
    fun tabPassesOverTheControlsOfThePreviewedSlides() = runComposeUiTest {
        showPresenter()
        val visited = mutableSetOf<String?>()
        repeat(40) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            visited += focusedTags()
        }
        assertTrue(visited.size > 2, "Tab still walks through the window's own controls: $visited")
        assertFalse(visited.any { it.orEmpty().startsWith("slide-control") }, "Tab stopped on a slide control: $visited")
    }
}
