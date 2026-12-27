package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.StartupTrace
import dev.sebastiano.ciacola.core.logging.StartupTrace.markFirstDraw
import dev.sebastiano.ciacola.ui.StudioTab
import dev.sebastiano.ciacola.ui.StudioTabStrip
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import dev.sebastiano.ciacola.ui.studioDividerColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.StudioChangeCue
import dev.sebastiano.ciacola.ui.StudioChangeCueDriver
import dev.sebastiano.ciacola.ui.StudioSplitterDrag
import dev.sebastiano.ciacola.ui.StudioSplitterKeyCue
import dev.sebastiano.ciacola.ui.isLit
import dev.sebastiano.ciacola.ui.splitterDpText
import dev.sebastiano.ciacola.ui.studioSplitterSemantics
import dev.sebastiano.ciacola.ui.shortcut.resizePanelKeys
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.ui.LocalInspectorSectionState
import java.nio.file.Path
import dev.sebastiano.ciacola.document.DeckDocumentStore
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.SplitLayoutState
import org.jetbrains.jewel.ui.component.VerticalSplitLayout
import org.jetbrains.jewel.ui.theme.dividerStyle

/**
 * Resizable right-hand Studio inspector with two equal-width tabs, `Design | Animate`, that both
 * follow the current selection. Deck-level theme editing lives in the Deck Theme dialog and lint
 * findings live in the bottom Issues dock, so neither hijacks these tabs.
 *
 * Renders nothing while the Overview is open so the Overview takes the full window.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
@Suppress("UNUSED_PARAMETER")
fun StudioUnifiedInspectorPane(
    workspace: StudioWorkspaceController,
    animatic: Animatic,
    scope: CoroutineScope,
    // Kept for source compatibility; the Deck Theme dialog owns theme file import now.
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    modifier: Modifier = Modifier,
) {
    if (workspace.overviewOpen || !workspace.isInspectorVisible) return

    val splitterCue = remember(workspace) { StudioSplitterKeyCue() }
    StudioInspectorSplitter(workspace, splitterCue)

    val element = workspace.elementController
    val notesShown = hasSpeakerNotesLocation(element.store, element.activeSlideId, element.activeBeat)
    val notesExpanded = workspace.inspectorSections.isExpanded(SpeakerNotesPanelTags.SECTION)
    // Kept while the notes are collapsed, so expanding them again restores the divider.
    val splitState = remember(workspace) { SplitLayoutState(workspace.speakerNotesSplitFraction) }
    var notesSplitHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // Moves the divider above Speaker Notes by one key step; Jewel's layout keeps both panes' minimums.
    fun stepNotesSplit(direction: Int) {
        if (notesSplitHeightPx <= 0) return
        val stepPx = with(density) { STUDIO_SPLITTER_KEY_STEP_DP.dp.toPx() }
        splitState.dividerPosition = (splitState.dividerPosition + direction * stepPx / notesSplitHeightPx).coerceIn(0f, 1f)
    }

    // Opened from the keyboard, the inspector takes focus at its tabs, not at the divider (#513).
    val focus = rememberPanelFocusRequester(workspace, StudioPanel.Inspector)
    Column(
        modifier = modifier
            .width(workspace.effectiveInspectorWidthDp.dp)
            .fillMaxHeight()
            .background(JewelTheme.globalColors.panelBackground)
            .panelFocusContainer(focus)
            // The divider never takes focus, as in IntelliJ: with the focus anywhere in the
            // inspector, the Resize Panel keys move it (#200). Up and Down move the notes divider.
            .resizePanelKeys(
                enabled = !workspace.isAudiencePresenting,
                onLeft = { workspace.resizeInspectorBy(STUDIO_SPLITTER_KEY_STEP_DP, splitterCue) },
                onRight = { workspace.resizeInspectorBy(-STUDIO_SPLITTER_KEY_STEP_DP, splitterCue) },
                onUp = if (notesShown && notesExpanded) ({ stepNotesSplit(-1) }) else null,
                onDown = if (notesShown && notesExpanded) ({ stepNotesSplit(1) }) else null,
                onMinimum = { workspace.setInspectorWidth(MIN_STUDIO_INSPECTOR_WIDTH_DP, splitterCue) },
                onMaximum = { workspace.setInspectorWidth(MAX_STUDIO_INSPECTOR_WIDTH_DP, splitterCue) },
            )
            .testTag("ciacola-studio-unified-inspector")
            .markFirstDraw(StartupTrace.INSPECTOR_FIRST_FRAME),
    ) {
        StudioInspectorTabRow(
            activeTab = workspace.activeTab,
            onSelectTab = { workspace.activeTab = it },
            cue = workspace.inspectorTabCue,
        )

        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        // Sections keep their expansion in the workspace, and each tab keeps its scroll position
        // (its saveable state) while the other tab is showing.
        val tabStates = rememberSaveableStateHolder()
        // Movable, so collapsing or expanding Speaker Notes moves the tab and the notes between the
        // split and the plain column without resetting them.
        val tabContent = remember(workspace, tabStates) {
            movableContentOf {
                CompositionLocalProvider(LocalInspectorSectionState provides workspace.inspectorSections) {
                    val tab = workspace.activeTab
                    tabStates.SaveableStateProvider(tab.name) {
                        when (tab) {
                            StudioInspectorTab.Design -> DocumentElementInspectorUi(
                                controller = workspace.elementController,
                                modifier = Modifier.fillMaxSize(),
                            )

                            StudioInspectorTab.Animate -> DocumentTimelineMotionInspector(
                                controller = workspace.timelineController,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
        // Speaker notes for the slide and beat on the stage, under both tabs.
        val notesPanel = remember(workspace) {
            movableContentOf { panelModifier: Modifier ->
                CompositionLocalProvider(LocalInspectorSectionState provides workspace.inspectorSections) {
                    val element = workspace.elementController
                    StudioSpeakerNotesPanel(
                        store = element.store,
                        slideId = element.activeSlideId,
                        beatIndex = element.activeBeat,
                        modifier = panelModifier,
                        // Esc leaves the notes to the stage (#513).
                        onLeave = { workspace.onRestoreStageFocus?.invoke() },
                    )
                }
            }
        }
        PersistSpeakerNotesSplit(workspace, splitState)

        if (notesShown && notesExpanded) {
            val dividerThickness = JewelTheme.dividerStyle.metrics.thickness
            // The author drags the divider above Speaker Notes to make the notes taller or shorter.
            VerticalSplitLayout(
                first = { Box(Modifier.fillMaxSize().testTag(StudioInspectorPaneTags.TAB_PANE)) { tabContent() } },
                second = {
                    // Jewel places this pane over the lower half of the divider's drag handle. The
                    // gap keeps the Speaker Notes header out of that half, so the whole handle drags.
                    val handleClearance = (SPEAKER_NOTES_SPLIT_HANDLE_DP.dp / 2 - dividerThickness).coerceAtLeast(0.dp)
                    Box(Modifier.fillMaxSize().testTag(StudioInspectorPaneTags.NOTES_PANE)) {
                        notesPanel(Modifier.fillMaxSize().padding(top = handleClearance))
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { notesSplitHeightPx = it.height }
                    .testTag(StudioInspectorPaneTags.NOTES_SPLIT),
                draggableWidth = SPEAKER_NOTES_SPLIT_HANDLE_DP.dp,
                firstPaneMinWidth = SPEAKER_NOTES_SPLIT_TAB_MIN_HEIGHT_DP.dp,
                secondPaneMinWidth = SPEAKER_NOTES_SPLIT_NOTES_MIN_HEIGHT_DP.dp,
                state = splitState,
            )
        } else {
            Box(Modifier.weight(1f).fillMaxWidth().testTag(StudioInspectorPaneTags.TAB_PANE)) { tabContent() }
            if (notesShown) {
                // Collapsed: only the Speaker Notes header, pinned at the bottom.
                Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
                notesPanel(Modifier)
            }
        }
    }
}

/** Test tags of the inspector's split between the active tab and Speaker Notes. */
object StudioInspectorPaneTags {
    const val NOTES_SPLIT = "ciacola-studio-speaker-notes-split"
    const val TAB_PANE = "ciacola-studio-inspector-tab-pane"
    const val NOTES_PANE = "ciacola-studio-speaker-notes-pane"
}

