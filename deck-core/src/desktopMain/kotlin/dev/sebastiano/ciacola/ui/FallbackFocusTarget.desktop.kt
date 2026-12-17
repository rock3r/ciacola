package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.focus.Focusability
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo

/**
 * A focus target that takes the keyboard only when code asks for it with [requestFocus], and never
 * with Tab or Shift+Tab.
 *
 * A window or panel puts one at its root, so its keymap bindings still get keys when focus would
 * otherwise go nowhere: after a mode change, or when the focused control leaves the composition.
 * The target covers the whole window and draws no focus ring. If Tab and Shift+Tab could stop on it,
 * the user would see no focus at all, and a recovery that gives it focus back could trap Shift+Tab.
 *
 * While it is not focused, the target is a focus group: Tab and Shift+Tab pass through it to the
 * controls inside it. When it holds the keyboard, Tab goes to the first control inside it and
 * Shift+Tab to the control before it, as from any other focused node.
 *
 * Attach it with [Modifier.fallbackFocusTarget]. Put `onFocusChanged` and key bindings before it in
 * the chain, as before `focusable()`.
 */
@Stable
class FallbackFocusTarget {
    internal var node: FallbackFocusTargetNode? = null

    /** Moves the keyboard to the target. Returns `false` when the target is not attached. */
    fun requestFocus(): Boolean = node?.requestFallbackFocus() ?: false
}

/** Makes this node the focus target of [target]. See [FallbackFocusTarget]. */
fun Modifier.fallbackFocusTarget(target: FallbackFocusTarget): Modifier = this then FallbackFocusTargetElement(target)

private class FallbackFocusTargetElement(private val target: FallbackFocusTarget) :
    ModifierNodeElement<FallbackFocusTargetNode>() {
    override fun create() = FallbackFocusTargetNode(target)

    override fun update(node: FallbackFocusTargetNode) {
        node.updateTarget(target)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "fallbackFocusTarget"
    }

    override fun equals(other: Any?): Boolean = other is FallbackFocusTargetElement && other.target === target

    override fun hashCode(): Int = System.identityHashCode(target)
}

internal class FallbackFocusTargetNode(private var target: FallbackFocusTarget) : DelegatingNode() {

    // Never focusable for traversal; focusable for the length of a request and while it holds focus.
    private val focusTarget = delegate(
        FocusTargetModifierNode(focusability = Focusability.Never) { _, current ->
            if (!current.isFocused) closeAfterFocus()
        },
    )

    /** Whether the target itself holds the keyboard (not a control inside it). */
    val isFocused: Boolean get() = isAttached && focusTarget.focusState.isFocused

    private fun closeAfterFocus() {
        if (focusTarget.focusability != Focusability.Never) focusTarget.focusability = Focusability.Never
    }

    fun requestFallbackFocus(): Boolean {
        if (!isAttached) return false
        if (isFocused) return true
        focusTarget.focusability = Focusability.Always
        val focused = focusTarget.requestFocus()
        if (!focused) closeAfterFocus()
        return focused
    }

    fun updateTarget(newTarget: FallbackFocusTarget) {
        if (newTarget === target) return
        if (target.node === this) target.node = null
        target = newTarget
        if (isAttached) newTarget.node = this
    }

    override fun onAttach() {
        // A node that left while focused comes back closed to traversal.
        closeAfterFocus()
        target.node = this
    }

    override fun onDetach() {
        if (target.node === this) target.node = null
        // The focus target is left alone here. If it holds the keyboard, it clears focus itself as
        // it leaves, and tells every focus listener above it. Making it unfocusable first would clear
        // focus without telling them, so a parent would still think it holds the keyboard.
    }
}
