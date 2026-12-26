@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.junit.Rule

/** `F3` held in the Review panel's window switches the mode once, there and in the Story window. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class ReviewPanelHeldSwitchKeyTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun aHeldF3SwitchesTheModeOnce() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-review-held-f3-")
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = Files.createDirectories(dir.resolve(".storyboard")),
                workspaceRoot = dir,
                defaultDeckId = "test-deck",
                envProvider = { null },
                systemPropertyProvider = { null },
            ),
        )
        val comment = SlideReviewComment(
            id = "rc-headline",
            sceneIndex = 0,
            frameIndex = 0,
            sceneCount = 1,
            frameCount = 1,
            sceneTitle = "Slide One",
            stageX = 100f,
            stageY = 100f,
            target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "", bounds = null),
            note = "Make the headline bigger",
            status = ReviewCommentStatus.Queued,
            createdAt = "2026-12-01T10:00:00Z",
        )
        runBlocking { store.submitComment(comment, dispatchImmediate = false) }
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) { Box(Modifier) } }
        var switches = 0
        setContent {
            val coordinator = rememberReviewStageCoordinator()
            coordinator.keyboardToggleOverride = { switches++ }
            val window = rememberSlideReviewWindow(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                store = store,
                stageCoordinator = coordinator,
            ).also { it.visible = true }
            CompositionLocalProvider(LocalStudioKeyPresses provides remember { StudioKeyPresses { 0L } }) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        // The Story window: its own shortcut host, and the same key.
                        StudioPopupShortcutRoot {
                            Box(
                                Modifier.shortcut(StudioActions.SwitchReviewEdit) { switches++ }
                                    .size(20.dp).testTag("story").focusable(),
                            )
                        }
                        StudioPopupShortcutRoot(Modifier.size(460.dp, 800.dp)) { window.Content() }
                    }
                }
            }
        }
        waitForIdle()
        val list = onNodeWithTag("ciacola-review-comments-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        repeat(2) { list.performKeyPress(KeyEvent(Key.F3, KeyEventType.KeyDown)) }
        waitForIdle()
        assertEquals(1, switches, "a held F3 switches once")

        // Edit mode closes the panel, so the Story window has the keyboard while the key is still down.
        val story = onNodeWithTag("story")
        story.requestFocus()
        waitForIdle()
        story.performKeyPress(KeyEvent(Key.F3, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(1, switches, "the repeats do nothing in the Story window")
        story.performKeyPress(KeyEvent(Key.F3, KeyEventType.KeyUp))

        story.performKeyPress(KeyEvent(Key.F3, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(2, switches, "a new press works")
    }
}