/** The tab above the Speaker Notes divider never gets shorter than this. */
internal const val SPEAKER_NOTES_SPLIT_TAB_MIN_HEIGHT_DP = 160f

/** Speaker Notes under the divider never get shorter than this: the header and a few lines. */
internal const val SPEAKER_NOTES_SPLIT_NOTES_MIN_HEIGHT_DP = 100f

/** The height of the drag handle centred on the divider above Speaker Notes (Jewel's default). */
internal const val SPEAKER_NOTES_SPLIT_HANDLE_DP = 8f

/** How long the divider above Speaker Notes must rest before its position is saved. */
internal const val SPEAKER_NOTES_SPLIT_PERSIST_DEBOUNCE_MS = 300L

/** Smaller moves than this are layout rounding, not the author moving the divider. */
private const val SPEAKER_NOTES_SPLIT_PERSIST_EPSILON = 0.002f

/**
 * Copies the divider position of [splitState] into the workspace and saves it once the divider
 * rests. Jewel's split layout has no drag-end callback, so this watches the position instead.
 */
@Composable
private fun PersistSpeakerNotesSplit(workspace: StudioWorkspaceController, splitState: SplitLayoutState) {
    // Read here, so a drag recomposes only this scope; each move restarts the wait (a debounce).
    val fraction = splitState.dividerPosition
    LaunchedEffect(workspace, fraction) {
        if (abs(fraction - workspace.speakerNotesSplitFraction) <= SPEAKER_NOTES_SPLIT_PERSIST_EPSILON) return@LaunchedEffect
        delay(SPEAKER_NOTES_SPLIT_PERSIST_DEBOUNCE_MS)
        val safe = sanitizeSpeakerNotesSplitFraction(fraction)
        workspace.speakerNotesSplitFraction = safe
        workspace.onSpeakerNotesSplitPersisted?.invoke(safe)
    }
}

