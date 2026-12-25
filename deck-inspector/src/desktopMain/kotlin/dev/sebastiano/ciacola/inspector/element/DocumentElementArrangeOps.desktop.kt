package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.review.ReviewAgentRequester
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import kotlin.math.abs
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

data class StageHostCallbacks(
    val onAddAnimation: ((String) -> Unit)? = null,
    val onInsertSlide: (() -> Unit)? = null,
    /** The slide operations for the presented slide (insert, duplicate, skip, move, delete…); replaces [onInsertSlide]'s row. */
    val slideMenuEntries: (() -> List<CiacolaContextMenuEntry>)? = null,
    val onPickImageAsset: (() -> String?)? = null,
    val onInsertImage: ((Offset?) -> Unit)? = null,
    /** Opens the review request composer at an element ("Ask Agent…"); null hides the menu row. */
    val onAskAgent: ReviewAgentRequester? = null,
    /**
     * Gives the keyboard to the stage, so the arrows nudge and Delete deletes what a click outside
     * the stage (such as on a Layers row) just selected.
     */
    val onRequestStageFocus: (() -> Unit)? = null,
    /** Saves the values typed in a field but not confirmed yet, before a command reads or changes the elements. */
    val onSaveTypedValues: (() -> Unit)? = null,
    /** The ids on a slide that a new element must not take, because something outside the deck names them. */
    val reservedElementIds: ((slideId: String) -> Set<String>)? = null,
)

/**
 * Multi-node move, nudge, align, distribute, structure-edit, and clipboard operations for
 * [DocumentElementInspectorController].
 *
 * Every operation writes ONE document edit (one undo step) through
 * [DocumentElementInspectorController.applyPatchesToNodes] or [DeckStructureEdits].
 */
object DocumentElementArrangeOps {

    internal const val DEFAULT_W = 240.0
    internal const val DEFAULT_H = 64.0

    /** One "did it move" threshold (stage units) shared by every arrange branch. */
    private const val MOVE_EPSILON = 1e-6

    private fun moved(value: Float): Boolean = abs(value) > MOVE_EPSILON
    private fun moved(value: Double): Boolean = abs(value) > MOVE_EPSILON

    /**
     * Edit targets present on the active build: a multi-selection survives build changes, but
     * nudge / align / distribute / drag never touch a node that isn't on the current build.
     */
    fun presentTargetIds(controller: DocumentElementInspectorController): List<String> {
        val slide = controller.activeSlide() ?: return emptyList()
        return controller.editTargetIds().filter { id ->
            DocumentThemeResolver.findNode(slide.nodes, id)?.let { JsonMergePatch.isNodePresentAtBeat(it, controller.activeBeat) } == true
        }
    }

    internal fun findAncestorChain(nodes: List<NodeSpec>, targetId: String): List<NodeSpec>? {
        for (node in nodes) {
            if (node.id == targetId) return listOf(node)
            val childChain = findAncestorChain(node.children, targetId)
            if (childChain != null) return listOf(node) + childChain
        }
        return null
    }

    internal fun containerContentInset(node: NodeSpec): Pair<Double, Double> {
        val (containerPad, surfacePad) = when {
            node.stack != null -> node.stack!!.padding to node.stack!!.surface?.padding
            node.row != null -> node.row!!.padding to node.row!!.surface?.padding
            node.column != null -> node.column!!.padding to node.column!!.surface?.padding
            else -> null to null
        }
        val padLeft = (containerPad?.left ?: 0.0) + (surfacePad?.left ?: 0.0)
        val padTop = (containerPad?.top ?: 0.0) + (surfacePad?.top ?: 0.0)
        return padLeft to padTop
    }

