package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.beatDisplayName
import dev.sebastiano.ciacola.document.contentDisplayName
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.ProvideSearchMatchState
import dev.sebastiano.ciacola.ui.accentInsensitiveMatcher
import dev.sebastiano.ciacola.ui.speedSearchTypingKeys
import org.jetbrains.jewel.ui.component.SpeedSearchArea
import org.jetbrains.jewel.ui.component.SpeedSearchState
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSpeedSearchState
import org.jetbrains.jewel.ui.component.search.highlightSpeedSearchMatches
import org.jetbrains.jewel.ui.component.search.highlightTextSearch
import org.jetbrains.jewel.ui.component.styling.SearchMatchStyle
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys

private const val LAYER_ROW_HEIGHT_DP = 22
private const val LAYER_ICON_SIZE_DP = 16

/** The expand / collapse toggle's column: a group's chevron hit target, and a leaf row's matching gap. */
internal const val LAYER_TOGGLE_WIDTH_DP = 24
private const val LAYERS_MAX_HEIGHT_DP = 176

/** Layers list height: whole rows only, capped at [LAYERS_MAX_HEIGHT_DP] (8 rows). */
internal fun layersTreeHeightDp(rowCount: Int): Int {
    val maxRows = LAYERS_MAX_HEIGHT_DP / LAYER_ROW_HEIGHT_DP
    return rowCount.coerceIn(1, maxRows) * LAYER_ROW_HEIGHT_DP
}

/**
 * One visible row of the Layers tree: what it shows that does not depend on the build step.
 *
 * The rows change only with the slide or the collapsed set. What a row shows on the current build
 * step is a separate [LayerBeatState], so a scrub that crosses build steps changes no row. It
 * recomposes only the rows whose [LayerBeatState] changes, and neither the tree nor the lazy list.
 */
@Immutable
internal data class LayerRow(
    val node: NodeSpec,
    val depth: Int,
    val hasChildren: Boolean,
    val firstBeat: Int,
    val typeLabel: String,
) {
    /** What the row's composable reads of this row: no [NodeSpec], so an edit of the node leaves it equal. */
    val display: LayerRowDisplay = LayerRowDisplay(node.id, depth, hasChildren, firstBeat, typeLabel, layerIcon(node))
}

/**
 * The part of a [LayerRow] that its row shows. A nudge or a property edit changes the [NodeSpec] of
 * the edited row and of every container above it, but not this, so none of those rows recompose.
 * What a row shows that an edit can change (its name) comes from its [LayerBeatState].
 */
@Immutable
internal data class LayerRowDisplay(
    val id: String,
    val depth: Int,
    val hasChildren: Boolean,
    val firstBeat: Int,
    val typeLabel: String,
    val icon: IconKey,
)

/** How a Layers row is selected: picked per row, so a selection change recomposes only the rows it changes. */
private enum class LayerRowSelection { None, Selected, Primary }

/** What one Layers row shows on one build step. */
@Immutable
internal data class LayerBeatState(
    val name: String,
    val presentOnBeat: Boolean,
    /** Whether the row offers `Go to Build N` (on hover or selection): absent here, present on its first beat. */
    val offersGoToBuild: Boolean,
)

/** The name a Layers row shows for [node] on [beat]: resolved at that build step, specimens by label. */
internal fun layerRowName(node: NodeSpec, beat: Int, specimens: DeckSpecimenRegistry): String {
    StudioCompositionProbe.composed(StudioCompositionProbe.LayersNodeResolved)
    val resolved = JsonMergePatch.resolveNodeAtBeat(node, beat)
    return InspectorDisplayNames.nodeDisplayName(
        resolved,
        specimenLabel = resolved.specimen?.ref?.let { specimens.find(it)?.label },
    )
}

/** Flattens [nodes] into Layers rows, skipping the children of [collapsed] containers. */
internal fun buildLayerRows(nodes: List<NodeSpec>, collapsed: Set<String>): List<LayerRow> {
    val out = ArrayList<LayerRow>()
    fun visit(list: List<NodeSpec>, containers: List<NodeSpec>) {
        for (node in list) {
            val children = node.children
            val chain = containers + node
            out += LayerRow(
                node = node,
                depth = containers.size,
                hasChildren = children.isNotEmpty(),
                firstBeat = InspectorDisplayNames.firstBeatOnStage(chain),
                typeLabel = InspectorDisplayNames.nodeTypeLabel(node),
            )
            if (children.isNotEmpty() && node.id !in collapsed) visit(children, chain)
        }
    }
    visit(nodes, emptyList())
    return out
}

