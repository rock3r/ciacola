@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.ui.studioStatusInks
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.component.DefaultWarningBanner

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
        val inks = studioStatusInks(isDark)
        PresenterStatusPalette(
            ready = ready,
            readyInk = inks.success,
            transitioning = transitioning,
            transitioningInk = inks.info,
            onPace = ready,
            onPaceInk = inks.success,
            tight = tight,
            tightInk = inks.warning,
            over = over,
            overInk = inks.danger,
            warningBannerBg = inks.warningSurface,
            warningBannerBorder = tight,
            warningBannerInk = inks.warning,
            curtainActiveBorder = over,
            curtainActiveInk = inks.onDangerSurface,
        )
    }
}

/**
 * The pre-show check: a stock Jewel warning banner across the dashboard that names the open authoring
 * tools, with a Close Tools link when Presenter can close them (#214). The full line and what Close
 * Tools does are in the text's tooltip.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PreShowReadinessBanner(
    readiness: ReadinessStatus,
    onEnterCleanShowMode: () -> Unit,
) {
    val activeItems = buildList {
        if (readiness.openAuthoringTools.isNotEmpty()) {
            addAll(readiness.openAuthoringTools)
        } else {
            if (readiness.studioOpen) add(StudioKeymap.Default.labelWithShortcut("Timeline", StudioActions.Timeline))
            if (readiness.inspectOpen) add(StudioKeymap.Default.labelWithShortcut("Review Mode", StudioActions.SwitchReviewEdit))
        }
    }
    val text = "Pre-show check — open tools: ${activeItems.joinToString(" · ")}"
    // Jewel 0.42 remembers banner link actions from the first composition only, so the link reads
    // the latest callback through state.
    val latestOnClean by rememberUpdatedState(onEnterCleanShowMode)
    val closable = readiness.hasClosableAuthoringTools
    key(closable) {
        DefaultWarningBanner(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ciacola-presenter-readiness-banner"),
            linkActions = if (closable) {
                { action(CLOSE_TOOLS_LABEL) { latestOnClean() } }
            } else {
                null
            },
        ) {
            val detail = if (closable) "$text\n$CLOSE_TOOLS_DETAIL" else text
            Tooltip(tooltip = { Text(detail) }) {
                Text(text = text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

internal const val CLOSE_TOOLS_LABEL = "Close Tools"
private const val CLOSE_TOOLS_DETAIL = "Close Tools closes all open Studio, Design System, Linter, and Inspect panels."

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
    DisposableEffect(controller, scope) {
        controller.stageScope = scope
        onDispose { if (controller.stageScope === scope) controller.stageScope = null }
    }
    var lastObservedIndex by remember { mutableStateOf(controller.animatic.targetIndex) }
    var lastObservedAnimatic by remember { mutableStateOf(controller.animatic) }
    var lastObservedDeckId by remember { mutableStateOf<String?>(null) }

    // Advancing, jumping, and opening authoring tools or the Overview clear any active curtain.
    // A reload of the deck file does not: it makes a new animatic, where the same slide can have
    // another number.
    val currentAnimatic = controller.animatic
    val currentTarget = currentAnimatic.targetIndex
    LaunchedEffect(currentAnimatic, currentTarget) {
        val deckId = controller.documentProvider?.invoke()?.id
        val reloaded = currentAnimatic !== lastObservedAnimatic && deckId == lastObservedDeckId
        val moved = currentTarget != lastObservedIndex && !reloaded
        lastObservedIndex = currentTarget
        lastObservedAnimatic = currentAnimatic
        lastObservedDeckId = deckId
        if (moved && controller.curtain != StageCurtain.None) {
            controller.clearCurtain()
        }
    }
    val stageClean = controller.isStageClean()
    LaunchedEffect(stageClean) {
        if (!stageClean && controller.curtain != StageCurtain.None) {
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
        if (activeCurtain != StageCurtain.None && stageClean) {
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
