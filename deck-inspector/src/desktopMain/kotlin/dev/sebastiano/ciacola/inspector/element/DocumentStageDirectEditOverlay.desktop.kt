package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ManualDelayRemapNotice
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.inspector.StageOutlineStyle
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.stageAncestorIdsOf
import dev.sebastiano.ciacola.inspector.stageOutlineStyleFor
import dev.sebastiano.ciacola.inspector.visibleAlphaOf
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.theme.relativeLuminance
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.StageChromeScale
import dev.sebastiano.ciacola.ui.StageWindowChrome
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent

/** Draws an accent outline with a contrasting halo on both sides so it reads on dark, light and mid-tone slides. */
internal fun DrawScope.drawHaloOutline(rect: Rect, accent: Color, halo: Color, strokePx: Float, dashed: Boolean = false) {
    val haloStroke = Stroke(width = strokePx * 3f)
    drawRect(halo, topLeft = rect.topLeft, size = rect.size, style = haloStroke)
    drawRect(
        accent,
        topLeft = rect.topLeft,
        size = rect.size,
        style = Stroke(width = strokePx, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4f * strokePx, 3f * strokePx)) else null),
    )
}

/**
 * Draws the selection outline of a node that shows nothing at the playhead (not entered yet, or fully
 * exited): the same rest frame, dashed and faded, so it reads as "this node is not visible now".
 */
internal fun DrawScope.drawNotVisibleNowOutline(rect: Rect, accent: Color, halo: Color, strokePx: Float) {
    drawHaloOutline(rect, accent.copy(alpha = accent.alpha * 0.55f), halo.copy(alpha = halo.alpha * 0.4f), strokePx, dashed = true)
}

/**
 * The halo around the selection outline contrasts with the slide, not with the IDE theme: light on a
 * dark slide, where the focus blue alone reads poorly, and dark on a light one (#206).
 */
internal fun selectionHaloFor(slideBackground: Color): Color =
    // jewel-exception: the halo contrasts with the slide background, not with the Studio theme
    if (relativeLuminance(slideBackground) > 0.35f) Color(0x80000000) else Color(0xD9FFFFFF)

