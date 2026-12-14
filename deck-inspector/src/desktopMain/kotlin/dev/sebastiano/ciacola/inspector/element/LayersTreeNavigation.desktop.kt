@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.StudioMotionValues
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import org.jetbrains.jewel.ui.component.SpeedSearchScope
import org.jetbrains.jewel.ui.component.SpeedSearchState

/**
 * The IDs of the containers that hold [nodeId] in [nodes], outermost first, or `null` when no node
 * has that ID. A top-level node has no ancestors.
 */
internal fun layerAncestorIds(nodes: List<NodeSpec>, nodeId: String): List<String>? {
    for (node in nodes) {
        if (node.id == nodeId) return emptyList()
        val inner = layerAncestorIds(node.children, nodeId) ?: continue
        return listOf(node.id) + inner
    }
    return null
}

/**
 * `Left` and `Right` on the highlighted Layers row, as in an IntelliJ tree. `Right` expands a
 * collapsed group, then goes to its first layer. `Left` collapses an expanded group, then goes to
 * the parent group. Returns `true` when the key did something.
 */
internal fun layersTreeHorizontalKey(
    key: Key,
    rows: List<LayerRow>,
    roving: RovingFocusState,
    collapsed: SnapshotStateMap<String, Boolean>,
): Boolean {
    val index = roving.current
    val row = rows.getOrNull(index) ?: return false
    val isCollapsed = collapsed[row.node.id] == true
    when (key) {
        Key.DirectionRight -> when {
            !row.hasChildren -> return false
            isCollapsed -> collapsed[row.node.id] = false
            else -> roving.current = index + 1
        }
        Key.DirectionLeft -> when {
            row.hasChildren && !isCollapsed -> collapsed[row.node.id] = true
            else -> {
                val parent = (index - 1 downTo 0).firstOrNull { rows[it].depth < row.depth } ?: return false
                roving.current = parent
            }
        }
        else -> return false
    }
    return true
}

/**
 * Gives the Layers tree the keyboard when a row is clicked, as IntelliJ's Project tree does (#167):
 * the clicked row takes the ring, and the arrows then move through the rows. The stage gets the
 * keyboard back when the user clicks it.
 */
@Stable
internal class LayersClickFocus {
    val requester = FocusRequester()

    /** The row a click focused while the tree did not hold focus, for the tree's start index. */
    private var clickedRow: Int? = null

    /** Highlights the row at [index] and focuses the tree, if it does not hold focus yet. */
    fun focusRow(index: Int, roving: RovingFocusState) {
        roving.current = index
        if (roving.hasFocus) return
        // The tree's focus callback picks its start row when focus arrives, which can be after this
        // call. Without this, it would start on the primary selection, not on the clicked row.
        clickedRow = index
        if (runCatching { requester.requestFocus() }.isFailure) clickedRow = null
    }

    /** The row a click just focused, once, or `null` when focus came another way (Tab). */
    fun takeClickedRow(): Int? = clickedRow.also { clickedRow = null }
}

/**
 * While the speed search shows text, `Down` and `Up` go to the next and previous matching row, as in
 * an IntelliJ tree. Returns `true` when the key was one of them.
 */
internal fun SpeedSearchState.moveToMatch(key: Key, roving: RovingFocusState): Boolean {
    if (!isVisible || searchText.isEmpty()) return false
    val matches = matchingIndexes
    val next = when (key) {
        Key.DirectionDown -> matches.firstOrNull { it > roving.current }
        Key.DirectionUp -> matches.lastOrNull { it < roving.current }
        else -> return false
    }
    if (next != null) roving.current = next
    return true
}

/** A key-down that types a character into the speed search: no Ctrl, Meta or Alt, and not `Space`. */
private fun KeyEvent.typesSearchCharacter(): Boolean {
    if (type != KeyEventType.KeyDown || isCtrlPressed || isMetaPressed || isAltPressed) return false
    if (key == Key.Spacebar || key.isEnterKey() || key == Key.Tab) return false
    // Keys that type nothing (F10, Shift alone) carry AWT's CHAR_UNDEFINED, not a character.
    val code = utf16CodePoint
    return code > 0x20 && code != 0x7F && code != java.awt.event.KeyEvent.CHAR_UNDEFINED.code && !Character.isISOControl(code)
}

private val SearchEditKeys = setOf(Key.Backspace, Key.Delete, Key.Escape)

/**
 * Gives typed characters to [scope]'s speed search while the Layers tree holds focus. They come
 * before the keymap, so a typed `K` finds a layer instead of playing the timeline. `Backspace`,
 * `Delete` and `Esc` belong to the search only while it shows: the first `Esc` clears it, the next
 * one reaches the Studio Esc chain. A held `Esc` is one press (#513): [escapeLatch] keeps its
 * auto-repeats from the Esc chain until the key-up, like the keymap's `OnceUntilRelease`. The arrows,
 * `Home`, `End`, `Enter` and `Space` stay with the tree's own keys. While [enabled] is `false` (a
 * layer's name is being edited in place), every key goes to the focused field.
 */
