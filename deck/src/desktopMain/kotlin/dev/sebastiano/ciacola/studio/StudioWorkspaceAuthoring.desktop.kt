@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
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
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.StageHostCallbacks
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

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
            if (store !== targetStore || store.document.id != deckId) return@launch
            if (outcome.errorMessage != null) {
                imageImportError = outcome.errorMessage
            } else if (outcome.relativeSrc != null) {
                if (store.document.slides.none { it.id == targetSlideId }) return@launch
                val id = DocumentElementArrangeOps.insertNode(
                    controller = elementController,
                    kind = InsertElementKind.Image,
                    targetStagePoint = targetStagePoint,
                    imageSrc = outcome.relativeSrc,
                    targetSlideId = targetSlideId,
                )
                if (id != null) {
                    timelineController.refreshSnapshot()
                    if (elementController.activeSlide()?.id == targetSlideId) {
                        onRestoreStageFocus?.invoke()
                    }
                }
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
    val relSrc = outcome.relativeSrc ?: return null
    val id = DocumentElementArrangeOps.insertNode(
        controller = elementController,
        kind = InsertElementKind.Image,
        targetStagePoint = targetStagePoint,
        imageSrc = relSrc,
    )
    if (id != null) {
        timelineController.refreshSnapshot()
        onRestoreStageFocus?.invoke()
    }
    return id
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

internal fun StudioWorkspaceController.insertSlideImpl(): String? {
    if (store.isReadOnly || mode != StudioMode.Edit) return null
    commitOtherActiveGestures()
    val afterSlideId = elementController.activeSlide()?.id
    var createdSlideId: String? = null
    val ok = store.edit("Insert slide") { doc ->
        val (updated, slideId) = DeckStructureEdits.insertSlide(doc, afterSlideId = afterSlideId)
        createdSlideId = slideId
        updated
    }
    val newSlideId = createdSlideId
    if (ok && newSlideId != null) {
        timelineController.refreshSnapshot()
        val activeSlides = store.document.slides.filter { !it.skipped }
        val sceneIdx = activeSlides.indexOfFirst { it.id == newSlideId }.coerceAtLeast(0)
        elementController.selectLocation(newSlideId, 0)
        elementController.selectNode(null)
        timelineController.updatePresentedLocation(newSlideId, sceneIdx, 0)
        val slideBar = timelineController.snapshot.snapshot.slides.firstOrNull { it.sceneIndex == sceneIdx }
        if (slideBar != null && timelineController.onPlayheadChanged != null) {
            timelineController.seekToMs(slideBar.startMs, allowCrossSlide = true)
        }
        onRestoreStageFocus?.invoke()
        return newSlideId
    }
    return null
}

internal fun StudioWorkspaceController.openAddAnimationForNodeImpl(nodeId: String?) {
    if (store.isReadOnly || mode != StudioMode.Edit) return
    val targetId = nodeId ?: return
    val slideId = elementController.activeSlide()?.id ?: return
    if (elementController.selectedNodeId != targetId) {
        elementController.selectNode(targetId)
    }
    if (!isInspectorVisible) toggleInspector()
    selectTabInStudio(StudioInspectorTab.Animate)
    val activeSlides = store.document.slides.filter { !it.skipped }
    val sceneIdx = activeSlides.indexOfFirst { it.id == slideId }.coerceAtLeast(0)
    timelineController.updatePresentedLocation(slideId, sceneIdx, elementController.activeBeat)
    timelineController.selectTracksForNode(slideId, targetId)
    timelineController.requestOpenAddAnimationMenu()
}

/** Adds a Build Step at the end of the presented slide (#145); `false` when read-only or nothing is presented. */
internal fun StudioWorkspaceController.addBuildStepImpl(): Boolean {
    if (store.isReadOnly) return false
    val slideId = timelineController.currentPresentedSlideId ?: return false
    val steps = store.document.slides.firstOrNull { it.id == slideId }?.beats?.size ?: return false
    return timelineController.insertBeat(slideId, steps)
}

internal fun StudioWorkspaceController.cancelAnyActiveGestureImpl(): Boolean {
    var cancelled = false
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

internal fun StudioWorkspaceController.undoImpl(): Boolean {
    elementController.commitLiveTextEdit()
    if (cancelAnyActiveGesture()) {
        showShortcutToast("Canceled gesture")
        return true
    }
    if (!store.canUndo) return false
    store.undo()
    timelineController.refreshSnapshot()
    showShortcutToast("${keymap.shortcutText(StudioActions.Undo)} Undo")
    return true
}

internal fun StudioWorkspaceController.redoImpl(): Boolean {
    elementController.commitLiveTextEdit()
    if (!store.canRedo) return false
    store.redo()
    timelineController.refreshSnapshot()
    showShortcutToast("${keymap.shortcutText(StudioActions.Redo)} Redo")
    return true
}

internal fun StudioWorkspaceController.handleStudioPreviewKeyImpl(
    event: KeyEvent,
    allowStageAuthoringShortcuts: Boolean,
): Boolean {
    if (event.type == KeyEventType.KeyUp) commandGate.onKeyReleased()
    if (event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
        if (swallowNextEscapeKeyUp) {
            swallowNextEscapeKeyUp = false
            return true
        }
        if (elementController.swallowNextEscapeKeyUp) {
            elementController.swallowNextEscapeKeyUp = false
            return true
        }
    }
    if ((event.key == Key.Enter || event.key == Key.NumPadEnter) &&
        event.type == KeyEventType.KeyUp &&
        elementController.swallowNextEnterKeyUp
    ) {
        elementController.swallowNextEnterKeyUp = false
        return true
    }
    // The open Overview owns Esc (it closes the grid), ahead of hidden stage selections, sheets and gestures.
    if (event.key == Key.Escape && (overview.isVisible || overviewOpen)) return false

    // A clicker's start button sends F5 / Shift+F5, which types nothing, so it starts or stops the
    // show even while a field holds the keyboard; entering Present hands the keyboard to the stage.
    if (event.key == Key.F5 && !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed) {
        if (event.type == KeyEventType.KeyDown) {
            runCommand(StudioActions.PresentMode, StudioCommandGate.Origin.Keyboard) {
                switchMode(if (mode == StudioMode.Present) StudioMode.Edit else StudioMode.Present)
            }
        }
        return true
    }

    if (isTextEditingActive) return false

    // An entered "interactive": "keyboard" specimen keeps every key except Esc.
    val kb = keyboardController
    if (kb != null && kb.isCaptured) {
        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
            kb.exitInteractive()
            swallowNextEscapeKeyUp = true
            return true
        }
        return false
    }

    if (event.type == KeyEventType.KeyDown &&
        event.key == Key.Escape &&
        cancelAnyActiveGesture()
    ) {
        swallowNextEscapeKeyUp = true
        return true
    }

    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && (themeSheetOpen || insightsSettingsOpen)) {
        themeSheetOpen = false
        insightsSettingsOpen = false
        swallowNextEscapeKeyUp = true
        return true
    }

    // Edit mode: Space on the stage plays or pauses the timeline (while its tracks are open) instead
    // of advancing the slide. Show and Present keep Space = advance.
    if (allowStageAuthoringShortcuts &&
        event.key == Key.Spacebar &&
        mode == StudioMode.Edit &&
        !isFullscreenPresenting &&
        !overviewOpen &&
        !chromeHasFocus &&
        isStageFocusedProvider() &&
        !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
    ) {
        if (event.type == KeyEventType.KeyDown && isTimelineTracksOpen) timelineController.togglePlayback()
        return true
    }

    // Mode chords (primary+Shift+E/R/P) work from anywhere in the window, including stage focus.
    val keymapAction = keymap.actionFor(event)
    val modeIndex = StudioActions.Modes.indexOfFirst { it.id == keymapAction }
    if (modeIndex >= 0) {
        runCommand(StudioActions.Modes[modeIndex], StudioCommandGate.Origin.Keyboard) {
            switchMode(StudioMode.entries[modeIndex])
        }
        return true
    }
    if (keymapAction == StudioActions.Overview.id) {
        runCommand(StudioActions.Overview, StudioCommandGate.Origin.Keyboard, ::toggleOverview)
        return true
    }
    if (keymapAction == StudioActions.KeyboardShortcuts.id) {
        runCommand(StudioActions.KeyboardShortcuts, StudioCommandGate.Origin.Keyboard) { shortcutsDialogOpen = true }
        return true
    }
    if (keymapAction == StudioActions.AddBuildStep.id && mode == StudioMode.Edit) {
        runCommand(StudioActions.AddBuildStep, StudioCommandGate.Origin.Keyboard) { addBuildStepImpl() }
        return true
    }

    if (event.type == KeyEventType.KeyDown &&
        !event.isCtrlPressed &&
        !event.isMetaPressed &&
        !event.isAltPressed &&
        !event.isShiftPressed &&
        handleFunctionKey(event.key)
    ) {
        return true
    }

    if (handleDeckSwitchChord(event)) return true

    if (allowStageAuthoringShortcuts && isElementPickingEnabled) {
        if (event.type == KeyEventType.KeyDown &&
            event.key == Key.Escape &&
            elementController.selectedNodeIds.isNotEmpty()
        ) {
            elementController.selectNode(null)
            swallowNextEscapeKeyUp = true
            return true
        }
        if (!overviewOpen &&
            !themeSheetOpen &&
            !insightsSettingsOpen &&
            !inlineEditBlockedProvider() &&
            !chromeHasFocus &&
            isStageFocusedProvider() &&
            event.type == KeyEventType.KeyDown &&
            !event.isCtrlPressed &&
            !event.isMetaPressed &&
            !event.isAltPressed &&
            !event.isShiftPressed &&
            (event.key == Key.Enter || event.key == Key.NumPadEnter)
        ) {
            if (elementController.swallowNextEnterKeyUp) return true
            if (elementController.startInlineEditForSelection()) {
                elementController.swallowNextEnterKeyUp = true
                return true
            }
        }
        if (!overviewOpen &&
            !themeSheetOpen &&
            !insightsSettingsOpen &&
            !chromeHasFocus &&
            isStageFocusedProvider() &&
            !elementController.layersTreeHasFocus &&
            event.type == KeyEventType.KeyDown &&
            DocumentElementArrangeOps.handleShortcut(
                controller = elementController,
                key = event.key,
                isCtrlPressed = event.isCtrlPressed,
                isMetaPressed = event.isMetaPressed,
                isShiftPressed = event.isShiftPressed,
                isAltPressed = event.isAltPressed,
                isStageFocused = true,
                textInputHasFocus = false,
                onAddAnimation = { nodeId -> openAddAnimationForNode(nodeId) },
            )
        ) {
            timelineController.refreshSnapshot()
            return true
        }
        // Arrow nudges move document content, so they only apply while the stage itself holds
        // keyboard focus: arrows pressed after clicking the timeline belong to the timeline.
        val isArrowKey = event.key == Key.DirectionLeft || event.key == Key.DirectionRight ||
            event.key == Key.DirectionUp || event.key == Key.DirectionDown
        if (activeTab == StudioInspectorTab.Design &&
            !elementController.layersTreeHasFocus &&
            (!isArrowKey || isStageFocusedProvider()) &&
            elementController.handleKeyEvent(event)
        ) {
            return true
        }
    }

    if (allowStageAuthoringShortcuts &&
        mode == StudioMode.Review &&
        !isFullscreenPresenting &&
        !overviewOpen &&
        !themeSheetOpen &&
        !insightsSettingsOpen &&
        !chromeHasFocus &&
        !isTextInputActiveProvider() &&
        event.type == KeyEventType.KeyDown
    ) {
        val unmodifiedC = event.key == Key.C &&
            !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
        val primaryModM = event.key == Key.M &&
            (event.isMetaPressed || event.isCtrlPressed) && !event.isAltPressed && !event.isShiftPressed
        if ((unmodifiedC || primaryModM) && onPinReviewComment?.invoke() == true) {
            return true
        }
    }

    if (event.type == KeyEventType.KeyDown && !event.isAltPressed) {
        val primaryMod = event.isMetaPressed || event.isCtrlPressed
        if (primaryMod && event.key == Key.Z) {
            if (event.isShiftPressed) {
                runCommand(StudioActions.Redo, StudioCommandGate.Origin.Keyboard) { redo() }
            } else {
                runCommand(StudioActions.Undo, StudioCommandGate.Origin.Keyboard) { undo() }
            }
            return true
        }
        if (event.isCtrlPressed && !event.isMetaPressed && !event.isShiftPressed && event.key == Key.Y) {
            runCommand(StudioActions.Redo, StudioCommandGate.Origin.Keyboard) { redo() }
            return true
        }
    }

    return false
}