/**
 * What each of [rows] shows on [beat], by node ID. A row is present when its node and every container
 * above it are, except a loupe, which never hides its children. Each row's name is resolved here once (#235).
 */
internal fun buildLayerBeatStates(rows: List<LayerRow>, beat: Int, specimens: DeckSpecimenRegistry): Map<String, LayerBeatState> {
    val out = LinkedHashMap<String, LayerBeatState>(rows.size * 2)
    // The rows are in tree order, so the last row seen one level up is the container of this one.
    // Each entry says whether that row lets its children show.
    val childrenShowAtDepth = ArrayList<Boolean>()
    for (row in rows) {
        val parentPresent = row.depth == 0 || childrenShowAtDepth.getOrElse(row.depth - 1) { true }
        val present = parentPresent && JsonMergePatch.isNodePresentAtBeat(row.node, beat)
        while (childrenShowAtDepth.size <= row.depth) childrenShowAtDepth += true
        childrenShowAtDepth[row.depth] = if (InspectorDisplayNames.hidesChildrenWhenAbsent(row.node)) present else parentPresent
        out[row.node.id] = LayerBeatState(
            name = layerRowName(row.node, beat, specimens),
            presentOnBeat = present,
            offersGoToBuild = !present && row.firstBeat != beat,
        )
    }
    return out
}

/**
 * Keeps the [LayerBeatState]s of one set of rows for each build step already shown, so a scrub back
 * and forth over a slide resolves each node once per build step, not once per crossing.
 */
internal class LayerBeatStatesCache {
    private var rows: List<LayerRow>? = null
    private var specimens: DeckSpecimenRegistry? = null
    private val byBeat = HashMap<Int, Map<String, LayerBeatState>>()

    fun statesAt(rows: List<LayerRow>, beat: Int, specimens: DeckSpecimenRegistry): Map<String, LayerBeatState> {
        if (rows !== this.rows || specimens !== this.specimens) {
            byBeat.clear()
            this.rows = rows
            this.specimens = specimens
        }
        return byBeat.getOrPut(beat) { buildLayerBeatStates(rows, beat, specimens) }
    }
}

internal fun buildLabel(beat: Int): String = beatDisplayName(beat)

/**
 * The icon of [node]'s Layers row (#201): a stock IntelliJ icon where one fits the kind, else one of
 * [InspectorIcons]' shape icons. The row's accessible name already says the kind, so the icon has none.
 */
internal fun layerIcon(node: NodeSpec): IconKey = when (node.kind) {
    NodeKind.Text -> AllIconsKeys.Nodes.TextArea
    NodeKind.Code -> AllIconsKeys.Nodes.Tag
    NodeKind.Shape -> when (node.shape?.geometry) {
        ShapeGeometry.Ellipse -> InspectorIcons.LayerEllipse
        ShapeGeometry.Line -> InspectorIcons.LayerLine
        else -> InspectorIcons.LayerRectangle
    }
    NodeKind.Image -> AllIconsKeys.FileTypes.Image
    NodeKind.Specimen -> AllIconsKeys.FileTypes.UiForm
    NodeKind.Stack, NodeKind.Row, NodeKind.Column, NodeKind.Loupe -> AllIconsKeys.Debugger.RestoreLayout
    else -> InspectorIcons.LayerOther
}

/**
 * Click handler that reports whether `Shift` (range) or the primary modifier (`⌘` on macOS, `Ctrl`
 * elsewhere: toggle) was held, yielding secondary clicks.
 */
internal fun Modifier.clickWithModifiers(key: Any, onClick: (shift: Boolean, toggle: Boolean) -> Unit): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            val up = waitForUpOrCancellation()
            if (up != null) {
                up.consume()
                val mods = currentEvent.keyboardModifiers
                onClick(mods.isShiftPressed, DocumentElementArrangeOps.isPrimaryCommandDown(mods.isCtrlPressed, mods.isMetaPressed))
            }
        }
    }

