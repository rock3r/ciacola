package dev.bnorm.storyboard.easel.overview

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

/**
 * Lets the user select several slides in the overview. The function says whether the keys held during
 * a click make it add or remove that one card, for example `⌘` on macOS and `Ctrl` elsewhere. With a
 * function here, `Shift` with a click or an arrow key also selects a range. `null` keeps one slide.
 */
val LocalOverviewSelectionToggle = compositionLocalOf<((PointerKeyboardModifiers) -> Boolean)?> { null }

/**
 * The slides selected together in the open overview, by the keys of [LocalOverviewSlideKeyProvider].
 *
 * After an edit, the host, the cards and the current slide change in different frames. So nothing here
 * waits for them: each reader asks with [among] which of the slides count for the deck that it knows.
 */
@Stable
class OverviewSelection internal constructor() {
    /**
     * What was selected, or empty when that was one slide. It can hold slides that the overview does not
     * show yet, or that are gone. Use [among] to show the selection or to act on it.
     */
    var keys: Set<Any> by mutableStateOf(emptySet())
        private set

    /** Where a range starts. It has a meaning only while several slides are selected. */
    private var anchor: Any? = null

    /**
     * The selected slides that are in [slides], when there are several and [current] is one of them. Else
     * it is empty: only the current slide is selected. So a selection that the current slide has left
     * has no effect, and it is back if the current slide comes back before the next selection.
     */
    fun among(slides: Collection<Any>, current: Any?): Set<Any> {
        val left = keys intersect slides.toSet()
        return if (current != null && current in left) left.ifSeveral() else emptySet()
    }

    /** Selects [slides] together. The caller moves the overview to one of them. The overview can get them later. */
    fun select(slides: Collection<Any>) {
        anchor = null
        keys = slides.toSet().ifSeveral()
    }

    /** Leaves only the current slide selected. Returns whether several were. */
    fun clear(): Boolean {
        val hadSeveral = keys.isNotEmpty()
        anchor = null
        keys = emptySet()
        return hadSeveral
    }

    /** Selects from the start of the range to [to]. [order] has every slide, and [current] is the current one. */
    internal fun extend(order: List<Any>, current: Any, to: Any) {
        val from = anchor?.takeIf { it in order && among(order, current).isNotEmpty() } ?: current
        val ends = listOf(order.indexOf(from), order.indexOf(to)).sorted()
        if (ends.first() < 0) return
        anchor = from
        keys = order.subList(ends.first(), ends.last() + 1).toSet().ifSeveral()
    }

    /** Adds [slide], or removes it unless it is the only one. Returns the slide that is the current one after that. */
    internal fun toggle(order: List<Any>, current: Any, slide: Any): Any {
        val selected = among(order, current).ifEmpty { setOf(current) }
        val next = when {
            slide !in selected -> slide
            selected.size == 1 -> return current
            slide != current -> current
            else -> {
                val removedAt = order.indexOf(slide)
                (selected - slide).minBy { abs(order.indexOf(it) - removedAt) }
            }
        }
        keys = (if (slide in selected) selected - slide else selected + slide).ifSeveral()
        anchor = next
        return next
    }

    private fun Set<Any>.ifSeveral(): Set<Any> = if (size > 1) this else emptySet()
}

/**
 * Selects with a click of the main button while `Shift` or a key of [LocalOverviewSelectionToggle] is
 * held. It takes the whole press before the card sees it, so the card is not also clicked or dragged.
 * [onSelect] gets `true` to add or remove the card, and `false` to select the range up to it.
 */
@Composable
internal fun Modifier.overviewSelectionClicks(enabled: Boolean, onSelect: (toggles: Boolean) -> Unit): Modifier {
    val isToggle = LocalOverviewSelectionToggle.current
    if (!enabled || isToggle == null) return this
    val currentIsToggle by rememberUpdatedState(isToggle)
    val currentOnSelect by rememberUpdatedState(onSelect)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            val modifiers = currentEvent.keyboardModifiers
            val toggles = currentIsToggle(modifiers)
            if (!toggles && !modifiers.isShiftPressed) return@awaitEachGesture
            down.consume()
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                    ?: return@awaitEachGesture
                change.consume()
                if (!change.pressed) {
                    if (!change.isOutOfBounds(size, Size.Zero)) currentOnSelect(toggles)
                    return@awaitEachGesture
                }
            }
        }
    }
}
