package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities
import kotlin.math.abs
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.LocalComponent

/**
 * True when Jewel renders popups opened here in their own native windows: inside a
 * [CiacolaJewelWindow] with [JewelFlags.useCustomPopupRenderer] on, as in the app, and on a system
 * where Jewel can do it. On Linux with X11 it cannot, and draws them inside the window that opens them.
 */
@Composable
fun popupsUseNativeWindows(): Boolean = popupsUseNativeWindows(isSupported = { nativePopupsSupported })

@Composable
internal fun popupsUseNativeWindows(isSupported: () -> Boolean): Boolean =
    JewelFlags.useCustomPopupRenderer && LocalInCiacolaJewelWindow.current && isSupported()

/**
 * Closes a native popup when the user clicks in its owner window outside the popup, and only then.
 *
 * Jewel's native popup renderer ties two things to `PopupProperties.dismissOnClickOutside`: a click
 * in the owner window, and the popup window losing focus. The second one closes the popup when the
 * user switches to another application. A popup that must survive an application switch turns
 * `dismissOnClickOutside` off and calls this inside its content to keep the first one.
 *
 * The click that brings the application back to the front does not count: the user clicked to
 * return, not to close the popup. With Compose's own in-window popups there is no popup window, and
 * this does nothing.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalJewelApi::class)
@Composable
fun DismissOnOwnerWindowClick(onDismiss: () -> Unit) {
    // Jewel hands the popup its owner's composition locals, except LocalComponent: the native renderer
    // sets that to the popup's own panel. Outside a CiacolaJewelWindow nothing provides it.
    val ownerWindow = LocalAwtWindow.current
    val popupPanel = if (LocalInCiacolaJewelWindow.current) LocalComponent.current else null
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    DisposableEffect(popupPanel, ownerWindow) {
        val popupWindow = popupPanel?.let(SwingUtilities::getWindowAncestor)
            ?.takeIf { it !== ownerWindow }
        if (popupWindow == null || ownerWindow == null) return@DisposableEffect onDispose {}

        val tracker = OwnerWindowClickTracker()
        fun isOutsideClickInOwner(event: MouseEvent): Boolean =
            windowOf(event.component) === ownerWindow && !popupWindow.bounds.contains(event.locationOnScreen)

        val listener = AWTEventListener { event ->
            when (event) {
                is WindowEvent -> {
                    val activated = event.id == WindowEvent.WINDOW_ACTIVATED || event.id == WindowEvent.WINDOW_GAINED_FOCUS
                    // No opposite window: the focus came from another application.
                    if (activated && event.oppositeWindow == null) {
                        tracker.onApplicationActivated(System.currentTimeMillis())
                    }
                }

                is MouseEvent -> when (event.id) {
                    MouseEvent.MOUSE_PRESSED -> tracker.onPress(event.`when`, isOutsideClickInOwner(event))
                    MouseEvent.MOUSE_RELEASED -> if (tracker.onRelease(isOutsideClickInOwner(event))) {
                        // Later, as Jewel does: the click reaches the owner window's content first.
                        SwingUtilities.invokeLater { if (popupWindow.isShowing) currentOnDismiss() }
                    }
                }
            }
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(
            listener,
            AWTEvent.MOUSE_EVENT_MASK or AWTEvent.WINDOW_EVENT_MASK or AWTEvent.WINDOW_FOCUS_EVENT_MASK,
        )
        onDispose { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
    }
}

private fun windowOf(component: Component?): Window? =
    component as? Window ?: component?.let(SwingUtilities::getWindowAncestor)

/**
 * Decides whether a click closes the popup: the press and the release both land in the owner window
 * outside the popup, and the press is not the one that brought the application back.
 */
internal class OwnerWindowClickTracker(private val activationGraceMs: Long = ACTIVATION_GRACE_MS) {
    private var activatedAtMs: Long? = null
    private var outsidePressAtMs: Long? = null

    fun onApplicationActivated(atMs: Long) {
        activatedAtMs = atMs
    }

    fun onPress(atMs: Long, outsideInOwner: Boolean) {
        outsidePressAtMs = atMs.takeIf { outsideInOwner }
    }

    /** True when this release completes a click that closes the popup. */
    fun onRelease(outsideInOwner: Boolean): Boolean {
        val pressAtMs = outsidePressAtMs ?: return false
        outsidePressAtMs = null
        if (!outsideInOwner) return false
        // Either order: macOS can report the activation just before or just after the press.
        val activated = activatedAtMs ?: return true
        return abs(pressAtMs - activated) > activationGraceMs
    }

    private companion object {
        const val ACTIVATION_GRACE_MS = 500L
    }
}
