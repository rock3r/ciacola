package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CopiedMarks
import dev.sebastiano.ciacola.document.CopiedNodeSettings
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeGroupEdits
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.review.askAgentContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.util.WeakHashMap
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * Clipboard, element/slide authoring, and context-menu helpers backing
 * [DocumentElementArrangeOps].
 */
internal object DocumentElementAuthoringOps {

    private data class NodeClipboard(
        val sourceSlideId: String,
        val nodes: List<NodeSpec>,
        /** Those of [nodes] that the author did not select: the marks on the copied texts. */
        val markIds: Set<String> = emptySet(),
        /** The measured boxes of [nodes], see [drawnFrameOf]. */
        val drawnFrames: Map<String, FrameSpec> = emptyMap(),
        /** What the slide kept for [nodes] when they were copied. A cut removes it from the slide. */
        val settings: CopiedNodeSettings = CopiedNodeSettings.None,
        /**
         * Each slide as it was before each paste that counts there, by its id. The store shows the same object again
         * when that paste is undone, so the next one takes its place.
         */
        val slidesBeforePastes: Map<String, List<SlideSpec>> = emptyMap(),
        /** Whether the nodes were cut: their first paste on the same slide is still the same elements. */
        val isCut: Boolean = false,
        /** The elements that a paste last put in the place of the cut ones, on the slide of the cut. */
        val putBackIds: Set<String> = emptySet(),
        /** The document before the cut elements came back themselves. The store shows it again when that paste is undone. */
        val documentBeforeReturn: DeckDocument? = null,
    )

    private val nodeClipboards = WeakHashMap<DeckDocumentStore, NodeClipboard>()
    private val hostCallbacks = WeakHashMap<DocumentElementInspectorController, StageHostCallbacks>()

    fun registerHostCallbacks(
        controller: DocumentElementInspectorController,
        callbacks: StageHostCallbacks,
    ) {
        synchronized(hostCallbacks) {
            hostCallbacks[controller] = callbacks
        }
    }

    fun unregisterHostCallbacks(controller: DocumentElementInspectorController) {
        synchronized(hostCallbacks) {
            hostCallbacks.remove(controller)
        }
    }

    fun hostCallbacksFor(controller: DocumentElementInspectorController): StageHostCallbacks? =
        synchronized(hostCallbacks) { hostCallbacks[controller] }

    fun reservedIds(controller: DocumentElementInspectorController, slideId: String): Set<String> =
        hostCallbacksFor(controller)?.reservedElementIds?.invoke(slideId).orEmpty()

    fun isMacOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean {
        val lower = osName.lowercase()
        return "mac" in lower || "darwin" in lower
    }

    fun isPrimaryCommandDown(
        isCtrlPressed: Boolean,
        isMetaPressed: Boolean,
        osName: String = System.getProperty("os.name").orEmpty(),
    ): Boolean = if (isMacOs(osName)) isMetaPressed && !isCtrlPressed else isCtrlPressed && !isMetaPressed

    private fun clipboardFor(controller: DocumentElementInspectorController): NodeClipboard? =
        synchronized(nodeClipboards) {
            // Each open deck has a store of its own, so the elements stay when another program changes the deck's id.
            nodeClipboards[controller.store]?.takeIf { it.nodes.isNotEmpty() }
        }

    /** Whether [slide] can have elements of its own. A return slide draws those of its hub instead. */
    fun takesElements(slide: SlideSpec?): Boolean = slide?.reprise == null

    fun canPasteNodes(controller: DocumentElementInspectorController? = null, mediaCopied: Boolean? = null): Boolean =
        if (controller != null) {
            takesElements(controller.activeSlide()) &&
                (clipboardFor(controller) != null || (mediaCopied ?: isMediaCopiedLast(controller)))
        } else {
            synchronized(nodeClipboards) { nodeClipboards.values.any { it.nodes.isNotEmpty() } }
        }

    private fun isMediaCopiedLast(controller: DocumentElementInspectorController): Boolean =
        hostCallbacksFor(controller)?.media?.isMediaCopiedLast() == true

    fun clearNodeClipboardForTests() {
        synchronized(nodeClipboards) { nodeClipboards.clear() }
    }

    private fun resolveTargetIds(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>?,
    ): List<String> {
        val slide = controller.activeSlide() ?: return emptyList()
        val raw = if (overrideTargetIds != null) overrideTargetIds.toList() else controller.editTargetIds()
        val filtered = DocumentElementArrangeOps.topMostIds(slide, raw.toSet())
        return raw.filter { it in filtered && DocumentThemeResolver.findNode(slide.nodes, it) != null }
    }

    /**
     * The elements that Cut, Duplicate and Delete act on: those that the author named in
     * [overrideTargetIds], or the selected ones that the active build shows.
     */
    private fun resolveEditedIds(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>?,
    ): List<String> = resolveTargetIds(controller, overrideTargetIds ?: DocumentElementArrangeOps.presentTargetIds(controller).toSet())

