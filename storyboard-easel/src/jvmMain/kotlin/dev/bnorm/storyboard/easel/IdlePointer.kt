package dev.bnorm.storyboard.easel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import kotlinx.coroutines.delay

/** How long the pointer stays visible after it last moved while presenting full screen. */
internal const val IDLE_POINTER_HIDE_DELAY_MS: Long = 1_500L

private val BlankPointerIcon: PointerIcon by lazy {
    PointerIcon(
        Toolkit.getDefaultToolkit().createCustomCursor(
            BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
            Point(0, 0),
            "blank",
        )
    )
}

/**
 * While [enabled], hides the mouse pointer once it has not moved for [IDLE_POINTER_HIDE_DELAY_MS].
 * Moving the mouse shows it again. Pointer events still reach the content unchanged.
 */
@Composable
internal fun Modifier.hidePointerWhenIdle(enabled: Boolean): Modifier {
    var moves by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, moves) {
        hidden = false
        if (!enabled) return@LaunchedEffect
        delay(IDLE_POINTER_HIDE_DELAY_MS)
        hidden = true
    }
    return this
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitPointerEventScope {
                var last: Offset? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    // Only real movement or buttons count: Compose also sends synthetic events
                    // when the layout changes under a still pointer.
                    val position = event.changes.firstOrNull()?.position
                    if (event.type != PointerEventType.Move || position != last) moves++
                    last = position
                }
            }
        }
        // Always attached, so it already knows the pointer is over it when the icon changes: a
        // hover icon added later only applies on the next Enter, which a still pointer never sends.
        .pointerHoverIcon(
            icon = if (hidden) BlankPointerIcon else PointerIcon.Default,
            overrideDescendants = hidden,
        )
}