/**
 * Document-backed Stage Direct Edit overlay:
 * - Click selects; `Shift+Click` or primary-click (`⌘` on macOS, `Ctrl` elsewhere) toggles nodes in the
 *   multi-selection; dragging empty canvas draws
 *   a marquee selecting intersecting top-level nodes; `Alt+Click` selects a live specimen container.
 * - A press takes the smallest node under the pointer. A drag from a mark moves its text, and a drag from
 *   inside a selected container moves that container (see [stageDragNodeId]).
 * - Dragging any selected node moves the whole selection together (live `StageDragPreview` offsets,
 *   smart guides for alignment, equal spacing and text baselines, `⌘`/`Ctrl` disables snap, `Shift` locks the
 *   dominant axis) and commits ONE undo step.
 * - Selection chrome: 1.5dp accent outline with a halo, clipped to the slide, a unified bounding box for multi-selections,
 *   8dp resize handles 4dp outside the frame, and a dimension pill only while dragging or resizing. A single
 *   node that draws turned gets a turned outline and turned handles, as in Keynote.
 * - Double-click a text node or a mark on it, or press Enter on the text, to edit the text in place (see
 *   [DocumentStageInPlaceTextEditor]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentStageDirectEditOverlay(
    controller: DocumentElementInspectorController,
    stageScale: Float = 1f,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    /** `true` while an `interactive = "keyboard"` specimen owns the keyboard (arrows, `⌘A`). */
    keyboardCapturedProvider: () -> Boolean = { false },
    /** `true` when window chrome (such as the Deck Theme dialog or Review inspect/pinning) should suppress inline editing. */
    inlineEditBlockedProvider: () -> Boolean = { false },
    /** Invoked after inline text editing closes (commit or cancel) to return focus to the stage. */
    onRestoreStageFocus: (() -> Unit)? = null,
    /**
     * Whether the overlay binds the stage authoring keys itself (`elementStageBindings`). Studio's
     * Story window passes `false`: it binds them with its own state.
     */
    ownsStageKeys: Boolean = true,
    content: @Composable () -> Unit = {},
) {
    // The slide is movable: turning the overlay on or off keeps what is composed instead of building it again.
    val currentContent by rememberUpdatedState(content)
    val stage = remember { movableContentOf { currentContent() } }
    if (!enabled) {
        val activeEditingId = controller.inlineEditingNodeId
        if (activeEditingId != null) {
            // Close mid-flight edits when Review or Present disables the overlay so shortcuts cannot
            // lock up. The typed text is saved, never dropped.
            LaunchedEffect(controller, activeEditingId) {
                controller.saveInlineTextEdit()
            }
        }
        stage()
        return
    }

    val density = LocalDensity.current
    val inspectionRegistry = LocalStageInspectionRegistry.current
    val interactiveRegistry = LocalStageInteractiveRegistry.current
    val stageDragPreview = LocalStageDragPreview.current
    val safeScale = stageScale.coerceAtLeast(0.05f)
    // Read without build timing, so a Timeline bar drag does not recompose the stage chrome (see
    // chromeSlide). Hit testing and the chrome read only geometry and content from these.
    val slide = controller.chromeSlide()
    val chromeDocument = controller.chromeDocument()
    val stageWidth = chromeDocument.stage.width.toFloat().coerceAtLeast(1f)
    val stageHeight = chromeDocument.stage.height.toFloat().coerceAtLeast(1f)
    // Only nodes on stage at the playhead take hover, clicks, marquee and drags and get an outline. A node
    // whose build-in has not started, or whose build-out has finished, is skipped, so the pointer reaches
    // what is visible under it. The renderer's timeline decides; a node it has not registered falls back
    // to its presence on the active build.
    val offStageIds = inspectionRegistry?.offStageIds.orEmpty()
    val resolvedNodes = remember(slide, controller.activeBeat, offStageIds) {
        slide?.let { DocumentThemeResolver.flattenNodes(it.nodes) }.orEmpty()
            .filter { stageNodeIsInteractive(it, controller.activeBeat, inspectionRegistry, offStageIds) }
            .map { JsonMergePatch.resolveNodeAtBeat(it, controller.activeBeat) }
    }
    val topLevelIds = remember(slide) { slide?.nodes?.mapTo(HashSet()) { it.id }.orEmpty() }
    var overlaySizePx by remember { mutableStateOf(IntSize(1920, 1080)) }
    val smartGuides = remember { StageSmartGuidesState() }
    var marqueeStage by remember { mutableStateOf<Rect?>(null) }
    var stageHasFocus by remember { mutableStateOf(false) }
    var lastContextMenuStagePt by remember { mutableStateOf<Offset?>(null) }
    var lastContextMenuHitNodeId by remember { mutableStateOf<String?>(null) }
    var inPlaceEditStart by remember { mutableStateOf<InPlaceEditStart?>(null) }
    // A blur that ended the session left the keyboard where the user put it.
    var blurEndedEdit by remember { mutableStateOf(false) }
    val textToolbar = remember(controller) { StageTextToolbarState(controller) }
    // The slide is scaled to fit the window, and this overlay with it. Selection chrome and the
    // text toolbar keep the window's size: they are laid out in window pixels (see [StageWindowChrome]).
    val chromeScale = remember { StageChromeScale() }
    val windowScale = chromeScale.windowPxPerOverlayPx
    // Stage units to chrome (window) pixels, and the overlay's size in chrome pixels.
    val chromePxScale = safeScale * windowScale
    val chromeSizePx = IntSize((overlaySizePx.width * windowScale).roundToInt(), (overlaySizePx.height * windowScale).roundToInt())

    val latestSafeScale by rememberUpdatedState(safeScale)
    val latestResolvedNodes by rememberUpdatedState(resolvedNodes)
    val latestStageWidth by rememberUpdatedState(stageWidth)
    val latestStageHeight by rememberUpdatedState(stageHeight)
    val latestTopLevelIds by rememberUpdatedState(topLevelIds)

    SideEffect {
        controller.stageBoundsProvider = { id -> inspectionRegistry?.nodes?.get(id)?.stageBounds }
        controller.stageContentSizeProvider = { id -> inspectionRegistry?.contentSizeOf(id) }
    }
    DisposableEffect(controller) {
        // Never leave a stale registry closure behind once the overlay leaves composition.
        onDispose {
            controller.stageBoundsProvider = null
            controller.stageContentSizeProvider = null
        }
    }
    val textInputTracker = LocalAuthoringTextInputTracker.current
    val latestRestoreStageFocus by rememberUpdatedState(onRestoreStageFocus)

    var wasInlineEditing by remember(controller) { mutableStateOf(controller.inlineEditingNodeId != null) }
    val isInlineEditing = controller.inlineEditingNodeId != null
    val editBlocked = inlineEditBlockedProvider()
    LaunchedEffect(controller, editBlocked) {
        if (editBlocked && controller.inlineEditingNodeId != null) {
            controller.saveInlineTextEdit()
        }
    }
    LaunchedEffect(controller, isInlineEditing) {
        val keepFocusWhereItWent = blurEndedEdit
        if (!isInlineEditing) {
            inPlaceEditStart = null
            blurEndedEdit = false
        }
        if (!isInlineEditing && wasInlineEditing && !keepFocusWhereItWent && textInputTracker?.hasFocusedTextInput != true && !controller.textInputHasFocus) {
            withFrameNanos { }
            if (controller.inlineEditingNodeId == null && textInputTracker?.hasFocusedTextInput != true && !controller.textInputHasFocus) {
                latestRestoreStageFocus?.invoke()
            }
        }
        wasInlineEditing = isInlineEditing
    }

    val movingIds = controller.dragPreviewNodeIds
    val activeDragDx = controller.dragPreviewDeltaX
    val activeDragDy = controller.dragPreviewDeltaY
    LaunchedEffect(stageDragPreview, slide, movingIds, activeDragDx, activeDragDy, safeScale) {
        if (stageDragPreview != null) {
            stageDragPreview.clear()
            // Stage-unit deltas → overlay pixels: the same `safeScale` the selection chrome uses,
            // so the dragged node and its outline/handles never detach when `stageScale != 1`.
            // Only translate top-most moving nodes so descendants inside a moving container are not shifted twice.
            // The renderer adds the offset inside the node's containers, so it is taken back through their scale and rotation.
            val drawn = Offset(activeDragDx.toFloat(), activeDragDy.toFloat())
            for (id in DocumentElementArrangeOps.topMostIds(slide, movingIds)) {
                val move = ContainerSpace.of(slide, controller.activeBeat, id).toFrame(drawn)
                stageDragPreview.set(id, stageDragPreviewOffset(move.x.toDouble(), move.y.toDouble(), safeScale, density.density))
            }
        }
    }

    // What a node that draws less than its frame (a code card that hugs its code) covers of its
    // local box, from the top-left corner, in its own units.
    fun contentOf(n: NodeSpec): Size? = inspectionRegistry?.contentSizeOf(n.id)

    // The node's full layout box (its frame on the stage). A measured size is taken back out of
    // scaled ancestors placed from their frame, so the drawn bounds scale it once.
    fun chromeLayoutOf(n: NodeSpec): Rect? = DocumentElementArrangeOps.nodeChromeLayoutBounds(
        controller = controller,
        nodeId = n.id,
        stageBoundsProvider = { id -> inspectionRegistry?.nodes?.get(id)?.stageBounds },
    )

    // The node's layout bounds, for text baselines and the W × H readout. Without its own transform, a hugging node is clipped to what it draws
    // (in local space, then through scaled or turned ancestors), so the readout and the resize start
    // from the visible card. With a transform, the full frame is kept: the transform pivots about it,
    // and the drawn bounds below clip only the mapped corners.
    fun nodeStageBounds(n: NodeSpec): Rect? = chromeLayoutOf(n)?.let { layout ->
        if (NodeDrawTransform.hasTransform(n)) {
            layout
        } else {
            DocumentElementArrangeOps.contentLayoutBounds(
                controller = controller,
                nodeId = n.id,
                layout = layout,
                content = contentOf(n),
                stageBoundsProvider = { id -> inspectionRegistry?.nodes?.get(id)?.stageBounds },
            )
        }
    }

    // Where the node draws: its layout bounds through its `scale` about `origin`, `rotation` and `offset`,
    // clipped to what it draws when [clipToContent]. Smart guides snap to these, never to the widened
    // hit rect below. Resize mapping turns the clip off, so its layout-to-drawn map stays linear.
    fun nodeDrawnBounds(n: NodeSpec, layoutOverride: Rect? = null, clipToContent: Boolean = true): Rect? =
        DocumentElementArrangeOps.nodeDrawnStageBounds(
            controller = controller,
            nodeId = n.id,
            stageBoundsProvider = { id -> inspectionRegistry?.nodes?.get(id)?.stageBounds },
            layoutOverride = layoutOverride ?: chromeLayoutOf(n),
            content = if (clipToContent) contentOf(n) else null,
        )

    // Stage units to window pixels, for sizes that must not shrink with the stage (hit slack, snapping).
    fun windowPxPerStageUnit(): Float = latestSafeScale * chromeScale.windowPxPerOverlayPx

    // Selection chrome and hit testing: at least 16 window px per side around its middle, so tiny nodes stay grabbable.
    fun nodeStageRect(n: NodeSpec, scale: Float = windowPxPerStageUnit()): Rect? {
        val bounds = nodeDrawnBounds(n) ?: return null
        val growX = (LEAST_CHROME_PX / scale - bounds.width).coerceAtLeast(0f) / 2f
        val growY = (LEAST_CHROME_PX / scale - bounds.height).coerceAtLeast(0f) / 2f
        return Rect(bounds.left - growX, bounds.top - growY, bounds.right + growX, bounds.bottom + growY)
    }

    // The turned frame of a node that draws turned (null when it draws level), for [layoutOverride] or its own layout.
    // A node that draws less than its frame (a code card that hugs its code) keeps its axis-aligned chrome.
    fun nodeTurnedQuad(n: NodeSpec, layoutOverride: Rect? = null): StageQuad? = if (contentOf(n) != null) {
        null
    } else {
        DocumentElementArrangeOps.nodeDrawnStageQuad(
            controller = controller,
            nodeId = n.id,
            stageBoundsProvider = { id -> inspectionRegistry?.nodes?.get(id)?.stageBounds },
            layoutOverride = layoutOverride ?: chromeLayoutOf(n),
        )
    }

    smartGuides.spaceProvider = { moving, resizing ->
        buildStageSmartGuideSpace(
            controller = controller,
            nodes = latestResolvedNodes,
            nodeRect = { nodeDrawnBounds(it) },
            layoutRect = { nodeStageBounds(it) },
            // Live: the alpha in the record is from the last time the node was placed, which can be the start of its fade.
            alphaOf = { id -> inspectionRegistry?.takeIf { id in it.nodes }?.effectiveAlphaOf(id) },
            movingIds = moving,
            stageWidth = latestStageWidth,
            stageHeight = latestStageHeight,
            resizing = resizing,
        )
    }
    smartGuides.baselinesProvider = { id ->
        latestResolvedNodes.firstOrNull { it.id == id }?.let { n ->
            val layout = nodeStageBounds(n) ?: return@let null
            val drawn = nodeDrawnBounds(n) ?: layout
            // Measured from the top of the drawn bounds, which is what the drag moves.
            stageTextBaselines(controller, n, layout)?.let { BaselineOffsets(it.first - drawn.top, it.last - drawn.top) }
        }
    }

    // Esc or an undo can cancel a move while the button is down: its guides go away with it.
    LaunchedEffect(controller, smartGuides) {
        snapshotFlow { controller.dragPreviewNodeId == null }.collect { noMove -> if (noMove) smartGuides.clear() }
    }

    fun buildSnapSnapshots(nodes: List<NodeSpec>): List<StageNodeSnapshot> {
        // The marquee picks what it touches on screen: each node's drawn bounds.
        val inspected = inspectionRegistry?.nodes?.values
            ?.map { it.copy(stageBounds = inspectionRegistry.liveDrawnStageBoundsOf(it.elementId) ?: it.drawnStageBounds) }
            .orEmpty()
        if (inspected.isNotEmpty()) return inspected
        return nodes.mapNotNull { n ->
            val r = nodeStageRect(n) ?: return@mapNotNull null
            StageNodeSnapshot(
                elementId = n.id,
                kind = n.kind?.name ?: "Node",
                label = n.id,
                sceneIndex = 0,
                beatIndex = controller.activeBeat,
                stageBounds = r,
                effectiveAlpha = n.opacity.toFloat().coerceIn(0f, 1f),
                parentElementId = null,
            )
        }
    }

    // The box of a connector is its whole container, so it is picked where its line draws. Every other node passes.
    fun connectorTouches(n: NodeSpec, area: Rect): Boolean = n.connector == null || inspectionRegistry?.drawnLineOf(n.id)?.touches(area) == true

    fun pressTakes(n: NodeSpec, stagePt: Offset): Boolean = connectorTouches(n, Rect(center = stagePt, radius = 8f / windowPxPerStageUnit()))

    fun hitTestNonInteractiveNodeAt(stagePt: Offset, nodes: List<NodeSpec>): NodeSpec? {
        // Never steal pointer events from `interactive = "pointer"` or `"both"` specimen subtrees.
        for (n in nodes) {
            if (n.interactive != null && n.interactive != "keyboard") {
                val r = nodeStageRect(n)
                if (r != null && r.contains(stagePt)) return null
            }
        }
        return nodes
            .withIndex()
            .mapNotNull { (idx, n) ->
                if (n.interactive != null) return@mapNotNull null
                val quad = nodeTurnedQuad(n)
                val r = quad?.atLeast(LEAST_CHROME_PX / windowPxPerStageUnit())?.bounds ?: nodeStageRect(n) ?: return@mapNotNull null
                if (!r.contains(stagePt)) return@mapNotNull null
                // A turned node takes the pointer inside its turned frame (8 px of slack), not in the corners of its bounds.
                if (quad?.contains(stagePt, marginStage = 8f / windowPxPerStageUnit()) == false) return@mapNotNull null
                if (!pressTakes(n, stagePt)) return@mapNotNull null
                Triple(n, r.width * r.height, idx)
            }
            .minWithOrNull(compareBy<Triple<NodeSpec, Float, Int>> { it.second }.thenByDescending { it.third })
            ?.first
    }

    // A live specimen region (`stageHitRegion`) gets the press only once its node is selected (see
    // [liveRegionKeepsClick]). Alt+click still selects the container of a live region.
    fun stageHitAt(stagePt: Offset, nodes: List<NodeSpec>): NodeSpec? {
        val hitNode = hitTestNonInteractiveNodeAt(stagePt, nodes)
        if (interactiveRegistry?.hitTestEntry(stagePt) == null) return hitNode
        return hitNode?.takeIf { !liveRegionKeepsClick(it.id, controller.selectedNodeIds) }
    }

    CiacolaContextMenuArea(
        enabled = controller.inlineEditingNodeId == null && !inlineEditBlockedProvider(),
        entries = {
            val hitId = lastContextMenuHitNodeId
            if (hitId != null) {
                val targetIds = if (hitId in controller.selectedNodeIds) {
                    controller.selectedNodeIds
                } else {
                    setOf(hitId)
                }
                DocumentElementArrangeOps.buildNodeContextMenuEntries(
                    controller = controller,
                    targetNodeIds = targetIds,
                    pasteTargetPoint = lastContextMenuStagePt,
                    // The element under the pointer shows, also while it leaves on a build that no longer has it.
                    editedNodeIds = DocumentElementArrangeOps.presentTargetIds(controller).toSet() + hitId,
                )
            } else {
                DocumentElementArrangeOps.buildCanvasContextMenuEntries(
                    controller = controller,
                    stagePoint = lastContextMenuStagePt,
                )
            }
        },
    ) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { overlaySizePx = it }
            .onFocusChanged { stageHasFocus = it.hasFocus }
            // Focused text fields and keyboard-captured specimens keep their arrows and `⌘A`.
            .elementStageBindings(
                controller = controller,
                enabled = ownsStageKeys && textInputTracker?.hasFocusedTextInput != true && !keyboardCapturedProvider(),
                stageFocused = stageHasFocus,
                allowInlineEnter = !inlineEditBlockedProvider(),
            )
            .pointerInput(controller, interactiveRegistry, inspectionRegistry) {
                // Record right-click target and auto-select unselected targets without consuming the press.
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press &&
                            event.buttons.isSecondaryPressed &&
                            controller.inlineEditingNodeId == null
                        ) {
                            val pos = event.changes.firstOrNull()?.position ?: continue
                            val scale = latestSafeScale
                            val stagePt = Offset(pos.x / scale, pos.y / scale)
                            val hitNode = stageHitAt(stagePt, latestResolvedNodes)
                            lastContextMenuStagePt = stagePt
                            lastContextMenuHitNodeId = hitNode?.id
                            if (hitNode != null && hitNode.id !in controller.selectedNodeIds) {
                                controller.selectNode(hitNode.id)
                            }
                        }
                    }
                }
            }
            .pointerInput(controller, interactiveRegistry, inspectionRegistry) {
                // Alt+Click selects the container of a live interactive specimen.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!currentEvent.keyboardModifiers.isAltPressed || controller.inlineEditingNodeId != null) {
                        return@awaitEachGesture
                    }
                    down.consume()
                    val scale = latestSafeScale
                    val stagePt = Offset(down.position.x / scale, down.position.y / scale)
                    val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                    if (up != null) {
                        up.consume()
                        val interactiveHit = interactiveRegistry?.hitTestEntry(stagePt)
                        val targetId = interactiveHit?.parentElementId ?: latestResolvedNodes
                            .mapNotNull { n -> nodeStageRect(n)?.takeIf { it.contains(stagePt) && pressTakes(n, stagePt) }?.let { n.id to (it.width * it.height) } }
                            .minByOrNull { it.second }
                            ?.first
                        if (targetId != null) controller.selectNode(targetId)
                    }
                }
            }
            .pointerInput(controller, interactiveRegistry, inspectionRegistry) {
                var lastTapNodeId: String? = null
                var lastTapUptimeMs = -1L
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                    if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
                    if (controller.resizePreviewNodeId != null) return@awaitEachGesture
                    // The in-place editor consumes presses on its own text. Any other press ends the
                    // session with its text kept, then selects as usual.
                    if (controller.inlineEditingNodeId != null) controller.saveInlineTextEdit()
                    val mods = currentEvent.keyboardModifiers
                    // The primary modifier (⌘ on macOS, Ctrl elsewhere) adds to the selection like Shift.
                    // Any other Ctrl or ⌘ press (for example ⌃-click on macOS) stays a context gesture.
                    val primary = DocumentElementArrangeOps.isPrimaryCommandDown(mods.isCtrlPressed, mods.isMetaPressed)
                    if (!primary && (mods.isCtrlPressed || mods.isMetaPressed)) return@awaitEachGesture
                    val shift = mods.isShiftPressed || primary
                    val scale = latestSafeScale
                    val nodes = latestResolvedNodes
                    val stagePt = Offset(down.position.x / scale, down.position.y / scale)
                    val liveRegion = interactiveRegistry?.hitTestEntry(stagePt)
                    val hitNode = hitTestNonInteractiveNodeAt(stagePt, nodes)
                    if (liveRegion != null && hitNode == null) return@awaitEachGesture
                    // A selected live specimen sees the press first. If it takes the gesture (consumes
                    // it), the stage lets go; if it ignores it, the node moves like any other.
                    val specimenFirst = liveRegion != null && liveRegionKeepsClick(hitNode?.id, controller.selectedNodeIds)
                    val pointerId = down.id
                    val slop = viewConfiguration.touchSlop

                    if (hitNode == null) {
                        // Empty canvas: rubber-band marquee (or click to clear the selection).
                        var dragging = false
                        var upSeen = false
                        var marquee: StageMarquee? = null
                        try {
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    upSeen = true
                                    if (dragging) change.consume()
                                    break
                                }
                                val cur = Offset(change.position.x / latestSafeScale, change.position.y / latestSafeScale)
                                if (!dragging && hypot((cur.x - stagePt.x) * latestSafeScale, (cur.y - stagePt.y) * latestSafeScale) > slop) {
                                    dragging = true
                                    marquee = StageMarquees.begin()
                                }
                                if (dragging) {
                                    change.consume()
                                    marqueeStage = Rect(
                                        minOf(stagePt.x, cur.x), minOf(stagePt.y, cur.y),
                                        maxOf(stagePt.x, cur.x), maxOf(stagePt.y, cur.y),
                                    )
                                }
                            }
                            // Esc cancelled it: the selection stays as it was.
                            val rect = marqueeStage.takeIf { marquee?.cancelled != true }
                            if (dragging && upSeen && rect != null) {
                                val picked = filterMarqueePicks(
                                    picked = StageSelectionModel.resolveMarquee(rect, buildSnapSnapshots(latestResolvedNodes)),
                                    topLevelIds = latestTopLevelIds,
                                    presentIds = latestResolvedNodes.mapTo(HashSet()) { it.id },
                                ).filter { id -> latestResolvedNodes.firstOrNull { it.id == id }?.let { connectorTouches(it, rect) } != false }
                                val next = if (shift) LinkedHashSet(controller.selectedNodeIds + picked) else LinkedHashSet(picked)
                                controller.selectNodes(next, primaryId = picked.firstOrNull() ?: controller.selectedNodeId)
                            } else if (!dragging && upSeen && !shift && controller.selectedNodeIds.isNotEmpty()) {
                                controller.selectNode(null)
                            }
                        } finally {
                            marquee?.let { StageMarquees.end(it) }
                            marqueeStage = null
                        }
                        return@awaitEachGesture
                    }

                    if (!specimenFirst) down.consume()
                    var dragging = false
                    var dragChecked = false
                    var rawStageDx = 0f
                    var rawStageDy = 0f
                    var snappedStageDx = 0.0
                    var snappedStageDy = 0.0
                    var upUptimeMs: Long? = null
                    var dragStartBounds: Rect? = null
                    var movingSet: Set<String> = emptySet()
                    var guideSpace: SmartGuideSpace? = null
                    var movingBaselines: BaselineOffsets? = null

                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (specimenFirst && !dragging && change.isConsumed) break
                            if (!change.pressed) {
                                change.consume()
                                upUptimeMs = change.uptimeMillis
                                break
                            }
                            // Cancelled with the button still down: the rest of the drag moves nothing and shows no guides.
                            if (dragging && controller.dragPreviewNodeId == null) {
                                change.consume()
                                continue
                            }
                            val delta = change.positionChange()
                            if (delta != Offset.Zero) {
                                val curScale = latestSafeScale
                                rawStageDx += delta.x / curScale
                                rawStageDy += delta.y / curScale
                                if (!dragChecked && hypot(rawStageDx * curScale, rawStageDy * curScale) > slop) {
                                    dragChecked = true
                                    val dragId = stageDragNodeId(controller, hitNode, nodes)
                                    val candidateMoving = if (dragId in controller.selectedNodeIds && controller.selectedNodeIds.size > 1) {
                                        controller.selectedNodeIds
                                    } else {
                                        setOf(dragId)
                                    }
                                    if (candidateMoving.any { !DocumentElementArrangeOps.isFlowChild(controller, it) }) {
                                        if (dragId !in controller.selectedNodeIds) controller.selectNode(dragId, additive = shift)
                                        controller.beginMultiDrag(dragId)
                                        movingSet = controller.dragPreviewNodeIds
                                        if (movingSet.isNotEmpty()) {
                                            dragging = true
                                            dragStartBounds = StageArrangeMath.unionBounds(
                                                latestResolvedNodes.filter { it.id in movingSet && DocumentElementArrangeOps.hasOwnBox(it) }.mapNotNull { nodeDrawnBounds(it) },
                                            )
                                            guideSpace = smartGuides.moveSpace(movingSet)
                                            movingBaselines = movingSet.singleOrNull()?.let { smartGuides.baselinesProvider(it) }
                                        }
                                    }
                                }
                                if (dragging) {
                                    change.consume()
                                    // Guides snap the selection's combined bounds; holding ⌘ / Ctrl turns snapping off.
                                    val snapResult = StageSmartGuideEngine.move(
                                        space = guideSpace ?: smartGuides.moveSpace(movingSet),
                                        startBounds = dragStartBounds ?: nodeDrawnBounds(hitNode) ?: Rect.Zero,
                                        rawDelta = Offset(rawStageDx, rawStageDy),
                                        viewportScale = curScale * chromeScale.windowPxPerOverlayPx,
                                        snapDisabled = isSmartGuideSnapSuppressed(event.keyboardModifiers),
                                        axisLock = event.keyboardModifiers.isShiftPressed,
                                        baselines = movingBaselines,
                                    )
                                    snappedStageDx = snapResult.delta.x.toDouble()
                                    snappedStageDy = snapResult.delta.y.toDouble()
                                    smartGuides.guides = snapResult.guides
                                    controller.updateMultiDrag(snappedStageDx, snappedStageDy)
                                }
                            }
                        }

                        smartGuides.clear()
                        if (dragging) {
                            if (upUptimeMs != null) {
                                controller.commitMultiDrag(snappedStageDx, snappedStageDy)
                            } else {
                                controller.cancelStageDragPreview()
                            }
                        } else if (upUptimeMs != null) {
                            val isDoubleTap = lastTapNodeId == hitNode.id &&
                                lastTapUptimeMs >= 0L &&
                                (upUptimeMs - lastTapUptimeMs) <= viewConfiguration.doubleTapTimeoutMillis
                            if (isDoubleTap) {
                                lastTapNodeId = null
                                lastTapUptimeMs = -1L
                            } else {
                                lastTapNodeId = hitNode.id
                                lastTapUptimeMs = upUptimeMs
                            }
                            val textId = if (isDoubleTap) stageTextOf(hitNode, nodes)?.id else null
                            when {
                                shift -> controller.selectNode(hitNode.id, additive = true)
                                textId != null -> {
                                    inPlaceEditStart = InPlaceEditStart(textId, down.position)
                                    if (!controller.startInlineTextEdit(textId) && controller.store.isReadOnly) {
                                        controller.selectNode(textId)
                                        textToolbar.readOnlyNoticeFor = textId
                                    }
                                }
                                else -> controller.selectNode(hitNode.id)
                            }
                        }
                    } finally {
                        if (dragging && upUptimeMs == null) {
                            smartGuides.clear()
                            controller.cancelStageDragPreview()
                        }
                    }
                }
            }
            .testTag("ciacola-doc-stage-direct-edit"),
    ) {
        stage()

        StageWindowChrome(chromeScale) {
            CompositionLocalProvider(LocalStageSmartGuides provides smartGuides) {
                StageSelectionChrome(
                    controller = controller,
                    slide = slide,
                    resolvedNodes = resolvedNodes,
                    safeScale = chromePxScale,
                    overlaySizePx = chromeSizePx,
                    nodeRect = { nodeStageRect(it, chromePxScale) },
                    layoutRect = { nodeStageBounds(it) },
                    drawnFrame = { nodeDrawnBounds(it) },
                    drawnRect = { n, layout -> nodeDrawnBounds(n, layout) },
                    transformedRect = { n, layout -> nodeDrawnBounds(n, layout, clipToContent = false) },
                    turnedQuad = { n, layout -> nodeTurnedQuad(n, layout) },
                )
            }

            StageSmartGuidesLayer(
                guides = smartGuides.guides,
                stageScale = chromePxScale,
                guideColor = smartGuideColor(),
                // A halo in the slide's own colour lifts the guide off busy content without washing it out.
                halo = LocalDeckTheme.current.colors.background.copy(alpha = 0.45f),
            )

            marqueeStage?.takeIf { StageMarquees.isDragging }?.let { m -> MarqueeRect(m, chromePxScale) }
        }

        val editingNodeId = controller.inlineEditingNodeId
        if (editingNodeId != null) {
            val targetNode = resolvedNodes.firstOrNull { it.id == editingNodeId }
            val targetStage = targetNode?.let { nodeStageRect(it, safeScale) }
                ?: inspectionRegistry?.nodes?.get(editingNodeId)?.stageBounds
                ?: Rect(40f, 40f, 280f, 104f)
            DocumentStageInPlaceTextEditor(
                controller = controller,
                editingNodeId = editingNodeId,
                registry = inspectionRegistry,
                fallbackBoundsPx = targetStage.scaled(safeScale),
                start = inPlaceEditStart,
                onRestoreStageFocus = { latestRestoreStageFocus?.invoke() },
                onBlurSave = { blurEndedEdit = true },
                toolbar = textToolbar,
            )
        }

        StageWindowChrome(chromeScale) {
            val nodeBoundsPx: (String) -> Rect? = { id -> resolvedNodes.firstOrNull { it.id == id }?.let { nodeStageRect(it, chromePxScale) }?.scaled(chromePxScale) }
            StageTextFormatToolbar(
                state = textToolbar,
                stageSize = chromeSizePx,
                enabled = !editBlocked && marqueeStage == null,
                nodeBoundsPx = nodeBoundsPx,
                onRestoreStageFocus = { latestRestoreStageFocus?.invoke() },
                onBlurSave = { blurEndedEdit = true },
                editorPxScale = windowScale,
            )
            StageReadOnlyNotice(textToolbar, stageSize = chromeSizePx, nodeBoundsPx = nodeBoundsPx)
            StagePasteNotice(controller, Modifier.align(Alignment.TopCenter).padding(12.dp))

            if (controller.remapNotices.isNotEmpty()) {
                val warning = JewelTheme.globalColors.outlines.warning
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(JewelTheme.globalColors.panelBackground)
                        .border(1.dp, warning, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("ciacola-stage-remap-toast"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = remapToastText(controller.remapNotices),
                        style = inspectorBodyStyle(),
                    )
                    OutlinedButton(
                        onClick = { controller.dismissRemapNotices() },
                        modifier = Modifier.testTag("ciacola-stage-remap-toast-dismiss"),
                    ) { Text("OK", style = inspectorBodyStyle()) }
                }
            }
        }
    }
    }
}

