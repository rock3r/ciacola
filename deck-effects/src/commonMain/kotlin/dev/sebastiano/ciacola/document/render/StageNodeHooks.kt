package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.ApproachLayoutModifierNode
import androidx.compose.ui.layout.ApproachMeasureScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.resolveDrawnStageBounds
import dev.sebastiano.ciacola.effects.resolveStageBounds
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageParentElementId
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageElementMetadata
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot

internal val LocalIsGhostSubtree = compositionLocalOf { false }

/**
 * Keeps the inspection registry's records of one slide's nodes current when the slide moves to
 * another segment. A node whose composition does not change skips recomposition, so its own
 * [SideEffect] does not record it again; the slide calls [refreshAll] instead. [beatIndex] is the
 * slide's current beat, which every record carries.
 */
internal class StageNodeRecordRefresher {
    var beatIndex: Int = 0
    private val recorders = LinkedHashMap<Any, () -> Unit>()

    fun register(owner: Any, record: () -> Unit) {
        recorders[owner] = record
    }

    fun unregister(owner: Any) {
        recorders.remove(owner)
    }

    /** Records every registered node again, with what it shows now. */
    fun refreshAll() {
        for (record in recorders.values.toList()) record()
    }
}

/** The refresher for a slide at [beatIndex] while an inspection registry records it, else `null`. */
@Composable
internal fun rememberStageNodeRecordRefresher(slideId: String, beatIndex: Int): StageNodeRecordRefresher? {
    if (LocalStageInspectionRegistry.current == null) return null
    return remember(slideId) { StageNodeRecordRefresher() }.also { it.beatIndex = beatIndex }
}

/**
 * Registers a visible stage node (or active `Overlay` travelling node) in both
 * [LocalStageAnchorRegistry] and [LocalStageInspectionRegistry] using a per-mount [ownerToken]
 * and cleans up on exit. Ghost subtrees pass `enabled = false` so ghosts never collide with
 * connectors or Studio inspection.
 */
