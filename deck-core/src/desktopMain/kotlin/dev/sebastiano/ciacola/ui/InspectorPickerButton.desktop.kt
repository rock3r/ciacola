package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.theme.dropdownStyle

/**
 * The outlined picker for a value that opens its own popover (a colour), drawn with Jewel's dropdown
 * style so it reads the same as the inspector's Style, Font and Weight dropdowns (#149): a 24dp box
 * with the dropdown's border, background and chevron, [content] on the left. Disabled on a read-only
 * deck as well as with [enabled] `false`.
 */
@Composable
fun InspectorPickerButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val isEnabled = enabled && LocalInspectorEnabled.current
    val style = JewelTheme.dropdownStyle
    val colors = style.colors
    val shape = RoundedCornerShape(style.metrics.cornerSize)
    Row(
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .clip(shape)
            .background(if (isEnabled) colors.background else colors.backgroundDisabled)
            .border(style.metrics.borderWidth, if (isEnabled) colors.border else colors.borderDisabled, shape)
            .clickable(enabled = isEnabled, role = Role.DropdownList, onClick = onClick)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
        Icon(
            key = style.icons.chevronDown,
            contentDescription = null,
            tint = if (isEnabled) colors.iconTint else colors.iconTintDisabled,
            modifier = Modifier.size(16.dp),
        )
    }
}
