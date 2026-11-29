package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.inspector.design.InspectorTooltip
import kotlin.math.roundToInt

/**
 * Returns `true` when [event] is an unmodified `F8` key press intended to toggle the Lint tab.
 */
fun isDeckLintToggleShortcut(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown &&
        event.key == Key.F8 &&
        !event.isCtrlPressed &&
        !event.isMetaPressed &&
        !event.isAltPressed &&
        !event.isShiftPressed

/**
 * Installs the `F8` keyboard shortcut hook to toggle or focus the Deck Linter.
 */
fun Modifier.onDeckLintShortcut(onToggleLint: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (isDeckLintToggleShortcut(event)) {
        onToggleLint()
        true
    } else {
        false
    }
}

internal data class PositionedStageIssueBadge(
    val issue: DocumentLintIssue,
    val codePrefix: String,
    val color: Color,
    val boxTopLeft: Offset,
    val boxSize: Size,
    val badgeTopLeft: Offset,
    val badgeSize: Size,
)

/**
 * Draws callout rectangles and compact tags (`E1`, `W1`, `I1`) pinned directly to each element's
 * bounds on the live stage for [DocumentDeckLintController.overlayIssuesFor]. Strictly hidden when
 * [isInspectionVisible] is `false` or during Show / Fullscreen / Overview / Preview / offscreen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentDeckLintStageOverlay(
    controller: DocumentDeckLintController,
    activeSlideId: String?,
    activeBeatIndex: Int,
    isInspectionVisible: Boolean,
    stageFormatSize: IntSize = IntSize(STAGE_WIDTH_PX.toInt(), STAGE_HEIGHT_PX.toInt()),
    onSelectIssue: ((DocumentLintIssue) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val renderPurpose = LocalRenderSession.current?.purpose
    if (
        !isInspectionVisible ||
        !controller.showStageOverlay ||
        LocalPresentingFullscreen.current ||
        LocalOverviewOpen.current ||
        LocalSceneMode.current == SceneMode.Preview ||
        (renderPurpose != null && renderPurpose != RenderPurpose.Present)
    ) {
        return
    }

    val issues = controller.overlayIssuesFor(activeSlideId, activeBeatIndex)
    if (issues.isEmpty()) return

    val document = controller.store.document
    val highlightedId = controller.selectedIssueId
    val errorColor = Color(0xFFE5484D)
    val warningColor = Color(0xFFF5A623)
    val insightColor = Color(0xFF5E6771)
    val textMeasurer = rememberTextMeasurer()
    val badgeStyle = remember {
        TextStyle(
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("ciacola-lint-overlay"),
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val padHPx = with(density) { 4.dp.toPx() }
        val padVPx = with(density) { 2.dp.toPx() }
        val formatW = stageFormatSize.width.toFloat().coerceAtLeast(1f)
        val formatH = stageFormatSize.height.toFloat().coerceAtLeast(1f)
        val sx = widthPx / formatW
        val sy = heightPx / formatH

        val positioned = remember(issues, widthPx, heightPx, stageFormatSize) {
            var errorCounter = 0
            var warningCounter = 0
            var insightCounter = 0
            val occupiedBadgeRects = ArrayList<Rect>(issues.size)

            issues.map { issue ->
                val codePrefix = when (issue.severity) {
                    LintSeverity.Error -> {
                        errorCounter++
                        "E$errorCounter"
                    }
                    LintSeverity.Warning -> {
                        warningCounter++
                        "W$warningCounter"
                    }
                    LintSeverity.Insight -> {
                        insightCounter++
                        "I$insightCounter"
                    }
                }
                val color = when (issue.severity) {
                    LintSeverity.Error -> errorColor
                    LintSeverity.Warning -> warningColor
                    LintSeverity.Insight -> insightColor
                }
                val rawLeft = issue.stageBounds.left * sx
                val rawTop = issue.stageBounds.top * sy
                val rawRight = issue.stageBounds.right * sx
                val rawBottom = issue.stageBounds.bottom * sy

                val clampedLeft = rawLeft.coerceIn(2f, (widthPx - 12f).coerceAtLeast(2f))
                val clampedTop = rawTop.coerceIn(2f, (heightPx - 12f).coerceAtLeast(2f))
                val clampedRight = rawRight.coerceIn(clampedLeft + 8f, widthPx - 2f)
                val clampedBottom = rawBottom.coerceIn(clampedTop + 8f, heightPx - 2f)
                val boxSize = Size(clampedRight - clampedLeft, clampedBottom - clampedTop)
                val boxTopLeft = Offset(clampedLeft, clampedTop)

                val layoutResult = textMeasurer.measure(text = codePrefix, style = badgeStyle)
                val badgeW = layoutResult.size.width + padHPx * 2f
                val badgeH = layoutResult.size.height + padVPx * 2f
                var badgeX = clampedLeft.coerceIn(2f, (widthPx - badgeW - 2f).coerceAtLeast(2f))
                val baseBadgeY = (clampedTop - badgeH - 2f).let { above ->
                    if (above >= 2f) above else clampedTop + 2f
                }.coerceIn(2f, (heightPx - badgeH - 2f).coerceAtLeast(2f))

                var candidate = Rect(badgeX, baseBadgeY, badgeX + badgeW, baseBadgeY + badgeH)
                var guard = 0
                while (occupiedBadgeRects.any { it.overlaps(candidate) } && guard < 12) {
                    badgeX = (candidate.right + 4f).coerceIn(2f, (widthPx - badgeW - 2f).coerceAtLeast(2f))
                    candidate = Rect(badgeX, baseBadgeY, badgeX + badgeW, baseBadgeY + badgeH)
                    guard++
                }
                occupiedBadgeRects += candidate

                PositionedStageIssueBadge(
                    issue = issue,
                    codePrefix = codePrefix,
                    color = color,
                    boxTopLeft = boxTopLeft,
                    boxSize = boxSize,
                    badgeTopLeft = Offset(candidate.left, candidate.top),
                    badgeSize = Size(badgeW, badgeH),
                )
            }
        }

        val hoveredStates = positioned.map { entry ->
            val interaction = remember(entry.issue.id) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Triple(entry, interaction, hovered)
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()), 0f)
            for ((entry, _, hovered) in hoveredStates) {
                val isHighlighted = entry.issue.id == highlightedId || hovered
                val color = entry.color
                val isInsight = entry.issue.severity == LintSeverity.Insight
                if (isHighlighted) {
                    drawRoundRect(
                        color = color.copy(alpha = if (isInsight) 0.10f else 0.14f),
                        topLeft = entry.boxTopLeft,
                        size = entry.boxSize,
                        cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                    drawRoundRect(
                        color = color,
                        topLeft = entry.boxTopLeft,
                        size = entry.boxSize,
                        cornerRadius = CornerRadius(4.dp.toPx()),
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                } else {
                    drawRoundRect(
                        color = color.copy(alpha = if (isInsight) 0.85f else 0.90f),
                        topLeft = entry.boxTopLeft,
                        size = entry.boxSize,
                        cornerRadius = CornerRadius(4.dp.toPx()),
                        style = Stroke(
                            width = if (isInsight) 1.5.dp.toPx() else 1.75.dp.toPx(),
                            pathEffect = dashEffect,
                        ),
                    )
                }

                val layoutResult = textMeasurer.measure(text = entry.codePrefix, style = badgeStyle)
                drawRoundRect(
                    color = color,
                    topLeft = entry.badgeTopLeft,
                    size = entry.badgeSize,
                    cornerRadius = CornerRadius(3.dp.toPx()),
                )
                drawRoundRect(
                    color = Color.Black.copy(alpha = 0.25f),
                    topLeft = entry.badgeTopLeft,
                    size = entry.badgeSize,
                    cornerRadius = CornerRadius(3.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx()),
                )
                drawText(
                    textLayoutResult = layoutResult,
                    topLeft = Offset(entry.badgeTopLeft.x + padHPx, entry.badgeTopLeft.y + padVPx),
                )
            }
        }

        // Hover tooltip and click target sit only on the compact badge pill so direct-edit picking inside element bounds stays undisturbed.
        for ((entry, interaction, _) in hoveredStates) {
            val sentence = remember(entry.issue.id, document) {
                plainLintSentence(entry.issue, document)
            }
            val badgeWidthDp = with(density) { entry.badgeSize.width.toDp() }
            val badgeHeightDp = with(density) { entry.badgeSize.height.toDp() }
            InspectorTooltip(sentence) {
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = entry.badgeTopLeft.x.roundToInt(),
                                y = entry.badgeTopLeft.y.roundToInt(),
                            )
                        }
                        .size(width = badgeWidthDp, height = badgeHeightDp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                controller.selectedIssueId = entry.issue.id
                                onSelectIssue?.invoke(entry.issue)
                            },
                        )
                        .semantics {
                            contentDescription = "${entry.codePrefix}: $sentence"
                        }
                        .testTag("ciacola-lint-stage-tag-${entry.issue.id}"),
                )
            }
        }
    }
}