/**
 * Whether [node] takes stage hit testing and selection chrome: it is not in [offStageIds] (the
 * registry's timeline says it has not entered yet, or has exited). A node the registry has no timeline
 * state for falls back to its presence on [activeBeat].
 */
internal fun stageNodeIsInteractive(
    node: NodeSpec,
    activeBeat: Int,
    registry: StageInspectionRegistry?,
    offStageIds: Set<String>,
): Boolean = when {
    node.id in offStageIds -> false
    registry != null && registry.hasOnStageState(node.id) -> true
    else -> JsonMergePatch.isNodePresentAtBeat(node, activeBeat)
}

/**
 * Marquee candidates limited to top-level nodes PRESENT on the current build (like `⌘A`), so an
 * absent / invisible node can never be rubber-band selected and moved.
 */
internal fun filterMarqueePicks(picked: List<String>, topLevelIds: Set<String>, presentIds: Set<String>): List<String> =
    picked.filter { it in topLevelIds && it in presentIds }

/** Converts a stage-unit drag delta into the `StageDragPreview` dp offset at [stageScale]. */
internal fun stageDragPreviewOffset(dxStage: Double, dyStage: Double, stageScale: Float, density: Float): DpOffset =
    DpOffset(
        x = (dxStage.toFloat() * stageScale / density).dp,
        y = (dyStage.toFloat() * stageScale / density).dp,
    )

