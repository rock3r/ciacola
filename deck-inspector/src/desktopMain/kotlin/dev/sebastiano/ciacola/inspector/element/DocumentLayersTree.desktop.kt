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
import androidx.compose.runtime.MutableState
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
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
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
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.ProvideSearchMatchState
import org.jetbrains.jewel.ui.component.SpeedSearchArea
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.component.rememberSpeedSearchState
import org.jetbrains.jewel.ui.component.search.highlightSpeedSearchMatches
import org.jetbrains.jewel.ui.component.search.highlightTextSearch
import org.jetbrains.jewel.ui.icons.AllIconsKeys

private const val LAYER_ROW_HEIGHT_DP = 22
private const val LAYERS_MAX_HEIGHT_DP = 176

/** Layers list height: whole rows only, capped at [LAYERS_MAX_HEIGHT_DP] (8 rows). */
internal fun layersTreeHeightDp(rowCount: Int): Int {
    val maxRows = LAYERS_MAX_HEIGHT_DP / LAYER_ROW_HEIGHT_DP
    return rowCount.coerceIn(1, maxRows) * LAYER_ROW_HEIGHT_DP
}

/**
 * One visible row of the Layers tree, with its display name and type label already resolved.
 *
 * Everything a row shows that depends on the build step is resolved here, so a row never reads the
 * build step itself. A scrub that crosses build steps recomposes only the rows that change.
 */
internal data class LayerRow(
    val node: NodeSpec,
    val depth: Int,
    val hasChildren: Boolean,
    val presentOnBeat: Boolean,
    val firstBeat: Int,
    val name: String,
    val typeLabel: String,
    /** Whether the row offers `Go to Build N` (on hover or selection): absent here, present on [firstBeat]. */
    val offersGoToBuild: Boolean = false,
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

/**
 * Flattens [nodes] into Layers rows, skipping the children of [collapsed] containers. Each row's name
 * is resolved here once, so recomposing the tree (selection, hover, focus) resolves nothing (#235).
 */
internal fun buildLayerRows(
    nodes: List<NodeSpec>,
    beat: Int,
    collapsed: Set<String>,
    specimens: DeckSpecimenRegistry,
): List<LayerRow> {
    val out = ArrayList<LayerRow>()
    fun visit(list: List<NodeSpec>, depth: Int, parentPresent: Boolean) {
        for (node in list) {
            val present = parentPresent && JsonMergePatch.isNodePresentAtBeat(node, beat)
            val children = node.children
            val firstBeat = InspectorDisplayNames.firstPresentBeat(node)
            out += LayerRow(
                node = node,
                depth = depth,
                hasChildren = children.isNotEmpty(),
                presentOnBeat = present,
                firstBeat = firstBeat,
                name = layerRowName(node, beat, specimens),
                typeLabel = InspectorDisplayNames.nodeTypeLabel(node),
                offersGoToBuild = !present && firstBeat != beat,
            )
            if (children.isNotEmpty() && node.id !in collapsed) visit(children, depth + 1, present)
        }
    }
    visit(nodes, 0, true)
    return out
}

internal fun buildLabel(beat: Int): String = if (beat <= 0) "Base" else "Build $beat"

internal fun layerGlyph(node: NodeSpec): InspectorGlyph = when (node.kind) {
    NodeKind.Text -> InspectorGlyph.LayerText
    NodeKind.Code -> InspectorGlyph.LayerCode
    NodeKind.Shape -> when (node.shape?.geometry) {
        ShapeGeometry.Ellipse -> InspectorGlyph.LayerEllipse
        ShapeGeometry.Line -> InspectorGlyph.LayerLine
        else -> InspectorGlyph.LayerRect
    }
    NodeKind.Image -> InspectorGlyph.LayerImage
    NodeKind.Specimen -> InspectorGlyph.LayerSpecimen
    NodeKind.Stack, NodeKind.Row, NodeKind.Column, NodeKind.Loupe -> InspectorGlyph.LayerContainer
    else -> InspectorGlyph.LayerOther
}

/** Click handler that reports whether `Shift` was held (multi-select), yielding secondary clicks. */
internal fun Modifier.clickWithShift(key: Any, onClick: (shift: Boolean) -> Unit): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            val up = waitForUpOrCancellation()
            if (up != null) {
                up.consume()
                onClick(currentEvent.keyboardModifiers.isShiftPressed)
            }
        }
    }

