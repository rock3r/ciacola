package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** Metrics shared by inspector rows in the Design and Animate panes. */
object InspectorRowDefaults {
    /** The fixed label column: every control in a pane starts at the same x, whatever its label. */
    val LabelWidth: Dp = 72.dp

    /** The minimum row height, matching the 24dp inspector controls. */
    val MinHeight: Dp = 24.dp

    /** The gap between controls in a row. */
    val Gap: Dp = 6.dp

    /** Where labels start in a pane whose rows lead with the 6dp modified dot, for content that lines up with them. */
    val LabelInset: Dp = 6.dp + Gap
}

/**
 * An inspector row: [label] in the fixed label column, then [content] filling the rest, so rows
 * with labels of any length line their controls up. [leading] goes before the label (the Design
 * pane's modified dot); rows that share a pane either all have it or all leave it out.
 */
@Composable
fun InspectorRow(
    label: String,
    modifier: Modifier = Modifier,
    labelStyle: TextStyle = JewelTheme.defaultTextStyle,
    labelWidth: Dp = InspectorRowDefaults.LabelWidth,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = InspectorRowDefaults.MinHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InspectorRowDefaults.Gap),
    ) {
        leading?.invoke()
        Text(
            text = label,
            style = labelStyle,
            color = JewelTheme.globalColors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(labelWidth),
        )
        content()
    }
}
