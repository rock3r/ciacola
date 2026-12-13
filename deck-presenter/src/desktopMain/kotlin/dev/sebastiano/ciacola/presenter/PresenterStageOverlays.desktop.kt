@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.ui.component.DefaultButton

@Immutable
data class PresenterStatusPalette(
    val ready: Color,
    val readyInk: Color,
    val transitioning: Color,
    val transitioningInk: Color,
    val onPace: Color,
    val onPaceInk: Color,
    val tight: Color,
    val tightInk: Color,
    val over: Color,
    val overInk: Color,
    val warningBannerBg: Color,
    val warningBannerBorder: Color,
    val warningBannerInk: Color,
    val curtainActiveBg: Color,
    val curtainActiveBorder: Color,
    val curtainActiveInk: Color,
)

@Composable
fun rememberPresenterStatusPalette(): PresenterStatusPalette {
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val instanceUuid = JewelTheme.instanceUuid

    return remember(instanceUuid, isDark) {
        val ready = palette.greenOrNull(if (isDark) 6 else 5) ?: globalColors.outlines.focused
        val transitioning = palette.blueOrNull(if (isDark) 7 else 5) ?: globalColors.outlines.focused
        val tight = palette.yellowOrNull(if (isDark) 6 else 5) ?: globalColors.outlines.warning
        val over = palette.redOrNull(if (isDark) 6 else 5) ?: globalColors.outlines.error
        PresenterStatusPalette(
            ready = ready,
            readyInk = if (isDark) Color(0xFF8BE2B1) else Color(0xFF145A32),
            transitioning = transitioning,
            transitioningInk = if (isDark) Color(0xFF91BCFF) else Color(0xFF1A4B8C),
            onPace = ready,
            onPaceInk = if (isDark) Color(0xFF8BE2B1) else Color(0xFF145A32),
            tight = tight,
            tightInk = if (isDark) Color(0xFFFFD87A) else Color(0xFF6B4C00),
            over = over,
            overInk = if (isDark) Color(0xFFFF9C9C) else Color(0xFF8B1A1A),
            warningBannerBg = if (isDark) Color(0xFF3A2D12) else Color(0xFFFFF4D6),
            warningBannerBorder = tight,
            warningBannerInk = if (isDark) Color(0xFFFFD87A) else Color(0xFF6B4C00),
            curtainActiveBg = if (isDark) Color(0xFF3A2124) else Color(0xFFFDECEC),
            curtainActiveBorder = over,
            curtainActiveInk = if (isDark) Color(0xFFFFB0B0) else Color(0xFF8B1A1A),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PreShowReadinessBanner(
    readiness: ReadinessStatus,
    palette: PresenterStatusPalette,
    onEnterCleanShowMode: () -> Unit,
) {
    val activeItems = buildList {
        if (readiness.openAuthoringTools.isNotEmpty()) {
            addAll(readiness.openAuthoringTools)
        } else {
            if (readiness.studioOpen) add(StudioKeymap.Default.labelWithShortcut("Timeline", StudioActions.Timeline))
            if (readiness.inspectOpen) add(StudioKeymap.Default.labelWithShortcut("Review Inspect", StudioActions.ReviewInspect))
        }
    }
    val summary = activeItems.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.warningBannerBg)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("ciacola-presenter-readiness-banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                key = AllIconsKeys.General.Warning,
                contentDescription = "Pre-show readiness warning",
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = "Pre-show check — open tools: $summary",
                style = JewelTheme.typography.small.copy(fontWeight = FontWeight.Medium),
                color = palette.warningBannerInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (readiness.hasClosableAuthoringTools) {
            Tooltip(tooltip = { Text("Close all open Studio, Design System, Linter, and Inspect panels") }) {
                DefaultButton(
                    onClick = onEnterCleanShowMode,
                    modifier = Modifier.testTag("ciacola-presenter-clean-show-button"),
                    textStyle = JewelTheme.typography.small,
                ) {
                    Text("Close Tools", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun PresenterStageDecorator(
    controller: PresenterController,
    onRestoreStageFocus: () -> Boolean,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val overviewOpen = LocalOverviewOpen.current
    SideEffect {
        controller.isOverviewOpen = overviewOpen
    }
    DisposableEffect(controller) {
        onDispose { controller.isOverviewOpen = false }
    }
    var lastObservedIndex by remember { mutableStateOf(controller.animatic.targetIndex) }

    // Advancing/jumping or leaving Show Mode clears any active blackout/whiteout curtain cleanly.
    val currentTarget = controller.animatic.targetIndex
    LaunchedEffect(currentTarget) {
        if (currentTarget != lastObservedIndex) {
            lastObservedIndex = currentTarget
            if (controller.curtain != StageCurtain.None) {
                controller.clearCurtain()
            }
        }
    }
    val showModeActive = controller.isShowModeActive()
    LaunchedEffect(showModeActive) {
        if (!showModeActive && controller.curtain != StageCurtain.None) {
            controller.clearCurtain()
        }
    }

    // Give the stage the keyboard back when the Quick Slide Jump dialog closes.
    var wasJumpOpen by remember { mutableStateOf(false) }
    val isStoryJumpOpen = controller.jumpDialogHost == JumpDialogHost.Story
    LaunchedEffect(isStoryJumpOpen) {
        if (!isStoryJumpOpen && wasJumpOpen) {
            withFrameNanos { }
            if (!onRestoreStageFocus()) {
                runCatching {
                    if (!focusManager.moveFocus(FocusDirection.Enter)) {
                        focusManager.moveFocus(FocusDirection.Next)
                    }
                }
            }
        }
        wasJumpOpen = isStoryJumpOpen
    }

    // Every stage key, Esc included, is a keymap binding: PresenterWindow.stageShortcutBindings,
    // applied at the Story window's focus root.
    Box(modifier = Modifier.fillMaxSize()) {
        content()

        val activeCurtain = controller.curtain
        if (activeCurtain != StageCurtain.None && showModeActive) {
            val curtainColor = when (activeCurtain) {
                StageCurtain.Blackout -> Color.Black
                StageCurtain.Whiteout -> Color.White
                StageCurtain.None -> Color.Transparent
            }
            val keymap = StudioKeymap.Default
            val curtainDesc = when (activeCurtain) {
                StageCurtain.Blackout -> "Stage blackout screen active. Press ${keymap.shortcutText(StudioActions.Cancel)}, " +
                    "${keymap.shortcutText(StudioActions.Blackout)}, or click to resume."
                StageCurtain.Whiteout -> "Stage whiteout screen active. Press ${keymap.shortcutText(StudioActions.Cancel)}, " +
                    "${keymap.shortcutText(StudioActions.Whiteout)}, or click to resume."
                StageCurtain.None -> ""
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(curtainColor)
                    .pointerInput(activeCurtain) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                                if (event.type == PointerEventType.Press) {
                                    controller.clearCurtain()
                                }
                            }
                        }
                    }
                    .testTag("ciacola-stage-curtain")
                    .semantics { contentDescription = curtainDesc },
            )
        }

        if (isStoryJumpOpen) {
            QuickSlideJumpDialog(
                controller = controller,
                navigationScope = scope,
                onDismiss = controller::closeJumpDialog,
            )
        }
    }
}
