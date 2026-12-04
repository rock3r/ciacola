package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val SMOOTH_DRAG_SELECT_DEMO_REF: String = "smooth.dragSelectDemo"
const val SMOOTH_CLIP_TAIL_DEMO_REF: String = "smooth.clipTailDemo"
const val SMOOTH_SK_PARAGRAPH_RUN_BUG_REF: String = "smooth.skParagraphRunBug"
const val SMOOTH_SCRIPT_PARITY_ROW_REF: String = "smooth.scriptParityRow"

internal fun computeDragSelectFraction(
    dragActive: Boolean,
    trackFraction: Float,
    purpose: RenderPurpose,
    reducedMotion: Boolean,
): Float {
    if (!dragActive) return 0f
    if (purpose == RenderPurpose.Still) return 0.78f
    val clamped = trackFraction.coerceIn(0f, 1f)
    return if (reducedMotion) (if (clamped > 0f) 1f else 0f) else clamped
}

/**
 * Atomic italic drag-selection demo (`s30`–`s31`), decoupled from `s31`'s telemetry counter and
 * `s32`'s interactive RTL clip demo. Driven by a one-shot `drag` beat track so `s30` beat 1 starts
 * cleanly at char 0 and `s31` rests settled at the end state without loop-wrap blinks.
 */
internal fun SpecimenBuilder.registerDragSelectDemoSpecimen() {
    val reflected = boolean(name = "reflected", default = false, label = "Selection Reflected")
    val dragActive = boolean(name = "dragActive", default = false, label = "Drag Active")
    val drag = track(name = "drag", beat = 1, durationMs = 2_400)
    // A second pass, so the deck can show the drag working first and then repeat it on the broken text.
    val retry = boolean(name = "retry", default = false, label = "Second Drag Pass")
    val dragAgain = track(name = "dragAgain", beat = 2, durationMs = 2_400)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val isReflected = reflected()
        val isDragging = dragActive()
        val dragFraction = computeDragSelectFraction(
            dragActive = isDragging,
            trackFraction = if (retry()) dragAgain() else drag(),
            purpose = purpose,
            reducedMotion = reducedMotion,
        )

        val sentence = "proof next — italic overhang preserved cleanly!"
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val density = LocalDensity.current
        val sentenceStyle = remember(tokens.ink) {
            SmoothFonts.editorialStyle(34f, FontWeight.Medium, italic = true, color = tokens.ink)
        }
        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    // Room for the italic p's descender serif, which reaches left of the text's origin
                    // and would otherwise be cut at the node's edge.
                    .padding(start = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val maxW = with(density) { maxWidth.roundToPx().coerceAtLeast(100) }
                val measured = remember(sentence, sentenceStyle, maxW) {
                    measurer.measure(
                        text = AnnotatedString(sentence),
                        style = sentenceStyle,
                        constraints = Constraints(maxWidth = maxW),
                    )
                }
                // The pointer glides continuously along each line and sweeps quickly down to the next,
                // like a hand; the selection follows whatever character sits under it.
                val pointer = if (isDragging) dragPointerPosition(measured, dragFraction) else null
                val pointerChars = pointer?.let { measured.getOffsetForPosition(it).coerceIn(0, sentence.length) } ?: 0
                val selectedChars = if (isReflected) pointerChars else 0
                val annotated = remember(selectedChars, tokens.ink) {
                    buildAnnotatedString {
                        if (selectedChars > 0) {
                            withStyle(
                                SpanStyle(
                                    background = SmoothPalette.Turquoise.copy(alpha = 0.40f),
                                    color = tokens.ink,
                                ),
                            ) {
                                append(sentence.substring(0, selectedChars))
                            }
                            append(sentence.substring(selectedChars))
                        } else {
                            append(sentence)
                        }
                    }
                }
                BasicText(
                    text = annotated,
                    style = sentenceStyle,
                )

                if (pointer != null) {
                    VirtualCursorOverlay(
                        layout = measured,
                        pointer = pointer,
                        charOffset = pointerChars,
                        caretColor = tokens.ink,
                        trailColor = if (isReflected) null else SmoothPalette.StrawberryRed,
                    )
                }
            }
        }
    }
}


/**
 * Where a human would hold the pointer at [fraction] of a drag across [layout]: gliding along each
 * line at a steady pace, then sweeping fast down to the start of the next line (an eased curve that
 * spends very little time between lines). Returned in layout coordinates, at each line's middle.
 */
