@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeSpec
import java.awt.Window as AwtWindow
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

data class SlideCaptureContext(
    val sceneIndex: Int = 0,
    val frameIndex: Int = 0,
    val sceneCount: Int = 1,
    val frameCount: Int = 1,
)

data class PendingReviewSelection(
    val sceneIndex: Int = 0,
    val frameIndex: Int = 0,
    val sceneCount: Int = 1,
    val frameCount: Int = 1,
    val sceneTitle: String = "",
    val stageX: Float,
    val stageY: Float,
    val selectionBounds: StageRectDto?,
    val target: ReviewTargetHit,
    val sceneHeader: String,
    val stageFormatSize: IntSize,
    val capturedBitmap: ImageBitmap?,
    val initialNote: String? = null,
    /** The timeline animation the comment is about (see [openComposerForAnimation]). */
    val animation: ReviewAnimationRef? = null,
    /** The timeline bar or tick the composer opens next to, in its window's root coordinates. */
    val anchorBoundsInRoot: Rect? = null,
    val anchorWindowToken: Any? = null,
    /** The other selected elements, when "Ask Agent…" asks about several (see [openComposerForElements]). */
    val additionalTargets: List<ReviewTargetHit> = emptyList(),
)

private data class RegisteredEntry(
    val kind: String,
    val label: String,
    val textSnippet: String,
    val isContainer: Boolean,
    val coordinates: LayoutCoordinates,
    val nodeId: String? = null,
    val drawnNode: NodeSpec? = null,
    val contentExtent: NodeContentExtent? = null,
)

/**
 * Coordinates 1920x1080 slide stage hit-testing, clean [GraphicsLayer] screenshot capture,
 * and active review pin selection between the Storyboard scene decorator and outer window popups.
 */
/** Compose Desktop's internal `ComposeWindow.getSemanticsOwners`, looked up once per process. */
private val getSemanticsOwnersMethod by lazy {
    runCatching { ComposeWindow::class.java.getMethod("getSemanticsOwners") }.getOrNull()
}

class ReviewStageCoordinator : ReviewStageBridge {
    internal var stageRootCoordinates: LayoutCoordinates? = null
    internal var stageBoundsInRoot by mutableStateOf<Rect?>(null)
    internal var stageFormatSize by mutableStateOf(IntSize(1920, 1080))

    /** The slide's own density (Storyboard's scene density), for the popup anchor log only. */
    internal var stageDensity: Float? = null
    internal var activeGraphicsLayer: GraphicsLayer? = null

    /** Where the open comment composer came from. Used only by [ReviewPopupAnchorLog]. */
    internal var composerEntryPoint: ReviewComposerEntryPoint = ReviewComposerEntryPoint.Unknown

    /** Captures a clean stage snapshot bitmap from the active GraphicsLayer, or `null` if unavailable. */
    suspend fun captureCleanStageBitmap(): ImageBitmap? =
        runCatching { activeGraphicsLayer?.toImageBitmap() }.getOrNull()

    var currentSceneHeader by mutableStateOf("")
        private set

    var currentSceneTitle by mutableStateOf("")
        private set

    var inspectModeEnabled by mutableStateOf(false)
    var showStageBadges by mutableStateOf(true)

    internal var isCtrlKeyHeld by mutableStateOf(false)
    internal var hoverStagePoint by mutableStateOf<Offset?>(null)
    internal var dragStartStagePoint by mutableStateOf<Offset?>(null)
    internal var dragCurrentStagePoint by mutableStateOf<Offset?>(null)

    var pendingSelection by mutableStateOf<PendingReviewSelection?>(null)
    var selectedPinCommentId by mutableStateOf<String?>(null)

    /** Whether the comment composer or a pin's popup is open. */
    internal val reviewPopupOpen: Boolean get() = pendingSelection != null || selectedPinCommentId != null

