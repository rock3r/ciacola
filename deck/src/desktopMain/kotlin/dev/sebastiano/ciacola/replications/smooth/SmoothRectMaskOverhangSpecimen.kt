package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.roundToInt

const val SMOOTH_RECT_MASK_OVERHANG_REF: String = "smooth.rectMaskOverhang"

/**
 * Fraction of the `sliceAnim` track at which the red selection rect crosses the italic f and cuts
 * its overhang off. The track eases in and out (cubic-bezier 0.42, 0, 0.58, 1), so with the default
 * 1100 ms it gets there about 404 ms after the beat starts: a deck that lets the cut piece fall as a
 * physics body (`tailBody`) shows and releases it then.
 */
const val OVERHANG_SEVER_FRACTION: Float = 0.28f

/**
 * With `tailBody` the rect is drawn from its bottom-left corner up the left edge, along the top and
 * down the right edge, so it cuts the overhang of the p's descender first and the f's overhang
 * second. These are the `sliceAnim` fractions at which each cut happens; the stroke is paced so it
 * crosses each cut line exactly then. A deck that drops the cut pieces as physics bodies releases
 * them at these fractions of the track (give the track a `linear` curve to make that `fraction ×
 * durationMs`).
 */
const val OVERHANG_P_CUT_FRACTION: Float = 0.30f
const val OVERHANG_F_CUT_FRACTION: Float = 0.72f

/** Share of the rect's height, from its top, that the f's overhang spans; the f is cut once the stroke passes it. */
private const val F_OVERHANG_DEPTH: Float = 0.45f

/**
 * How far along its outline the `tailBody` rect is drawn at [trackFraction]: it reaches
 * [pCutLength] (past the p's descender) at [OVERHANG_P_CUT_FRACTION], [fCutLength] (past the f's
 * overhang) at [OVERHANG_F_CUT_FRACTION] and closes the [perimeter] at 1, linearly in between.
 */
internal fun overhangStrokeLength(trackFraction: Float, pCutLength: Float, fCutLength: Float, perimeter: Float): Float {
    val t = trackFraction.coerceIn(0f, 1f)
    val p = OVERHANG_P_CUT_FRACTION
    val f = OVERHANG_F_CUT_FRACTION
    return when {
        t <= p -> pCutLength * (t / p)
        t <= f -> pCutLength + (fCutLength - pCutLength) * ((t - p) / (f - p))
        else -> fCutLength + (perimeter - fCutLength) * ((t - f) / (1f - f))
    }
}

/**
 * Deterministic state for `s28` / `s29` Fruit Ninja overhang slice + gravity floor settle.
 */
data class OverhangSliceState(
    val strokeProgress: Float,
    val severed: Boolean,
    val fallProgress: Float,
    val hookYOffsetFraction: Float,
    val hookRotationDeg: Float,
)

fun computeOverhangSliceState(
    trackFraction: Float,
    sliced: Boolean,
): OverhangSliceState {
    if (!sliced) {
        return OverhangSliceState(
            strokeProgress = 0f,
            severed = false,
            fallProgress = 0f,
            hookYOffsetFraction = 0f,
            hookRotationDeg = 0f,
        )
    }
    val f = trackFraction.coerceIn(0f, 1f)
    val strokeProgress = (f / 0.45f).coerceIn(0f, 1f)
    val trigger = OVERHANG_SEVER_FRACTION
    val severed = f >= trigger
    val fallProgress = if (!severed) 0f else ((f - trigger) / (1f - trigger)).coerceIn(0f, 1f)
    val hookYOffsetFraction = (fallProgress * fallProgress).coerceIn(0f, 1f)
    val hookRotationDeg = 138f * easeOutCubic(fallProgress)
    return OverhangSliceState(
        strokeProgress = strokeProgress,
        severed = severed,
        fallProgress = fallProgress,
        hookYOffsetFraction = hookYOffsetFraction,
        hookRotationDeg = hookRotationDeg,
    )
}

/**
 * Resolves the deterministic overhang-slice state across `smooth.rectMaskOverhang` (`s28` -> `s29`,
 * with continuous `highlightMix` and `sliced` params). When both `highlightMix` and `sliced` are
 * active (`s29`), the severed hook rests settled on the floor from frame 0 so `s28 -> s29`
 * `magicMove` never rewinds `sliceAnim`.
 */