/** Whether [store] has a slide [slideId] with a beat [beatIndex], so Speaker Notes have somewhere to go. */
private fun hasSpeakerNotesLocation(store: DeckDocumentStore, slideId: String, beatIndex: Int): Boolean =
    store.document.slides.firstOrNull { it.id == slideId }?.beats?.indices?.contains(beatIndex) == true

/** How far one Resize Panel key moves the inspector divider. */
internal const val INSPECTOR_SPLITTER_KEY_STEP_DP = STUDIO_SPLITTER_KEY_STEP_DP

/**
 * Widens the inspector by [deltaDp] (a negative value narrows it), within its limits, and saves the
 * width like the end of a drag. Lights [cue] when the width changes. The layout is not part of the
 * deck, so neither a drag nor this records an undo step.
 */
internal fun StudioWorkspaceController.resizeInspectorBy(deltaDp: Float, cue: StudioSplitterKeyCue? = null) {
    setInspectorWidth(inspectorWidthDp + deltaDp, cue)
}

/** Sets the inspector width to [widthDp], clamped to its limits, and saves it like [resizeInspectorBy]. */
internal fun StudioWorkspaceController.setInspectorWidth(widthDp: Float, cue: StudioSplitterKeyCue? = null) {
    cue?.pulse()
    val next = widthDp.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
    if (next == inspectorWidthDp) return
    inspectorWidthDp = next
    onInspectorWidthPersisted?.invoke(next)
}

