@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.animation.probeAnimation
import dev.sebastiano.ciacola.core.diskErrorReason
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.render.documentImageAspect
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.NewImage
import dev.sebastiano.ciacola.inspector.element.StageHostCallbacks
import dev.sebastiano.ciacola.inspector.element.insertImages
import dev.sebastiano.ciacola.inspector.element.isDragOpen
import dev.sebastiano.ciacola.inspector.element.pruneMissingSelection
import dev.sebastiano.ciacola.inspector.element.saveInlineTextEdit
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.timeline.requestAddTransition
import dev.sebastiano.ciacola.timeline.transitionAfter
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.cueReplanSince
import dev.sebastiano.ciacola.timeline.pruneMissingSelection
import dev.sebastiano.ciacola.timeline.stopPlayOncePreview
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.svg.SVGDOM
import dev.sebastiano.ciacola.ui.EditDrags

internal fun StudioWorkspaceController.pickImageAssetForInsertImpl(): String? {
    imageImportError = null
    imageAssetPicker?.let { picker ->
        return picker.invoke()?.trim()?.takeIf { it.isNotEmpty() }
    }
    val chosen = (imageFileChooser?.invoke() ?: pickImageFile()) ?: return null
    val outcome = importImageAssetWithResult(
        sourceFile = chosen,
        deckId = store.document.id,
        deckDir = lintController.deckDir,
        assetsDir = lintController.assetsDir,
    )
    if (outcome.errorMessage != null) {
        imageImportError = outcome.errorMessage
    }
    return outcome.relativeSrc
}

internal fun StudioWorkspaceController.insertImageFromPickerImpl(
    targetStagePoint: Offset?,
    imageSrc: String?,
): String? {
    if (store.isReadOnly || mode != StudioMode.Edit) return null
    // A return slide draws its hub's elements, so do not ask for a file it cannot show.
    if (elementController.activeSlide()?.reprise != null) return null
    commitOtherActiveGestures()
    imageImportError = null

    val explicit = imageSrc?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) {
        val id = DocumentElementArrangeOps.insertNode(
            controller = elementController,
            kind = InsertElementKind.Image,
            targetStagePoint = targetStagePoint,
            imageSrc = explicit,
        )
        if (id != null) {
            timelineController.refreshSnapshot()
            onRestoreStageFocus?.invoke()
        }
        return id
    }

    imageAssetPicker?.let { picker ->
        val picked = picker.invoke()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val id = DocumentElementArrangeOps.insertNode(
            controller = elementController,
            kind = InsertElementKind.Image,
            targetStagePoint = targetStagePoint,
            imageSrc = picked,
        )
        if (id != null) {
            timelineController.refreshSnapshot()
            onRestoreStageFocus?.invoke()
        }
        return id
    }

    val targetSlideId = elementController.activeSlide()?.id ?: return null
    val targetStore = store
    val chosen = (imageFileChooser?.invoke() ?: pickImageFile()) ?: return null
    val scope = ioScope
    val deckId = targetStore.document.id
    val deckDir = lintController.deckDir
    val assetsDir = lintController.assetsDir
    if (scope != null) {
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                importImageAssetWithResult(
                    sourceFile = chosen,
                    deckId = deckId,
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                )
            }
            // An agent can change the id of the open deck meanwhile. It stays the same deck, with the same image folder.
            if (store !== targetStore) return@launch
            if (outcome.errorMessage != null) {
                imageImportError = outcome.errorMessage
            } else if (outcome.image != null) {
                insertImportedImages(listOf(outcome.image), targetStore, targetSlideId, targetStagePoint)
            }
        }
        return null
    }

    val outcome = importImageAssetWithResult(
        sourceFile = chosen,
        deckId = deckId,
        deckDir = deckDir,
        assetsDir = assetsDir,
    )
    if (outcome.errorMessage != null) {
        imageImportError = outcome.errorMessage
        return null
    }
    val image = outcome.image ?: return null
    val id = insertImages(elementController, listOf(image), targetSlideId, targetStagePoint).firstOrNull()
    if (id != null) {
        timelineController.refreshSnapshot()
        onRestoreStageFocus?.invoke()
    }
    return id
}

