package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags

/**
 * Esc on the selected-pin popup in Studio's native popup window.
 *
 * Jewel's native popup renderer passes each key to the popup's own key callbacks, then consumes Esc
 * for a focusable popup, so a handler on the popup content never sees it. This sends a held Esc to the
 * owner window, where macOS delivers it, and checks the popup asks to close once. It needs a display: it returns early on
 * headless machines such as CI.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class, ExperimentalComposeUiApi::class)
class SelectedPinPopupEscapeTest {

    @Test
    fun escapeInThePopupWindowClosesTheSelectedPinPopup() = runComposeUiTest {
        if (GraphicsEnvironment.isHeadless()) return@runComposeUiTest
        val previousFlag = JewelFlags.useCustomPopupRenderer
        // As main() does at startup: Jewel popups render in their own native dialogs.
        JewelFlags.useCustomPopupRenderer = true
        try {
            var ownerWindow: Window? = null
            val closeRequests = mutableListOf<Boolean>()

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    CiacolaJewelWindow(onCloseRequest = {}, title = "Pin popup Esc test") {
                        ownerWindow = LocalAwtWindow.current
                        var open by remember { mutableStateOf(true) }
                        Box(Modifier.size(600.dp, 400.dp)) {
                            if (open) {
                                AnchoredSelectedPinPopup(
                                    comment = testComment,
                                    outerBoundsInRoot = null,
                                    stageBoundsInRoot = null,
                                    stageFormatSize = IntSize(1920, 1080),
                                    onClose = { fromEscapeKey ->
                                        closeRequests += fromEscapeKey
                                        open = false
                                    },
                                    onDelete = {},
                                    onRetry = {},
                                )
                            }
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { popupWindowOf(ownerWindow) != null }
            val popup = popupWindowOf(ownerWindow)

            assertNotNull(popup)
            // Since Jewel 0.43 the popup's window never takes the keyboard: macOS sends Esc to the
            // owner window, and Jewel routes it to the popup on top.
            val owner = assertNotNull(ownerWindow)
            runOnUiThread {
                val target = keyListenerIn(owner) ?: owner
                for (type in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                    target.dispatchEvent(
                        KeyEvent(target, type, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED),
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) { closeRequests.isNotEmpty() }

            assertEquals(listOf(true), closeRequests)
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }
}

private fun keyListenerIn(component: java.awt.Component): java.awt.Component? {
    if (component.isShowing && component.keyListeners.isNotEmpty()) return component
    return (component as? java.awt.Container)?.components?.firstNotNullOfOrNull(::keyListenerIn)
}

private fun popupWindowOf(owner: Window?): Window? = owner?.ownedWindows?.firstOrNull { it.isShowing }

private val testComment = SlideReviewComment(
    id = "rc-esc",
    sceneIndex = 0,
    frameIndex = 0,
    sceneCount = 1,
    frameCount = 1,
    sceneHeader = "ESC TEST",
    stageX = 400f,
    stageY = 300f,
    target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
    note = "Close me with Esc",
    status = ReviewCommentStatus.Queued,
    createdAt = "2026-11-30T08:00:00Z",
)