internal fun dragPointerPosition(layout: TextLayoutResult, fraction: Float): Offset {
    val lines = layout.lineCount.coerceAtLeast(1)
    val start = layout.getCursorRect(0)
    val end = layout.getCursorRect(layout.layoutInput.text.length)
    fun lineMid(line: Int) = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
    fun lineStartX(line: Int) = if (line == 0) start.left else layout.getLineLeft(line)
    fun lineEndX(line: Int) = if (line == lines - 1) end.left else layout.getLineRight(line)
    // Time budget: each line in proportion to its width, each line change a short fixed sweep.
    val sweep = 0.07f
    val widths = FloatArray(lines) { (lineEndX(it) - lineStartX(it)).coerceAtLeast(1f) }
    val travel = (1f - sweep * (lines - 1)).coerceAtLeast(0.1f)
    val totalW = widths.sum()
    var t = fraction.coerceIn(0f, 1f)
    for (line in 0 until lines) {
        val span = travel * widths[line] / totalW
        if (t <= span || line == lines - 1) {
            val u = (t / span).coerceIn(0f, 1f)
            return Offset(lineStartX(line) + (lineEndX(line) - lineStartX(line)) * u, lineMid(line))
        }
        t -= span
        if (t <= sweep) {
            // Fast, eased diagonal back to the next line's start.
            val u = t / sweep
            val e = u * u * (3f - 2f * u)
            val fromX = lineEndX(line)
            val toX = lineStartX(line + 1)
            return Offset(fromX + (toX - fromX) * e, lineMid(line) + (lineMid(line + 1) - lineMid(line)) * e)
        }
        t -= sweep
    }
    return Offset(end.left, lineMid(lines - 1))
}

@Composable
private fun VirtualCursorOverlay(
    layout: TextLayoutResult,
    pointer: Offset,
    charOffset: Int,
    caretColor: Color,
    trailColor: Color?,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val startRect = layout.getCursorRect(0)
        val clamped = charOffset.coerceIn(0, layout.layoutInput.text.length)
        val cursorRect = layout.getCursorRect(clamped)
        val textTopOffset = (size.height - layout.size.height) / 2f

        val startX = startRect.left.coerceIn(2f, size.width - 4f)
        val startTopY = (textTopOffset + startRect.top).coerceIn(2f, size.height - 10f)
        val startBotY = (textTopOffset + startRect.bottom).coerceIn(startTopY + 8f, size.height - 2f)

        val x = pointer.x.coerceIn(4f, (size.width - 48f).coerceAtLeast(4f))
        val y = (textTopOffset + pointer.y + cursorRect.height * 0.22f)
            .coerceIn(4f, (size.height - 62f).coerceAtLeast(4f))

        // Start caret
        drawLine(
            color = caretColor.copy(alpha = 0.85f),
            start = Offset(startX, startTopY),
            end = Offset(startX, startBotY),
            strokeWidth = 3f,
        )
        // Baseline-following drag trail from start caret to cursor (never striking through glyphs)
        if (trailColor != null && clamped > 1) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
            val endLine = layout.getLineForOffset(clamped).coerceIn(0, (layout.lineCount - 1).coerceAtLeast(0))
            for (lineIdx in 0..endLine) {
                val segStart = if (lineIdx == 0) startX else layout.getLineLeft(lineIdx).coerceIn(2f, size.width - 4f)
                val segEnd = if (lineIdx == endLine) x else layout.getLineRight(lineIdx).coerceIn(2f, size.width - 4f)
                val lineY = (textTopOffset + layout.getLineBottom(lineIdx) + 3f).coerceIn(4f, size.height - 4f)
                if (segEnd > segStart + 6f) {
                    drawLine(
                        color = trailColor.copy(alpha = 0.78f),
                        start = Offset(segStart, lineY),
                        end = Offset(segEnd, lineY),
                        strokeWidth = 3f,
                        pathEffect = dash,
                    )
                }
            }
        }

        // Enlarged (~2.5x) virtual pointer
        val pointer = Path().apply {
            moveTo(x, y)
            lineTo(x, y + 58f)
            lineTo(x + 14f, y + 44f)
            lineTo(x + 28f, y + 66f)
            lineTo(x + 36f, y + 61f)
            lineTo(x + 24f, y + 39f)
            lineTo(x + 44f, y + 39f)
            close()
        }
        drawPath(path = pointer, color = SmoothPalette.OliveInk)
        drawPath(path = pointer, color = SmoothPalette.GhostWhite, style = Stroke(width = 2.8f))
    }
}

/**
 * Atomic tap-interactive LTR / mixed-RTL prefix-clip demo (`s32`). Declares zero ambient loop.
 */
