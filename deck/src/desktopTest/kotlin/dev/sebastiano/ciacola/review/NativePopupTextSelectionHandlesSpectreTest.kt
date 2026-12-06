package dev.sebastiano.ciacola.review

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.qaAutomatorRule
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Touch selection handles in a text area that code focuses inside a native popup, as Studio's
 * review composer does (#435).
 *
 * A click opens a Jewel popup in its own native window (`JewelFlags.useCustomPopupRenderer`, as in
 * the app). The popup asks its text area for focus, so the pointer never touches the field before
 * the user types and selects. Studio's in-canvas QA harness has no native popups, so this builds
 * the same structure on its own.
 */
@OptIn(ExperimentalJewelApi::class)
class NativePopupTextSelectionHandlesSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    /**
     * Documents the Compose Multiplatform behaviour that [NoTouchSelectionHandles] works around. If
     * this starts failing after a Compose update, the workaround may no longer be needed.
     */
    @Test
    fun withoutTheWorkaroundAKeyboardSelectionShowsTouchHandles(): Unit = runSpectreTest(timeout = 90.seconds) {
        withPopupTextArea(workaround = false) { automator ->
            selectAllWithTheKeyboard(automator)
            // The handles show some frames after the selection; on a busy machine, later than the delay above.
            automator.waitUntil(description = "Compose shows touch handles", timeout = 5.seconds) {
                selectionHandleBounds(automator).size >= 2
            }
            capture(automator, "435-before-select-all.png")
            assertEquals(2, selectionHandleBounds(automator).size, "Compose shows both touch handles")
        }
    }

    @Test
    fun withTheWorkaroundNoSelectionShowsTouchHandles(): Unit = runSpectreTest(timeout = 90.seconds) {
        withPopupTextArea(workaround = true) { automator ->
            selectAllWithTheKeyboard(automator)
            capture(automator, "435-after-select-all.png")
            assertEquals(emptyList(), selectionHandleBounds(automator), "⌘A must not show touch handles")

            val field = checkNotNull(note(automator).boundsOnScreen)
            automator.swipe(
                startX = field.x + 14,
                startY = field.y + 14,
                endX = field.x + field.width / 2,
                endY = field.y + 14,
                steps = 16,
                duration = 320.milliseconds,
            )
            delay(300)
            assertTrue(note(automator).selection()?.collapsed == false, "the drag must select text")
            capture(automator, "435-after-mouse-drag.png")
            assertEquals(emptyList(), selectionHandleBounds(automator), "a mouse selection must not show touch handles")
        }
    }

    private suspend fun selectAllWithTheKeyboard(automator: ComposeAutomator) {
        automator.typeText("The quick brown fox jumps over the lazy dog")
        automator.waitUntil(description = "text typed", timeout = 5.seconds) {
            note(automator).editableText?.contains("lazy dog") == true
        }
        // ⌘A on macOS, Ctrl+A elsewhere.
        automator.pressKey(KeyEvent.VK_A, if (hostOs.isMacOS) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK)
        automator.waitUntil(description = "all text selected", timeout = 5.seconds) {
            note(automator).selection() == TextRange(0, 43)
        }
        delay(300)
    }

    private suspend fun withPopupTextArea(workaround: Boolean, block: suspend (ComposeAutomator) -> Unit) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val windowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "native-popup-selection-handles", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = true) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(80.dp, 60.dp), size = DpSize(720.dp, 480.dp)),
                        title = "Native popup selection handles",
                    ) {
                        windowRef.set(window)
                        PopupOpener(workaround)
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
            // A click opens the popup: the window is in touch input mode from here on.
            automator.click(automator.waitForNode(tag = "open-popup", timeout = 10.seconds))
            automator.waitForNode(tag = "note", timeout = 5.seconds)
            // Handles only draw in a focused window.
            automator.waitUntil(description = "note focused", timeout = 10.seconds) {
                if (!note(automator).isFocused) automator.focusWindow(note(automator))
                note(automator).isFocused
            }
            block(automator)
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    @Composable
    private fun PopupOpener(workaround: Boolean) {
        var open by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
            DefaultButton(onClick = { open = true }, modifier = Modifier.padding(24.dp).testTag("open-popup")) {
                Text("Add feedback")
            }
            if (!open) return@Box
            val state = rememberTextFieldState()
            val focus = remember { FocusRequester() }
            // As the review composer does: keep asking until the field takes focus.
            var focused by remember { mutableStateOf(false) }
            LaunchedEffect(focus) {
                repeat(60) {
                    if (focused) return@LaunchedEffect
                    runCatching { focus.requestFocus() }
                    delay(50)
                }
            }
            Box(Modifier.align(Alignment.Center)) {
                PopupContainer(
                    onDismissRequest = { open = false },
                    horizontalAlignment = Alignment.Start,
                    // Away from the window's top-left corner, where Compose draws the stray handles.
                    popupPositionProvider = remember { FixedPopupPosition(IntOffset(560, 360)) },
                    popupProperties = PopupProperties(focusable = true, dismissOnClickOutside = false),
                    modifier = Modifier.width(336.dp),
                ) {
                    FocusPopupWindowOnOpen(onFirstFocus = { runCatching { focus.requestFocus() } }) {
                        val textArea: @Composable () -> Unit = {
                            TextArea(
                                state = state,
                                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 6),
                                modifier = Modifier.padding(12.dp).width(312.dp).focusRequester(focus)
                                    .onFocusChanged { focused = it.isFocused }.testTag("note"),
                            )
                        }
                        if (workaround) NoTouchSelectionHandles(textArea) else textArea()
                    }
                }
            }
        }
    }

    private class FixedPopupPosition(private val offset: IntOffset) : PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: IntRect,
            windowSize: IntSize,
            layoutDirection: LayoutDirection,
            popupContentSize: IntSize,
        ): IntOffset = offset
    }

    private fun note(automator: ComposeAutomator): AutomatorNode = checkNotNull(automator.findOneByTestTag("note"))

    private fun AutomatorNode.selection(): TextRange? =
        semantics().config.firstOrNull { it.key.name == "TextSelectionRange" }?.value as? TextRange

    /** Compose marks each selection handle with a `SelectionHandleInfo` semantics property. */
    private fun selectionHandleBounds(automator: ComposeAutomator): List<Rectangle> =
        automator.allNodes()
            .filter { node -> node.semantics().config.any { it.key.name == "SelectionHandleInfo" } }
            .map { it.boundsOnScreen }

    // Spectre has no public accessor for the semantics node, and the handle property carries no text.
    private fun AutomatorNode.semantics(): SemanticsNode =
        javaClass.getMethod("getSemanticsNode\$dev_sebastiano_spectre_core").invoke(this) as SemanticsNode

    /**
     * Saves the screen under the test window, popup included, when `CIACOLA_SPECTRE_CAPTURE_DIR` is
     * set. The popup is its own native window, so a capture of the main window alone misses it.
     */
    private suspend fun capture(automator: ComposeAutomator, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        automator.waitForIdle()
        val bounds = runOnEdt { Window.getWindows().first { it is ComposeWindow && it.isShowing }.bounds }
        ImageIO.write(automator.screenshot(bounds), "png", File(dir, name))
    }
}