    private fun collectNodesInPaintOrder(
        nodes: List<NodeSpec>,
        targetSet: Set<String>,
        out: MutableList<NodeSpec>,
    ) {
        for (node in nodes) {
            if (node.id in targetSet) {
                out += node
            } else if (node.children.isNotEmpty()) {
                collectNodesInPaintOrder(node.children, targetSet, out)
            }
        }
    }

    private fun stripFlowChildFramePositionPatches(node: NodeSpec): NodeSpec {
        if (node.builds.isEmpty()) return node
        var changed = false
        val cleaned = node.builds.map { build ->
            val change = build as? Build.Change ?: return@map build
            val rawFrame = change.set["frame"] as? JsonObject ?: return@map build
            if ("x" !in rawFrame && "y" !in rawFrame) return@map build
            changed = true
            val filteredFrame = buildJsonObject {
                for ((k, v) in rawFrame) {
                    if (k != "x" && k != "y") put(k, v)
                }
            }
            val nextSet = buildJsonObject {
                for ((k, v) in change.set) {
                    if (k == "frame") {
                        if (filteredFrame.isNotEmpty()) put("frame", filteredFrame)
                    } else {
                        put(k, v)
                    }
                }
            }
            // Keep the Build.Change entry even when nextSet is empty so its id, duration, delay,
            // path, and any downstream `after = "node#id"` sequencing references stay intact.
            change.copy(set = nextSet)
        }
        return if (changed) node.copy(builds = cleaned) else node
    }

    private fun normalizeNodeToStageCoordinates(
        controller: DocumentElementInspectorController,
        slide: SlideSpec,
        node: NodeSpec,
    ): NodeSpec {
        if (slide.nodes.any { it.id == node.id }) return node
        // A connector's ends and a mark's text place them. Their measured bounds are no frame to store,
        // and would count in the box that a paste centres on the pointer.
        if (node.frame == null && (node.connector != null || node.mark != null)) return node
        val parentOrigin = DocumentElementArrangeOps.parentContentStageOrigin(controller, node.id)
        // In a scaled or turned container, the copy goes where the stage shows the element.
        val drawnBox = DocumentElementArrangeOps.findAncestorChain(slide.nodes, node.id)?.let { controller.boxOutsideContainers(it) }
        val position = JsonMergePatch.resolveNodeAtBeat(node, controller.activeBeat).frame.explicitPosition
        val ox = if (drawnBox != null && position != null) drawnBox.left - position.x else parentOrigin.x.toDouble()
        val oy = if (drawnBox != null && position != null) drawnBox.top - position.y else parentOrigin.y.toDouble()
        if (DocumentElementArrangeOps.isFlowChild(slide, node.id)) {
            val inspected = drawnBox ?: controller.stageBoundsProvider?.invoke(node.id)
            val resolvedX = inspected?.left?.toDouble() ?: ox
            val resolvedY = inspected?.top?.toDouble() ?: oy
            val resolvedW = node.frame?.w ?: inspected?.width?.toDouble()
            val resolvedH = node.frame?.h ?: inspected?.height?.toDouble()
            val normalizedFrame = (node.frame ?: FrameSpec()).copy(
                x = round(resolvedX * 2.0) / 2.0,
                y = round(resolvedY * 2.0) / 2.0,
                w = resolvedW,
                h = resolvedH,
            )
            return stripFlowChildFramePositionPatches(node).copy(frame = normalizedFrame)
        }
        val shifted = DeckStructureEdits.offsetNodeFrame(node, ox, oy)
        val curFrame = shifted.frame
        if (curFrame?.x != null && curFrame.y != null) return shifted
        val inspected = drawnBox ?: controller.stageBoundsProvider?.invoke(node.id)
        val resolvedX = curFrame?.x ?: inspected?.left?.toDouble() ?: ox
        val resolvedY = curFrame?.y ?: inspected?.top?.toDouble() ?: oy
        val resolvedW = curFrame?.w ?: inspected?.width?.toDouble()
        val resolvedH = curFrame?.h ?: inspected?.height?.toDouble()
        val normalizedFrame = (curFrame ?: FrameSpec()).copy(
            x = round(resolvedX * 2.0) / 2.0,
            y = round(resolvedY * 2.0) / 2.0,
            w = resolvedW,
            h = resolvedH,
        )
        return shifted.copy(frame = normalizedFrame)
    }

