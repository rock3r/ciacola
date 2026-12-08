@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import dev.bnorm.storyboard.easel.toMainKeyboardKey
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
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

    // Restore keyboard focus to the stage when the Quick Slide Jump dialog closes.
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
            val curtainDesc = when (activeCurtain) {
                StageCurtain.Blackout -> "Stage blackout screen active. Press Escape, B, or click to resume."
                StageCurtain.Whiteout -> "Stage whiteout screen active. Press Escape, W, or click to resume."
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
            QuickSlideJumpOverlay(
                controller = controller,
                navigationScope = scope,
                onDismiss = controller::closeJumpDialog,
            )
        }
    }
}

/**
 * Jewel dialog overlay for the `Cmd+G` quick slide jump by slide number (`1..N`) or fuzzy title query.
 *
 * It is drawn in the window's own tree, not in a popup, so its keys go through the window's shortcut
 * host. `Esc` ([StudioActions.Cancel]) closes it once per press: the host latches that press, keeps
 * the latch while the dialog hands focus back to the stage, and sees its release, so the press's
 * repeats cannot walk on through the Escape chain, and the next press does. A click outside the
 * dialog dismisses it. While the dialog has focus, the window's other commands are off, as they were
 * when it was a popup.
 */
@Composable
internal fun QuickSlideJumpOverlay(
    controller: PresenterController,
    navigationScope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val slideCount = controller.slideCount.coerceAtLeast(1)
    val allEntries = remember(slideCount, controller.currentSceneIndex) { controller.slideJumpEntries() }
    val inputState = rememberTextFieldState(initialText = "")
    var validationError by remember { mutableStateOf<String?>(null) }
    var highlightedIndex by remember { mutableIntStateOf(0) }
    var highlightTouched by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }

    val query = inputState.text.toString().trim()
    var previousQuery by remember { mutableStateOf(query) }
    val matches = remember(query, allEntries) { filterJumpEntries(query, allEntries) }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(query) {
        if (query != previousQuery) {
            previousQuery = query
            if (validationError != null) {
                validationError = null
            }
            highlightedIndex = 0
            highlightTouched = false
        }
    }

    LaunchedEffect(highlightedIndex, matches.size) {
        if (highlightedIndex in matches.indices) {
            val layoutInfo = listState.layoutInfo
            val completelyVisible = layoutInfo.visibleItemsInfo.any { item ->
                item.index == highlightedIndex &&
                    item.offset >= layoutInfo.viewportStartOffset &&
                    item.offset + item.size <= layoutInfo.viewportEndOffset
            }
            if (!completelyVisible) {
                listState.scrollToItem(highlightedIndex)
            }
        }
    }

    fun submitJump() {
        val numeric = query.toIntOrNull()
        if (numeric != null && !highlightTouched) {
            if (numeric !in 1..slideCount) {
                validationError = "Enter a slide number from 1 to $slideCount"
                return
            }
            controller.jumpToSlide(navigationScope, numeric)
            return
        }
        val target = if (query.isEmpty() && !highlightTouched) {
            controller.currentSceneIndex + 1
        } else {
            matches.getOrNull(highlightedIndex.coerceIn(0, (matches.size - 1).coerceAtLeast(0)))?.first
        }
        if (target == null || target !in 1..slideCount) {
            validationError = "No matching slides"
            return
        }
        controller.jumpToSlide(navigationScope, target)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
    ) {
        Column(
            modifier = Modifier
                // Before the dialog's focusable fields and buttons. Like a modal dialog, it keeps every key
                // from the window's commands (the presenting keys would take Enter, Space and the arrows from
                // its results and buttons), except Esc, which closes it once per press.
                .yieldShortcutsToEditor(except = setOf(StudioActions.Cancel))
                .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = onDismiss)
                .width(380.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(globalColors.panelBackground)
                .border(1.dp, globalColors.borders.focused, RoundedCornerShape(8.dp))
                .padding(14.dp)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown) {
                        when (ev.key.toMainKeyboardKey()) {
                            Key.DirectionDown -> {
                                if (matches.isNotEmpty()) {
                                    highlightedIndex = (highlightedIndex + 1).coerceAtMost(matches.lastIndex)
                                    highlightTouched = true
                                }
                                true
                            }

                            Key.DirectionUp -> {
                                if (matches.isNotEmpty()) {
                                    highlightedIndex = (highlightedIndex - 1).coerceAtLeast(0)
                                    highlightTouched = true
                                }
                                true
                            }

                            Key.Enter -> {
                                submitJump()
                                true
                            }

                            else -> false
                        }
                    } else {
                        false
                    }
                }
                // Clicks inside the dialog stay inside it: only a click outside dismisses it.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
                .testTag("ciacola-presenter-jump-dialog"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Jump to Slide",
                style = JewelTheme.typography.h3TextStyle,
                color = globalColors.text.normal,
            )

            InfoText("Enter slide number (1..$slideCount) or title:")

            // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
            NoTouchSelectionHandles {
                TextField(
                    state = inputState,
                    outline = if (validationError != null) Outline.Error else Outline.None,
                    placeholder = { Text("Slide # or title…") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .trackAuthoringTextInputFocus()
                        .testTag("ciacola-presenter-jump-input"),
                )
            }

            if (matches.isNotEmpty()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .testTag("ciacola-presenter-jump-results"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(matches, key = { _, (slideNum, _) -> slideNum }) { idx, (slideNum, title) ->
                        val isHighlighted = idx == highlightedIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (isHighlighted) {
                                        globalColors.outlines.focused.copy(alpha = 0.16f)
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { controller.jumpToSlide(navigationScope, slideNum) }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .testTag("ciacola-presenter-jump-option-$slideNum"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "#$slideNum",
                                style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isHighlighted) globalColors.text.normal else globalColors.text.info,
                            )
                            Text(
                                text = title,
                                style = JewelTheme.typography.regular,
                                color = globalColors.text.normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            val err = validationError
            if (err != null) {
                Text(
                    text = err,
                    style = JewelTheme.typography.small,
                    color = globalColors.text.error,
                    modifier = Modifier.testTag("ciacola-presenter-jump-error"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("ciacola-presenter-jump-cancel"),
                ) {
                    Text("Cancel")
                }
                Spacer(Modifier.width(8.dp))
                DefaultButton(
                    onClick = ::submitJump,
                    modifier = Modifier.testTag("ciacola-presenter-jump-confirm"),
                ) {
                    Text("Jump", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

internal fun filterJumpEntries(query: String, entries: List<Pair<Int, String>>): List<Pair<Int, String>> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return entries
    val numeric = trimmed.toIntOrNull()
    if (numeric != null) {
        return entries.filter { (num, _) -> num == numeric || num.toString().startsWith(trimmed) }
    }
    val lower = trimmed.lowercase()
    val exactOrPrefix = entries.filter { (_, title) -> title.lowercase().contains(lower) }
    if (exactOrPrefix.isNotEmpty()) return exactOrPrefix
    return entries.filter { (_, title) -> isSubsequenceMatch(lower, title.lowercase()) }
}

private fun isSubsequenceMatch(needle: String, haystack: String): Boolean {
    if (needle.isEmpty()) return true
    var ni = 0
    for (ch in haystack) {
        if (ch == needle[ni]) {
            ni++
            if (ni == needle.length) return true
        }
    }
    return false
}
