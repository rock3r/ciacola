package dev.bnorm.storyboard.easel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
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
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    moves++
                }
            }
        }
        .then(if (hidden) Modifier.pointerHoverIcon(BlankPointerIcon, overrideDescendants = true) else Modifier)
}