    var composerDraftText by mutableStateOf("")
    internal val composerDrafts = ReviewComposerDrafts()

    /** The discarded comments of each deck shown so far, by its review folder. */
    internal val trashByDeck = mutableMapOf<Path, ReviewTrash>()

    fun clearComposerDraft() {
        composerDraftText = ""
    }

    /**
     * Focus target on the stage: review popups own their own focus, so when one closes the
     * keyboard is handed back here (key events bubble from the stage to the story navigation).
     */
    val stageFocusRequester = FocusRequester()

    internal var currentSlideCommentsProvider: () -> List<SlideReviewComment> = { emptyList() }
    internal var commentDisplayNumberProvider: (String) -> Int = { id ->
        (currentSlideCommentsProvider().indexOfFirst { it.id == id } + 1).coerceAtLeast(1)
    }
    internal var currentSlideContextProvider: () -> SlideCaptureContext = { SlideCaptureContext() }

    /** How many Build Steps slide [sceneIndex] has; set by the review overlay. */
    internal var frameCountProvider: (sceneIndex: Int) -> Int = { 1 }
    internal var hudBoundsInRoot by mutableStateOf<Rect?>(null)
    internal var stagePinsVisible by mutableStateOf(false)
    internal var stagePinRadiusPx: Float = 12f

    fun isStagePointOverHud(stagePoint: Offset): Boolean {
        val hud = hudBoundsInRoot ?: return false
        val root = stageRootCoordinates?.takeIf { it.isAttached } ?: return false
        val rootPoint = runCatching { root.localToRoot(stagePoint) }.getOrNull() ?: return false
        return hud.contains(rootPoint)
    }

    private val entries = mutableStateMapOf<Any, RegisteredEntry>()
    private val pinCoordinates = mutableStateMapOf<String, LayoutCoordinates>()

    internal fun registerPinCoordinates(commentId: String, coordinates: LayoutCoordinates) {
        pinCoordinates[commentId] = coordinates
    }

    internal fun unregisterPinCoordinates(commentId: String) {
        pinCoordinates.remove(commentId)
    }

    internal fun clearPinCoordinates() {
        pinCoordinates.clear()
    }

