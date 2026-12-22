package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.SlideSpec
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

/**
 * Clipboard, element/slide authoring, context-menu, and shortcut helpers backing
 * [DocumentElementArrangeOps].
 */
internal object DocumentElementAuthoringOps {

    private data class NodeClipboard(
        val documentId: String,
        val sourceSlideId: String,
        val nodes: List<NodeSpec>,
        val pasteCountsBySlideId: Map<String, Int> = emptyMap(),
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
            nodeClipboards[controller.store]?.takeIf {
                it.documentId == controller.store.document.id && it.nodes.isNotEmpty()
            }
        }

    fun canPasteNodes(controller: DocumentElementInspectorController? = null): Boolean =
        if (controller != null) {
            clipboardFor(controller) != null
        } else {
            synchronized(nodeClipboards) { nodeClipboards.values.any { it.nodes.isNotEmpty() } }
        }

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
        val parentOrigin = DocumentElementArrangeOps.parentContentStageOrigin(controller, node.id)
        val ox = parentOrigin.x.toDouble()
        val oy = parentOrigin.y.toDouble()
        if (DocumentElementArrangeOps.isFlowChild(slide, node.id)) {
            val inspected = controller.stageBoundsProvider?.invoke(node.id)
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
        val inspected = controller.stageBoundsProvider?.invoke(node.id)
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

    fun copySelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        if (targetSet.isEmpty()) return false
        val inPaintOrder = ArrayList<NodeSpec>(targetSet.size)
        collectNodesInPaintOrder(slide.nodes, targetSet, inPaintOrder)
        val copied = inPaintOrder.map { normalizeNodeToStageCoordinates(controller, slide, it) }
        if (copied.isEmpty()) return false
        synchronized(nodeClipboards) {
            nodeClipboards[controller.store] = NodeClipboard(
                documentId = controller.store.document.id,
                sourceSlideId = slide.id,
                nodes = copied,
                pasteCountsBySlideId = emptyMap(),
            )
        }
        return true
    }

