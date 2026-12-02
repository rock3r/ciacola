package dev.sebastiano.ciacola.ui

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
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
}

@Composable
fun rememberRovingFocusState(): RovingFocusState = remember { RovingFocusState() }

/**
 * Makes this node the single Tab stop of a composite widget of [count] items laid out in rows of
 * [columns]. On focus the highlight starts at [startIndex]; the arrow keys move it (skipping items
 * [isItemEnabled] rejects), `Home` and `End` jump to the ends, and `Enter` or `Space` calls
 * [onActivate] with the highlighted item. [onOtherKey] sees the remaining key-down events, such as
 * `Left` and `Right` in a one-column tree, before they are handled here.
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
    itemLabel: (Int) -> String,
    onActivate: (index: Int, event: KeyEvent) -> Unit,
): Modifier {
    val current = state.current
    val position = if (current in 0 until count) "${itemLabel(current)}, ${current + 1} of $count" else null
    return rovingFocusGroupNode(state, count, name, position, columns, enabled, startIndex, isItemEnabled, onOtherKey, onActivate)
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
    onActivate: (index: Int, event: KeyEvent) -> Unit,
): Modifier = this
    .onFocusChanged { focus ->
        if (focus.isFocused && !state.hasFocus) {
            val start = startIndex().takeIf { it in 0 until count && isItemEnabled(it) }
            state.current = start ?: (0 until count).firstOrNull(isItemEnabled) ?: 0
        }
        state.hasFocus = focus.isFocused
    }
    .onKeyEvent { event ->
        if (count == 0 || event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) return@onKeyEvent false
        val keyDown = event.type == KeyEventType.KeyDown
        if (keyDown && onOtherKey(event)) return@onKeyEvent true
        val step = when (event.key) {
            Key.DirectionLeft -> if (columns > 1) -1 else null
            Key.DirectionRight -> if (columns > 1) 1 else null
            Key.DirectionUp -> if (count > columns) -columns else null
            Key.DirectionDown -> if (count > columns) columns else null
            else -> null
        }
        when {
            step != null -> {
                if (keyDown) moveTo(state, state.current + step, step, count, isItemEnabled)
                true
            }
            event.key == Key.MoveHome -> {
                if (keyDown) moveTo(state, 0, 1, count, isItemEnabled)
                true
            }
            event.key == Key.MoveEnd -> {
                if (keyDown) moveTo(state, count - 1, -1, count, isItemEnabled)
                true
            }
            event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar -> {
                if (keyDown && isItemEnabled(state.current)) onActivate(state.current, event)
                true
            }
            // Keep the other arrows from reaching outer handlers, such as stage nudging.
            event.key == Key.DirectionLeft || event.key == Key.DirectionRight ||
                event.key == Key.DirectionUp || event.key == Key.DirectionDown -> true
            else -> false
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
fun Modifier.rovingFocusItem(state: RovingFocusState, index: Int, ringColor: Color, cornerRadius: Dp = 4.dp): Modifier = this
    .focusProperties { canFocus = false }
    .accessibleFocusRing(state.hasFocus && state.current == index, ringColor, cornerRadius)
