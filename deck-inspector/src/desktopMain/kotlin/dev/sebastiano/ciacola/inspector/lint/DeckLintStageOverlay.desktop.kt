package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.LocalRenderSession
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.ProvideHostWindowDensity
import dev.sebastiano.ciacola.ui.StageChromeScale
import dev.sebastiano.ciacola.ui.StageWindowChrome
import kotlin.math.roundToInt

/** What a stage badge shows. None of it depends on the stage's size. */
internal data class StageIssueBadgeLabel(
    val issue: DocumentLintIssue,
    val codePrefix: String,
    val color: Color,
    val badgeSize: Size,
)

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

    // The slide is scaled to fit the window. The callouts and badges keep the window's size.
    val chromeScale = remember { StageChromeScale() }
    StageWindowChrome(chromeScale, modifier) {
        StageIssueCallouts(controller, issues, stageFormatSize, onSelectIssue)
    }
}

@Composable
private fun StageIssueCallouts(
    controller: DocumentDeckLintController,
    issues: List<DocumentLintIssue>,
    stageFormatSize: IntSize,
    onSelectIssue: ((DocumentLintIssue) -> Unit)?,
) {
    // The badges show only these sentences of the document. A derived read keeps an edit that leaves
    // them equal, such as each move of a Timeline bar, from recomposing the badges.
    val sentences by remember(controller, issues) {
        derivedStateOf { issues.map { plainLintSentence(it, controller.store.document) } }
    }
    val highlightedId = controller.selectedIssueId
    // The badges sit on the slide and keep white text, so they keep one colour in every theme.
    val errorColor = Color(0xFFE5484D) // jewel-exception: badge drawn over slide content
    val warningColor = Color(0xFFF5A623) // jewel-exception: badge drawn over slide content
    val insightColor = Color(0xFF5E6771) // jewel-exception: badge drawn over slide content
    val textMeasurer = rememberTextMeasurer()
    val badgeStyle = remember {
        TextStyle(
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }

    val density = LocalDensity.current
    val padHPx = with(density) { 4.dp.toPx() }
    val padVPx = with(density) { 2.dp.toPx() }
    val labels = remember(issues, textMeasurer, density) {
        stageIssueBadgeLabels(issues, errorColor, warningColor, insightColor, textMeasurer, badgeStyle, padHPx, padVPx)
    }
    // Where the boxes and badges go depends on the stage's size. The Canvas and the badges ask for
    // it in the draw and layout passes, so a resize does not recompose the overlay (#236).
    val placer = remember(labels, stageFormatSize) { StageIssueBadgePlacer(labels, stageFormatSize) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("ciacola-lint-overlay"),
    ) {
        val hoveredStates = labels.map { entry ->
            val interaction = remember(entry.issue.id) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Triple(entry, interaction, hovered)
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()), 0f)
            val placed = placer.placed(this, size.width.roundToInt(), size.height.roundToInt())
            for ((index, state) in hoveredStates.withIndex()) {
                val (_, _, hovered) = state
                val entry = placed[index]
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
        for ((index, state) in hoveredStates.withIndex()) {
            val (entry, interaction, _) = state
            val sentence = sentences[index]
            val badgeWidthDp = with(density) { entry.badgeSize.width.toDp() }
            val badgeHeightDp = with(density) { entry.badgeSize.height.toDp() }
            // Outside a Studio window the badge stays at the scene's density (2x). Its tooltip is a
            // Jewel popup, which would take that density too, so give the popup the window's density
            // and keep the badge's own density for the badge itself.
            val sceneDensity = LocalDensity.current
            ProvideHostWindowDensity {
                InspectorTooltip(sentence) {
                    CompositionLocalProvider(LocalDensity provides sceneDensity) {
                        Box(
                            modifier = Modifier
                                .stageBadgeOffset(placer, index)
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
    }
}

/** The code prefix (`E1`, `W1`, `I1`), colour and badge size of each issue, in [issues] order. */
private fun stageIssueBadgeLabels(
    issues: List<DocumentLintIssue>,
    errorColor: Color,
    warningColor: Color,
    insightColor: Color,
    textMeasurer: TextMeasurer,
    badgeStyle: TextStyle,
    padHPx: Float,
    padVPx: Float,
): List<StageIssueBadgeLabel> {
    var errorCounter = 0
    var warningCounter = 0
    var insightCounter = 0
    return issues.map { issue ->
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
        val layoutResult = textMeasurer.measure(text = codePrefix, style = badgeStyle)
        StageIssueBadgeLabel(
            issue = issue,
            codePrefix = codePrefix,
            color = color,
            badgeSize = Size(layoutResult.size.width + padHPx * 2f, layoutResult.size.height + padVPx * 2f),
        )
    }
}

/**
 * Places the callout boxes and badges of [labels] on a stage of a given size in pixels. It keeps
 * the last result, because the Canvas and every badge ask for the same size in one frame.
 */
private class StageIssueBadgePlacer(
    private val labels: List<StageIssueBadgeLabel>,
    private val stageFormatSize: IntSize,
) {
    private var lastWidthPx = Float.NaN
    private var lastHeightPx = Float.NaN
    private var last: List<PositionedStageIssueBadge> = emptyList()

    /** The badges on a stage of [stageWidthPx] by [stageHeightPx] pixels at [density]. */
    fun placed(density: Density, stageWidthPx: Int, stageHeightPx: Int): List<PositionedStageIssueBadge> {
        // The pixel size goes through dp, as `BoxWithConstraints` gave it, so the positions do not move.
        val widthPx = with(density) { stageWidthPx.toDp().toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { stageHeightPx.toDp().toPx() }.coerceAtLeast(1f)
        if (widthPx != lastWidthPx || heightPx != lastHeightPx) {
            last = place(widthPx, heightPx)
            lastWidthPx = widthPx
            lastHeightPx = heightPx
        }
        return last
    }

    private fun place(widthPx: Float, heightPx: Float): List<PositionedStageIssueBadge> {
        val formatW = stageFormatSize.width.toFloat().coerceAtLeast(1f)
        val formatH = stageFormatSize.height.toFloat().coerceAtLeast(1f)
        val sx = widthPx / formatW
        val sy = heightPx / formatH
        val occupiedBadgeRects = ArrayList<Rect>(labels.size)

        return labels.map { label ->
            val issue = label.issue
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

            val badgeW = label.badgeSize.width
            val badgeH = label.badgeSize.height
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
                codePrefix = label.codePrefix,
                color = label.color,
                boxTopLeft = boxTopLeft,
                boxSize = boxSize,
                badgeTopLeft = Offset(candidate.left, candidate.top),
                badgeSize = label.badgeSize,
            )
        }
    }
}

/**
 * Places a badge's hit target where [placer] puts badge [index], on a stage of the incoming max
 * size. It places in the layout pass, as `offset { }` did, so a resize does not recompose it.
 */
private fun Modifier.stageBadgeOffset(placer: StageIssueBadgePlacer, index: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val topLeft = placer.placed(this@layout, constraints.maxWidth, constraints.maxHeight)[index].badgeTopLeft
        placeable.placeRelativeWithLayer(topLeft.x.roundToInt(), topLeft.y.roundToInt())
    }
}
