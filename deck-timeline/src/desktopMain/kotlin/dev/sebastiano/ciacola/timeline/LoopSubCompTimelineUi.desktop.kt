package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.StudioPointerIcons
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToLong
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import dev.sebastiano.ciacola.ui.isLit
import dev.sebastiano.ciacola.ui.splitterDpText
import dev.sebastiano.ciacola.ui.StudioSplitterDrag
import dev.sebastiano.ciacola.ui.studioSplitterSemantics
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography

internal val SUBCOMP_HEADER_HEIGHT = 48.dp
internal val SUBCOMP_RIBBON_HEIGHT = 24.dp

private data class TimelineTextLayoutCacheKey(
    val text: String,
    val style: TextStyle,
    val maxWidthPx: Int,
    val softWrap: Boolean,
    val overflow: TextOverflow,
    val density: Float,
)

/**
 * Bounded LRU cache for measured [TextLayoutResult] instances on timeline canvas draw passes.
 */
class TimelineTextLayoutCache(private val maxEntries: Int = 256) {
    private val entries = object : LinkedHashMap<TimelineTextLayoutCacheKey, TextLayoutResult>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<TimelineTextLayoutCacheKey, TextLayoutResult>?,
        ): Boolean = size > maxEntries
    }

    val size: Int get() = entries.size

    fun measure(
        textMeasurer: TextMeasurer,
        text: String,
        style: TextStyle,
        density: Float,
        maxWidthPx: Int = Int.MAX_VALUE,
        softWrap: Boolean = false,
        overflow: TextOverflow = TextOverflow.Clip,
    ): TextLayoutResult {
        val key = TimelineTextLayoutCacheKey(
            text = text,
            style = style,
            maxWidthPx = maxWidthPx,
            softWrap = softWrap,
            overflow = overflow,
            density = density,
        )
        entries[key]?.let { return it }
        val constraints = if (maxWidthPx == Int.MAX_VALUE) Constraints() else Constraints(maxWidth = maxWidthPx)
        val result = textMeasurer.measure(
            text = text,
            style = style,
            maxLines = 1,
            softWrap = softWrap,
            overflow = overflow,
            constraints = constraints,
        )
        entries[key] = result
        return result
    }
}

/** Shared 5-point pentagon playhead cap + vertical hairline used by Master Deck and Loop Sub-Comp. */
internal fun DrawScope.drawPlayheadWithPentagonCap(
    x: Float,
    height: Float,
    color: Color,
) {
    drawLine(color, Offset(x, 0f), Offset(x, height), 2f)
    val cap = Path().apply {
        moveTo(x - 6f, 0f)
        lineTo(x + 6f, 0f)
        lineTo(x + 6f, 9f)
        lineTo(x, 15f)
        lineTo(x - 6f, 9f)
        close()
    }
    drawPath(cap, color = color)
}

