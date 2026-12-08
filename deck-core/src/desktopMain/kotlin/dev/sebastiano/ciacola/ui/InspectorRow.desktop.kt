package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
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

    /** The column before every label where the Design pane shows its modified dot. */
    val DotColumnWidth: Dp = 6.dp

    /** Where every row's label starts, for content that lines up with the labels. */
    val LabelInset: Dp = DotColumnWidth + Gap

    /** The default `leading` of a row: the dot column, empty, so labels share one column in both panes. */
    val EmptyLeading: @Composable () -> Unit = { Spacer(Modifier.width(DotColumnWidth)) }
}

/**
 * An inspector row: [label] in the fixed label column, then [content] filling the rest, so rows
 * with labels of any length line their controls up. [leading] fills the dot column before the label
 * (the Design pane's modified dot); it is empty by default, so every label in either pane starts at
 * [InspectorRowDefaults.LabelInset]. [labelModifier] goes on the label, for example
 * [numberScrubLabel] so that dragging it scrubs a numeric field in [content].
 */
@Composable
fun InspectorRow(
    label: String,
    modifier: Modifier = Modifier,
    labelStyle: TextStyle = JewelTheme.defaultTextStyle,
    labelWidth: Dp = InspectorRowDefaults.LabelWidth,
    leading: (@Composable () -> Unit)? = InspectorRowDefaults.EmptyLeading,
    labelModifier: Modifier = Modifier,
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
            modifier = Modifier.width(labelWidth).then(labelModifier),
        )
        content()
    }
}
