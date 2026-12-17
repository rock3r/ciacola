package dev.sebastiano.ciacola.review

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.keepsActivationKeys
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * `true` while Studio is in Review mode. The App Bar owns the floating HUD's other jobs, but in
 * Review mode the stage still needs a short hint, the Inspect toggle and a way to the Review panel,
 * or Review opens on a bare slide (#197).
 */
val LocalStudioReviewModeActive = compositionLocalOf { false }

/** The hint under the Review mode HUD: what a click does, with no comments on this slide yet. */
internal fun reviewModeHudHint(inspectOn: Boolean, slideHasComments: Boolean): String? = when {
    !inspectOn -> "Inspect is off: $reviewClickModifierLabel an element to comment"
    slideHasComments -> null
    else -> reviewCommentHint(reviewModeActive = true)
}

/**
 * Studio's Review mode HUD, at the top right of the stage: a hint while the slide has no comments,
 * the Inspect toggle (click to comment) and Open panel. Stock Jewel controls only.
 *
 * The HUD is one Tab stop (#240). The arrow keys, `Home` and `End` move the highlight between
 * Inspect and Open panel, and `Enter` or `Space` runs the highlighted control.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.StudioReviewModeHud(
    inspectOn: Boolean,
    slideHasComments: Boolean,
    onHudBoundsChanged: (Rect) -> Unit,
    onToggleInspect: () -> Unit,
    onOpenReviewPanel: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val shape = RoundedCornerShape(6.dp)
    val keymap = StudioKeymap.Default
    val items = ReviewModeHudItems
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    fun run(item: ReviewHudItem) {
        roving.current = items.indexOf(item)
        when (item) {
            ReviewHudItem.Inspect -> onToggleInspect()
            else -> onOpenReviewPanel()
        }
    }
    Row(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(10.dp)
            .onGloballyPositioned { coords -> if (coords.isAttached) onHudBoundsChanged(coords.boundsInRoot()) }
            .background(globalColors.panelBackground.copy(alpha = 0.92f), shape)
            .border(1.dp, globalColors.borders.normal, shape)
            // Open panel keeps a 3 dp gap for its focus ring, so the edges next to it are 3 dp thinner
            // and the HUD keeps its size.
            .padding(start = 10.dp, end = 1.dp, top = 1.dp, bottom = 1.dp)
            // Only buttons and toggles: Space and Enter activate the focused one. In Review mode
            // they would otherwise play or step the slide.
            .keepsActivationKeys()
            .reviewHudGroup(roving, items, name = "Review mode", onActivate = ::run)
            .testTag("ciacola-review-mode-hud"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        reviewModeHudHint(inspectOn, slideHasComments)?.let { hint ->
            InfoText(hint, modifier = Modifier.testTag("ciacola-review-mode-hint"))
        }
        ToggleableIconActionButton(
            key = AllIconsKeys.General.InspectionsEye,
            contentDescription = "Inspect",
            value = inspectOn,
            onValueChange = { run(ReviewHudItem.Inspect) },
            focusable = false,
            modifier = Modifier
                .rovingFocusItem(roving, items.indexOf(ReviewHudItem.Inspect), ring)
                .testTag("ciacola-review-mode-inspect")
                .clipDisabledFilter(),
            tooltip = {
                ShortcutTooltipContent(
                    description = "Inspect",
                    shortcut = null,
                    detail = if (inspectOn) {
                        "A click on the stage starts a comment. Turn off to click pins only."
                    } else {
                        "Turn on so a click on the stage starts a comment."
                    },
                )
            },
        )
        Tooltip(tooltip = { ShortcutTooltipContent("Review panel", keymap.shortcutText(StudioActions.ReviewPanel)) }) {
            // The ring goes around the outlined button, with a gap: drawn on the button, it would hide its border.
            Box(Modifier.rovingFocusItem(roving, items.indexOf(ReviewHudItem.OpenPanel), ring, cornerRadius = 7.dp).padding(3.dp)) {
                OutlinedButton(
                    onClick = { run(ReviewHudItem.OpenPanel) },
                    modifier = Modifier.testTag("ciacola-review-mode-open-panel"),
                ) {
                    Text("Open panel")
                }
            }
        }
    }
}

/** The Review mode HUD's controls, in the order they appear. */
private val ReviewModeHudItems = listOf(ReviewHudItem.Inspect, ReviewHudItem.OpenPanel)
