package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.studio.PrimaryModifierKey
import dev.sebastiano.ciacola.studio.shortcutTestHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A held curtain or timer key acts once per press, on the stage and in the Presenter window. Each
 * hold sends an even number of key-downs, so a key that toggles on every repeat ends where it started.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class HeldPresenterKeysTest {

    private fun withPresenterKeys(block: ComposeUiTest.(PresenterController) -> Unit) = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var controller: PresenterController
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val window = rememberPresenterWindow(animatic = animatic)
            val scope = rememberCoroutineScope()
            controller = window.controller
            Column {
                Box(Modifier.shortcutTestHost().then(window.stageShortcutBindings).size(40.dp).testTag(STAGE).focusable())
                Box(
                    Modifier.shortcutTestHost()
                        .presenterDashboardShortcutBindings(window.controller, scope, dashboardFocused = true)
                        .size(40.dp).testTag(DASHBOARD).focusable(),
                )
            }
        }
        waitForIdle()
        block(controller)
    }

    private fun ComposeUiTest.send(tag: String, key: Key, type: KeyEventType, primary: Boolean = false) {
        val mac = PrimaryModifierKey == Key.MetaLeft
        onNodeWithTag(tag).performKeyPress(KeyEvent(key, type, isMetaPressed = primary && mac, isCtrlPressed = primary && !mac))
        waitForIdle()
    }

    private fun ComposeUiTest.press(tag: String, key: Key, keyDowns: Int) {
        repeat(keyDowns) { send(tag, key, KeyEventType.KeyDown) }
        send(tag, key, KeyEventType.KeyUp)
    }

    @Test
    fun aHeldCurtainKeyDoesNotBlinkTheCurtain() = withPresenterKeys { controller ->
        val curtains = listOf(
            Key.B to StageCurtain.Blackout,
            Key.Period to StageCurtain.Blackout,
            Key.W to StageCurtain.Whiteout,
        )
        for (tag in listOf(STAGE, DASHBOARD)) {
            onNodeWithTag(tag).requestFocus()
            waitForIdle()
            for ((key, curtain) in curtains) {
                press(tag, key, keyDowns = 4)
                assertEquals(curtain, controller.curtain, "$key held on the $tag draws the curtain")
                press(tag, key, keyDowns = 4)
                assertEquals(StageCurtain.None, controller.curtain, "$key held again on the $tag lifts it")
                // A clicker's black screen button sends a key-down and a key-up for each press.
                press(tag, key, keyDowns = 1)
                assertEquals(curtain, controller.curtain, "$key on the $tag")
                press(tag, key, keyDowns = 1)
                assertEquals(StageCurtain.None, controller.curtain, "$key right after it on the $tag")
            }
        }
    }

    @Test
    fun aHeldTimerKeyStartsOrPausesTheTimerOnce() = withPresenterKeys { controller ->
        onNodeWithTag(DASHBOARD).requestFocus()
        waitForIdle()
        press(DASHBOARD, Key.T, keyDowns = 4)
        assertEquals(TimerRunState.Running, controller.timer.runState)
        press(DASHBOARD, Key.T, keyDowns = 4)
        assertEquals(TimerRunState.Paused, controller.timer.runState)
        press(DASHBOARD, Key.T, keyDowns = 1)
        assertEquals(TimerRunState.Running, controller.timer.runState)
        press(DASHBOARD, Key.T, keyDowns = 1)
        assertEquals(TimerRunState.Paused, controller.timer.runState)
    }

    @Test
    fun aHeldNotesFontSizeKeyStillRepeats() = withPresenterKeys { controller ->
        onNodeWithTag(DASHBOARD).requestFocus()
        waitForIdle()
        send(DASHBOARD, Key.Minus, KeyEventType.KeyDown, primary = true)
        val afterOne = controller.notesFontSizeSp
        send(DASHBOARD, Key.Minus, KeyEventType.KeyDown, primary = true)
        assertTrue(controller.notesFontSizeSp < afterOne, "the repeat makes the notes smaller again")
        send(DASHBOARD, Key.Minus, KeyEventType.KeyUp, primary = true)
    }

    private companion object {
        const val STAGE = "stage"
        const val DASHBOARD = "dashboard"
    }
}