/**
 * Puts the imported [images] on [targetSlideId], as one undo step. The copy can end while the user drags or scrubs,
 * and the store takes no other edit during a gesture, so the images then wait for the gesture to end.
 * Does nothing when the deck was switched or the slide was deleted meanwhile.
 */
internal suspend fun StudioWorkspaceController.insertImportedImages(
    images: List<NewImage>,
    targetStore: DeckDocumentStore,
    targetSlideId: String,
    targetStagePoint: Offset?,
) {
    while (store === targetStore && targetStore.document.slides.any { it.id == targetSlideId }) {
        if (insertImages(elementController, images, targetSlideId, targetStagePoint).isNotEmpty()) {
            timelineController.refreshSnapshot()
            if (elementController.activeSlide()?.id == targetSlideId) {
                onRestoreStageFocus?.invoke()
            }
            return
        }
        if (!targetStore.hasOpenTransaction) {
            val what = images.singleOrNull()?.let { "image '${it.src}'" } ?: "${images.size} images"
            imageImportError = "Could not add $what: the deck cannot be edited right now."
            return
        }
        snapshotFlow { targetStore.hasOpenTransaction }.first { open -> !open }
    }
}

internal fun StudioWorkspaceController.insertElementImpl(
    kind: InsertElementKind,
    imageSrc: String?,
): String? {
    if (store.isReadOnly || mode != StudioMode.Edit) return null
    if (kind == InsertElementKind.Image) {
        return insertImageFromPicker(targetStagePoint = null, imageSrc = imageSrc)
    }
    commitOtherActiveGestures()
    val createdId = DocumentElementArrangeOps.insertNode(
        controller = elementController,
        kind = kind,
    )
    if (createdId != null) {
        timelineController.refreshSnapshot()
        onRestoreStageFocus?.invoke()
    }
    return createdId
}

internal fun StudioWorkspaceController.insertSlideImpl(): String? = insertSlideAfter(elementController.activeSlide()?.id)

internal fun StudioWorkspaceController.openAddAnimationForNodeImpl(nodeId: String?) {
    if (store.isReadOnly || mode != StudioMode.Edit) return
    val targetId = nodeId ?: return
    val slideId = elementController.activeSlide()?.id ?: return
    // The new animation goes on one element, and Animate has no Add Animation menu for several.
    if (elementController.selectedNodeIds != setOf(targetId)) {
        elementController.selectNode(targetId)
    }
    // The sync that tells the timeline runs later, and with the old elements Animate drops the request below.
    timelineController.stageSelectionIds = elementController.editTargetIds()
    if (!isInspectorVisible) toggleInspector()
    selectTabInStudio(StudioInspectorTab.Animate)
    val activeSlides = store.document.slides.filter { !it.skipped }
    val sceneIdx = activeSlides.indexOfFirst { it.id == slideId }.coerceAtLeast(0)
    timelineController.updatePresentedLocation(slideId, sceneIdx, elementController.activeBeat)
    timelineController.selectTracksForNode(slideId, targetId)
    timelineController.requestOpenAddAnimationMenu()
}

/** Whether Add Transition can run: Edit mode, a writable deck, and a slide on stage that another slide follows. */
internal fun StudioWorkspaceController.canAddTransitionImpl(): Boolean {
    if (store.isReadOnly || mode != StudioMode.Edit) return false
    val slideId = elementController.activeSlide()?.id ?: return false
    return timelineController.transitionAfter(slideId) != null
}

/**
 * Add Transition (`⇧⌘T` / `Ctrl+Shift+T`, Edit ▸ Add Transition…): selects the transition from the
 * slide on stage to the next one, shows it in the Animate inspector and opens its Type picker.
 */
