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

    /** The item keys the group saw last, to keep [current] on the same item when the items change. */
    private var lastKeys: List<Any>? = null

    /**
     * Keeps [current] on the item it highlighted when the items change under it, for example rows
     * that come and go while the group holds focus. If that item is gone, [current] is clamped to the
     * new range. [rovingFocusGroup] calls it with its `itemKeys`; call it earlier in composition
     * when items draw their highlight before the group's modifier is built.
     */
    fun reconcile(keys: List<Any>) {
        val previous = lastKeys
        lastKeys = keys
        if (previous == null || previous == keys) return
        val kept = previous.getOrNull(current)?.let(keys::indexOf) ?: -1
        val next = if (kept >= 0) kept else current.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
        if (next != current) current = next
    }
}

@Composable
fun rememberRovingFocusState(): RovingFocusState = remember { RovingFocusState() }

/**
 * Makes this node the single Tab stop of a composite widget of [count] items laid out in rows of
 * [columns]. On focus the highlight starts at [startIndex]; the arrow keys move it (skipping items
 * [isItemEnabled] rejects), `Home` and `End` jump to the ends, and `Enter` or `Space` calls
 * [onActivate] with the highlighted item. [onOtherKey] sees those key-downs first, such as `Left` and
 * `Right` in a one-column tree, and returns `true` for the ones it handled. Keys that [leavesKey]
 * accepts are not claimed at all: they reach the outer keymap bindings, as they would from any other
 * focused control (for example, a track list leaves `Space` to play and pause).
 *
 * Pass [itemKeys] (one stable key per item) when the items can change while the group holds focus:
 * the highlight then stays on the same item, or is clamped when that item is gone. Without keys, a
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
    if (itemKeys != null) state.reconcile(itemKeys)
    val current = state.current
    val position = if (current in 0 until count) "${itemLabel(current)}, ${current + 1} of $count" else null
    return rovingFocusGroupNode(state, count, name, position, columns, enabled, startIndex, isItemEnabled, onOtherKey, leavesKey, onActivate)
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
    // The group owns its keys while focused, ahead of keymap commands: the arrows (even the ones that
    // do not move, so they never reach outer handlers such as stage nudging), Home, End, Enter and Space.
    .claimKeyEvent(matcher = { event -> count > 0 && event.isRovingFocusKey() && !leavesKey(event) }) { event ->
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
                if (isItemEnabled(state.current)) onActivate(state.current, event)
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

private val RovingFocusKeys = setOf(
    Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
    Key.MoveHome, Key.MoveEnd, Key.Enter, Key.NumPadEnter, Key.Spacebar,
)

/** A key-down of [RovingFocusKeys] without Alt, Ctrl or Meta (Shift is allowed). */
private fun KeyEvent.isRovingFocusKey(): Boolean =
    type == KeyEventType.KeyDown && !isAltPressed && !isCtrlPressed && !isMetaPressed && key in RovingFocusKeys
