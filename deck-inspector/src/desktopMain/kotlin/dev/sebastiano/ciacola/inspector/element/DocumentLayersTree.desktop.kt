package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticalScrollbar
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
 * Hierarchical, collapsible Layers tree (max 168dp with its own scrollbar): type glyphs, plain
 * display names (raw IDs in tooltips), `Shift+Click` multi-select, and dimmed rows with a
 * `Go to Build N` action for nodes absent on the current beat.
 *
 * The tree stays an eager [Column] rather than a lazy list: its single-Tab-stop arrow navigation
 * draws the ring on, and scrolls to, rows that a lazy list would not have composed (#235).
 */
@OptIn(ExperimentalFoundationApi::class)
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
    val rows by remember(controller, collapsed) {
        derivedStateOf(structuralEqualityPolicy()) {
            val nodes = activeSlide?.nodes.orEmpty()
            buildLayerRows(nodes, controller.activeBeat, collapsed.filterValues { it }.keys, currentSpecimens)
        }
    }
    val colors = JewelTheme.globalColors
    val accent = inspectorAccent()
    val scroll = rememberScrollState()

    InspectorSection(
        title = "Layers",
        testTag = "ciacola-doc-inspector-node-picker",
        trailing = {
            Text("${rows.size}", style = inspectorCaptionStyle(), color = colors.text.info)
        },
    ) {
        // Snap to whole rows so the list never cuts a row mid-text.
        val treeHeight = layersTreeHeightDp(rows.size)
        Box(Modifier.fillMaxWidth().height(treeHeight.dp).testTag("ciacola-doc-layers-tree")) {
            DisposableEffect(controller) {
                onDispose { controller.layersTreeHasFocus = false }
            }
            val roving = rememberRovingFocusState()
            val ring = rememberAccessibleFocusRingColor()
            val rowHeightPx = with(LocalDensity.current) { LAYER_ROW_HEIGHT_DP.dp.roundToPx() }
            // Keep the highlighted row in view while the arrows move it (StudioMotion.Layout).
            val motion = LocalStudioMotion.current
            LaunchedEffect(roving.current, roving.hasFocus) {
                if (!roving.hasFocus) return@LaunchedEffect
                val top = roving.current * rowHeightPx
                val viewport = scroll.viewportSize
                when {
                    top < scroll.value -> scroll.animateScrollTo(top, motion.layout)
                    top + rowHeightPx > scroll.value + viewport -> scroll.animateScrollTo(top + rowHeightPx - viewport, motion.layout)
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged { controller.layersTreeHasFocus = it.hasFocus }
                    .rovingFocusGroup(
                        state = roving,
                        count = rows.size,
                        name = "Layers",
                        columns = 1,
                        startIndex = { rows.indexOfFirst { it.node.id == controller.selectedNodeId } },
                        onOtherKey = { event ->
                            val row = rows.getOrNull(roving.current)
                            if (row == null || !row.hasChildren) return@rovingFocusGroup false
                            when (event.key) {
                                Key.DirectionRight -> { collapsed[row.node.id] = false; true }
                                Key.DirectionLeft -> { collapsed[row.node.id] = true; true }
                                else -> false
                            }
                        },
                        itemLabel = { rows[it].name },
                    ) { index, event -> controller.selectNode(rows[index].node.id, additive = event.isShiftPressed) }
                    .testTag("ciacola-doc-layers-list")
                    .verticalScroll(scroll)
                    .padding(end = 10.dp),
            ) {
                rows.forEachIndexed { index, row ->
                    // Keyed by node: a row keeps its hover state when rows above it come or go.
                    key(row.node.id) {
                        LayerTreeRow(controller, row, index, roving, collapsed, accent, ring)
                    }
                }
            }
            if (rows.size * LAYER_ROW_HEIGHT_DP > LAYERS_MAX_HEIGHT_DP) {
                VerticalScrollbar(
                    scrollState = scroll,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        }
    }
}

/**
 * One Layers row. Its own scope: hovering, selecting or moving the ring recomposes rows, not the tree.
 * It does not read the build step: [LayerRow] carries what the row shows on it (#553 follow-up).
 */
@Composable
private fun LayerTreeRow(
    controller: DocumentElementInspectorController,
    row: LayerRow,
    index: Int,
    roving: RovingFocusState,
    collapsed: SnapshotStateMap<String, Boolean>,
    accent: Color,
    ring: Color,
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
    CiacolaContextMenuArea(
        entries = {
            val targetIds = if (node.id in controller.selectedNodeIds) {
                controller.selectedNodeIds
            } else {
                setOf(node.id)
            }
            DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, targetIds)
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
                    Text(
                        text = name,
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