/**
 * Hierarchical, collapsible Layers tree (max 176dp with its own scrollbar): type glyphs, plain
 * display names, multi-select (`Shift+Click` selects a range, `⌘`/`Ctrl+Click` toggles a layer),
 * in-place rename, and dimmed rows with a `Go to Build N` action for nodes absent on the current beat.
 *
 * A compact lazy list rather than Jewel's `LazyTree`, whose rows are taller and select on any click
 * (the earned exception in the `ciacola-ux` skill). It behaves like an IntelliJ tree: one Tab stop,
 * arrows inside ([layersTreeHorizontalKey]), speed search ([LayersSpeedSearchSync]), and the row's
 * menu on right-click or [StudioActions.ShowContextMenu]. Only the rows in view compose (#235): the
 * highlighted row is scrolled into view before its ring draws ([RevealHighlightedLayer]).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalJewelApi::class)
@Composable
internal fun DocumentLayersTree(
    controller: DocumentElementInspectorController,
    specimens: DeckSpecimenRegistry = controller.specimens,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.LayersTreeRoot)
    // Equal slides compare equal: an edit to another slide or the theme leaves the tree alone.
    val activeSlide by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.activeSlide() } }
    val slide = activeSlide ?: return
    val collapsed = remember(slide.id) { mutableStateMapOf<String, Boolean>() }
    val currentSpecimens by rememberUpdatedState(specimens)
    // Every input is snapshot state, so the rows are rebuilt once per change of the slide or the
    // collapsed set, never per recomposition. They do not depend on the build step.
    val rowsState = remember(controller, collapsed) {
        derivedStateOf(structuralEqualityPolicy()) {
            buildLayerRows(activeSlide?.nodes.orEmpty(), collapsed.filterValues { it }.keys)
        }
    }
    // What each row shows on the build step, with each node's resolved name. The tree does not read
    // it: each row reads its own entry, so a scrub recomposes only the rows whose entry changes.
    val beatStates = remember(controller, rowsState) {
        val cache = LayerBeatStatesCache()
        derivedStateOf(structuralEqualityPolicy()) {
            cache.statesAt(rowsState.value, controller.activeBeat, currentSpecimens)
        }
    }
    // The names change with the build step only when a build changes a text: the tree, its speed
    // search and its focus label read them, not the dimming that changes on every build step.
    val names by remember(beatStates) {
        derivedStateOf(structuralEqualityPolicy()) {
            val states = beatStates.value
            rowsState.value.map { states[it.node.id]?.name.orEmpty() }
        }
    }
    // A plain value, not a delegate: the lazy list and the key handlers capture the rows this
    // composition shows, so nothing outside composition reads (and so recomputes) the rows.
    val rows = rowsState.value
    val colors = JewelTheme.globalColors
    val accent = inspectorAccent()
    val listState = rememberLazyListState()

    InspectorSection(
        title = "Layers",
        testTag = "ciacola-doc-inspector-node-picker",
        trailing = {
            Text("${rows.size}", style = inspectorCaptionStyle(), color = colors.text.info)
        },
    ) {
        // Snap to whole rows so the list never cuts a row mid-text.
        val treeHeight = layersTreeHeightDp(rows.size)
        val speedSearch = rememberSpeedSearchState(::accentInsensitiveMatcher)
        SpeedSearchArea(
            state = speedSearch,
            modifier = Modifier.fillMaxWidth().height(treeHeight.dp).testTag("ciacola-doc-layers-tree"),
        ) {
            DisposableEffect(controller) {
                onDispose { controller.layersTreeHasFocus = false }
            }
            val roving = rememberRovingFocusState()
            val ring = rememberAccessibleFocusRingColor()
            val rowPx = with(LocalDensity.current) { LAYER_ROW_HEIGHT_DP.dp.roundToPx() }
            val motion = LocalStudioMotion.current
            // The row whose menu Shift+F10 asked for. The row opens its menu and clears the request
            // when it composes, so a request for a row out of view waits for the scroll that brings it in.
            val menuRequest = remember { mutableStateOf<String?>(null) }
            val menuScope = rememberCoroutineScope()
            val rowKeys = remember(rows) { rows.map { it.node.id } }
            val escapeLatch = remember { EscapeHoldLatch() }
            val clickFocus = remember { LayersClickFocus() }
            val rename = remember { LayersRename(escapeLatch) }
            val anchor = remember { LayersSelectionAnchor() }
            val readOnly = controller.store.isReadOnly
            val rowActions = remember(rename, anchor, rowsState) { LayerRowActions(rename, anchor, rowsState) }
            LayersSpeedSearchSync(speedSearch, names, roving)
            RevealHighlightedLayer(roving, listState, rowPx, motion)
            RevealSelectedLayer(controller, rowsState, collapsed, roving, listState, rowPx, motion)
            LaunchedEffect(roving.hasFocus) { if (!roving.hasFocus) speedSearch.hideSearch() }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(clickFocus.requester)
                    .onFocusChanged { controller.layersTreeHasFocus = it.hasFocus }
                    .shortcut(StudioActions.RenameLayer, enabled = rows.isNotEmpty() && !readOnly && !rename.isActive) {
                        val row = rows.getOrNull(roving.current) ?: return@shortcut
                        val slideId = controller.activeSlide()?.id ?: return@shortcut
                        if (row.node.id !in controller.selectedNodeIds) anchor.select(row.node.id, controller)
                        val index = roving.current
                        menuScope.launch {
                            listState.revealRow(index, rowPx, motion)
                            // The stage can move on while the row scrolls into view.
                            if (controller.activeSlide()?.id == slideId) rename.start(slideId, row.node.id)
                        }
                    }
                    .shortcut(StudioActions.ShowContextMenu, enabled = rows.isNotEmpty() && !rename.isActive) {
                        val row = rows.getOrNull(roving.current) ?: return@shortcut
                        if (row.node.id !in controller.selectedNodeIds) controller.selectNode(row.node.id)
                        val index = roving.current
                        // The wheel can scroll the highlighted row away, and a row out of view is not
                        // composed: bring it in first, then ask it for its menu at its new place.
                        menuScope.launch {
                            listState.revealRow(index, rowPx, motion)
                            menuRequest.value = row.node.id
                        }
                    }
                    .speedSearchTypingKeys(this@SpeedSearchArea, escapeLatch) { !rename.isActive }
                    .rovingFocusGroup(
                        state = roving,
                        count = rows.size,
                        name = "Layers",
                        columns = 1,
                        startIndex = {
                            clickFocus.takeClickedRow() ?: rows.indexOfFirst { it.node.id == controller.selectedNodeId }
                        },
                        onOtherKey = { event ->
                            when {
                                event.isShiftPressed && (event.key == Key.DirectionUp || event.key == Key.DirectionDown) -> {
                                    // Shift+arrows grow or shrink the range from the anchor, as in an IntelliJ tree.
                                    speedSearch.hideSearch()
                                    val target = roving.current + if (event.key == Key.DirectionUp) -1 else 1
                                    if (target in rows.indices) {
                                        roving.current = target
                                        anchor.selectRange(rows, target, controller)
                                    }
                                    true
                                }
                                speedSearch.moveToMatch(event.key, roving) -> true
                                event.key == Key.DirectionLeft || event.key == Key.DirectionRight -> {
                                    speedSearch.hideSearch()
                                    layersTreeHorizontalKey(event.key, rows, roving, collapsed)
                                }
                                else -> {
                                    // Enter or Space picks the match: the search is done.
                                    speedSearch.hideSearch()
                                    false
                                }
                            }
                        },
                        // While a layer's name is edited in place, the field takes every key.
                        leavesKey = { rename.isActive },
                        itemKeys = rowKeys,
                        itemLabel = { names.getOrElse(it) { "" } },
                    ) { index, event ->
                        val id = rows[index].node.id
                        if (event.isShiftPressed) anchor.toggle(id, controller) else anchor.select(id, controller)
                    }
                    .testTag("ciacola-doc-layers-list")
                    .padding(end = StudioScrollGutter.ContentEnd),
            ) {
                itemsIndexed(rows, key = { _, row -> row.node.id }, contentType = { _, _ -> LayerRowContentType }) { index, row ->
                    LayerTreeItem(
                        controller, row.display, index, beatStates, speedSearch, searchMatchStyle,
                        roving, collapsed, accent, ring, menuRequest, clickFocus,
                        rowActions,
                    )
                }
            }
            if (rows.size * LAYER_ROW_HEIGHT_DP > LAYERS_MAX_HEIGHT_DP) {
                StudioVerticalScrollbar(listState, Modifier.testTag("ciacola-doc-layers-scrollbar"))
            }
        }
    }
}

private const val LayerRowContentType = "layer"

/** What a Layers row needs to rename its layer and to select a range of rows from it. */
@Immutable
private class LayerRowActions(
    val rename: LayersRename,
    val anchor: LayersSelectionAnchor,
    val rows: State<List<LayerRow>>,
)

