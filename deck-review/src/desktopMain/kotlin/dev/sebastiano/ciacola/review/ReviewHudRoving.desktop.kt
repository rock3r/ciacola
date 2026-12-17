package dev.sebastiano.ciacola.review

import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup

/**
 * The controls of the two Review HUDs over the stage, with the name a screen reader reads for the
 * highlighted one. The Review mode HUD shows [Inspect] and [OpenPanel]; the floating Review HUD
 * shows [Inspect] and the statuses and toggles after it.
 */
internal enum class ReviewHudItem(val label: String) {
    Inspect("Inspect"),
    OpenPanel("Open panel"),
    Applying("Comments with the agent"),
    Timeline("Timeline"),
    NeedsAttention("Comments that need attention"),
    Applied("Applied comments"),
    Waiting("Waiting comments"),
    SendNow("Send now"),
    SetAgent("Set agent"),
}

/**
 * Makes this node the single Tab stop of a Review HUD that shows [items] (#240). The arrow keys,
 * `Home` and `End` move the highlight between the controls and skip one that [isEnabled] rejects,
 * and `Enter` or `Space` calls [onActivate] with the highlighted control.
 *
 * The group takes these keys only while it has focus itself. While the stage has focus, its own keys
 * (the arrows, `Delete`) keep working.
 *
 * When the group takes focus, the highlight starts on the control used last ([RovingFocusState.current]),
 * so Tab back into the HUD lands where the user left it. A HUD that leaves the composition (a mode
 * switch) starts again on its first control.
 */
internal fun Modifier.reviewHudGroup(
    state: RovingFocusState,
    items: List<ReviewHudItem>,
    name: String,
    isEnabled: (ReviewHudItem) -> Boolean = { true },
    onActivate: (ReviewHudItem) -> Unit,
): Modifier = rovingFocusGroup(
    state = state,
    count = items.size,
    name = name,
    startIndex = { state.current },
    isItemEnabled = { items.getOrNull(it)?.let(isEnabled) == true },
    itemKeys = items,
    itemLabel = { items.getOrNull(it)?.label.orEmpty() },
) { index, _ -> items.getOrNull(index)?.let(onActivate) }