/**
 * Hover-highlighted 5 dp vertical splitter for resizing the track header column (`180..420.dp`). It
 * never takes focus, as in IntelliJ: with the focus in the timeline, the Resize Panel keys move it,
 * and it lights while they do (#200). Assistive technology reads it as the "Layer column width"
 * slider and can set it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentLayerColumnSplitter(
    viewport: TimelineViewportState,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val latestDensity by rememberUpdatedState(density.density)
    val globalColors = JewelTheme.globalColors
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val active = hovered || dragging || viewport.layerColumnKeyCue.isLit()

    ShortcutTooltip(
        description = "Drag to resize layer column (double-click to reset)",
        shortcut = StudioKeymap.Default.allShortcutsText(StudioActions.ResizePanelLeft, StudioActions.ResizePanelRight),
    ) {
        Box(
            modifier = modifier
                .width(5.dp)
                .fillMaxHeight()
                .hoverable(interactionSource)
                .background(
                    if (active) globalColors.outlines.focused.copy(alpha = 0.14f) else Color.Transparent,
                )
                .pointerHoverIcon(StudioPointerIcons.HorizontalResize)
                .pointerInput(viewport) {
                    detectTapGestures(onDoubleTap = { viewport.resetLayerColumnWidth() })
                }
                .pointerInput(viewport) {
                    val drag = StudioSplitterDrag()
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            drag.start(viewport.layerColumnWidthDp)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, dragAmount ->
                        change.consume()
                        val widthDp = drag.moveBy(dragAmount / latestDensity.coerceAtLeast(0.5f))
                        viewport.resizeLayerColumnBy(widthDp - viewport.layerColumnWidthDp)
                    }
                }
                .studioSplitterSemantics(
                    name = "Layer column width",
                    value = { viewport.layerColumnWidthDp },
                    range = MIN_LAYER_COLUMN_WIDTH_DP..MAX_LAYER_COLUMN_WIDTH_DP,
                    valueText = ::splitterDpText,
                    onSetValue = { viewport.resizeLayerColumnBy(it - viewport.layerColumnWidthDp) },
                )
                .testTag("ciacola-layer-column-splitter"),
            contentAlignment = Alignment.Center,
        ) {
            Divider(
                orientation = Orientation.Vertical,
                modifier = Modifier.fillMaxHeight(),
                color = if (active) globalColors.outlines.focused else Color.Unspecified,
                thickness = if (active) 2.dp else 1.dp,
            )
        }
    }
}

/**
 * Restored Loop Sub-Composition Scrub Bar (`0..periodMs`) bound to [DocumentTimelineController].
 * Scrubbing updates [DocumentTimelineController.subCompositionScrubMillis], driving live
 * `RenderSession` loop phase on the stage.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentLoopSubCompTimelineView(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.LoopTrackBar,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer: TextMeasurer = rememberTextMeasurer()
    val textCache = remember(textMeasurer) { TimelineTextLayoutCache() }
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val colors = remember(JewelTheme.instanceUuid, isDark) {
        buildStudioCanvasPaletteForTheme(
            isDark = isDark,
            panelBg = globalColors.panelBackground,
            borderNormal = globalColors.borders.normal,
            textPrimary = globalColors.text.normal,
            focusedOutline = globalColors.outlines.focused,
            playhead = palette.redOrNull(if (isDark) 6 else 5) ?: globalColors.outlines.error,
        )
    }

    val periodMs = ref.effectivePeriodMs.coerceAtLeast(100L)
    val pauseMs = ref.effectivePauseMs.coerceIn(0L, (periodMs - 1L).coerceAtLeast(0L))
    val activeMs = (periodMs - pauseMs).coerceAtLeast(1L)
    val iterations = ref.effectiveIterations
    val latestPeriodMs by rememberUpdatedState(periodMs)
    val scrubMs = (controller.subCompositionScrubMillis ?: 0L).coerceIn(0L, periodMs)

    val ribbonPx = with(density) { SUBCOMP_RIBBON_HEIGHT.toPx() }
    val rulerPx = with(density) { SUBCOMP_HEADER_HEIGHT.toPx() }
    // Tall enough for the label and a timing caption on two lines.
    val rowHeight = 52.dp
    val rowPx = with(density) { rowHeight.toPx() }
    val verticalScroll = rememberScrollState()
    // The loop's timing, stated once: beside its row. The header, ribbon and bar only name the parts.
    val cycleDetail = buildString {
        if (pauseMs > 0L) {
            append("${activeMs}ms active · ${pauseMs}ms pause")
        } else {
            append("${periodMs}ms cycle")
        }
        append(" · ${loopRepeatCaption(iterations)}")
    }

    Row(modifier = modifier.fillMaxSize().testTag("ciacola-loop-subcomp-view")) {
        Column(
            modifier = Modifier
                .width(controller.viewport.layerColumnWidthDp.dp)
                .fillMaxHeight()
                .clipToBounds()
                .background(globalColors.panelBackground),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SUBCOMP_HEADER_HEIGHT)
                    .background(colors.headerBg)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "LOOP",
                    style = JewelTheme.typography.small.copy(fontWeight = FontWeight.Bold),
                    color = globalColors.text.normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScroll),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight)
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TimelineLoopIcon()
                        Text(
                            text = ref.label,
                            style = studioLabelStyle(),
                            color = globalColors.text.normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("ciacola-subcomp-track-label"),
                        )
                    }
                    // The loop's only statement of its timing: it wraps rather than hiding the repeat
                    // behind an ellipsis, and the tooltip and accessibility text always carry it whole.
                    Tooltip(tooltip = { Text(cycleDetail) }) {
                        Text(
                            text = cycleDetail,
                            style = studioCaptionStyle(),
                            color = studioSecondaryTextColor(isDark),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .semantics { contentDescription = "Loop timing: $cycleDetail" }
                                .testTag("ciacola-subcomp-track-caption"),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        DocumentLayerColumnSplitter(controller.viewport)

        Box(Modifier.weight(1f).fillMaxHeight()) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .testTag("ciacola-subcomp-canvas")
                    .semantics {
                        contentDescription = "Loop sub-composition scrub bar for ${ref.label}"
                        stateDescription = buildString {
                            append("Scrub at ${formatMillisForAccessibility(scrubMs.toInt())} of ${formatMillisForAccessibility(periodMs.toInt())}")
                            if (pauseMs > 0L) append(" (pause ${pauseMs}ms)")
                        }
                    }
                    // Keyed ONLY on stable loopId (never periodMs) so dragging never self-cancels.
                    .pointerInput(ref.loopId) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            controller.isPlaying = false
                            val usableW = (size.width - 32f).coerceAtLeast(1f)
                            fun msAt(x: Float): Long =
                                (((x - 16f) / usableW).coerceIn(0f, 1f) * latestPeriodMs).roundToLong()
                            controller.scrubLoopSubComp(msAt(down.position.x))
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull() ?: break
                                if (!ch.pressed) break
                                ch.consume()
                                controller.scrubLoopSubComp(msAt(ch.position.x))
                            }
                        }
                    },
            ) {
                val leftPad = 16f
                val usableW = (size.width - 32f).coerceAtLeast(1f)
                val teal = colors.loopBar
                val scrollY = verticalScroll.value.toFloat()
                val activeFrac = (activeMs.toFloat() / periodMs.toFloat()).coerceIn(0.02f, 1f)
                val activeW = usableW * activeFrac
                val pauseX = leftPad + activeW
                val pauseW = (usableW - activeW).coerceAtLeast(0f)
                val pauseBandFill = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
                val pauseHatchInk = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.13f)

                drawRect(color = colors.bg)

                clipRect(top = rulerPx) {
                    val yTop = rulerPx - scrollY + 6f
                    val barH = (rowPx - 12f).coerceAtLeast(16f)
                    if (yTop + barH >= rulerPx && yTop <= size.height) {
                        drawLine(
                            color = colors.gridLine,
                            start = Offset(0f, rulerPx + rowPx - scrollY),
                            end = Offset(size.width, rulerPx + rowPx - scrollY),
                            strokeWidth = 1f,
                        )
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(teal.copy(alpha = 0.25f), teal.copy(alpha = 0.72f)),
                                startX = leftPad,
                                endX = leftPad + activeW,
                            ),
                            topLeft = Offset(leftPad, yTop),
                            size = Size(activeW, barH),
                            cornerRadius = CornerRadius(5f, 5f),
                        )
                        drawRoundRect(
                            color = teal.copy(alpha = 0.9f),
                            topLeft = Offset(leftPad, yTop),
                            size = Size(activeW, barH),
                            cornerRadius = CornerRadius(5f, 5f),
                            style = Stroke(width = 1.5f),
                        )
                        if (activeW >= 56f) {
                            val barInk = barLabelInkForFill(compositeColorOver(teal.copy(alpha = 0.48f), colors.bg))
                            val barText = textCache.measure(
                                textMeasurer = textMeasurer,
                                text = "0% → 100%",
                                style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = barInk),
                                density = this.density,
                                maxWidthPx = (activeW - 14f).toInt().coerceAtLeast(12),
                                overflow = TextOverflow.Ellipsis,
                            )
                            val textY = yTop + ((barH - barText.size.height) / 2f).coerceAtLeast(0f)
                            drawText(barText, topLeft = Offset(leftPad + 8f, textY))
                        }
                    }

                    // Shaded diagonal-hatched pause band across the trailing hold window [activeMs .. periodMs].
                    if (pauseMs > 0L && pauseW > 1f) {
                        drawRect(
                            color = pauseBandFill,
                            topLeft = Offset(pauseX, rulerPx),
                            size = Size(pauseW, (size.height - rulerPx).coerceAtLeast(0f)),
                        )
                        clipRect(left = pauseX, top = rulerPx, right = leftPad + usableW, bottom = size.height) {
                            val step = 10f
                            val spanH = (size.height - rulerPx).coerceAtLeast(0f)
                            var hx = pauseX - spanH
                            while (hx < leftPad + usableW + spanH) {
                                drawLine(
                                    color = pauseHatchInk,
                                    start = Offset(hx, size.height),
                                    end = Offset(hx + spanH, rulerPx),
                                    strokeWidth = 1f,
                                )
                                hx += step
                            }
                        }
                        if (yTop + barH >= rulerPx && yTop <= size.height) {
                            drawRoundRect(
                                color = teal.copy(alpha = 0.16f),
                                topLeft = Offset(pauseX + 1f, yTop),
                                size = Size((pauseW - 1f).coerceAtLeast(1f), barH),
                                cornerRadius = CornerRadius(5f, 5f),
                            )
                            if (pauseW >= 56f) {
                                val holdText = textCache.measure(
                                    textMeasurer = textMeasurer,
                                    text = "Hold",
                                    style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = colors.textSecondary),
                                    density = this.density,
                                    maxWidthPx = (pauseW - 12f).toInt().coerceAtLeast(12),
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val textY = yTop + ((barH - holdText.size.height) / 2f).coerceAtLeast(0f)
                                drawText(holdText, topLeft = Offset(pauseX + 6f, textY))
                            }
                        }
                        drawLine(
                            color = teal.copy(alpha = 0.75f),
                            start = Offset(pauseX, rulerPx),
                            end = Offset(pauseX, size.height),
                            strokeWidth = 1.5f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)),
                        )
                    }
                }

                // Header ribbon + shaded pause segment + tick marks
                drawRect(color = colors.headerBg, topLeft = Offset.Zero, size = Size(size.width, rulerPx))
                val ribbonFill = teal.copy(alpha = 0.85f)
                val ribbonInk = barLabelInkForFill(compositeColorOver(ribbonFill, colors.headerBg))
                drawRoundRect(
                    color = ribbonFill,
                    topLeft = Offset(leftPad, 2f),
                    size = Size(activeW, ribbonPx - 4f),
                    cornerRadius = CornerRadius(4f, 4f),
                )
                val cycleSummary = "Active"
                val headerLabel = textCache.measure(
                    textMeasurer = textMeasurer,
                    text = cycleSummary,
                    style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = ribbonInk),
                    density = this.density,
                    maxWidthPx = (activeW - 12f).toInt().coerceAtLeast(16),
                    overflow = TextOverflow.Ellipsis,
                )
                drawText(headerLabel, topLeft = Offset(leftPad + 6f, 4f))

                if (pauseMs > 0L && pauseW > 2f) {
                    val pauseRibbonFill = teal.copy(alpha = 0.28f)
                    drawRoundRect(
                        color = pauseRibbonFill,
                        topLeft = Offset(pauseX + 1f, 2f),
                        size = Size((pauseW - 1f).coerceAtLeast(1f), ribbonPx - 4f),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                    if (pauseW >= 46f) {
                        val pauseLabel = textCache.measure(
                            textMeasurer = textMeasurer,
                            text = "Pause",
                            style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary),
                            density = this.density,
                            maxWidthPx = (pauseW - 10f).toInt().coerceAtLeast(12),
                            overflow = TextOverflow.Ellipsis,
                        )
                        drawText(pauseLabel, topLeft = Offset(pauseX + 6f, 4f))
                    }
                }

                val steps = 6
                val tickStyle = TextStyle(fontSize = 10.sp, color = colors.textSecondary, fontFamily = FontFamily.Monospace)
                var lastTickRight = Float.NEGATIVE_INFINITY
                for (s in 0..steps) {
                    val frac = s.toFloat() / steps.toFloat()
                    val x = leftPad + frac * usableW
                    drawLine(
                        color = colors.gridLine,
                        start = Offset(x, ribbonPx + 2f),
                        end = Offset(x, size.height),
                        strokeWidth = 1f,
                    )
                    val label = formatTimelineRulerLabel((frac * periodMs).toInt(), (periodMs / steps).toInt(), maxVisibleMs = periodMs.toInt())
                    val measured = textCache.measure(textMeasurer, label, tickStyle, this.density)
                    val tx = if (s == steps) (x - measured.size.width - 3f).coerceAtLeast(0f) else x + 3f
                    if (tx >= lastTickRight + 6f && tx + measured.size.width <= size.width) {
                        drawText(measured, topLeft = Offset(tx, ribbonPx + 3f))
                        lastTickRight = tx + measured.size.width
                    }
                }
                drawLine(colors.gridLine, Offset(0f, rulerPx), Offset(size.width, rulerPx), 1.5f)

                val scrubFrac = (scrubMs.toFloat() / periodMs.toFloat()).coerceIn(0f, 1f)
                val px = leftPad + scrubFrac * usableW
                drawPlayheadWithPentagonCap(x = px, height = size.height, color = colors.playhead)
            }
        }
    }
}

/**
 * Plays the open loop on the stage while [DocumentTimelineController.isPlaying]. It belongs next to the
 * stage and not in the loop's own view: that view is not there while the timeline tracks are collapsed
 * or the Issues tab is open, and Play works then too.
 */
