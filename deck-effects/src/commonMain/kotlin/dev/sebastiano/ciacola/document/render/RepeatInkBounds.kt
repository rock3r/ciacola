package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * The bounds of everything [draw] draws, in this scope's local coordinates, measured from the
 * recorded drawing itself; `null` when they cannot be measured (the drawing reports no bounds, or
 * they reach past any stage). The repeater sizes its copy bitmap and its offscreen layers from them.
 */
internal expect fun DrawScope.measuredInkBounds(draw: () -> Unit): Rect?