@Composable
internal fun rememberStageNodeHooksModifier(
    nodeId: String,
    node: NodeSpec,
    sceneIndex: Int,
    beatIndex: Int,
    effectiveAlphaProvider: () -> Float,
    enabled: Boolean,
    contentAlphaProvider: (() -> Float)? = null,
    nodeProvider: (() -> NodeSpec)? = null,
    /** On stage by the timeline at the playhead; `null` counts as always on stage. */
    onStageProvider: (() -> Boolean)? = null,
    /** Whether the node's children can be on stage; `null` follows [onStageProvider]. */
    contentOnStageProvider: (() -> Boolean)? = null,
    /** What the node draws in, when its renderer draws less than its layout box. */
    contentExtent: NodeContentExtent? = null,
    /** Re-records the node when its slide changes segment, and gives the beat it records. */
    recordRefresher: StageNodeRecordRefresher? = null,
    /** False when the node records its anchor elsewhere in its chain, with [rememberStageAnchorModifier]. */
    recordsAnchor: Boolean = true,
): Modifier {
    if (!enabled) return Modifier
    val ownerToken = remember(nodeId) { Any() }
    val anchorRegistry = LocalStageAnchorRegistry.current
    val inspectionRegistry = LocalStageInspectionRegistry.current
    val stageRootHolder = LocalStageRootCoordinates.current
    val parentElementId = LocalStageParentElementId.current?.takeIf { it != nodeId }
    val placedCoordsHolder = remember(nodeId) { object { var coords: LayoutCoordinates? = null } }
    // What the node draws: its layout bounds through its own layer transform (`scale` about `origin`, …).
    val drawnBoundsProvider: () -> Rect? = {
        resolveDrawnStageBounds(placedCoordsHolder.coords, stageRootHolder, nodeProvider?.invoke() ?: node, contentExtent?.size)
    }
    val contentSizeProvider: (() -> Size?)? = contentExtent?.let { extent -> { extent.size } }

    val isAnchorCandidate = recordsAnchor && node.kind != NodeKind.Connector
    if (anchorRegistry != null && isAnchorCandidate) {
        DisposableEffect(anchorRegistry, nodeId) {
            onDispose { anchorRegistry.remove(nodeId, ownerToken) }
        }
    }
    if (inspectionRegistry != null) {
        DisposableEffect(inspectionRegistry, nodeId) {
            onDispose { inspectionRegistry.remove(nodeId, ownerToken) }
        }
        val recordNow: () -> Unit = {
            val bounds = resolveStageBounds(placedCoordsHolder.coords, stageRootHolder)
            if (bounds != null) {
                inspectionRegistry.recordMetadata(
                    meta = StageElementMetadata(
                        elementId = nodeId,
                        supportsText = node.text != null,
                        supportsBoxStyle = node.stack != null || node.row != null || node.column != null || node.shape != null,
                        defaultText = node.text?.value?.plainText.orEmpty(),
                    ),
                    owner = ownerToken,
                )
                inspectionRegistry.record(
                    snapshot = StageNodeSnapshot(
                        elementId = nodeId,
                        kind = node.kind?.payloadKey ?: "node",
                        label = node.text?.value?.plainText?.lineSequence()?.firstOrNull()?.take(48)
                            ?: node.specimen?.ref
                            ?: node.id,
                        sceneIndex = sceneIndex,
                        beatIndex = recordRefresher?.beatIndex ?: beatIndex,
                        stageBounds = bounds,
                        resolvedText = node.text?.value?.plainText.orEmpty(),
                        effectiveAlpha = effectiveAlphaProvider(),
                        parentElementId = parentElementId,
                        drawnBounds = resolveDrawnStageBounds(placedCoordsHolder.coords, stageRootHolder, node, contentExtent?.size)?.takeIf { it != bounds },
                    ),
                    owner = ownerToken,
                    alphaProvider = effectiveAlphaProvider,
                    contentAlphaProvider = contentAlphaProvider,
                    coordinatesProvider = { placedCoordsHolder.coords },
                    stageRootProvider = { stageRootHolder?.coordinates },
                    drawnBoundsProvider = drawnBoundsProvider,
                    onStageProvider = onStageProvider,
                    contentOnStageProvider = contentOnStageProvider,
                    contentSizeProvider = contentSizeProvider,
                )
            }
        }
        val latestRecord = remember(nodeId) { arrayOfNulls<() -> Unit>(1) }
        SideEffect {
            latestRecord[0] = recordNow
            recordNow()
        }
        if (recordRefresher != null) {
            DisposableEffect(recordRefresher, ownerToken) {
                recordRefresher.register(ownerToken) { latestRecord[0]?.invoke() }
                onDispose { recordRefresher.unregister(ownerToken) }
            }
        }
    }

    if ((!isAnchorCandidate || anchorRegistry == null) && inspectionRegistry == null) return Modifier
    return Modifier.onPlaced { coords ->
        placedCoordsHolder.coords = coords
        if (isAnchorCandidate) {
            anchorRegistry?.record(nodeId, coords, ownerToken)
        }
        if (inspectionRegistry != null) {
            val bounds = resolveStageBounds(coords, stageRootHolder)
            if (bounds != null) {
                val activeNode = nodeProvider?.invoke() ?: node
                inspectionRegistry.recordMetadata(
                    meta = StageElementMetadata(
                        elementId = nodeId,
                        supportsText = activeNode.text != null,
                        supportsBoxStyle = activeNode.stack != null || activeNode.row != null || activeNode.column != null || activeNode.shape != null,
                        defaultText = activeNode.text?.value?.plainText.orEmpty(),
                    ),
                    owner = ownerToken,
                )
                inspectionRegistry.record(
                    snapshot = StageNodeSnapshot(
                        elementId = nodeId,
                        kind = activeNode.kind?.payloadKey ?: "node",
                        label = activeNode.text?.value?.plainText?.lineSequence()?.firstOrNull()?.take(48)
                            ?: activeNode.specimen?.ref
                            ?: activeNode.id,
                        sceneIndex = sceneIndex,
                        beatIndex = recordRefresher?.beatIndex ?: beatIndex,
                        stageBounds = bounds,
                        resolvedText = activeNode.text?.value?.plainText.orEmpty(),
                        effectiveAlpha = effectiveAlphaProvider(),
                        parentElementId = parentElementId,
                        drawnBounds = resolveDrawnStageBounds(coords, stageRootHolder, activeNode, contentExtent?.size)?.takeIf { it != bounds },
                    ),
                    owner = ownerToken,
                    alphaProvider = effectiveAlphaProvider,
                    contentAlphaProvider = contentAlphaProvider,
                    coordinatesProvider = { placedCoordsHolder.coords },
                    stageRootProvider = { stageRootHolder?.coordinates },
                    drawnBoundsProvider = drawnBoundsProvider,
                    onStageProvider = onStageProvider,
                    contentOnStageProvider = contentOnStageProvider,
                    contentSizeProvider = contentSizeProvider,
                )
            }
        }
    }
}