internal fun StudioWorkspaceController.openAddTransitionImpl(): Boolean {
    if (!canAddTransitionImpl()) return false
    val slideId = elementController.activeSlide()?.id ?: return false
    if (!isInspectorVisible) toggleInspector()
    selectTabInStudio(StudioInspectorTab.Animate)
    return timelineController.requestAddTransition(slideId)
}

/** Adds a Build Step at the end of the presented slide (#145); `false` when read-only or nothing is presented. */
internal fun StudioWorkspaceController.addBuildStepImpl(): Boolean {
    if (store.isReadOnly) return false
    val slideId = timelineController.currentPresentedSlideId ?: return false
    val steps = store.document.slides.firstOrNull { it.id == slideId }?.beats?.size ?: return false
    val before = timelineController.refreshSnapshot()
    // The new step and the slides after it move in one frame; the cue shows where the step went (#514).
    return timelineController.insertBeat(slideId, steps).also { added -> if (added) timelineController.cueReplanSince(before) }
}

internal fun StudioWorkspaceController.cancelAnyActiveGestureImpl(): Boolean {
    // The stage text editor's preview is saved, not rolled back: only its own Esc or Cancel discards.
    elementController.saveInlineTextEdit()
    // A pointer drag (a slider, a curve handle, a numeric field's label scrub) stops first, so the
    // rest of it cannot edit again outside the gesture that rolls back below.
    var cancelled = EditDrags.cancel()
    // A stage move writes nothing until release, so no transaction below stands for it.
    if (elementController.dragPreviewNodeId != null) {
        elementController.cancelStageDragPreview()
        cancelled = true
    }
    if (timelineController.hasActiveGesture) {
        cancelled = timelineController.cancelActiveGesture() || cancelled
    }
    if (elementController.hasActiveTransaction) {
        cancelled = elementController.cancelGesture() || cancelled
    }
    if (themeController.hasActiveTransaction) {
        cancelled = themeController.cancelGesture() || cancelled
    }
    if (store.hasOpenTransaction) {
        store.cancelActiveTransaction()
        cancelled = true
    }
    return cancelled
}

/**
 * Saves what the author is typing and ends an open drag, before Review, Present or "Ask Agent…" takes
 * over. Returns [nodeIds] as they are afterwards: a typed Id renames its element. The order matters:
 * 1. the open text edits (the stage editor and the inspector's Text field) and the colours picked in an open
 *    theme colour popover, or the cancel drops them;
 * 2. an open drag, which would refuse the saves below;
 * 3. every other field with typed text, and the speaker notes.
 */
internal fun StudioWorkspaceController.saveTypingAndEndGestures(nodeIds: List<String> = emptyList()): List<String> {
    elementController.saveOpenTextEdits()
    pendingTextEdits.flushOpenGestures()
    cancelAnyActiveGesture()
    return DocumentElementArrangeOps.idsAfterSave(elementController, nodeIds) { pendingTextEdits.flushAll() }
}

internal fun StudioWorkspaceController.undoImpl(): Boolean {
    // With the stage text editor open, document undo waits: the edit stays open with its text.
    if (elementController.inlineEditingNodeId != null) return false
    // Undo from the App Bar or a menu while a field holds typed text not saved yet acts as ⌘Z in that
    // field: the text goes back and the document is not stepped. Without this, the click would
    // commit the text and undo it, and then the field, losing focus, would save the text again.
    if (pendingTextEdits.revertTyping()) return true
    elementController.commitLiveTextEdit()
    // Undo during a drag or a scrub cancels it: the stage shows the change going away.
    if (cancelAnyActiveGesture()) return true
    // A note typed in the Presenter window is saved first, so this Undo takes back that typing and Redo
    // brings it. Undoing an older edit under it could renumber the Build Steps, and move the text to another.
    pendingTextEdits.flushAll()
    if (!store.canUndo) return false
    timelineController.stopPlayOncePreview() // It shows the change that goes away.
    val undone = store.document
    val target = store.undoTarget
    val before = timelineController.refreshSnapshot()
    store.undo()
    // Re-plans now, and shows a cue on the build steps the undo changed, if any (#514).
    timelineController.cueReplanSince(before)
    // As in Keynote: show the slide and Build Step the undo changed, with its elements selected.
    historyReveal(target, before = undone, after = store.document)?.let(::showHistoryReveal)
    pruneSelectionAfterHistoryChange(undoneDocument = undone)
    dismissEditNotice()
    themeController.clearStatus()
    return true
}

