package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import java.awt.Dimension
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import kotlin.math.roundToInt

/**
 * Keeps the size that [state] has before [window] opens.
 *
 * On Linux, the desktop adds the title bar and the borders after the window opens. Java only guesses their size before
 * that. When the guess is wrong, Java keeps the size of the content and changes the size of the window. Studio saves
 * that size, so without this a window would grow or shrink a little more each time the app starts.
 */
@Composable
internal fun KeepOpeningWindowSize(window: ComposeWindow, state: WindowState) {
    DisposableEffect(window) {
        if (!System.getProperty("os.name").orEmpty().startsWith("Linux") || !state.size.isSpecified) return@DisposableEffect onDispose {}
        val opening = OpeningWindowSize(state.size.toDimension(), System::currentTimeMillis)
        val opened = object : WindowAdapter() {
            override fun windowOpened(event: WindowEvent) = opening.onOpened()
        }
        val resized = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                opening.correction(window.size, window.placement)?.let { window.size = it }
            }
        }
        window.addWindowListener(opened)
        window.addComponentListener(resized)
        onDispose {
            window.removeWindowListener(opened)
            window.removeComponentListener(resized)
        }
    }
}

private fun DpSize.toDimension() = Dimension(width.value.roundToInt(), height.value.roundToInt())

/** Decides whether a window that is about to open must get its [wanted] size back. */
internal class OpeningWindowSize(private val wanted: Dimension, private val nowMs: () -> Long) {
    private var openedAtMs: Long? = null
    private var correctionsLeft = MAX_CORRECTIONS

    fun onOpened() {
        openedAtMs = nowMs()
    }

    /**
     * The size to set on a window that now has the size [actual], or `null` to leave it alone. Later changes are the
     * user's own. A desktop that decides the size itself must win, so this only tries a few times.
     */
    fun correction(actual: Dimension, placement: WindowPlacement): Dimension? {
        val openedAt = openedAtMs
        val isOpening = openedAt == null || nowMs() - openedAt < OPENING_MS
        if (!isOpening || correctionsLeft == 0 || placement != WindowPlacement.Floating || actual == wanted) return null
        correctionsLeft--
        return Dimension(wanted)
    }

    companion object {
        const val OPENING_MS = 2_000L
        const val MAX_CORRECTIONS = 3
    }
}