@Composable
fun LoopSubCompPlaybackEffect(controller: DocumentTimelineController) {
    val ref = controller.activeSubCompLoopRef() ?: return
    val periodMs = ref.effectivePeriodMs.coerceAtLeast(100L)
    val pauseMs = ref.effectivePauseMs.coerceIn(0L, periodMs - 1L)
    // Not a key of the effect: an edit of the loop must not start its count of repeats again.
    val timing by rememberUpdatedState(LoopPlayTiming(periodMs, activeMs = periodMs - pauseMs, ref.effectiveIterations))
    LaunchedEffect(controller, controller.isPlaying, ref.loopId) {
        if (controller.isPlaying) playLoopSubComp(controller) { timing }
    }
}

/** What [playLoopSubComp] plays: the length of a cycle, the part of it that moves, and the repeat count (`null` = no end). */
internal data class LoopPlayTiming(val periodMs: Long, val activeMs: Long, val iterations: Int?)

/** Plays the open loop with a timing that does not change. */
internal suspend fun playLoopSubComp(controller: DocumentTimelineController, periodMs: Long, activeMs: Long, iterations: Int?) {
    val timing = LoopPlayTiming(periodMs, activeMs, iterations)
    playLoopSubComp(controller) { timing }
}

/**
 * Plays the open loop at real speed while [DocumentTimelineController.isPlaying], from where it was
 * scrubbed to. A loop with a repeat count stops at the end of its last cycle. Each frame reads [timing],
 * so an edit of the loop applies while it plays, and the cycles that it played already still count.
 */
