package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.studioDividerColor
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegionTracker
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadSpace
import dev.sebastiano.ciacola.ui.shortcut.studioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.resizePanelKeys
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.StudioSplitterDrag
import dev.sebastiano.ciacola.ui.StudioSplitterKeyCue
import dev.sebastiano.ciacola.ui.isLit
import dev.sebastiano.ciacola.ui.splitterPercentText
import dev.sebastiano.ciacola.ui.studioSplitterSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.ApplyChangedArguments
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * A 1dp line inside this node's bounds, in [color] (the focus colour), while focus is anywhere
 * inside it: the same quiet cue as the stage's hairline. Drawn over the content, so nothing moves.
 */
internal fun Modifier.timelineFocusHairline(enabled: Boolean, color: Color): Modifier =
    this then TimelineFocusHairlineElement(enabled, color)

private data class TimelineFocusHairlineElement(
    private val enabled: Boolean,
    private val color: Color,
) : ModifierNodeElement<TimelineFocusHairlineNode>() {
    override fun create() = TimelineFocusHairlineNode(enabled, color)

    override fun update(node: TimelineFocusHairlineNode) {
        node.update(enabled, color)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "timelineFocusHairline"
        properties["enabled"] = enabled
        properties["color"] = color
    }
}

/** Keeps the focused flag itself and redraws only when the line appears, goes, or changes colour. */
private class TimelineFocusHairlineNode(
    private var enabled: Boolean,
    private var color: Color,
) : Modifier.Node(), FocusEventModifierNode, DrawModifierNode {
    private var focused = false

    override val shouldAutoInvalidate: Boolean get() = false

    fun update(enabled: Boolean, color: Color) {
        if (enabled == this.enabled && color == this.color) return
        this.enabled = enabled
        this.color = color
        invalidateDraw()
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.hasFocus == focused) return
        focused = focusState.hasFocus
        if (isAttached) invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (enabled && focused) {
            val strokePx = 1.dp.toPx()
            drawRect(
                color = color,
                topLeft = Offset(strokePx / 2f, strokePx / 2f),
                size = Size(size.width - strokePx, size.height - strokePx),
                style = Stroke(width = strokePx),
            )
        }
    }

    override fun onReset() {
        focused = false
    }
}

/** Inset around the docked stage preview in Edit mode. */
internal val EDIT_STAGE_INSET = 8.dp

/** Default stage share of the docked split when the timeline is expanded (timeline = 34%). */
const val DEFAULT_TIMELINE_SPLIT_FRACTION: Float = 0.66f
internal const val MIN_SPLIT_FRACTION: Float = 0.28f
internal const val MAX_SPLIT_FRACTION: Float = 0.82f

/** Saveable-state keys of the docked bottom panel's two tab bodies: the timeline tracks and the alternate tab (Issues). */
private const val TIMELINE_DOCK_TAB_KEY = "timeline"
private const val ALTERNATE_DOCK_TAB_KEY = "alternate"

/**
 * Storyboard [EaselWindow] hosting the analytical document-backed Timeline Studio, docked in the
 * Story window ([StudioActions.Timeline]) or in a detached window ([StudioActions.DetachedTimeline]).
 */