internal fun resolveOverhangSliceState(
    highlightMix: Float,
    sliced: Float,
    trackFraction: Float,
): OverhangSliceState = if (sliced >= 0.5f && highlightMix > 0f) {
    OverhangSliceState(
        strokeProgress = 1f,
        severed = true,
        fallProgress = 1f,
        hookYOffsetFraction = 1f,
        hookRotationDeg = 138f,
    )
} else {
    computeOverhangSliceState(trackFraction = trackFraction, sliced = sliced >= 0.5f)
}

internal fun SpecimenBuilder.registerRectMaskOverhangSpecimen() {
    val highlightMix = float(
        name = "highlightMix",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Highlight Mode Mix",
    )
    val sliced = float(
        name = "sliced",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Sliced",
    )
    // 1 when the deck drops the cut-off overhangs as physics bodies: the specimen then cuts the p's
    // descender and the f, and leaves drawing the falling pieces to the slide's particles node.
    val tailBody = float(
        name = "tailBody",
        default = 0f,
        range = 0f..1f,
        step = 1f,
        label = "Cut Piece Is A Physics Body",
    )
    val sliceAnim = track(name = "sliceAnim", beat = 1, durationMs = 1_100)
    val holePunch = track(name = "holePunch", beat = 0, durationMs = 650)

    content {
        val tokens = canvasTokens()
        val hlMix = highlightMix().coerceIn(0f, 1f)
        val slicedParam = sliced().coerceIn(0f, 1f)
        val isSliced = slicedParam >= 0.5f
        val rawSliceTrack = if (reducedMotion || purpose == RenderPurpose.Still) {
            if (isSliced) 1f else 0f
        } else {
            sliceAnim().coerceIn(0f, 1f)
        }
        val rawHoleTrack = if (reducedMotion || purpose == RenderPurpose.Still) {
            1f
        } else {
            holePunch().coerceIn(0f, 1f)
        }
        val sliceState = resolveOverhangSliceState(
            highlightMix = hlMix,
            sliced = slicedParam,
            trackFraction = rawSliceTrack,
        )

        ProvideSurfaceBackground(tokens.background) {
            // No clipToBounds here: while highlightMix morphs between 0 and 1 the centred line is
            // wider than the frame, and a frame clip would slice "works" at an invisible edge.
            // At both resting values every glyph sits inside the frame, so rest frames do not change.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.background)
                    .then(stageInteractiveModifier()),
            ) {
                OverhangCanvasStage(
                    highlightMix = hlMix,
                    holePunchFraction = rawHoleTrack,
                    sliceState = sliceState,
                    // Physics mode: s29 (highlight mixed in) shows both cuts made.
                    physicsCutTrack = when {
                        tailBody() < 0.5f -> null
                        !isSliced -> 0f
                        hlMix > 0f -> 1f
                        else -> rawSliceTrack
                    },
                    canvasBg = tokens.background,
                    inkColor = tokens.ink,
                )
            }
        }
    }
}

internal fun computeOverhangTextTopLeft(
    anchorWidthPx: Float,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
): Offset = Offset(
    x = (canvasWidthPx - anchorWidthPx) / 2f,
    y = canvasHeightPx * 0.14f,
)

/**
 * Where the selection rect cuts the f of "proof", as an x offset from the f's pen position, in the
 * same units as [fBoxLeft], [fBoxRight], [advanceRight] and [minOverhang] (the overhang always left
 * past the cut, so the slice is unmistakable).
 */
internal fun computeOverhangCutX(fPenX: Float, fBoxLeft: Float, fBoxRight: Float, advanceRight: Float, minOverhang: Float): Float =
    minOf(advanceRight, fBoxRight - minOverhang).coerceAtLeast(fBoxLeft + (fBoxRight - fBoxLeft) * 0.5f) - fPenX