/** A stand-in for a row with no [LayerBeatState]. Every row has one, so the tree never shows this. */
private val UnresolvedLayerBeatState = LayerBeatState(name = "", presentOnBeat = true, offersGoToBuild = false)

/**
 * One lazy list item: picks this row's [LayerBeatState] out of [beatStates]. The pick is derived, so
 * a build step change that leaves this row as it was does not recompose it.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
private fun LayerTreeItem(
    controller: DocumentElementInspectorController,
    row: LayerRowDisplay,
    index: Int,
    beatStates: State<Map<String, LayerBeatState>>,
    speedSearch: SpeedSearchState,
    searchMatchStyle: SearchMatchStyle,
    roving: RovingFocusState,
    collapsed: SnapshotStateMap<String, Boolean>,
    accent: Color,
    ring: Color,
    menuRequest: MutableState<String?>,
    clickFocus: LayersClickFocus,
    actions: LayerRowActions,
) {
    val id = row.id
    val beat = remember(beatStates, id) {
        derivedStateOf(structuralEqualityPolicy()) { beatStates.value[id] ?: UnresolvedLayerBeatState }
    }
    // The name rarely changes with the build step; the dimming does, and only the row reads that.
    val name by remember(beat) { derivedStateOf { beat.value.name } }
    ProvideSearchMatchState(speedSearch, name, searchMatchStyle) {
        LayerTreeRow(controller, row, name, beat, index, roving, collapsed, accent, ring, menuRequest, clickFocus, actions)
    }
}

/**
 * One Layers row. Its own scope: hovering, selecting or moving the ring recomposes rows, not the tree.
 * Its body reads neither the build step, the selection nor the ring: only the part inside the tooltip
 * does, through state picked for this row. So a scrub, a selection change or a move of the ring
 * recomposes only the content of the rows it changes, and their context menu area and tooltip skip.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
private fun LayerTreeRow(
    controller: DocumentElementInspectorController,
    row: LayerRowDisplay,
    name: String,
    beat: State<LayerBeatState>,
    index: Int,
    roving: RovingFocusState,
    collapsed: SnapshotStateMap<String, Boolean>,
    accent: Color,
    ring: Color,
    menuRequest: MutableState<String?>,
    clickFocus: LayersClickFocus,
    actions: LayerRowActions,
) {
    // A keyed row can move (a container above it collapses): the click handler reads the current index.
    val currentIndex by rememberUpdatedState(index)
    // A row stays composed when the next slide has a layer with its ID, so its click handler reads
    // the current rows too, not those of the slide it started on.
    val currentRows by rememberUpdatedState(actions.rows)
    StudioCompositionProbe.composed(StudioCompositionProbe.LayersTreeRow)
    // Derived per row: a selection change recomposes the rows it selects or leaves, not every row.
    val selection = remember(controller, row.id) {
        derivedStateOf {
            when {
                row.id == controller.selectedNodeId -> LayerRowSelection.Primary
                row.id in controller.selectedNodeIds -> LayerRowSelection.Selected
                else -> LayerRowSelection.None
            }
        }
    }
    // Derived per row, as the selection: a move of the ring recomposes the two rows it moves between.
    val ringed = remember(roving, index) { derivedStateOf { roving.hasFocus && roving.current == index } }
    // Derived per row, as the selection: starting or ending a rename recomposes only the renamed row.
    // Another slide can have a layer with the same ID, and its row takes this one's place: the field
    // closes, and saves, when the stage leaves the slide it was opened on.
    val renaming = remember(actions.rename, controller, row.id) {
        derivedStateOf { actions.rename.nodeId == row.id && actions.rename.slideId == controller.activeSlide()?.id }
    }
    val typeLabel = row.typeLabel
    val rowInteraction = remember(row.id) { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val menuState = remember(row.id) { ContextMenuState() }
    val density = LocalDensity.current
    // Shift+F10: open this row's menu under its name, where a right-click on the name would.
    LaunchedEffect(row.id, menuRequest) {
        snapshotFlow { menuRequest.value }.collect { requested ->
            if (requested != row.id) return@collect
            menuRequest.value = null
            val anchor = with(density) { Offset((24 + row.depth * 12).dp.toPx(), LAYER_ROW_HEIGHT_DP.dp.toPx()) }
            menuState.status = ContextMenuState.Status.Open(Rect(anchor, Size.Zero))
        }
    }
    // Built when the menu opens, from the selection and the build step at that moment.
    val menuEntries = remember(controller, row, beat) {
        {
            val targetIds = if (row.id in controller.selectedNodeIds) {
                controller.selectedNodeIds
            } else {
                setOf(row.id)
            }
            joinContextMenuSections(
                listOf(
                    goToBuildMenuEntries(controller, row, beat.value),
                    renameMenuEntries(controller, row, targetIds, actions.rename),
                    DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, targetIds),
                ),
            )
        }
    }
    CiacolaContextMenuArea(state = menuState, entries = menuEntries) {
        InspectorTooltip("$name · $typeLabel") {
            StudioCompositionProbe.composed(StudioCompositionProbe.LayersTreeRowContent)
            // Read here, not in the row's body: a build step change recomposes only this content.
            val onBeat = beat.value
            val isPrimary = selection.value == LayerRowSelection.Primary
            val isSelected = selection.value != LayerRowSelection.None
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LAYER_ROW_HEIGHT_DP.dp)
                    .clip(RoundedCornerShape(InspectorTokens.Corner))
                    // A row is never a focus target, and that reaches its children, except the rename
                    // field: while it shows, the row (out of the tree's focus, so with no ring) lets it focus.
                    .then(if (renaming.value) Modifier else Modifier.rovingFocusItem(ringed.value, ring, cornerRadius = InspectorTokens.Corner))
                    .then(
                        when {
                            isPrimary -> Modifier.background(accent.copy(alpha = 0.20f)).border(1.dp, accent, RoundedCornerShape(InspectorTokens.Corner))
                            isSelected -> Modifier.background(accent.copy(alpha = 0.12f))
                            else -> Modifier
                        },
                    )
                    .pointerInput(row.id) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.type != PointerEventType.Press || !event.buttons.isSecondaryPressed) continue
                                // The ring goes with the click, so the tree's keys then act on this row.
                                roving.current = currentIndex
                                if (row.id !in controller.selectedNodeIds) actions.anchor.select(row.id, controller)
                            }
                        }
                    }
                    // The toggle column starts at the row's edge: its 24dp hit target centres the chevron
                    // where the 4dp inset and the old 16dp box did.
                    .padding(start = (row.depth * 12).dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (row.hasChildren) {
                    val isCollapsed = collapsed[row.id] == true
                    // The whole row height and LAYER_TOGGLE_WIDTH_DP wide, so the small chevron is easy to hit.
                    Box(
                        modifier = Modifier
                            .width(LAYER_TOGGLE_WIDTH_DP.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .focusProperties { canFocus = false }
                            .clickable(
                                indication = null,
                                interactionSource = null,
                                role = Role.Button,
                                onClick = { collapsed[row.id] = !isCollapsed },
                            )
                            .semantics {
                                contentDescription = if (isCollapsed) "Expand $name" else "Collapse $name"
                                stateDescription = if (isCollapsed) "Collapsed" else "Expanded"
                            }
                            .testTag("ciacola-doc-node-toggle-${row.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            key = if (isCollapsed) AllIconsKeys.General.ChevronRight else AllIconsKeys.General.ChevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                } else {
                    // As wide as a group's toggle, so leaf and group rows at one depth line up.
                    Spacer(Modifier.width(LAYER_TOGGLE_WIDTH_DP.dp))
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .hoverable(rowInteraction)
                        .then(
                            // A click in the rename field places the caret: it does not select the row.
                            if (renaming.value) {
                                Modifier
                            } else {
                                Modifier.clickWithModifiers(row.id) { shift, toggle ->
                                    when {
                                        shift -> actions.anchor.selectRange(currentRows.value, currentIndex, controller)
                                        toggle -> actions.anchor.toggle(row.id, controller)
                                        else -> actions.anchor.select(row.id, controller)
                                    }
                                    // As in an IntelliJ tree, the clicked row takes the keyboard: the arrows
                                    // then move through the rows (#167). A stage click gives it back to the stage.
                                    clickFocus.focusRow(currentIndex, roving)
                                }
                            },
                        )
                        .semantics {
                            role = Role.Button
                            selected = isSelected
                            contentDescription = "$name, $typeLabel"
                            val rowState = buildList {
                                if (!onBeat.presentOnBeat) add("hidden on current Build Step")
                                if (row.hasChildren) add(if (collapsed[row.id] == true) "collapsed" else "expanded")
                            }.joinToString(", ")
                            if (rowState.isNotEmpty()) {
                                stateDescription = rowState
                            }
                            onClick { controller.selectNode(row.id); true }
                        }
                        .alpha(if (onBeat.presentOnBeat) 1f else 0.45f)
                        .testTag("ciacola-doc-node-item-${row.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        key = row.icon,
                        contentDescription = null,
                        modifier = Modifier.size(LAYER_ICON_SIZE_DP.dp).testTag("ciacola-doc-node-icon-${row.id}"),
                    )
                    val renameSlide = actions.rename.slideId
                    if (renaming.value && renameSlide != null) {
                        LayerRenameField(
                            controller = controller,
                            slideId = renameSlide,
                            nodeId = row.id,
                            name = name,
                            contentName = contentLayerName(controller, row.id),
                            onDone = { backToTree ->
                                actions.rename.end()
                                if (backToTree) clickFocus.focusRow(currentIndex, roving)
                            },
                            onEscape = actions.rename::cancelByEscape,
                        )
                    } else {
                        LayerRowName(name, isPrimary)
                    }
                }
                // Dimming already says "absent"; the link only appears on hover or selection.
                if (onBeat.offersGoToBuild && (rowHovered || isSelected) && !renaming.value) {
                    GoToBuildLink(controller, row.firstBeat, tag = "ciacola-doc-node-go-to-build-${row.id}")
                }
            }
        }
    }
}

/**
 * The name of a Layers row, with its speed search matches. Its own scope: a new text layout (a row
 * that gains weight or a link) recomposes this name to draw the matches, not the whole row.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
private fun LayerRowName(name: String, isPrimary: Boolean) {
    var nameLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = name.highlightTextSearch(),
        modifier = Modifier.highlightSpeedSearchMatches(nameLayout),
        onTextLayout = { nameLayout = it },
        style = inspectorBodyStyle(),
        fontWeight = if (isPrimary) FontWeight.Medium else FontWeight.Normal,
        color = JewelTheme.globalColors.text.normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** `Rename` for a row whose menu acts on its layer alone, on a deck that can be edited. */
