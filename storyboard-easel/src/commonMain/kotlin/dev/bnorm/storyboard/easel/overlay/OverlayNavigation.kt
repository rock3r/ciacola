package dev.bnorm.storyboard.easel.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.easel.internal.EaselIcon
import dev.bnorm.storyboard.easel.internal.EaselIconButton
import dev.bnorm.storyboard.easel.internal.EaselIcons
import dev.bnorm.storyboard.easel.internal.EaselSurface
import kotlinx.coroutines.launch

@Composable
internal expect fun OverlayNavigationTooltip(
    text: String,
    content: @Composable () -> Unit,
)

@Composable
fun EaselOverlayScope.OverlayNavigation(
    animatic: Animatic,
    alignment: Alignment = Alignment.BottomEnd,
) {
    val coroutineScope = rememberCoroutineScope()
    val indices = animatic.storyboard.indices
    val colors = LocalEaselColors.current
    val isLight = colors.isLight || colors.surface.luminance() > 0.5f
    val pillShape = RoundedCornerShape(999.dp)
    val pillBackground = colors.surface
    val pillForeground = if (colors.onSurface.luminance() != colors.surface.luminance()) {
        colors.onSurface
    } else if (isLight) {
        Color(0xFF1E1F22)
    } else {
        Color(0xFFF4F1EA)
    }
    val pillBorderColor = pillForeground.copy(alpha = if (isLight) 0.24f else 0.28f)

    EaselSurface(
        shape = pillShape,
        color = pillBackground,
        contentColor = pillForeground,
        border = BorderStroke(1.dp, pillBorderColor),
        modifier = Modifier
            .align(alignment)
            .padding(16.dp)
            .clip(pillShape)
            .overlayElement()
            .testTag("easel-overlay-navigation"),
    ) {
        Row {
            NavigationIconButton(
                text = "Previous",
                tooltip = "Previous Build Step (←)",
                icon = EaselIcons.ArrowBack,
                tint = pillForeground,
                enabled = animatic.targetIndex > indices.first(),
                onClick = {
                    coroutineScope.launch {
                        animatic.advance(AdvanceDirection.Backward)
                    }
                }
            )
            NavigationIconButton(
                text = "Next",
                tooltip = "Next Build Step (→)",
                icon = EaselIcons.ArrowForward,
                tint = pillForeground,
                // Parked by a seek at the start of the last transition, the last step has not shown yet,
                // though targetIndex already names it.
                enabled = (if (animatic.restedAtBoundaryBySeek) animatic.currentIndex else animatic.targetIndex) < indices.last(),
                onClick = {
                    coroutineScope.launch {
                        animatic.advance(AdvanceDirection.Forward)
                    }
                }
            )
        }
    }
}

@Composable
private fun NavigationIconButton(
    text: String,
    tooltip: String,
    icon: ImageVector,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OverlayNavigationTooltip(text = tooltip) {
        EaselIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.testTag("easel-overlay-nav-${text.lowercase()}"),
        ) {
            EaselIcon(
                imageVector = icon,
                contentDescription = text,
                tint = if (enabled) tint else tint.copy(alpha = 0.42f),
                modifier = Modifier
                    .pointerHoverIcon(PointerIcon.Hand),
            )
        }
    }
}