internal fun StudioWorkspaceController.redoImpl(): Boolean {
    if (elementController.inlineEditingNodeId != null) return false
    // Redo waits for a stage move to end, as it does for a handle drag, whose open transaction leaves
    // nothing to redo. The move would otherwise land on the slide and Build Step that Redo shows.
    if (elementController.dragPreviewNodeId != null) return false
    // A field's typed text is saved first, as leaving the field would save it. That ends the redo
    // history, so Redo then does nothing, as ⇧⌘Z in the field does nothing to the document.
    pendingTextEdits.flushAll()
    elementController.commitLiveTextEdit()
    if (!store.canRedo) return false
    timelineController.stopPlayOncePreview()
    val redone = store.document
    val target = store.redoTarget
    val before = timelineController.refreshSnapshot()
    store.redo()
    timelineController.cueReplanSince(before)
    historyReveal(target, before = redone, after = store.document)?.let(::showHistoryReveal)
    pruneSelectionAfterHistoryChange(undoneDocument = null)
    dismissEditNotice()
    themeController.clearStatus()
    return true
}

/**
 * After Undo or Redo, removes selected elements and timeline rows that the change removed, so
 * Delete and Copy act on what is really selected. [undoneDocument] is the document an Undo just
 * left (`null` after Redo): undoing a Duplicate selects the originals again.
 * The element selection goes first: its change moves the timeline selection to the new element.
 */
private fun StudioWorkspaceController.pruneSelectionAfterHistoryChange(undoneDocument: DeckDocument?) {
    elementController.pruneMissingSelection(undoneDocument)
    timelineController.pruneMissingSelection()
}

/** Narrow-window clamp for the right inspector (pure for tests). */
fun effectiveInspectorWidthFor(requestedWidthDp: Float, shellWidthDp: Float): Float {
    val requested = requestedWidthDp.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
    return if (!shellWidthDp.isNaN() && shellWidthDp < NARROW_WINDOW_THRESHOLD_DP) {
        minOf(requested, NARROW_WINDOW_INSPECTOR_WIDTH_DP)
    } else {
        requested
    }
}

/** Whether the right inspector auto-collapses for [shellWidthDp] (`< 900dp`) unless overridden. */
fun isInspectorCollapsedForWidth(shellWidthDp: Float, overrideCollapsed: Boolean?): Boolean {
    if (overrideCollapsed != null) return overrideCollapsed
    return !shellWidthDp.isNaN() && shellWidthDp < COLLAPSE_INSPECTOR_THRESHOLD_DP
}

/**
 * Synchronizes lint pause/resume while presenting, active slide/beat into the timeline and element
 * inspector (paused while presenting with the timeline closed), the specimen keyboard controller,
 * sidecar folding, Present-mode bookkeeping, and bidirectional stage ⇄ timeline selection.
 */