/**
 * The state that moves a node on the stage without placing it again: its own transform, and the
 * transforms and build effects of its containers. Connectors and loupes read it while they draw.
 * At rest it reads no clock.
 */
internal class NodeMotion(
    private val nodeId: String,
    private val evalProvider: () -> EvaluatedNodeFrame,
    private val dragPreview: StageDragPreview?,
    private val container: NodeMotion?,
    /** The node's evaluations, for what its builds do to its children. */
    val evalCache: NodeEvalCache? = null,
) {
    /**
     * False while the node plays only builds that leave its own transform alone: they move its ink,
     * not the place that connectors and loupes point at.
     */
    var ownTransformCanMove: Boolean by mutableStateOf(true)

    val read: () -> Unit = {
        if (ownTransformCanMove) evalProvider()
        dragPreview?.offsetFor(nodeId)
        container?.readWithEffects?.invoke()
    }

    /**
     * Like [read], with the node's own build effects too. A mark reads it: it sits on the text's ink,
     * which those effects move.
     */
    val readWithEffects: () -> Unit = {
        evalProvider()
        dragPreview?.offsetFor(nodeId)
        container?.readWithEffects?.invoke()
    }

    /** A way inside this node, as it is on the slide. */
    fun wayOnStage(x: Double, y: Double): Vec2 {
        val way = evalProvider().wayInParent(x, y)
        return container?.wayOnStage(way.x, way.y) ?: way
    }

    /** Where the children of this node are on the slide. */
    fun contentPlace(): ContainerPlace =
        (container?.contentPlace() ?: ContainerPlace.Slide).inside(evalProvider(), evalCache?.placedByFrame ?: true)
}

/**
 * Records the node for connectors and loupes in [LocalStageAnchorRegistry]. Put it after the node's
 * own graphics layer, so they point at the node where it is drawn.
 */
@Composable
internal fun rememberStageAnchorModifier(nodeId: String, kind: NodeKind?, motion: NodeMotion, enabled: Boolean): Modifier {
    val registry = LocalStageAnchorRegistry.current
    if (!enabled || registry == null || kind == NodeKind.Connector) return Modifier
    val owner = remember(nodeId) { Any() }
    DisposableEffect(registry, nodeId) {
        onDispose { registry.remove(nodeId, owner) }
    }
    return Modifier.onPlaced { registry.record(nodeId, it, owner, motion.read) }
}

/**
 * Invalidates an overlay travelling node's measurement and graphics layer synchronously whenever
 * `SceneA` or `SceneB` mutates an entry in [CrossSlideLookaheadGeometryStore] mid-`Cross(A, B)`,
 * preventing stale overlay geometry without introducing Compose snapshot-state recomposition loops.
 */
internal fun Modifier.trackLookaheadGeometry(
    store: CrossSlideLookaheadGeometryStore?,
): Modifier = if (store == null) this else this.then(TrackLookaheadGeometryElement(store))

private data class TrackLookaheadGeometryElement(
    val store: CrossSlideLookaheadGeometryStore,
) : ModifierNodeElement<TrackLookaheadGeometryNode>() {
    override fun create(): TrackLookaheadGeometryNode = TrackLookaheadGeometryNode(store)
    override fun update(node: TrackLookaheadGeometryNode) {
        node.updateStore(store)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "trackLookaheadGeometry"
    }
}