private fun renameMenuEntries(
    controller: DocumentElementInspectorController,
    row: LayerRowDisplay,
    targetIds: Set<String>,
    rename: LayersRename,
): List<CiacolaContextMenuEntry> {
    if (controller.store.isReadOnly || targetIds != setOf(row.id)) return emptyList()
    val slideId = controller.activeSlide()?.id ?: return emptyList()
    return listOf(
        CiacolaContextMenuEntry.Action(
            label = "Rename",
            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.RenameLayer),
            testTag = "ciacola-doc-node-menu-rename-${row.id}",
        ) { rename.start(slideId, row.id) },
    )
}

/** The name the layer [nodeId] has from its content alone, shown in an empty rename field. */
private fun contentLayerName(controller: DocumentElementInspectorController, nodeId: String): String {
    val node = controller.activeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) } ?: return ""
    val resolved = JsonMergePatch.resolveNodeAtBeat(node, controller.activeBeat)
    return contentDisplayName(resolved, specimenLabel = resolved.specimen?.ref?.let { controller.specimens.find(it)?.label })
}

/** `Go to Build N` for a row whose layer is absent on the current build step, as its link offers. */
private fun goToBuildMenuEntries(
    controller: DocumentElementInspectorController,
    row: LayerRowDisplay,
    onBeat: LayerBeatState,
): List<CiacolaContextMenuEntry> {
    val navigate = controller.onNavigateToBeat ?: return emptyList()
    if (!onBeat.offersGoToBuild) return emptyList()
    return listOf(
        CiacolaContextMenuEntry.Action(
            label = "Go to ${buildLabel(row.firstBeat)}",
            testTag = "ciacola-doc-node-menu-go-to-build-${row.id}",
        ) { navigate(row.firstBeat) },
    )
}

/** Compact `Go to Build N` link calling [DocumentElementInspectorController.onNavigateToBeat]. */
@Composable
internal fun GoToBuildLink(controller: DocumentElementInspectorController, beat: Int, tag: String) {
    val accent = inspectorAccent()
    Text(
        text = "Go to ${buildLabel(beat)}",
        style = inspectorCaptionStyle(),
        color = accent,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(InspectorTokens.Corner))
            .clickable { controller.onNavigateToBeat?.invoke(beat) }
            .semantics { role = Role.Button }
            .padding(horizontal = 4.dp, vertical = 1.dp)
            .testTag(tag),
    )
}