    internal fun findVisiblePinAt(stagePoint: Offset): SlideReviewComment? {
        if (!showStageBadges || !stagePinsVisible) return null
        val root = stageRootCoordinates?.takeIf { it.isAttached }
        val fallbackRadius = stagePinRadiusPx.coerceAtLeast(1f)
        return currentSlideCommentsProvider().filter { it.hasStagePin }.asReversed().firstOrNull { comment ->
            val coords = pinCoordinates[comment.id]?.takeIf { it.isAttached }
            val bounds = if (root != null && coords != null) {
                runCatching { root.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull()
            } else {
                null
            }
            if (bounds != null && bounds.width > 0f && bounds.height > 0f) {
                val radius = minOf(bounds.width, bounds.height) / 2f
                (stagePoint - bounds.center).getDistance() <= radius
            } else {
                (stagePoint - Offset(comment.stageX, comment.stageY)).getDistance() <= fallbackRadius
            }
        }
    }

    /** Goes up when a popup closes on purpose, and not when the stage only goes away for a rebuild. */
    internal var popupDismissals by mutableIntStateOf(0)
        private set

    fun dismissActivePopups() {
        popupDismissals++
        dropPopupsWithStage()
    }

    internal fun dropPopupsWithStage() {
        pendingSelection = null
        selectedPinCommentId = null
    }

    internal fun togglePin(commentId: String) {
        val wasSelected = selectedPinCommentId == commentId
        dismissActivePopups()
        if (!wasSelected) selectedPinCommentId = commentId
    }

    override fun updateSceneHeader(header: String) {
        currentSceneHeader = header
    }

    override fun updateSceneTitle(title: String) {
        currentSceneTitle = title
    }

    /** Optional fallback resolving a stage point/drag rect to a document `nodeId` (e.g. via `StageInspectionRegistry`). */
    var fallbackNodeIdResolver: ((stagePoint: Offset, dragRect: Rect?) -> String?)? = null

    /** Optional fallback resolving a document `nodeId` to stage bounds for keyboard comment pinning. */
    var fallbackNodeBoundsResolver: ((nodeId: String) -> Rect?)? = null

    /**
     * The document node ids that are not on stage at the playhead: their build-in has not started, or
     * their build-out has finished. Hover, clicks and drags skip their targets, so they get no review
     * bounding box and the pointer reaches what is visible under them. Set by the host.
     */
    var offStageNodeIdsProvider: () -> Set<String> = { emptySet() }

    /** Element id captured when switching to Review mode with a selection, for keyboard comment pinning. */
    var preferredTargetNodeId by mutableStateOf<String?>(null)

    /** Whether a text input elsewhere has the keyboard: the pin key then waits. "Ask Agent…" does not. */
    var isExternalTextInputActiveProvider: () -> Boolean = { false }

    /**
     * When it answers `true`, a press on the stage takes keyboard focus back to the stage (for
     * example from the timeline), so arrow nudges and stage shortcuts follow the pointer. Hosts
     * answer `false` while a stage-hosted editor (inline text edit) must keep its own focus.
     */
    var claimFocusOnPressProvider: () -> Boolean = { false }

    /**
     * When it answers `false`, holding Ctrl no longer arms inspect and Ctrl+Click no longer opens the
     * comment composer. Hosts answer `false` while the stage is in an editing mode, where Ctrl (or `⌘`
     * on macOS) click belongs to multi-selection, and while an audience sees the stage. Review mode and explicit inspect ([inspectModeEnabled])
     * are unaffected.
     */
    var holdToInspectAllowedProvider: () -> Boolean = { true }

    private var audiencePresentingProviderState: () -> Boolean by mutableStateOf({ false })

    /**
     * Guard that blocks opening the comment composer (keyboard pin, Ask Agent) and pauses background
     * disk polling while the stage is in front of an audience. Studio answers `true` only in Present
     * mode or fullscreen presenting, not merely because the Presenter View is open.
     */
    var isAudiencePresentingProvider: () -> Boolean
        get() = audiencePresentingProviderState
        set(value) {
            if (audiencePresentingProviderState !== value) {
                audiencePresentingProviderState = value
            }
        }

    /** Tracks whether the Story stage subtree currently holds keyboard focus. */
    var stageHasFocus: Boolean by mutableStateOf(false)
        internal set

    /**
     * Whether a control of the HUD or the activity notice over the stage holds keyboard focus. These
     * sit beside the stage, not in it, so Studio must not take the keyboard back from them.
     */
    var stageOverlayHasFocus: Boolean by mutableStateOf(false)
        internal set

    /**
     * Studio's command gate, so one `F3` press runs the Review window's own binding at most once;
     * `null` runs the binding directly.
     */
    var commandGate: StudioCommandGate? = null

    /**
     * What `F3` does instead of toggling inspect mode on its own. Studio sets it to switch to and
     * from Review mode, so `F3` never arms inspect while Studio stays in Edit (#197).
     */
    var keyboardToggleOverride: (() -> Unit)? = null

    /** Toggles inspect mode (or runs [keyboardToggleOverride]) from a key binding, through [commandGate]. */
    fun toggleInspectModeFromKeyboard() {
        val toggle = keyboardToggleOverride ?: { inspectModeEnabled = !inspectModeEnabled }
        commandGate?.run(StudioActions.SwitchReviewEdit.id, StudioCommandGate.Origin.Keyboard, toggle) ?: toggle()
    }

    override fun registerTarget(
        key: Any,
        kind: String,
        label: String,
        textSnippet: String,
        isContainer: Boolean,
        coordinates: LayoutCoordinates,
        nodeId: String?,
        drawnNode: NodeSpec?,
        contentExtent: NodeContentExtent?,
    ) {
        entries[key] = RegisteredEntry(
            kind = kind,
            label = label,
            textSnippet = textSnippet,
            isContainer = isContainer,
            coordinates = coordinates,
            nodeId = nodeId,
            drawnNode = drawnNode,
            contentExtent = contentExtent,
        )
    }

    override fun unregisterTarget(key: Any) {
        entries.remove(key)
    }

    internal fun snapshotRegisteredTargets(): List<RegisteredTargetSnapshot> {
        val root = stageRootCoordinates?.takeIf { it.isAttached } ?: return emptyList()
        return entries.mapNotNull { (key, entry) ->
            val coords = entry.coordinates.takeIf { it.isAttached } ?: return@mapNotNull null
            // What the node draws, after its own `scale` about `origin`, not just its layout frame,
            // and only the part of the frame it draws in (a code card that hugs its code).
            val rect = runCatching { NodeDrawTransform.drawnBoundsIn(root, coords, entry.drawnNode, entry.contentExtent?.size) }.getOrNull()
                ?: return@mapNotNull null
            if (rect.width <= 0f || rect.height <= 0f) return@mapNotNull null
            RegisteredTargetSnapshot(
                id = key,
                kind = entry.kind,
                label = entry.label,
                textSnippet = entry.textSnippet,
                isContainer = entry.isContainer,
                stageBounds = rect,
                nodeId = entry.nodeId,
            )
        }
    }

    internal fun collectDesktopSemanticsHits(): List<ReviewTargetHit> {
        val rootBox = stageBoundsInRoot ?: return emptyList()
        if (rootBox.width <= 0f || rootBox.height <= 0f) return emptyList()
        val formatW = stageFormatSize.width.toFloat().coerceAtLeast(1f)
        val formatH = stageFormatSize.height.toFloat().coerceAtLeast(1f)

        val composeWindows = runCatching {
            AwtWindow.getWindows().filterIsInstance<ComposeWindow>().filter { it.isShowing }
        }.getOrDefault(emptyList())
        if (composeWindows.isEmpty()) return emptyList()

        val storyWin = composeWindows.firstOrNull { it.title.endsWith("- Story") } ?: composeWindows.first()
        val hits = mutableListOf<ReviewTargetHit>()

        fun findReviewStageRoot(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == "ciacola-review-stage") {
                return node
            }
            for (child in node.children) {
                findReviewStageRoot(child)?.let { return it }
            }
            return null
        }

        fun isInternalDebugDescription(text: String): Boolean =
            text.startsWith("selected=") ||
                text.startsWith("previewScale=") ||
                text.startsWith("zoom=")

        fun walk(node: SemanticsNode, enclosingDocNodeId: String? = null) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
            if (
                tag.startsWith("doc-ghost-node-") ||
                (tag.startsWith("ciacola-review-") && tag != "ciacola-review-stage") ||
                tag.startsWith("ciacola-hud-") ||
                tag.startsWith("ciacola-timeline-") ||
                tag == "ciacola-stage-selection-overlay" ||
                tag == "ciacola-preview-zoom-reset" ||
                tag == "ciacola-inspector-vscrollbar"
            ) {
                return
            }
            val currentDocNodeId = if (tag.startsWith("doc-node-")) {
                tag.removePrefix("doc-node-").takeIf { it.isNotEmpty() } ?: enclosingDocNodeId
            } else {
                enclosingDocNodeId
            }

            if (tag != "ciacola-review-stage" && tag != "ciacola-preview-viewport") {
                val textList = node.config.getOrNull(SemanticsProperties.Text)
                val joinedText = textList?.joinToString("") { it.text }?.trim().orEmpty()
                val desc = if (tag.startsWith("ciacola-")) {
                    ""
                } else {
                    node.config.getOrNull(SemanticsProperties.ContentDescription)
                        ?.joinToString(" ")
                        ?.trim()
                        ?.takeUnless(::isInternalDebugDescription)
                        .orEmpty()
                }
                val snippet = joinedText.ifBlank { desc }
                if (snippet.isNotBlank()) {
                    val b = node.boundsInRoot
                    if (b.overlaps(rootBox) && b.width > 1f && b.height > 1f) {
                        val stageRect = StageRectDto(
                            left = ((b.left - rootBox.left) / rootBox.width) * formatW,
                            top = ((b.top - rootBox.top) / rootBox.height) * formatH,
                            right = ((b.right - rootBox.left) / rootBox.width) * formatW,
                            bottom = ((b.bottom - rootBox.top) / rootBox.height) * formatH,
                        )
                        hits += ReviewTargetHit(
                            kind = "Text",
                            label = snippet.take(48),
                            textSnippet = snippet,
                            bounds = stageRect,
                            nodeId = currentDocNodeId,
                        )
                    }
                }
            }
            node.children.forEach { walk(it, currentDocNodeId) }
        }