@Stable
class DocumentTimelineWindow(
    controller: DocumentTimelineController,
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    suppressShortcutsProvider: () -> Boolean = { false },
    onReturnFocusToStage: (() -> Unit)? = null,
    /** Opens the host's Go to Slide command from the playhead readout; `null` leaves the readout inert. */
    onGoToSlide: (() -> Unit)? = null,
    trailingPane: (@Composable () -> Unit)? = null,
    leadingToolbarContent: (@Composable () -> Unit)? = null,
    /**
     * Window-global commands (Studio's mode, panel and undo keys) bound in the detached timeline
     * window. In the Story window the host binds them at its own focus root.
     */
    commandBindings: Modifier = Modifier,
    extraMenuContent: (@Composable MenuScope.() -> Unit)? = null,
    initialDocked: Boolean = false,
    initialDetachedVisible: Boolean = false,
    initialExpanded: Boolean = false,
    /** Full-width ~36dp App Bar rendered at the very top of the Story window (above stage + inspector). */
    topBarContent: (@Composable () -> Unit)? = null,
    /** Leading content of the bottom dock header (e.g. a `Timeline | Issues` tab switcher). */
    bottomDockHeaderLeading: (@Composable () -> Unit)? = null,
    /** Trailing content of the bottom dock header when [alternateBottomContent] is active. */
    bottomDockHeaderTrailing: (@Composable () -> Unit)? = null,
    /** When non-null, the bottom dock shows this (e.g. Issues) instead of the timeline tracks. */
    alternateBottomContent: (@Composable () -> Unit)? = null,
    /** Full-window overlay drawn above all Studio chrome (e.g. the Deck Theme dialog). */
    fullWindowOverlayContent: (@Composable () -> Unit)? = null,
    /** When `false` (e.g. Present mode), the slide renders full-bleed with zero Studio chrome. */
    showStudioChrome: Boolean = true,
    /** Called whenever the user drags or resets the stage/timeline split (persist it per deck). */
    onSplitFractionChanged: ((Float) -> Unit)? = null,
) : EaselWindow {
    // Snapshot state, so the window follows a change that [rememberDocumentTimelineWindow] makes once
    // the frame is applied (#228). They compare by identity: a lambda has no other equality.
    var currentPresetProvider: () -> DeckThemePreset by mutableStateOf(currentPresetProvider, referentialEqualityPolicy())
    var suppressShortcutsProvider: () -> Boolean by mutableStateOf(suppressShortcutsProvider, referentialEqualityPolicy())
    var onReturnFocusToStage: (() -> Unit)? by mutableStateOf(onReturnFocusToStage, referentialEqualityPolicy())
    var onGoToSlide: (() -> Unit)? by mutableStateOf(onGoToSlide, referentialEqualityPolicy())
    var leadingToolbarContent: (@Composable () -> Unit)? by mutableStateOf(leadingToolbarContent, referentialEqualityPolicy())
    var commandBindings: Modifier by mutableStateOf(commandBindings, referentialEqualityPolicy())
    var extraMenuContent: (@Composable MenuScope.() -> Unit)? by mutableStateOf(extraMenuContent, referentialEqualityPolicy())

    /**
     * When `true`, the window never pulls focus back to the stage (text input, or focus on Studio
     * chrome rendered outside this decorator: App Bar, Deck Theme dialog, Issues dock).
     */
    var suppressFocusRecoveryProvider: () -> Boolean = { this@DocumentTimelineWindow.suppressShortcutsProvider() }

    private var windowHasFocus by mutableStateOf(false)
    // Keyed per story slot: when the stage moves to a new slot, the old slot's last focus event must
    // not hide that the new one holds the keyboard.
    private val storySlotsWithFocus = mutableStateMapOf<Any, Boolean>()
    private val storyHasFocus: Boolean get() = storySlotsWithFocus.values.any { it }
    private var fallbackIsFocused by mutableStateOf(false)
    private var dockedRootIsFocused by mutableStateOf(false)

    /**
     * Whether the keyboard is on a control of this window outside the story (a timeline row, a Layers
     * entry, an inspector control): not on the stage or the slide surface around it, and not on one
     * of the window's own focus fallbacks, which only hold focus while the layout is changing.
     */
    val focusOnAuthoringControl: Boolean
        get() = windowHasFocus && !storyHasFocus && !fallbackIsFocused && !dockedRootIsFocused

    /** Notes whether the story (the stage and the slide surface around it) holds the keyboard. */
    @Composable
    private fun Modifier.trackStoryFocus(): Modifier {
        val slot = remember { Any() }
        DisposableEffect(slot) { onDispose { storySlotsWithFocus.remove(slot) } }
        return onFocusChanged { storySlotsWithFocus[slot] = it.hasFocus }.studioFocusRegion(StudioFocusRegion.Stage)
    }

    /**
     * Where the stage viewport is in the Story window, in window pixels, or `null` before it is laid
     * out. Studio keeps floating notices inside it, off the inspector and the timeline. Only layout
     * passes should read it: it changes whenever the stage moves or resizes.
     */
    var stageViewportBoundsInWindow: Rect? by mutableStateOf(null)
        private set

    /** Records the stage viewport's bounds. Writes only on a change, so a still stage invalidates nothing. */
    private fun Modifier.reportStageViewportBounds(): Modifier =
        onGloballyPositioned { stageViewportBoundsInWindow = it.boundsInWindow() }

    /** Snapshot-backed so a deck switch (new controller / pane) always recomposes the window. */
    var controller: DocumentTimelineController by mutableStateOf(controller)
    var trailingPane: (@Composable () -> Unit)? by mutableStateOf(trailingPane)

    override val name: String = "Timeline"
    override val minimumSize: DpSize get() = DpSize(720.dp, 420.dp)

    /** Full-width ~36dp App Bar rendered at the very top of the Story window (above stage + inspector). */
    var topBarContent: (@Composable () -> Unit)? by mutableStateOf(topBarContent)

    /** Leading content of the bottom dock header (e.g. a `Timeline | Issues` tab switcher). */
    var bottomDockHeaderLeading: (@Composable () -> Unit)? by mutableStateOf(bottomDockHeaderLeading)

    /** Trailing content of the bottom dock header when [alternateBottomContent] is active. */
    var bottomDockHeaderTrailing: (@Composable () -> Unit)? by mutableStateOf(bottomDockHeaderTrailing)

    /** When non-null, the bottom dock shows this (e.g. Issues) while stage + inspector stay visible. */
    var alternateBottomContent: (@Composable () -> Unit)? by mutableStateOf(alternateBottomContent)

    /** Applied around the bottom dock's [alternateBottomContent] and its header, for the owner's focus tracking and keys. */
    var alternateBottomModifier: Modifier by mutableStateOf(Modifier)

    /** Full-window overlay drawn above all Studio chrome (e.g. the Deck Theme dialog). */
    var fullWindowOverlayContent: (@Composable () -> Unit)? by mutableStateOf(fullWindowOverlayContent)

    /** When `false` (e.g. Present mode), the slide renders full-bleed with zero Studio chrome. */
    var showStudioChrome: Boolean by mutableStateOf(showStudioChrome)

    /** Called whenever the user drags or resets the stage/timeline split (persist it per deck). */
    var onSplitFractionChanged: ((Float) -> Unit)? by mutableStateOf(onSplitFractionChanged, referentialEqualityPolicy())

    var dockedInStoryWindow: Boolean by mutableStateOf(initialDocked)
    var detachedWindowVisible: Boolean by mutableStateOf(initialDetachedVisible)

    /**
     * Whether the docked timeline shows full tracks. Defaults to collapsed: only the compact
     * transport bar + header band (~60dp) sit under the stage until the author expands it.
     */
    var timelineExpanded: Boolean by mutableStateOf(initialExpanded)

    /** Stage share of the docked split when expanded (`0.66f` → timeline gets 34% of the height). */
    var splitFraction: Float by mutableFloatStateOf(DEFAULT_TIMELINE_SPLIT_FRACTION)

    fun toggleTimelineExpanded() {
        timelineExpanded = !timelineExpanded
    }

    /** Docks the timeline back in the main window, expanded, and closes the detached window. */
    fun dockInMainWindow() {
        detachedWindowVisible = false
        dockedInStoryWindow = true
        timelineExpanded = true
    }

    /**
     * The host's dock command (Studio also brings the Timeline tab forward); `null` docks with
     * [dockInMainWindow] alone. `F6`, the menu and the detached window's Dock button all use it.
     */
    var onDockInMainWindow: (() -> Unit)? = null

    /** Docks the timeline back in the main window through the host's command when there is one. */
    fun requestDockInMainWindow() {
        onDockInMainWindow?.invoke() ?: dockInMainWindow()
    }

    private fun updateSplitFraction(value: Float) {
        val clamped = value.coerceIn(MIN_SPLIT_FRACTION, MAX_SPLIT_FRACTION)
        if (clamped == splitFraction) return
        splitFraction = clamped
        onSplitFractionChanged?.invoke(clamped)
    }

    /** Lights the splitter between the stage and the bottom dock while a Resize Panel key moves it (#200). */
    internal val dockSplitterKeyCue = StudioSplitterKeyCue()

    /**
     * Moves the splitter between the stage and the bottom dock to the stage share [fraction], within
     * its limits, for a Resize Panel key. It saves the share like a drag does and lights the splitter.
     */
    internal fun keyResizeDockSplit(fraction: Float) {
        dockSplitterKeyCue.pulse()
        updateSplitFraction(fraction)
    }

    /** Runs when the user closes the detached window with its own close button. The host then decides where the timeline goes. */
    var onDetachedWindowClosed: (() -> Unit)? = null

    override var visible: Boolean
        get() = detachedWindowVisible
        set(value) {
            val closes = detachedWindowVisible && !value
            detachedWindowVisible = value
            if (closes) onDetachedWindowClosed?.invoke()
        }

    val authoringActive: Boolean
        get() = dockedInStoryWindow || detachedWindowVisible

    override val decorator: ContentDecorator = ContentDecorator { content ->
        // Not a Tab stop: it takes the keyboard only when the recovery below asks for it.
        val fallbackFocus = remember { FallbackFocusTarget() }
        var subtreeHasFocus by remember { mutableStateOf(false) }
        val overviewOpen = LocalOverviewOpen.current
        val presentingFullscreen = LocalPresentingFullscreen.current
        // Overview (Esc), fullscreen Present and chrome-less modes always get the whole window:
        // never squeezed by the App Bar, the timeline or the right-hand inspector.
        val hideChrome = overviewOpen || presentingFullscreen || !this@DocumentTimelineWindow.showStudioChrome
        // The stage is movable: a mode switch or a docking change moves the composed slide to its new
        // place instead of building it again, which took most of a frame on large slides.
        val currentContent by rememberUpdatedState(content)
        val stage = remember { movableContentOf { currentContent() } }

        val suppressFocusRecovery = suppressFocusRecoveryProvider()
        // Keyed on the suppression too: closing chrome that held focus (the Deck Theme dialog via Esc/F7)
        // re-runs recovery and returns focus to the stage.
        LaunchedEffect(hideChrome, subtreeHasFocus, overviewOpen, suppressFocusRecovery) {
            if (!subtreeHasFocus && !overviewOpen && !suppressFocusRecoveryProvider()) {
                withFrameNanos {}
                if (!subtreeHasFocus && !overviewOpen && !suppressFocusRecoveryProvider()) {
                    this@DocumentTimelineWindow.onReturnFocusToStage?.invoke()
                    withFrameNanos {}
                    if (!subtreeHasFocus && !suppressFocusRecoveryProvider()) {
                        fallbackFocus.requestFocus()
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged {
                    subtreeHasFocus = it.hasFocus
                    windowHasFocus = it.hasFocus
                    fallbackIsFocused = it.isFocused
                }
                .fallbackFocusTarget(fallbackFocus),
        ) {
            if (hideChrome) {
                Box(Modifier.fillMaxSize().trackStoryFocus().testTag("ciacola-preview-viewport")) { stage() }
            } else {
                StudioDecoratedContent(stage)
            }
        }
    }

    @Composable
    private fun StudioDecoratedContent(content: @Composable () -> Unit) {
        var totalHeightPx by remember { mutableFloatStateOf(720f) }
        // The docked root holds the keyboard for the timeline keys when nothing inside it does. It is
        // not a Tab stop: it covers the stage and the panels and draws no focus ring.
        val rootFocus = remember { FallbackFocusTarget() }
        val focusManager = LocalFocusManager.current
        val studioFocusState = remember { StudioA11yFocusState() }
        var rootHadFocus by remember { mutableStateOf(false) }
        var rootHasFocus by remember { mutableStateOf(false) }
        var rootIsFocused by remember { mutableStateOf(false) }
        val previewPlaysOnce by rememberPlayOncePreviewPlaying(controller)
        val hoistedPane = trailingPane
        val topBar = topBarContent
        val overlay = fullWindowOverlayContent

        LaunchedEffect(controller) {
            // Only focus and its suppression wake this; an edit or undo must not.
            snapshotFlow { rootHasFocus to suppressFocusRecoveryProvider() }
                .collect { (hasFocus, _) ->
                    if (rootHadFocus && !hasFocus && !suppressFocusRecoveryProvider()) {
                        withFrameNanos { }
                        if (rootHadFocus && !rootHasFocus && !suppressFocusRecoveryProvider()) {
                            rootFocus.requestFocus()
                        }
                    }
                }
        }

        var wasDocked by remember { mutableStateOf(dockedInStoryWindow) }
        LaunchedEffect(dockedInStoryWindow) {
            val nowDocked = dockedInStoryWindow
            if (wasDocked && !nowDocked) {
                withFrameNanos {}
                val onReturn = onReturnFocusToStage
                if (onReturn != null) {
                    onReturn.invoke()
                } else {
                    runCatching {
                        rootFocus.requestFocus()
                        focusManager.moveFocus(FocusDirection.Next)
                    }
                }
            }
            wasDocked = nowDocked
        }

        CompositionLocalProvider(LocalStudioA11yFocusState provides studioFocusState) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    if (topBar != null) {
                        Box(Modifier.fillMaxWidth().testTag("ciacola-studio-top-bar-slot")) { topBar() }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .onSizeChanged {
                                totalHeightPx = it.height.toFloat().coerceAtLeast(240f)
                                totalHeightPxForDrag = totalHeightPx
                            }
                            .onFocusChanged { state ->
                                if (state.hasFocus) rootHadFocus = true
                                rootHasFocus = state.hasFocus
                                rootIsFocused = state.isFocused
                                dockedRootIsFocused = state.isFocused
                            }
                            .timelineRootCommandBindings(
                                controller = controller,
                                keysEnabled = authoringActive && !suppressShortcutsProvider() &&
                                    !studioFocusState.textInputHasFocus,
                                rootIsFocused = rootIsFocused,
                                surface = TimelineSurface.Docked,
                                previewPlaysOnce = previewPlaysOnce,
                            )
                            .fallbackFocusTarget(rootFocus),
                    ) {
                        if (dockedInStoryWindow) {
                            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                DockedStageAndBottomDock(hoistedPane == null, content)
                            }
                            if (hoistedPane != null) {
                                Row(modifier = Modifier.fillMaxHeight().studioFocusRegion(StudioFocusRegion.Inspector)) { hoistedPane() }
                            }
                        } else if (detachedWindowVisible && hoistedPane != null) {
                            Box(
                                Modifier.weight(1f).fillMaxHeight().reportStageViewportBounds().trackStoryFocus()
                                    .testTag("ciacola-preview-viewport"),
                            ) { content() }
                            Row(modifier = Modifier.fillMaxHeight().studioFocusRegion(StudioFocusRegion.Inspector)) { hoistedPane() }
                        } else {
                            Box(
                                Modifier.fillMaxSize().reportStageViewportBounds().trackStoryFocus()
                                    .testTag("ciacola-preview-viewport"),
                            ) { content() }
                        }
                    }
                }
                if (overlay != null) {
                    Box(Modifier.fillMaxSize().testTag("ciacola-studio-overlay-slot")) { overlay() }
                }
            }
        }
    }

    /** Docked (Edit) stage preview: a crisp 8dp inset against the App Bar, inspector and dock. */
    @Composable
    private fun EditStageInset(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().padding(EDIT_STAGE_INSET).trackStoryFocus().testTag("ciacola-edit-stage-inset")) { content() }
    }

    /** Stage on top; below it either the collapsed bar, the expanded timeline, or the alternate tab. */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ColumnScope.DockedStageAndBottomDock(
        showInlineInspector: Boolean,
        content: @Composable () -> Unit,
    ) {
        val alternate = alternateBottomContent
        val dockLeading = bottomDockHeaderLeading
        val showSplit = alternate != null || timelineExpanded
        // Only the shown tab's body is composed, and none while the dock is collapsed, so a hidden tab
        // does no work. Each body keeps its saveable state (its scroll position) here while it is
        // hidden, and gets it back when it shows again.
        val dockTabStates = rememberSaveableStateHolder()
        // One stage box at one place in the composition for both layouts, so opening the tracks or
        // the Issues tab only resizes the stage and never builds the slide again.
        val focusRingColor = rememberAccessibleFocusRingColor()
        val stageWeight = if (showSplit) splitFraction.coerceIn(MIN_SPLIT_FRACTION, MAX_SPLIT_FRACTION) else 1f
        Box(
            Modifier.fillMaxWidth().weight(stageWeight).reportStageViewportBounds().testTag("ciacola-preview-viewport"),
        ) { EditStageInset(content) }
        if (!showSplit) {
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            Box(
                Modifier.fillMaxWidth()
                    .studioFocusRegion(StudioFocusRegion.Timeline)
                    .timelineFocusHairline(enabled = true, color = focusRingColor)
                    // Every focus target in the collapsed bar is a button or a menu: it keeps Space.
                    .keepsPlayheadSpace()
                    .testTag("ciacola-timeline-studio"),
            ) {
                DocumentTimelineCollapsedBar(
                    controller = controller,
                    onGoToSlide = onGoToSlide,
                    surface = TimelineSurface.Docked,
                    leadingToolbarContent = leadingToolbarContent,
                    headerLeadingContent = dockLeading,
                    onToggleExpanded = ::toggleTimelineExpanded,
                )
            }
            return
        }
        val splitHoverSource = remember { MutableInteractionSource() }
        val splitHovered by splitHoverSource.collectIsHoveredAsState()
        val splitLit = dockSplitterKeyCue.isLit()
        val splitBg = if (splitHovered || splitLit) JewelTheme.globalColors.outlines.focused else studioDividerColor()
        val density = LocalDensity.current
        // One Resize Panel key step as a share of the docked column's height.
        fun keyStepFraction() = with(density) { STUDIO_SPLITTER_KEY_STEP_DP.dp.toPx() } / totalHeightPxForDrag
        ShortcutTooltip(
            description = "Drag to resize the stage and timeline (double-click to reset)",
            shortcut = StudioKeymap.Default.allShortcutsText(StudioActions.ResizePanelUp, StudioActions.ResizePanelDown),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(splitBg)
                    .pointerHoverIcon(StudioPointerIcons.VerticalResize)
                    // Hover and double-click only, never focus: IntelliJ's splitters are not Tab stops.
                    // The Resize Panel keys move it from the bottom dock instead (#200).
                    .hoverable(splitHoverSource)
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { updateSplitFraction(DEFAULT_TIMELINE_SPLIT_FRACTION) })
                    }
                    .pointerInput(Unit) {
                        val drag = StudioSplitterDrag()
                        detectVerticalDragGestures(onDragStart = { drag.start(splitFraction) }) { change, dragAmount ->
                            change.consume()
                            updateSplitFraction(drag.moveBy(dragAmount / totalHeightPxForDrag))
                        }
                    }
                    // Assistive technology reads the bottom dock's share of the height, and can set it.
                    .studioSplitterSemantics(
                        name = if (alternate != null) "Bottom panel height" else "Timeline height",
                        value = { 1f - splitFraction },
                        range = (1f - MAX_SPLIT_FRACTION)..(1f - MIN_SPLIT_FRACTION),
                        valueText = ::splitterPercentText,
                        onSetValue = { updateSplitFraction(1f - it) },
                    )
                    .testTag("ciacola-studio-horizontal-splitter"),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight((1f - splitFraction).coerceIn(1f - MAX_SPLIT_FRACTION, 1f - MIN_SPLIT_FRACTION))
                .studioFocusRegion(if (alternate != null) StudioFocusRegion.SidePanel else StudioFocusRegion.Timeline)
                .timelineFocusHairline(enabled = alternate == null, color = focusRingColor)
                // With the focus in the bottom dock, the Resize Panel keys move the splitter above it
                // (#200). Up makes the dock taller; the smallest dock gives the stage its largest share.
                .resizePanelKeys(
                    enabled = !suppressShortcutsProvider(),
                    onUp = { keyResizeDockSplit(splitFraction - keyStepFraction()) },
                    onDown = { keyResizeDockSplit(splitFraction + keyStepFraction()) },
                    onMinimum = { keyResizeDockSplit(MAX_SPLIT_FRACTION) },
                    onMaximum = { keyResizeDockSplit(MIN_SPLIT_FRACTION) },
                )
                .testTag(if (alternate != null) "ciacola-bottom-dock-alternate" else "ciacola-timeline-studio"),
        ) {
            if (alternate != null) {
                Column(
                    Modifier.fillMaxSize()
                        .background(JewelTheme.globalColors.panelBackground)
                        .then(alternateBottomModifier),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(STUDIO_CONTROL_HEIGHT + 8.dp).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (dockLeading != null) {
                            Box(Modifier.testTag("ciacola-timeline-dock-header-leading")) { dockLeading() }
                        }
                        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                        val dockTrailing = bottomDockHeaderTrailing
                        if (dockTrailing != null) {
                            Box(Modifier.testTag("ciacola-timeline-dock-header-trailing")) { dockTrailing() }
                        }
                    }
                    Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        dockTabStates.SaveableStateProvider(ALTERNATE_DOCK_TAB_KEY) { alternate() }
                    }
                }
            } else {
                dockTabStates.SaveableStateProvider(TIMELINE_DOCK_TAB_KEY) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        onGoToSlide = onGoToSlide,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = showInlineInspector,
                        leadingToolbarContent = leadingToolbarContent,
                        headerLeadingContent = dockLeading,
                        onToggleExpanded = ::toggleTimelineExpanded,
                    )
                }
            }
        }
    }

    /** Height of the docked column, used to convert splitter drags into split fractions. */
    private var totalHeightPxForDrag: Float = 720f

    @Composable
    override fun MenuScope.Menu() {
        // Showing the tracks and detaching the timeline are View ▸ Timeline Tracks and View ▸ Detached
        // Timeline, with their keys; this menu keeps the timeline's own commands.
        val extraMenu = extraMenuContent
        if (extraMenu != null) {
            extraMenu()
            Separator()
        }
        Item(
            text = "Zoom Timeline to Fit",
            // The host turns it off while it has no slide to show (LocalStudioCommandAvailability).
            enabled = LocalStudioCommandAvailability.current(StudioActions.Timeline),
            onClick = { controller.viewport.animated { zoomToFit() } },
        )
    }

    @Composable
    override fun Content() {
        val isDark = currentPresetProvider() == DeckThemePreset.StageDark
        // The window's root holds the keyboard for the timeline keys when nothing inside it does. It
        // is not a Tab stop: it covers the whole window and draws no focus ring.
        val rootFocus = remember { FallbackFocusTarget() }
        val studioFocusState = remember { StudioA11yFocusState() }
        var rootHadFocus by remember { mutableStateOf(false) }
        var rootHasFocus by remember { mutableStateOf(false) }
        var rootIsFocused by remember { mutableStateOf(false) }
        val previewPlaysOnce by rememberPlayOncePreviewPlaying(controller)
        val hoistedPane = trailingPane
        // This window's own text fields. A field in another window keeps its focus while this one is
        // active (notes being typed in the Story window), and must not turn the timeline keys off here.
        val sharedTextInputs = LocalAuthoringTextInputTracker.current
        val textInputs = remember(sharedTextInputs) { AuthoringTextInputFocusTracker(parent = sharedTextInputs) }
        LaunchedEffect(Unit) {
            if (!textInputs.hasFocusedTextInput) {
                rootFocus.requestFocus()
            }
        }
        LaunchedEffect(controller, textInputs) {
            // Only focus wakes this; an edit or undo must not.
            snapshotFlow { rootHasFocus }
                .collect { hasFocus ->
                    if (rootHadFocus && !hasFocus && !textInputs.hasFocusedTextInput) {
                        withFrameNanos { }
                        if (rootHadFocus && !rootHasFocus && !textInputs.hasFocusedTextInput) {
                            rootFocus.requestFocus()
                        }
                    }
                }
        }
        // This window's own focus regions: the Story window's say nothing about where this one's keyboard is.
        val focusRegions = remember { StudioFocusRegionTracker() }
        CompositionLocalProvider(
            LocalStudioA11yFocusState provides studioFocusState,
            LocalStudioFocusRegionTracker provides focusRegions,
            LocalAuthoringTextInputTracker provides textInputs,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onFocusChanged { state ->
                        if (state.hasFocus) rootHadFocus = true
                        rootHasFocus = state.hasFocus
                        rootIsFocused = state.isFocused
                    }
                    // The playhead keys, the same as in the Story window; the timeline's own bindings below
                    // are nearer, so they win where they have one.
                    .playheadKeyBindings(
                        controller = controller,
                        focus = PlayheadKeyFocus(
                            regions = focusRegions.focusedRegions,
                            textInputFocused = textInputs.hasFocusedTextInput || studioFocusState.textInputHasFocus,
                        ),
                        enabled = true,
                    )
                    // Undo and redo for a window without Studio's command bindings; the window's own
                    // bindings come after these, so they are nearer and win when present. They wait for a
                    // field in any window: an undo must not change the deck under an edit still being typed.
                    .timelineUndoBindings(
                        controller,
                        keysEnabled = !suppressShortcutsProvider() && !studioFocusState.textInputHasFocus,
                    )
                    .then(commandBindings)
                    .timelineRootCommandBindings(
                        controller = controller,
                        keysEnabled = !textInputs.hasFocusedTextInput && !studioFocusState.textInputHasFocus,
                        rootIsFocused = rootIsFocused,
                        surface = TimelineSurface.Detached,
                        previewPlaysOnce = previewPlaysOnce,
                    )
                    .fallbackFocusTarget(rootFocus)
                    .testTag("ciacola-timeline-studio"),
            ) {
                CiacolaJewelTheme(isDark = isDark) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        onGoToSlide = onGoToSlide,
                        surface = TimelineSurface.Detached,
                        showInlineInspector = hoistedPane == null,
                        leadingToolbarContent = leadingToolbarContent,
                        trailingToolbarContent = { DockInMainWindowButton(::requestDockInMainWindow) },
                    )
                }
            }
        }
    }
}