private fun StudioWorkspaceController.handleFunctionKey(key: Key): Boolean {
    val keyboard = StudioCommandGate.Origin.Keyboard
    when (key) {
        Key.F2 -> {
            val toggle = onTogglePresenter ?: return false
            runCommand(StudioActions.PresenterView, keyboard, toggle)
            return true
        }

        Key.F3 -> {
            val toggle = onToggleReviewInspect ?: return false
            runCommand(StudioActions.ReviewInspect, keyboard, toggle)
            return true
        }

        Key.F9 -> {
            runCommand(StudioActions.Timeline, keyboard, ::toggleStudioTimeline)
            return true
        }

        Key.F6 -> {
            runCommand(StudioActions.DetachedTimeline, keyboard, ::toggleDetachedTimeline)
            return true
        }

        Key.F7 -> {
            runCommand(StudioActions.DeckTheme, keyboard, ::toggleDesignSystemEditor)
            return true
        }

        Key.F8 -> {
            runCommand(StudioActions.Issues, keyboard, ::toggleDeckLinter)
            return true
        }
    }
    return false
}

private fun StudioWorkspaceController.handleDeckSwitchChord(event: KeyEvent): Boolean {
    val deckSwitcherMod = (event.isMetaPressed || event.isCtrlPressed) &&
        event.isAltPressed &&
        !event.isShiftPressed
    if (event.type != KeyEventType.KeyDown || !deckSwitcherMod) return false
    val deckIndex = when (event.key) {
        Key.One, Key.NumPad1 -> 0
        Key.Two, Key.NumPad2 -> 1
        Key.Three, Key.NumPad3 -> 2
        Key.Four, Key.NumPad4 -> 3
        Key.Five, Key.NumPad5 -> 4
        Key.Six, Key.NumPad6 -> 5
        Key.Seven, Key.NumPad7 -> 6
        Key.Eight, Key.NumPad8 -> 7
        Key.Nine, Key.NumPad9 -> 8
        else -> -1
    }
    val select = onSelectDeckByIndex
    if (deckIndex < 0 || select == null) return false
    select(deckIndex)
    return true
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
                isStageFocused = {
                    workspace.isElementPickingEnabled &&
                        !workspace.overviewOpen &&
                        !workspace.themeSheetOpen &&
                        !workspace.insightsSettingsOpen &&
                        !workspace.chromeHasFocus &&
                        workspace.isStageFocusedProvider() &&
                        !workspace.isTextInputActiveProvider()
                },
                onAddAnimation = { nodeId -> workspace.openAddAnimationForNode(nodeId) },
                onInsertSlide = { workspace.insertSlide() },
                onPickImageAsset = { workspace.pickImageAssetForInsert() },
                onInsertImage = { stagePoint -> workspace.insertImageFromPicker(targetStagePoint = stagePoint) },
            ),
        )
        onDispose {
            DocumentElementArrangeOps.unregisterHostCallbacks(el)
        }
    }

    LaunchedEffect(timelineController, workspace.store.revision) {
        timelineController.refreshSnapshot()
    }

    // switchMode asks for stage focus in the same frame that the mode swaps the chrome, so the request
    // misses when that chrome held the keyboard (a clicker's F5 while an inspector field is focused, or
    // Shift+F5 back to Edit). Ask again once the new mode has composed, so the clicker's next key lands.
    val mode = workspace.mode
    val lastMode = remember { mutableStateOf(mode) }
    LaunchedEffect(mode) {
        if (lastMode.value != mode) {
            lastMode.value = mode
            withFrameNanos { }
            workspace.onRestoreStageFocus?.invoke()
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
            workspace.elementController.selectLocation(activeSlideId, activeBeatIndex)
        }
    }

    LaunchedEffect(studioOpen) {
        workspace.keyboardController?.isEditMode = studioOpen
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
            workspace.elementController.cancelInlineTextEdit()
            workspace.elementController.cancelStageDragPreview()
        }
    }

    StudioSelectionSyncEffect(
        workspace = workspace,
        activeSlideId = activeSlideId,
        activeBeatIndex = activeBeatIndex,
        animatic = animatic,
    )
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

