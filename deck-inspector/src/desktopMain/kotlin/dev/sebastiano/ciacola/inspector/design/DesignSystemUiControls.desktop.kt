package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.focusable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.activatableFocusRing

/**
 * Adds a high-contrast Jewel focus ring around interactive controls in the Design System Editor.
 */
internal fun Modifier.designActivatableFocus(
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    makeFocusable: Boolean = false,
    onFocusedChanged: (Boolean) -> Unit = {},
): Modifier {
    val tracked = activatableFocusRing(
        ringColor = ringColor,
        cornerRadius = cornerRadius,
        onFocusedChanged = onFocusedChanged,
    )
    return if (makeFocusable) tracked.focusable() else tracked
}

/** `elevatedSurface` → `Elevated Surface`, `onAccent` → `On Accent`. */
fun humanizeTokenKey(key: String): String =
    dev.sebastiano.ciacola.document.DeckDisplayNames.tokenDisplayName(key)

/** Readable curve names instead of serialised `Bezier(...)` tuples. */
fun curveDisplayName(curve: Curve?): String =
    dev.sebastiano.ciacola.document.DeckDisplayNames.curveDisplayName(curve)