/**
 * Hierarchical, collapsible Layers tree (max 176dp with its own scrollbar): type glyphs, plain
 * display names, `Shift+Click` multi-select, and dimmed rows with a `Go to Build N` action for nodes
 * absent on the current beat.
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
    // Every input is snapshot state, so the rows, and each node's resolved name, are rebuilt once per
    // change of the slide, the build step, the collapsed set or the specimens, never per recomposition.
    val rowsState = remember(controller, collapsed) {
        derivedStateOf(structuralEqualityPolicy()) {
            val nodes = activeSlide?.nodes.orEmpty()
            buildLayerRows(nodes, controller.activeBeat, collapsed.filterValues { it }.keys, currentSpecimens)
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
        val speedSearch = rememberSpeedSearchState()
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
            LayersSpeedSearchSync(speedSearch, rows, roving)
            RevealHighlightedLayer(roving, listState, rowPx, motion)
            RevealSelectedLayer(controller, rowsState, collapsed, roving, listState, rowPx, motion)
            LaunchedEffect(roving.hasFocus) { if (!roving.hasFocus) speedSearch.hideSearch() }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .onFocusChanged { controller.layersTreeHasFocus = it.hasFocus }
                    .shortcut(StudioActions.ShowContextMenu, enabled = rows.isNotEmpty()) {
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
                    .layersSpeedSearchKeys(this@SpeedSearchArea, escapeLatch)
                    .rovingFocusGroup(
                        state = roving,
                        count = rows.size,
                        name = "Layers",
                        columns = 1,
                        startIndex = { rows.indexOfFirst { it.node.id == controller.selectedNodeId } },
                        onOtherKey = { event ->
                            when {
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
                        itemKeys = rowKeys,
                        itemLabel = { rows[it].name },
                    ) { index, event -> controller.selectNode(rows[index].node.id, additive = event.isShiftPressed) }
                    .testTag("ciacola-doc-layers-list")
                    .padding(end = 10.dp),
            ) {
                itemsIndexed(rows, key = { _, row -> row.node.id }, contentType = { _, _ -> LayerRowContentType }) { index, row ->
                    ProvideSearchMatchState(speedSearch, row.name, searchMatchStyle) {
                        LayerTreeRow(controller, row, index, roving, collapsed, accent, ring, menuRequest)
                    }
                }
            }
            if (rows.size * LAYER_ROW_HEIGHT_DP > LAYERS_MAX_HEIGHT_DP) {
                VerticalScrollbar(
                    scrollState = listState,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        }
    }
}

private const val LayerRowContentType = "layer"

/**
 * One Layers row. Its own scope: hovering, selecting or moving the ring recomposes rows, not the tree.
 * It does not read the build step: [LayerRow] carries what the row shows on it (#553 follow-up).
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
private fun LayerTreeRow(
    controller: DocumentElementInspectorController,
    row: LayerRow,
    index: Int,
    roving: RovingFocusState,
    collapsed: SnapshotStateMap<String, Boolean>,
    accent: Color,
    ring: Color,
    menuRequest: MutableState<String?>,
) {
    val colors = JewelTheme.globalColors
    // A keyed row can move (a container above it collapses): the click handler reads the current index.
    val currentIndex by rememberUpdatedState(index)
    StudioCompositionProbe.composed(StudioCompositionProbe.LayersTreeRow)
    val node = row.node
    val isSelected = node.id in controller.selectedNodeIds
    val isPrimary = node.id == controller.selectedNodeId
    val typeLabel = row.typeLabel
    val name = row.name
    val rowInteraction = remember(node.id) { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val menuState = remember(node.id) { ContextMenuState() }
    val density = LocalDensity.current
    // Shift+F10: open this row's menu under its name, where a right-click on the name would.
    LaunchedEffect(node.id, menuRequest) {
        snapshotFlow { menuRequest.value }.collect { requested ->
            if (requested != node.id) return@collect
            menuRequest.value = null
            val anchor = with(density) { Offset((24 + row.depth * 12).dp.toPx(), LAYER_ROW_HEIGHT_DP.dp.toPx()) }
            menuState.status = ContextMenuState.Status.Open(Rect(anchor, Size.Zero))
        }
    }
    CiacolaContextMenuArea(
        state = menuState,
        entries = {
            val targetIds = if (node.id in controller.selectedNodeIds) {
                controller.selectedNodeIds
            } else {
                setOf(node.id)
            }
            joinContextMenuSections(
                listOf(
                    goToBuildMenuEntries(controller, row),
                    DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, targetIds),
                ),
            )
        },
    ) {
        InspectorTooltip("$name · $typeLabel") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LAYER_ROW_HEIGHT_DP.dp)
                    .clip(RoundedCornerShape(InspectorTokens.Corner))
                    .rovingFocusItem(roving, index, ring, cornerRadius = InspectorTokens.Corner)
                    .then(
                        when {
                            isPrimary -> Modifier.background(accent.copy(alpha = 0.20f)).border(1.dp, accent, RoundedCornerShape(InspectorTokens.Corner))
                            isSelected -> Modifier.background(accent.copy(alpha = 0.12f))
                            else -> Modifier
                        },
                    )
                    .pointerInput(node.id) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.type == PointerEventType.Press &&
                                    event.buttons.isSecondaryPressed &&
                                    node.id !in controller.selectedNodeIds
                                ) {
                                    controller.selectNode(node.id)
                                }
                            }
                        }
                    }
                    .padding(start = (4 + row.depth * 12).dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (row.hasChildren) {
                    val isCollapsed = collapsed[node.id] == true
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .focusProperties { canFocus = false }
                            .clickable(
                                indication = null,
                                interactionSource = null,
                                role = Role.Button,
                                onClick = { collapsed[node.id] = !isCollapsed },
                            )
                            .semantics {
                                contentDescription = if (isCollapsed) "Expand $name" else "Collapse $name"
                                stateDescription = if (isCollapsed) "Collapsed" else "Expanded"
                            }
                            .testTag("ciacola-doc-node-toggle-${node.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            key = if (isCollapsed) AllIconsKeys.General.ChevronRight else AllIconsKeys.General.ChevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .hoverable(rowInteraction)
                        .clickWithShift(node.id) { shift ->
                            roving.current = currentIndex
                            controller.selectNode(node.id, additive = shift)
                            // A clicked layer is edited on the stage: the arrows nudge it
                            // there, not whatever held the keyboard before (the timeline).
                            DocumentElementArrangeOps.hostCallbacksFor(controller)?.onRequestStageFocus?.invoke()
                        }
                        .semantics {
                            role = Role.Button
                            selected = isSelected
                            contentDescription = "$name, $typeLabel"
                            val rowState = buildList {
                                if (!row.presentOnBeat) add("hidden on current build step")
                                if (row.hasChildren) add(if (collapsed[node.id] == true) "collapsed" else "expanded")
                            }.joinToString(", ")
                            if (rowState.isNotEmpty()) {
                                stateDescription = rowState
                            }
                            onClick { controller.selectNode(node.id); true }
                        }
                        .alpha(if (row.presentOnBeat) 1f else 0.45f)
                        .testTag("ciacola-doc-node-item-${node.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InspectorGlyphIcon(layerGlyph(node), tint = colors.text.info, size = 13.dp)
                    var nameLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                    Text(
                        text = name.highlightTextSearch(),
                        modifier = Modifier.highlightSpeedSearchMatches(nameLayout),
                        onTextLayout = { nameLayout = it },
                        style = inspectorBodyStyle(),
                        fontWeight = if (isPrimary) FontWeight.Medium else FontWeight.Normal,
                        color = colors.text.normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Dimming already says "absent"; the link only appears on hover or selection.
                if (row.offersGoToBuild && (rowHovered || isSelected)) {
                    GoToBuildLink(controller, row.firstBeat, tag = "ciacola-doc-node-go-to-build-${node.id}")
                }
            }
        }
    }
}


/** `Go to Build N` for a row whose layer is absent on the current build step, as its link offers. */
private fun goToBuildMenuEntries(controller: DocumentElementInspectorController, row: LayerRow): List<CiacolaContextMenuEntry> {
    val navigate = controller.onNavigateToBeat ?: return emptyList()
    if (!row.offersGoToBuild) return emptyList()
    return listOf(
        CiacolaContextMenuEntry.Action(
            label = "Go to ${buildLabel(row.firstBeat)}",
            testTag = "ciacola-doc-node-menu-go-to-build-${row.node.id}",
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