@Composable
fun StudioWorkspaceSyncEffects(
    workspace: StudioWorkspaceController,
    activeSlideId: String?,
    activeBeatIndex: Int,
    animatic: Animatic? = null,
    activeSceneIndex: Int? = null,
    lintResumeScope: CoroutineScope = rememberCoroutineScope(),
) {
    val studioOpen = workspace.isStudioOpen
    val isAudiencePresenting = workspace.isAudiencePresenting
    val pauseTimelineSync = workspace.isTimelineBackgroundSyncPaused
    val lintController = workspace.lintController
    val insightsController = workspace.insightsController
    val timelineController = workspace.timelineController

    SideEffect {
        workspace.ioScope = lintResumeScope
    }

    DisposableEffect(workspace, workspace.elementController) {
        val el = workspace.elementController
        DocumentElementArrangeOps.registerHostCallbacks(
            controller = el,
            callbacks = StageHostCallbacks(
                onAddAnimation = { nodeId -> workspace.openAddAnimationForNode(nodeId) },
                onInsertSlide = { workspace.insertSlide() },
                slideMenuEntries = { workspace.presentedSlideId?.let(workspace::slideMenuEntries).orEmpty() },
                onPickImageAsset = { workspace.pickImageAssetForInsert() },
                onInsertImage = { stagePoint -> workspace.insertImageFromPicker(targetStagePoint = stagePoint) },
                onAskAgent = workspace.reviewAgentRequester,
                onRequestStageFocus = { workspace.onRestoreStageFocus?.invoke() },
                onSaveTypedValues = { workspace.pendingTextEdits.flushAll() },
                reservedElementIds = { slideId -> workspace.elementIdsInUseOutsideDeck(slideId) },
                media = workspace.media,
            ),
        )
        onDispose {
            DocumentElementArrangeOps.unregisterHostCallbacks(el)
        }
    }

    // Plans a reload of the deck file off the UI thread, and a local edit on it at once.
    LaunchedEffect(timelineController) {
        timelineController.keepSnapshotInSync()
    }

    // switchMode asks for stage focus in the same frame that the mode swaps the chrome, so the request
    // misses when that chrome held the keyboard (a clicker's F5 while an inspector field is focused, or
    // Shift+F5 back to Edit). Ask again once the new mode has composed, so the clicker's next key lands.
    // The stage can also lose focus later: when the chrome hides or comes back (the mode change, or
    // the window entering or leaving full screen), the stage is rebuilt in a new place in the tree and
    // the slide surface around it asks for focus for itself. On a busy machine that happens well after
    // the stage first got focus. So for a fixed time after each change, give focus back to the stage
    // when the layout took it: when the slide surface or a focus fallback holds it, or nothing does.
    // Stop for good once the keyboard lands anywhere else (a text field, a popup, Studio chrome, a
    // timeline or Layers control), whatever moved it there, or once the user clicks or presses Tab.
    val mode = workspace.mode
    val fullscreen = workspace.isFullscreenPresenting
    val lastLayout = remember { mutableStateOf(mode to fullscreen) }
    LaunchedEffect(mode, fullscreen) {
        val previous = lastLayout.value
        if (previous == (mode to fullscreen)) return@LaunchedEffect
        lastLayout.value = mode to fullscreen
        val focusMovesAtChange = workspace.userFocusMoveCount
        if (previous.first != mode) {
            withFrameNanos { }
            workspace.onRestoreStageFocus?.invoke()
        }
        withTimeoutOrNull(STAGE_FOCUS_SETTLE_MS) {
            while (true) {
                snapshotFlow { workspace.isStageFocusedProvider() }.first { focused -> !focused }
                withFrameNanos { }
                if (!workspace.mayReturnFocusToStage(focusMovesAtChange)) break
                if (!workspace.isStageFocusedProvider()) workspace.onRestoreStageFocus?.invoke()
            }
        }
    }

    LaunchedEffect(lintController, insightsController, isAudiencePresenting) {
        lintController.setPaused(paused = isAudiencePresenting, resumeScope = lintResumeScope)
        insightsController?.setPaused(paused = isAudiencePresenting, resumeScope = lintResumeScope)
    }

    LaunchedEffect(activeSlideId) {
        workspace.onActiveSlideChanged?.invoke(activeSlideId)
        workspace.keyboardController?.onActiveSlideChanged(activeSlideId)
    }

    LaunchedEffect(
        timelineController,
        activeSlideId,
        activeSceneIndex,
        activeBeatIndex,
        pauseTimelineSync,
        timelineController.isScrubbingRuler,
        timelineController.isTimelineSeekInFlight,
        animatic?.scrubSettling,
    ) {
        if (pauseTimelineSync || activeSceneIndex == null) return@LaunchedEffect
        if (timelineController.isScrubbingRuler || timelineController.isTimelineSeekInFlight || animatic?.scrubSettling == true) {
            return@LaunchedEffect
        }
        if (animatic != null && shouldSkipWorkspacePresentedLocationSync(timelineController, animatic, activeSlideId)) {
            return@LaunchedEffect
        }
        timelineController.updatePresentedLocation(
            slideId = activeSlideId,
            sceneIndex = activeSceneIndex,
            beatIndex = activeBeatIndex,
        )
    }

    LaunchedEffect(activeSlideId, activeBeatIndex, pauseTimelineSync) {
        if (!pauseTimelineSync && activeSlideId != null) {
            val elements = workspace.elementController
            // A drag saves to the build it began on, so a new build of the same slide waits for its end.
            if (elements.activeSlideId == activeSlideId) snapshotFlow { elements.isDragOpen }.first { open -> !open }
            elements.selectLocation(activeSlideId, activeBeatIndex)
        }
    }

    val studioOnStage = workspace.isStudioOnStage
    LaunchedEffect(studioOnStage) { workspace.keyboardController?.isEditMode = studioOnStage }
    LaunchedEffect(studioOpen) {
        if (studioOpen) {
            workspace.syncModeWithOpenTools()
            if (workspace.designSidecarVisibleProvider()) {
                workspace.setDesignSidecarVisible(false)
                workspace.themeSheetOpen = true
            }
            if (workspace.lintSidecarVisibleProvider()) {
                workspace.setLintSidecarVisible(false)
                workspace.issuesDockOpen = true
            }
        } else {
            workspace.elementController.saveInlineTextEdit()
            workspace.elementController.cancelStageDragPreview()
        }
    }

    StudioSelectionSyncEffect(
        workspace = workspace,
        activeSlideId = activeSlideId,
        activeBeatIndex = activeBeatIndex,
        animatic = animatic,
    )
    StudioReloadSelectionEffect(workspace)
}

