@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import dev.sebastiano.ciacola.ui.studioHoverFill
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.WindowRelativeWidth
import dev.sebastiano.ciacola.ui.measureWindowInset
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberWindowWidthClass
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.TimelineShortcuts
import dev.sebastiano.ciacola.ui.shortcut.shortcutText
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.foundation.shortcut.shortcut

/** Formats [timeMs] as `mm:ss.SSS` for the transport bar timecode display. */
fun formatTransportTimecode(timeMs: Int): String {
    val safeMs = timeMs.coerceAtLeast(0)
    val mins = safeMs / 60_000
    val secs = (safeMs % 60_000) / 1_000
    val ms = safeMs % 1_000
    return String.format(Locale.US, "%02d:%02d.%03d", mins, secs, ms)
}

/** How the zoom controls render at the current transport bar width. */
enum class TransportZoomMode { Slider, Buttons, Menu }

/** Responsive layout decision for the transport bar (pure, so it is unit-testable). */
data class TransportBarLayout(
    val zoomMode: TransportZoomMode,
    val inlineFilterField: Boolean,
    /** Legacy flag kept for callers; the deck toolbar now needs [TRANSPORT_DECK_TOOLBAR_MIN_WIDTH]. */
    val showLeadingToolbar: Boolean,
    val compactTimecode: Boolean,
    /** Below ~440dp the `Slide | All` toggle folds into the zoom menu. */
    val scopeInMenu: Boolean = false,
)

internal val TRANSPORT_SLIDER_MIN_WIDTH: Dp = 760.dp
internal val TRANSPORT_BUTTONS_MIN_WIDTH: Dp = 540.dp
internal val TRANSPORT_FILTER_FIELD_MIN_WIDTH: Dp = 880.dp
internal val TRANSPORT_SCOPE_MIN_WIDTH: Dp = 440.dp
internal val TRANSPORT_DECK_TOOLBAR_MIN_WIDTH: Dp = 1_100.dp
internal val TRANSPORT_DECK_TOOLBAR_BUDGET: Dp = 220.dp

/**
 * Three fixed priority groups: (1) transport + timecode + expand chevron never hide; (2) scope and
 * zoom collapse `slider → zoom out/in icons + Fit → View ▾`; (3) the filter field collapses to a search icon.
 */
fun transportBarLayoutFor(width: Dp): TransportBarLayout = TransportBarLayout(
    zoomMode = when {
        width >= TRANSPORT_SLIDER_MIN_WIDTH -> TransportZoomMode.Slider
        width >= TRANSPORT_BUTTONS_MIN_WIDTH -> TransportZoomMode.Buttons
        else -> TransportZoomMode.Menu
    },
    inlineFilterField = width >= TRANSPORT_FILTER_FIELD_MIN_WIDTH,
    showLeadingToolbar = width >= TRANSPORT_FILTER_FIELD_MIN_WIDTH,
    compactTimecode = width < TRANSPORT_BUTTONS_MIN_WIDTH,
    scopeInMenu = width < TRANSPORT_SCOPE_MIN_WIDTH,
)

/**
 * What the transport bar shows at one width: the [layout] for the width left after the leading
 * content, whether the deck toolbar shows, and two more breakpoints of that width.
 */
@Immutable
internal data class TransportBarWidthClass(
    val showDeckToolbar: Boolean,
    val layout: TransportBarLayout,
    /** The width left is below 680dp, where an open search field folds the zoom into a menu. */
    val narrowForSearch: Boolean,
    /** The width left fits the This slide and Loops toggles. */
    val playbackTogglesFit: Boolean,
) {
    companion object {
        fun of(barWidth: Dp, leadingWidth: Dp, hasLeadingToolbar: Boolean): TransportBarWidthClass {
            // The optional deck toolbar only shows when there is generous room, and reserves a fixed
            // budget, so its own visibility never feeds back into the measurement.
            val showDeckToolbar = hasLeadingToolbar && barWidth - leadingWidth >= TRANSPORT_DECK_TOOLBAR_MIN_WIDTH
            val availableWidth = barWidth - leadingWidth - if (showDeckToolbar) TRANSPORT_DECK_TOOLBAR_BUDGET else 0.dp
            return TransportBarWidthClass(
                showDeckToolbar = showDeckToolbar,
                layout = transportBarLayoutFor(availableWidth),
                narrowForSearch = availableWidth < 680.dp,
                playbackTogglesFit = availableWidth >= TRANSPORT_BUTTONS_MIN_WIDTH,
            )
        }
    }
}

