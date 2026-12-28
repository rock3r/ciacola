@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.LocalStoryboard
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import java.awt.Window as AwtWindow
import java.nio.file.Path
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography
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
     * on macOS) click belongs to multi-selection. Review mode and explicit inspect ([inspectModeEnabled])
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
        scope.launch {
            val bitmap = runCatching { cleanLayer?.toImageBitmap() }.getOrNull()
            pendingSelection = PendingReviewSelection(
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

@Composable
private fun ReviewStageLayer(
    coordinator: ReviewStageCoordinator,
    content: @Composable () -> Unit,
) {
    val storyboard: Storyboard? = LocalStoryboard.current
    val formatSize = storyboard?.format?.size ?: IntSize(1920, 1080)
    coordinator.stageFormatSize = formatSize
    coordinator.stageDensity = storyboard?.format?.density?.density

    val cleanStageGraphicsLayer = rememberGraphicsLayer()
    coordinator.activeGraphicsLayer = cleanStageGraphicsLayer

    val scope = rememberCoroutineScope()
    val isAudiencePresenting = LocalAudiencePresenting.current
    val isInspectActive = (coordinator.isCtrlKeyHeld && coordinator.holdToInspectAllowedProvider()) ||
        coordinator.inspectModeEnabled

    DisposableEffect(coordinator) {
        onDispose {
            coordinator.stageRootCoordinates = null
            coordinator.stageBoundsInRoot = null
            coordinator.hoverStagePoint = null
            coordinator.dragStartStagePoint = null
            coordinator.dragCurrentStagePoint = null
            coordinator.stagePinsVisible = false
            coordinator.clearPinCoordinates()
            coordinator.dropPopupsWithStage()
        }
    }

    // When a popup (composer or pin) closes, give the keyboard back to the stage so ←/→ and Esc
    // keep working without clicking the slide first. A text field that the closing click hit keeps it.
    val popupOpen = coordinator.reviewPopupOpen
    var popupWasOpen by remember { mutableStateOf(false) }
    val overviewOpen = LocalOverviewOpen.current // The Overview has the keyboard then.
    LaunchedEffect(popupOpen) {
        if (!popupOpen && popupWasOpen && !overviewOpen) {
            withFrameNanos { }
            if (!coordinator.isExternalTextInputActiveProvider()) {
                runCatching { coordinator.stageFocusRequester.requestFocus() }
            }
        }
        popupWasOpen = popupOpen
    }
    DisposableEffect(coordinator) {
        onDispose {
            coordinator.stageHasFocus = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("ciacola-review-stage")
            .onFocusChanged { coordinator.stageHasFocus = it.hasFocus }
            // On the way up, so a text field or a live specimen in the slide takes its keys first.
            .onKeyEvent { coordinator.reviewPopupOpen && coordinator.reviewPopupOwnsKey(it) }
            .focusRequester(coordinator.stageFocusRequester)
            .reviewPinCommentBinding(coordinator, scope, enabled = !isAudiencePresenting)
            .focusable()
            .onPlaced { coords ->
                coordinator.stageRootCoordinates = coords
                if (coords.isAttached) {
                    coordinator.stageBoundsInRoot = runCatching { coords.boundsInRoot() }.getOrNull()
                }
            }
            // Left by hand: "inspect while Ctrl is held" follows the Ctrl key's own down and up events,
            // and the keymap never sees a lone modifier key.
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.key == Key.CtrlLeft || keyEvent.key == Key.CtrlRight) {
                    coordinator.isCtrlKeyHeld = keyEvent.type == KeyEventType.KeyDown
                }
                false
            }
            .pointerInput(coordinator) {
                // Nothing is consumed here: children still receive the press.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!coordinator.stageHasFocus && coordinator.claimFocusOnPressProvider()) {
                        runCatching { coordinator.stageFocusRequester.requestFocus() }
                    }
                    // A press that nothing consumes (an empty part of the slide) also reaches the slide
                    // surface around the stage, which takes the keyboard for itself in the Main pass. Take
                    // it back at the end of this same press event, and only from there: a popup or editor
                    // that the press opens takes focus later, and so does anything the user moves it to.
                    val heldFocus = coordinator.stageHasFocus
                    awaitPointerEvent(PointerEventPass.Final)
                    if (heldFocus && !coordinator.stageHasFocus &&
                        !coordinator.isAudiencePresentingProvider() && coordinator.claimFocusOnPressProvider()
                    ) {
                        runCatching { coordinator.stageFocusRequester.requestFocus() }
                    }
                }
            }
            .let { base ->
                if (isInspectActive) base.pointerHoverIcon(PointerIcon.Crosshair) else base
            }
            .pointerInput(coordinator) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        // Read for each event: this loop outlives a change of the stage size (a reload of the deck file).
                        val stageSize = coordinator.stageFormatSize
                        val holdToInspect = coordinator.holdToInspectAllowedProvider() &&
                            (event.keyboardModifiers.isCtrlPressed || coordinator.isCtrlKeyHeld)
                        val ctrlNow = holdToInspect || coordinator.inspectModeEnabled

                        val pos = event.changes.firstOrNull()?.position
                        if (!ctrlNow && coordinator.dragStartStagePoint == null) {
                            if (coordinator.hoverStagePoint != null) {
                                coordinator.hoverStagePoint = null
                            }
                            continue
                        }

                        when (event.type) {
                            PointerEventType.Move -> {
                                if (pos != null) {
                                    if (coordinator.dragStartStagePoint != null) {
                                        val clamped = clampStagePoint(pos, stageSize)
                                        coordinator.hoverStagePoint = clamped
                                        coordinator.dragCurrentStagePoint = clamped
                                        event.changes.forEach { it.consume() }
                                    } else if (coordinator.isStagePointOverHud(pos) || coordinator.findVisiblePinAt(pos) != null) {
                                        coordinator.hoverStagePoint = null
                                    } else {
                                        coordinator.hoverStagePoint = pos
                                    }
                                }
                            }

                            PointerEventType.Exit -> {
                                if (coordinator.dragStartStagePoint == null) {
                                    coordinator.hoverStagePoint = null
                                }
                            }

                            PointerEventType.Press -> {
                                if (pos != null && ctrlNow) {
                                    if (coordinator.isStagePointOverHud(pos)) {
                                        coordinator.hoverStagePoint = null
                                        continue
                                    }
                                    val hitPin = coordinator.findVisiblePinAt(pos)
                                    if (hitPin != null) {
                                        coordinator.hoverStagePoint = null
                                        if (event.buttons.isSecondaryPressed) {
                                            event.changes.forEach { it.consume() }
                                            coordinator.togglePin(hitPin.id)
                                        }
                                        continue
                                    }
                                    event.changes.forEach { it.consume() }
                                    val clamped = clampStagePoint(pos, stageSize)
                                    coordinator.selectedPinCommentId = null
                                    coordinator.dragStartStagePoint = clamped
                                    coordinator.dragCurrentStagePoint = clamped
                                    coordinator.hoverStagePoint = clamped
                                }
                            }

                            PointerEventType.Release -> {
                                val start = coordinator.dragStartStagePoint
                                if (start != null) {
                                    event.changes.forEach { it.consume() }
                                    val clampedStart = clampStagePoint(start, stageSize)
                                    val clampedEnd = clampStagePoint(
                                        pos ?: coordinator.dragCurrentStagePoint ?: start,
                                        stageSize,
                                    )
                                    coordinator.dragStartStagePoint = null
                                    coordinator.dragCurrentStagePoint = null
                                    coordinator.isCtrlKeyHeld = false

                                    val rawDrag = clampStageRect(normalizeDragRect(clampedStart, clampedEnd), stageSize)
                                    val significantDrag = isSignificantDrag(rawDrag)
                                    val anchor = clampStagePoint(
                                        if (significantDrag) rawDrag.center else clampedEnd,
                                        stageSize,
                                    )
                                    coordinator.composerEntryPoint = ReviewComposerEntryPoint.ReviewClick
                                    coordinator.openPendingSelectionAt(
                                        scope = scope,
                                        anchor = anchor,
                                        dragRect = rawDrag.takeIf { significantDrag },
                                        cleanLayer = cleanStageGraphicsLayer,
                                    )
                                }
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    cleanStageGraphicsLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(cleanStageGraphicsLayer)
                },
        ) {
            CompositionLocalProvider(LocalReviewStageBridge provides coordinator) {
                content()
            }
        }

        ReviewStageHighlightsAndPins(
            coordinator = coordinator,
            isInspectActive = isInspectActive,
        )
    }
}