@Composable
fun rememberDocumentTimelineWindow(
    controller: DocumentTimelineController,
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    suppressShortcutsProvider: () -> Boolean = { false },
    onReturnFocusToStage: (() -> Unit)? = null,
    onGoToSlide: (() -> Unit)? = null,
    trailingPane: (@Composable () -> Unit)? = null,
    leadingToolbarContent: (@Composable () -> Unit)? = null,
    commandBindings: Modifier = Modifier,
    extraMenuContent: (@Composable MenuScope.() -> Unit)? = null,
    initialDocked: Boolean = false,
    initialExpanded: Boolean = false,
    topBarContent: (@Composable () -> Unit)? = null,
    bottomDockHeaderLeading: (@Composable () -> Unit)? = null,
    bottomDockHeaderTrailing: (@Composable () -> Unit)? = null,
    alternateBottomContent: (@Composable () -> Unit)? = null,
    fullWindowOverlayContent: (@Composable () -> Unit)? = null,
    showStudioChrome: Boolean = true,
    onSplitFractionChanged: ((Float) -> Unit)? = null,
): DocumentTimelineWindow {
    val window = remember {
        DocumentTimelineWindow(
            controller = controller,
            currentPresetProvider = currentPresetProvider,
            suppressShortcutsProvider = suppressShortcutsProvider,
            onReturnFocusToStage = onReturnFocusToStage,
            onGoToSlide = onGoToSlide,
            trailingPane = trailingPane,
            leadingToolbarContent = leadingToolbarContent,
            commandBindings = commandBindings,
            extraMenuContent = extraMenuContent,
            initialDocked = initialDocked,
            initialExpanded = initialExpanded,
            topBarContent = topBarContent,
            bottomDockHeaderLeading = bottomDockHeaderLeading,
            bottomDockHeaderTrailing = bottomDockHeaderTrailing,
            alternateBottomContent = alternateBottomContent,
            fullWindowOverlayContent = fullWindowOverlayContent,
            showStudioChrome = showStudioChrome,
            onSplitFractionChanged = onSplitFractionChanged,
        )
    }
    // The fields change once the frame is applied, never while composing (#228). A field changes only
    // when its argument does, so a host that sets one after this call keeps its value.
    ApplyChangedArguments {
        write(topBarContent) { window.topBarContent = it }
        write(bottomDockHeaderLeading) { window.bottomDockHeaderLeading = it }
        write(bottomDockHeaderTrailing) { window.bottomDockHeaderTrailing = it }
        write(alternateBottomContent) { window.alternateBottomContent = it }
        write(fullWindowOverlayContent) { window.fullWindowOverlayContent = it }
        write(showStudioChrome) { window.showStudioChrome = it }
        write(onSplitFractionChanged) { window.onSplitFractionChanged = it }
        write(controller) { window.controller = it }
        write(currentPresetProvider) { window.currentPresetProvider = it }
        write(suppressShortcutsProvider) { window.suppressShortcutsProvider = it }
        write(onReturnFocusToStage) { window.onReturnFocusToStage = it }
        write(onGoToSlide) { window.onGoToSlide = it }
        write(trailingPane) { window.trailingPane = it }
        write(leadingToolbarContent) { window.leadingToolbarContent = it }
        write(commandBindings) { window.commandBindings = it }
        write(extraMenuContent) { window.extraMenuContent = it }
    }
    return window
}

/** The detached timeline's way back: docks it in the main window, like `F6` and the menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DockInMainWindowButton(onDock: () -> Unit) {
    IconActionButton(
        key = AllIconsKeys.Actions.MoveToBottomLeft,
        contentDescription = "Dock in Main Window",
        onClick = onDock,
        modifier = Modifier.testTag("ciacola-timeline-dock-in-main-window").clipDisabledFilter(),
        tooltip = { ShortcutTooltipContent("Dock in Main Window", StudioKeymap.Default.shortcutText(StudioActions.DetachedTimeline)) },
    )
}
