package dev.sebastiano.ciacola.review

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.StudioMotionValues
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.studioScrollToItem
import androidx.compose.ui.focus.FocusRequester

/**
 * Focus for the Review panel's comments list, which is one Tab stop with roving focus inside. A
 * click on a card makes that card the current one and focuses the list, so the arrows and typing
 * carry on from there.
 */
internal class ReviewListClickFocus {
    val requester = FocusRequester()

    /** The card a click focused while the list did not hold focus, for the list's start index. */
    private var clickedIndex: Int? = null

    /** Makes the card at [index] the current one and focuses the list, if it does not hold focus yet. */
    fun focusItem(index: Int, roving: RovingFocusState) {
        roving.current = index
        if (roving.hasFocus) return
        // The list's focus callback picks its start card when focus arrives, which can be after
        // this call. Without this, it would start on the first card, not on the clicked one.
        clickedIndex = index
        if (runCatching { requester.requestFocus() }.isFailure) clickedIndex = null
    }

    /** The card a click just focused, once, or `null` when focus came another way (Tab). */
    fun takeClickedIndex(): Int? = clickedIndex.also { clickedIndex = null }
}

/** Scrolls the current comment into view while the list holds focus and the arrows move it. */
@Composable
internal fun RevealCurrentComment(roving: RovingFocusState, listState: LazyListState, motion: StudioMotionValues) {
    LaunchedEffect(roving.current, roving.hasFocus) {
        if (!roving.hasFocus) return@LaunchedEffect
        val index = roving.current
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
        val fullyVisible = item != null &&
            item.offset >= info.viewportStartOffset &&
            item.offset + item.size <= info.viewportEndOffset
        if (!fullyVisible) listState.studioScrollToItem(index, motion)
    }
}

/** The question on a card that asks whether to discard its comment. */
internal class DiscardConfirmation {
    var isOpen by mutableStateOf(false)
    var hasFocus by mutableStateOf(false)
}

/**
 * Closes [confirmation] for good when its comment is applied while it asks: there is no unapplied feedback to
 * discard then. When it had the keyboard, the list gets it back, as after a click on Keep.
 */
@Composable
internal fun CloseDiscardConfirmationWhenApplied(
    confirmation: DiscardConfirmation,
    isApplied: Boolean,
    onFocusList: () -> Unit,
) {
    // Read while composing: the confirmation loses the focus when it leaves the card in this frame.
    val hadFocus = remember(confirmation, isApplied) { confirmation.isOpen && confirmation.hasFocus }
    LaunchedEffect(confirmation, isApplied) {
        if (!isApplied || !confirmation.isOpen) return@LaunchedEffect
        confirmation.isOpen = false
        if (hadFocus) onFocusList()
    }
}

/** Opens a card's menu when Shift+F10 asks for the card with [id], under the card's top-left corner. */
@Composable
internal fun OpenCardMenuOnRequest(id: String, menuRequest: MutableState<String?>, menuState: ContextMenuState) {
    val density = LocalDensity.current
    LaunchedEffect(id, menuRequest) {
        snapshotFlow { menuRequest.value }.collect { requested ->
            if (requested != id) return@collect
            menuRequest.value = null
            val anchor = with(density) { Offset(24.dp.toPx(), 24.dp.toPx()) }
            menuState.status = ContextMenuState.Status.Open(Rect(anchor, Size.Zero))
        }
    }
}

/**
 * Every action a comment card offers, for its menu: the same as its buttons, so a keyboard user
 * reaches them all from the list's one Tab stop.
 */
internal fun reviewCardMenuEntries(
    item: SlideReviewComment,
    slideNumber: Int,
    canGoToSlide: Boolean,
    actions: PinActions,
    onJumpToSlide: () -> Unit,
    onCopyPrompt: () -> Unit,
    perform: (PinAction) -> Unit,
): () -> List<CiacolaContextMenuEntry> = {
    val tag = "ciacola-review-card-menu"
    joinContextMenuSections(
        listOf(
            listOfNotNull(
                actions.primary?.let { action ->
                    CiacolaContextMenuEntry.Action(action.label, testTag = "$tag-${action.name}-${item.id}") { perform(action) }
                },
                CiacolaContextMenuEntry.Action(
                    "Go to Slide $slideNumber",
                    enabled = canGoToSlide,
                    testTag = "$tag-jump-${item.id}",
                    onClick = onJumpToSlide,
                ),
                CiacolaContextMenuEntry.Action("Copy Prompt for Agent", testTag = "$tag-copy-${item.id}", onClick = onCopyPrompt),
            ),
            actions.overflow.map { action ->
                CiacolaContextMenuEntry.Action(action.label, testTag = "$tag-${action.name}-${item.id}") { perform(action) }
            },
        ),
    )
}