    /**
     * The box of [nodeId] in its container, as the stage draws it on the active step. Without `x` and `y`
     * when the node has a position of its own, or when its container is a row or a column. `null` for a
     * connector or a mark, which other elements place.
     */
    private fun drawnFrameOf(controller: DocumentElementInspectorController, slide: SlideSpec, nodeId: String): FrameSpec? {
        if (controller.stageBoundsProvider?.invoke(nodeId) == null) return null
        val chain = DocumentElementArrangeOps.findAncestorChain(slide.nodes, nodeId) ?: return null
        val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), controller.activeBeat)
        if (node.connector != null || node.mark != null) return null
        val box = controller.alignedBoxInContainer(chain)
            ?: DocumentElementArrangeOps.nodeFrameBounds(controller, nodeId)?.translate(-DocumentElementArrangeOps.parentContentStageOrigin(controller, nodeId))
            ?: return null
        val aligned = node.frame.explicitPosition == null && !DocumentElementArrangeOps.isFlowChild(slide, nodeId)
        return FrameSpec(
            x = box.left.toDouble().takeIf { aligned },
            y = box.top.toDouble().takeIf { aligned },
            w = box.width.toDouble(),
            h = box.height.toDouble(),
        )
    }

    private fun drawnFramesOf(controller: DocumentElementInspectorController, slide: SlideSpec, nodeIds: Collection<String>): Map<String, FrameSpec> =
        nodeIds.mapNotNull { id -> drawnFrameOf(controller, slide, id)?.let { id to it } }.toMap()

    /**
     * A command calls this once it knows that it can run, before it reads the document. The typed value
     * then goes into a copy, and is an undo step of its own before the command's.
     *
     * Returns [targetIds] as they are after the save, see [idsAfterSave].
     */
    fun saveTypedValues(
        controller: DocumentElementInspectorController,
        targetIds: List<String> = emptyList(),
    ): List<String> {
        val save = hostCallbacksFor(controller)?.onSaveTypedValues ?: return targetIds
        return idsAfterSave(controller, targetIds, save)
    }

    /**
     * Runs [save], which saves the typed values, and returns [targetIds] as they are after it: a typed Id
     * renames its element. A save changes values only, so every element keeps its place in the tree.
     */
    fun idsAfterSave(controller: DocumentElementInspectorController, targetIds: List<String>, save: () -> Unit): List<String> {
        val before = idsInTreeOrder(controller.activeSlide()?.nodes.orEmpty())
        save()
        val idAfter = before.zip(idsInTreeOrder(controller.activeSlide()?.nodes.orEmpty())).toMap()
        return targetIds.map { idAfter[it] ?: it }
    }

    private fun idsInTreeOrder(nodes: List<NodeSpec>): List<String> = nodes.flatMap { listOf(it.id) + idsInTreeOrder(it.children) }

    fun copySelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        if (targetIds.isEmpty()) return false
        val targetSet = saveTypedValues(controller, targetIds).toSet()
        val slide = controller.activeSlide() ?: return false
        val markIds = CopiedMarks.of(slide, targetSet).ids
        val copiedIds = targetSet + markIds
        val inPaintOrder = ArrayList<NodeSpec>(copiedIds.size)
        collectNodesInPaintOrder(slide.nodes, copiedIds, inPaintOrder)
        val copied = inPaintOrder.map { normalizeNodeToStageCoordinates(controller, slide, it) }
        if (copied.isEmpty()) return false
        synchronized(nodeClipboards) {
            nodeClipboards[controller.store] = NodeClipboard(
                sourceSlideId = slide.id,
                nodes = copied,
                markIds = markIds,
                drawnFrames = drawnFramesOf(controller, slide, copied.map { it.id }),
                settings = DeckStructureEdits.copiedNodeSettings(controller.store.document, slide.id, copiedIds),
            )
        }
        hostCallbacksFor(controller)?.media?.onElementsCopied()
        return true
    }

    fun cutSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val idsBeforeSave = resolveEditedIds(controller, overrideTargetIds)
        if (idsBeforeSave.isEmpty()) return false
        val targetIds = saveTypedValues(controller, idsBeforeSave)
        if (!copySelectedNodes(controller, targetIds.toSet())) return false
        val slide = controller.activeSlide() ?: return false
        val label = if (targetIds.size == 1) "Cut ${controller.displayNameOf(targetIds.first())}" else "Cut ${targetIds.size} elements"
        // Deleting a text deletes its marks, but not one that moves to another text, which is cut too.
        val marks = CopiedMarks.of(slide, targetIds)
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            (targetIds + marks.removedByCut).fold(doc) { acc, id ->
                DeckStructureEdits.deleteNode(acc, slide.id, id, removeReferences = true)
            }
        }
        if (ok) {
            synchronized(nodeClipboards) {
                nodeClipboards.computeIfPresent(controller.store) { _, clipboard -> clipboard.copy(isCut = true) }
            }
            // Also drops the selected children of a removed container, which targetIds leaves out.
            controller.pruneMissingSelection()
        }
        return ok
    }

    /**
     * Pastes what was copied last: the media that another app copied, or the elements copied in Studio. Media
     * arrives later, when Studio has read it.
     */
    fun pasteNodes(
        controller: DocumentElementInspectorController,
        targetStagePoint: Offset? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val media = hostCallbacksFor(controller)?.media?.takeIf { it.isMediaCopiedLast() }
        val clipboard = clipboardFor(controller)
        if (media == null && clipboard == null) return false
        val slide = controller.activeSlide() ?: return false
        if (controller.refusePasteOnReturnSlide()) return false
        if (media != null) return media.pasteMedia(targetStagePoint)
        if (clipboard == null) return false
        fun notice(text: String) = PasteNotice(text, slide.id, controller.selectedNodeIds, controller.store.revision)
        saveTypedValues(controller)
        controller.yieldStageSession()
        val slidesBefore = clipboard.slidesBeforePastes[slide.id].orEmpty()
        val prevCount = slidesBefore.indexOfFirst { it === slide }.takeIf { it >= 0 } ?: slidesBefore.size
        val sameSlide = clipboard.sourceSlideId == slide.id
        // While nothing is in the place of the cut elements, a paste on their slide goes there.
        val inPlaceIds = idsInTreeOrder(clipboard.nodes.filter { it.id !in clipboard.markIds }) + clipboard.putBackIds
        val goesBack = clipboard.isCut && sameSlide && idsInTreeOrder(slide.nodes).none { it in inPlaceIds }
        // Only the first paste brings the same elements back, with their ids and settings. Later ones are copies.
        // After Undo of that paste, the next one is the first again.
        val isReturnUndone = controller.store.document === clipboard.documentBeforeReturn
        val isSameElement = goesBack && (clipboard.putBackIds.isEmpty() || isReturnUndone)
        val staysInPlace = goesBack || targetStagePoint != null
        // On the slide of the copied elements every paste moves. On another slide the first one goes to the same place.
        val firstPaste = if (sameSlide && !staysInPlace) 1 else 0
        val stagePt = targetStagePoint?.let { it.x.toDouble() to it.y.toDouble() }
        var createdIds: List<String> = emptyList()
        var documentBeforePaste: DeckDocument? = null
        var noticeText: String? = null
        val reservedIds = reservedIds(controller, slide.id)
        val copied = clipboard.nodes.filter { it.id !in clipboard.markIds }
        fun pastedInto(doc: DeckDocument): Pair<DeckDocument, List<String>> {
            val shift = DeckStructureEdits.pasteShift(
                document = doc,
                slideId = slide.id,
                nodes = clipboard.nodes,
                drawnFrames = clipboard.drawnFrames,
                targetBeat = controller.activeBeat,
                paste = if (staysInPlace) 0 else prevCount + firstPaste,
                firstPaste = firstPaste,
            )
            return DeckStructureEdits.insertCopiedNodes(
                document = doc,
                slideId = slide.id,
                nodes = clipboard.nodes,
                offsetX = shift.x,
                offsetY = shift.y,
                targetStagePoint = stagePt,
                sourceSlideId = clipboard.sourceSlideId,
                reservedIds = reservedIds,
                keepReservedIds = isSameElement,
                targetBeat = controller.activeBeat,
                drawnFrames = clipboard.drawnFrames,
                settings = clipboard.settings,
                markIds = clipboard.markIds,
            )
        }
        // The undo label counts what arrives, so the paste is made before the edit opens.
        val before = controller.store.document
        val ready = pastedInto(before)
        val label = if (ready.second.size == 1) "Paste element" else "Paste ${ready.second.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val (updated, ids) = if (doc === before) ready else pastedInto(doc)
            createdIds = ids
            documentBeforePaste = doc
            noticeText = pasteNoticeText(copied, updated.slides.first { it.id == slide.id }.nodes.filter { it.id in ids })
            updated
        }
        if (ok && createdIds.isNotEmpty()) {
            val slideBefore = if (goesBack) null else documentBeforePaste?.slides?.firstOrNull { it.id == slide.id }
            val counted = slidesBefore.take(prevCount) + listOfNotNull(slideBefore)
            synchronized(nodeClipboards) {
                nodeClipboards[controller.store] = clipboard.copy(
                    slidesBeforePastes = clipboard.slidesBeforePastes + (slide.id to counted),
                    putBackIds = if (goesBack) createdIds.toSet() else clipboard.putBackIds,
                    documentBeforeReturn = if (isSameElement) documentBeforePaste else clipboard.documentBeforeReturn,
                )
            }
            controller.selectNodes(createdIds.toSet(), primaryId = createdIds.first())
        }
        // An edit that the store refused is explained elsewhere.
        controller.pasteNotice = noticeText?.takeIf { ok || createdIds.isEmpty() }
            ?.let(::notice)
        return ok && createdIds.isNotEmpty()
    }

    fun deleteSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val idsBeforeSave = resolveEditedIds(controller, overrideTargetIds)
        if (idsBeforeSave.isEmpty()) return false
        val targetIds = saveTypedValues(controller, idsBeforeSave)
        val label = if (targetIds.size == 1) "Delete ${controller.displayNameOf(targetIds.first())}" else "Delete ${targetIds.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            targetIds.fold(doc) { acc, id ->
                DeckStructureEdits.deleteNode(acc, slide.id, id, removeReferences = true)
            }
        }
        // Also drops the selected children of a removed container, which targetIds leaves out.
        if (ok) controller.pruneMissingSelection()
        return ok
    }

    fun duplicateSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val idsBeforeSave = resolveEditedIds(controller, overrideTargetIds)
        if (idsBeforeSave.isEmpty()) return false
        val targetIds = saveTypedValues(controller, idsBeforeSave)
        var createdIds: List<String> = emptyList()
        val reservedIds = reservedIds(controller, slide.id)
        val drawnFrames = controller.activeSlide()?.let { drawnFramesOf(controller, it, targetIds) }.orEmpty()
        val label = if (targetIds.size == 1) "Duplicate ${controller.displayNameOf(targetIds.first())}" else "Duplicate ${targetIds.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val (updated, ids) = DeckStructureEdits.duplicateNodes(
                document = doc,
                slideId = slide.id,
                nodeIds = targetIds,
                offsetX = 24.0,
                offsetY = 24.0,
                reservedIds = reservedIds,
                drawnFrames = drawnFrames,
            )
            createdIds = ids
            updated
        }
        if (ok && createdIds.isNotEmpty()) {
            val primarySource = controller.selectedNodeId?.takeIf { it in targetIds } ?: targetIds.first()
            controller.recordDuplicate(createdIds, targetIds, primarySource)
            controller.selectNodes(createdIds.toSet(), primaryId = createdIds.first())
        }
        return ok
    }

    fun insertNode(
        controller: DocumentElementInspectorController,
        kind: InsertElementKind,
        targetStagePoint: Offset? = null,
        imageSrc: String? = null,
        targetSlideId: String? = null,
    ): String? {
        if (controller.store.isReadOnly) return null
        val slide = if (targetSlideId != null) {
            controller.store.document.slides.firstOrNull { it.id == targetSlideId }
        } else {
            controller.activeSlide()
        } ?: return null
        if (!takesElements(slide)) return null
        val resolvedImageSrc = if (kind == InsertElementKind.Image) {
            imageSrc?.trim()?.takeIf { it.isNotEmpty() }
                ?: hostCallbacksFor(controller)?.onPickImageAsset?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
        } else {
            null
        }
        saveTypedValues(controller)
        val reservedIds = reservedIds(controller, slide.id)
        var createdId: String? = null
        val label = when (kind) {
            InsertElementKind.Text -> "Insert text"
            InsertElementKind.Shape -> "Insert shape"
            InsertElementKind.Image -> "Insert image"
        }
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val (updated, id) = DeckStructureEdits.insertNode(
                document = doc,
                slideId = slide.id,
                kind = kind,
                centerX = targetStagePoint?.x?.toDouble(),
                centerY = targetStagePoint?.y?.toDouble(),
                imageSrc = resolvedImageSrc,
                reservedIds = reservedIds,
            )
            createdId = id
            updated
        }
        val newId = createdId
        if (ok && newId != null) {
            if (controller.activeSlide()?.id == slide.id) {
                controller.selectNode(newId)
                // A new text box starts in in-place editing with its placeholder selected, as in Keynote.
                if (kind == InsertElementKind.Text) controller.startInlineTextEdit(newId, selectAll = true)
            }
            return newId
        }
        return null
    }

    /**
     * Whether [node] is on the stage at the active build, with every container around it. A loupe always is:
     * only its lens enters and exits.
     */
    private fun isShown(controller: DocumentElementInspectorController, node: NodeSpec): Boolean {
        val chain = controller.activeSlide()?.let { DocumentElementArrangeOps.findAncestorChain(it.nodes, node.id) } ?: listOf(node)
        return chain.all { it.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtBeat(it, controller.activeBeat) }
    }

    private fun canStep(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>?,
        forward: Boolean,
        isShown: (NodeSpec) -> Boolean,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        return DeckStructureEdits.canStepNodes(slide.nodes, resolveTargetIds(controller, overrideTargetIds).toSet(), forward, isShown)
    }

    fun canBringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = canStep(controller, overrideTargetIds, forward = true) { isShown(controller, it) }

    fun canSendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = canStep(controller, overrideTargetIds, forward = false) { isShown(controller, it) }

    /** Bring to Front also passes the elements that this build does not show, so it counts them. */
    fun canBringSelectedNodesToFront(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = canStep(controller, overrideTargetIds, forward = true) { true }

    /** Send to Back also passes the elements that this build does not show, so it counts them. */
    fun canSendSelectedNodesToBack(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean = canStep(controller, overrideTargetIds, forward = false) { true }

    /** Moves the selection past the next sibling that this build shows, so each press changes what the stage shows. */
    fun bringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canBringSelectedNodesForward(controller, overrideTargetIds)) return false
        val targetSet = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds)).toSet()
        val slide = controller.activeSlide() ?: return false
        return controller.applyMutation("Bring forward", useActiveGesture = false) { doc ->
            DeckStructureEdits.bringNodesForward(doc, slide.id, targetSet) { isShown(controller, it) }
        }
    }

    /** The opposite of [bringSelectedNodesForward]. */
    fun sendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canSendSelectedNodesBackward(controller, overrideTargetIds)) return false
        val targetSet = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds)).toSet()
        val slide = controller.activeSlide() ?: return false
        return controller.applyMutation("Send backward", useActiveGesture = false) { doc ->
            DeckStructureEdits.sendNodesBackward(doc, slide.id, targetSet) { isShown(controller, it) }
        }
    }

    /** Brings the selection in front of everything else in its group; `false` when it is already there. */
    fun bringSelectedNodesToFront(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canBringSelectedNodesToFront(controller, overrideTargetIds)) return false
        val targetSet = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds)).toSet()
        val slide = controller.activeSlide() ?: return false
        return controller.applyMutation("Bring to front", useActiveGesture = false) { doc ->
            DeckStructureEdits.bringNodesToFront(doc, slide.id, targetSet)
        }
    }

    /** Sends the selection behind everything else in its group; `false` when it is already there. */
    fun sendSelectedNodesToBack(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canSendSelectedNodesToBack(controller, overrideTargetIds)) return false
        val targetSet = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds)).toSet()
        val slide = controller.activeSlide() ?: return false
        return controller.applyMutation("Send to back", useActiveGesture = false) { doc ->
            DeckStructureEdits.sendNodesToBack(doc, slide.id, targetSet)
        }
    }

    /** Whether the selection can go into one group that looks the same on every step; see [NodeGroupEdits.group]. */
    fun canGroupSelectedNodes(controller: DocumentElementInspectorController, overrideTargetIds: Set<String>? = null): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        if (targetIds.size < 2) return false
        return NodeGroupEdits.canGroup(controller.store.document, slide.id, targetIds.toSet(), drawnFramesOf(controller, slide, targetIds))
    }

    /** Whether every selected element is a group that can be taken apart; see [NodeGroupEdits.ungroup]. */
    fun canUngroupSelectedNodes(controller: DocumentElementInspectorController, overrideTargetIds: Set<String>? = null): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        return NodeGroupEdits.canUngroup(controller.store.document, slide.id, targetIds.toSet(), drawnFramesOf(controller, slide, childIdsOf(slide, targetIds)))
    }

    private fun childIdsOf(slide: SlideSpec, nodeIds: Collection<String>): List<String> {
        fun find(nodes: List<NodeSpec>): List<String> =
            nodes.flatMap { node -> node.children.map { it.id }.takeIf { node.id in nodeIds }.orEmpty() + find(node.children) }
        return find(slide.nodes)
    }

    /** Puts the selection into a new group and selects the group. */
    fun groupSelectedNodes(controller: DocumentElementInspectorController, overrideTargetIds: Set<String>? = null): Boolean {
        if (!canGroupSelectedNodes(controller, overrideTargetIds)) return false
        val targetIds = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds))
        val slide = controller.activeSlide() ?: return false
        val drawnFrames = drawnFramesOf(controller, slide, targetIds)
        val reservedIds = reservedIds(controller, slide.id)
        var groupId: String? = null
        val ok = controller.applyMutation("Group", useActiveGesture = false) { doc ->
            val (updated, id) = NodeGroupEdits.group(doc, slide.id, targetIds.toSet(), drawnFrames, reservedIds) ?: return@applyMutation doc
            groupId = id
            updated
        }
        val created = groupId?.takeIf { ok } ?: return false
        controller.selectNode(created)
        return true
    }

    /** Takes the selected groups apart and selects the elements that were in them. */
    fun ungroupSelectedNodes(controller: DocumentElementInspectorController, overrideTargetIds: Set<String>? = null): Boolean {
        if (!canUngroupSelectedNodes(controller, overrideTargetIds)) return false
        val targetIds = saveTypedValues(controller, resolveTargetIds(controller, overrideTargetIds))
        val slide = controller.activeSlide() ?: return false
        val drawnFrames = drawnFramesOf(controller, slide, childIdsOf(slide, targetIds))
        var childIds: List<String> = emptyList()
        val ok = controller.applyMutation("Ungroup", useActiveGesture = false) { doc ->
            val (updated, ids) = NodeGroupEdits.ungroup(doc, slide.id, targetIds.toSet(), drawnFrames) ?: return@applyMutation doc
            childIds = ids
            updated
        }
        if (!ok || childIds.isEmpty()) return false
        controller.selectNodes(childIds.toSet(), primaryId = childIds.first())
        return true
    }

    /**
     * Cut, Duplicate and Delete act on [editedNodeIds], the other commands on [targetNodeIds]. Their keys
     * leave an element alone that the active build does not show, so they have no shortcut on such elements.
     */
    fun buildNodeContextMenuEntries(
        controller: DocumentElementInspectorController,
        targetNodeIds: Set<String>,
        pasteTargetPoint: Offset?,
        editedNodeIds: Set<String> = targetNodeIds,
    ): List<CiacolaContextMenuEntry> {
        val readOnly = controller.store.isReadOnly
        val slide = controller.activeSlide()
        val primaryId = controller.selectedNodeId?.takeIf { it in targetNodeIds } ?: targetNodeIds.firstOrNull()
        val singleTextId = primaryId?.takeIf { targetNodeIds.size == 1 }?.let { id ->
            val base = slide?.let { DocumentThemeResolver.findNode(it.nodes, id) }
            val resolved = base?.let { JsonMergePatch.resolveNodeAtBeat(it, controller.activeBeat) }
            if (slide != null && resolved?.text != null && DocumentElementArrangeOps.isPresentOnBeat(slide, id, controller.activeBeat)) id else null
        }
        val callbacks = hostCallbacksFor(controller)
        val showsEdited = slide != null && editedNodeIds.any { DocumentElementArrangeOps.isPresentOnBeat(slide, it, controller.activeBeat) }
        fun editShortcut(action: JewelAction): String? = if (showsEdited) StudioKeymap.Default.shortcutText(action) else null

        val clipboardSection = buildList {
            if (!readOnly) {
                add(
                    CiacolaContextMenuEntry.Action(
                        label = "Cut",
                        shortcutHint = editShortcut(StudioActions.CutElements),
                    ) { cutSelectedNodes(controller, editedNodeIds) },
                )
            }
            add(
                CiacolaContextMenuEntry.Action(
                    label = "Copy",
                    shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.CopyElements),
                ) { copySelectedNodes(controller, targetNodeIds) },
            )
            if (!readOnly && canPasteNodes(controller)) {
                add(
                    CiacolaContextMenuEntry.Action(
                        label = "Paste",
                        shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.PasteElements),
                    ) { pasteNodes(controller, pasteTargetPoint) },
                )
            }
        }
        val lifecycleSection = if (!readOnly) {
            listOf(
                CiacolaContextMenuEntry.Action(
                    label = "Duplicate",
                    shortcutHint = editShortcut(StudioActions.DuplicateElements),
                ) { duplicateSelectedNodes(controller, editedNodeIds) },
                CiacolaContextMenuEntry.Action(
                    label = "Delete",
                    shortcutHint = editShortcut(StudioActions.DeleteElements),
                ) { deleteSelectedNodes(controller, editedNodeIds) },
            )
        } else {
            emptyList()
        }
        val orderSection = if (!readOnly) {
            buildList {
                if (canBringSelectedNodesForward(controller, targetNodeIds)) {
                    add(
                        CiacolaContextMenuEntry.Action(
                            label = "Bring Forward",
                            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.BringElementsForward),
                        ) { bringSelectedNodesForward(controller, targetNodeIds) },
                    )
                }
                if (canSendSelectedNodesBackward(controller, targetNodeIds)) {
                    add(
                        CiacolaContextMenuEntry.Action(
                            label = "Send Backward",
                            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.SendElementsBackward),
                        ) { sendSelectedNodesBackward(controller, targetNodeIds) },
                    )
                }
            }
        } else {
            emptyList()
        }
        val groupSection = buildList {
            if (canGroupSelectedNodes(controller, targetNodeIds)) {
                add(CiacolaContextMenuEntry.Action("Group") { groupSelectedNodes(controller, targetNodeIds) })
            }
            if (canUngroupSelectedNodes(controller, targetNodeIds)) {
                add(CiacolaContextMenuEntry.Action("Ungroup") { ungroupSelectedNodes(controller, targetNodeIds) })
            }
        }
        val authoringSection = if (!readOnly) {
            buildList {
                if (singleTextId != null) {
                    add(
                        CiacolaContextMenuEntry.Action(
                            label = "Edit Text",
                            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.EditText),
                        ) { controller.startInlineTextEdit(singleTextId) },
                    )
                    for ((title, action, style) in listOf(
                        Triple("Add Highlight", StudioActions.AddHighlight, MarkStyles.HIGHLIGHTER),
                        Triple("Add Underline", StudioActions.AddUnderline, MarkStyles.UNDERLINE),
                    )) {
                        add(
                            CiacolaContextMenuEntry.Action(
                                label = title,
                                shortcutHint = StudioKeymap.Default.shortcutText(action),
                            ) { DocumentMarkOps.addMark(controller, style, singleTextId) },
                        )
                    }
                }
                val onAddAnimation = callbacks?.onAddAnimation
                if (primaryId != null && onAddAnimation != null) {
                    add(
                        CiacolaContextMenuEntry.Action(
                            label = "Add Animation…",
                            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.AddAnimation),
                        ) { onAddAnimation(primaryId) },
                    )
                }
            }
        } else {
            emptyList()
        }

        // Asking the agent edits nothing here, so a read-only deck offers it too: the agent edits
        // the file, not Studio. On an element of a multi-selection the menu acts on the whole
        // selection, so the request is about every selected element, primary first.
        val askIds = listOfNotNull(primaryId) + targetNodeIds.filter { it != primaryId }
        val agentSection = listOfNotNull(askAgentContextMenuEntry(callbacks?.onAskAgent, askIds))

        return joinContextMenuSections(listOf(clipboardSection, lifecycleSection, orderSection, groupSection, authoringSection, agentSection))
    }

    fun buildCanvasContextMenuEntries(
        controller: DocumentElementInspectorController,
        stagePoint: Offset?,
    ): List<CiacolaContextMenuEntry> {
        val callbacks = hostCallbacksFor(controller)
        // The host's slide menu knows what a read-only deck can still do, such as Copy Slide.
        if (controller.store.isReadOnly) return callbacks?.slideMenuEntries?.invoke().orEmpty()
        val clipboardSection = if (canPasteNodes(controller)) {
            listOf(
                CiacolaContextMenuEntry.Action(
                    label = "Paste",
                    shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.PasteElements),
                ) { pasteNodes(controller, stagePoint) },
            )
        } else {
            emptyList()
        }
        val insertElementSection = buildList {
            if (!takesElements(controller.activeSlide())) return@buildList
            add(CiacolaContextMenuEntry.Action("Insert Text") { insertNode(controller, InsertElementKind.Text, stagePoint) })
            add(CiacolaContextMenuEntry.Action("Insert Shape") { insertNode(controller, InsertElementKind.Shape, stagePoint) })
            if (callbacks?.onInsertImage != null || callbacks?.onPickImageAsset != null) {
                add(
                    CiacolaContextMenuEntry.Action("Insert Image\u2026") {
                        val onInsertImage = callbacks.onInsertImage
                        if (onInsertImage != null) {
                            onInsertImage(stagePoint)
                        } else {
                            insertNode(controller, InsertElementKind.Image, stagePoint)
                        }
                    },
                )
            }
        }
        // The host's slide operations carry their own dividers, so they join as one section.
        val insertSlideSection = callbacks?.slideMenuEntries?.invoke()
            ?: callbacks?.onInsertSlide?.let { onInsertSlide ->
                listOf(CiacolaContextMenuEntry.Action("Insert Slide") { onInsertSlide() })
            }.orEmpty()
        return joinContextMenuSections(listOf(clipboardSection, insertElementSection, insertSlideSection))
    }

    fun buildNodeContextMenuItems(
        controller: DocumentElementInspectorController,
        targetNodeIds: Set<String>,
        pasteTargetPoint: Offset?,
    ): List<ContextMenuItem> = buildNodeContextMenuEntries(controller, targetNodeIds, pasteTargetPoint)
        .filterIsInstance<CiacolaContextMenuEntry.Action>()
        .map { ContextMenuItem(it.label, it.onClick) }

    fun buildCanvasContextMenuItems(
        controller: DocumentElementInspectorController,
        stagePoint: Offset?,
    ): List<ContextMenuItem> = buildCanvasContextMenuEntries(controller, stagePoint)
        .filterIsInstance<CiacolaContextMenuEntry.Action>()
        .map { ContextMenuItem(it.label, it.onClick) }
}

