package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

@Composable
internal fun ScrubbableMsField(
    label: String,
    valueMs: Int,
    range: IntRange = 0..20_000,
    fieldWidth: Dp = 64.dp,
    onValueChange: (Int) -> Unit,
) {
    var draft by remember(valueMs) { mutableStateOf(valueMs.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotEmpty()) {
            Text(
                text = label,
                modifier = Modifier.pointerInput(valueMs) {
                    detectHorizontalDragGestures { _, dragAmount ->
                        onValueChange((valueMs + dragAmount.toInt() * 5).coerceIn(range))
                    }
                },
            )
        }
        BasicTextField(
            value = draft,
            onValueChange = { raw ->
                draft = raw.filter { it.isDigit() }.take(6)
                draft.toIntOrNull()?.let { onValueChange(it.coerceIn(range)) }
            },
            modifier = Modifier
                .width(fieldWidth)
                .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
        Text("ms")
    }
}