internal fun shouldSkipWorkspacePresentedLocationSync(
    timelineController: DocumentTimelineController,
    animatic: Animatic,
    activeSlideId: String?,
): Boolean {
    val activeDesc = animatic.stateDescriptors.getOrNull(animatic.activeFromStateIndex)
    val atLockedBoundaryStart = activeDesc?.isBoundaryStart == true &&
        animatic.activeFraction <= 0f &&
        activeDesc.sceneIndex == timelineController.currentPresentedSceneIndex
    if (atLockedBoundaryStart) return true

    val snap = timelineController.snapshot.snapshot
    if (snap.stateSpans.isEmpty()) return false

    val (expectedState, expectedFrac) = snap.stateFractionForTimeMs(timelineController.playheadMs)
    val inActiveZeroDurationSegment = animatic.activeFromStateIndex != animatic.activeToStateIndex &&
        animatic.effectiveDurationNanos() == 0L
    val matchesPlayhead = animatic.activeFromStateIndex == expectedState &&
        (kotlin.math.abs(animatic.activeFraction - expectedFrac) <= 1e-3f ||
            (animatic.activeFraction == 0f && inActiveZeroDurationSegment))
    val expectedSceneIdx = snap.stateSpans.firstOrNull { it.stateIndex == expectedState }?.sceneIndex
    val matchesSlideId = timelineController.currentPresentedSlideId == activeSlideId ||
        (animatic.activeFraction > 0f && timelineController.currentPresentedSceneIndex == expectedSceneIdx)
    return matchesPlayhead && matchesSlideId
}

internal val SUPPORTED_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg")

/** Opens the native OS file picker for image assets (returns `null` when headless or cancelled). */
internal fun pickImageFile(title: String = "Choose Image"): Path? {
    if (GraphicsEnvironment.isHeadless()) return null
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name ->
        val ext = name.substringAfterLast('.', "").lowercase()
        ext in SUPPORTED_IMAGE_EXTENSIONS
    }
    dialog.isVisible = true
    val dir = dialog.directory ?: return null
    val file = dialog.file ?: return null
    return Path.of(dir, file)
}

