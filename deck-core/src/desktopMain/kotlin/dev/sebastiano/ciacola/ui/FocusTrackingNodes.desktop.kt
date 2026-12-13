package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Draws the ring of [accessibleFocusRing] over the whole draw area, inset by half the stroke. */
internal fun DrawScope.drawAccessibleFocusRing(ringColor: Color, cornerRadius: Dp, strokeWidth: Dp) {
    val strokePx = strokeWidth.toPx()
    val inset = strokePx / 2f
    val radiusPx = cornerRadius.toPx()
    drawRoundRect(
        color = ringColor,
        topLeft = Offset(inset, inset),
        size = Size(
            width = (size.width - strokePx).coerceAtLeast(0f),
            height = (size.height - strokePx).coerceAtLeast(0f),
        ),
        cornerRadius = CornerRadius(radiusPx, radiusPx),
        style = Stroke(width = strokePx),
    )
}

/**
 * Draws [accessibleFocusRing] while a focus target in this node's subtree (to its right in the
 * chain, or in its children) is focused, and reports each change of that focus to
 * [onFocusedChanged]. Put it before a `focusable()` it should follow.
 *
 * This is one `Modifier.Node`: it keeps the focused flag itself, so it needs no composition.
 */
fun Modifier.activatableFocusRing(
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    strokeWidth: Dp = 2.dp,
    onFocusedChanged: (Boolean) -> Unit = {},
): Modifier = this then ActivatableFocusRingElement(ringColor, cornerRadius, strokeWidth, onFocusedChanged)

private class ActivatableFocusRingElement(
    private val ringColor: Color,
    private val cornerRadius: Dp,
    private val strokeWidth: Dp,
    private val onFocusedChanged: (Boolean) -> Unit,
) : ModifierNodeElement<ActivatableFocusRingNode>() {
    override fun create() = ActivatableFocusRingNode(ringColor, cornerRadius, strokeWidth, onFocusedChanged)

    override fun update(node: ActivatableFocusRingNode) {
        val looksChanged = node.ringColor != ringColor ||
            node.cornerRadius != cornerRadius ||
            node.strokeWidth != strokeWidth
        node.ringColor = ringColor
        node.cornerRadius = cornerRadius
        node.strokeWidth = strokeWidth
        node.onFocusedChanged = onFocusedChanged
        if (looksChanged && node.isFocused) node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "activatableFocusRing"
        properties["ringColor"] = ringColor
        properties["cornerRadius"] = cornerRadius
        properties["strokeWidth"] = strokeWidth
    }

    override fun equals(other: Any?): Boolean =
        other is ActivatableFocusRingElement &&
            other.ringColor == ringColor &&
            other.cornerRadius == cornerRadius &&
            other.strokeWidth == strokeWidth &&
            other.onFocusedChanged === onFocusedChanged

    override fun hashCode(): Int {
        var result = ringColor.hashCode()
        result = 31 * result + cornerRadius.hashCode()
        result = 31 * result + strokeWidth.hashCode()
        result = 31 * result + onFocusedChanged.hashCode()
        return result
    }
}

private class ActivatableFocusRingNode(
    var ringColor: Color,
    var cornerRadius: Dp,
    var strokeWidth: Dp,
    var onFocusedChanged: (Boolean) -> Unit,
) : Modifier.Node(), FocusEventModifierNode, DrawModifierNode {
    private var lastState: FocusState? = null
    var isFocused: Boolean = false
        private set

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onFocusEvent(focusState: FocusState) {
        // Same de-duplication as onFocusChanged: act only when the state really changes.
        if (lastState == focusState) return
        lastState = focusState
        val nowFocused = focusState.isFocused
        if (nowFocused == isFocused) return
        isFocused = nowFocused
        if (isAttached) invalidateDraw()
        onFocusedChanged(nowFocused)
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (isFocused) drawAccessibleFocusRing(ringColor, cornerRadius, strokeWidth)
    }

    override fun onReset() {
        lastState = null
        isFocused = false
    }
}

/** Element of [trackAuthoringTextInputFocus]. It has no parameters, so it never updates its node. */
internal data object AuthoringTextInputFocusElement : ModifierNodeElement<AuthoringTextInputFocusNode>() {
    override fun create() = AuthoringTextInputFocusNode()

    override fun update(node: AuthoringTextInputFocusNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "trackAuthoringTextInputFocus"
    }
}

/**
 * Holds one count in [LocalAuthoringTextInputTracker] while its focus subtree has focus, and gives
 * it back when focus leaves or when the node leaves the tree while focused.
 */
internal class AuthoringTextInputFocusNode :
    Modifier.Node(),
    FocusEventModifierNode,
    CompositionLocalConsumerModifierNode {
    private var lastState: FocusState? = null

    /** The tracker this node holds a count in, or `null` when it holds none. */
    private var heldBy: AuthoringTextInputFocusTracker? = null

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onFocusEvent(focusState: FocusState) {
        if (lastState == focusState) return
        lastState = focusState
        val nowFocused = focusState.hasFocus
        if (nowFocused == (heldBy != null)) return
        if (nowFocused) {
            if (!isAttached) return
            val tracker = currentValueOf(LocalAuthoringTextInputTracker) ?: return
            tracker.onFocusAcquired()
            heldBy = tracker
        } else {
            release()
        }
    }

    override fun onDetach() {
        release()
        lastState = null
    }

    private fun release() {
        val tracker = heldBy ?: return
        heldBy = null
        tracker.onFocusReleased()
    }
}
