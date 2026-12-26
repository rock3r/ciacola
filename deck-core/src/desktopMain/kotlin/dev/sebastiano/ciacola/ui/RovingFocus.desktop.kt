@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui

import dev.bnorm.storyboard.easel.isEnterKey
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.shortcut.HeldKeyLatch
import dev.sebastiano.ciacola.ui.shortcut.releasesHeldKey
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent

/**
 * A composite widget that takes one Tab stop: the group holds focus, the arrow keys move a
 * highlighted item, and `Enter` or `Space` activates it. [current] is the highlighted item and
 * [hasFocus] says whether the group holds focus, so the item can draw its ring.
 */
@Stable
class RovingFocusState {
    var current by mutableIntStateOf(0)
    var hasFocus by mutableStateOf(false)
        internal set

    /** Tells a new press of the group's keys from the repeats of a held one. */
    internal val heldKey = HeldKeyLatch()

    /** The item keys that [current] refers to. They change only after a frame is applied, never while composing. */
    private var lastKeys: List<Any>? = null

    /**
     * Where [current] lands when the items change to [keys]: on the item it highlighted, or clamped
     * to the new range when that item is gone. It only reads, so composition can call it.
     */
    fun reconciled(keys: List<Any>): Int {
        val previous = lastKeys
        if (previous == null || previous == keys) return current
        val kept = previous.getOrNull(current)?.let(keys::indexOf) ?: -1
        return if (kept >= 0) kept else current.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
    }

    /**
     * Moves [current] to [reconciled] for [keys] and remembers [keys]. It writes state, so never call
     * it while composing: [rovingFocusGroup] calls it after each frame is applied (#228).
     */
    fun reconcile(keys: List<Any>) {
        val next = reconciled(keys)
        lastKeys = keys
        if (next != current) current = next
    }
}

@Composable
fun rememberRovingFocusState(): RovingFocusState = remember { RovingFocusState() }

/**
 * Makes this node the single Tab stop of a composite widget of [count] items laid out in rows of
 * [columns]. On focus the highlight starts at [startIndex]; the arrow keys move it (skipping items
 * [isItemEnabled] rejects), `Home` and `End` jump to the ends, and `Enter` or `Space` calls
 * [onActivate] with the highlighted item, once per press as a button does. [onOtherKey] sees those
 * key-downs first, such as `Left` and `Right` in a one-column tree, and returns `true` for the ones
 * it handled. Keys that [leavesKey] accepts are not claimed at all: they reach the outer keymap
 * bindings, as they would from any other focused control (for example, a track list leaves `Space`
 * to play and pause).
 *
 * The group claims these keys only while it has focus itself. When a control inside the group has
 * focus (a confirmation button, a rename field, a reset dot), the keys go to that control.
 *
 * Pass [itemKeys] (one stable key per item) when the items can change while the group holds focus:
 * the highlight then stays on the same item, or is clamped when that item is gone. The highlight
 * moves once the frame is applied; read [RovingFocusState.reconciled] to know where it lands while
 * composing. Without keys, a
 * highlight past the end is clamped on the next key press. `Enter` and `Space` never activate an
 * index outside `0 until count`.
 *
 * The group's state description names the highlighted item and its position, for example
 * "Center, 5 of 9", so a screen reader announces each move. It reads [RovingFocusState.current]
 * when the modifier is built, so build it in composition.
 */
fun Modifier.rovingFocusGroup(
    state: RovingFocusState,
    count: Int,
    name: String,
    columns: Int = count,
    enabled: Boolean = true,
    startIndex: () -> Int = { 0 },
    isItemEnabled: (Int) -> Boolean = { true },
    onOtherKey: (KeyEvent) -> Boolean = { false },
    leavesKey: (KeyEvent) -> Boolean = { false },
    itemKeys: List<Any>? = null,
    itemLabel: (Int) -> String,
    onActivate: (index: Int, event: KeyEvent) -> Unit,
): Modifier {
    // Composition only reads where the highlight lands; the node moves it once the frame is applied (#228).
    val current = if (itemKeys != null) state.reconciled(itemKeys) else state.current
    val position = if (current in 0 until count) "${itemLabel(current)}, ${current + 1} of $count" else null
    val keysNode = if (itemKeys != null) RovingFocusKeysElement(state, itemKeys) else Modifier
    return then(keysNode).rovingFocusGroupNode(state, count, name, position, columns, enabled, startIndex, isItemEnabled, onOtherKey, leavesKey, onActivate)
}