internal data class ImageImportOutcome(
    val relativeSrc: String? = null,
    val errorMessage: String? = null,
    /** The width of the picture divided by its height. */
    val aspect: Double? = null,
) {
    val image: NewImage? = relativeSrc?.let { NewImage(it, aspect) }
}

/**
 * Resolves [sourceFile] relative to the deck's asset root (copying it into [assetsDir] or
 * `<deckDir>/<deckId>.assets` if stored outside), returning a relative asset `src` compatible with
 * `DocumentDeckLintAssets.resolveAssetPathOnDisk` and `ImagePayload.src`.
 *
 * A file that the deck already has under its name is used again, not copied. An animated GIF or WebP
 * with another extension is copied with its own, because only `.gif` and `.webp` images play.
 *
 * Rejects unsupported extensions and files whose content is not an image, never changes which file an
 * image already in the deck loads from, isolates sibling decks' `*.assets` folders, and catches
 * [IOException] cleanly so errors can be surfaced without throwing out of UI handlers.
 */
internal fun importImageAssetForDeck(
    sourceFile: Path,
    deckId: String,
    deckDir: Path?,
    assetsDir: Path?,
    onError: ((String) -> Unit)? = null,
): String? {
    val outcome = importImageAssetWithResult(
        sourceFile = sourceFile,
        deckId = deckId,
        deckDir = deckDir,
        assetsDir = assetsDir,
    )
    if (outcome.errorMessage != null) {
        onError?.invoke(outcome.errorMessage)
    }
    return outcome.relativeSrc
}

internal fun importImageAssetWithResult(
    sourceFile: Path,
    deckId: String,
    deckDir: Path?,
    assetsDir: Path?,
): ImageImportOutcome {
    val srcAbs = sourceFile.toAbsolutePath().normalize()
    val rawName = srcAbs.fileName?.toString().orEmpty()
    val extLower = rawName.substringAfterLast('.', "").lowercase()
    if (extLower !in SUPPORTED_IMAGE_EXTENSIONS) {
        val supported = SUPPORTED_IMAGE_EXTENSIONS.sorted().joinToString(", ")
        return ImageImportOutcome(
            errorMessage = "Unsupported image file '${rawName.ifBlank { sourceFile.toString() }}'. Supported: $supported.",
        )
    }
    if (!Files.isRegularFile(srcAbs)) {
        return ImageImportOutcome(errorMessage = "Selected image file was not found: $rawName.")
    }

    val bytes = try {
        Files.readAllBytes(srcAbs)
    } catch (e: IOException) {
        return ImageImportOutcome(errorMessage = "Could not read image '$rawName'. ${diskErrorReason(e)}")
    }
    if (!isReadableImage(extLower, bytes)) {
        return ImageImportOutcome(
            errorMessage = "Could not read '$rawName' as an image. The file may be damaged, or in another format than its name says.",
        )
    }

    val playableExtension = playableExtensionFor(extLower, bytes)
    val aspect = documentImageAspect(rawName, bytes)

    // Only treat this deck's own asset roots as already-imported (never sibling `<other>.assets/` dirs).
    val deckRoot = deckDir?.toAbsolutePath()?.normalize()
    val ownAssetsRoots = listOfNotNull(
        assetsDir?.toAbsolutePath()?.normalize(),
        deckRoot?.resolve("$deckId.assets")?.normalize(),
    ).distinct()
    // Where the renderer looks for a `src`, in order: the first folder that has the file wins.
    val searchRoots = (ownAssetsRoots + listOfNotNull(deckRoot)).distinct()
    for (root in ownAssetsRoots) {
        if (srcAbs.startsWith(root)) {
            val rel = root.relativize(srcAbs).toString().replace('\\', '/')
            // A folder searched earlier can hold another file with this name. Then this one needs a copy.
            val loaded = searchRoots.map { it.resolve(rel.trim()) }.firstOrNull { Files.isRegularFile(it) }
            if (rel.isNotEmpty() && !rel.startsWith("..") && loaded == srcAbs && playableExtension == null) {
                return ImageImportOutcome(relativeSrc = rel, aspect = aspect)
            }
        }
    }

    val targetRoot = searchRoots.firstOrNull()
        ?: return ImageImportOutcome(errorMessage = "Deck has no asset directory for importing '$rawName'.")

    return try {
        Files.createDirectories(targetRoot)
        val effectiveName = rawName.ifBlank { "image.png" }
        val dot = effectiveName.lastIndexOf('.')
        val stem = (if (dot > 0) effectiveName.substring(0, dot) else effectiveName)
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('-')
            .ifEmpty { "image" }
        val ext = playableExtension ?: if (dot > 0 && dot < effectiveName.lastIndex) effectiveName.substring(dot) else ""

        // An earlier import of this file. The name comes from the disk, which can ignore upper and lower case.
        fun existingCopy(name: String): String? = searchRoots.map { it.resolve(name) }.firstOrNull { Files.isRegularFile(it) }
            ?.takeIf { it != srcAbs && Files.mismatch(it, srcAbs) == -1L }
            ?.toRealPath(LinkOption.NOFOLLOW_LINKS)?.fileName?.toString()

        // A slide can already show a file with this name from a folder searched later. The copy would
        // hide that file, so it takes another name.
        fun wouldHideAnotherFile(name: String): Boolean = searchRoots.any { root ->
            val other = root.resolve(name)
            root != targetRoot && other != srcAbs && Files.isRegularFile(other)
        }

        // `Logo.png` and `logo.png` are two files on Linux, but a `.ciacola` document cannot hold both.
        val namesInTarget = Files.list(targetRoot).use { files -> files.map { it.fileName.toString() }.toList() }
        fun differsOnlyByCase(name: String): Boolean = namesInTarget.any { it != name && it.equals(name, ignoreCase = true) }

        var name = "$stem$ext"
        var suffix = 2
        while (true) {
            existingCopy(name)?.let { return ImageImportOutcome(relativeSrc = it, aspect = aspect) }
            if (!wouldHideAnotherFile(name) && !differsOnlyByCase(name) && copyToNewFile(srcAbs, targetRoot.resolve(name))) break
            name = "$stem-$suffix$ext"
            suffix++
        }
        ImageImportOutcome(relativeSrc = name, aspect = aspect)
    } catch (e: IOException) {
        ImageImportOutcome(
            errorMessage = "Could not import image '${rawName.ifBlank { "file" }}'. ${diskErrorReason(e)}",
        )
    }
}