internal suspend fun playLoopSubComp(controller: DocumentTimelineController, timing: () -> LoopPlayTiming) {
    var prevNanos = -1L
    var completedCycles = 0
    val start = timing()
    var curMs = (controller.subCompositionScrubMillis ?: 0L).coerceIn(0L, start.periodMs)
    if (start.iterations != null && curMs >= start.activeMs) {
        curMs = 0L
        controller.scrubLoopSubComp(0L)
    }
    while (controller.isPlaying) {
        withFrameNanos { nanos ->
            // Stopped since the last frame, maybe with a jump: the playhead stays where that put it.
            if (!controller.isPlaying) return@withFrameNanos
            val (periodMs, activeMs, iterations) = timing()
            if (prevNanos < 0L) {
                prevNanos = nanos
                return@withFrameNanos
            }
            val elapsedMs = (nanos - prevNanos) / 1_000_000L
            // Only the whole milliseconds are used up: the rest counts on the next frame.
            prevNanos += elapsedMs * 1_000_000L
            curMs += elapsedMs.coerceIn(0L, 100L)
            if (curMs >= periodMs) {
                completedCycles += 1
                if (iterations != null && completedCycles >= iterations) {
                    curMs = activeMs.coerceAtMost(periodMs)
                    controller.scrubLoopSubComp(curMs)
                    controller.isPlaying = false
                    return@withFrameNanos
                }
                curMs %= periodMs
            }
            controller.scrubLoopSubComp(curMs)
        }
    }
}