/**
 * The transport bar's width, kept by [TimelineViewportState.transportBarWidth] while the bar is
 * rebuilt, so the first frame of a new bar uses the last measured values (#236).
 */
@Stable
internal class TransportBarWidth {
    /** The bar's width, predicted from its window's width. */
    val bar = WindowRelativeWidth()

    /**
     * Width taken by host-provided leading content (e.g. `Timeline | Issues` tabs). It is measured
     * and subtracted so the priority groups always fit the space that is really left.
     */
    var leadingWidth: Dp by mutableStateOf(0.dp)
}

/**
 * The icon button of the timeline transport bar. The bottom dock's Issues tab uses it for its
 * collapse control too, so both dock tabs close with the same control.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentTransportIconButton(
    icon: IconKey,
    contentDescription: String,
    shortcut: String?,
    testTag: String,
    disabledReason: String? = null,
    onClick: () -> Unit,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    val enabled = disabledReason == null
    ShortcutTooltip(contentDescription, shortcut, detail = disabledReason) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .size(STUDIO_CONTROL_HEIGHT)
                .studioActivatableFocus(focusRingColor)
                .testTag(testTag),
        ) {
            // One monochrome tint for every transport icon, dimmed when disabled, so a disabled
            // step reads as disabled and Play reads as media, not the IDE's green Run (#184).
            Icon(
                key = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(14.dp),
                tint = transportIconTint(enabled),
            )
        }
    }
}

/** The transport icons' tint: the text colour, or the disabled text colour. */
@Composable
internal fun transportIconTint(enabled: Boolean): Color =
    if (enabled) JewelTheme.globalColors.text.normal else JewelTheme.globalColors.text.disabled

