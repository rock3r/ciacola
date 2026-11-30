package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

@Composable
fun NewElementInspectorPane(
    activeTab: String,
    onSelectTab: (String) -> Unit,
    nodeId: String,
    slideId: String,
    hasBuilds: Boolean,
    startMs: Int,
    onStartMsChange: (Int) -> Unit,
    onDeleteElement: () -> Unit,
    onCopyRawId: (String) -> Unit,
) {
    val palette = remember(JewelTheme.name) {
        if (JewelTheme.isDark) Color(0xFF1F232A) to Color(0xFF4C8DFF)
        else Color(0xFFF6F7F9) to Color(0xFF2563EB)
    }

    ContextMenuArea(
        items = { listOf(ContextMenuItem("Delete Build") { onDeleteElement() }) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(JewelTheme.globalColors.borders.normal)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Design", "Animate").forEach { tab ->
                    val selected = tab == activeTab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .border(1.dp, if (selected) palette.second else Color.Gray, RoundedCornerShape(6.dp))
                            .background(if (selected) palette.second.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onSelectTab(tab) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(tab)
                    }
                }
            }

            if (!hasBuilds) {
                Text(
                    text = "This element has no builds yet. Add a build in the timeline to animate it.",
                    color = Color(0xFF888888),
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("▾ Timing")
                    Box(modifier = Modifier.clickable { }.padding(4.dp)) { Text("…") }
                }
                var text by remember(startMs) { mutableStateOf(startMs.toString()) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Start")
                    BasicTextField(
                        value = text,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }.take(6)
                            text = digits
                            digits.toIntOrNull()?.let { onStartMsChange(it.coerceIn(0, 20_000)) }
                        },
                        modifier = Modifier
                            .width(64.dp)
                            .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    Text("ms")
                }

                Canvas(modifier = Modifier.fillMaxWidth().height(90.dp)) {
                    drawLine(palette.second, Offset(0f, size.height), Offset(size.width, 0f), strokeWidth = 2f)
                }
            }

            Row(modifier = Modifier.clickable { onCopyRawId("$slideId/$nodeId") }) {
                Text("ID: $slideId/$nodeId (Copy)")
            }
        }
    }
}