/**
 * The hit under the hovering pointer. The off-stage set is read here, in composition, so the hover
 * box follows a node that enters or exits under a pointer that does not move.
 */
@Composable
internal fun rememberHoveredReviewHit(coordinator: ReviewStageCoordinator, isInspectActive: Boolean): ReviewTargetHit? {
    val offStage = coordinator.offStageNodeIdsProvider()
    return remember(coordinator.hoverStagePoint, isInspectActive, offStage) {
        val pt = coordinator.hoverStagePoint
        if (isInspectActive && pt != null && coordinator.dragStartStagePoint == null) coordinator.resolveHoverHit(pt) else null
    }
}

@Composable
private fun ReviewStageHighlightsAndPins(
    coordinator: ReviewStageCoordinator,
    isInspectActive: Boolean,
) {
    val statusPalette = rememberReviewStatusPalette()
    val borderOutline = JewelTheme.globalColors.panelBackground
    val hoveredHit = rememberHoveredReviewHit(coordinator, isInspectActive)

    Canvas(Modifier.fillMaxSize()) {
        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
        val inspectColor = statusPalette.inspectAccent
        val marqueeColor = statusPalette.marqueeAccent

        // Empty canvas falls back to a `Stage` hit: no 48px dashed box for "nothing" under the pointer.
        hoveredHit?.takeIf { it.kind != "Stage" }?.bounds?.toRect()?.let { rect ->
            drawRoundRect(
                color = inspectColor.copy(alpha = 0.12f),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = CornerRadius(8f, 8f),
            )
            drawRoundRect(
                color = inspectColor,
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = CornerRadius(8f, 8f),
                style = Stroke(width = 3f, pathEffect = dash),
            )
        }

        val dragStart = coordinator.dragStartStagePoint
        val dragCurrent = coordinator.dragCurrentStagePoint
        if (dragStart != null && dragCurrent != null) {
            val marquee = clampStageRect(normalizeDragRect(dragStart, dragCurrent), coordinator.stageFormatSize)
            if (isSignificantDrag(marquee)) {
                drawRoundRect(
                    color = marqueeColor.copy(alpha = 0.14f),
                    topLeft = marquee.topLeft,
                    size = marquee.size,
                    cornerRadius = CornerRadius(8f, 8f),
                )
                drawRoundRect(
                    color = marqueeColor,
                    topLeft = marquee.topLeft,
                    size = marquee.size,
                    cornerRadius = CornerRadius(8f, 8f),
                    style = Stroke(width = 3.5f, pathEffect = dash),
                )
            }
        }

        // One outline per selected element when the composer is about several of them.
        coordinator.pendingSelection?.let(::highlightRectsFor).orEmpty().forEach { dto ->
            val active = dto.toRect()
            drawRoundRect(
                color = marqueeColor.copy(alpha = 0.14f),
                topLeft = active.topLeft,
                size = active.size,
                cornerRadius = CornerRadius(8f, 8f),
            )
            drawRoundRect(
                color = marqueeColor,
                topLeft = active.topLeft,
                size = active.size,
                cornerRadius = CornerRadius(8f, 8f),
                style = Stroke(width = 3f),
            )
        }
    }

    // Pins stay off the audience-facing stage (windowed or fullscreen Present) unless reviewing.
    val isAudience = LocalPresentingFullscreen.current || LocalAudiencePresenting.current
    val hidePinsForAudience = isAudience && !coordinator.inspectModeEnabled &&
        coordinator.selectedPinCommentId == null
    val pinsVisible = coordinator.showStageBadges && !hidePinsForAudience
    coordinator.stagePinsVisible = pinsVisible
    if (pinsVisible) {
        val slideComments = coordinator.currentSlideCommentsProvider().filter { it.hasStagePin }
        val density = LocalDensity.current
        val pinSizeDp = 24.dp
        val pinHalfPx = with(density) { (pinSizeDp / 2).roundToPx() }
        coordinator.stagePinRadiusPx = with(density) { (pinSizeDp / 2).toPx() }
        slideComments.forEach { comment ->
            key(comment.id) {
                DisposableEffect(coordinator, comment.id) {
                    onDispose {
                        coordinator.unregisterPinCoordinates(comment.id)
                    }
                }
                val displayNumber = coordinator.commentDisplayNumberProvider(comment.id)
                val pinColor = statusPalette.colorFor(comment.status)
                val pinCenter = computeStagePinCenter(
                    comment = comment,
                    stageFormatSize = coordinator.stageFormatSize,
                    pinRadiusPx = coordinator.stagePinRadiusPx,
                )
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = pinCenter.x.roundToInt() - pinHalfPx,
                                y = pinCenter.y.roundToInt() - pinHalfPx,
                            )
                        }
                        .size(pinSizeDp)
                        .onPlaced { coords ->
                            coordinator.registerPinCoordinates(comment.id, coords)
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clip(CircleShape)
                        .background(pinColor)
                        .border(1.5.dp, borderOutline, CircleShape)
                        .clickable { coordinator.togglePin(comment.id) }
                        .testTag("ciacola-review-pin-$displayNumber"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = displayNumber.toString(),
                        color = statusPalette.pinBadgeForeground,
                        style = JewelTheme.typography.small.copy(fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    } else {
        coordinator.clearPinCoordinates()
    }
}

/**
 * Computes the stage pin center offset to the top-right corner outside/on the border of the
 * comment's target bounds (so pins never stamp over glyph strokes), clamped inside `[4..1916, 4..1076]`
 * for a 1920×1080 stage with full pin clearance.
 */
fun computeStagePinCenter(
    comment: SlideReviewComment,
    stageFormatSize: IntSize,
    pinRadiusPx: Float = 12f,
): Offset {
    val formatW = stageFormatSize.width.toFloat().coerceAtLeast(16f)
    val formatH = stageFormatSize.height.toFloat().coerceAtLeast(16f)
    val bounds = (comment.selectionBounds ?: comment.target.bounds)
        ?.takeIf { comment.target.kind != "Stage" && it.width > 0f && it.height > 0f }
    val rawX = if (bounds != null) bounds.right + 4f else comment.stageX
    val rawY = if (bounds != null) bounds.top - 4f else comment.stageY
    val minX = (4f + pinRadiusPx).coerceAtMost(formatW / 2f)
    val maxX = (formatW - 4f - pinRadiusPx).coerceAtLeast(minX)
    val minY = (4f + pinRadiusPx).coerceAtMost(formatH / 2f)
    val maxY = (formatH - 4f - pinRadiusPx).coerceAtLeast(minY)
    return Offset(
        x = rawX.coerceIn(minX, maxX),
        y = rawY.coerceIn(minY, maxY),
    )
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
