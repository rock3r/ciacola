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
import androidx.compose.foundation.lazy.items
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
            val listState = rememberLazyListState()
            VerticallyScrollableContainer(scrollState = listState, modifier = Modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 16.dp)) {
                    for ((context, group) in groups) {
                        item(key = "header-$context", contentType = "shortcut-group-header") {
                            GroupHeader(context, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() })
                        }
                        items(group, key = { "row-$context-${it.title}" }, contentType = { "shortcut-row" }) { row -> ShortcutRow(row) }
                    }
                }
            }
        }
    }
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
private fun ShortcutRow(row: ShortcutReferenceRow) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("ciacola-shortcuts-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.title, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Text(row.keys.joinToString(" / "), color = JewelTheme.globalColors.text.info)
    }
}