private val SUPPORTED_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg")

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
)

/**
 * Resolves [sourceFile] relative to the deck's asset root (copying it into [assetsDir] or
 * `<deckDir>/<deckId>.assets` if stored outside), returning a relative asset `src` compatible with
 * `DocumentDeckLintAssets.resolveAssetPathOnDisk` and `ImagePayload.src`.
 *
 * Rejects unsupported non-image extensions, isolates sibling decks' `*.assets` folders, and catches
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

    // Only treat this deck's own asset roots as already-imported (never sibling `<other>.assets/` dirs).
    val ownAssetsRoots = listOfNotNull(
        assetsDir?.toAbsolutePath()?.normalize(),
        deckDir?.toAbsolutePath()?.normalize()?.resolve("$deckId.assets")?.normalize(),
    ).distinct()
    for (root in ownAssetsRoots) {
        if (srcAbs.startsWith(root)) {
            val rel = root.relativize(srcAbs).toString().replace('\\', '/')
            if (rel.isNotEmpty() && !rel.startsWith("..")) {
                return ImageImportOutcome(relativeSrc = rel)
            }
        }
    }

    val targetRoot = ownAssetsRoots.firstOrNull()
        ?: deckDir?.toAbsolutePath()?.normalize()
        ?: return ImageImportOutcome(errorMessage = "Deck has no asset directory for importing '$rawName'.")

    return try {
        Files.createDirectories(targetRoot)
        val effectiveName = rawName.ifBlank { "image.png" }
        val dot = effectiveName.lastIndexOf('.')
        val stem = (if (dot > 0) effectiveName.substring(0, dot) else effectiveName)
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('-')
            .ifEmpty { "image" }
        val ext = if (dot > 0 && dot < effectiveName.lastIndex) effectiveName.substring(dot) else ""

        var candidate = targetRoot.resolve("$stem$ext")
        var suffix = 2
        while (Files.exists(candidate)) {
            candidate = targetRoot.resolve("$stem-$suffix$ext")
            suffix++
        }
        Files.copy(srcAbs, candidate, StandardCopyOption.REPLACE_EXISTING)
        val rel = targetRoot.relativize(candidate).toString().replace('\\', '/')
        ImageImportOutcome(relativeSrc = rel)
    } catch (e: IOException) {
        ImageImportOutcome(
            errorMessage = "Could not import image '${rawName.ifBlank { "file" }}': ${e.message ?: e::class.simpleName}",
        )
    }
}