@Composable
private fun OverhangCanvasStage(
    highlightMix: Float,
    holePunchFraction: Float,
    sliceState: OverhangSliceState,
    physicsCutTrack: Float?,
    canvasBg: Color,
    inkColor: Color,
) {
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val hlMix = highlightMix.coerceIn(0f, 1f)
    val glyphColor = lerp(inkColor, SmoothPalette.OliveInk, hlMix)
    val baseStyle = remember(glyphColor) {
        SmoothFonts.editorialStyle(
            sizeSp = 96f,
            weight = FontWeight.Bold,
            italic = true,
            color = glyphColor,
            lineHeightSp = 114f,
        )
    }
    val rectPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    val partialPath = remember { Path() }

    Canvas(modifier = Modifier.fillMaxSize()) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val maxMeasureWidth = (size.width * 0.94f).roundToInt().coerceAtLeast(100)
        val twoWordLayout = measurer.measure(
            text = AnnotatedString("proof next"),
            style = baseStyle,
            constraints = Constraints(maxWidth = maxMeasureWidth),
        )
        val threeWordLayout = measurer.measure(
            text = AnnotatedString("proof next works"),
            style = baseStyle,
            constraints = Constraints(maxWidth = maxMeasureWidth),
        )
        val layout = twoWordLayout
        val proofWordLayout = measurer.measure(
            text = AnnotatedString("proof"),
            style = baseStyle,
        )
        val effectiveAnchorW = twoWordLayout.size.width + (threeWordLayout.size.width - twoWordLayout.size.width) * hlMix
        val textTopLeft = computeOverhangTextTopLeft(
            anchorWidthPx = effectiveAnchorW,
            canvasWidthPx = size.width,
            canvasHeightPx = size.height,
        )
        val proofBoxLeft = layout.getBoundingBox(0).left
        val fIndex = 4
        val fBox = layout.getBoundingBox(fIndex)
        val fPenX = layout.getHorizontalPosition(fIndex, usePrimaryDirection = true)
        val proofAdvanceRight = layout.getHorizontalPosition(5, usePrimaryDirection = true)
        val nextOriginX = layout.getHorizontalPosition(6, usePrimaryDirection = true)
        val nextLeft = layout.getBoundingBox(6).left
        val nextRight = layout.getBoundingBox(9).right
        val worksOriginX = threeWordLayout.getHorizontalPosition(11, usePrimaryDirection = true)
        val endRight = threeWordLayout.getBoundingBox(15).right

        // Ensure a pronounced, unmistakable italic f hook overhang extends past the sharp red clip boundary.
        val fullFRight = textTopLeft.x + fBox.right
        val minOverhangPx = 26f
        val sliceRightX = textTopLeft.x + fPenX +
            computeOverhangCutX(fPenX, fBox.left, fBox.right, proofAdvanceRight, minOverhangPx)
        val proofRect = Rect(
            left = textTopLeft.x + proofBoxLeft - 2f,
            top = textTopLeft.y + fBox.top,
            right = sliceRightX,
            bottom = textTopLeft.y + fBox.bottom,
        )
        val nextRect = Rect(
            left = textTopLeft.x + nextLeft - 4f,
            top = textTopLeft.y + fBox.top,
            right = textTopLeft.x + nextRight + 8f,
            bottom = textTopLeft.y + fBox.bottom,
        )

        if (hlMix > 0f) {
            val fullHighlight = Rect(
                left = proofRect.left - 10f,
                top = proofRect.top + 8f,
                right = textTopLeft.x + endRight + 14f,
                bottom = proofRect.bottom - 4f,
            )
            drawRoundRect(
                color = SmoothPalette.BananaCream.copy(alpha = hlMix),
                topLeft = fullHighlight.topLeft,
                size = fullHighlight.size,
                cornerRadius = CornerRadius(10f, 10f),
            )
            val underlineY = proofRect.bottom - 10f
            drawLine(
                color = SmoothPalette.OliveInk.copy(alpha = hlMix),
                start = Offset(fullHighlight.left + 4f, underlineY),
                end = Offset(fullHighlight.right - 4f, underlineY),
                strokeWidth = 4f,
            )
        }

        val hookWidthPx = (fullFRight - proofRect.right).coerceAtLeast(minOverhangPx)
        // Physics mode: the stroke runs bottom-left -> top-left -> top-right -> bottom-right -> back.
        val physics = physicsCutTrack != null
        val cutTrack = physicsCutTrack ?: 0f
        val perimeter = 2f * (proofRect.width + proofRect.height)
        val baselineY = textTopLeft.y + layout.getLineBaseline(0)
        val pCutLength = (proofRect.bottom - baselineY).coerceIn(0f, proofRect.height)
        val fCutLength = proofRect.height + proofRect.width + proofRect.height * F_OVERHANG_DEPTH
        val pSevered = physics && cutTrack > 0f && cutTrack >= OVERHANG_P_CUT_FRACTION
        val severed = if (physics) cutTrack > 0f && cutTrack >= OVERHANG_F_CUT_FRACTION else sliceState.severed
        // Cut pieces leave the line: left of the rect once the p is cut, right of it once the f is.
        val lineLeft = if (pSevered) proofRect.left else -size.width
        val lineRight = if (severed) proofRect.right else 2f * size.width
        clipRect(left = lineLeft, top = -size.height, right = lineRight, bottom = 2f * size.height) {
            withTransform({ translate(textTopLeft.x, textTopLeft.y) }) {
                TextPainter.paint(drawContext.canvas, layout)
            }
        }

        // The punched hole fades in with the highlight itself, so it never pops on its own.
        val punchT = if (severed) easeOutCubic(holePunchFraction.coerceIn(0f, 1f)) else 0f
        if (hlMix > 0f && severed && punchT > 0f) {
            val holeTopLeft = Offset(nextRect.left - 4f, proofRect.top + 4f)
            val holeSize = Size(nextRect.width + 16f, proofRect.height - 4f)
            drawRect(
                color = canvasBg.copy(alpha = hlMix * punchT),
                topLeft = holeTopLeft,
                size = holeSize,
            )
            drawRect(
                color = SmoothPalette.StrawberryRed.copy(alpha = 0.75f * hlMix * punchT),
                topLeft = holeTopLeft,
                size = holeSize,
                style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f))),
            )
        }
        if (severed) {
            // Paint "next" once using smoothly interpolated alpha across hlMix = 0..1 (down to 18% ghost in punched hole).
            val ghostAlpha = (1f - 0.82f * punchT).coerceIn(0.18f, 1f)
            val nextAlpha = lerp(1f, ghostAlpha, hlMix)
            withTransform({ translate(textTopLeft.x + nextOriginX, textTopLeft.y) }) {
                TextPainter.paint(
                    drawContext.canvas,
                    measurer.measure(
                        AnnotatedString("next"),
                        style = baseStyle.copy(color = glyphColor.copy(alpha = nextAlpha)),
                    ),
                )
            }
        }
        if (hlMix > 0f && severed) {
            withTransform({ translate(textTopLeft.x + worksOriginX, textTopLeft.y) }) {
                TextPainter.paint(
                    drawContext.canvas,
                    measurer.measure(
                        AnnotatedString("works"),
                        style = baseStyle.copy(color = glyphColor.copy(alpha = hlMix)),
                    ),
                )
            }
        }

        val redRectAlpha = (1f - hlMix).coerceIn(0f, 1f)
        val strokeLength = if (physics) {
            if (cutTrack > 0f) overhangStrokeLength(cutTrack, pCutLength, fCutLength, perimeter) else 0f
        } else {
            perimeter * sliceState.strokeProgress
        }
        if (redRectAlpha > 0f && strokeLength > 0f) {
            rectPath.reset()
            if (physics) {
                rectPath.moveTo(proofRect.left, proofRect.bottom)
                rectPath.lineTo(proofRect.left, proofRect.top)
                rectPath.lineTo(proofRect.right, proofRect.top)
                rectPath.lineTo(proofRect.right, proofRect.bottom)
            } else {
                rectPath.moveTo(proofRect.left, proofRect.top)
                rectPath.lineTo(proofRect.right, proofRect.top)
                rectPath.lineTo(proofRect.right, proofRect.bottom)
                rectPath.lineTo(proofRect.left, proofRect.bottom)
            }
            rectPath.close()
            pathMeasure.setPath(rectPath, false)
            partialPath.reset()
            pathMeasure.getSegment(0f, strokeLength.coerceAtMost(pathMeasure.length), partialPath, startWithMoveTo = true)
            drawPath(
                path = partialPath,
                color = SmoothPalette.StrawberryRed.copy(alpha = redRectAlpha),
                style = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        if (sliceState.severed && !physics) {
            val startX = proofRect.right
            val startY = proofRect.top - 4f
            val sliverHeight = fBox.height + 8f
            val floorY = (textTopLeft.y + fBox.bottom - fBox.height * 0.14f).coerceAtMost(size.height - sliverHeight * 0.7f)
            val currentY = startY + (floorY - startY) * sliceState.hookYOffsetFraction
            val currentX = startX - 24f * sliceState.fallProgress

            withTransform({
                translate(left = currentX - startX, top = currentY - startY)
                rotate(
                    degrees = sliceState.hookRotationDeg,
                    pivot = Offset(startX + hookWidthPx / 2f, startY + sliverHeight * 0.35f),
                )
            }) {
                clipRect(
                    left = proofRect.right,
                    top = proofRect.top - 12f,
                    right = fullFRight + 18f,
                    bottom = proofRect.bottom + 12f,
                ) {
                    withTransform({ translate(textTopLeft.x, textTopLeft.y) }) {
                        TextPainter.paint(drawContext.canvas, proofWordLayout)
                    }
                }
            }
        }
    }
}
