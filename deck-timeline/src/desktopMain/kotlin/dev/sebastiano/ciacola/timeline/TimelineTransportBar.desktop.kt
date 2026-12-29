@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.SliderKeys
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.WindowRelativeWidth
import dev.sebastiano.ciacola.ui.endsKeyEditOnFocusLoss
import dev.sebastiano.ciacola.ui.measureWindowInset
import dev.sebastiano.ciacola.ui.rememberWindowWidthClass
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.math.exp
import kotlin.math.ln
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.ActionButton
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
internal val TRANSPORT_BUTTONS_MIN_WIDTH: Dp = 640.dp
internal val TRANSPORT_FILTER_FIELD_MIN_WIDTH: Dp = 880.dp
internal val TRANSPORT_SCOPE_MIN_WIDTH: Dp = 440.dp
internal val TRANSPORT_DECK_TOOLBAR_MIN_WIDTH: Dp = 1_100.dp
internal val TRANSPORT_DECK_TOOLBAR_BUDGET: Dp = 220.dp

/**
 * Three fixed priority groups: (1) transport + timecode + expand chevron never hide; (2) scope and
 * zoom collapse from the slider to the zoom buttons and Fit, then to the View menu; (3) the filter
 * field collapses to a search icon.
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
    modifier: Modifier = Modifier,
    focusable: Boolean = true,
    onClick: () -> Unit,
) {
    val enabled = disabledReason == null
    ShortcutTooltip(contentDescription, shortcut, detail = disabledReason) {
        // Jewel draws the focus; the registration only keeps Space and Enter on the button. Inside a
        // keyboard group the button is not focusable: the group holds focus and draws the ring.
        IconButton(
            onClick = onClick,
            enabled = enabled,
            focusable = focusable,
            modifier = modifier
                .size(STUDIO_CONTROL_HEIGHT)
                .studioActivatableControl()
                .testTag(testTag)
                .clipDisabledFilter(),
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
 *
 * Each group of plain buttons is one Tab stop with roving focus (#240), see [TransportItem]. The
 * editable controls (the track filter, the scope, the zoom slider, Fit and its menu) stay Tab stops
 * of their own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentTimelineTransportBar(
    controller: DocumentTimelineController,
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
    val transportRoving = rememberRovingFocusState()
    val focusRing = rememberAccessibleFocusRingColor()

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
        // True while the filter is open for typing. It ends when the filter loses the focus, at every width: a
        // later, narrower bar would otherwise open the filter again and take the keyboard.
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
            val transportItems = transportGroupItems(
                controller = controller,
                inLoop = activeSubLoopId != null,
                previousEnabled = previousBlockedReason == null,
                nextEnabled = nextBlockedReason == null,
                onGoToSlide = onGoToSlide,
                showInlineUndoRedo = showInlineUndoRedo,
            )
            fun Modifier.transport(item: TransportItem) = transportItem(transportRoving, transportItems, item, focusRing)
            fun click(item: TransportItem) = transportRoving.clickTransportItem(transportItems, item)
            Row(
                modifier = Modifier
                    .transportGroup(transportRoving, transportItems, name = "Transport")
                    .testTag("ciacola-timeline-transport-group"),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (activeSubLoopId != null) {
                    IconActionButton(
                        key = AllIconsKeys.Actions.Back,
                        contentDescription = "Back to Slide Timeline",
                        onClick = { click(TransportItem.BackToSlide) },
                        focusable = false,
                        modifier = Modifier.transport(TransportItem.BackToSlide).testTag("ciacola-timeline-exit-subcomp").clipDisabledFilter(),
                        tooltip = { ShortcutTooltipContent("Back to Slide Timeline", StudioKeymap.Default.shortcutText(StudioActions.Cancel)) },
                    )
                } else {
                    DocumentTransportIconButton(
                        icon = AllIconsKeys.Actions.Play_first,
                        contentDescription = "Previous Build Step",
                        shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelinePreviousStep),
                        testTag = "ciacola-timeline-prev-beat",
                        disabledReason = previousBlockedReason,
                        modifier = Modifier.transport(TransportItem.Previous),
                        focusable = false,
                    ) { click(TransportItem.Previous) }
                }
                DocumentTransportIconButton(
                    icon = if (controller.isPlaying) AllIconsKeys.Actions.Pause else AllIconsKeys.Actions.Execute,
                    contentDescription = if (controller.isPlaying) "Pause" else "Play",
                    // Space and K, from the keymap: both play and pause with the tracks open or collapsed.
                    shortcut = StudioKeymap.Default.allShortcutsText(StudioActions.PlayPause, StudioActions.TimelinePlayPause),
                    testTag = "ciacola-timeline-play",
                    modifier = Modifier.transport(TransportItem.PlayPause),
                    focusable = false,
                ) { click(TransportItem.PlayPause) }
                if (activeSubLoopId == null) {
                    DocumentTransportIconButton(
                        icon = AllIconsKeys.Actions.Play_last,
                        contentDescription = "Next Build Step",
                        shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelineNextStep),
                        testTag = "ciacola-timeline-next-beat",
                        disabledReason = nextBlockedReason,
                        modifier = Modifier.transport(TransportItem.Next),
                        focusable = false,
                    ) { click(TransportItem.Next) }
                }

                TransportPlayheadReadout(
                    controller,
                    compact = effectiveCompactTimecode,
                    onGoToSlide = if (onGoToSlide != null) ({ click(TransportItem.Readout) }) else null,
                    modifier = Modifier.transport(TransportItem.Readout),
                )

                if (showInlineUndoRedo) {
                    val keymap = StudioKeymap.Default
                    DocumentTransportIconButton(
                        icon = AllIconsKeys.Actions.Undo,
                        contentDescription = "Undo",
                        shortcut = keymap.shortcutText(StudioActions.Undo),
                        testTag = "ciacola-doc-timeline-undo",
                        disabledReason = "Nothing to undo".takeUnless { controller.store.canUndo },
                        modifier = Modifier.transport(TransportItem.Undo),
                        focusable = false,
                    ) { click(TransportItem.Undo) }
                    DocumentTransportIconButton(
                        icon = AllIconsKeys.Actions.Redo,
                        contentDescription = "Redo",
                        shortcut = keymap.shortcutText(StudioActions.Redo),
                        testTag = "ciacola-doc-timeline-redo",
                        disabledReason = "Nothing to redo".takeUnless { controller.store.canRedo },
                        modifier = Modifier.transport(TransportItem.Redo),
                        focusable = false,
                    ) { click(TransportItem.Redo) }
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
                TimelineToolbarGroupDivider()
                TimelinePlaybackToggles(controller)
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
                    onFocused = {
                        handledFocusRequest = focusRequestCount
                        searchOpen = true
                    },
                    onBlur = { searchOpen = false },
                )
            } else {
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Actions.Search,
                    contentDescription = "Filter tracks",
                    shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelineFindTrack),
                    testTag = "ciacola-doc-timeline-search-toggle",
                ) { searchOpen = true }
            }

            // ── Priority 2: scope + zoom ────────────────────────────────────────────────────────
            if (showTrackControls && !effectiveScopeInMenu) {
                TimelineToolbarGroupDivider()
                TimelineTrackScopeControl(controller, surface)
            }
            TimelineToolbarGroupDivider()
            TransportZoomControls(
                controller = controller,
                mode = effectiveZoomMode,
                canvasWidthPx = canvasWidthPx,
                surface = surface,
                nowMs = { transportNowMs(controller) },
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
    onBlur: () -> Unit,
) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState(initialText = controller.trackSearchQuery))
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var hadFocus by remember { mutableStateOf(false) }
    // One collector for the whole field instead of an effect restarted on every keystroke (#230).
    LaunchedEffect(searchState, controller) {
        snapshotFlow { searchState.textFieldState.text.toString() }.collect { next ->
            if (controller.trackSearchQuery == next) return@collect
            // The field's clear button takes the focus and then goes away. The field gets it back first: a
            // narrow bar closes an empty filter without the focus. Esc and a clear from outside set the
            // query themselves, so they do not come here.
            if (next.isEmpty()) runCatching { focusRequester.requestFocus() }
            controller.trackSearchQuery = next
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
    ShortcutTooltip("Filter tracks", StudioKeymap.Default.shortcutText(StudioActions.TimelineFindTrack)) {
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
                        if (hadFocus && !st.hasFocus) onBlur()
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
        // The time of a step is where it comes to rest. After it, the slide has no other step.
        delta > 0 && slideOnly && playheadMs >= beats.last().timeMs - 2 -> "Already at this slide's last build step"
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
    scopeInMenu: Boolean = false,
    playbackTogglesInMenu: Boolean = false,
) {
    val viewport = controller.viewport
    val isSlideScope = controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide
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
    val fitDeck = {
        viewport.markSurfaceActive(surface)
        viewport.animated(surface) { zoomToFit(surface) }
    }

    when (mode) {
        TransportZoomMode.Menu -> {
            var open by remember { mutableStateOf(false) }
            Box {
                IconActionButton(
                    key = AllIconsKeys.Actions.More,
                    contentDescription = "Zoom and view options",
                    onClick = { open = !open },
                    modifier = Modifier.testTag("ciacola-doc-timeline-zoom-menu").clipDisabledFilter(),
                    tooltip = { ShortcutTooltipContent("Zoom and view options", shortcut = null) },
                )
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
                        selectableItem(
                            selected = false,
                            keybinding = setOfNotNull(StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomIn)),
                            onClick = { open = false; zoomIn() },
                        ) {
                            Text("Zoom in", style = studioLabelStyle())
                        }
                        selectableItem(
                            selected = false,
                            keybinding = setOfNotNull(StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomOut)),
                            onClick = { open = false; zoomOut() },
                        ) {
                            Text("Zoom out", style = studioLabelStyle())
                        }
                        selectableItem(
                            selected = false,
                            keybinding = setOfNotNull(StudioKeymap.Default.shortcutText(StudioActions.TimelineFit)).takeIf { isSlideScope },
                            onClick = { open = false; fitSlide() },
                        ) {
                            Text(TimelineToolbarLabels.FitSlide, style = studioLabelStyle())
                        }
                        selectableItem(
                            selected = false,
                            keybinding = setOfNotNull(StudioKeymap.Default.shortcutText(StudioActions.TimelineFit)).takeUnless { isSlideScope },
                            onClick = { open = false; fitDeck() },
                        ) {
                            Text(TimelineToolbarLabels.FitDeck, style = studioLabelStyle())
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
                            ) { ViewMenuLabel("Show This Slide's Tracks", isSlideScope, "ciacola-timeline-filter-current") }
                            selectableItem(
                                selected = !isSlideScope,
                                iconKey = viewMenuCheck(!isSlideScope),
                                onClick = {
                                    open = false
                                    controller.viewport.markSurfaceActive(surface)
                                    controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                                },
                            ) { ViewMenuLabel("Show All Slides' Tracks", !isSlideScope, "ciacola-timeline-filter-all") }
                        }
                        if (playbackTogglesInMenu) {
                            passiveItem { Divider(Orientation.Horizontal, Modifier.fillMaxWidth().padding(vertical = 2.dp)) }
                            selectableItem(
                                selected = controller.playCurrentSlideOnly,
                                iconKey = viewMenuCheck(controller.playCurrentSlideOnly),
                                onClick = { open = false; controller.playCurrentSlideOnly = !controller.playCurrentSlideOnly },
                            ) { ViewMenuLabel(TimelineToolbarLabels.KeepOnSlide, controller.playCurrentSlideOnly, "ciacola-timeline-this-slide-only") }
                            selectableItem(
                                selected = controller.previewLoopsLive,
                                iconKey = viewMenuCheck(controller.previewLoopsLive),
                                onClick = { open = false; controller.previewLoopsLive = !controller.previewLoopsLive },
                            ) { ViewMenuLabel(TimelineToolbarLabels.PreviewLoops, controller.previewLoopsLive, "ciacola-timeline-preview-loops") }
                        }
                    }
                }
            }
        }
        TransportZoomMode.Buttons, TransportZoomMode.Slider -> {
            // Zoom out and Zoom in are one Tab stop. The slider between them is an editable control,
            // so it is the next Tab stop, and the arrows move it while it has focus.
            val roving = rememberRovingFocusState()
            val ring = rememberAccessibleFocusRingColor()
            val items = listOf(
                TransportGroupItem(TransportItem.ZoomOut, "Zoom out", run = zoomOut),
                TransportGroupItem(TransportItem.ZoomIn, "Zoom in", run = zoomIn),
            )
            Row(
                modifier = Modifier.transportGroup(roving, items, name = "Zoom").testTag("ciacola-timeline-zoom-group"),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Graph.ZoomOut,
                    contentDescription = "Zoom out",
                    shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomOut),
                    testTag = "ciacola-doc-timeline-zoom-out",
                    modifier = Modifier.transportItem(roving, items, TransportItem.ZoomOut, ring),
                    focusable = false,
                ) { roving.clickTransportItem(items, TransportItem.ZoomOut) }
                if (mode == TransportZoomMode.Slider) {
                    val zoomKeys = listOfNotNull(
                        StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomIn),
                        StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomOut),
                    )
                    ShortcutTooltip("Zoom", zoomKeys.joinToString(" / ")) {
                        ZoomSlider(controller, canvasWidthPx, surface, nowMs)
                    }
                }
                DocumentTransportIconButton(
                    icon = AllIconsKeys.Graph.ZoomIn,
                    contentDescription = "Zoom in",
                    shortcut = StudioKeymap.Default.shortcutText(StudioActions.TimelineZoomIn),
                    testTag = "ciacola-doc-timeline-zoom-in",
                    modifier = Modifier.transportItem(roving, items, TransportItem.ZoomIn, ring),
                    focusable = false,
                ) { roving.clickTransportItem(items, TransportItem.ZoomIn) }
            }
            TimelineFitSplitButton(isSlideScope = isSlideScope, onFitScope = fit, onFitSlide = fitSlide, onFitDeck = fitDeck)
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
    val zoomKeys = remember(surface) { SliderKeys() }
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
            .endsKeyEditOnFocusLoss(zoomKeys) { zoomDragging = false }
            .testTag("ciacola-timeline-zoom-slider"),
    )
}

/** The time the transport bar shows: the loop's own scrub time inside a loop, otherwise the playhead. */
private fun transportNowMs(controller: DocumentTimelineController): Int {
    if (controller.activeSubCompLoopId == null) return controller.playheadMs
    return (controller.subCompositionScrubMillis ?: 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** Where the playhead is, for the transport bar's readout: inside a loop, the loop's own place. */
private fun transportPlayheadLocation(
    controller: DocumentTimelineController,
    docSnapshot: DocumentTimelineSnapshot,
    nowMs: Int,
): TimelinePlayheadLocation = timelinePlayheadLocation(
    snapshot = docSnapshot.snapshot,
    timeMs = nowMs,
    activeSubLoopId = controller.activeSubCompLoopId,
    fallbackIndex = Storyboard.Index(
        sceneIndex = controller.currentPresentedSceneIndex,
        frameIndex = controller.currentPresentedBeatIndex,
    ),
    sceneBeatsCountProvider = { sIdx -> docSnapshot.snapshot.slides.getOrNull(sIdx)?.beatCount ?: 1 },
    playCurrentSlideOnly = controller.playCurrentSlideOnly,
)

/** The readout's text: the time in the ruler's format for this timeline (the loop's own, inside a loop) and the place. */
private fun transportReadoutText(
    controller: DocumentTimelineController,
    compact: Boolean,
): String {
    val docSnapshot = controller.snapshot
    val nowMs = transportNowMs(controller)
    val readoutTotalMs = controller.activeSubCompLoopRef()?.effectivePeriodMs?.toInt() ?: docSnapshot.snapshot.totalDurationMs
    val readoutTime = formatTimelineReadoutTime(nowMs, readoutTotalMs)
    val label = transportPlayheadLocation(controller, docSnapshot, nowMs).readoutLabel()
    return if (compact) {
        "$readoutTime · ${label.substringBefore(" ·").substringBefore(" →")}"
    } else {
        "$readoutTime · $label"
    }
}

/**
 * The [PlayheadReadout] of the transport bar. The time changes on every frame of playback or a
 * scrub, so the readout's text reads the playhead in the layout and draw phases. Composition reads
 * only the place in words, which changes at build steps and slides, so playback recomposes nothing
 * here between those (#226). The plan is read the same way: a bar drag re-plans on every move, and
 * recomposes the readout only when the place in words changes.
 */
@Composable
private fun TransportPlayheadReadout(
    controller: DocumentTimelineController,
    compact: Boolean,
    onGoToSlide: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelinePlayheadReadout)
    val description by remember(controller) {
        derivedStateOf {
            "Playhead · ${transportPlayheadLocation(controller, controller.snapshot, transportNowMs(controller)).description()}"
        }
    }
    val text = remember(controller, compact) { { transportReadoutText(controller, compact) } }
    PlayheadReadout(text = text, description = description, onGoToSlide = onGoToSlide, modifier = modifier)
}

/**
 * The playhead readout: plain toolbar text (time and place) with a tooltip saying where the playhead
 * is in words. With [onGoToSlide] it is also a stock Jewel toolbar button that opens Go to Slide, so
 * Jewel draws its hover and press. It is a control of the transport group, so the group holds focus
 * and draws the ring on it. [text] is read when the text measures and draws.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayheadReadout(text: () -> String, description: String, onGoToSlide: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = JewelTheme.globalColors
    // The same style and colour that a Jewel Text with this style and colour resolves to.
    val textStyle = studioLabelStyle().copy(fontFeatureSettings = "tnum").merge(TextStyle(color = colors.text.normal))
    val readoutText: @Composable () -> Unit = {
        Box(Modifier.timelineLiveText(textStyle, text))
    }
    Tooltip(
        tooltip = {
            Column {
                Text(description)
                if (onGoToSlide != null) Text("Click to go to a slide", color = colors.text.info)
            }
        },
    ) {
        if (onGoToSlide != null) {
            ActionButton(
                onClick = onGoToSlide,
                focusable = false,
                modifier = modifier
                    .height(STUDIO_CONTROL_HEIGHT)
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .testTag("ciacola-doc-timeline-playhead-readout")
                    .clipDisabledFilter(),
                content = readoutText,
            )
        } else {
            Box(
                modifier = Modifier
                    .height(STUDIO_CONTROL_HEIGHT)
                    .padding(horizontal = 4.dp)
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .testTag("ciacola-doc-timeline-playhead-readout"),
                contentAlignment = Alignment.Center,
                content = { readoutText() },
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

/** The transport group's controls, in display order (see [TransportItem]). */
internal fun transportGroupItems(
    controller: DocumentTimelineController,
    inLoop: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onGoToSlide: (() -> Unit)?,
    showInlineUndoRedo: Boolean,
): List<TransportGroupItem> = buildList {
    if (inLoop) {
        add(TransportGroupItem(TransportItem.BackToSlide, "Back to Slide Timeline") { controller.exitLoopSubComp() })
    } else {
        add(TransportGroupItem(TransportItem.Previous, "Previous Build Step", previousEnabled) { controller.stepBeat(-1) })
    }
    add(TransportGroupItem(TransportItem.PlayPause, if (controller.isPlaying) "Pause" else "Play") { controller.togglePlayback() })
    if (!inLoop) add(TransportGroupItem(TransportItem.Next, "Next Build Step", nextEnabled) { controller.stepBeat(+1) })
    if (onGoToSlide != null) add(TransportGroupItem(TransportItem.Readout, "Go to Slide", run = onGoToSlide))
    if (showInlineUndoRedo) {
        add(TransportGroupItem(TransportItem.Undo, "Undo", controller.store.canUndo) { controller.performUndo() })
        add(TransportGroupItem(TransportItem.Redo, "Redo", controller.store.canRedo) { controller.performRedo() })
    }
}