private class TrackLookaheadGeometryNode(
    private var store: CrossSlideLookaheadGeometryStore,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    private var unregister: (() -> Unit)? = null

    private fun register() {
        unregister?.invoke()
        unregister = store.registerOverlayInvalidator {
            if (isAttached) {
                invalidateMeasurement()
                invalidateDraw()
            }
        }
    }

    fun updateStore(next: CrossSlideLookaheadGeometryStore) {
        if (store !== next) {
            store = next
            if (isAttached) register()
        }
    }

    override fun onAttach() {
        register()
    }

    override fun onDetach() {
        unregister?.invoke()
        unregister = null
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
    }
}

/**
 * Synchronous `Lookahead` + `Approach` constraint applicator backed by
 * [CrossSlideLookaheadGeometryStore].
 *
 * Applies [resolveConstraints] in both `Approach` (`approachMeasure`) and steady-state `Lookahead`
 * (`measure`) once endpoint geometries are populated, while signaling
 * `isMeasurementApproachInProgress` whenever [CrossSlideLookaheadGeometryStore.version],
 * [progressKey], or `lookaheadSize` changes. This ensures zero 1-frame lag on Frame 0 or mid-`Cross`
 * layout mutations and zero infinite invalidations at steady state (`hasInvalidations() == false`).
 */
internal fun Modifier.approachSlideConstraints(
    store: CrossSlideLookaheadGeometryStore?,
    progressKey: Float,
    resolveConstraints: (Constraints) -> Constraints,
): Modifier = approachSlideConstraints(
    store = store,
    progressKeyProvider = { progressKey },
    resolveConstraints = resolveConstraints,
)

internal fun Modifier.approachSlideConstraints(
    store: CrossSlideLookaheadGeometryStore?,
    progressKeyProvider: () -> Float,
    resolveConstraints: (Constraints) -> Constraints,
): Modifier = this.then(ApproachSlideConstraintsElement(store, progressKeyProvider, resolveConstraints))

private data class ApproachSlideConstraintsElement(
    val store: CrossSlideLookaheadGeometryStore?,
    val progressKeyProvider: () -> Float,
    val resolveConstraints: (Constraints) -> Constraints,
) : ModifierNodeElement<ApproachSlideConstraintsNode>() {
    override fun create(): ApproachSlideConstraintsNode =
        ApproachSlideConstraintsNode(store, progressKeyProvider, resolveConstraints)

    override fun update(node: ApproachSlideConstraintsNode) {
        node.store = store
        node.progressKeyProvider = progressKeyProvider
        node.resolveConstraints = resolveConstraints
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "approachSlideConstraints"
    }
}

private class ApproachSlideConstraintsNode(
    var store: CrossSlideLookaheadGeometryStore?,
    var progressKeyProvider: () -> Float,
    var resolveConstraints: (Constraints) -> Constraints,
) : Modifier.Node(), ApproachLayoutModifierNode {
    private var appliedVersion: Long = Long.MIN_VALUE
    private var appliedProgress: Float = Float.NaN
    private var appliedWidth: Int = -1
    private var appliedHeight: Int = -1

    override fun isMeasurementApproachInProgress(lookaheadSize: IntSize): Boolean {
        val ver = store?.version ?: -1L
        val curProgress = progressKeyProvider()
        return ver != appliedVersion ||
            curProgress != appliedProgress ||
            lookaheadSize.width != appliedWidth ||
            lookaheadSize.height != appliedHeight
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val resolved = resolveConstraints(constraints)
        val placeable = measurable.measure(resolved)
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }

    override fun ApproachMeasureScope.approachMeasure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val curProgress = progressKeyProvider()
        val resolved = resolveConstraints(constraints)
        val placeable = measurable.measure(resolved)
        appliedVersion = store?.version ?: -1L
        appliedProgress = curProgress
        appliedWidth = placeable.width
        appliedHeight = placeable.height
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }
}