private fun Modifier.rovingFocusGroupNode(
    state: RovingFocusState,
    count: Int,
    name: String,
    position: String?,
    columns: Int,
    enabled: Boolean,
    startIndex: () -> Int,
    isItemEnabled: (Int) -> Boolean,
    onOtherKey: (KeyEvent) -> Boolean,
    leavesKey: (KeyEvent) -> Boolean,
    onActivate: (index: Int, event: KeyEvent) -> Unit,
): Modifier = this
    .onFocusChanged { focus ->
        if (focus.isFocused && !state.hasFocus) {
            val start = startIndex().takeIf { it in 0 until count && isItemEnabled(it) }
            state.current = start ?: (0 until count).firstOrNull(isItemEnabled) ?: 0
        }
        state.hasFocus = focus.isFocused
    }
    .releasesHeldKey(state.heldKey)
    // The group owns its keys while focused, ahead of keymap commands: the arrows (even the ones that
    // do not move, so they never reach outer handlers such as stage nudging), Home, End, Enter and Space.
    // Only while the group node itself is focused: the claim stays registered while a child of the group
    // has focus (a confirmation button, a rename field), and those keys belong to that child.
    .claimKeyEvent(matcher = { event -> state.hasFocus && count > 0 && event.isRovingFocusKey() && !leavesKey(event) }) { event ->
        // Many items are toggles. A held Enter or Space must not flip one on every repeat; the arrows repeat.
        val isRepeat = state.heldKey.isRepeat(event)
        if (onOtherKey(event)) return@claimKeyEvent
        // The items can shrink while the group holds focus; never act on an index past the end.
        if (state.current !in 0 until count) state.current = state.current.coerceIn(0, count - 1)
        val step = when (event.key) {
            Key.DirectionLeft -> if (columns > 1) -1 else null
            Key.DirectionRight -> if (columns > 1) 1 else null
            Key.DirectionUp -> if (count > columns) -columns else null
            Key.DirectionDown -> if (count > columns) columns else null
            else -> null
        }
        when {
            step != null -> moveTo(state, state.current + step, step, count, isItemEnabled)
            event.key == Key.MoveHome -> moveTo(state, 0, 1, count, isItemEnabled)
            event.key == Key.MoveEnd -> moveTo(state, count - 1, -1, count, isItemEnabled)
            event.key.isEnterKey() || event.key == Key.Spacebar ->
                if (!isRepeat && isItemEnabled(state.current)) onActivate(state.current, event)
        }
    }
    .focusable(enabled = enabled && count > 0)
    .semantics {
        contentDescription = name
        if (position != null) stateDescription = position
    }
    .selectableGroup()

/** Moves to the first enabled item from [target] in the direction of [step], staying in range. */
private fun moveTo(state: RovingFocusState, target: Int, step: Int, count: Int, isItemEnabled: (Int) -> Boolean) {
    var i = target
    val direction = if (step < 0) -1 else 1
    while (i in 0 until count) {
        if (isItemEnabled(i)) {
            state.current = i
            return
        }
        i += if (kotlin.math.abs(step) > 1) step else direction
    }
}

/**
 * An item of a [rovingFocusGroup]: never a Tab stop of its own, and ringed in [ringColor] (see
 * [rememberAccessibleFocusRingColor]) while the group holds focus and [index] is the highlighted item.
 */
fun Modifier.rovingFocusItem(
    state: RovingFocusState,
    index: Int,
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    strokeWidth: Dp = 2.dp,
): Modifier = this
    .focusProperties { canFocus = false }
    .accessibleFocusRing(state.hasFocus && state.current == index, ringColor, cornerRadius, strokeWidth)

/**
 * Like [rovingFocusItem], for an item that already knows whether it shows the ring. An item in a long
 * list picks [showRing] out of [RovingFocusState] with a `derivedStateOf`, so a move of the ring
 * recomposes the two items it moves between, not every item.
 */
fun Modifier.rovingFocusItem(
    showRing: Boolean,
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    strokeWidth: Dp = 2.dp,
): Modifier = this
    .focusProperties { canFocus = false }
    .accessibleFocusRing(showRing, ringColor, cornerRadius, strokeWidth)

private val RovingFocusKeys = setOf(
    Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
    Key.MoveHome, Key.MoveEnd, Key.Enter, Key.NumPadEnter, Key.Spacebar,
)

/** A key-down of [RovingFocusKeys] without Alt, Ctrl or Meta (Shift is allowed). */
private fun KeyEvent.isRovingFocusKey(): Boolean =
    type == KeyEventType.KeyDown && !isAltPressed && !isCtrlPressed && !isMetaPressed && key in RovingFocusKeys

/** Moves the highlight of [state] to follow [keys] when the node is applied, not while composing (#228). */
private class RovingFocusKeysElement(
    private val state: RovingFocusState,
    private val keys: List<Any>,
) : ModifierNodeElement<RovingFocusKeysNode>() {
    override fun create(): RovingFocusKeysNode {
        state.reconcile(keys)
        return RovingFocusKeysNode()
    }

    override fun update(node: RovingFocusKeysNode) {
        state.reconcile(keys)
    }

    override fun equals(other: Any?): Boolean =
        other is RovingFocusKeysElement && other.state === state && other.keys == keys

    override fun hashCode(): Int = 31 * System.identityHashCode(state) + keys.hashCode()
}

private class RovingFocusKeysNode : Modifier.Node()
