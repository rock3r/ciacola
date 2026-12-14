package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioDividerColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.ui.LocalInspectorSectionState
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import java.awt.Cursor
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
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.theme.dividerStyle
import org.jetbrains.jewel.ui.typography

/**
 * Resizable right-hand Studio inspector with two equal-width tabs, `Design | Animate`, that both
 * follow the current selection. Deck-level theme editing lives in the App Bar Theme sheet and lint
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
    // Kept for source compatibility; the deck-level Theme sheet owns theme file import now.
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    modifier: Modifier = Modifier,
) {
    if (workspace.overviewOpen || !workspace.isInspectorVisible) return

    StudioInspectorSplitter(workspace)

    // Opened from the keyboard, the inspector takes focus at its tabs, not at the divider (#513).
    val focus = rememberPanelFocusRequester(workspace, StudioPanel.Inspector)
    Column(
        modifier = modifier
            .width(workspace.effectiveInspectorWidthDp.dp)
            .fillMaxHeight()
            .background(JewelTheme.globalColors.panelBackground)
            .panelFocusContainer(focus)
            .testTag("ciacola-studio-unified-inspector"),
    ) {
        StudioInspectorTabRow(
            activeTab = workspace.activeTab,
            onSelectTab = { workspace.activeTab = it },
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
        val element = workspace.elementController
        val notesShown = hasSpeakerNotesLocation(element.store, element.activeSlideId, element.activeBeat)
        val notesExpanded = workspace.inspectorSections.isExpanded(SpeakerNotesPanelTags.SECTION)
        // Kept while the notes are collapsed, so expanding them again restores the divider.
        val splitState = remember(workspace) { SplitLayoutState(workspace.speakerNotesSplitFraction) }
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
                modifier = Modifier.weight(1f).fillMaxWidth().testTag(StudioInspectorPaneTags.NOTES_SPLIT),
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

/** How far one arrow key moves the focused inspector divider. */
internal const val INSPECTOR_SPLITTER_KEY_STEP_DP = 16f

/**
 * The divider between the stage and the inspector: drag it, double-click it to reset, or focus it and
 * move it with the arrow keys (#200).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StudioInspectorSplitter(workspace: StudioWorkspaceController) {
    val density = LocalDensity.current
    val globalColors = JewelTheme.globalColors
    val splitterHover = remember { MutableInteractionSource() }
    val isSplitterHovered by splitterHover.collectIsHoveredAsState()
    val isSplitterFocused by splitterHover.collectIsFocusedAsState()
    val splitterColor = if (isSplitterHovered || isSplitterFocused) globalColors.outlines.focused else studioDividerColor()
    fun stepBy(deltaDp: Float) {
        val next = (workspace.inspectorWidthDp + deltaDp).coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
        if (next == workspace.inspectorWidthDp) return
        workspace.inspectorWidthDp = next
        workspace.onInspectorWidthPersisted?.invoke(next)
    }

    Tooltip(tooltip = { Text("Drag to resize the inspector (double-click to reset, or focus it and use ← →)") }) {
        Box(
            modifier = Modifier
                .width(5.dp)
                .fillMaxHeight()
                .background(splitterColor)
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                // Above the clickable, whose focus target is the one the splitter takes focus on.
                // Only while authoring: in any presenting state the arrows always step slides.
                .shortcut(StudioActions.InspectorSplitterLeft, enabled = !workspace.isAudiencePresenting) {
                    stepBy(INSPECTOR_SPLITTER_KEY_STEP_DP)
                }
                .shortcut(StudioActions.InspectorSplitterRight, enabled = !workspace.isAudiencePresenting) {
                    stepBy(-INSPECTOR_SPLITTER_KEY_STEP_DP)
                }
                .combinedClickable(
                    interactionSource = splitterHover,
                    indication = null,
                    onClick = {},
                    onDoubleClick = {
                        workspace.inspectorWidthDp = DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
                        workspace.onInspectorWidthPersisted?.invoke(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP)
                    },
                )
                .pointerInput(density) {
                    detectHorizontalDragGestures(
                        onDragEnd = { workspace.onInspectorWidthPersisted?.invoke(workspace.inspectorWidthDp) },
                        onDragCancel = { workspace.onInspectorWidthPersisted?.invoke(workspace.inspectorWidthDp) },
                    ) { change, dragAmount ->
                        change.consume()
                        val deltaDp = with(density) { dragAmount.toDp().value }
                        workspace.inspectorWidthDp = (workspace.inspectorWidthDp - deltaDp)
                            .coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
                    }
                }
                .semantics {
                    contentDescription = "Inspector width"
                    stateDescription = "${workspace.inspectorWidthDp.roundToInt()} dp"
                }
                .testTag("ciacola-studio-inspector-splitter"),
        )
    }
}

/**
 * Two equal-width `Design | Animate` tabs. The `weight(1f)` sits on the direct `Row` child (the
 * tooltip host), never inside `Tooltip { }`, so each tab genuinely spans half the panel.
 */
@Composable
internal fun StudioInspectorTabRow(
    activeTab: StudioInspectorTab,
    onSelectTab: (StudioInspectorTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .selectableGroup()
            .padding(horizontal = 8.dp, vertical = 5.dp)
            .testTag("ciacola-studio-tab-row"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (tab in StudioInspectorTab.entries) {
            StudioInspectorTabPill(
                tab = tab,
                selected = activeTab == tab,
                focusRingColor = focusRingColor,
                onClick = { onSelectTab(tab) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.StudioInspectorTabPill(
    tab: StudioInspectorTab,
    selected: Boolean,
    focusRingColor: Color,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(5.dp)
    val bg = if (selected) globalColors.outlines.focused.copy(alpha = 0.16f) else Color.Transparent
    val border = if (selected) globalColors.outlines.focused else Color.Transparent

    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .testTag("ciacola-studio-tab-slot-${tab.name.lowercase()}"),
    ) {
        // Unmerged sibling alias so automation addressing the pre-overhaul tab names
        // (`element` / `motion`) resolves in merged semantics too (`.clickable` merges descendants).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("ciacola-studio-tab-${tab.legacyTagSuffix()}"),
        )
        // Hidden after a click until the pointer leaves the tab, so it never lingers over the pane
        // header the click just opened (#199).
        ShortcutTooltip(tab.tooltip, shortcut = null, hideAfterClick = true) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(bg, shape)
                    .border(1.dp, border, shape)
                    .accessibleFocusRing(focused, focusRingColor, cornerRadius = 5.dp)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Tab,
                        onClick = onClick,
                    )
                    .semantics { this.selected = selected }
                    .testTag("ciacola-studio-tab-${tab.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = tab.label,
                    style = JewelTheme.typography.regular.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (selected) globalColors.text.normal else globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun StudioInspectorTab.legacyTagSuffix(): String = when (this) {
    StudioInspectorTab.Design -> "element"
    StudioInspectorTab.Animate -> "motion"
}
