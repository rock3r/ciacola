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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
 * its keys in muted info text. The search field takes focus when the panel opens.
 */
@Composable
fun KeyboardShortcutsPanel(rows: List<ShortcutReferenceRow>, modifier: Modifier = Modifier) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState())
    val query = searchState.textFieldState.text.toString()
    val visible = remember(rows, query) { StudioShortcutReference.filter(rows, query) }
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
                    for ((context, group) in visible.groupBy { it.context }) {
                        item(key = "header-$context") {
                            GroupHeader(context, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                        }
                        items(group, key = { "row-$context-${it.title}" }) { row -> ShortcutRow(row) }
                    }
                }
            }
        }
    }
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
