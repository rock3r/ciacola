@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * A click on a track row, or `Enter` on the highlighted row of the track list: select the row (a loop
 * row selects its loop) and tell the host, which opens the Animate pane.
 */
internal fun DocumentTimelineController.activateTrackRow(row: TimelineTrackRow, ref: DocumentTimelineTrackRef?) {
    if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
        selectLoop(ref.loopId)
    } else {
        selectTrack(row.trackId, row.blocks.firstOrNull()?.id)
    }
    onPointerSelection?.invoke()
}

/**
 * The row the selection shows, or -1. A row selects either its track or, for a loop row, its loop
 * ([activateTrackRow]), so both resolve here; `Up` and `Down` step on from that row.
 */
internal fun List<TimelineTrackRow>.indexOfSelectedRow(
    selection: DocumentTimelineSelection,
    refs: Map<String, DocumentTimelineTrackRef>,
): Int = when (selection) {
    is DocumentTimelineSelection.Track -> indexOfRowShowing(selection.trackId)
    is DocumentTimelineSelection.Loop ->
        indexOfFirst { (refs[it.trackId] as? DocumentTimelineTrackRef.LoopTrackBar)?.loopId == selection.loopId }
    else -> -1
}

/**
 * Makes the track list one Tab stop (#510). Its highlighted row follows the selection: `Up` / `Down`
 * ([StudioActions.TimelineNextTrack], [StudioActions.TimelinePreviousTrack]) call [onStepRow] to select
 * the next or previous row and move the highlight with it, and `Enter` does what a click on the
 * highlighted row does. `Space` plays and pauses ([StudioActions.PlayPause]), and `Left`, `Right`,
 * `Home` and `End` move the playhead through the outer keymap bindings.
 *
 * These keymap bindings act only while the list itself holds focus ([RovingFocusState.hasFocus]), not
 * while a control inside it does: a focused "Clear search" button keeps `Space`, and the window's own
 * `Space` does not take it either. `Up` and `Down` are also off while [textInputHasFocus].
 */
internal fun Modifier.trackListFocusGroup(
    controller: DocumentTimelineController,
    roving: RovingFocusState,
    /** The list's items, in order, and their keys. */
    items: List<TimelineTrackListItem>,
    rowKeys: List<String>,
    /**
     * The rows with their times, and the refs of their tracks. Read when a key is handled, never here:
     * a re-plan that only moves bars must not recompose the list's host.
     */
    rows: () -> List<TimelineTrackRow>,
    refs: () -> Map<String, DocumentTimelineTrackRef>,
    textInputHasFocus: Boolean,
    onStepRow: (delta: Int) -> Unit,
): Modifier = this
    .observedShortcuts(TrackListBindings, TrackListKeys(controller, roving, textInputHasFocus, onStepRow))
    .rovingFocusGroup(
        state = roving,
        count = rowKeys.size,
        name = "Tracks",
        columns = 1,
        startIndex = { rows().indexOfSelectedRow(controller.selection, refs()).takeIf { it >= 0 } ?: roving.current },
        leavesKey = { event -> !event.key.isEnterKey() },
        // The rows change under the focused list when the playhead moves to another slide: keep the
        // highlight on the same track, or clamp it when that track is gone.
        itemKeys = rowKeys,
        itemLabel = { items.getOrNull(it)?.view?.name.orEmpty() },
    ) { index, _ ->
        val row = rows().getOrNull(index) ?: return@rovingFocusGroup
        controller.activateTrackRow(row, refs()[row.trackId])
    }

/**
 * The inputs of the track list's keymap bindings. The bindings read [RovingFocusState.hasFocus] in
 * their nodes, so a focus change inside the list does not recompose it.
 */
private data class TrackListKeys(
    val controller: DocumentTimelineController,
    val roving: RovingFocusState,
    val textInputHasFocus: Boolean,
    val onStepRow: (delta: Int) -> Unit,
) {
    /** The list itself holds focus, not a control inside it. */
    val listFocused: Boolean get() = roving.hasFocus
}

private val TrackListBindings: List<ObservedShortcut<TrackListKeys>> = listOf(
    ObservedShortcut(StudioActions.TimelineNextTrack, enabled = { it.listFocused && !it.textInputHasFocus }) { it.onStepRow(+1) },
    ObservedShortcut(StudioActions.TimelinePreviousTrack, enabled = { it.listFocused && !it.textInputHasFocus }) { it.onStepRow(-1) },
    // While a control inside the list has focus, the disabled binding also hides the outer `Space`
    // bindings, so the control gets the key.
    ObservedShortcut(
        StudioActions.PlayPause,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        blocksOuterBindings = { true },
        enabled = { it.listFocused },
    ) { it.controller.togglePlayback() },
)

/**
 * Scrolls the highlighted row fully into view while the track list holds focus: when Tab brings focus
 * back after the list was scrolled away, and on each arrow move. Focus belongs to the list, not to the
 * row, so Compose does not bring the row into view by itself. The scroll is instant, as in a desktop
 * list (#214).
 */
@Composable
internal fun RevealRovingTrackRow(roving: RovingFocusState, listState: LazyListState) {
    LaunchedEffect(roving.current, roving.hasFocus) {
        if (!roving.hasFocus) return@LaunchedEffect
        listState.revealItemInstantly(roving.current)
    }
}

/**
 * Brings item [index] fully into view at once, and scrolls only as far as it must: a row below the
 * viewport ends at its bottom edge, a row above it starts at its top edge, and a row already in full
 * view does not move. Keyboard and selection moves in the track list use this, so the row the user
 * moved to is on screen in the same frame (#214). Scrolls that follow playback keep their own path.
 */
internal suspend fun LazyListState.revealItemInstantly(index: Int) {
    if (index < 0) return
    // A list that was just composed has no layout yet, so its item count reads 0. Wait for the first
    // layout instead of dropping the reveal: a panel that opens with a selection reveals its row.
    if (layoutInfo.totalItemsCount == 0) snapshotFlow { layoutInfo.totalItemsCount }.first { it > 0 }
    val info = layoutInfo
    if (index !in 0 until info.totalItemsCount) return
    val viewportStart = info.viewportStartOffset
    val viewportEnd = info.viewportEndOffset
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    if (item != null) {
        val start = item.offset
        val end = item.offset + item.size
        when {
            start < viewportStart || end - start > viewportEnd - viewportStart -> scrollBy((start - viewportStart).toFloat())
            end > viewportEnd -> scrollBy((end - viewportEnd).toFloat())
        }
        return
    }
    val firstVisible = info.visibleItemsInfo.firstOrNull()?.index ?: 0
    scrollToItem(index)
    if (index < firstVisible) return
    // The row was below the viewport. It is now at the top edge, or lower when the list ends soon
    // after it, so move it down until its end meets the bottom edge.
    val placed = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val gap = layoutInfo.viewportEndOffset - (placed.offset + placed.size)
    if (gap > 0 && placed.size <= layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset) scrollBy(-gap.toFloat())
}
