@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut

/** `F2` held in the Presenter window closes it, and its repeats do not open it again from the Story window. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class PresenterWindowHeldCloseKeyTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    @Test
    fun aHeldF2ThatClosesTheWindowDoesNotOpenItAgain() = runComposeUiTest {
        lateinit var window: PresenterWindow
        val storyboard = Storyboard.build(title = "Deck") {
            scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) }
        }
        setContent {
            window = rememberPresenterWindow(animatic = rememberAnimatic(storyboard = { storyboard }), displayRouter = noScreens)
            CompositionLocalProvider(LocalStudioKeyPresses provides remember { StudioKeyPresses { 0L } }) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        // The Story window: its own shortcut host, and the same key.
                        StudioPopupShortcutRoot {
                            Box(
                                Modifier.shortcut(StudioActions.PresenterView) { window.visible = !window.visible }
                                    .size(20.dp).testTag("story").focusable(),
                            )
                        }
                        Box(Modifier.size(1_000.dp, 560.dp)) {
                            StudioPopupShortcutRoot { if (window.visible) window.Content() }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { window.visible = true }
        waitForIdle()

        fun send(tag: String, type: KeyEventType) {
            onNodeWithTag(tag).performKeyPress(KeyEvent(Key.F2, type))
            waitForIdle()
        }
        send("ciacola-presenter-dashboard", KeyEventType.KeyDown)
        assertFalse(window.visible, "F2 closes the window")

        // The Story window has the keyboard now, and the key is still down.
        onNodeWithTag("story").requestFocus()
        waitForIdle()
        send("story", KeyEventType.KeyDown)
        assertFalse(window.visible, "the repeat does not open it again")
        send("story", KeyEventType.KeyUp)

        send("story", KeyEventType.KeyDown)
        assertTrue(window.visible, "a new press opens it")
    }
}
