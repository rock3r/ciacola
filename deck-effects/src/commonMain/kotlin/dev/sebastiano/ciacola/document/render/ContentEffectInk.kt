package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect

/**
 * Where a node's content actually draws, as fractions of its frame (left, top, right, bottom).
 *
 * The content-tier effects (`trace`, `sparkle`, `shimmer`) sweep across the content. Short text in
 * a wide frame fills only part of the frame, so a sweep across the whole frame crosses the text in
 * a fraction of the build and then waits for the empty frame. The effect sweeps across these
 * bounds instead. `null` until measured, or when the bounds are unknown: the sweep then uses the
 * whole frame.
 */
@Stable
class ContentEffectInk {
    var fractions: Rect? by mutableStateOf(null)
        internal set
}

/**
 * Measures the ink of the content it wraps into [ink]. Apply it inside the content effect (after
 * it in the modifier chain), so it sees the content before the effect's shader. It measures only
 * while [active] is true.
 */
internal fun Modifier.contentEffectInkProbe(ink: ContentEffectInk, active: () -> Boolean): Modifier = drawWithContent {
    // Measuring records the content once more, so only do it while an effect is running.
    if (!active()) {
        drawContent()
        return@drawWithContent
    }
    val w = size.width
    val h = size.height
    val bounds = measuredInkBounds { drawContent() }
    val next = if (bounds == null || bounds.isEmpty || w <= 0f || h <= 0f) {
        null
    } else {
        Rect(bounds.left / w, bounds.top / h, bounds.right / w, bounds.bottom / h)
    }
    if (next != ink.fractions) ink.fractions = next
    drawContent()
}