        runCatching {
            @Suppress("UNCHECKED_CAST")
            val owners = getSemanticsOwnersMethod?.invoke(storyWin) as? Collection<SemanticsOwner>
            owners?.forEach { owner ->
                val stageNode = findReviewStageRoot(owner.unmergedRootSemanticsNode)
                if (stageNode != null) {
                    walk(stageNode)
                }
            }
        }
        return hits
    }

    /** Where semantics hits come from: the Story window's semantics trees, or a stand-in in tests. */
    internal var semanticsHitsSource: () -> List<ReviewTargetHit> = { collectDesktopSemanticsHits() }

    private var hoverSemanticsCache: Pair<Any, List<ReviewTargetHit>>? = null

    /** The deck document's revision, so a deck edit refreshes the hover hits; set by the host. */
    var documentRevisionProvider: () -> Long = { 0L }

    /**
     * The hit under the hovering pointer. The semantics walk is collected once per stage state
     * (slide, build, stage bounds, document revision) and reused while the pointer moves, instead
     * of on every move.
     */
    internal fun resolveHoverHit(stagePoint: Offset): ReviewTargetHit {
        val slide = currentSlideContextProvider()
        val key = listOf(slide.sceneIndex, slide.frameIndex, stageBoundsInRoot, stageFormatSize, documentRevisionProvider())
        val semanticsHits = hoverSemanticsCache?.takeIf { it.first == key }?.second
            ?: semanticsHitsSource().also { hoverSemanticsCache = key to it }
        return resolveHit(stagePoint, dragRect = null, semanticsHits = semanticsHits)
    }

    /** The hit for a click or drag, resolved against freshly collected semantics. */
    internal fun resolveHit(
        stagePoint: Offset,
        dragRect: Rect?,
        semanticsHits: List<ReviewTargetHit> = semanticsHitsSource(),
    ): ReviewTargetHit {
        val offStage = offStageNodeIdsProvider()
        val hit = resolveBestReviewHit(
            stagePoint = stagePoint,
            dragRect = dragRect,
            registeredTargets = snapshotRegisteredTargets().withoutOffStage(offStage) { it.nodeId },
            semanticsHits = semanticsHits.withoutOffStage(offStage) { it.nodeId },
        )
        if (hit.nodeId != null) return hit
        val fallbackId = fallbackNodeIdResolver?.invoke(stagePoint, dragRect) ?: return hit
        return hit.copy(nodeId = fallbackId)
    }

    internal fun openPendingSelectionAt(
        scope: CoroutineScope,
        anchor: Offset,
        dragRect: Rect?,
        cleanLayer: GraphicsLayer?,
        preferredNodeId: String? = null,
        preferredBounds: Rect? = null,
        keepPreferredNodeId: Boolean = false,
    ) {
        val formatSize = stageFormatSize
        val clampedAnchor = clampStagePoint(anchor, formatSize)
        val rawHit = resolveHit(stagePoint = clampedAnchor, dragRect = dragRect)
        val hasPreferred = preferredNodeId != null && preferredBounds != null
        val hit = if (!hasPreferred && keepPreferredNodeId) {
            // An explicit target (Ask Agent…): whatever sits under the anchor is not what the
            // author asked about. A null id means the whole slide; an id without bounds is a
            // hidden or fully transparent element.
            if (preferredNodeId == null) {
                ReviewTargetHit(kind = "Stage", label = "Whole slide")
            } else {
                ReviewTargetHit(kind = "Element", label = preferredNodeId, nodeId = preferredNodeId)
            }
        } else if (hasPreferred) {
            val preferredEntry = snapshotRegisteredTargets().firstOrNull { it.nodeId == preferredNodeId }
            val preferredBoundsDto = StageRectDto.fromRect(preferredBounds)
            if (preferredEntry != null) {
                ReviewTargetHit(
                    kind = preferredEntry.kind,
                    label = preferredEntry.label,
                    textSnippet = preferredEntry.textSnippet,
                    bounds = preferredBoundsDto,
                    nodeId = preferredNodeId,
                )
            } else {
                rawHit.copy(nodeId = preferredNodeId, bounds = preferredBoundsDto)
            }
        } else {
            rawHit
        }
        val selectionBounds = when {
            dragRect != null -> StageRectDto.fromRect(dragRect)
            hasPreferred -> StageRectDto.fromRect(preferredBounds)
            hit.bounds != null -> hit.bounds
            else -> null
        }
        val capturedSlide = currentSlideContextProvider()
        val capturedSceneTitle = currentSceneTitle
        val capturedSceneHeader = currentSceneHeader
        openComposerWhenReady(scope) {
            val bitmap = runCatching { cleanLayer?.toImageBitmap() }.getOrNull()
            PendingReviewSelection(
                sceneIndex = capturedSlide.sceneIndex,
                frameIndex = capturedSlide.frameIndex,
                sceneCount = capturedSlide.sceneCount,
                frameCount = capturedSlide.frameCount,
                sceneTitle = capturedSceneTitle,
                stageX = clampedAnchor.x,
                stageY = clampedAnchor.y,
                selectionBounds = selectionBounds,
                target = hit,
                sceneHeader = capturedSceneHeader,
                stageFormatSize = formatSize,
                capturedBitmap = bitmap,
            )
        }
    }

    /**
     * Opens a review comment popup pinned to the active target (preferred selected element, hovered
     * stage point, first registered target, or stage center) via keyboard shortcut.
     */
    fun pinCommentAtCurrentTarget(
        scope: CoroutineScope,
        preferredNodeId: String? = preferredTargetNodeId,
        keepPreferredNodeId: Boolean = false,
    ): Boolean {
        if (isAudiencePresentingProvider() ||
            pendingSelection != null ||
            selectedPinCommentId != null ||
            // An explicit target is "Ask Agent…", a command that the author picked: it opens while they type.
            (!keepPreferredNodeId && isExternalTextInputActiveProvider())
        ) {
            return false
        }
        val formatSize = stageFormatSize
        // A node off stage at the playhead gets no pin box, even when it is selected in Layers.
        val offStage = offStageNodeIdsProvider()
        val targets = snapshotRegisteredTargets().withoutOffStage(offStage) { it.nodeId }
        val registeredForNode = preferredNodeId?.let { id -> targets.firstOrNull { it.nodeId == id }?.stageBounds }
        val preferredBounds = registeredForNode ?: preferredNodeId?.let { fallbackNodeBoundsResolver?.invoke(it) }
        val hoverPt = hoverStagePoint?.takeUnless { isStagePointOverHud(it) || findVisiblePinAt(it) != null }
        val rawAnchor = when {
            preferredBounds != null -> preferredBounds.center
            // An explicit target with no bounds (the whole slide, or an element not drawn): pin at
            // the slide centre, not at whatever happens to be hovered or registered first.
            keepPreferredNodeId -> Offset(formatSize.width / 2f, formatSize.height / 2f)
            hoverPt != null -> hoverPt
            else -> {
                val primaryTarget = targets.firstOrNull { !it.isContainer } ?: targets.firstOrNull()
                primaryTarget?.stageBounds?.center
                    ?: collectDesktopSemanticsHits().withoutOffStage(offStage) { it.nodeId }.firstOrNull()?.bounds?.let {
                        Offset((it.left + it.right) / 2f, (it.top + it.bottom) / 2f)
                    }
                    ?: Offset(formatSize.width / 2f, formatSize.height / 2f)
            }
        }
        openPendingSelectionAt(
            scope = scope,
            anchor = rawAnchor,
            dragRect = null,
            cleanLayer = activeGraphicsLayer,
            preferredNodeId = preferredNodeId,
            preferredBounds = preferredBounds,
            keepPreferredNodeId = keepPreferredNodeId,
        )
        return true
    }

    /**
     * "Ask Agent…": opens the comment composer aimed at [nodeId] (the slide when null) in any
     * Studio mode, so an author editing a slide can ask their agent about an element without first
     * switching to Review. An open pin popup gives way; an open composer keeps its draft and this
     * returns false. The request always targets [nodeId], even when it has no bounds on stage
     * (hidden or fully transparent), and a null [nodeId] always targets the whole slide, never an
     * element that happens to be hovered. Without bounds the pin sits at the slide centre.
     */
    fun openComposerForElement(scope: CoroutineScope, nodeId: String?): Boolean {
        if (pendingSelection != null) return false
        selectedPinCommentId = null
        composerEntryPoint = ReviewComposerEntryPoint.AskAgent
        return pinCommentAtCurrentTarget(scope, preferredNodeId = nodeId, keepPreferredNodeId = true)
    }

    val stageDecorator: ContentDecorator = ContentDecorator { content ->
        // Overview thumbnails and previews must never take over (or reset) the live stage. Read once: the live
        // slide still fades out while the Overview opens, and to lay it out in another way then throws.
        val inOverview = LocalOverviewOpen.current.let { open -> remember { open } }
        if (LocalSceneMode.current != SceneMode.Story || inOverview) {
            content()
            return@ContentDecorator
        }
        ReviewStageLayer(coordinator = this, content = content)
    }
}

