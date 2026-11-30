package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

data class LayerRowModel(val id: String, val slideId: String, val displayName: String, val depth: Int)

@Composable
fun CompactLayersList(
    rows: List<LayerRowModel>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { ev ->
                when (ev.key) {
                    Key.DirectionDown, Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight -> true
                    else -> false
                }
            },
    ) {
        items(rows, key = { it.id }) { row ->
            ContextMenuArea(items = { listOf(ContextMenuItem("Delete") { onDelete(row.id) }) }) {
                Tooltip(tooltip = { Text("${row.slideId}:${row.id}") }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(row.id) }
                            .padding(start = (row.depth * 12).dp, top = 3.dp, bottom = 3.dp),
                    ) {
                        Text(row.displayName)
                    }
                }
            }
        }
    }
}
