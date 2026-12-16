package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.shortcut.controlClickText
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.keepsActivationKeys
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/**
 * `true` while the Studio App Bar owns navigation, review mode, and the timeline toggle. The
 * floating stage HUD then retires: it only reappears to surface agent dispatch status (queued,
 * applying, applied comments), never the inspect pill or the timeline toggle.
 */
val LocalReviewHudOwnedByAppBar = compositionLocalOf { false }

/**
 * `true` while the Story window is in audience-facing Present mode (windowed or fullscreen).
 * Suppresses stage review pins, agent dispatch HUD, and queued-comment toast banners.
 */
val LocalAudiencePresenting = compositionLocalOf { false }

/** Platform-correct click-to-comment gesture (`⌃-click` on macOS, `Ctrl-click` elsewhere). */
internal val reviewClickModifierLabel: String = controlClickText()

/**
 * Compact, flat Int UI status bar anchored in the top-right corner of the Story window. Inspect and
 * Timeline are stock Jewel toolbar toggles; each status opens the Review panel from a stock Jewel
 * toolbar button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.ReviewHudToolbar(
    inspectActive: Boolean,
    inspectPinned: Boolean,
    timelineDocked: Boolean = false,
    agentConfigured: Boolean = true,
    pushAvailable: Boolean = true,
    queuedCount: Int,
    applyingCount: Int,
    deliveringCount: Int = 0,
    appliedCount: Int,
    needsAttentionCount: Int = 0,
    slideHasComments: Boolean = false,
    onHudBoundsChanged: (Rect) -> Unit = {},
    onToggleInspectMode: () -> Unit,
    onToggleTimeline: (() -> Unit)? = null,
    onOpenReviewPanel: () -> Unit,
    onFlushQueued: () -> Unit,
) {
    val appBarOwned = LocalReviewHudOwnedByAppBar.current
    // With the App Bar showing, its agent status already counts the requests, so a second
    // floating counter over the stage would only repeat it.
    if (appBarOwned) {
        if (LocalStudioReviewModeActive.current) {
            // Review mode still needs a hint, Inspect and the panel on the stage (#197).
            StudioReviewModeHud(
                inspectOn = inspectPinned,
                slideHasComments = slideHasComments,
                onHudBoundsChanged = onHudBoundsChanged,
                onToggleInspect = onToggleInspectMode,
                onOpenReviewPanel = onOpenReviewPanel,
            )
        } else {
            SideEffect { onHudBoundsChanged(Rect.Zero) }
        }
        return
    }
    val globalColors = JewelTheme.globalColors
    val statusPalette = rememberReviewStatusPalette()
    val toolbarShape = RoundedCornerShape(6.dp)
    val keymap = StudioKeymap.Default
    val reviewPanelShortcut = keymap.shortcutText(StudioActions.ReviewPanel)

    Row(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(10.dp)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    onHudBoundsChanged(coords.boundsInRoot())
                }
            }
            .background(globalColors.panelBackground.copy(alpha = 0.92f), toolbarShape)
            .border(1.dp, globalColors.borders.normal, toolbarShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            // Only buttons and toggles: Space and Enter activate the focused one, not Play or a slide step.
            .keepsActivationKeys()
            .testTag("ciacola-hud-toolbar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val hint = if (inspectPinned) null else "$reviewClickModifierLabel stage to comment"
        if (hint != null) {
            // A hint, not a control: holding the modifier lights it like Inspect.
            Text(
                text = hint,
                style = JewelTheme.typography.small,
                color = if (inspectActive) statusPalette.inspectAccent else globalColors.text.info,
                modifier = Modifier.testTag("ciacola-hud-inspect-hint"),
            )
        }
        HudToggle(
            icon = AllIconsKeys.General.InspectionsEye,
            label = "Inspect",
            value = inspectPinned,
            onToggle = onToggleInspectMode,
            testTag = "ciacola-hud-toggle-inspect",
            tooltip = {
                // Inspect has no key: F3 switches between Review and Edit, not Inspect.
                ShortcutTooltipContent(
                    "Inspect",
                    shortcut = null,
                    detail = "Or $reviewClickModifierLabel any slide element",
                )
            },
        )

        if (applyingCount > 0) {
            val applyingLabel = if (deliveringCount > 0) {
                "sending $deliveringCount…"
            } else {
                "$applyingCount with the agent"
            }
            HudStatusButton(
                icon = AllIconsKeys.Actions.Refresh,
                text = applyingLabel,
                onClick = onOpenReviewPanel,
                testTag = "ciacola-hud-applying-badge",
                tooltip = { ShortcutTooltipContent("Open Review panel", reviewPanelShortcut, detail = applyingLabel) },
            )
        }

        if (onToggleTimeline != null) {
            HudToggle(
                icon = AllIconsKeys.Actions.Preview,
                label = "Timeline",
                value = timelineDocked,
                onToggle = onToggleTimeline,
                testTag = "ciacola-hud-toggle-timeline",
                tooltip = { ShortcutTooltipContent("Toggle Timeline", keymap.shortcutText(StudioActions.Timeline)) },
            )
        }

        // An agent that took a comment and reported it could not do it is counted neither as
        // waiting nor as in progress, which is right — and would leave the author with nothing on
        // screen to tell them, on a slide whose pins they cannot see.
        if (needsAttentionCount > 0) {
            HudStatusButton(
                icon = AllIconsKeys.General.Error,
                text = needsAttentionCount.toString(),
                textColor = globalColors.text.error,
                onClick = onOpenReviewPanel,
                testTag = "ciacola-hud-attention-badge",
                accessibleName = "$needsAttentionCount comment(s) need attention",
                tooltip = {
                    ShortcutTooltipContent(
                        "Open Review panel",
                        reviewPanelShortcut,
                        detail = "$needsAttentionCount comment(s) need attention",
                    )
                },
            )
        }

        if (appliedCount > 0) {
            HudStatusButton(
                icon = AllIconsKeys.General.GreenCheckmark,
                text = appliedCount.toString(),
                onClick = onOpenReviewPanel,
                testTag = "ciacola-hud-applied-badge",
                accessibleName = "$appliedCount applied",
                tooltip = { ShortcutTooltipContent("Open Review panel", reviewPanelShortcut, detail = "$appliedCount applied") },
            )
        }

        if (queuedCount > 0) {
            // The count is a state, not a chore: these comments are already where an agent reading
            // the queue will find them. Pushing is the optional shortcut, so it is the button and
            // the waiting is the label, rather than the other way round.
            HudStatusButton(
                icon = AllIconsKeys.Actions.Upload,
                text = "$queuedCount waiting",
                onClick = onOpenReviewPanel,
                testTag = "ciacola-hud-queued-badge",
                tooltip = { Text("$queuedCount comment(s) waiting. A listening agent picks them up.") },
            )
            // No push command on this machine means Send can only land the comment back where
            // Queue already put it. Offering the button anyway is the dead end that made Send and
            // Queue feel like the same click with different wording.
            if (pushAvailable) {
                if (agentConfigured) {
                    Tooltip(tooltip = { Text("Push $queuedCount waiting comment(s) to the agent now") }) {
                        DefaultButton(
                            onClick = onFlushQueued,
                            modifier = Modifier.testTag("ciacola-hud-send-queued"),
                        ) {
                            Text("Send now", style = JewelTheme.typography.small)
                        }
                    }
                } else {
                    Tooltip(
                        tooltip = {
                            ShortcutTooltipContent(
                                "Open Review panel",
                                reviewPanelShortcut,
                                detail = "No agent connection. Set one there to push instead of waiting.",
                            )
                        },
                    ) {
                        OutlinedButton(
                            onClick = onOpenReviewPanel,
                            modifier = Modifier.testTag("ciacola-hud-send-queued"),
                        ) {
                            Text("Set agent…", style = JewelTheme.typography.small)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A HUD toggle (Inspect, Timeline): a stock Jewel toolbar toggle with an icon and a label. Jewel draws
 * the on state and the focus; the state is in the semantics, so no glyph has to say it (#152, #201).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HudToggle(
    icon: IconKey,
    label: String,
    value: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    tooltip: @Composable () -> Unit,
) {
    Tooltip(tooltip = tooltip) {
        ToggleableIconButton(
            value = value,
            onValueChange = { onToggle() },
            modifier = Modifier.testTag(testTag).clipDisabledFilter(),
        ) {
            HudButtonContent(icon, label)
        }
    }
}

/** A HUD status that opens the Review panel: a stock Jewel toolbar button with an icon and a count. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HudStatusButton(
    icon: IconKey,
    text: String,
    onClick: () -> Unit,
    testTag: String,
    tooltip: @Composable () -> Unit,
    textColor: Color = Color.Unspecified,
    accessibleName: String? = null,
) {
    Tooltip(tooltip = tooltip) {
        ActionButton(
            onClick = onClick,
            modifier = Modifier
                .then(if (accessibleName != null) Modifier.semantics { contentDescription = accessibleName } else Modifier)
                .testTag(testTag)
                .clipDisabledFilter(),
        ) {
            HudButtonContent(icon, text, textColor)
        }
    }
}

@Composable
private fun HudButtonContent(icon: IconKey, text: String, textColor: Color = Color.Unspecified) {
    Row(
        modifier = Modifier.padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(key = icon, contentDescription = null, modifier = Modifier.size(14.dp))
        Text(text = text, style = JewelTheme.typography.small, color = textColor)
    }
}