internal fun SpecimenBuilder.registerClipTailDemoSpecimen() {
    val rtlMode = boolean(name = "rtlMode", default = false, label = "RTL Mode")

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val isRtl = rtlMode()
        var userToggledRtl by remember(isRtl) { mutableStateOf(false) }
        val effectiveRtl = isRtl xor userToggledRtl

        val clickModifier = if (purpose == RenderPurpose.Present) {
            Modifier.pointerInput(purpose, isRtl) {
                detectTapGestures { userToggledRtl = !userToggledRtl }
            }
        } else {
            Modifier
        }

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .then(clickModifier)
                    .semantics { contentDescription = if (effectiveRtl) "rtl-clip-active" else "ltr-clip-active" },
                contentAlignment = Alignment.CenterStart,
            ) {
                if (!effectiveRtl) {
                    BasicText(
                        text = buildAnnotatedString {
                            append("Evening light settles over the harbor while ")
                            withStyle(SpanStyle(color = tokens.muted.copy(alpha = 0.55f))) {
                                append("distant lanterns flicker along the pier.")
                            }
                        },
                        style = SmoothFonts.bodyStyle(30f, FontWeight.Medium, color = tokens.ink, lineHeightSp = 42f),
                    )
                } else {
                    val measurer = rememberTextMeasurer(cacheSize = 4)
                    val density = LocalDensity.current
                    val rtlSentence = "שלום Hello עולם world"
                    val olamStart = remember { rtlSentence.indexOf("עולם") }
                    val primaryStyle = remember(tokens.ink) { SmoothFonts.googleSansStyle(42f, FontWeight.Bold, color = tokens.ink) }
                    val tailStyle = remember(tokens.muted) { SmoothFonts.googleSansStyle(42f, FontWeight.Medium, color = tokens.muted) }
                    Canvas(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                        if (size.width <= 1f || size.height <= 1f) return@Canvas
                        val maxW = (size.width * 0.94f).roundToInt().coerceAtLeast(100)
                        val primaryLayout = measurer.measure(
                            text = AnnotatedString(rtlSentence),
                            style = primaryStyle,
                            constraints = Constraints(maxWidth = maxW),
                        )
                        val tailLayout = measurer.measure(
                            text = AnnotatedString(rtlSentence),
                            style = tailStyle,
                            constraints = Constraints(maxWidth = maxW),
                        )
                        val textTopLeft = Offset(
                            x = (size.width - primaryLayout.size.width) / 2f,
                            y = (size.height - primaryLayout.size.height) / 2f,
                        )
                        var olamLeft = Float.MAX_VALUE
                        var olamRight = -Float.MAX_VALUE
                        for (ci in olamStart until (olamStart + 4)) {
                            val b = primaryLayout.getBoundingBox(ci)
                            olamLeft = min(olamLeft, b.left)
                            olamRight = max(olamRight, b.right)
                        }
                        val sliceX = textTopLeft.x + ((olamLeft + olamRight) / 2f)
                        val baselineShiftPx = with(density) { 4.dp.toPx() }
                        val baselineY = textTopLeft.y + primaryLayout.getLineBaseline(0)

                        clipRect(left = 0f, top = 0f, right = sliceX, bottom = size.height) {
                            withTransform({ translate(textTopLeft.x, textTopLeft.y) }) {
                                TextPainter.paint(drawContext.canvas, primaryLayout)
                            }
                        }
                        clipRect(left = sliceX, top = 0f, right = size.width, bottom = size.height) {
                            withTransform({ translate(textTopLeft.x, textTopLeft.y + baselineShiftPx) }) {
                                TextPainter.paint(drawContext.canvas, tailLayout)
                            }
                        }
                        drawLine(
                            color = tokens.muted.copy(alpha = 0.45f),
                            start = Offset(textTopLeft.x, baselineY),
                            end = Offset(sliceX, baselineY),
                            strokeWidth = 1.5f,
                        )
                        drawLine(
                            color = tokens.muted.copy(alpha = 0.45f),
                            start = Offset(sliceX, baselineY + baselineShiftPx),
                            end = Offset(textTopLeft.x + tailLayout.size.width + 12f, baselineY + baselineShiftPx),
                            strokeWidth = 1.5f,
                        )
                        drawLine(
                            color = SmoothPalette.StrawberryRed,
                            start = Offset(sliceX, 8f),
                            end = Offset(sliceX, size.height - 8f),
                            strokeWidth = 4f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f)),
                        )
                    }
                }
            }
        }
    }
}