/**
 * Copies [source] to [target], or returns `false` when [target] is taken. A link to a file that is
 * not there now (a drive that is not connected) also takes the name, so it is never replaced.
 */
private fun copyToNewFile(source: Path, target: Path): Boolean = try {
    Files.copy(source, target)
    true
} catch (_: FileAlreadyExistsException) {
    false
}

/** The extension that lets an animated GIF or WebP play, or `null` when [extension] already does or [bytes] are a still. */
private fun playableExtensionFor(extension: String, bytes: ByteArray): String? = when {
    extension == "gif" || extension == "webp" || probeAnimation(bytes) == null -> null
    bytes.decodeToString(0, 3) == "GIF" -> ".gif"
    else -> ".webp"
}

/** Whether the renderer can decode [bytes]: it reads `.svg` files as SVG and detects every other format. */
private fun isReadableImage(extension: String, bytes: ByteArray): Boolean = runCatching {
    if (extension == "svg") {
        Data.makeFromBytes(bytes).use { data -> SVGDOM(data).close() }
    } else {
        SkiaImage.makeFromEncoded(bytes).close()
    }
}.isSuccess

/** How long after a mode or full-screen change Studio keeps putting the keyboard back on the stage. */
private const val STAGE_FOCUS_SETTLE_MS = 2_000L

/**
 * Whether Studio may take the keyboard back for the stage: no control holds it ([isControlFocused]),
 * and the user has not clicked or pressed Tab since the count was [movesBefore].
 */
private fun StudioWorkspaceController.mayReturnFocusToStage(movesBefore: Int): Boolean =
    !isControlFocused && userFocusMoveCount == movesBefore
