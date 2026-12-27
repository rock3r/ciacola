package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import java.awt.event.KeyEvent.VK_DOWN
import java.awt.event.KeyEvent.VK_END
import java.awt.event.KeyEvent.VK_HOME
import java.awt.event.KeyEvent.VK_LEFT
import java.awt.event.KeyEvent.VK_PAGE_DOWN
import java.awt.event.KeyEvent.VK_PAGE_UP
import java.awt.event.KeyEvent.VK_RIGHT
import java.awt.event.KeyEvent.VK_UP
import kotlin.math.ceil
import kotlin.math.floor

/** Whether a key that moves the slider is down on it. [endsKeyEditOnFocusLoss] keeps it up to date. */
class SliderKeys {
    /** `true` from the press of an arrow, Home, End or Page key until its release, or until focus leaves. */
    var held: Boolean = false
        internal set

    /**
     * The value to round to [step] for a slider that moved from [current] to [raw]. A key moves a
     * Jewel slider by 1% of its range. When that is less than half a [step], rounding would undo the
     * move, so a key press goes at least to the next multiple of [step]. A mouse drag keeps [raw].
     */
    fun atLeastOneStep(raw: Float, current: Float, step: Float): Float = when {
        !held || raw == current -> raw
        raw > current -> maxOf(raw, (floor(current / step) + 1f) * step)
        else -> minOf(raw, (ceil(current / step) - 1f) * step)
    }
}

/**
 * Calls [onEnd] when a slider loses the focus, or its window does, with one of its keys still down.
 * Jewel's slider reports the end of a key edit only when the key comes up, and that event then goes
 * elsewhere. Without this, the edit stays open and the store refuses the edits after it.
 *
 * It does nothing during a mouse drag, whose release always reaches the slider. The late key-up
 * finds no open edit, so [onEnd] and the slider's own end must both allow a second call.
 *
 * It also gives the slider the focus when the mouse goes down on it, as a button takes it. Jewel's
 * slider asks for the focus only at the release. A field with typed text would then save it while the
 * slider's edit is still open, the store would refuse it, and the text would be lost.
 */
fun Modifier.endsKeyEditOnFocusLoss(keys: SliderKeys, onEnd: () -> Unit): Modifier =
    this then FocusOnPressElement then SliderKeyEditElement(keys, onEnd)

private data object FocusOnPressElement : ModifierNodeElement<FocusOnPressNode>() {
    override fun create() = FocusOnPressNode()

    override fun update(node: FocusOnPressNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "focusOnPress"
    }
}

private class FocusOnPressNode : Modifier.Node(), FocusRequesterModifierNode, PointerInputModifierNode {
    // Before the slider, which changes its value for this same event.
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Press) requestFocus()
    }

    override fun onCancelPointerInput() = Unit
}

private data class SliderKeyEditElement(
    private val keys: SliderKeys,
    private val onEnd: () -> Unit,
) : ModifierNodeElement<SliderKeyEditNode>() {
    override fun create() = SliderKeyEditNode(keys, onEnd)

    override fun update(node: SliderKeyEditNode) {
        if (node.keys !== keys) {
            // The slider now edits something else. A key that is still down now moves that.
            keys.held = node.keys.held
            node.keys.held = false
            node.keys = keys
        }
        node.onEnd = onEnd
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "endsKeyEditOnFocusLoss"
    }
}

private class SliderKeyEditNode(var keys: SliderKeys, var onEnd: () -> Unit) :
    Modifier.Node(),
    KeyInputModifierNode,
    FocusEventModifierNode,
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onAttach() = watchWindowFocus()

    override fun onDetach() {
        keys.held = false
    }

    // Before the slider, which changes its value for this same event.
    override fun onPreKeyEvent(event: KeyEvent): Boolean {
        if (event.key.nativeKeyCode !in SliderKeyCodes) return false
        when (event.type) {
            KeyEventType.KeyDown -> keys.held = true
            KeyEventType.KeyUp -> keys.held = false
        }
        return false
    }

    override fun onKeyEvent(event: KeyEvent): Boolean = false

    override fun onFocusEvent(focusState: FocusState) {
        if (!focusState.hasFocus) endKeyEdit()
    }

    // Compose keeps its focus while the window is inactive, so onFocusEvent does not report it.
    override fun onObservedReadsChanged() = watchWindowFocus()

    private fun watchWindowFocus() {
        var windowFocused = true
        observeReads { windowFocused = currentValueOf(LocalWindowInfo).isWindowFocused }
        if (!windowFocused) endKeyEdit()
    }

    private fun endKeyEdit() {
        if (!keys.held) return
        keys.held = false
        onEnd()
    }
}

/** The keys that move a Jewel slider. */
private val SliderKeyCodes = setOf(VK_LEFT, VK_RIGHT, VK_UP, VK_DOWN, VK_HOME, VK_END, VK_PAGE_UP, VK_PAGE_DOWN)