/**
 * Responsive document-backed Timeline transport bar. Undo/Redo live in the App Bar (opt back in with
 * [showInlineUndoRedo]); beat insert/delete live on the header band.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentTimelineTransportBar(
    controller: DocumentTimelineController,
    docSnapshot: DocumentTimelineSnapshot,
    canvasWidthPx: Int,
    surface: TimelineSurface = TimelineSurface.Docked,
    leadingToolbarContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    headerLeadingContent: (@Composable () -> Unit)? = null,
    isExpanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null,
    showInlineUndoRedo: Boolean = false,
    onGoToSlide: (() -> Unit)? = null,
    filterFocusRequest: TrackFilterFocusRequest? = null,
    trailingToolbarContent: (@Composable () -> Unit)? = null,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineTransportBar)
    val globalColors = JewelTheme.globalColors
    val activeSubLoopId = controller.activeSubCompLoopId
    val activeSubLoopRef = controller.activeSubCompLoopRef()
    // The bar does not read the playhead itself: it moves on every frame of a scrub, and only the
    // readout shows it. Previous and Next read whether they are blocked, which changes only at the
    // first and last build steps, so a scrub recomposes the readout and not every control of the bar.
    val previousBlockedReason by remember(controller) {
        derivedStateOf(structuralEqualityPolicy()) { buildStepBlockedReason(controller, -1) }
    }
    val nextBlockedReason by remember(controller) {
        derivedStateOf(structuralEqualityPolicy()) { buildStepBlockedReason(controller, +1) }
    }

    // The layout depends on the bar's width. It comes from the window's width less an inset measured
    // in the layout pass (#236), instead of a BoxWithConstraints subcomposition, so the bar
    // recomposes only when a breakpoint is crossed.
    val barWidth = remember(controller, surface) { controller.viewport.transportBarWidth(surface) }
    val hasLeadingToolbar = leadingToolbarContent != null
    val widthClass by rememberWindowWidthClass(barWidth.bar, unmeasured = null) { width ->
        TransportBarWidthClass.of(width, barWidth.leadingWidth, hasLeadingToolbar)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(globalColors.panelBackground)
            .testTag("ciacola-doc-timeline-toolbar")
            .measureWindowInset(barWidth.bar, LocalWindowInfo.current),
    ) {
        val density = LocalDensity.current
        // Before the bar's first measure on this surface its width is not known. That frame shows
        // the empty bar at its full height, and the controls come one frame later.
        val currentClass = widthClass ?: TransportBarWidthClass.of(0.dp, 0.dp, hasLeadingToolbar = false)
        val showDeckToolbar = currentClass.showDeckToolbar
        val layout = currentClass.layout
        var searchOpen by remember(surface) { mutableStateOf(false) }
        // Ctrl/Cmd+F reveals the filter (opening the collapsed search icon) and focuses it once.
        val focusRequestCount = filterFocusRequest?.count ?: 0
        var handledFocusRequest by remember(filterFocusRequest) { mutableIntStateOf(focusRequestCount) }
        val focusPending = focusRequestCount > handledFocusRequest
        LaunchedEffect(focusPending) { if (focusPending) searchOpen = true }
        // Collapsed, no track rows are shown, so the filter and the Slide | All scope that act on them go too.
        val showTrackControls = isExpanded
        val searchActive = showTrackControls && (layout.inlineFilterField || searchOpen || controller.trackSearchQuery.isNotEmpty())
        val narrowSearchActive = searchActive && !layout.inlineFilterField && currentClass.narrowForSearch
        val effectiveZoomMode = if (narrowSearchActive) TransportZoomMode.Menu else layout.zoomMode
        val effectiveScopeInMenu = layout.scopeInMenu ||
            (searchActive && !layout.inlineFilterField && effectiveZoomMode == TransportZoomMode.Menu)
        val effectiveCompactTimecode = layout.compactTimecode || narrowSearchActive
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(STUDIO_CONTROL_HEIGHT + 8.dp)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ── Priority 1: never hidden ────────────────────────────────────────────────────────
            val hasHeaderLeading = headerLeadingContent != null
            LaunchedEffect(hasHeaderLeading) { if (!hasHeaderLeading) barWidth.leadingWidth = 0.dp }
            if (headerLeadingContent != null) {
                Row(
                    modifier = Modifier
                        .onSizeChanged { barWidth.leadingWidth = with(density) { it.width.toDp() } + 4.dp }
                        .testTag("ciacola-timeline-dock-header-leading"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    headerLeadingContent()
                    Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
                }
            }
            // The leading content is measured in the first frame too, so the next frame is right.
            if (widthClass == null) return@Row
            if (leadingToolbarContent != null && showDeckToolbar) {
                leadingToolbarContent()
                Divider(Orientation.Vertical, Modifier.height(16.dp).padding(horizontal = 2.dp))
            }
            // Inside a loop the way back leads; Prev/Next step build steps, which a loop does not have.
            if (activeSubLoopId != null) {
                IconActionButton(
                    key = AllIconsKeys.Actions.Back,
                    contentDescription = "Back to Slide Timeline",
                    onClick = { controller.exitLoopSubComp() },
                    modifier = Modifier.testTag("ciacola-timeline-exit-subcomp"),
                    tooltip = { ShortcutTooltipContent("Back to Slide Timeline", shortcutText(TimelineShortcuts.Escape)) },
                )
            } else {
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Actions.Play_first,
                    contentDescription = "Previous Build Step",
                    shortcut = shortcutText(TimelineShortcuts.PreviousBuildStep),
                    testTag = "ciacola-timeline-prev-beat",
                    disabledReason = previousBlockedReason,
                ) { controller.stepBeat(-1) }
            }
            DocumentTransportIconButton(
                icon = if (controller.isPlaying) AllIconsKeys.Actions.Pause else AllIconsKeys.Actions.Execute,
                contentDescription = if (controller.isPlaying) "Pause" else "Play",
                // Space and K, from the keymap: both play and pause with the tracks open or collapsed.
                shortcut = StudioKeymap.Default.allShortcutsText(StudioActions.PlayPause, StudioActions.TimelinePlayPause),
                testTag = "ciacola-timeline-play",
            ) { controller.togglePlayback() }
            if (activeSubLoopId == null) {
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Actions.Play_last,
                    contentDescription = "Next Build Step",
                    shortcut = shortcutText(TimelineShortcuts.NextBuildStep),
                    testTag = "ciacola-timeline-next-beat",
                    disabledReason = nextBlockedReason,
                ) { controller.stepBeat(+1) }
            }

            TransportPlayheadReadout(controller, docSnapshot, compact = effectiveCompactTimecode, onGoToSlide = onGoToSlide)

            if (showInlineUndoRedo) {
                val keymap = StudioKeymap.Default
                ShortcutTooltip("Undo", keymap.shortcutText(StudioActions.Undo), detail = "Nothing to undo".takeUnless { controller.store.canUndo }) {
                    CompactTextButton("Undo", { controller.performUndo() }, "ciacola-doc-timeline-undo", enabled = controller.store.canUndo)
                }
                ShortcutTooltip("Redo", keymap.shortcutText(StudioActions.Redo), detail = "Nothing to redo".takeUnless { controller.store.canRedo }) {
                    CompactTextButton("Redo", { controller.performRedo() }, "ciacola-doc-timeline-redo", enabled = controller.store.canRedo)
                }
            }

            if (activeSubLoopId != null) {
                // Where the loop sits; its timing is stated once, beside the loop's row.
                val loopLabel = loopSubCompBreadcrumb(
                    sceneIndices = activeSubLoopRef?.sceneIndices.orEmpty(),
                    presentedScene = controller.currentPresentedSceneIndex,
                    label = activeSubLoopRef?.label ?: activeSubLoopId,
                )
                Text(
                    text = loopLabel,
                    style = studioLabelStyle().copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("ciacola-timeline-subcomp-title"),
                )
                ExpandToggle(isExpanded, onToggleExpanded)
                trailingToolbarContent?.invoke()
                return@Row
            }

            val showPlaybackTogglesInline = currentClass.playbackTogglesFit && !narrowSearchActive
            if (showPlaybackTogglesInline) {
                val slideOnly = controller.playCurrentSlideOnly
                ShortcutTooltip(
                    description = if (slideOnly) {
                        "Play & scrub across slides again"
                    } else {
                        "Play & scrub this slide only (prevents moving past into the next slide)"
                    },
                    shortcut = null,
                ) {
                    CompactToggleChip(
                        label = "This slide",
                        selected = controller.playCurrentSlideOnly,
                        onClick = { controller.playCurrentSlideOnly = !controller.playCurrentSlideOnly },
                        tag = "ciacola-timeline-this-slide-only",
                    )
                }
                ShortcutTooltip(
                    description = if (controller.previewLoopsLive) {
                        "Stop previewing ambient loops on stage"
                    } else {
                        "Preview ambient loops live on stage while in Edit mode"
                    },
                    shortcut = null,
                ) {
                    CompactToggleChip(
                        label = "Loops",
                        selected = controller.previewLoopsLive,
                        onClick = { controller.previewLoopsLive = !controller.previewLoopsLive },
                        tag = "ciacola-timeline-preview-loops",
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // ── Priority 3: filter (inline field when wide, search icon otherwise) ──────────────
            if (!showTrackControls) {
                // Nothing to filter.
            } else if (searchActive) {
                TransportSearchField(
                    controller = controller,
                    width = when {
                        layout.inlineFilterField -> 140.dp
                        narrowSearchActive || effectiveZoomMode == TransportZoomMode.Menu -> 84.dp
                        else -> 112.dp
                    },
                    autoFocus = (!layout.inlineFilterField && searchOpen) || focusPending,
                    focusRequestKey = focusRequestCount,
                    onFocused = { handledFocusRequest = focusRequestCount },
                    onBlurEmpty = { if (!layout.inlineFilterField) searchOpen = false },
                )
            } else {
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Actions.Search,
                    contentDescription = "Filter tracks",
                    shortcut = shortcutText(TimelineShortcuts.FindTrack),
                    testTag = "ciacola-doc-timeline-search-toggle",
                ) { searchOpen = true }
            }

            // ── Priority 2: scope + zoom ────────────────────────────────────────────────────────
            val isSlideScope = controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide
            if (showTrackControls && !effectiveScopeInMenu) Row(horizontalArrangement = Arrangement.spacedBy(0.dp), verticalAlignment = Alignment.CenterVertically) {
                ShortcutTooltip(if (isSlideScope) "Showing this slide's tracks" else "Show this slide's tracks", shortcut = null) {
                    CompactToggleChip(
                        label = "Slide",
                        selected = isSlideScope,
                        onClick = {
                            controller.viewport.markSurfaceActive(surface)
                            controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
                        },
                        tag = "ciacola-timeline-filter-current",
                    )
                }
                Spacer(Modifier.width(2.dp))
                ShortcutTooltip(if (isSlideScope) "Show every slide's tracks" else "Showing every slide's tracks", shortcut = null) {
                    CompactToggleChip(
                        label = "All",
                        selected = !isSlideScope,
                        onClick = {
                            controller.viewport.markSurfaceActive(surface)
                            controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                        },
                        tag = "ciacola-timeline-filter-all",
                    )
                }
            }
            TransportZoomControls(
                controller = controller,
                mode = effectiveZoomMode,
                canvasWidthPx = canvasWidthPx,
                surface = surface,
                nowMs = { transportNowMs(controller) },
                docSnapshot = docSnapshot,
                scopeInMenu = showTrackControls && effectiveScopeInMenu,
                playbackTogglesInMenu = !showPlaybackTogglesInline,
            )
            ExpandToggle(isExpanded, onToggleExpanded)
            trailingToolbarContent?.invoke()
        }
    }
}

@Composable
private fun ExpandToggle(isExpanded: Boolean, onToggleExpanded: (() -> Unit)?) {
    if (onToggleExpanded == null) return
    DocumentTransportIconButton(
        icon = if (isExpanded) AllIconsKeys.General.CollapseComponent else AllIconsKeys.General.ExpandComponent,
        contentDescription = if (isExpanded) "Collapse timeline" else "Expand timeline tracks",
        shortcut = StudioKeymap.Default.shortcutText(StudioActions.Timeline),
        testTag = "ciacola-timeline-expand-toggle",
        onClick = onToggleExpanded,
    )
}

@Composable
private fun TransportSearchField(
    controller: DocumentTimelineController,
    width: Dp,
    autoFocus: Boolean,
    focusRequestKey: Int,
    onFocused: () -> Unit,
    onBlurEmpty: () -> Unit,
) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState(initialText = controller.trackSearchQuery))
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var hadFocus by remember { mutableStateOf(false) }
    // One collector for the whole field instead of an effect restarted on every keystroke (#230).
    LaunchedEffect(searchState, controller) {
        snapshotFlow { searchState.textFieldState.text.toString() }.collect { next ->
            if (controller.trackSearchQuery != next) controller.trackSearchQuery = next
        }
    }
    LaunchedEffect(controller.trackSearchQuery) {
        if (searchState.textFieldState.text.toString() != controller.trackSearchQuery) {
            searchState.textFieldState.setTextAndPlaceCursorAtEnd(controller.trackSearchQuery)
        }
    }
    val latestOnFocused by rememberUpdatedState(onFocused)
    // Keyed by the find-request count too, so every Ctrl/Cmd+F refocuses the field even while it
    // stays open (non-empty query) and autoFocus never changes.
    LaunchedEffect(autoFocus, focusRequestKey) {
        if (!autoFocus) return@LaunchedEffect
        runCatching { focusRequester.requestFocus() }
        // Already focused: no focus-gain callback will come, so mark the request handled here.
        if (hadFocus) latestOnFocused()
    }
    ShortcutTooltip("Filter tracks", shortcutText(TimelineShortcuts.FindTrack)) {
        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        NoTouchSelectionHandles {
            SearchTextField(
                state = searchState,
                placeholder = {
                    Text(
                        text = "Filter tracks",
                        style = studioCaptionStyle(),
                        color = studioSecondaryTextColor(JewelTheme.isDark),
                        maxLines = 1,
                    )
                },
                modifier = Modifier
                    .width(width)
                    .height(STUDIO_CONTROL_HEIGHT)
                    .focusRequester(focusRequester)
                    .onFocusChanged { st ->
                        if (!hadFocus && st.hasFocus) onFocused()
                        if (hadFocus && !st.hasFocus && searchState.textFieldState.text.isEmpty()) onBlurEmpty()
                        hadFocus = st.hasFocus
                    }
                    // Esc clears the query and leaves the field, instead of reaching the timeline's own
                    // Esc (which would clear the track selection).
                    .shortcut(StudioActions.Cancel) {
                        searchState.textFieldState.clearText()
                        controller.trackSearchQuery = ""
                        focusManager.clearFocus()
                    }
                    .studioTextInputFocus()
                    .testTag("ciacola-doc-timeline-search"),
            )
        }
    }
}

/**
 * Why Previous ([delta] < 0) or Next build step cannot move from the playhead, or `null` when it can.
 * Mirrors [DocumentTimelineController.stepBeat]: with "This slide" on, stepping stays on the slide.
 */