@Composable
fun rememberReviewStageCoordinator(): ReviewStageCoordinator = remember {
    ReviewStageCoordinator()
}

/**
 * `C` or `⇧⌘M` / `Ctrl+Shift+M` pins a review comment at the inspected selection, while Review inspect is on
 * and no composer, pin popup or other text field is open. Apply it before the surface's `focusable()`.
 */
internal fun Modifier.reviewPinCommentBinding(
    coordinator: ReviewStageCoordinator,
    scope: CoroutineScope,
    enabled: Boolean = true,
): Modifier = shortcut(
    StudioActions.PinReviewComment,
    enabled = enabled &&
        coordinator.inspectModeEnabled &&
        coordinator.pendingSelection == null &&
        coordinator.selectedPinCommentId == null &&
        !coordinator.isExternalTextInputActiveProvider(),
) {
    coordinator.composerEntryPoint = ReviewComposerEntryPoint.ReviewKey
    coordinator.pinCommentAtCurrentTarget(scope)
}

/** [this] without the entries whose node is in [offStage]; entries without a node id stay. */
internal inline fun <T> List<T>.withoutOffStage(offStage: Set<String>, nodeId: (T) -> String?): List<T> =
    if (offStage.isEmpty()) this else filter { nodeId(it)?.let { id -> id in offStage } != true }