/**
 * The divider between the stage and the inspector: drag it, or double-click it to reset. It never
 * takes focus, as in IntelliJ, so it is not a Tab stop. With the focus in the inspector, the Resize
 * Panel keys move it, and it lights while they do ([cue]) (#200). Assistive technology reads it as
 * the "Inspector width" slider and can set it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StudioInspectorSplitter(workspace: StudioWorkspaceController, cue: StudioSplitterKeyCue = remember { StudioSplitterKeyCue() }) {
    val density = LocalDensity.current
    val globalColors = JewelTheme.globalColors
    val splitterHover = remember { MutableInteractionSource() }
    val isSplitterHovered by splitterHover.collectIsHoveredAsState()
    val isLit = cue.isLit()
    val splitterColor = if (isSplitterHovered || isLit) globalColors.outlines.focused else studioDividerColor()

    ShortcutTooltip(
        description = "Drag to resize the inspector (double-click to reset)",
        shortcut = workspace.keymap.allShortcutsText(StudioActions.ResizePanelLeft, StudioActions.ResizePanelRight),
    ) {
        Box(
            modifier = Modifier
                .width(5.dp)
                .fillMaxHeight()
                .background(splitterColor)
                .pointerHoverIcon(StudioPointerIcons.HorizontalResize)
                // Hover and double-click only, never focus: IntelliJ's splitters are not Tab stops.
                .hoverable(splitterHover)
                .pointerInput(workspace) {
                    detectTapGestures(onDoubleTap = { workspace.setInspectorWidth(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP) })
                }
                .pointerInput(density) {
                    val drag = StudioSplitterDrag()
                    detectHorizontalDragGestures(
                        onDragStart = { drag.start(workspace.inspectorWidthDp) },
                        onDragEnd = { workspace.onInspectorWidthPersisted?.invoke(workspace.inspectorWidthDp) },
                        onDragCancel = { workspace.onInspectorWidthPersisted?.invoke(workspace.inspectorWidthDp) },
                    ) { change, dragAmount ->
                        change.consume()
                        val deltaDp = with(density) { dragAmount.toDp().value }
                        workspace.inspectorWidthDp = drag.moveBy(-deltaDp)
                            .coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
                    }
                }
                .studioSplitterSemantics(
                    name = "Inspector width",
                    value = { workspace.inspectorWidthDp },
                    range = MIN_STUDIO_INSPECTOR_WIDTH_DP..MAX_STUDIO_INSPECTOR_WIDTH_DP,
                    valueText = ::splitterDpText,
                    onSetValue = { workspace.setInspectorWidth(it) },
                )
                .testTag("ciacola-studio-inspector-splitter"),
        )
    }
}

/**
 * The `Design | Animate` tabs: Jewel's stock [org.jetbrains.jewel.ui.component.TabStrip] (#152).
 * The strip is one Tab stop, and `←` / `→` switch the tab.
 */
@Composable
internal fun StudioInspectorTabRow(
    activeTab: StudioInspectorTab,
    onSelectTab: (StudioInspectorTab) -> Unit,
    modifier: Modifier = Modifier,
    /** The cue on the tab that a timeline click opened (#514), or `null`. */
    cue: StudioChangeCue<StudioInspectorTab>? = null,
) {
    if (cue != null) StudioChangeCueDriver(cue)
    val cuedTab = cue?.target
    Box(
        // Room for the strip's focus outline, which Jewel draws outside the strip.
        modifier = modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        StudioTabStrip(
            tabs = StudioInspectorTab.entries.map { tab ->
                StudioTab(
                    label = tab.label,
                    selected = activeTab == tab,
                    tooltip = tab.tooltip,
                    testTag = "ciacola-studio-tab-${tab.name.lowercase()}",
                    aliasTags = listOf("ciacola-studio-tab-${tab.legacyTagSuffix()}", "ciacola-studio-tab-slot-${tab.name.lowercase()}"),
                    cue = cue.takeIf { cuedTab == tab },
                    onClick = { onSelectTab(tab) },
                )
            },
            contentDescription = "Inspector tabs",
            testTag = "ciacola-studio-tab-row",
            tabHeight = 32.dp,
        )
    }
}

private fun StudioInspectorTab.legacyTagSuffix(): String = when (this) {
    StudioInspectorTab.Design -> "element"
    StudioInspectorTab.Animate -> "motion"
}