private enum class ParityDiffMode { None, SpaceDrift, BaselineDrift }

/**
 * Atomic single-script parity row with measured Canvas pixel-diff overlay (`diffOverlayAlpha`
 * interpolates smoothly across `s37 -> s38`). Decoupled from sibling scripts, hairlines, and
 * rolling counters; declares zero ambient loop.
 */
internal fun SpecimenBuilder.registerScriptParityRowSpecimen() {
    val script = choice(
        name = "script",
        default = "latin",
        choices = listOf("latin", "devanagari", "thaiTibetan"),
        label = "Script",
    )
    val diffOverlayAlpha = float(
        name = "diffOverlayAlpha",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Diff Overlay Alpha",
    )

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val overlayAlpha = diffOverlayAlpha().coerceIn(0f, 1f)
        val activeScript = script()

        val label: String
        val sample: String
        val deltaText: String
        val diffMode: ParityDiffMode
        when (activeScript) {
            "devanagari" -> {
                label = "Devanagari"
                sample = "नमस्ते दुनिया भारत"
                deltaText = "−0.85 px"
                diffMode = ParityDiffMode.SpaceDrift
            }
            "thaiTibetan" -> {
                label = "Thai & Tibetan"
                sample = "สวัสดีครับ བཀྲ་ཤིས་བདེ་ལེགས"
                deltaText = "3–5 px"
                diffMode = ParityDiffMode.BaselineDrift
            }
            else -> {
                label = "Latin"
                sample = "Clean Latin parity"
                deltaText = "0 px"
                diffMode = ParityDiffMode.None
            }
        }

        val measurer = rememberTextMeasurer(cacheSize = 8)
        val sampleTextStyle = remember(tokens.ink) { SmoothFonts.googleSansStyle(24f, FontWeight.Medium, color = tokens.ink) }
        val isFail = diffMode != ParityDiffMode.None
        val deltaAlpha = if (isFail) overlayAlpha else 1f

        ProvideSurfaceBackground(surfaceBg) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BasicText(
                        text = label,
                        style = SmoothFonts.monoStyle(15f, FontWeight.Bold, tokens.muted),
                    )
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val sampleLayout = remember(sample, sampleTextStyle) {
                            measurer.measure(AnnotatedString(sample), style = sampleTextStyle)
                        }
                        BasicText(
                            text = sample,
                            style = sampleTextStyle,
                        )
                        if (diffMode != ParityDiffMode.None && overlayAlpha > 0.01f) {
                            Canvas(modifier = Modifier.matchParentSize()) {
                                if (size.width <= 1f || size.height <= 1f) return@Canvas
                                when (diffMode) {
                                    ParityDiffMode.SpaceDrift -> {
                                        for (i in sample.indices) {
                                            if (sample[i] == ' ') {
                                                val box = sampleLayout.getBoundingBox(i)
                                                drawRect(
                                                    color = SmoothPalette.StrawberryRed.copy(alpha = 0.34f * overlayAlpha),
                                                    topLeft = Offset(box.left - 3f, box.top),
                                                    size = Size((box.width + 6f).coerceAtLeast(8f), box.height.coerceAtLeast(size.height)),
                                                )
                                            }
                                        }
                                    }
                                    ParityDiffMode.BaselineDrift -> {
                                        val bandRight = sampleLayout.getLineRight(0).coerceAtMost(size.width)
                                        val baselineY = sampleLayout.getLineBaseline(0).coerceAtMost(size.height - 2f)
                                        drawRect(
                                            color = SmoothPalette.StrawberryRed.copy(alpha = 0.22f * overlayAlpha),
                                            topLeft = Offset(0f, (baselineY - 5f).coerceAtLeast(0f)),
                                            size = Size(bandRight, 8f),
                                        )
                                        drawLine(
                                            color = SmoothPalette.StrawberryRed.copy(alpha = overlayAlpha),
                                            start = Offset(0f, baselineY),
                                            end = Offset(bandRight, baselineY),
                                            strokeWidth = 2f,
                                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)),
                                        )
                                    }
                                    ParityDiffMode.None -> Unit
                                }
                            }
                        }
                    }
                }

                if (deltaAlpha > 0.01f) {
                    BasicText(
                        text = deltaText,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.alpha(deltaAlpha),
                        style = SmoothFonts.monoStyle(
                            sizeSp = 19f,
                            weight = FontWeight.Bold,
                            color = if (isFail) SmoothPalette.StrawberryRed else tokens.ink,
                        ),
                    )
                }
            }
        }
    }
}