    /** Stage-coordinate top-left of the direct parent's content box (`Offset.Zero` for top-level nodes). */
    fun parentContentStageOrigin(
        slide: SlideSpec,
        beat: Int,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)? = null,
    ): Offset {
        val chain = findAncestorChain(slide.nodes, nodeId) ?: return Offset.Zero
        return parentContentStageOrigin(chain, beat, stageBoundsProvider)
    }

    /** Stage-coordinate top-left of [nodeId]'s direct parent content box (`Offset.Zero` for top-level nodes). */
    fun parentContentStageOrigin(
        controller: DocumentElementInspectorController,
        nodeId: String,
        document: DeckDocument = controller.store.document,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
    ): Offset {
        val slide = controller.slideIn(document) ?: return Offset.Zero
        return parentContentStageOrigin(slide, controller.activeBeat, nodeId, stageBoundsProvider)
    }

    private fun parentContentStageOrigin(
        chain: List<NodeSpec>,
        beat: Int,
        stageBoundsProvider: ((String) -> Rect?)?,
    ): Offset {
        return containerPlacement(chain, beat, stageBoundsProvider).contentOrigin
    }

    /** Whether [chain]'s target node is a direct child of a `row` or `column` flow container. */
    private fun isFlowChild(chain: List<NodeSpec>): Boolean {
        if (chain.size <= 1) return false
        val parent = chain[chain.lastIndex - 1]
        return parent.row != null || parent.column != null
    }

    /** False for what something else places: a child of a `row` or `column`, a connector and a mark ([hasOwnBox]). */
    private fun canMove(chain: List<NodeSpec>): Boolean = !isFlowChild(chain) && hasOwnBox(chain.last())

    /** Whether a drag or a nudge can move [nodeId] on the active slide. */
    fun canMove(controller: DocumentElementInspectorController, nodeId: String): Boolean =
        controller.activeSlide()?.let { findAncestorChain(it.nodes, nodeId) }?.let(::canMove) == true

    /** Whether [nodeId] on [slide] is a direct child of a `row` or `column` flow container. */
    fun isFlowChild(slide: SlideSpec?, nodeId: String): Boolean {
        if (slide == null) return false
        val chain = findAncestorChain(slide.nodes, nodeId) ?: return false
        return isFlowChild(chain)
    }

    /** Whether [nodeId] on the active slide is a direct child of a `row` or `column` flow container. */
    fun isFlowChild(controller: DocumentElementInspectorController, nodeId: String): Boolean =
        isFlowChild(controller.activeSlide(), nodeId)

    /** Filters out nodes that already have an ancestor in [ids] so parent transforms are not applied twice. */
    fun topMostIds(slide: SlideSpec?, ids: Set<String>): Set<String> {
        if (slide == null || ids.size <= 1) return ids
        return ids.filterTo(LinkedHashSet()) { id ->
            val chain = findAncestorChain(slide.nodes, id) ?: return@filterTo true
            (0 until chain.lastIndex).none { chain[it].id in ids }
        }
    }

    /** Whether [nodeId] or any of its ancestors on [slide] is in [ids]. */
    fun hasSelfOrAncestorIn(slide: SlideSpec?, nodeId: String, ids: Set<String>): Boolean {
        if (nodeId in ids) return true
        if (slide == null || ids.isEmpty()) return false
        val chain = findAncestorChain(slide.nodes, nodeId) ?: return false
        return (0 until chain.lastIndex).any { chain[it].id in ids }
    }

    /** Stage-space shift contributed by the nearest ancestor of [chain] present in [stageShifts]. */
    private fun nearestAncestorShift(chain: List<NodeSpec>, stageShifts: Map<String, Offset>): Offset {
        for (idx in chain.lastIndex - 1 downTo 0) {
            stageShifts[chain[idx].id]?.let { return it }
        }
        return Offset.Zero
    }

    private fun nearestAncestorAxisShift(chain: List<NodeSpec>, shifts: Map<String, Double>): Double {
        for (idx in chain.lastIndex - 1 downTo 0) {
            shifts[chain[idx].id]?.let { return it }
        }
        return 0.0
    }

    private data class ResolvedArrangeNode(
        val resolvedFrame: FrameSpec?,
        val stageBounds: Rect,
        val parentOrigin: Offset,
    ) {
        val localLeft: Double get() = resolvedFrame?.x ?: (stageBounds.left.toDouble() - parentOrigin.x)
        val localTop: Double get() = resolvedFrame?.y ?: (stageBounds.top.toDouble() - parentOrigin.y)
        val localBounds: Rect
            get() = Rect(
                localLeft.toFloat(),
                localTop.toFloat(),
                (localLeft + stageBounds.width).toFloat(),
                (localTop + stageBounds.height).toFloat(),
            )
        val isImplicitlyAligned: Boolean get() = resolvedFrame?.x == null && resolvedFrame?.y == null
    }

    private fun resolveArrangeNode(
        controller: DocumentElementInspectorController,
        nodeId: String,
        document: DeckDocument = controller.store.document,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
        slide: SlideSpec? = controller.slideIn(document),
        beat: Int = controller.activeBeat,
        beforeLayers: Boolean = false,
    ): ResolvedArrangeNode? {
        if (slide == null) return null
        val chain = findAncestorChain(slide.nodes, nodeId) ?: return null
        val frame = JsonMergePatch.resolveNodeAtBeat(chain.last(), beat).layoutFrame
        val placement = containerPlacement(chain, beat, stageBoundsProvider)
        val measured = stageBoundsProvider?.invoke(nodeId)
        val inspected = if (beforeLayers) measured?.let { boxBeforeLayers(it, placement.layers, frame) } else measured
        val hasExplicitFrame = frame != null && (frame.x != null || frame.y != null || frame.w != null || frame.h != null)
        if (!hasExplicitFrame && inspected == null) return null
        val parentOrigin = placement.contentOrigin
        val flowChild = isFlowChild(chain)
        val frameX = if (flowChild) null else frame?.x
        val frameY = if (flowChild) null else frame?.y
        val stageX = if (frameX != null) parentOrigin.x + frameX else inspected?.left?.toDouble() ?: parentOrigin.x.toDouble()
        val stageY = if (frameY != null) parentOrigin.y + frameY else inspected?.top?.toDouble() ?: parentOrigin.y.toDouble()
        val w = frame?.w ?: inspected?.width?.toDouble() ?: DEFAULT_W
        val h = frame?.h ?: inspected?.height?.toDouble() ?: DEFAULT_H
        return ResolvedArrangeNode(
            resolvedFrame = frame,
            stageBounds = Rect(stageX.toFloat(), stageY.toFloat(), (stageX + w).toFloat(), (stageY + h).toFloat()),
            parentOrigin = parentOrigin,
        )
    }

    fun nodeStageBounds(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
    ): Rect? = resolveArrangeNode(controller, nodeId, controller.chromeDocument(), stageBoundsProvider)?.stageBounds

    /**
     * The box the X, Y, W and H fields show and write: [nodeStageBounds], but what is measured on the
     * stage is taken back out of the containers' scale and rotation. So it is in the space of the
     * node's `frame`, also when its container places or sizes it.
     */
    fun nodeFrameBounds(controller: DocumentElementInspectorController, nodeId: String): Rect? =
        resolveArrangeNode(controller, nodeId, controller.chromeDocument(), beforeLayers = true)?.stageBounds

    /**
     * [nodeId]'s layout box in the space its ancestors' layers then transform: [nodeStageBounds],
     * except that a size measured on the stage (no `frame.w` / `frame.h`) is taken back out of
     * those layers. Measured sizes already include them, so [nodeDrawnStageBounds] would apply
     * them twice. Stage chrome uses this as the layout box; frame edits keep [nodeStageBounds].
     */
    fun nodeChromeLayoutBounds(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
    ): Rect? {
        val layout = nodeStageBounds(controller, nodeId, stageBoundsProvider) ?: return null
        val chain = controller.chromeSlide()?.let { findAncestorChain(it.nodes, nodeId) } ?: return layout
        val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), controller.activeBeat)
        if (!isPlacedFromFrame(node, chain)) return layout
        val frame = node.layoutFrame
        if (frame?.w != null && frame.h != null) return layout
        val ancestors = ancestorLayers(controller, chain, stageBoundsProvider) ?: return layout
        val (w, h) = unlayeredSize(ancestors, layout.width.toDouble(), layout.height.toDouble(), frame?.w, frame?.h) ?: return layout
        return Rect(layout.left, layout.top, layout.left + w.toFloat(), layout.top + h.toFloat())
    }

    /**
     * Where [nodeId] draws on the stage: its layout bounds ([nodeChromeLayoutBounds]) through its
     * own layer transform and those of its ancestors (`scale` about `origin`, `rotation`, `offset`),
     * with [NodeDrawTransform], as the renderer draws it. The selection outline, resize handles,
     * hit testing, marquee and smart guides use these bounds; layout edits keep [nodeStageBounds].
     *
     * A node placed from measured stage bounds (no explicit `frame.x` / `frame.y`, or a flow child)
     * already has its ancestors' layers in those bounds. Its local box is recovered from them (see
     * [measuredLocalMap]), so its own transform and [content] apply in local space, as drawn.
     *
     * [content] is the part of the node's local box it draws in, from its top-left corner, in its
     * own units (a code card that hugs its code, see `NodeContentExtent`). The transform still
     * pivots about the full box; only the corners of the drawn part are mapped to the stage.
     */
    fun nodeDrawnStageBounds(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
        layoutOverride: Rect? = null,
        content: Size? = null,
    ): Rect? {
        val (m, local) = nodeDrawnStageMap(controller, nodeId, stageBoundsProvider, layoutOverride) ?: return null
        val drawn = NodeContentExtent.clip(Rect(Offset.Zero, local), content)
        return NodeDrawTransform.mappedBounds(m, drawn.width, drawn.height)
    }

    /**
     * Where [nodeId] draws on the stage when it draws turned (by its own `rotation` or an
     * ancestor's): its whole local box through the same transforms as [nodeDrawnStageBounds].
     * `null` when it draws level, so its selection keeps the axis-aligned frame.
     */
    internal fun nodeDrawnStageQuad(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
        layoutOverride: Rect? = null,
    ): StageQuad? {
        val (m, local) = nodeDrawnStageMap(controller, nodeId, stageBoundsProvider, layoutOverride) ?: return null
        return turnedStageQuadOf(m, local.width, local.height)
    }

    /** The map from [nodeId]'s local box to the stage, and the size of that box. */
    internal fun nodeDrawnStageMap(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageBoundsProvider: ((String) -> Rect?)?,
        layoutOverride: Rect?,
    ): Pair<Affine2D, Size>? {
        val slide = controller.chromeSlide() ?: return null
        val chain = findAncestorChain(slide.nodes, nodeId) ?: return null
        val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), controller.activeBeat)
        val layout = layoutOverride ?: nodeChromeLayoutBounds(controller, nodeId, stageBoundsProvider) ?: return null
        val measured = measuredLocalMap(controller, chain, node, layout, stageBoundsProvider)
        val local = measured?.second ?: Size(layout.width, layout.height)
        val m = when {
            measured != null -> measured.first * NodeDrawTransform.matrix(node, Rect(Offset.Zero, local))
            isPlacedFromFrame(node, chain) ->
                ancestorLayers(controller, chain, stageBoundsProvider)?.let { it * NodeDrawTransform.matrix(node, layout) }
                    ?: NodeDrawTransform.matrix(node, layout)
            else -> NodeDrawTransform.matrix(node, layout)
        }
        return m to local
    }

    /**
     * [layout] (from [nodeChromeLayoutBounds]) clipped to the part [content] covers, as the
     * ancestors' layers place it: the stage chrome's layout box for a node that draws less than
     * its box and has no transform of its own. The clip is taken in the node's local space, then
     * its corners are mapped through the ancestors, so a scaled or turned row or column puts it
     * where the node draws it.
     */
    fun contentLayoutBounds(
        controller: DocumentElementInspectorController,
        nodeId: String,
        layout: Rect,
        content: Size?,
        stageBoundsProvider: ((String) -> Rect?)? = controller.stageBoundsProvider,
    ): Rect {
        if (content == null) return layout
        val chain = controller.chromeSlide()?.let { findAncestorChain(it.nodes, nodeId) }
            ?: return NodeContentExtent.clip(layout, content)
        val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), controller.activeBeat)
        val (toStage, local) = measuredLocalMap(controller, chain, node, layout, stageBoundsProvider)
            ?: return NodeContentExtent.clip(layout, content)
        val drawn = NodeContentExtent.clip(Rect(Offset.Zero, local), content)
        return NodeDrawTransform.mappedBounds(toStage, drawn.width, drawn.height)
    }

    /**
     * For a node placed from measured stage bounds under ancestors with a layer: the map from its
     * local box to the stage through those layers, and the local box size. The measured [layout] is
     * the axis-aligned box of the local box through the layers, so the map is the layers' linear
     * part, moved so that box starts at [layout]'s top-left corner. `null` for a node placed from
     * its frame, without such ancestors, or when the layers cannot be inverted.
     */
    internal fun measuredLocalMap(
        controller: DocumentElementInspectorController,
        chain: List<NodeSpec>,
        node: NodeSpec,
        layout: Rect,
        stageBoundsProvider: ((String) -> Rect?)?,
    ): Pair<Affine2D, Size>? {
        if (isPlacedFromFrame(node, chain)) return null
        val layers = ancestorLayers(controller, chain, stageBoundsProvider) ?: return null
        val frameW = node.frame?.w
        val frameH = node.layoutFrame?.h
        val (w, h) = if (frameW != null && frameH != null) frameW to frameH
        else unlayeredSize(layers, layout.width.toDouble(), layout.height.toDouble(), frameW, frameH) ?: return null
        if (w <= 0.0 || h <= 0.0) return null
        val linear = Affine2D(a = layers.a, b = layers.b, c = layers.c, d = layers.d)
        val corners = listOf(linear.mapPoint(0.0, 0.0), linear.mapPoint(w, 0.0), linear.mapPoint(0.0, h), linear.mapPoint(w, h))
        val shift = Affine2D.translation(layout.left - corners.minOf { it.x }, layout.top - corners.minOf { it.y })
        return shift * linear to Size(w.toFloat(), h.toFloat())
    }

    internal fun isPlacedFromFrame(node: NodeSpec, chain: List<NodeSpec>): Boolean =
        node.frame?.x != null && node.frame?.y != null && !isFlowChild(chain)

    /** The stage-space product of the layers of [chain]'s ancestors, or `null` when none transforms. */
    internal fun ancestorLayers(
        controller: DocumentElementInspectorController,
        chain: List<NodeSpec>,
        stageBoundsProvider: ((String) -> Rect?)?,
    ): Affine2D? {
        return containerPlacement(chain, controller.activeBeat, stageBoundsProvider).layers
    }

    /**
     * The size whose axis-aligned box through the linear part of [m] is [measuredW] × [measuredH].
     * A known [frameW] or [frameH] is kept. `null` when the map cannot be inverted (a 45° turn).
     */
    internal fun unlayeredSize(m: Affine2D, measuredW: Double, measuredH: Double, frameW: Double?, frameH: Double?): Pair<Double, Double>? {
        // The box of w × h is (|a| w + |c| h) × (|b| w + |d| h).
        val a = abs(m.a)
        val b = abs(m.b)
        val c = abs(m.c)
        val d = abs(m.d)
        return when {
            frameW != null -> if (d < 1e-9) null else frameW to (measuredH - b * frameW) / d
            frameH != null -> if (a < 1e-9) null else (measuredW - c * frameH) / a to frameH
            else -> {
                val det = a * d - b * c
                if (abs(det) < 1e-9) null else (measuredW * d - c * measuredH) / det to (a * measuredH - b * measuredW) / det
            }
        }
    }

    /**
     * Converts stage-coordinate [stageX] / [stageY] edits into a parent-local `frame` merge patch
     * for [nodeId]. When an alignment-positioned node has neither `frame.x` nor `frame.y`, also
     * pins the untouched local axis so it does not collapse to `0` on its first explicit coordinate.
     */
    fun stagePositionPatch(
        controller: DocumentElementInspectorController,
        nodeId: String,
        stageX: Double? = null,
        stageY: Double? = null,
    ): JsonObject {
        if (isFlowChild(controller, nodeId)) return buildJsonObject {}
        return stagePositionPatches(
            controller = controller,
            stageXById = stageX?.let { mapOf(nodeId to it) }.orEmpty(),
            stageYById = stageY?.let { mapOf(nodeId to it) }.orEmpty(),
        )[nodeId] ?: buildJsonObject {
            put(
                "frame",
                buildJsonObject {
                    stageX?.let { put("x", snapHalfUnit(it)) }
                    stageY?.let { put("y", snapHalfUnit(it)) }
                },
            )
        }
    }

    /**
     * Converts a batch of stage-coordinate [stageXById] / [stageYById] targets into parent-local
     * `frame` patches, subtracting the translation of any selected ancestor so descendants are
     * never moved twice when both a container and its children are selected.
     *
     * [at] names the slide and build to compute the patches for, when a typed edit is saved after
     * the active slide or build changed; `null` uses the active ones. [measured] holds the stage's
     * bounds of the nodes and their ancestors on that slide and build (see [measuredStageBounds]),
     * used when the stage no longer shows them.
     */
    fun stagePositionPatches(
        controller: DocumentElementInspectorController,
        stageXById: Map<String, Double> = emptyMap(),
        stageYById: Map<String, Double> = emptyMap(),
        at: NodeEditTarget? = null,
        measured: Map<String, Rect>? = null,
    ): Map<String, JsonObject> {
        val ids = LinkedHashSet<String>().apply {
            addAll(stageXById.keys)
            addAll(stageYById.keys)
        }
        if (ids.isEmpty()) return emptyMap()
        val baseDocument = controller.activeGestureStartDocument() ?: controller.store.document
        val activeSlide = controller.slideIn(baseDocument)
        val slide = (if (at != null) baseDocument.slides.firstOrNull { it.id == at.slideId } else activeSlide) ?: return emptyMap()
        val beat = at?.beat ?: controller.activeBeat
        // The stage measures the active slide and build only. For another one, use what it measured there.
        val provider = if (slide.id == activeSlide?.id && beat == controller.activeBeat) {
            controller.stageBoundsProvider
        } else {
            measured?.let { bounds -> { id: String -> bounds[id] } }
        }

        val chains = ids.associateWith { findAncestorChain(slide.nodes, it) }
        val resolvedById = ids.associateWith {
            resolveArrangeNode(controller, it, document = baseDocument, stageBoundsProvider = provider, slide = slide, beat = beat, beforeLayers = true)
        }
        val orderedIds = ids.sortedBy { chains[it]?.size ?: 0 }

        val stageShiftX = HashMap<String, Double>()
        val stageShiftY = HashMap<String, Double>()
        val patches = LinkedHashMap<String, JsonObject>()

        for (id in orderedIds) {
            val chain = chains[id]
            if (chain != null && isFlowChild(chain)) continue
            val resolved = resolvedById[id]
            val preParentOrigin = resolved?.parentOrigin ?: chain?.let { parentContentStageOrigin(it, beat, provider) } ?: Offset.Zero
            val ancestorShiftX = chain?.let { nearestAncestorAxisShift(it, stageShiftX) } ?: 0.0
            val ancestorShiftY = chain?.let { nearestAncestorAxisShift(it, stageShiftY) } ?: 0.0
            val postParentX = preParentOrigin.x + ancestorShiftX
            val postParentY = preParentOrigin.y + ancestorShiftY

            val stageX = stageXById[id]
            val stageY = stageYById[id]
            if (resolved != null) {
                stageX?.let { stageShiftX[id] = it - resolved.stageBounds.left.toDouble() }
                stageY?.let { stageShiftY[id] = it - resolved.stageBounds.top.toDouble() }
            }

            val newLocalX = stageX?.let { it - postParentX }
            val newLocalY = stageY?.let { it - postParentY }
            val parentShifted = moved(ancestorShiftX) || moved(ancestorShiftY)
            if (parentShifted && resolved != null) {
                val xUnchanged = newLocalX == null || !moved(newLocalX - resolved.localLeft)
                val yUnchanged = newLocalY == null || !moved(newLocalY - resolved.localTop)
                if (xUnchanged && yUnchanged) continue
            }

            val preserveOtherAxis = resolved != null && resolved.isImplicitlyAligned
            // The axis that is not edited stays where it is, so it is not rounded more than its container needs.
            val space = ContainerSpace.of(slide, beat, id)
            val finalLocalX = newLocalX?.let(::snapHalfUnit) ?: if (preserveOtherAxis && stageY != null) space.snap(resolved.localLeft) else null
            val finalLocalY = newLocalY?.let(::snapHalfUnit) ?: if (preserveOtherAxis && stageX != null) space.snap(resolved.localTop) else null
            patches[id] = buildJsonObject {
                put(
                    "frame",
                    buildJsonObject {
                        finalLocalX?.let { put("x", it) }
                        finalLocalY?.let { put("y", it) }
                    },
                )
            }
        }
        return patches
    }

    /**
     * The stage's measured bounds of [nodeIds] and their ancestors on the active slide and build:
     * what [stagePositionPatches] reads for a node or ancestor with no explicit position.
     */
    fun measuredStageBounds(controller: DocumentElementInspectorController, nodeIds: Collection<String>): Map<String, Rect> {
        val provider = controller.stageBoundsProvider ?: return emptyMap()
        val slide = controller.activeSlide() ?: return emptyMap()
        val bounds = LinkedHashMap<String, Rect>()
        for (id in nodeIds) {
            findAncestorChain(slide.nodes, id)?.forEach { node ->
                if (node.id !in bounds) provider(node.id)?.let { bounds[node.id] = it }
            }
        }
        return bounds
    }

    /**
     * Moves each node by its stage delta (compensating for selected moving ancestors) in ONE undo step.
     *
     * With [asDrawn], a delta is a move seen on the stage (a drag or a nudge), so the frame moves by
     * that delta taken back through the scale and rotation of the node's containers on the active
     * build. Without it, a delta is between layout boxes, which are measured before those layers
     * (align and distribute), and moves the frame as it is. A move with the [mergeKey] of the edit
     * before it joins the undo step of that edit.
     */
    fun moveNodesBy(
        controller: DocumentElementInspectorController,
        deltas: Map<String, Offset>,
        label: String,
        asDrawn: Boolean = false,
        mergeKey: Any? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val slideId = slide.id
        data class LocalMove(val delta: Offset, val resolved: ResolvedArrangeNode, val space: ContainerSpace)
        data class MoveCandidate(
            val id: String,
            val stageDelta: Offset,
            val chain: List<NodeSpec>,
            val resolved: ResolvedArrangeNode,
        )
        val candidates = deltas.entries.mapNotNull { (id, delta) ->
            val chain = findAncestorChain(slide.nodes, id) ?: return@mapNotNull null
            if (!canMove(chain)) return@mapNotNull null
            var resolved = resolveArrangeNode(controller, id) ?: return@mapNotNull null
            if (asDrawn) controller.alignedBoxInContainer(chain)?.let { resolved = resolved.copy(stageBounds = it.translate(resolved.parentOrigin)) }
            MoveCandidate(id, delta, chain, resolved)
        }.sortedBy { it.chain.size }

        // Subtract the nearest selected ancestor's stage movement so descendants inside a moving
        // container are not shifted twice.
        val effectiveStageShifts = HashMap<String, Offset>()
        val localMoves = LinkedHashMap<String, LocalMove>()
        for (c in candidates) {
            val ancestorShift = nearestAncestorShift(c.chain, effectiveStageShifts)
            val space = if (asDrawn) ContainerSpace.of(slide, controller.activeBeat, c.id) else ContainerSpace(null)
            val localDelta = space.toFrame(Offset(c.stageDelta.x - ancestorShift.x, c.stageDelta.y - ancestorShift.y))
            effectiveStageShifts[c.id] = c.stageDelta
            if (moved(localDelta.x) || moved(localDelta.y)) {
                localMoves[c.id] = LocalMove(localDelta, c.resolved, space)
            }
        }
        if (localMoves.isEmpty()) return false

        if (controller.editAllBuilds && controller.activeBeat > 0) {
            val activeBeat = controller.activeBeat
            return controller.applyMutation(label, useActiveGesture = false, mergeKey) { doc ->
                localMoves.entries.fold(doc) { acc, (id, move) ->
                    val (localDelta, resolved, space) = move
                    DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                        offsetFrameAcrossAllBuilds(
                            node = node,
                            delta = FrameDelta(dx = localDelta.x.toDouble(), dy = localDelta.y.toDouble()),
                            fallbackBounds = resolved.localBounds,
                            activeBeat = activeBeat,
                            snap = space::snap,
                        )
                    }
                }
            }
        }
        val patches = LinkedHashMap<String, JsonObject>()
        for ((id, move) in localMoves) {
            val (localDelta, resolved, space) = move
            val moveX = moved(localDelta.x)
            val moveY = moved(localDelta.y)
            // When an alignment-positioned node has neither frame.x nor frame.y, setting one axis
            // disables alignment on BOTH axes in DocumentStackChildrenLayout, so preserve the
            // orthogonal local coordinate as well on this first explicit positioning.
            val writeX = moveX || resolved.isImplicitlyAligned
            val writeY = moveY || resolved.isImplicitlyAligned
            patches[id] = buildJsonObject {
                put(
                    "frame",
                    buildJsonObject {
                        if (writeX) put("x", space.snap(resolved.localLeft + localDelta.x))
                        if (writeY) put("y", space.snap(resolved.localTop + localDelta.y))
                    },
                )
            }
        }
        val transform = controller.patchNodesTransform(patches) ?: return false
        return controller.applyMutation(label, useActiveGesture = false, mergeKey, transform)
    }

    /** Relative frame change applied across base + every `Build.Change` frame override. */
    data class FrameDelta(val dx: Double = 0.0, val dy: Double = 0.0, val dw: Double = 0.0, val dh: Double = 0.0)

    /**
     * Offsets [node]'s frame by [delta] on the base AND on every build override that sets that key,
     * so per-build differences (motion between builds) survive `All builds` moves and resizes.
     * Width / height stay at least 1 stage unit; everything snaps with [snap], to half units by default.
     */
    fun offsetFrameAcrossAllBuilds(
        node: NodeSpec,
        delta: FrameDelta,
        fallbackBounds: Rect,
        activeBeat: Int = 0,
        snap: (Double) -> Double = ::snapHalfUnit,
    ): NodeSpec {
        fun frameSetsKey(set: JsonObject, key: String): Boolean {
            val rawFrame = set["frame"] ?: return false
            return rawFrame is JsonNull || (rawFrame as? JsonObject)?.containsKey(key) == true
        }
        fun hasBeat0Override(key: String) = node.builds.any { b ->
            b is Build.Change && b.beat == 0 && frameSetsKey(b.set, key)
        }
        fun overriddenAtOrBeforeActiveBeat(key: String) = node.builds.any { b ->
            b is Build.Change && b.beat <= activeBeat && frameSetsKey(b.set, key)
        }
        val implicitlyAlignedBase = node.frame?.x == null &&
            node.frame?.y == null &&
            !hasBeat0Override("x") &&
            !hasBeat0Override("y")
        val movingPos = moved(delta.dx) || moved(delta.dy)
        val deltaByKey = mapOf(
            "x" to delta.dx,
            "y" to delta.dy,
            "w" to delta.dw,
            "h" to delta.dh,
        )
        val keys = listOf(
            Triple("x", delta.dx, fallbackBounds.left.toDouble()),
            Triple("y", delta.dy, fallbackBounds.top.toDouble()),
            Triple("w", delta.dw, fallbackBounds.width.toDouble()),
            Triple("h", delta.dh, fallbackBounds.height.toDouble()),
        ).filter { (key, d, _) ->
            moved(d) || (implicitlyAlignedBase && movingPos && (key == "x" || key == "y"))
        }
        if (keys.isEmpty()) return node
        fun adjust(key: String, value: Double, d: Double): Double {
            val next = snap(value + d)
            return if (key == "w" || key == "h") next.coerceAtLeast(1.0) else next
        }
        fun effectiveResetValue(key: String, beat: Int): Double = when (key) {
            "x" -> if (beat == activeBeat) fallbackBounds.left.toDouble() else 0.0
            "y" -> if (beat == activeBeat) fallbackBounds.top.toDouble() else 0.0
            "w" -> fallbackBounds.width.toDouble().takeIf { it > 0.0 } ?: DEFAULT_W
            else -> fallbackBounds.height.toDouble().takeIf { it > 0.0 } ?: DEFAULT_H
        }
        var frame = node.frame ?: FrameSpec()
        for ((key, d, fallback) in keys) {
            val base = when (key) { "x" -> frame.x; "y" -> frame.y; "w" -> frame.w; else -> frame.h }
            val next = when {
                base != null -> adjust(key, base, d)
                hasBeat0Override(key) -> null
                !overriddenAtOrBeforeActiveBeat(key) -> adjust(key, fallback, d)
                key == "x" || key == "y" -> adjust(key, 0.0, d)
                else -> null
            }
            frame = when (key) {
                "x" -> frame.copy(x = next)
                "y" -> frame.copy(y = next)
                "w" -> frame.copy(w = next)
                else -> frame.copy(h = next)
            }
        }
        val nextFrame = if (frame == (node.frame ?: FrameSpec())) node.frame else frame
        val nextBuilds = node.builds.mapIndexed { buildIdx, build ->
            val change = build as? Build.Change ?: return@mapIndexed build
            val rawFrame = change.set["frame"] ?: return@mapIndexed build
            val frameObj: JsonObject = when (rawFrame) {
                is JsonObject -> rawFrame
                is JsonNull -> buildJsonObject {
                    put("x", JsonNull)
                    put("y", JsonNull)
                    put("w", JsonNull)
                    put("h", JsonNull)
                }
                else -> return@mapIndexed build
            }
            val resolvedAfter = JsonMergePatch.resolveNodeAfterBuild(node, buildIdx).frame
            val implicitlyAlignedAfterBuild = resolvedAfter?.x == null && resolvedAfter?.y == null
            val resetsPositionAxis = frameObj["x"] is JsonNull || frameObj["y"] is JsonNull
            val pinBothAxes = movingPos && implicitlyAlignedAfterBuild && resetsPositionAxis
            val touchesAnyKey = deltaByKey.any { (key, d) ->
                val activeMove = moved(d) || (pinBothAxes && (key == "x" || key == "y"))
                if (!activeMove) return@any false
                val v = frameObj[key]
                (v as? JsonPrimitive)?.doubleOrNull != null || v is JsonNull || (pinBothAxes && (key == "x" || key == "y"))
            }
            if (!touchesAnyKey) return@mapIndexed build

            val newFrameObj = buildJsonObject {
                val writtenKeys = HashSet<String>()
                for ((k, v) in frameObj) {
                    val d = deltaByKey[k]
                    val shouldTranslate = d != null && (moved(d) || (pinBothAxes && (k == "x" || k == "y")))
                    val numeric = (v as? JsonPrimitive)?.doubleOrNull
                    when {
                        shouldTranslate && numeric != null -> put(k, adjust(k, numeric, d))
                        shouldTranslate && v is JsonNull -> put(k, adjust(k, effectiveResetValue(k, change.beat), d))
                        else -> put(k, v)
                    }
                    writtenKeys += k
                }
                if (pinBothAxes) {
                    for (axis in listOf("x", "y")) {
                        if (axis !in writtenKeys) {
                            put(axis, adjust(axis, effectiveResetValue(axis, change.beat), deltaByKey.getValue(axis)))
                        }
                    }
                }
            }
            change.copy(set = buildJsonObject { for ((k, v) in change.set) put(k, if (k == "frame") newFrameObj else v) })
        }
        return node.copy(frame = nextFrame, builds = nextBuilds)
    }

    fun nudgeSelected(
        controller: DocumentElementInspectorController,
        dx: Double,
        dy: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val ids = presentTargetIds(controller).filter { canMove(controller, it) }
        if (ids.isEmpty()) return false
        val delta = Offset(dx.toFloat(), dy.toFloat())
        val burst = controller.nudgeBurst.mergeKey(controller.nodeEditTarget(ids), nowMs)
        return moveNodesBy(controller, ids.associateWith { delta }, nudgeLabel(ids.size), asDrawn = true, mergeKey = burst)
    }

    fun alignSelected(controller: DocumentElementInspectorController, alignment: NodeAlignment): Boolean {
        val bounds = selectedBounds(controller)
        if (bounds.isEmpty()) return false
        val stage = controller.store.document.stage
        val deltas = StageArrangeMath.alignmentDeltas(
            bounds = bounds,
            alignment = alignment,
            stage = Size(stage.width.toFloat(), stage.height.toFloat()),
        )
        return moveNodesBy(controller, deltas, alignment.label)
    }

    fun distributeSelected(controller: DocumentElementInspectorController, axis: DistributeAxis): Boolean {
        val bounds = selectedBounds(controller)
        if (bounds.size < 3) return false
        return moveNodesBy(controller, StageArrangeMath.distributionDeltas(bounds, axis), axis.label)
    }

    /** False for a connector, whose ends place it and whose box is its whole container, and for a mark, which sits on its text. */
    internal fun hasOwnBox(node: NodeSpec): Boolean = node.connector == null && node.mark == null

    private fun selectedBounds(controller: DocumentElementInspectorController): Map<String, Rect> {
        val out = LinkedHashMap<String, Rect>()
        val nodes = controller.activeSlide()?.nodes.orEmpty()
        for (id in presentTargetIds(controller)) {
            if (isFlowChild(controller, id)) continue
            if (DocumentThemeResolver.findNode(nodes, id)?.let(::hasOwnBox) == false) continue
            nodeStageBounds(controller, id)?.let { out[id] = it }
        }
        return out
    }

    /**
     * Proportional frames for every node when the multi-selection union [startUnion] is resized to
     * [nextUnion] from its outside handles: each node keeps its relative position and size inside
     * the union. Values snap with [snap], to half stage units by default.
     *
     * The union is the bounds the nodes draw at, and [startRects] are their layout boxes. With
     * [drawnOf] (a node's drawn bounds at the start) and [layoutFor] (the layout box for new drawn
     * bounds), each node's drawn box is resized inside the union and then mapped back to a layout
     * box, as a single-node resize does. Without them the layout boxes are resized directly, which
     * is right only when nothing has a transform.
     */
    fun groupResizeFrames(
        startUnion: Rect,
        nextUnion: Rect,
        startRects: Map<String, Rect>,
        snap: (Double) -> Double = ::snapHalfUnit,
        drawnOf: (String) -> Rect = { startRects.getValue(it) },
        layoutFor: (Rect) -> Rect = { it },
    ): Map<String, FrameSpec> {
        if (startUnion.width <= 0f || startUnion.height <= 0f) return emptyMap()
        val sx = nextUnion.width.toDouble() / startUnion.width
        val sy = nextUnion.height.toDouble() / startUnion.height
        return startRects.mapValues { (id, _) ->
            val drawn = drawnOf(id)
            val nl = nextUnion.left + (drawn.left - startUnion.left) * sx
            val nt = nextUnion.top + (drawn.top - startUnion.top) * sy
            // A node never gets smaller than 16 units, or than it is when it starts thinner (a divider).
            val nextDrawn = Rect(
                nl.toFloat(),
                nt.toFloat(),
                (nl + (drawn.width * sx).coerceAtLeast(minOf(16.0, drawn.width.toDouble()))).toFloat(),
                (nt + (drawn.height * sy).coerceAtLeast(minOf(16.0, drawn.height.toDouble()))).toFloat(),
            )
            val next = layoutFor(nextDrawn)
            FrameSpec(
                x = snap(next.left.toDouble()),
                y = snap(next.top.toDouble()),
                w = snap(next.width.toDouble().coerceAtLeast(1.0)),
                h = snap(next.height.toDouble().coerceAtLeast(1.0)),
            )
        }
    }

    /** Applies the frames of [group] inside the controller's active gesture transaction. */
    internal fun resizeGroupTo(
        controller: DocumentElementInspectorController,
        startUnion: Rect,
        nextUnion: Rect,
        group: StageGroupResize,
    ): Boolean {
        // The union handles sit on the drawn bounds: resize what each node draws, then map it back.
        val frames = group.frames(startUnion, nextUnion)
        val startRects = group.startLayouts
        if (frames.isEmpty()) return false
        val label = "Resize ${frames.size} elements"
        val baseDocument = controller.activeGestureStartDocument() ?: controller.store.document
        val slide = controller.slideIn(baseDocument) ?: return false
        val chains = frames.keys.associateWith { findAncestorChain(slide.nodes, it) }
        val flowChildren = frames.keys.filterTo(HashSet()) { id -> chains[id]?.let(::isFlowChild) == true }
        // A text box hugs its text and stores no height, so a group resize only changes its width.
        // A change build can switch the layout, so it is read at the active build.
        val textBoxes = frames.keys.filterTo(HashSet()) { id ->
            DocumentThemeResolver.findNode(slide.nodes, id)
                ?.let { JsonMergePatch.resolveNodeAtBeat(it, controller.activeBeat) }
                ?.text?.isTextBox == true
        }
        val preParentOrigins = frames.keys.associateWith { id ->
            chains[id]?.let { parentContentStageOrigin(it, controller.activeBeat, controller.stageBoundsProvider) } ?: Offset.Zero
        }
        val stageShifts = frames.mapNotNull { (id, f) ->
            if (id in flowChildren) return@mapNotNull null
            val start = startRects[id] ?: return@mapNotNull null
            id to Offset(((f.x ?: start.left.toDouble()) - start.left).toFloat(), ((f.y ?: start.top.toDouble()) - start.top).toFloat())
        }.toMap()
        val ancestorShifts = frames.keys.associateWith { id ->
            chains[id]?.let { nearestAncestorShift(it, stageShifts) } ?: Offset.Zero
        }
        if (controller.editAllBuilds && controller.activeBeat > 0) {
            val activeBeat = controller.activeBeat
            // Relative change across base + every build (like `moveNodesBy`), never stamping this
            // build's absolute frame onto Beat 0. The transaction re-applies it to its start snapshot.
            return controller.applyMutation(label, useActiveGesture = true) { doc ->
                frames.entries.fold(doc) { acc, (id, f) ->
                    val start = startRects[id] ?: return@fold acc
                    val preParentOrigin = preParentOrigins[id] ?: Offset.Zero
                    val ancShift = ancestorShifts[id] ?: Offset.Zero
                    val startLocal = start.translate(-preParentOrigin.x, -preParentOrigin.y)
                    val isFlow = id in flowChildren
                    val delta = FrameDelta(
                        dx = if (isFlow) 0.0 else (f.x ?: 0.0) - start.left - ancShift.x,
                        dy = if (isFlow) 0.0 else (f.y ?: 0.0) - start.top - ancShift.y,
                        dw = (f.w ?: 0.0) - start.width,
                        dh = if (id in textBoxes) 0.0 else (f.h ?: 0.0) - start.height,
                    )
                    DocumentThemeResolver.updateNodeInSlide(acc, slide.id, id) {
                        offsetFrameAcrossAllBuilds(it, delta, startLocal, activeBeat = activeBeat, snap = group.snapFor(id))
                    }
                }
            }
        }
        val patches = frames.mapValues { (id, f) ->
            val preParentOrigin = preParentOrigins[id] ?: Offset.Zero
            val ancShift = ancestorShifts[id] ?: Offset.Zero
            val isFlow = id in flowChildren
            val snap = group.snapFor(id)
            // The new frame, without the move of the container, which carries the node along.
            val next = FrameSpec(
                x = if (isFlow) null else (f.x ?: 0.0) - ancShift.x,
                y = if (isFlow) null else (f.y ?: 0.0) - ancShift.y,
                w = f.w ?: DEFAULT_W,
                h = if (id in textBoxes) null else f.h ?: DEFAULT_H,
            )
            val start = startRects[id]?.toFrameSpec()
            val written = if (controller.activeBeat == 0 || start == null) {
                next
            } else {
                val stored = group.storedFrame(id)?.let {
                    it.copy(x = it.x?.plus(preParentOrigin.x), y = it.y?.plus(preParentOrigin.y))
                }
                next.withoutUnchangedValues(start, stored, snap)
            }
            buildJsonObject {
                written.x?.let { put("x", snap(it - preParentOrigin.x)) }
                written.y?.let { put("y", snap(it - preParentOrigin.y)) }
                written.w?.let { put("w", it) }
                written.h?.let { put("h", it) }
            }
        }.filterValues { it.isNotEmpty() }.mapValues { (_, frame) -> JsonMergePatch.nestedPatch(listOf("frame"), frame) }
        // Every node is back where it started: take the last step of the drag away again.
        if (patches.isEmpty()) return controller.applyMutation(label, useActiveGesture = true) { it }
        return controller.applyPatchesToNodes(label, patches, useActiveGesture = true)
    }

    private fun nudgeLabel(count: Int): String = if (count == 1) "Nudge element" else "Nudge $count elements"

    fun registerHostCallbacks(
        controller: DocumentElementInspectorController,
        callbacks: StageHostCallbacks,
    ) = DocumentElementAuthoringOps.registerHostCallbacks(controller, callbacks)

    fun unregisterHostCallbacks(controller: DocumentElementInspectorController) =
        DocumentElementAuthoringOps.unregisterHostCallbacks(controller)

    fun hostCallbacksFor(controller: DocumentElementInspectorController): StageHostCallbacks? =
        DocumentElementAuthoringOps.hostCallbacksFor(controller)

    fun isMacOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
        DocumentElementAuthoringOps.isMacOs(osName)

    fun isPrimaryCommandDown(
        isCtrlPressed: Boolean,
        isMetaPressed: Boolean,
        osName: String = System.getProperty("os.name").orEmpty(),
    ): Boolean = DocumentElementAuthoringOps.isPrimaryCommandDown(isCtrlPressed, isMetaPressed, osName)

    fun canPasteNodes(controller: DocumentElementInspectorController? = null): Boolean =
        DocumentElementAuthoringOps.canPasteNodes(controller)

    fun clearNodeClipboardForTests() = DocumentElementAuthoringOps.clearNodeClipboardForTests()

    fun copySelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.copySelectedNodes(controller, overrideTargetIds)

    fun cutSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.cutSelectedNodes(controller, overrideTargetIds)

    fun pasteNodes(
        controller: DocumentElementInspectorController,
        targetStagePoint: Offset? = null,
    ): Boolean = DocumentElementAuthoringOps.pasteNodes(controller, targetStagePoint)

    fun deleteSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.deleteSelectedNodes(controller, overrideTargetIds)

    fun duplicateSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.duplicateSelectedNodes(controller, overrideTargetIds)

    fun insertNode(
        controller: DocumentElementInspectorController,
        kind: InsertElementKind,
        targetStagePoint: Offset? = null,
        imageSrc: String? = null,
        targetSlideId: String? = null,
    ): String? = DocumentElementAuthoringOps.insertNode(
        controller = controller,
        kind = kind,
        targetStagePoint = targetStagePoint,
        imageSrc = imageSrc,
        targetSlideId = targetSlideId,
    )

    fun canBringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.canBringSelectedNodesForward(controller, overrideTargetIds)

    fun canSendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.canSendSelectedNodesBackward(controller, overrideTargetIds)

    fun bringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.bringSelectedNodesForward(controller, overrideTargetIds)

    fun sendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = DocumentElementAuthoringOps.sendSelectedNodesBackward(controller, overrideTargetIds)

    fun canBringSelectedNodesToFront(controller: DocumentElementInspectorController): Boolean =
        DocumentElementAuthoringOps.canBringSelectedNodesToFront(controller)

    fun canSendSelectedNodesToBack(controller: DocumentElementInspectorController): Boolean =
        DocumentElementAuthoringOps.canSendSelectedNodesToBack(controller)

    fun bringSelectedNodesToFront(controller: DocumentElementInspectorController): Boolean =
        DocumentElementAuthoringOps.bringSelectedNodesToFront(controller)

    fun sendSelectedNodesToBack(controller: DocumentElementInspectorController): Boolean =
        DocumentElementAuthoringOps.sendSelectedNodesToBack(controller)

    internal fun buildNodeContextMenuEntries(
        controller: DocumentElementInspectorController,
        targetNodeIds: Set<String>,
        pasteTargetPoint: Offset? = null,
    ): List<CiacolaContextMenuEntry> =
        DocumentElementAuthoringOps.buildNodeContextMenuEntries(controller, targetNodeIds, pasteTargetPoint)

    internal fun buildCanvasContextMenuEntries(
        controller: DocumentElementInspectorController,
        stagePoint: Offset?,
    ): List<CiacolaContextMenuEntry> =
        DocumentElementAuthoringOps.buildCanvasContextMenuEntries(controller, stagePoint)

    internal fun buildNodeContextMenuItems(
        controller: DocumentElementInspectorController,
        targetNodeIds: Set<String>,
        pasteTargetPoint: Offset? = null,
    ): List<ContextMenuItem> =
        DocumentElementAuthoringOps.buildNodeContextMenuItems(controller, targetNodeIds, pasteTargetPoint)

    internal fun buildCanvasContextMenuItems(
        controller: DocumentElementInspectorController,
        stagePoint: Offset?,
    ): List<ContextMenuItem> =
        DocumentElementAuthoringOps.buildCanvasContextMenuItems(controller, stagePoint)
}