/** Test-tag key of the union resize handles (`ciacola-stage-resize-handle-selection-NW`, …). */
internal const val MULTI_SELECTION_HANDLE_KEY = "selection"

/** The least width and height of the clickable area and of the outline of an element, in window pixels. */
private const val LEAST_CHROME_PX = 16f

internal fun Rect.scaled(scale: Float): Rect = Rect(left * scale, top * scale, right * scale, bottom * scale)

@Composable
private fun MarqueeRect(marqueeStage: Rect, scale: Float) {
    val accent = inspectorAccent()
    Canvas(Modifier.fillMaxSize().testTag("ciacola-doc-stage-marquee")) {
        val r = marqueeStage.scaled(scale)
        drawRect(accent.copy(alpha = 0.10f), topLeft = r.topLeft, size = r.size)
        drawRect(accent.copy(alpha = 0.9f), topLeft = r.topLeft, size = r.size, style = Stroke(width = 1.dp.toPx()))
    }
}

/**
 * Selection outlines (1.5dp accent with a halo, clipped to the slide), the unified multi-selection bounding box, resize
 * handles for a single selection, and the dimension pill while dragging or resizing.
 */
@Composable
private fun StageSelectionChrome(
    controller: DocumentElementInspectorController,
    /** The active slide without build timing ([DocumentElementInspectorController.chromeSlide]): read its structure only. */
    slide: SlideSpec?,
    resolvedNodes: List<NodeSpec>,
    safeScale: Float,
    overlaySizePx: IntSize,
    nodeRect: (NodeSpec) -> Rect?,
    layoutRect: (NodeSpec) -> Rect?,
    /** Where a node draws, without the least size that [nodeRect] gives a thin node. */
    drawnFrame: (NodeSpec) -> Rect?,
    drawnRect: (NodeSpec, Rect) -> Rect?,
    /** [drawnRect] without the content clip: the linear layout-to-drawn map the handle drag inverts. `null` is the node's own layout. */
    transformedRect: (NodeSpec, Rect?) -> Rect?,
    /** The turned frame a node draws at for a layout rect, or `null` when it draws level. */
    turnedQuad: (NodeSpec, Rect) -> StageQuad? = { _, _ -> null },
) {
    val density = LocalDensity.current
    val accent = inspectorAccent()
    val halo = selectionHaloFor(LocalDeckTheme.current.colors.background)
    val selectedIds = controller.selectedNodeIds
    val movingIds = controller.dragPreviewNodeIds
    val dx = controller.dragPreviewDeltaX.toFloat()
    val dy = controller.dragPreviewDeltaY.toFloat()
    // A ⌘-drag on a handle rotates; the handles report the angle here for the readout.
    val rotateState = remember { StageRotateState() }

    val inspectionRegistry = LocalStageInspectionRegistry.current

    // Drawn rects place the outline, handles and hit boxes; layout rects (the authored frame) feed
    // the W × H readout and the resize math. Each is (drawn, layout), or `null` before the node is placed.
    fun chromeRectsOf(node: NodeSpec): Pair<Rect, Rect>? {
        val ops = DocumentElementArrangeOps
        var r = nodeRect(node) ?: return null
        var layout = layoutRect(node) ?: r
        if (node.id == controller.resizePreviewNodeId) {
            controller.resizePreviewFrame?.let { f ->
                // A node its container still places is where the stage measures it, not where the resize started.
                val placed = slide?.let { ops.findAncestorChain(it.nodes, node.id) }?.let { ops.isPlacedFromFrame(node, it) } ?: true
                val x = (f.x?.takeIf { placed } ?: layout.left.toDouble()).toFloat()
                val y = (f.y?.takeIf { placed } ?: layout.top.toDouble()).toFloat()
                layout = Rect(x, y, x + (f.w ?: layout.width.toDouble()).toFloat(), y + (f.h ?: layout.height.toDouble()).toFloat())
                r = drawnRect(node, layout) ?: layout
            }
        }
        if (DocumentElementArrangeOps.hasSelfOrAncestorIn(slide, node.id, controller.dragPreviewNodeIds)) {
            val moveX = controller.dragPreviewDeltaX.toFloat()
            val moveY = controller.dragPreviewDeltaY.toFloat()
            r = r.translate(moveX, moveY)
            layout = layout.translate(controller.layoutMoveOf(node.id, Offset(moveX, moveY)))
        }
        return r to layout
    }

    // Every node's rects are read only when the selection or a readout needs them. A read of one
    // node's bounds observes them all, so a stage with nothing selected does not recompose this
    // chrome when a scrub or playback moves the nodes.
    val allRects by lazy {
        val drawn = LinkedHashMap<String, Rect>()
        val layouts = LinkedHashMap<String, Rect>()
        for (node in resolvedNodes) {
            val (r, layout) = chromeRectsOf(node) ?: continue
            drawn[node.id] = r
            layouts[node.id] = layout
        }
        drawn to layouts
    }
    val displayRects: Map<String, Rect> by lazy { allRects.first }
    val layoutRects: Map<String, Rect> by lazy { allRects.second }

    // Per-node hit/test boxes (no chrome) keep stable test tags for automation.
    StageNodeTestBoxes(
        nodes = resolvedNodes,
        selectedIds = selectedIds,
        scale = safeScale,
        chromeRect = { node -> chromeRectsOf(node)?.first },
    )

    // A single selected node that draws turned shows a turned frame with turned handles, as in Keynote.
    val single = selectedIds.singleOrNull()
    val singleRect = single?.let { displayRects[it] }
    val singleNode = single?.let { id -> resolvedNodes.firstOrNull { it.id == id } }
    val singleTurned = if (singleNode != null && singleRect != null) {
        layoutRects[singleNode.id]?.let { layout ->
            turnedQuad(singleNode, layout)?.let { quad -> StageTurnedFrame(quad.atLeast(LEAST_CHROME_PX / safeScale), layout) { r -> turnedQuad(singleNode, r) } }
        }
    } else {
        null
    }
    val selectedStageRects = selectedIds.mapNotNull { id -> displayRects[id]?.let { id to it } }.toMap()
    val selectedRects = selectedStageRects.values.map { it.scaled(safeScale) }
    // The frame of several elements goes around those with a box of their own, and only those resize and turn with it.
    val boxIds = resolvedNodes.filter(DocumentElementArrangeOps::hasOwnBox).mapTo(HashSet()) { it.id }
    fun unionOf(ids: Collection<String>, rects: Map<String, Rect>): Rect? =
        StageArrangeMath.unionBounds(ids.filter { it in boxIds }.mapNotNull { rects[it] }) ?: StageArrangeMath.unionBounds(ids.mapNotNull { rects[it] })
    val unionStage = if (selectedStageRects.size > 1) unionOf(selectedStageRects.keys, displayRects) else null
    val resizableIds = selectedStageRects.keys.filter { it in boxIds }
    val union = unionStage?.scaled(safeScale)
    if (selectedRects.isNotEmpty() && controller.inlineEditingNodeId == null) {
        val selectedAncestors = selectedStageRects.keys.associateWith { stageAncestorIdsOf(slide?.nodes.orEmpty(), it) }
        // Derived and read in the draw scope: the outline redraws only when the selection crosses the
        // "not visible now" line, without recomposing and without redrawing on every alpha change.
        val notVisibleNowState = remember(inspectionRegistry, selectedAncestors) {
            derivedStateOf {
                inspectionRegistry != null && selectedAncestors.all { (id, ancestors) ->
                    stageOutlineStyleFor(inspectionRegistry.visibleAlphaOf(id, ancestors)) == StageOutlineStyle.NotVisibleNow
                }
            }
        }
        // Clipped to the slide: the outline never spills onto the pasteboard (#206).
        Canvas(Modifier.fillMaxSize().clipToBounds().testTag("ciacola-doc-stage-selection-outline")) {
            val stroke = 1.5.dp.toPx()
            val notVisibleNow = notVisibleNowState.value
            // Multi-selection: ONE union frame (no per-node outlines competing with it).
            val turnedPx = singleTurned?.quad?.takeIf { union == null }?.scaled(safeScale)
            val outline = union ?: turnedPx?.let { q ->
                Rect(Offset(q.center.x - q.width / 2f, q.center.y - q.height / 2f), Size(q.width, q.height))
            } ?: selectedRects.first()
            // A turned frame is its level rect drawn turned about its centre.
            rotate(degrees = turnedPx?.angleDegrees?.toFloat() ?: 0f, pivot = outline.center) {
                if (notVisibleNow) {
                    drawNotVisibleNowOutline(outline, accent, halo, stroke)
                } else {
                    drawHaloOutline(outline, accent, halo, stroke)
                }
            }
        }
        if (union != null) {
            Box(
                Modifier
                    .offset { IntOffset(union.left.roundToInt(), union.top.roundToInt()) }
                    .size(with(density) { union.width.toDp() }, with(density) { union.height.toDp() })
                    .testTag("ciacola-doc-stage-multi-selection-bounds"),
            )
        }
    }
    if (unionStage != null && resizableIds.size > 1 && controller.inlineEditingNodeId == null && movingIds.isEmpty()) {
        // Eight outside handles on the union frame resize the whole selection proportionally.
        StageSelectionHandlesOverlay(
            nodeId = MULTI_SELECTION_HANDLE_KEY,
            frameX = unionStage.left.toDouble(),
            frameY = unionStage.top.toDouble(),
            frameW = unionStage.width.toDouble(),
            frameH = unionStage.height.toDouble(),
            stageScale = safeScale,
            controller = controller,
            // The union frame is drawn bounds; the proportional resize maps each authored frame.
            groupStartRects = resizableIds.associateWith { layoutRects[it] ?: selectedStageRects.getValue(it) },
            rotateState = rotateState,
            // Without the least size of a thin element: a line at the edge would drift away from the side that stays put.
            drawnFrame = StageArrangeMath.unionBounds(resolvedNodes.filter { it.id in resizableIds }.mapNotNull(drawnFrame))
                ?.takeIf { it.width > 0f || it.height > 0f },
        )
    }

    // A connector and a mark follow other elements (`boxIds`): a frame of their own would only move their outline away.
    if (single != null && singleRect != null && single in boxIds && controller.inlineEditingNodeId != single) {
        StageSelectionHandlesOverlay(
            nodeId = single,
            frameX = singleRect.left.toDouble(),
            frameY = singleRect.top.toDouble(),
            frameW = singleRect.width.toDouble(),
            frameH = singleRect.height.toDouble(),
            stageScale = safeScale,
            controller = controller,
            // The handles sit on the drawn bounds; a drag maps back to the authored frame.
            drawnToLayout = resolvedNodes.firstOrNull { it.id == single }
                ?.takeIf { singleRect != layoutRects[single] }
                ?.let { node ->
                    val reference = layoutRects[single] ?: singleRect
                    { drawn: Rect -> NodeDrawTransform.layoutForDrawn({ transformedRect(node, it) ?: it }, reference, drawn) }
                },
            rotateState = rotateState,
            turnedFrame = singleTurned,
            drawnFrame = singleNode?.let(drawnFrame),
        )
        resolvedNodes.firstOrNull { it.id == single }?.let { LoupeAnchorHandle(controller, it, safeScale) { n -> transformedRect(n, null) } }
    }
    StageTextOverflowMarkers(
        selectedNodes = resolvedNodes.filter { it.id in selectedIds && it.id != controller.inlineEditingNodeId },
        measurer = controller.textHeightMeasurer,
        scale = safeScale,
        frameQuad = { n -> chromeRectsOf(n)?.let { (r, layout) -> turnedQuad(n, layout) ?: StageQuad(r.topLeft, Offset(r.width, 0f), Offset(0f, r.height)) } },
    )

    val isMoving = movingIds.isNotEmpty() && (dx != 0f || dy != 0f)
    val resizingIds = controller.resizePreviewNodeId?.let(::setOf) ?: controller.groupResizeIds
    val rotateReadout = rotateState.readout?.takeIf { rotateState.nodeIds.isNotEmpty() }
    if (isMoving || resizingIds.isNotEmpty() || rotateReadout != null) {
        val activeIds = when {
            rotateReadout != null -> rotateState.nodeIds
            isMoving -> movingIds
            else -> resizingIds
        }
        val activeStage = unionOf(activeIds, displayRects) ?: return
        // The readout shows the authored frame, not the scaled bounds it draws at.
        val activeLayout = unionOf(activeIds, layoutRects) ?: activeStage
        val text = when {
            rotateReadout != null -> rotateReadout
            isMoving -> "X ${formatHalfUnit(activeLayout.left.toDouble())}  Y ${formatHalfUnit(activeLayout.top.toDouble())}"
            else -> "${formatHalfUnit(activeLayout.width.toDouble())} × ${formatHalfUnit(activeLayout.height.toDouble())}"
        }
        StageDimensionPill(
            text = text,
            selectionPx = activeStage.scaled(safeScale),
            overlaySizePx = overlaySizePx,
            // The readout never covers the element being dragged: its frame or the text it renders,
            // which can reach past a short frame.
            obstaclesPx = displayRects.filterKeys { it !in activeIds }.values.map { it.scaled(safeScale) } +
                activeStage.scaled(safeScale) +
                activeIds.mapNotNull { controller.stageBoundsProvider?.invoke(it)?.scaled(safeScale) },
            // The angle shows beside the pointer while it turns, as in Keynote.
            pointerPx = rotateState.pointer?.takeIf { rotateReadout != null },
        )
    }
}

/**
 * Whether a press inside a live specimen region (`stageHitRegion`) goes to the specimen first. It
 * does when the element under the pointer is already selected, or when no element is under it.
 * Otherwise the press selects that element, as on any other element. Before this rule, every press in
 * a live region went to the specimen, so a specimen that marks its frame as a live region but handles
 * no pointer input could never be selected on the stage.
 */
internal fun liveRegionKeepsClick(hitNodeId: String?, selectedIds: Set<String>): Boolean =
    hitNodeId == null || hitNodeId in selectedIds

/** The stage toast after a text edit drops manual fragment delays: the fragments by their words, never their keys (#180). */
internal fun remapToastText(notices: List<ManualDelayRemapNotice>): String {
    val names = notices.joinToString(", ") { it.fragmentName }
    return if (notices.size == 1) "Removed the manual delay of $names." else "Removed ${notices.size} manual delays: $names."
}