internal fun buildStepBlockedReason(controller: DocumentTimelineController, delta: Int): String? {
    val slideOnly = controller.playCurrentSlideOnly
    val all = controller.snapshot.snapshot.eventBeats
    val beats = if (slideOnly) all.filter { it.sceneIndex == controller.currentPresentedSceneIndex } else all
    if (beats.isEmpty()) return if (slideOnly) "This slide has no build steps" else "This deck has no build steps"
    val playheadMs = controller.playheadMs
    return when {
        delta < 0 && playheadMs <= beats.first().timeMs + 2 ->
            if (slideOnly) "Already at this slide's first build step" else "Already at the start of the deck"
        delta > 0 && !slideOnly && playheadMs >= controller.snapshot.snapshot.totalDurationMs - 2 ->
            "Already at the end of the deck"
        else -> null
    }
}

/** Asks the transport bar to reveal and focus its track filter (Ctrl/Cmd+F in the timeline). */
@Stable
internal class TrackFilterFocusRequest {
    var count by mutableIntStateOf(0)
        private set

    fun request() {
        count++
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TransportZoomControls(
    controller: DocumentTimelineController,
    mode: TransportZoomMode,
    canvasWidthPx: Int,
    surface: TimelineSurface,
    nowMs: () -> Int,
    docSnapshot: DocumentTimelineSnapshot,
    scopeInMenu: Boolean = false,
    playbackTogglesInMenu: Boolean = false,
) {
    val viewport = controller.viewport
    val isSlideScope = controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide
    val isLargeDeck = docSnapshot.snapshot.slides.size > 12
    val zoomOut = {
        viewport.markSurfaceActive(surface)
        viewport.animated(surface) { zoomBy(factor = 0.7f, anchorX = canvasWidthPx / 2f, surface = surface) }
    }
    val zoomIn = {
        viewport.markSurfaceActive(surface)
        viewport.animated(surface) { zoomBy(factor = 1.4f, anchorX = canvasWidthPx / 2f, surface = surface) }
    }
    val fit = {
        viewport.markSurfaceActive(surface)
        controller.fitCurrentScope(surface)
    }
    val fitSlide = {
        viewport.markSurfaceActive(surface)
        viewport.noteUserNavigation()
        controller.activeSlideTimeRange()?.let { (start, end) -> viewport.animated(surface) { zoomToRange(start, end, surface = surface) } }
        Unit
    }
    val fitTooltip = if (isSlideScope) "Fit the current slide to the timeline width" else "Fit the whole deck to the timeline width"

    when (mode) {
        TransportZoomMode.Menu -> {
            var open by remember { mutableStateOf(false) }
            Box {
                ShortcutTooltip("Zoom and view options", shortcut = null, enabled = !open) {
                    CompactTextButton("View ▾", { open = !open }, "ciacola-doc-timeline-zoom-menu")
                }
                if (open) {
                    PopupMenu(
                        onDismissRequest = {
                            open = false
                            true
                        },
                        horizontalAlignment = Alignment.End,
                        popupProperties = PopupProperties(focusable = true),
                        modifier = Modifier.testTag("ciacola-doc-timeline-zoom-popup"),
                    ) {
                        selectableItem(selected = false, keybinding = setOf(shortcutText(TimelineShortcuts.ZoomIn)), onClick = { open = false; zoomIn() }) {
                            Text("Zoom in", style = studioLabelStyle())
                        }
                        selectableItem(selected = false, keybinding = setOf(shortcutText(TimelineShortcuts.ZoomOut)), onClick = { open = false; zoomOut() }) {
                            Text("Zoom out", style = studioLabelStyle())
                        }
                        selectableItem(selected = false, keybinding = setOf(shortcutText(TimelineShortcuts.Fit)), onClick = { open = false; fit() }) {
                            Text(if (isSlideScope) "Fit slide" else "Fit deck", style = studioLabelStyle())
                        }
                        if (!isSlideScope) {
                            selectableItem(selected = false, onClick = { open = false; fitSlide() }) {
                                Text("Zoom to current slide", style = studioLabelStyle())
                            }
                        }
                        if (scopeInMenu) {
                            passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
                            selectableItem(
                                selected = isSlideScope,
                                iconKey = viewMenuCheck(isSlideScope),
                                onClick = {
                                    open = false
                                    controller.viewport.markSurfaceActive(surface)
                                    controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
                                },
                            ) { ViewMenuLabel("Show this slide's tracks", isSlideScope, "ciacola-timeline-filter-current") }
                            selectableItem(
                                selected = !isSlideScope,
                                iconKey = viewMenuCheck(!isSlideScope),
                                onClick = {
                                    open = false
                                    controller.viewport.markSurfaceActive(surface)
                                    controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                                },
                            ) { ViewMenuLabel("Show all tracks", !isSlideScope, "ciacola-timeline-filter-all") }
                        }
                        if (playbackTogglesInMenu) {
                            passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
                            selectableItem(
                                selected = controller.playCurrentSlideOnly,
                                iconKey = viewMenuCheck(controller.playCurrentSlideOnly),
                                onClick = { open = false; controller.playCurrentSlideOnly = !controller.playCurrentSlideOnly },
                            ) { ViewMenuLabel("Play & scrub this slide only", controller.playCurrentSlideOnly, "ciacola-timeline-this-slide-only") }
                            selectableItem(
                                selected = controller.previewLoopsLive,
                                iconKey = viewMenuCheck(controller.previewLoopsLive),
                                onClick = { open = false; controller.previewLoopsLive = !controller.previewLoopsLive },
                            ) { ViewMenuLabel("Preview loops live", controller.previewLoopsLive, "ciacola-timeline-preview-loops") }
                        }
                    }
                }
            }
        }
        TransportZoomMode.Buttons, TransportZoomMode.Slider -> {
            DocumentTransportIconButton(
                icon = AllIconsKeys.Graph.ZoomOut,
                contentDescription = "Zoom out",
                shortcut = shortcutText(TimelineShortcuts.ZoomOut),
                testTag = "ciacola-doc-timeline-zoom-out",
                onClick = zoomOut,
            )
            if (mode == TransportZoomMode.Slider) {
                ShortcutTooltip("Zoom", shortcutText(TimelineShortcuts.ZoomIn, TimelineShortcuts.ZoomOut)) {
                    ZoomSlider(controller, canvasWidthPx, surface, nowMs)
                }
            }
            DocumentTransportIconButton(
                icon = AllIconsKeys.Graph.ZoomIn,
                contentDescription = "Zoom in",
                shortcut = shortcutText(TimelineShortcuts.ZoomIn),
                testTag = "ciacola-doc-timeline-zoom-in",
                onClick = zoomIn,
            )
            ShortcutTooltip(fitTooltip, shortcutText(TimelineShortcuts.Fit)) {
                CompactTextButton("Fit", fit, "ciacola-doc-timeline-fit-all")
            }
            if (mode == TransportZoomMode.Slider && isLargeDeck && !isSlideScope) {
                ShortcutTooltip("Zoom to the current slide's time span", shortcut = null) {
                    CompactTextButton("Fit slide", fitSlide, "ciacola-doc-timeline-fit-slide")
                }
            }
        }
    }
}

/** A check mark on the View menu's options that are on (#184). */
private fun viewMenuCheck(on: Boolean): IconKey? = if (on) AllIconsKeys.Actions.Checked else null

/** A View menu option's label, which also tells assistive tech whether the option is on. */
@Composable
private fun ViewMenuLabel(text: String, on: Boolean, testTag: String) {
    Text(
        text,
        style = studioLabelStyle(),
        modifier = Modifier
            .semantics { stateDescription = if (on) "Checked" else "Not checked" }
            .testTag(testTag),
    )
}

@Composable
private fun ZoomSlider(
    controller: DocumentTimelineController,
    canvasWidthPx: Int,
    surface: TimelineSurface,
    nowMs: () -> Int,
) {
    val viewport = controller.viewport
    val minZoom = viewport.minZoomDpPerMs(surface).coerceAtMost(MAX_DP_PER_MS)
    val logMin = ln(minZoom.coerceAtLeast(MIN_DP_PER_MS))
    val logMax = ln(MAX_DP_PER_MS)
    val sliderValue = if (logMax > logMin) {
        ((ln(viewport.dpPerMs.coerceAtLeast(MIN_DP_PER_MS)) - logMin) / (logMax - logMin)).coerceIn(0f, 1f)
    } else {
        0f
    }
    var zoomDragging by remember(surface) { mutableStateOf(false) }
    var zoomHadFocus by remember(surface) { mutableStateOf(false) }
    var localZoomValue by remember(surface) { mutableFloatStateOf(sliderValue) }
    LaunchedEffect(sliderValue, zoomDragging) { if (!zoomDragging) localZoomValue = sliderValue }
    Slider(
        value = if (zoomDragging) localZoomValue else sliderValue,
        onValueChange = { v ->
            zoomDragging = true
            val clamped = v.coerceIn(0f, 1f)
            localZoomValue = clamped
            viewport.markSurfaceActive(surface)
            val anchor = viewport.xForTime(nowMs().toFloat(), surface).coerceIn(0f, canvasWidthPx.toFloat().coerceAtLeast(1f))
            viewport.setZoomDpPerMs(exp(logMin + clamped * (logMax - logMin)), anchor, surface)
        },
        onValueChangeFinished = { zoomDragging = false },
        modifier = Modifier
            .width(84.dp)
            // The focused slider moves with the arrows, so the window's playhead arrows leave them to it.
            .keepsPlayheadArrows()
            .onFocusChanged { focusState ->
                if (focusState.hasFocus) {
                    zoomHadFocus = true
                } else if (zoomHadFocus) {
                    zoomHadFocus = false
                    zoomDragging = false
                }
            }
            .testTag("ciacola-timeline-zoom-slider"),
    )
}

/** The time the transport bar shows: the loop's own scrub time inside a loop, otherwise the playhead. */
private fun transportNowMs(controller: DocumentTimelineController): Int {
    if (controller.activeSubCompLoopId == null) return controller.playheadMs
    return (controller.subCompositionScrubMillis ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/**
 * The [PlayheadReadout] of the transport bar. It is the only part of the bar that reads the
 * playhead, so moving the playhead recomposes this scope and not the bar.
 */
@Composable
private fun TransportPlayheadReadout(
    controller: DocumentTimelineController,
    docSnapshot: DocumentTimelineSnapshot,
    compact: Boolean,
    onGoToSlide: (() -> Unit)?,
) {
    val activeSubLoopId = controller.activeSubCompLoopId
    val nowMs = transportNowMs(controller)
    val fallbackIndex = Storyboard.Index(
        sceneIndex = controller.currentPresentedSceneIndex,
        frameIndex = controller.currentPresentedBeatIndex,
    )
    val playheadLocation = timelinePlayheadLocation(
        snapshot = docSnapshot.snapshot,
        timeMs = nowMs,
        activeSubLoopId = activeSubLoopId,
        fallbackIndex = fallbackIndex,
        sceneBeatsCountProvider = { sIdx -> docSnapshot.snapshot.slides.getOrNull(sIdx)?.beatCount ?: 1 },
        playCurrentSlideOnly = controller.playCurrentSlideOnly,
    )
    // The readout uses the ruler's time format for this timeline (the loop's own, inside a loop).
    val readoutTotalMs = controller.activeSubCompLoopRef()?.effectivePeriodMs?.toInt() ?: docSnapshot.snapshot.totalDurationMs
    val readoutTime = formatTimelineReadoutTime(nowMs, readoutTotalMs)
    PlayheadReadout(
        text = if (compact) {
            "$readoutTime · ${playheadLocation.readoutLabel().substringBefore(" ·").substringBefore(" →")}"
        } else {
            "$readoutTime · ${playheadLocation.readoutLabel()}"
        },
        description = "Playhead · ${playheadLocation.description()}",
        onGoToSlide = onGoToSlide,
    )
}

/**
 * The playhead readout: plain toolbar text (time and place) with a tooltip saying where the playhead
 * is in words. With [onGoToSlide] it is also a button that opens Go to Slide.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayheadReadout(text: String, description: String, onGoToSlide: (() -> Unit)?) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val colors = JewelTheme.globalColors
    Tooltip(
        tooltip = {
            Column {
                Text(description)
                if (onGoToSlide != null) Text("Click to go to a slide", color = colors.text.info)
            }
        },
    ) {
        Box(
            modifier = Modifier
                .height(STUDIO_CONTROL_HEIGHT)
                .then(
                    if (onGoToSlide != null) {
                        Modifier
                            .background(if (hovered) studioHoverFill() else Color.Transparent, STUDIO_CONTROL_SHAPE)
                            .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onGoToSlide)
                    } else {
                        Modifier.hoverable(interaction)
                    },
                )
                .padding(horizontal = 4.dp)
                .semantics(mergeDescendants = true) { contentDescription = description }
                .testTag("ciacola-doc-timeline-playhead-readout"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = studioLabelStyle().copy(fontFeatureSettings = "tnum"),
                color = colors.text.normal,
                maxLines = 1,
            )
        }
    }
}

/** The loop sub-comp's breadcrumb: `Slide 3 › Ambient Vertex Mesh loop`, on the slide the loop was opened from. */
internal fun loopSubCompBreadcrumb(sceneIndices: Collection<Int>, presentedScene: Int, label: String): String {
    val scene = presentedScene.takeIf { it in sceneIndices } ?: sceneIndices.minOrNull()
    val name = if (label.trimEnd().endsWith("loop", ignoreCase = true)) label else "$label loop"
    return if (scene == null) name else "Slide ${scene + 1} › $name"
}
