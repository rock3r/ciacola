package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuComboBox
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.theme.comboBoxStyle

/**
 * Jewel's [MenuComboBox] for the Studio's pickers (#315), which replaced the deprecated `Dropdown`:
 * `MenuComboBox` leaves its label unpadded, so this insets [labelContent] by the combo box style's
 * content padding, as `Dropdown` did. The rest (keyboard, menu, submenus, focus) is Jewel's own.
 */
@Composable
fun InspectorMenuComboBox(
    labelContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: MenuScope.() -> Unit,
) {
    val padding = JewelTheme.comboBoxStyle.metrics.contentPadding
    val direction = LocalLayoutDirection.current
    MenuComboBox(
        labelContent = {
            Box(Modifier.padding(start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction))) {
                labelContent()
            }
        },
        modifier = modifier,
        enabled = enabled,
        content = content,
    )
}
