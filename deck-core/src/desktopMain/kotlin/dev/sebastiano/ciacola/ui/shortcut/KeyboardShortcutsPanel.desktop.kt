package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.input.key.onPreviewKeyEvent
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.RefocusClearedSearch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState

/**
 * Searchable list of every Studio shortcut, grouped by context: the action title in regular text and
 * its keys in muted info text. The search field takes focus when the panel opens. [queryState] holds
 * the search text, so the host can clear it with the first `Esc` ([escapeClearsQueryFirst]).
 */
@Composable
fun KeyboardShortcutsPanel(
    rows: List<ShortcutReferenceRow>,
    modifier: Modifier = Modifier,
    queryState: TextFieldState = rememberTextFieldState(),
) {
    val searchState = rememberSearchTextFieldState(queryState)
    val query = searchState.textFieldState.text.toString()
    val visible = remember(rows, query) { StudioShortcutReference.filter(rows, query) }
    // Grouped once per filter result, not on every recomposition of the panel (#235).
    val groups = remember(visible) { visible.groupBy { it.context } }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    RefocusClearedSearch(query, focusRequester)

    Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        NoTouchSelectionHandles {
            SearchTextField(
                state = searchState,
                placeholder = { Text("Search shortcuts") },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .testTag("ciacola-shortcuts-search"),
            )
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize().testTag("ciacola-shortcuts-empty"), contentAlignment = Alignment.Center) {
                Text(
                    text = "No shortcuts match “${query.trim()}”.",
                    color = JewelTheme.globalColors.text.info,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            ShortcutList(groups, query)
        }
    }
}

/**
 * The shortcuts, grouped by context, as one Tab stop: the arrow keys, `Home`, `End`, `Page Up` and
 * `Page Down` move a highlighted row and scroll it into view.
 */
@Composable
private fun ShortcutList(groups: Map<String, List<ShortcutReferenceRow>>, query: String) {
    val listState = rememberLazyListState()
    val roving = rememberRovingFocusState()
    val ringColor = rememberAccessibleFocusRingColor()
    val layout = remember(groups) { ShortcutListLayout(groups) }
    // A new search shows its first match, not the place the list was scrolled to before.
    LaunchedEffect(query) {
        if (!roving.hasFocus) listState.scrollToItem(0)
    }
    LaunchedEffect(layout, roving) {
        snapshotFlow { roving.current to roving.hasFocus }.collect { (row, focused) ->
            if (focused) listState.revealRow(layout, row)
        }
    }
    VerticallyScrollableContainer(scrollState = listState, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(end = 16.dp)
                .onPreviewKeyEvent { event -> pageThroughRows(event, roving, layout.rows.size, listState) }
                .rovingFocusGroup(
                    state = roving,
                    count = layout.rows.size,
                    name = "Keyboard shortcuts",
                    columns = 1,
                    itemKeys = layout.rowKeys,
                    itemLabel = { index -> layout.rows.getOrNull(index)?.let { "${it.title}, ${it.keys.joinToString(" / ")}" }.orEmpty() },
                    onActivate = { _, _ -> },
                )
                .testTag("ciacola-shortcuts-list"),
        ) {
            for ((context, group) in groups) {
                item(key = "header-$context", contentType = "shortcut-group-header") {
                    GroupHeader(context, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() })
                }
                val first = layout.firstRowOf.getValue(context)
                itemsIndexed(group, key = { _, row -> "row-$context-${row.title}" }, contentType = { _, _ -> "shortcut-row" }) { offset, row ->
                    val index = first + offset
                    val showRing by remember(roving, index) { derivedStateOf { roving.hasFocus && roving.current == index } }
                    ShortcutRow(row, Modifier.rovingFocusItem(showRing, ringColor))
                }
            }
        }
    }
}

/** Where each row of [groups] sits: its index among the rows, and its index among the list's items (headers included). */
private class ShortcutListLayout(groups: Map<String, List<ShortcutReferenceRow>>) {
    val rows: List<ShortcutReferenceRow> = groups.values.flatten()
    val rowKeys: List<Any> = groups.flatMap { (context, group) -> group.map { "row-$context-${it.title}" } }
    val firstRowOf: Map<String, Int>
    val itemIndexOfRow: IntArray
    val firstInGroup: BooleanArray

    init {
        val first = LinkedHashMap<String, Int>()
        val items = IntArray(rows.size)
        val starts = BooleanArray(rows.size)
        var row = 0
        var item = 0
        for ((context, group) in groups) {
            first[context] = row
            item++ // the group's header
            group.indices.forEach { offset ->
                items[row] = item++
                starts[row] = offset == 0
                row++
            }
        }
        firstRowOf = first
        itemIndexOfRow = items
        firstInGroup = starts
    }
}

/** Scrolls the least distance that shows row [row], with its group's header when it is the group's first row. */
private suspend fun LazyListState.revealRow(layout: ShortcutListLayout, row: Int) {
    val item = layout.itemIndexOfRow.getOrNull(row) ?: return
    if (layout.firstInGroup[row]) revealItem(item - 1)
    revealItem(item)
}

private suspend fun LazyListState.revealItem(index: Int) {
    val info = layoutInfo
    if (index !in 0 until info.totalItemsCount) return
    val start = info.viewportStartOffset
    val end = info.viewportEndOffset
    val visible = info.visibleItemsInfo
    val item = visible.firstOrNull { it.index == index }
    when {
        item == null -> {
            val first = visible.firstOrNull()?.index ?: 0
            val inView = visible.count { it.offset >= start && it.offset + it.size <= end }.coerceAtLeast(1)
            scrollToItem(if (index < first) index else (index - inView + 1).coerceAtLeast(0))
        }
        item.offset < start -> scrollBy((item.offset - start).toFloat())
        item.offset + item.size > end -> scrollBy((item.offset + item.size - end).toFloat())
    }
}

/** `Page Up` and `Page Down` move the highlight by the rows that fit in the list's viewport. */
private fun pageThroughRows(event: KeyEvent, roving: RovingFocusState, count: Int, listState: LazyListState): Boolean {
    if (!roving.hasFocus || count == 0 || event.type != KeyEventType.KeyDown) return false
    val direction = when (event.key) {
        Key.PageUp -> -1
        Key.PageDown -> 1
        else -> return false
    }
    val page = (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)
    roving.current = (roving.current + direction * page).coerceIn(0, count - 1)
    return true
}

/**
 * `Esc` in a dialog with a filter field (#513): the first press clears the filter, and only a press
 * with an empty filter closes the dialog through [close], on the key-up. A held `Esc` runs one
 * step: [latch] swallows its auto-repeats until the key-up. Returns whether it handled [event].
 */
fun escapeClearsQueryFirst(
    event: KeyEvent,
    queryState: TextFieldState,
    latch: EscapeHoldLatch,
    close: () -> Unit,
): Boolean {
    if (event.key != Key.Escape) return false
    if (latch.isHeldRepeat(event)) return true
    if (event.type == KeyEventType.KeyDown) {
        if (queryState.text.isNotEmpty()) {
            queryState.clearText()
            latch.latch()
        } else {
            // Close on the key-up, so a held Esc does not go on to the window below.
            latch.latch(onRelease = close)
        }
    }
    return true
}

@Composable
private fun ShortcutRow(row: ShortcutReferenceRow, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("ciacola-shortcuts-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.title, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Text(row.keys.joinToString(" / "), color = JewelTheme.globalColors.text.info)
    }
}
