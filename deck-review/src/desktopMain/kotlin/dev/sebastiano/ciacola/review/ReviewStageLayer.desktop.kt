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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalStoryboard
import dev.sebastiano.ciacola.ui.rememberReviewStatusPalette
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

@Composable
internal fun ReviewStageLayer(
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