/** What the selection lets the stage keys do; the keys themselves are keymap bindings ([elementStageBindings]). */
internal object DocumentElementInspectorKeys {

    /**
     * The one selected text element that Enter would edit in place, present on this build, or `null`
     * while the deck is read-only, a text field holds the keyboard or the selection is anything else.
     * [evenReadOnly] finds it in a read-only deck too, where Enter explains why it does not edit.
     */
    fun inlineEditableSelectionId(controller: DocumentElementInspectorController, evenReadOnly: Boolean = false): String? {
        if (controller.store.isReadOnly && !evenReadOnly) return null
        if (controller.inlineEditingNodeId != null || controller.textInputHasFocus) return null
        val id = controller.selectedNodeIds.singleOrNull() ?: return null
        val slide = controller.activeSlide() ?: return null
        val base = DocumentThemeResolver.findNode(slide.nodes, id) ?: return null
        if (!DocumentElementArrangeOps.isPresentOnBeat(slide, id, controller.activeBeat)) return null
        return id.takeIf { JsonMergePatch.resolveNodeAtBeat(base, controller.activeBeat).text?.value?.plainText != null }
    }

    /**
     * Whether the arrow keys nudge the selection: something positionable is selected on this build,
     * the deck is writable and no text field holds the keyboard. Otherwise the arrows are left alone.
     */
    fun canNudge(controller: DocumentElementInspectorController): Boolean {
        if (controller.textInputHasFocus || controller.inlineEditingNodeId != null) return false
        if (controller.selectedNodeIds.isEmpty() || controller.store.isReadOnly) return false
        // Nothing positionable is selected on this build: leave the arrows to slide navigation.
        return DocumentElementArrangeOps.presentTargetIds(controller).any { DocumentElementArrangeOps.canMove(controller, it) }
    }
}

/** Clamps and steps a declared float specimen parameter to its range and step. */
internal fun steppedFloatParam(spec: ParamSpec.FloatParam, rawValue: Float): Float {
    val clamped = rawValue.coerceIn(spec.range.start, spec.range.endInclusive)
    return spec.step?.takeIf { it > 0f }?.let { step ->
        val steps = ((clamped - spec.range.start) / step).roundToInt()
        (spec.range.start + steps * step).coerceIn(spec.range.start, spec.range.endInclusive)
    } ?: clamped
}

/** Clamps and steps a declared int specimen parameter to its range and step. */
internal fun steppedIntParam(spec: ParamSpec.IntParam, rawValue: Int): Int {
    val clamped = rawValue.coerceIn(spec.range.first, spec.range.last)
    if (spec.step <= 1) return clamped
    val steps = ((clamped - spec.range.first).toDouble() / spec.step).roundToInt()
    return (spec.range.first + steps * spec.step).coerceIn(spec.range.first, spec.range.last)
}