    fun cutSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        if (!copySelectedNodes(controller, overrideTargetIds)) return false
        val slide = controller.activeSlide() ?: return false
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        if (targetIds.isEmpty()) return false
        val label = if (targetIds.size == 1) "Cut ${controller.displayNameOf(targetIds.first())}" else "Cut ${targetIds.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            targetIds.fold(doc) { acc, id ->
                DeckStructureEdits.deleteNode(acc, slide.id, id, removeReferences = true)
            }
        }
        if (ok) {
            val remaining = controller.selectedNodeIds - targetIds.toSet()
            controller.selectNodes(remaining, primaryId = remaining.lastOrNull())
        }
        return ok
    }

    fun pasteNodes(
        controller: DocumentElementInspectorController,
        targetStagePoint: Offset? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val clipboard = clipboardFor(controller) ?: return false
        val slide = controller.activeSlide() ?: return false
        val prevCount = clipboard.pasteCountsBySlideId[slide.id] ?: 0
        val nextCount = prevCount + 1
        val sameSlide = clipboard.sourceSlideId == slide.id
        // Same-slide shortcut paste offsets on every paste; cross-slide lands once cleanly then cascades +24 per repeat.
        val stepMultiplier = if (sameSlide) nextCount else prevCount
        val stepOffset = if (targetStagePoint == null) 24.0 * stepMultiplier else 0.0
        val stagePt = targetStagePoint?.let { it.x.toDouble() to it.y.toDouble() }
        var createdIds: List<String> = emptyList()
        val label = if (clipboard.nodes.size == 1) "Paste element" else "Paste ${clipboard.nodes.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val (updated, ids) = DeckStructureEdits.insertCopiedNodes(
                document = doc,
                slideId = slide.id,
                nodes = clipboard.nodes,
                offsetX = stepOffset,
                offsetY = stepOffset,
                targetStagePoint = stagePt,
            )
            createdIds = ids
            updated
        }
        if (ok && createdIds.isNotEmpty()) {
            synchronized(nodeClipboards) {
                nodeClipboards[controller.store] = clipboard.copy(
                    pasteCountsBySlideId = clipboard.pasteCountsBySlideId + (slide.id to nextCount),
                )
            }
            controller.selectNodes(createdIds.toSet(), primaryId = createdIds.first())
        }
        return ok && createdIds.isNotEmpty()
    }

    fun deleteSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        if (targetIds.isEmpty()) return false
        val label = if (targetIds.size == 1) "Delete ${controller.displayNameOf(targetIds.first())}" else "Delete ${targetIds.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            targetIds.fold(doc) { acc, id ->
                DeckStructureEdits.deleteNode(acc, slide.id, id, removeReferences = true)
            }
        }
        if (ok) {
            val remaining = controller.selectedNodeIds - targetIds.toSet()
            controller.selectNodes(remaining, primaryId = remaining.lastOrNull())
        }
        return ok
    }

    fun duplicateSelectedNodes(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetIds = resolveTargetIds(controller, overrideTargetIds)
        if (targetIds.isEmpty()) return false
        var createdIds: List<String> = emptyList()
        val label = if (targetIds.size == 1) "Duplicate ${controller.displayNameOf(targetIds.first())}" else "Duplicate ${targetIds.size} elements"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val (updated, ids) = DeckStructureEdits.duplicateNodes(
                document = doc,
                slideId = slide.id,
                nodeIds = targetIds,
                offsetX = 24.0,
                offsetY = 24.0,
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
        val resolvedImageSrc = if (kind == InsertElementKind.Image) {
            imageSrc?.trim()?.takeIf { it.isNotEmpty() }
                ?: hostCallbacksFor(controller)?.onPickImageAsset?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
        } else {
            null
        }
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

    fun canBringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        if (targetSet.isEmpty()) return false
        fun canMove(nodes: List<NodeSpec>): Boolean {
            for (i in 0 until nodes.lastIndex) {
                if (nodes[i].id in targetSet && nodes[i + 1].id !in targetSet) return true
            }
            return nodes.any { canMove(it.children) }
        }
        return canMove(slide.nodes)
    }

    fun canSendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (controller.store.isReadOnly) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        if (targetSet.isEmpty()) return false
        fun canMove(nodes: List<NodeSpec>): Boolean {
            for (i in 1..nodes.lastIndex) {
                if (nodes[i].id in targetSet && nodes[i - 1].id !in targetSet) return true
            }
            return nodes.any { canMove(it.children) }
        }
        return canMove(slide.nodes)
    }

    fun bringSelectedNodesForward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canBringSelectedNodesForward(controller, overrideTargetIds)) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        return controller.applyMutation("Bring forward", useActiveGesture = false) { doc ->
            DeckStructureEdits.bringNodesForward(doc, slide.id, targetSet)
        }
    }

    fun sendSelectedNodesBackward(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canSendSelectedNodesBackward(controller, overrideTargetIds)) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        return controller.applyMutation("Send backward", useActiveGesture = false) { doc ->
            DeckStructureEdits.sendNodesBackward(doc, slide.id, targetSet)
        }
    }

    /** Brings the selection in front of everything else in its group; `false` when it is already there. */
    fun bringSelectedNodesToFront(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        // A node that can move one step forward can move to the front, and the other way round.
        if (!canBringSelectedNodesForward(controller, overrideTargetIds)) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        return controller.applyMutation("Bring to front", useActiveGesture = false) { doc ->
            DeckStructureEdits.bringNodesToFront(doc, slide.id, targetSet)
        }
    }

    /** Sends the selection behind everything else in its group; `false` when it is already there. */
    fun sendSelectedNodesToBack(
        controller: DocumentElementInspectorController,
        overrideTargetIds: Set<String>? = null,
    ): Boolean {
        if (!canSendSelectedNodesBackward(controller, overrideTargetIds)) return false
        val slide = controller.activeSlide() ?: return false
        val targetSet = resolveTargetIds(controller, overrideTargetIds).toSet()
        return controller.applyMutation("Send to back", useActiveGesture = false) { doc ->
            DeckStructureEdits.sendNodesToBack(doc, slide.id, targetSet)
        }
    }

    fun handleShortcut(
        controller: DocumentElementInspectorController,
        key: Key,
        isCtrlPressed: Boolean,
        isMetaPressed: Boolean,
        isShiftPressed: Boolean,
        isAltPressed: Boolean,
        isStageFocused: Boolean,
        textInputHasFocus: Boolean,
        osName: String,
        onAddAnimation: ((String) -> Unit)?,
    ): Boolean {
        if (textInputHasFocus || controller.textInputHasFocus || controller.inlineEditingNodeId != null) return false
        if (!isStageFocused || isAltPressed) return false

        val primaryCmd = isPrimaryCommandDown(isCtrlPressed, isMetaPressed, osName)
        if (!isCtrlPressed && !isMetaPressed && !isShiftPressed && (key == Key.Delete || key == Key.Backspace)) {
            return deleteSelectedNodes(controller)
        }
        if (primaryCmd && !isShiftPressed) {
            return when (key) {
                Key.D -> duplicateSelectedNodes(controller)
                Key.C -> copySelectedNodes(controller)
                Key.X -> cutSelectedNodes(controller)
                Key.V -> pasteNodes(controller)
                Key.RightBracket -> bringSelectedNodesForward(controller)
                Key.LeftBracket -> sendSelectedNodesBackward(controller)
                else -> false
            }
        }
        if (primaryCmd && isShiftPressed && key == Key.A) {
            val targetId = controller.selectedNodeId ?: return false
            if (controller.store.isReadOnly) return false
            val cb = onAddAnimation ?: return false
            cb(targetId)
            return true
        }
        return false
    }

    fun buildNodeContextMenuEntries(
        controller: DocumentElementInspectorController,
        targetNodeIds: Set<String>,
        pasteTargetPoint: Offset?,
    ): List<CiacolaContextMenuEntry> {
        val readOnly = controller.store.isReadOnly
        val slide = controller.activeSlide()
        val primaryId = controller.selectedNodeId?.takeIf { it in targetNodeIds } ?: targetNodeIds.firstOrNull()
        val singleTextId = primaryId?.takeIf { targetNodeIds.size == 1 }?.let { id ->
            val base = slide?.let { DocumentThemeResolver.findNode(it.nodes, id) }
            val resolved = base?.let { JsonMergePatch.resolveNodeAtBeat(it, controller.activeBeat) }
            if (resolved?.text != null && JsonMergePatch.isNodePresentAtBeat(base, controller.activeBeat)) id else null
        }
        val callbacks = hostCallbacksFor(controller)

        val clipboardSection = buildList {
            if (!readOnly) {
                add(
                    CiacolaContextMenuEntry.Action(
                        label = "Cut",
                        shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.CutElements),
                    ) { cutSelectedNodes(controller, targetNodeIds) },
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
                    shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.DuplicateElements),
                ) { duplicateSelectedNodes(controller, targetNodeIds) },
                CiacolaContextMenuEntry.Action(
                    label = "Delete",
                    shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.DeleteElements),
                ) { deleteSelectedNodes(controller, targetNodeIds) },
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

        return joinContextMenuSections(listOf(clipboardSection, lifecycleSection, orderSection, authoringSection, agentSection))
    }

    fun buildCanvasContextMenuEntries(
        controller: DocumentElementInspectorController,
        stagePoint: Offset?,
    ): List<CiacolaContextMenuEntry> {
        if (controller.store.isReadOnly) return emptyList()
        val callbacks = hostCallbacksFor(controller)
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

/** Keyboard routing for the Design inspector and stage direct-edit overlay. */
internal object DocumentElementInspectorKeys {

    private val arrowKeys = setOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)

    fun handleKeyEvent(
        controller: DocumentElementInspectorController,
        ev: KeyEvent,
        allowInlineEnter: Boolean = false,
        isStageFocused: Boolean = DocumentElementArrangeOps.hostCallbacksFor(controller)?.isStageFocused?.invoke() ?: false,
        osName: String = System.getProperty("os.name").orEmpty(),
        allowNudge: Boolean = true,
    ): Boolean {
        if (ev.type == KeyEventType.KeyUp) {
            if (controller.swallowNextEnterKeyUp && ev.key.isEnterKey()) {
                controller.swallowNextEnterKeyUp = false
                return true
            }
        }
        if (allowNudge && handleNudge(controller, ev)) return true
        val isCommandDown = DocumentElementArrangeOps.isPrimaryCommandDown(ev.isCtrlPressed, ev.isMetaPressed, osName)
        if (ev.type == KeyEventType.KeyDown && isCommandDown && !ev.isAltPressed && !ev.isShiftPressed && ev.key == Key.A) {
            if (controller.textInputHasFocus || controller.inlineEditingNodeId != null) return false
            return controller.selectAllOnCurrentSlide()
        }
        if (ev.type != KeyEventType.KeyDown || ev.isAltPressed) return false
        if (allowInlineEnter &&
            !ev.isCtrlPressed &&
            !ev.isMetaPressed &&
            !ev.isShiftPressed &&
            ev.key.isEnterKey()
        ) {
            if (controller.swallowNextEnterKeyUp) return true
            if (controller.startInlineEditForSelection()) {
                controller.swallowNextEnterKeyUp = true
                return true
            }
        }
        if (DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = ev.key,
                isCtrlPressed = ev.isCtrlPressed,
                isMetaPressed = ev.isMetaPressed,
                isShiftPressed = ev.isShiftPressed,
                isAltPressed = ev.isAltPressed,
                isStageFocused = isStageFocused,
                textInputHasFocus = controller.textInputHasFocus || controller.inlineEditingNodeId != null,
                osName = osName,
            )
        ) {
            return true
        }
        return handleShortcut(controller, ev.key, isCommandDown, ev.isShiftPressed)
    }

    /**
     * Arrow keys nudge the selection by `1` stage unit, `Alt`/`Option` or `Shift` by `10`, and
     * `Alt+Shift` by `25`. Consumes both key-down and key-up so nudging never advances slides.
     */
    fun handleNudge(controller: DocumentElementInspectorController, ev: KeyEvent): Boolean {
        if (ev.key !in arrowKeys) return false
        if (ev.isMetaPressed || ev.isCtrlPressed) return false
        if (!canNudge(controller)) return false
        if (ev.type != KeyEventType.KeyDown) return ev.type == KeyEventType.KeyUp
        val step = StageArrangeMath.nudgeStep(isAltPressed = ev.isAltPressed, isShiftPressed = ev.isShiftPressed)
        val (dx, dy) = when (ev.key) {
            Key.DirectionLeft -> -step to 0.0
            Key.DirectionRight -> step to 0.0
            Key.DirectionUp -> 0.0 to -step
            else -> 0.0 to step
        }
        controller.nudgeSelectedNodes(dx, dy)
        return true
    }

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
        if (!JsonMergePatch.isNodePresentAtBeat(base, controller.activeBeat)) return null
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
        return DocumentElementArrangeOps.presentTargetIds(controller).any { !DocumentElementArrangeOps.isFlowChild(controller, it) }
    }

    fun handleShortcut(
        controller: DocumentElementInspectorController,
        key: Key,
        isCommandDown: Boolean,
        isShiftDown: Boolean,
    ): Boolean {
        if (!isCommandDown && key == Key.Escape) {
            // Esc outside the stage editor saves its text; only the editor's own Esc or Cancel discards.
            if (controller.inlineEditingNodeId != null) {
                controller.saveInlineTextEdit()
                return true
            }
            if (controller.cancelGesture()) return true
            if (controller.dragPreviewNodeId != null) {
                controller.cancelStageDragPreview()
                return true
            }
            if (controller.selectedNodeId != null) {
                controller.selectNode(null)
                return true
            }
            return false
        }
        if (isCommandDown && key == Key.Z) {
            if (controller.textInputHasFocus || controller.inlineEditingNodeId != null) {
                // Keep local ⌘Z inside focused text input.
                return false
            }
            if (isShiftDown) controller.performRedo() else controller.performUndo()
            return true
        }
        return false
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