internal fun Modifier.layersSpeedSearchKeys(
    scope: SpeedSearchScope,
    escapeLatch: EscapeHoldLatch,
    enabled: () -> Boolean = { true },
): Modifier =
    // Key claims see only key-downs: the key-up that ends a held Esc comes through Compose.
    onPreviewKeyEvent { event ->
        if (enabled() && event.type == KeyEventType.KeyUp && event.key == Key.Escape) escapeLatch.isHeldRepeat(event) else false
    }.claimKeyEvent(
        matcher = { event ->
            enabled() && (event.typesSearchCharacter() ||
                (event.type == KeyEventType.KeyDown && event.key == Key.Escape && escapeLatch.isLatched) ||
                (event.type == KeyEventType.KeyDown && scope.speedSearchState.isVisible && event.key in SearchEditKeys))
        },
    ) { event ->
        if (event.key != Key.Escape) {
            scope.processKeyEvent(event)
        } else if (!escapeLatch.isHeldRepeat(event)) {
            scope.processKeyEvent(event)
            escapeLatch.latch()
        }
    }

/**
 * Feeds the row names to [speedSearch] and moves the tree's highlight to a matching row as the search
 * text changes: it stays on the highlighted row while that row matches, or goes to the first match at
 * or after it, wrapping to the top.
 */
@Composable
internal fun LayersSpeedSearchSync(speedSearch: SpeedSearchState, rowNames: List<String>, roving: RovingFocusState) {
    val names = remember { MutableStateFlow<List<String?>>(emptyList()) }
    SideEffect { names.value = rowNames }
    LaunchedEffect(speedSearch) {
        // Matching runs on the UI dispatcher: a slide has at most a few hundred layer names.
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        speedSearch.attach(names, dispatcher)
    }
    LaunchedEffect(speedSearch, roving) {
        snapshotFlow { speedSearch.matchingIndexes }.collect { matches ->
            if (!speedSearch.isVisible || matches.isEmpty() || roving.current in matches) return@collect
            roving.current = matches.firstOrNull { it > roving.current } ?: matches.first()
        }
    }
}

/**
 * Scrolls the highlighted row fully into view while the tree holds focus: on each arrow move, a
 * speed search match, and when focus comes back after the list was scrolled away. Focus belongs to
 * the list, not to the row, so Compose does not bring the row into view by itself.
 */
@Composable
internal fun RevealHighlightedLayer(roving: RovingFocusState, listState: LazyListState, rowPx: Int, motion: StudioMotionValues) {
    LaunchedEffect(roving.current, roving.hasFocus) {
        if (roving.hasFocus) listState.revealRow(roving.current, rowPx, motion)
    }
}

/**
 * Keeps the tree on the stage selection (#167): when the primary selection changes while the tree
 * does not hold focus, the tree expands the groups that hide the selected layer, highlights its row
 * and scrolls it into view. While the tree holds focus, its own keys drive the selection instead.
 */
@Composable
internal fun RevealSelectedLayer(
    controller: DocumentElementInspectorController,
    rows: State<List<LayerRow>>,
    collapsed: SnapshotStateMap<String, Boolean>,
    roving: RovingFocusState,
    listState: LazyListState,
    rowPx: Int,
    motion: StudioMotionValues,
) {
    // The tree makes new rows and a new collapsed set for each slide but keeps this effect, so it
    // reads the current slide's state, not the state of the slide it started on.
    val currentMotion by rememberUpdatedState(motion)
    val currentRows by rememberUpdatedState(rows)
    val currentCollapsed by rememberUpdatedState(collapsed)
    val currentRoving by rememberUpdatedState(roving)
    LaunchedEffect(controller, listState) {
        snapshotFlow { controller.selectedNodeId }.collect { id ->
            val roving = currentRoving
            if (id == null || roving.hasFocus) return@collect
            val nodes = controller.activeSlide()?.nodes ?: return@collect
            val collapsed = currentCollapsed
            layerAncestorIds(nodes, id)?.forEach { ancestor -> if (collapsed[ancestor] == true) collapsed[ancestor] = false }
            val index = currentRows.value.indexOfFirst { it.node.id == id }
            if (index < 0) return@collect
            roving.current = index
            // The list lays the new rows out on the next frame.
            snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > index }
            listState.revealRow(index, rowPx, currentMotion)
        }
    }
}

/**
 * Scrolls the least distance that shows the whole row at [index]: by its overhang when it is cut at
 * an edge, or straight to it (at the top or bottom edge, whichever is nearer) when it is out of view.
 */
internal suspend fun LazyListState.revealRow(index: Int, rowPx: Int, motion: StudioMotionValues) {
    val info = layoutInfo
    if (index !in 0 until info.totalItemsCount) return
    val start = info.viewportStartOffset
    val end = info.viewportEndOffset
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    if (item != null) {
        val delta = when {
            item.offset < start -> (item.offset - start).toFloat()
            item.offset + item.size > end -> (item.offset + item.size - end).toFloat()
            else -> return
        }
        if (motion.isReduced) scrollBy(delta) else animateScrollBy(delta, motion.layout)
        return
    }
    val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
    val rowsInView = ((end - start) / rowPx.coerceAtLeast(1)).coerceAtLeast(1)
    scrollToItem(if (index < first) index else (index - rowsInView + 1).coerceAtLeast(0))
}
