package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow

/**
 * The QA Story window. With [nativePopups] it opens as a [CiacolaJewelWindow], as the app's Studio
 * window does, so Jewel popups render in their own native windows when
 * `JewelFlags.useCustomPopupRenderer` is on. Without it, it is a plain Compose window and popups
 * draw on its canvas.
 */
@Composable
internal fun QaStoryWindow(
    nativePopups: Boolean,
    onCloseRequest: () -> Unit,
    title: String,
    state: WindowState,
    content: @Composable FrameWindowScope.() -> Unit,
) {
    if (nativePopups) {
        CiacolaJewelWindow(onCloseRequest = onCloseRequest, state = state, title = title, content = content)
    } else {
        Window(onCloseRequest = onCloseRequest, title = title, state = state, content = content)
    }
}
