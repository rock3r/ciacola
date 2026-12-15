package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.EditTransaction
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ManualDelayRemapNotice
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.render.DocumentTextBaselineMeasurer
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Document-backed Element Inspector and Stage Direct Edit controller.
 *
 * All edits write through [DeckDocumentStore] onto the single unified undo stack using RFC 7386
 * beat-aware merge patches ([JsonMergePatch]) and edit-range fragment provenance
 * ([DeckStructureEdits.applyTextRangeEdit]).
 */
@Stable
class DocumentElementInspectorController(
    val store: DeckDocumentStore,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    initialSlideId: String? = null,
    initialBeat: Int = 0,
    var onUndoRequest: (() -> Unit)? = null,
    var onRedoRequest: (() -> Unit)? = null,
    var onBeforeBeginGesture: (() -> Unit)? = null,
) {
    var specimens: DeckSpecimenRegistry by mutableStateOf(specimens, referentialEqualityPolicy())
        private set

    /** Updates the active specimen registry in place (for example after Compose Hot Reload). */
    fun updateSpecimens(newSpecimens: DeckSpecimenRegistry) {
        if (specimens === newSpecimens) return
        specimens = newSpecimens
    }

    /** Wired by the Studio: a font's `fvar` axes for the Text section, stage text measurement for auto-grow. */
    var fontAxisCatalog: FontAxisCatalog = FontAxisCatalog.Empty
    var textHeightMeasurer: DocumentTextHeightMeasurer? = null

    /** Wired by the Studio: text baselines, so smart guides can line text up by baseline. */
    var textBaselineMeasurer: DocumentTextBaselineMeasurer? = null

    private var activeSlideIdState: String by mutableStateOf(
        initialSlideId ?: store.document.slides.firstOrNull { !it.skipped }?.id.orEmpty(),
    )

    /** The slide being edited. Moving to another slide puts [editAllBuilds] back to `All builds`. */
    var activeSlideId: String
        get() = activeSlideIdState
        set(value) {
            if (value == activeSlideIdState) return
            activeSlideIdState = value
            editAllBuilds = true
        }

    private var activeBeatState: Int by mutableIntStateOf(initialBeat.coerceAtLeast(0))

    /** The build being edited. Moving to another build puts [editAllBuilds] back to `All builds`. */
    var activeBeat: Int
        get() = activeBeatState
        set(value) {
            if (value == activeBeatState) return
            activeBeatState = value
            editAllBuilds = true
        }

    private var primarySelectionId: String? by mutableStateOf(null)

    /** Full multi-selection (`Shift+Click`, marquee, `Cmd+A`); always contains [selectedNodeId]. */
    var selectedNodeIds: Set<String> by mutableStateOf(emptySet())
        private set

    /** Primary selected node shown in the Design inspector. Setting it replaces the multi-selection. */
    var selectedNodeId: String?
        get() = primarySelectionId
        set(value) = updateSelection(setOfNotNull(value), value)

    /** The selections Duplicate replaced with its copies, newest last; see [pruneMissingSelection]. */
    internal val duplicateOrigins: ArrayDeque<DuplicateOrigin> = ArrayDeque()

    /** Invoked whenever the primary selection changes (bidirectional Timeline sync). */
    var onSelectionChanged: ((String?) -> Unit)? = null

    /** Invoked by `Go to Build N` when a selected node is absent from the current beat. */
    var onNavigateToBeat: ((Int) -> Unit)? = null

    /**
     * When `true` on a beat > 0, inspector edits, stage drags and arrow nudges apply to every build
     * (`This build | All builds` toggle) instead of the current build's change patch.
     *
     * `All builds` is the default: moving an element never creates a per-build change unless the
     * author picks `This build`. That choice lasts only for the current selection on the current
     * build: a new selection, another build or another slide puts it back to `All builds`.
     */
    var editAllBuilds: Boolean by mutableStateOf(true)

    /** Fallback stage bounds for nodes without an explicit frame (fed by the stage overlay). */
    var stageBoundsProvider: ((String) -> Rect?)? = null

    var textInputHasFocus: Boolean by mutableStateOf(false)
    val slideSectionRequests: SlideSectionRequests = SlideSectionRequests()
    var layersTreeHasFocus: Boolean by mutableStateOf(false)

    /** Ephemeral stage drag preview (zero document writes until drag release). */
    var dragPreviewNodeId: String? by mutableStateOf(null)
        private set

    /** All nodes moving together during a shared multi-node stage drag. */
    var dragPreviewNodeIds: Set<String> by mutableStateOf(emptySet())
        private set
    var dragPreviewDeltaX: Double by mutableDoubleStateOf(0.0)
        private set
    var dragPreviewDeltaY: Double by mutableDoubleStateOf(0.0)
        private set

    /** Active 8-handle stage resize gesture state (backed by a single `EditTransaction`). */
    var resizePreviewNodeId: String? by mutableStateOf(null)
        private set
    var resizePreviewFrame: FrameSpec? by mutableStateOf(null)
        private set

    /** The nodes a group resize is changing, so the stage shows their W × H readout; empty otherwise. */
    var groupResizeIds: Set<String> by mutableStateOf(emptySet())
        private set

    /** Active inline stage text editing session. */
    var inlineEditingNodeId: String? by mutableStateOf(null)
        private set
    var inlineOriginalText: String by mutableStateOf("")
        private set
    var swallowNextEnterKeyUp: Boolean by mutableStateOf(false)
    /** Set by the in-place text editor: writes its last keystroke to the live preview, then returns the session's states, oldest first. */
    internal var inlineEditFlush: (() -> List<InPlaceTextSession.Snapshot>)? = null

    /** Notices emitted when manual fragment delays are pruned after a text edit. */
    var remapNotices: List<ManualDelayRemapNotice> by mutableStateOf(emptyList())
        private set

    private var activeTx: EditTransaction? = null
    private var gestureStartDocument: DeckDocument? = null
    /** The open live text edit: its owner and its remap notices (published on commit), or `null`. */
    private var liveTextEdit: LiveTextEdit? by mutableStateOf(null)
    /** Who owns the open live text edit. The stage editor's own preview writes are the only Stage writes. */
    val liveTextOwner: LiveTextOwner? get() = liveTextEdit?.owner
    private var writingStagePreview = false

    // Any other writer of the store (lint fix, slide operations, speaker notes, timeline, theme) saves
    // the open stage session first, instead of being refused by its open transaction.
    init { store.beforeEdit = { yieldStageSession() } }
    /** Reads the revision so a reload or external change that drops the transaction recomposes readers. */
    val isLiveTextEditOpen: Boolean get() = store.revision.let { liveTextEdit != null && activeTx?.isActive == true }

    val hasActiveTransaction: Boolean
        // The store's flag first: it is snapshot state, so a derived reader stays subscribed (#229).
        get() = store.hasOpenTransaction || activeTx?.isActive == true

    internal fun activeGestureStartDocument(): DeckDocument? =
        gestureStartDocument?.takeIf { activeTx?.isActive == true }

    internal fun slideIn(document: DeckDocument): SlideSpec? =
        document.slides.firstOrNull { it.id == activeSlideId }
            ?: document.slides.firstOrNull { !it.skipped }

    fun activeSlide(): SlideSpec? = slideIn(store.document)

    fun activeSlideNodes(): List<NodeSpec> =
        activeSlide()?.let { DocumentThemeResolver.flattenNodes(it.nodes) }.orEmpty()

    fun selectedBaseNode(): NodeSpec? {
        val id = selectedNodeId ?: return null
        val slide = activeSlide() ?: return null
        return DocumentThemeResolver.findNode(slide.nodes, id)
    }

    fun selectedResolvedNode(): NodeSpec? {
        val base = selectedBaseNode() ?: return null
        return JsonMergePatch.resolveNodeAtBeat(base, activeBeat)
    }

    fun isSelectedNodePresentOnBeat(): Boolean {
        val base = selectedBaseNode() ?: return false
        return JsonMergePatch.isNodePresentAtBeat(base, activeBeat)
    }

    fun selectedSpecimenDeclaration(): SpecimenDeclaration? {
        val ref = selectedResolvedNode()?.specimen?.ref ?: return null
        return specimens.find(ref)
    }

    fun selectLocation(slideId: String, beat: Int) {
        if (activeSlideId != slideId || activeBeat != beat) saveInlineTextEdit().also { commitLiveTextEdit() }
        if (activeSlideId != slideId) {
            cancelStageDragPreview()
            activeSlideId = slideId
            val slide = store.document.slides.firstOrNull { it.id == slideId }
            if (slide != null && selectedNodeIds.isNotEmpty()) {
                val surviving = selectedNodeIds.filterTo(LinkedHashSet()) {
                    DocumentThemeResolver.findNode(slide.nodes, it) != null
                }
                updateSelection(surviving, selectedNodeId)
            }
        }
        activeBeat = beat.coerceAtLeast(0)
    }

    /**
     * Selects [nodeId]. With [additive] (`Shift+Click`) the node is toggled in the multi-selection
     * instead of replacing it.
     */
    fun selectNode(nodeId: String?, additive: Boolean = false) {
        if (inlineEditingNodeId != null && inlineEditingNodeId != nodeId) {
            saveInlineTextEdit() // Another element or an empty-stage click keeps the typed text.
        }
        if (additive && nodeId != null) {
            val next = LinkedHashSet(selectedNodeIds)
            if (next.remove(nodeId)) {
                updateSelection(next, selectedNodeId?.takeIf { it != nodeId } ?: next.lastOrNull())
            } else {
                next.add(nodeId)
                updateSelection(next, nodeId)
            }
        } else {
            updateSelection(setOfNotNull(nodeId), nodeId)
        }
    }

    /** Replaces the multi-selection with [nodeIds], making [primaryId] (or the last ID) primary. */
    fun selectNodes(nodeIds: Set<String>, primaryId: String? = null) {
        if (inlineEditingNodeId != null && inlineEditingNodeId !in nodeIds) {
            saveInlineTextEdit()
        }
        updateSelection(nodeIds, primaryId)
    }

    /** `Cmd+A`: selects every top-level node present on the current beat of the active slide. */
    fun selectAllOnCurrentSlide(): Boolean {
        val slide = activeSlide() ?: return false
        val ids = slide.nodes
            .filter { JsonMergePatch.isNodePresentAtBeat(it, activeBeat) }
            .mapTo(LinkedHashSet()) { it.id }
        if (ids.isEmpty()) return false
        selectNodes(ids, primaryId = selectedNodeId?.takeIf { it in ids } ?: ids.first())
        return true
    }

    /** IDs edited by inspector setters: the whole multi-selection, primary first. */
    fun editTargetIds(): List<String> {
        val primary = selectedNodeId ?: return emptyList()
        return listOf(primary) + selectedNodeIds.filter { it != primary }
    }

    private fun updateSelection(ids: Set<String>, primary: String?) {
        val normalized = LinkedHashSet(ids)
        val nextPrimary = primary?.takeIf { it in normalized } ?: normalized.lastOrNull()
        if (normalized != selectedNodeIds) {
            commitLiveTextEdit() // A live text edit stays on its own node.
            // An earlier `This build` choice never carries over to another selection.
            editAllBuilds = true
        }
        val changed = nextPrimary != primarySelectionId
        selectedNodeIds = normalized
        primarySelectionId = nextPrimary
        if (changed) onSelectionChanged?.invoke(nextPrimary)
    }

    fun dismissRemapNotices() {
        remapNotices = emptyList()
    }

    // ── Explicit Gesture Transactions ────────────────────────────────────────────────────────────

    fun beginGesture(label: String): Boolean {
        yieldStageSession()
        // Another gesture (a drag, a scrub) first commits a live text edit as its own step.
        if (activeTx?.isActive == true && liveTextEdit == null) return true
        commitLiveTextEdit()
        onBeforeBeginGesture?.invoke()
        val startDoc = store.document
        val tx = store.begin(label) ?: return false
        activeTx = tx
        gestureStartDocument = startDoc
        return true
    }

    fun commitGesture() {
        val tx = activeTx ?: return
        activeTx = null
        gestureStartDocument = null
        val committed = tx.commit()
        val endsStageEdit = liveTextOwner == LiveTextOwner.Stage // e.g. a sibling pane's gesture
        // A refused commit changed nothing, so its fragment-delay notices are not true.
        if (committed) liveTextEdit?.let { if (it.notices.isNotEmpty()) remapNotices = remapNotices + it.notices }
        liveTextEdit = null
        if (endsStageEdit) cancelInlineTextEdit() // Committed: closes the editor, nothing left to roll back.
    }

    /** Commits the inspector's live text edit. Never the stage editor's: its own Save or Cancel ends it. */
    fun commitLiveTextEdit() = if (liveTextOwner == LiveTextOwner.Inspector) commitGesture() else Unit

    /** Any edit but the stage editor's own preview first saves the open stage session, as its own undo step. */
    private fun yieldStageSession() = if (!writingStagePreview && inlineEditingNodeId != null) saveInlineTextEdit() else Unit

    fun cancelLiveTextEdit(): Boolean = liveTextEdit != null && cancelGesture()

    fun cancelGesture(): Boolean {
        resizePreviewNodeId = null
        resizePreviewFrame = null
        resizeStartFrame = null
        resizeParentOrigin = Offset.Zero
        resizeIsFlowChild = false
        gestureStartDocument = null
        liveTextEdit = null
        val tx = activeTx
        if (tx != null && tx.isActive) {
            activeTx = null
            tx.cancel()
            return true
        }
        if (store.hasOpenTransaction) {
            store.cancelActiveTransaction()
            return true
        }
        return false
    }

    /** Undo commits a live text edit first, so it is undone as one step and can be redone. */
    fun performUndo() {
        if (inlineEditingNodeId != null) return // The stage session stays open with its text.
        commitLiveTextEdit()
        onUndoRequest?.let { return it() }
        cancelGesture()
        val undone = store.document
        store.undo()
        pruneMissingSelection(undoneDocument = undone)
    }

    fun performRedo() {
        if (inlineEditingNodeId != null) return
        commitLiveTextEdit()
        onRedoRequest?.let { return it() }
        cancelGesture()
        store.redo()
        pruneMissingSelection()
    }

    internal fun applyMutation(
        label: String,
        useActiveGesture: Boolean,
        transform: (DeckDocument) -> DeckDocument,
    ): Boolean {
        yieldStageSession()
        if (useActiveGesture) {
            // A transaction the store dropped (reload, external change) no longer holds a live text edit.
            if (activeTx?.isActive == false) activeTx = null.also { liveTextEdit = null }
            val tx = activeTx ?: run {
                if (beginGesture(label)) activeTx else null
            }
            if (tx != null && tx.isActive) {
                tx.update(transform)
                return true
            }
        }
        commitLiveTextEdit() // A one-off edit (delete, paste) would be rejected inside the open text edit.
        return store.edit(label, transform)
    }

    // ── Beat-Aware Patching ──────────────────────────────────────────────────────────────────────

    /** [nodeId], or every selected node present on this build: the inspector leaves absent ones out (#177). */
    internal fun targetsFor(nodeId: String?): List<String> =
        if (nodeId != null) listOf(nodeId) else DocumentElementArrangeOps.presentTargetIds(this).ifEmpty { editTargetIds() }

    /**
     * Applies [patch] to [nodeId] (or every selected node when `null`) at the active beat, or to
     * all builds when [editAllBuilds] is on a beat > 0. One undo step. [at] replaces the nodes, slide and build.
     */
    fun applyPatchAtCurrentBeat(
        label: String,
        patch: JsonObject,
        nodeId: String? = null,
        useActiveGesture: Boolean = false,
        at: NodeEditTarget? = null,
    ): Boolean {
        val ids = at?.nodeIds ?: targetsFor(nodeId)
        if (ids.isEmpty()) return false
        return applyPatchesToNodes(label, ids.associateWith { patch }, useActiveGesture, at)
    }

    /**
     * Applies a distinct patch per node in ONE document edit (one undo step), honouring the active
     * beat and the `All builds` toggle, or the slide, build and toggle captured in [at].
     * [prepare] edits the document first, in the same step.
     */
    fun applyPatchesToNodes(
        label: String,
        patches: Map<String, JsonObject>,
        useActiveGesture: Boolean = false,
        at: NodeEditTarget? = null,
        prepare: (DeckDocument) -> DeckDocument = { it },
    ): Boolean {
        if (patches.isEmpty()) return false
        val slideId = at?.slideId ?: activeSlide()?.id ?: return false
        val beat = at?.beat ?: activeBeat
        val allBuilds = at?.allBuilds ?: (editAllBuilds && beat > 0)
        return applyMutation(label, useActiveGesture) { doc ->
            val slide = doc.slides.firstOrNull { it.id == slideId }
            patches.entries.fold(prepare(doc)) { acc, (id, patch) ->
                val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
                DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                    when {
                        !isPatchCompatible(node, patch.keys) -> node
                        allBuilds -> JsonMergePatch.applyToAllBeats(node, patch, anchorBeats)
                        else -> JsonMergePatch.applyEditAtBeat(node, beat, patch, anchorBeats)
                    }
                }
            }
        }
    }

    /**
     * Multi-selection guard: a patch touching a payload key (`text`, `shape`, `specimen`, …) only
     * applies to nodes that already carry that payload, so mixed selections never gain a second payload.
     */
    private fun isPatchCompatible(node: NodeSpec, keys: Collection<String>): Boolean =
        keys.none { key -> key in PAYLOAD_KEYS && node.payloadKinds.none { it.payloadKey == key } }

    fun applyPatchToAllBeats(
        label: String,
        patch: JsonObject,
        nodeId: String? = null,
    ): Boolean {
        val ids = targetsFor(nodeId)
        if (ids.isEmpty()) return false
        val slideId = activeSlide()?.id ?: return false
        return applyMutation(label, useActiveGesture = false) { doc ->
            val slide = doc.slides.firstOrNull { it.id == slideId }
            ids.fold(doc) { acc, id ->
                val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
                DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                    if (isPatchCompatible(node, patch.keys)) JsonMergePatch.applyToAllBeats(node, patch, anchorBeats) else node
                }
            }
        }
    }

    fun resetPropertyAtCurrentBeat(
        label: String,
        keyPath: List<String>,
        nodeId: String? = null,
        nodeIds: List<String>? = null,
    ): Boolean {
        val ids = nodeIds ?: targetsFor(nodeId)
        if (ids.isEmpty()) return false
        val slideId = activeSlide()?.id ?: return false
        val beat = activeBeat
        // `All builds` resets the property everywhere (base + every build), like every other edit.
        val allBuilds = editAllBuilds && beat > 0
        return applyMutation(label, useActiveGesture = false) { doc ->
            val slide = doc.slides.firstOrNull { it.id == slideId }
            ids.fold(doc) { acc, id ->
                val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
                DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                    when {
                        !isPatchCompatible(node, keyPath.take(1)) -> node
                        allBuilds -> JsonMergePatch.applyToAllBeats(node, JsonMergePatch.nestedPatch(keyPath, JsonNull), anchorBeats)
                        else -> JsonMergePatch.resetAtBeat(node, beat, keyPath, anchorBeats)
                    }
                }
            }
        }
    }

    private fun applyScoped(
        label: String,
        allBeatsLabel: String,
        patch: JsonObject,
        allBeats: Boolean,
        useActiveGesture: Boolean,
        nodeId: String? = null,
    ): Boolean = if (allBeats) {
        applyPatchToAllBeats(allBeatsLabel, patch, nodeId = nodeId)
    } else {
        applyPatchAtCurrentBeat(label, patch, nodeId = nodeId, useActiveGesture = useActiveGesture)
    }

    // ── Frame, Transform, Opacity, Rotation, Scale, Origin ───────────────────────────────────────

    fun setFrame(
        x: Double? = null,
        y: Double? = null,
        w: Double? = null,
        h: Double? = null,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
        nodeId: String? = null,
    ): Boolean {
        val framePatch = buildJsonObject {
            x?.let { put("x", snapHalfUnit(it)) }
            y?.let { put("y", snapHalfUnit(it)) }
            w?.let { put("w", snapHalfUnit(it).coerceAtLeast(1.0)) }
            h?.let { put("h", snapHalfUnit(it).coerceAtLeast(1.0)) }
        }
        if (framePatch.isEmpty()) return false
        val patch = buildJsonObject { put("frame", framePatch) }
        return applyScoped("Edit frame", "Apply frame to all beats", patch, allBeats, useActiveGesture, nodeId)
    }

    fun setOpacity(
        opacity: Double,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val clamped = opacity.coerceIn(0.0, 1.0)
        val patch = buildJsonObject { put("opacity", clamped) }
        return applyScoped("Edit opacity", "Apply opacity to all beats", patch, allBeats, useActiveGesture)
    }

    fun setRotation(
        degrees: Double,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val snapped = snapHalfUnit(degrees)
        val patch = buildJsonObject { put("rotation", snapped) }
        return applyScoped("Edit rotation", "Apply rotation to all beats", patch, allBeats, useActiveGesture)
    }

    fun setScale(
        scale: ScaleValue,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val el: JsonElement = when (scale) {
            is ScaleValue.Uniform -> JsonPrimitive(scale.value.coerceIn(0.05, 10.0))
            is ScaleValue.NonUniform -> buildJsonObject {
                put("x", scale.x.coerceIn(0.05, 10.0))
                put("y", scale.y.coerceIn(0.05, 10.0))
            }
        }
        val patch = buildJsonObject { put("scale", el) }
        return applyScoped("Edit scale", "Apply scale to all beats", patch, allBeats, useActiveGesture)
    }

    fun setOrigin(
        x: Double,
        y: Double,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val patch = buildJsonObject {
            put(
                "origin",
                buildJsonObject {
                    put("x", x.coerceIn(0.0, 1.0))
                    put("y", y.coerceIn(0.0, 1.0))
                },
            )
        }
        return applyScoped("Edit origin", "Apply origin to all beats", patch, allBeats, useActiveGesture)
    }

    // ── Fill, Stroke, Surface ────────────────────────────────────────────────────────────────────

    fun setShapeFill(
        colorTokenOrHex: String?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val value: JsonElement = if (colorTokenOrHex == null) JsonNull else JsonPrimitive(colorTokenOrHex)
        val patch = JsonMergePatch.nestedPatch(listOf("shape", "fill"), value)
        return applyScoped("Edit fill", "Apply fill to all beats", patch, allBeats, useActiveGesture)
    }

    fun setShapeStroke(
        stroke: StrokeSpec?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val el = strokeJson(stroke)
        val patch = JsonMergePatch.nestedPatch(listOf("shape", "stroke"), el)
        return applyScoped("Edit stroke", "Apply stroke to all beats", patch, allBeats, useActiveGesture)
    }

    fun setSurfaceFill(
        nodeKind: NodeKind,
        colorTokenOrHex: String?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val value: JsonElement = if (colorTokenOrHex == null) JsonNull else JsonPrimitive(colorTokenOrHex)
        val patch = JsonMergePatch.nestedPatch(listOf(nodeKind.payloadKey, "surface", "fill"), value)
        return applyScoped("Edit surface fill", "Apply surface fill to all beats", patch, allBeats, useActiveGesture)
    }

    fun setSurfaceStroke(
        nodeKind: NodeKind,
        stroke: StrokeSpec?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val el = strokeJson(stroke)
        val patch = JsonMergePatch.nestedPatch(listOf(nodeKind.payloadKey, "surface", "stroke"), el)
        return applyScoped("Edit surface stroke", "Apply surface stroke to all beats", patch, allBeats, useActiveGesture)
    }

    fun setSurfaceCornerRadius(
        nodeKind: NodeKind,
        radius: Double?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val el: JsonElement = if (radius == null) JsonNull else JsonPrimitive(radius.coerceAtLeast(0.0))
        val patch = JsonMergePatch.nestedPatch(listOf(nodeKind.payloadKey, "surface", "cornerRadius"), el)
        return applyScoped("Edit corner radius", "Apply corner radius to all beats", patch, allBeats, useActiveGesture)
    }

    fun setSurfacePadding(
        nodeKind: NodeKind,
        padding: PaddingSpec?,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val el: JsonElement = when {
            padding == null -> JsonNull
            padding.isUniform -> JsonPrimitive(padding.left.coerceAtLeast(0.0))
            else -> buildJsonObject {
                put("left", padding.left.coerceAtLeast(0.0))
                put("top", padding.top.coerceAtLeast(0.0))
                put("right", padding.right.coerceAtLeast(0.0))
                put("bottom", padding.bottom.coerceAtLeast(0.0))
            }
        }
        val patch = JsonMergePatch.nestedPatch(listOf(nodeKind.payloadKey, "surface", "padding"), el)
        return applyScoped("Edit padding", "Apply padding to all beats", patch, allBeats, useActiveGesture)
    }

    private fun strokeJson(stroke: StrokeSpec?): JsonElement = stroke?.let {
        buildJsonObject {
            put("color", it.color)
            put("width", it.width.coerceAtLeast(0.0))
        }
    } ?: JsonNull

    // ── Text Properties & Provenance-Safe Text Edits ─────────────────────────────────────────────

    fun setTextProperty(
        field: String,
        value: JsonElement,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val patch = JsonMergePatch.nestedPatch(listOf("text", field), value)
        return applyScoped("Edit text.$field", "Apply text.$field to all beats", patch, allBeats, useActiveGesture)
    }

    fun setTextMorphGranularity(granularity: TextMorphGranularity): Boolean {
        val el: JsonElement = if (granularity.morphBy == null) {
            JsonNull
        } else {
            val serial = when (granularity.morphBy) {
                MorphBy.Word -> "word"
                MorphBy.Character -> "character"
                MorphBy.Line -> "line"
                MorphBy.Paragraph -> "paragraph"
            }
            buildJsonObject { put("by", serial) }
        }
        return setTextProperty("morph", el)
    }

    fun applyWholeTextReplacement(
        newText: String,
        nodeId: String? = selectedNodeId,
        live: Boolean = false,
        nodeIds: List<String> = listOfNotNull(nodeId),
    ): Boolean =
        applyTextEdits(nodeIds, live = live) { doc, slideId, id, beat ->
            DeckStructureEdits.applyWholeTextReplacement(doc, slideId, id, beat, newText)
        }

    fun applyTextRangeEdit(edit: TextRangeEdit, nodeId: String? = selectedNodeId): Boolean =
        applyTextEdits(listOfNotNull(nodeId)) { doc, slideId, id, beat ->
            DeckStructureEdits.applyTextRangeEdit(doc, slideId, id, beat, edit)
        }

    /** Runs text edits on [nodeIds] in ONE `store.edit` (a [live] one in the open gesture, from its start document). */
    private fun applyTextEdits(
        nodeIds: List<String>,
        targetSlideId: String? = null,
        targetBeat: Int? = null,
        live: Boolean = false,
        writesAllBuilds: Boolean = false, // All builds: [edit] already wrote every build step itself.
        edit: (DeckDocument, String, String, Int) -> Pair<DeckDocument, List<ManualDelayRemapNotice>>,
    ): Boolean {
        if (nodeIds.isEmpty()) return false
        // While the stage owns the text session, the inspector never writes a live edit (stale text).
        if (live && !writingStagePreview && inlineEditingNodeId != null) return false
        val slideId = targetSlideId ?: activeSlide()?.id ?: return false
        val beat = targetBeat ?: activeBeat
        var capturedNotices: List<ManualDelayRemapNotice> = emptyList()
        val allBuilds = editAllBuilds && beat > 0
        val ok = applyMutation("Edit text", useActiveGesture = live) { current ->
            val start = if (live) activeGestureStartDocument() ?: current else current
            val slide = start.slides.firstOrNull { it.id == slideId } ?: return@applyMutation current
            if (beat !in slide.beats.indices) return@applyMutation current
            capturedNotices = emptyList()
            nodeIds.fold(start) { doc, id ->
                val (updated, notices) = edit(doc, slideId, id, beat)
                // All builds: apply the resulting text across every beat, then remap every build's
                // manual fragment delays once against each build's actual before/after text.
                val finalText = if (allBuilds && !writesAllBuilds) resolvedNodeText(updated, slideId, id, beat) else null
                val (next, nextNotices) = if (finalText == null) {
                    updated to notices
                } else {
                    DeckStructureEdits.applyWholeTextReplacement(doc, slideId, id, beat = 0, newText = finalText, allBeats = true)
                }
                capturedNotices = capturedNotices + nextNotices
                growFrameToFitText(next, slideId, id, beat, allBuilds, textHeightMeasurer)
            }
        }
        if (ok && live) liveTextEdit = LiveTextEdit(if (writingStagePreview) LiveTextOwner.Stage else LiveTextOwner.Inspector, capturedNotices)
        else if (ok && capturedNotices.isNotEmpty()) remapNotices = remapNotices + capturedNotices
        return ok
    }

    // ── Stage Direct Edit (Placement Drag & Inline Text Editor) ──────────────────────────────────

    fun updateStageDragPreview(nodeId: String, deltaX: Double, deltaY: Double) {
        dragPreviewNodeId = nodeId
        if (nodeId !in dragPreviewNodeIds) dragPreviewNodeIds = setOf(nodeId)
        dragPreviewDeltaX = deltaX
        dragPreviewDeltaY = deltaY
    }

    /**
     * Starts a shared multi-node drag preview: grabbing any selected node moves every selected
     * node; grabbing an unselected node moves just that node.
     */
    fun beginMultiDrag(grabbedNodeId: String) {
        val rawMoving = if (grabbedNodeId in selectedNodeIds && selectedNodeIds.size > 1) {
            // Only nodes present on the current build travel with the drag.
            LinkedHashSet(DocumentElementArrangeOps.presentTargetIds(this).ifEmpty { listOf(grabbedNodeId) })
        } else {
            setOf(grabbedNodeId)
        }
        val moving = rawMoving.filterTo(LinkedHashSet()) { !DocumentElementArrangeOps.isFlowChild(this, it) }
        if (moving.isEmpty()) {
            cancelStageDragPreview()
            return
        }
        dragPreviewNodeIds = moving
        dragPreviewNodeId = if (grabbedNodeId in moving) grabbedNodeId else moving.first()
        dragPreviewDeltaX = 0.0
        dragPreviewDeltaY = 0.0
    }

    fun updateMultiDrag(deltaX: Double, deltaY: Double) {
        val grabbed = dragPreviewNodeId ?: return
        updateStageDragPreview(grabbed, deltaX, deltaY)
    }

    /** Commits the shared multi-node drag in ONE atomic undo step. */
    fun commitMultiDrag(deltaX: Double, deltaY: Double): Boolean {
        val moving = dragPreviewNodeIds.ifEmpty { setOfNotNull(dragPreviewNodeId) }
        cancelStageDragPreview()
        if (moving.isEmpty() || (abs(deltaX) < 0.01 && abs(deltaY) < 0.01)) return false
        val label = if (moving.size == 1) "Move ${displayNameOf(moving.first())}" else "Move ${moving.size} elements"
        return DocumentElementArrangeOps.moveNodesBy(this, moving.associateWith { Offset(deltaX.toFloat(), deltaY.toFloat()) }, label)
    }

    fun cancelStageDragPreview() {
        dragPreviewNodeId = null
        dragPreviewNodeIds = emptySet()
        dragPreviewDeltaX = 0.0
        dragPreviewDeltaY = 0.0
    }

    // ── Multi-Node Nudge, Align & Distribute (one undo step each) ────────────────────────────────

    /** Nudges every selected node by `(dx, dy)` stage units at the active beat (one undo step). */
    fun nudgeSelectedNodes(dx: Double, dy: Double): Boolean =
        DocumentElementArrangeOps.nudgeSelected(this, dx, dy)

    /** Aligns the selection to its bounding box (2+ nodes) or to the stage (1 node). */
    fun alignSelectedNodes(alignment: NodeAlignment): Boolean =
        DocumentElementArrangeOps.alignSelected(this, alignment)

    /** Evenly distributes 3+ selected nodes along [axis], pinning the outermost ones. */
    fun distributeSelectedNodes(axis: DistributeAxis): Boolean =
        DocumentElementArrangeOps.distributeSelected(this, axis)

    /** Stage-unit bounds of [nodeId] at the active beat (explicit frame, falling back to the live layout). */
    fun nodeStageBounds(nodeId: String): Rect? = DocumentElementArrangeOps.nodeStageBounds(this, nodeId)

    /** Frame at the start of the active single-node resize (stage coordinates). */
    private var resizeStartFrame: FrameSpec? = null

    /** Direct parent content-box stage origin for the node being resized (`Offset.Zero` for top-level nodes). */
    private var resizeParentOrigin: Offset = Offset.Zero

    /** Whether the node being resized is a direct child of a `row` or `column` flow container. */
    private var resizeIsFlowChild: Boolean = false

    /** Begins an interactive 8-handle resize transaction (`store.begin`/`update`/`commit`, 1 undo step). */
    fun beginResizeGesture(nodeId: String, initialFrame: FrameSpec): Boolean {
        if (store.isReadOnly) return false
        if (nodeId !in selectedNodeIds) selectedNodeId = nodeId
        if (!beginGesture("Resize ${displayNameOf(nodeId)}")) return false
        resizePreviewNodeId = nodeId
        resizePreviewFrame = initialFrame
        resizeStartFrame = initialFrame
        resizeParentOrigin = DocumentElementArrangeOps.parentContentStageOrigin(this, nodeId)
        resizeIsFlowChild = DocumentElementArrangeOps.isFlowChild(this, nodeId)
        return true
    }

    /** Updates the active resize transaction snapped to `0.5` stage units so stage content reflows live. */
    fun updateResizeGesture(nodeId: String, nextFrame: FrameSpec): Boolean {
        val isFlow = resizeIsFlowChild
        val start = resizeStartFrame
        val snapped = FrameSpec(
            x = if (isFlow) start?.x else nextFrame.x?.let(::snapHalfUnit),
            y = if (isFlow) start?.y else nextFrame.y?.let(::snapHalfUnit),
            w = nextFrame.w?.let { snapHalfUnit(it).coerceAtLeast(16.0) },
            h = nextFrame.h?.let { snapHalfUnit(it).coerceAtLeast(16.0) },
        )
        resizePreviewNodeId = nodeId
        resizePreviewFrame = snapped
        val parentOrigin = resizeParentOrigin
        val slideId = activeSlide()?.id
        if (editAllBuilds && activeBeat > 0 && start != null && slideId != null) {
            // Relative change on base + every build (like moves and union resizes), never stamping
            // this build's absolute frame onto Beat 0. Re-applied to the transaction's start snapshot.
            val sx = start.x ?: 0.0
            val sy = start.y ?: 0.0
            val sw = start.w ?: 0.0
            val sh = start.h ?: 0.0
            val delta = DocumentElementArrangeOps.FrameDelta(
                dx = if (isFlow) 0.0 else (snapped.x ?: sx) - sx,
                dy = if (isFlow) 0.0 else (snapped.y ?: sy) - sy,
                dw = (snapped.w ?: sw) - sw,
                dh = (snapped.h ?: sh) - sh,
            )
            val localSx = sx - parentOrigin.x
            val localSy = sy - parentOrigin.y
            val startLocalRect = Rect(
                localSx.toFloat(),
                localSy.toFloat(),
                (localSx + sw).toFloat(),
                (localSy + sh).toFloat(),
            )
            val beat = activeBeat
            return applyMutation("Resize ${displayNameOf(nodeId)}", useActiveGesture = true) { doc ->
                DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) {
                    DocumentElementArrangeOps.offsetFrameAcrossAllBuilds(it, delta, startLocalRect, activeBeat = beat)
                }
            }
        }
        return setFrame(
            x = if (isFlow) null else snapped.x?.let { it - parentOrigin.x },
            y = if (isFlow) null else snapped.y?.let { it - parentOrigin.y },
            w = snapped.w,
            h = snapped.h,
            useActiveGesture = true,
            nodeId = nodeId,
        )
    }

    fun commitResizeGesture() {
        resizePreviewNodeId = null
        resizePreviewFrame = null
        resizeStartFrame = null
        resizeParentOrigin = Offset.Zero
        resizeIsFlowChild = false
        commitGesture()
    }

    fun cancelResizeGesture() {
        resizePreviewNodeId = null
        resizePreviewFrame = null
        resizeStartFrame = null
        resizeParentOrigin = Offset.Zero
        resizeIsFlowChild = false
        cancelGesture()
    }

    /** Plain display name for undo labels (`Move “Hello stage world”`), never the raw node id. */
    internal fun displayNameOf(nodeId: String): String {
        val node = activeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) } ?: return "element"
        return InspectorDisplayNames.nodeDisplayName(JsonMergePatch.resolveNodeAtBeat(node, activeBeat))
    }

    /** Begins a proportional resize of the whole multi-selection from its union handles (1 undo step). */
    fun beginGroupResizeGesture(nodeCount: Int): Boolean {
        if (store.isReadOnly || nodeCount < 2) return false
        return beginGesture("Resize $nodeCount elements")
    }

    /** Resizes every node in [startRects] proportionally so their union becomes [nextUnion]. */
    fun updateGroupResizeGesture(startUnion: Rect, nextUnion: Rect, startRects: Map<String, Rect>): Boolean {
        groupResizeIds = startRects.keys
        return DocumentElementArrangeOps.resizeGroupTo(this, startUnion, nextUnion, startRects)
    }

    /** Ends a group resize: [commit] keeps it as one undo step, otherwise it is rolled back. */
    fun endGroupResizeGesture(commit: Boolean) {
        groupResizeIds = emptySet()
        if (commit) commitGesture() else cancelGesture()
    }

    /**
     * Commits a stage drag release as ONE `store.edit` snapping `frame.x` / `frame.y` to `0.5`
     * stage units.
     */
    fun commitStageDrag(nodeId: String, deltaX: Double, deltaY: Double): Boolean {
        cancelStageDragPreview()
        if (abs(deltaX) < 0.01 && abs(deltaY) < 0.01) return false
        return DocumentElementArrangeOps.moveNodesBy(
            controller = this,
            deltas = mapOf(nodeId to Offset(deltaX.toFloat(), deltaY.toFloat())),
            label = "Move ${displayNameOf(nodeId)}",
        )
    }

    internal var inlineStartSlideId: String? = null
    internal var inlineStartBeat: Int = 0

    /** Starts inline stage text editing for a single selected text node present on the active beat. */
    fun startInlineEditForSelection(): Boolean =
        DocumentElementInspectorKeys.inlineEditableSelectionId(this)?.let(::startInlineTextEdit) ?: false

    /** Whether [startInlineEditForSelection] would start an edit: one text element, present on this build, selected. */
    fun canStartInlineEditForSelection(): Boolean = DocumentElementInspectorKeys.inlineEditableSelectionId(this) != null

    fun startInlineTextEdit(nodeId: String): Boolean {
        if (store.isReadOnly) return false
        if (inlineEditingNodeId == nodeId) return true // Already editing it: keep the session and its text.
        saveInlineTextEdit() // Another node's session is saved first.
        commitLiveTextEdit() // The stage preview opens its own gesture from the document as it is now.
        val slide = activeSlide() ?: return false
        val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return false
        val resolved = JsonMergePatch.resolveNodeAtBeat(base, activeBeat)
        val text = resolved.text?.value?.plainText ?: return false
        selectedNodeId = nodeId
        inlineEditingNodeId = nodeId
        inlineOriginalText = text
        inlineStartSlideId = slide.id
        inlineStartBeat = activeBeat
        textInputHasFocus = true
        return true
    }

    /**
     * Commits the active inline text edit using explicit UTF-16 range provenance `(start, removedLength, insertedText)`
     * so unchanged fragments keep their `stagger.manual` entries and ambiguous entries emit notices.
     */
    fun commitInlineTextEdit(
        newText: String,
        explicitRangeEdit: TextRangeEdit? = null,
        fromEnterKey: Boolean = false,
    ): Boolean {
        val id = inlineEditingNodeId ?: return false
        val oldText = inlineOriginalText
        val startSlideId = inlineStartSlideId
        val startBeat = inlineStartBeat
        if (fromEnterKey) swallowNextEnterKeyUp = true
        cancelInlineTextEdit()
        val rangeEdit = explicitRangeEdit ?: DocumentThemeResolver.computeTextRangeEdit(oldText, newText)
            ?: return false
        return commitInlineEditsInternal(id, oldText, newText, startSlideId, startBeat, listOf(rangeEdit))
    }

    /**
     * Commits the captured UTF-16 range edits of the inline editor in ONE `store.edit` step, after
     * rolling back the stage preview. See [inlineEditsToApply] for the replay check and fallback.
     */
    fun commitInlineTextEdits(
        capturedEdits: List<TextRangeEdit>,
        finalText: String,
        fromEnterKey: Boolean = false,
    ): Boolean {
        val id = inlineEditingNodeId ?: return false
        val oldText = inlineOriginalText
        val startSlideId = inlineStartSlideId
        val startBeat = inlineStartBeat
        if (fromEnterKey) swallowNextEnterKeyUp = true
        cancelInlineTextEdit()

        if (oldText == finalText) return false
        val editsToApply = inlineEditsToApply(oldText, capturedEdits, finalText).ifEmpty { return false }
        return commitInlineEditsInternal(id, oldText, finalText, startSlideId, startBeat, editsToApply)
    }

    /**
     * Shows the open inline edit on the stage while typing: the same range edits the commit applies,
     * in one live gesture from the document at edit start. Commit and cancel both roll it back first.
     */
    fun previewInlineTextEdits(capturedEdits: List<TextRangeEdit>, finalText: String, formats: List<InlineFormatStep> = emptyList()): Boolean {
        val id = inlineEditingNodeId ?: return false
        val oldText = inlineOriginalText
        if (oldText == finalText && formats.isEmpty()) return cancelLiveTextEdit()
        val edits = if (formats.isEmpty()) inlineEditsToApply(oldText, capturedEdits, finalText).ifEmpty { return false } else capturedEdits
        writingStagePreview = true
        try {
            return commitInlineEditsInternal(id, oldText, finalText, inlineStartSlideId, inlineStartBeat, edits, live = true, formats)
        } finally {
            writingStagePreview = false
        }
    }

    internal fun commitInlineEditsInternal(
        id: String,
        oldText: String,
        finalText: String,
        startSlideId: String?,
        startBeat: Int,
        editsToApply: List<TextRangeEdit>,
        live: Boolean = false,
        formats: List<InlineFormatStep> = emptyList(),
    ): Boolean {
        val allBuilds = formats.isNotEmpty() && editAllBuilds && startBeat > 0 // Formats replay on each build step.
        return applyTextEdits(listOf(id), startSlideId, startBeat, live, writesAllBuilds = allBuilds) { doc, slideId, nodeId, beat ->
            applyInlineSessionToDocument(doc, slideId, nodeId, beat, oldText, finalText, editsToApply, formats, allBuilds)
        }
    }

    /** Ends the inline edit and rolls back its stage preview, restoring the original text. */
    fun cancelInlineTextEdit() {
        if (liveTextOwner == LiveTextOwner.Stage) cancelGesture()
        inlineEditingNodeId = null
        inlineOriginalText = ""
        inlineStartSlideId = null
        inlineStartBeat = 0
        textInputHasFocus = false
    }

    /**
     * Routes keyboard shortcuts while respecting focus discipline (see [DocumentElementInspectorKeys]):
     * arrow nudging (`1` / `Alt` or `Shift` `10` / `Alt+Shift` `25` stage units), `Cmd+A`, `Esc`,
     * and `⌘Z` / `⇧⌘Z` (never intercepted while a text input has focus).
     *
     * With [externalInputActive] (a focused authoring text field or a
     * keyboard-captured interactive specimen) arrows, `⌘A` and every other shortcut are yielded.
     */
    fun handleKeyEvent(ev: KeyEvent, externalInputActive: Boolean = false, allowInlineEnter: Boolean = false): Boolean =
        if (externalInputActive) false else DocumentElementInspectorKeys.handleKeyEvent(this, ev, allowInlineEnter)

    /** Alias of [handleKeyEvent] for stage-level key routing. */
    fun handleStageKeyEvent(ev: KeyEvent): Boolean = handleKeyEvent(ev)

    /** Arrow-key nudging of the selection; consumes the key so nudging never advances slides. */
    fun handleStageNudgeKeyEvent(ev: KeyEvent): Boolean = DocumentElementInspectorKeys.handleNudge(this, ev)

    /** Whether the arrow keys nudge the selection (see [DocumentElementInspectorKeys.canNudge]). */
    fun canNudgeSelection(): Boolean = DocumentElementInspectorKeys.canNudge(this)

    fun handleShortcut(
        key: Key,
        isCommandDown: Boolean = false,
        isShiftDown: Boolean = false,
    ): Boolean = DocumentElementInspectorKeys.handleShortcut(this, key, isCommandDown, isShiftDown)
}

private val PAYLOAD_KEYS: Set<String> = NodeKind.entries.mapTo(HashSet()) { it.payloadKey }
