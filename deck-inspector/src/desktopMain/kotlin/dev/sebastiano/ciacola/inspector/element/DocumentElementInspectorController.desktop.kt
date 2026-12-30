package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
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
import dev.sebastiano.ciacola.ui.EditDrags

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

    /** Wired by the Studio: the weight that each font draws, so Bold follows what the stage shows. */
    var drawnFontWeights: DrawnFontWeights = DrawnFontWeights.AsRequested

    /** Opens the Pair Fonts and Browse Google Fonts sheets from Design → Text → Font, or `null` to hide them. */
    var fontSheets: dev.sebastiano.ciacola.inspector.design.FontSheetLauncher? by mutableStateOf(null)

    /** The table or chart whose data [DataEditorHost] shows, or `null` while that dialog is closed. */
    var editedData: EditedData? by mutableStateOf(null)
    var textHeightMeasurer: DocumentTextHeightMeasurer? = null

    /** Wired by the Studio: the theme the stage shows, or `null` for the deck's default theme. */
    var stageThemeName: () -> String? = { null }
    internal val codeCardCache = CodeCardCache()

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
            editedStep = EditedStep(activeBeatState)
            editAllBuilds = true
        }

    private var activeBeatState: Int by mutableIntStateOf(initialBeat.coerceAtLeast(0))

    /** The step at [activeBeat], for the fields that save later. After a reload it has its new number before [activeBeat] does. */
    @Volatile
    internal var editedStep: EditedStep = EditedStep(activeBeatState)
        private set
    internal val firstStep: EditedStep = EditedStep(0)

    /**
     * The build being edited. Moving to another build puts [editAllBuilds] back to `All builds`. The new number
     * of the same build after a reload does not.
     */
    var activeBeat: Int
        get() = activeBeatState
        set(value) {
            val sameStep = value == editedStep.beat
            if (!sameStep) editedStep = EditedStep(value)
            if (value == activeBeatState) return
            activeBeatState = value
            if (!sameStep) editAllBuilds = true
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
     * author picks `This build`. A new selection, another build or another slide puts it back to
     * `All builds`, so each of them passes here and ends a [nudgeBurst].
     */
    var editAllBuilds: Boolean
        get() = editAllBuildsState
        set(value) = nudgeBurst.end().also { editAllBuildsState = value }
    private var editAllBuildsState by mutableStateOf(true)

    /** Fallback stage bounds for nodes without an explicit frame (fed by the stage overlay). */
    var stageBoundsProvider: ((String) -> Rect?)? = null

    /** What a node that draws less than its box covers of it (a code card that hugs its code), fed by the stage overlay. */
    var stageContentSizeProvider: ((String) -> Size?)? = null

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
        internal set
    /** Whether the in-place editor opens with all its text selected, so typing replaces it (a new text box). */
    internal var inlineSelectAllOnStart: Boolean = false
        private set
    /** Set by the in-place text editor: writes its last keystroke to the live preview, then returns the session's states, oldest first. */
    internal var inlineEditFlush: (() -> List<InPlaceTextSession.Snapshot>)? = null

    /** Notices emitted when manual fragment delays are pruned after a text edit. */
    var remapNotices: List<ManualDelayRemapNotice> by mutableStateOf(emptyList())
        internal set

    /** What the last paste left out, or `null`. The stage shows it ([StagePasteNotice]). */
    internal var pasteNotice: PasteNotice? by mutableStateOf(null)

    private var activeTx: EditTransaction? = null
    private var gestureStartDocument: DeckDocument? = null
    /** The open live text edit: its owner and its remap notices (published on commit), or `null`. */
    private var liveTextEdit: LiveTextEdit? by mutableStateOf(null)
    /** Who owns the open live text edit. The stage editor's own preview writes are the only Stage writes. */
    val liveTextOwner: LiveTextOwner? get() = liveTextEdit?.owner
    private var writingStagePreview = false
    internal val nudgeBurst = NudgeBurst()

    // Any other writer of the store (lint fix, slide operations, speaker notes, timeline, theme) saves
    // the open stage session or the inspector's typed text first, instead of being refused by its open transaction.
    init { store.beforeEdit = { yieldStageSession().also { commitLiveTextEdit() } } }
    init { store.onExternalChange = ::keepEditedStep }

    /** Another program changed the deck: a field with a typed value saves it on the step where it was typed. */
    private fun keepEditedStep(before: DeckDocument, after: DeckDocument) {
        val was = slideIn(before) ?: return
        val now = after.slides.firstOrNull { it.id == was.id } ?: return
        val step = editedStep.also { it.follow(was, now) }
        // Another step has the number now. A field for that one starts without the text typed for the old one.
        if (step.isGone) editedStep = EditedStep(step.beat)
    }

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

    /** The stage overlay's reads, derived so a Timeline bar drag does not recompose it (see [StageChromeReads]). */
    internal val stageChromeReads: StageChromeReads by lazy { StageChromeReads(this) }

    fun activeSlideNodes(): List<NodeSpec> =
        activeSlide()?.let { DocumentThemeResolver.flattenNodes(it.nodes) }.orEmpty()

    fun selectedBaseNode(): NodeSpec? {
        val id = selectedNodeId ?: return null
        val slide = activeSlide() ?: return null
        return DocumentThemeResolver.findNode(slide.nodes, id)
    }

    fun selectedResolvedNode(): NodeSpec? = selectedBaseNode()?.let { JsonMergePatch.resolveNodeAtBeat(it, activeBeat) }

    fun selectedSpecimenDeclaration(): SpecimenDeclaration? {
        val ref = selectedResolvedNode()?.specimen?.ref ?: return null
        return specimens.find(ref)
    }

    fun selectLocation(slideId: String, beat: Int) {
        if (activeSlideId != slideId || activeBeat != beat) {
            saveInlineTextEdit()
            commitLiveTextEdit()
            cancelStageDragPreview() // A move is saved on the active build step, so it cannot go on to another one.
        }
        if (activeSlideId != slideId) {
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
        growOtherBuildsAfterResize()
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
    internal fun yieldStageSession() = if (!writingStagePreview && inlineEditingNodeId != null) saveInlineTextEdit() else Unit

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
        when {
            tx != null && tx.isActive -> tx.cancel()
            store.hasOpenTransaction -> store.cancelActiveTransaction()
            else -> return false
        }
        activeTx = null
        // The pointer drag that wrote through the gesture writes nothing more ([EditDrags]).
        EditDrags.cancel()
        return true
    }

    /** Undo commits a live text edit first, so it is undone as one step and can be redone. */
    fun performUndo() {
        if (inlineEditingNodeId != null) return // The stage session stays open with its text.
        commitLiveTextEdit()
        onUndoRequest?.let { return it() }
        if (dragPreviewNodeId != null) return cancelStageDragPreview() // Only the move goes away.
        cancelGesture()
        val undone = store.document
        store.undo()
        pruneMissingSelection(undoneDocument = undone)
    }

    fun performRedo() {
        if (inlineEditingNodeId != null || dragPreviewNodeId != null) return // A stage move ends first.
        commitLiveTextEdit()
        onRedoRequest?.let { return it() }
        cancelGesture()
        store.redo()
        pruneMissingSelection()
    }

    /** Makes one edit of the document. An edit for [at] is refused when a reload removed its build. */
    internal fun applyMutation(
        label: String,
        useActiveGesture: Boolean,
        mergeKey: Any? = null,
        at: NodeEditTarget? = null,
        transform: (DeckDocument) -> DeckDocument,
    ): Boolean {
        if (at?.isGone == true) return false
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
        return store.edit(label, mergeKey, transform)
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
    ): Boolean =
        patchNodesTransform(patches, at, prepare)?.let { applyMutation(label, useActiveGesture, at = at, transform = it) } ?: false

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
                }.let { growFrameAfterTextEdit(acc, it, slideId, id, 0, true, patch) }
            }
        }
    }

    /** Resets [keyPath] on [nodeIds], [nodeId] or the selected nodes: see [resetValues]. */
    fun resetPropertyAtCurrentBeat(
        label: String,
        keyPath: List<String>,
        nodeId: String? = null,
        nodeIds: List<String>? = null,
    ): Boolean = resetValues(label, (nodeIds ?: targetsFor(nodeId)).associateWith { keyPath })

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
        snap: (Double) -> Double = ::snapHalfUnit,
    ): Boolean {
        val framePatch = buildJsonObject {
            x?.let { put("x", snap(it)) }
            y?.let { put("y", snap(it)) }
            w?.let { put("w", snap(it).coerceAtLeast(1.0)) }
            h?.let { put("h", snap(it).coerceAtLeast(1.0)) }
        }
        if (framePatch.isEmpty()) return false
        val patch = buildJsonObject { put("frame", framePatch) }
        return applyScoped("Edit frame", "Edit frame on all Build Steps", patch, allBeats, useActiveGesture, nodeId)
    }

    fun setOpacity(
        opacity: Double,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val clamped = opacity.coerceIn(0.0, 1.0)
        val patch = buildJsonObject { put("opacity", clamped) }
        return applyScoped("Edit opacity", "Edit opacity on all Build Steps", patch, allBeats, useActiveGesture)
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
        return applyScoped("Edit scale", "Edit scale on all Build Steps", patch, allBeats, useActiveGesture)
    }

    // ── Fill, Stroke, Surface ────────────────────────────────────────────────────────────────────

    /** Sets the fill of every selected shape that draws one. A line does not, so it is left out. */
    fun setShapeFill(colorTokenOrHex: String?, useActiveGesture: Boolean = false): Boolean {
        val value: JsonElement = if (colorTokenOrHex == null) JsonNull else JsonPrimitive(colorTokenOrHex)
        val patch = JsonMergePatch.nestedPatch(listOf("shape", "fill"), value)
        return applyPatchAtCurrentBeat("Edit fill", patch, useActiveGesture = useActiveGesture, at = nodeEditTarget(shapeTargetIds { it.drawsFill }))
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
        return applyScoped("Edit padding", "Edit padding on all Build Steps", patch, allBeats, useActiveGesture)
    }

    // ── Text Properties & Provenance-Safe Text Edits ─────────────────────────────────────────────

    /** `letterSpacing` as `letter spacing`: without the "text", the undo name of any field fits the menu. */
    private fun textFieldWords(field: String): String =
        field.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ").lowercase()

    fun setTextProperty(
        field: String,
        value: JsonElement,
        useActiveGesture: Boolean = false,
        allBeats: Boolean = false,
    ): Boolean {
        val patch = JsonMergePatch.nestedPatch(listOf("text", field), value)
        return applyScoped("Edit text.$field", "Edit ${textFieldWords(field)} on all Build Steps", patch, allBeats, useActiveGesture)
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
        startFrom: (DeckDocument) -> DeckDocument = { it }, // The document that a non-[live] edit is applied to.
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
            val start = if (live) activeGestureStartDocument() ?: current else startFrom(current)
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
                    applyTextOnAllBuilds(doc, slideId, id, beat, finalText, keepStepFormatting = nodeIds.size == 1)
                }
                capturedNotices = capturedNotices + nextNotices
                growFrameToFitText(next, slideId, id, beat, allBuilds, textHeightMeasurer, before = doc)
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
        val moving = rawMoving.filterTo(LinkedHashSet()) { DocumentElementArrangeOps.canMove(this, it) }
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

    /** Nudges every selected node by `(dx, dy)` stage units at the active beat. Quick presses in a row are one undo step. */
    fun nudgeSelectedNodes(dx: Double, dy: Double, nowMs: Long = System.currentTimeMillis()): Boolean =
        DocumentElementArrangeOps.nudgeSelected(this, dx, dy, nowMs)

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
    private var resizeWeightedSide: WeightedSide? = null // This size comes from the weight: a resize never writes it.
    private var resizeHuggedSizes = HuggedSizes()
    private var resizeSpace = ContainerSpace(null)
    private var groupResize: StageGroupResize? = null

    /** Begins an interactive 8-handle resize transaction (`store.begin`/`update`/`commit`, 1 undo step). */
    fun beginResizeGesture(nodeId: String, initialFrame: FrameSpec): Boolean {
        if (store.isReadOnly) return false
        if (nodeId !in selectedNodeIds) selectedNodeId = nodeId
        if (!beginGesture("Resize ${displayNameOf(nodeId)}")) return false
        resizePreviewNodeId = nodeId
        resizePreviewFrame = initialFrame
        resizeStartFrame = initialFrame
        resizeSpace = ContainerSpace.of(activeSlide(), activeBeat, nodeId)
        resizeParentOrigin = DocumentElementArrangeOps.parentContentStageOrigin(this, nodeId)
        resizeIsFlowChild = DocumentElementArrangeOps.isFlowChild(this, nodeId)
        resizeWeightedSide = weightedSideOf(activeSlide(), nodeId, activeBeat)
        resizeHuggedSizes = huggedSizesOf(activeSlide(), nodeId, activeBeat)
        return true
    }

    /** Updates the active resize transaction, snapped with [ContainerSpace.snap], so stage content reflows live. */
    fun updateResizeGesture(nodeId: String, nextFrame: FrameSpec): Boolean {
        val isFlow = resizeIsFlowChild
        val start = resizeStartFrame
        val space = resizeSpace
        // A side that starts thinner than the least size may stay so: Shift keeps a thin element's proportions.
        fun least(startSize: Double?) = minOf(16.0, startSize?.takeIf { it > 0.0 } ?: 16.0)
        val snapped = FrameSpec(
            x = if (isFlow) start?.x else nextFrame.x?.let(space::snap),
            y = if (isFlow) start?.y else nextFrame.y?.let(space::snap),
            w = nextFrame.w?.takeUnless { resizeWeightedSide == WeightedSide.Width }?.let { space.snap(it).coerceAtLeast(least(start?.w)) },
            h = nextFrame.h?.takeUnless { resizeWeightedSide == WeightedSide.Height }?.let { space.snap(it).coerceAtLeast(least(start?.h)) },
        ).withoutHuggedSizes(resizeHuggedSizes, start, space::snap)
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
            val startLocalRect = Rect(localSx.toFloat(), localSy.toFloat(), (localSx + sw).toFloat(), (localSy + sh).toFloat())
            val beat = activeBeat
            return applyMutation("Resize ${displayNameOf(nodeId)}", useActiveGesture = true) { doc ->
                DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) {
                    DocumentElementArrangeOps.offsetFrameAcrossAllBuilds(it, delta, startLocalRect, activeBeat = beat, snap = space::snap)
                }
            }
        }
        val written = if (isFlow) snapped.copy(x = null, y = null) else snapped
        return writeResizedFrame(nodeId, written, start, parentOrigin, space)
    }

    fun commitResizeGesture() {
        commitGesture() // First: it grows other builds of the element that was resized.
        resizePreviewNodeId = null
        resizePreviewFrame = null
        resizeStartFrame = null
        resizeParentOrigin = Offset.Zero
        resizeIsFlowChild = false
    }

    fun cancelResizeGesture() {
        cancelGesture() // It also ends the resize preview.
    }

    /** Plain display name for undo labels (`Move “Hello stage world”`), never the raw node id. */
    internal fun displayNameOf(nodeId: String): String {
        val node = activeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) } ?: return "element"
        return displayNameOf(node)
    }

    /** The name the Layers list shows for [node] on the active build step: its text there, and a specimen's label. */
    internal fun displayNameOf(node: NodeSpec): String {
        val resolved = JsonMergePatch.resolveNodeAtBeat(node, activeBeat)
        return InspectorDisplayNames.nodeDisplayName(resolved, resolved.specimen?.ref?.let { specimens.find(it)?.label })
    }

    /** Begins a proportional resize of the whole multi-selection from its union handles (1 undo step). */
    fun beginGroupResizeGesture(nodeCount: Int): Boolean {
        if (store.isReadOnly || nodeCount < 2) return false
        groupResize = null
        return beginGesture("Resize $nodeCount elements")
    }

    /** Resizes every node in [startRects] proportionally so their union becomes [nextUnion]. */
    fun updateGroupResizeGesture(startUnion: Rect, nextUnion: Rect, startRects: Map<String, Rect>): Boolean {
        groupResizeIds = startRects.keys
        val group = groupResize ?: StageGroupResize(this, startRects).also { groupResize = it }
        return DocumentElementArrangeOps.resizeGroupTo(this, startUnion, nextUnion, group)
    }

    /** Ends a group resize: [commit] keeps it as one undo step, otherwise it is rolled back. */
    fun endGroupResizeGesture(commit: Boolean) {
        if (commit) commitGesture() else cancelGesture()
        groupResizeIds = emptySet()
    }

    /**
     * Commits a stage drag release as ONE `store.edit` snapping `frame.x` / `frame.y` to `0.5`
     * stage units.
     */
    fun commitStageDrag(nodeId: String, deltaX: Double, deltaY: Double): Boolean {
        cancelStageDragPreview()
        if (abs(deltaX) < 0.01 && abs(deltaY) < 0.01) return false
        val deltas = mapOf(nodeId to Offset(deltaX.toFloat(), deltaY.toFloat()))
        return DocumentElementArrangeOps.moveNodesBy(this, deltas, "Move ${displayNameOf(nodeId)}")
    }

    internal var inlineStartSlideId: String? = null
    internal var inlineStartBeat: Int = 0

    /** Starts inline stage text editing for a single selected text node present on the active beat. */
    fun startInlineEditForSelection(): Boolean =
        DocumentElementInspectorKeys.inlineEditableSelectionId(this)?.let(::startInlineTextEdit) ?: false

    /** Whether [startInlineEditForSelection] would start an edit: one text element, present on this build, selected. */
    fun canStartInlineEditForSelection(): Boolean = DocumentElementInspectorKeys.inlineEditableSelectionId(this) != null

    fun startInlineTextEdit(nodeId: String, selectAll: Boolean = false): Boolean {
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
        inlineSelectAllOnStart = selectAll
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
    ): Boolean {
        val id = inlineEditingNodeId ?: return false
        val oldText = inlineOriginalText
        val startSlideId = inlineStartSlideId
        val startBeat = inlineStartBeat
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
    ): Boolean {
        val id = inlineEditingNodeId ?: return false
        val oldText = inlineOriginalText
        val startSlideId = inlineStartSlideId
        val startBeat = inlineStartBeat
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
        startFrom: (DeckDocument) -> DeckDocument = { it },
    ): Boolean {
        val allBuilds = editAllBuilds && startBeat > 0 // Edits and formats replay on each build step.
        return applyTextEdits(listOf(id), startSlideId, startBeat, live, allBuilds, startFrom) { doc, slideId, nodeId, beat ->
            applyInlineSessionToDocument(doc, slideId, nodeId, beat, oldText, finalText, editsToApply, formats, allBuilds, stageThemeName(), drawnFontWeights, fontAxisCatalog)
        }
    }

    /** Ends the inline edit and rolls back its stage preview, restoring the original text. */
    fun cancelInlineTextEdit() {
        if (liveTextOwner == LiveTextOwner.Stage) cancelGesture()
        inlineEditingNodeId = null
        inlineOriginalText = ""
        inlineSelectAllOnStart = false
        inlineStartSlideId = null
        inlineStartBeat = 0
        textInputHasFocus = false
    }

    /** Whether the arrow keys nudge the selection (see [DocumentElementInspectorKeys.canNudge]). */
    fun canNudgeSelection(): Boolean = DocumentElementInspectorKeys.canNudge(this)
}
