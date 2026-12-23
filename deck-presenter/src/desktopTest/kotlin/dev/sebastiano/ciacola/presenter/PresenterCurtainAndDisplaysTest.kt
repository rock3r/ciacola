package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What lifts a blackout, and where the slides go when the screens changed after a menu listed them. */
@OptIn(ExperimentalTestApi::class)
class PresenterCurtainAndDisplaysTest {
    private class Screens(var connected: List<DisplayScreenInfo>) : DisplayRoutingAdapter {
        val slidesSentTo = mutableListOf<Rectangle>()

        override fun screens(): List<DisplayScreenInfo> = connected
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = slidesSentTo.add(screen.bounds)
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private val laptop = DisplayScreenInfo("laptop", "Display 1", Rectangle(0, 0, 1512, 982), isPrimary = true)
    private val projector = DisplayScreenInfo("projector", "Display 2", Rectangle(1512, 0, 1920, 1080), isPrimary = false)

    private var typing by mutableStateOf(false)
    private var studioOpen by mutableStateOf(false)

    private fun ComposeUiTest.showStage(screens: Screens = Screens(emptyList())): PresenterController {
        lateinit var window: PresenterWindow
        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                val board = remember { Storyboard.build(title = "Deck") { repeat(3) { scene(frames = listOf(0)) {} } } }
                window = rememberPresenterWindow(
                    animatic = rememberAnimatic(storyboard = { board }),
                    isStudioOpenProvider = { studioOpen },
                    isExternalTextInputActiveProvider = { typing },
                    displayRouter = screens,
                )
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) { window.decorator.decorate {} }
                }
            }
        }
        waitForIdle()
        return window.controller
    }

    private fun ComposeUiTest.assertBlackout(controller: PresenterController, message: String) {
        waitForIdle()
        assertEquals(StageCurtain.Blackout, controller.curtain, message)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()
    }

    @Test
    fun theBlackoutStaysWhileTheSpeakerPicksASlideToJumpTo() = runComposeUiTest {
        val controller = showStage()
        for (host in JumpDialogHost.entries) {
            runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
            assertBlackout(controller, "the blackout is on")
            runOnIdle { controller.openJumpDialog(host) }
            assertBlackout(controller, "opening the jump dialog in the $host window keeps the blackout")
            runOnIdle { controller.closeJumpDialog() }
            assertBlackout(controller, "cancelling the jump keeps the blackout")
            runOnIdle { controller.clearCurtain() }
            waitForIdle()
        }
    }

    @Test
    fun theBlackoutStaysAndWorksWhileTheSpeakerTypes() = runComposeUiTest {
        val controller = showStage()
        runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
        assertBlackout(controller, "the blackout is on")
        runOnIdle { typing = true }
        assertBlackout(controller, "editing the notes keeps the blackout")

        // The Presenter window's Blackout button works while its notes editor has the keyboard.
        runOnIdle { controller.clearCurtain() }
        waitForIdle()
        onNodeWithTag("ciacola-stage-curtain").assertDoesNotExist()
        runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
        assertBlackout(controller, "the button blanks the stage while typing")
        assertFalse(controller.isShowModeActive(), "single-key commands stay off while typing")
    }

    @Test
    fun openingStudioStillLiftsTheBlackout() = runComposeUiTest {
        val controller = showStage()
        runOnIdle { controller.toggleCurtain(StageCurtain.Blackout) }
        assertBlackout(controller, "the blackout is on")
        runOnIdle { studioOpen = true }
        waitForIdle()
        assertEquals(StageCurtain.None, controller.curtain)
    }

    @Test
    fun theSlidesNeverGoToAScreenThatWasUnplugged() = runComposeUiTest {
        val screens = Screens(listOf(laptop, projector))
        val controller = showStage(screens)
        runOnIdle {
            val listed = controller.availableDisplays[1]
            screens.connected = listOf(laptop)

            assertFalse(controller.presentOnDisplay(listed))
            assertEquals(emptyList(), screens.slidesSentTo)
            assertEquals(listOf(laptop), controller.availableDisplays, "the menu follows")
        }
    }

    @Test
    fun theSlidesGoToWhereTheScreenIsNow() = runComposeUiTest {
        val screens = Screens(listOf(laptop, projector))
        val controller = showStage(screens)
        runOnIdle {
            val listed = controller.availableDisplays[1]
            val moved = Rectangle(-1280, 0, 1280, 720)
            screens.connected = listOf(laptop, projector.copy(bounds = moved))

            assertTrue(controller.presentOnDisplay(listed))
            assertEquals(listOf(moved), screens.slidesSentTo)
        }
    }
}
