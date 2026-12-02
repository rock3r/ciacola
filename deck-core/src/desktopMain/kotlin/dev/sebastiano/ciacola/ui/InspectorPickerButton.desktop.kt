package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.focusOutline
import org.jetbrains.jewel.ui.theme.dropdownStyle

/**
 * The outlined picker for a value that opens its own popover (a colour), drawn with Jewel's dropdown
 * style so it reads the same as the inspector's Style, Font and Weight dropdowns (#149): a 24dp box
 * with the dropdown's border, background and chevron, [content] on the left. Hover, press and focus
 * use the dropdown's own colours, and focus draws Jewel's focus outline, as the dropdown does.
 * Disabled on a read-only deck as well as with [enabled] `false`.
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
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    // The same precedence as Jewel's dropdown: disabled, then pressed, focused, hovered, at rest.
    val background = when {
        !isEnabled -> colors.backgroundDisabled
        pressed -> colors.backgroundPressed
        focused -> colors.backgroundFocused
        hovered -> colors.backgroundHovered
        else -> colors.background
    }
    val border = when {
        !isEnabled -> colors.borderDisabled
        pressed -> colors.borderPressed
        focused -> colors.borderFocused
        hovered -> colors.borderHovered
        else -> colors.border
    }
    val chevron = when {
        !isEnabled -> colors.iconTintDisabled
        pressed -> colors.iconTintPressed
        focused -> colors.iconTintFocused
        hovered -> colors.iconTintHovered
        else -> colors.iconTint
    }
    Row(
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .focusOutline(showOutline = focused, outlineShape = shape)
            .clip(shape)
            .background(background)
            .border(style.metrics.borderWidth, border, shape)
            .clickable(interactionSource = interactions, indication = null, enabled = isEnabled, role = Role.DropdownList, onClick = onClick)
            .hoverable(interactions, enabled = isEnabled)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .padding(start = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
        Icon(
            key = style.icons.chevronDown,
            contentDescription = null,
            tint = chevron,
            modifier = Modifier.size(16.dp),
        )
    }
}
