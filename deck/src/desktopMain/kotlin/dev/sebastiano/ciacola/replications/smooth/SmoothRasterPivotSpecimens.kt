package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader as SkiaShader
import org.jetbrains.skia.Surface as SkiaSurface

const val SMOOTH_LIE_MELT_SHADER_REF: String = "smooth.lieMeltShader"
const val SMOOTH_FOUR_PASS_EXPLODED_REF: String = "smooth.fourPassExploded"
const val SMOOTH_FIFTEEN_SCRIPT_WALL_REF: String = "smooth.fifteenScriptWall"
const val SMOOTH_INLINE_CODE_CHIP_DEMO_REF: String = "smooth.inlineCodeChipDemo"

// ============================================================================
// 1. smooth.lieMeltShader (s47)
// ============================================================================

private const val LIE_MELT_SKSL: String = """
uniform shader content;
uniform float2 iResolution;
uniform float uMelt;
uniform float uBaselineNorm;

half4 main(float2 fragCoord) {
    if (uMelt <= 0.001) {
        return content.eval(fragCoord);
    }
    float w = max(iResolution.x, 1.0);
    float h = max(iResolution.y, 1.0);
    float xn = fragCoord.x / w;
    float yn = fragCoord.y / h;

    // Multi-harmonic viscous drip columns across L-I-E
    float waveA = 0.5 + 0.5 * sin(xn * 22.0 + 0.4);
    float waveB = 0.5 + 0.5 * sin(xn * 43.0 + 1.9);
    float waveC = 0.5 + 0.5 * sin(xn * 71.0 + 3.1);
    float column = clamp(waveA * 0.45 + waveB * 0.35 + waveC * 0.20, 0.0, 1.0);
    float dripShape = column * column * (0.35 + 0.65 * column);

    // Keep upper ~75% of L, I, and E's horizontal cutouts 100% open & sharp; only start
    // viscous downward drips near the lower foot/baseline of the glyphs.
    float cutStart = max(0.05, uBaselineNorm - 0.045);
    float yWeight = smoothstep(cutStart, uBaselineNorm + 0.004, yn);
    float dripPx = uMelt * (0.06 + 0.36 * dripShape) * h * yWeight;
    float wobbleX = sin(yn * 28.0 + xn * 19.0) * (2.6 * uMelt * yWeight);

    half4 s0 = content.eval(fragCoord);
    if (yWeight <= 0.001) {
        return s0;
    }
    half4 s1 = content.eval(float2(fragCoord.x + wobbleX * 0.3, fragCoord.y - dripPx * 0.25));
    half4 s2 = content.eval(float2(fragCoord.x + wobbleX * 0.6, fragCoord.y - dripPx * 0.55));
    half4 s3 = content.eval(float2(fragCoord.x + wobbleX * 0.85, fragCoord.y - dripPx * 0.80));
    half4 s4 = content.eval(float2(fragCoord.x + wobbleX, fragCoord.y - dripPx));
    half4 trail = max(max(s1, s2), max(s3, s4));
    return mix(s0, max(s0, trail), yWeight);
}
"""

private class LieMeltShaderHolder(effect: RuntimeEffect) {
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var currentShader: SkiaShader? = null
    private var retiredShader: SkiaShader? = null

    fun prepare(
        contentShader: SkiaShader,
        widthPx: Float,
        heightPx: Float,
        melt: Float,
        baselineNorm: Float,
    ): Paint {
        retiredShader?.close()
        retiredShader = currentShader
        builder.child("content", contentShader)
        builder.uniform("iResolution", widthPx, heightPx)
        builder.uniform("uMelt", melt)
        builder.uniform("uBaselineNorm", baselineNorm)
        val next = builder.makeShader()
        paint.shader = next.asComposeShader()
        currentShader = next
        return paint
    }

    fun close() {
        paint.shader = null
        currentShader?.close()
        currentShader = null
        retiredShader?.close()
        retiredShader = null
        builder.close()
    }
}

private class LieRasterSource(
    val image: SkiaImage,
    val shader: SkiaShader,
) {
    fun close() {
        shader.close()
        image.close()
    }
}

internal fun computeLieMeltFactor(trackFraction: Float, reducedMotion: Boolean): Float {
    if (reducedMotion) return 0f
    // Holds razor-sharp for ~500 ms (0.11 of 4,500 ms), then slowly melts downward.
    return smoothstep(0.11f, 0.96f, trackFraction.coerceIn(0f, 1f))
}

/**
 * Standalone `s47` SkSL viscous drip shader rendering `"LIE"` in `strawberry-red` (`#FB3640`).
 * Holds crisp for ~500 ms, then melts downward deterministically via `melt` track (`Still` samples
 * at `0.55f`; `reducedMotion` keeps `"LIE"` static crisp with zero shader distortion).
 */
internal fun SpecimenBuilder.registerLieMeltShaderSpecimen() {
    val melt = track(name = "melt", beat = 0, durationMs = 4_500)

    content {
        val surfaceBg = effectiveBackground ?: SmoothPalette.OliveInk
        // RenderPurpose.Still precedes reducedMotion (matching SmoothOpeningSpecimens) because
        // DeckAgentCli.renderSlides runs Still exports with reducedMotion = !forVideo = true.
        val rawProgress = when {
            purpose == RenderPurpose.Still -> 0.55f
            reducedMotion -> 0f
            else -> melt().coerceIn(0f, 1f)
        }
        val meltFactor = computeLieMeltFactor(
            trackFraction = rawProgress,
            reducedMotion = reducedMotion && purpose != RenderPurpose.Still,
        )
        val effect = remember { compileOrGetSkslEffect(LIE_MELT_SKSL).getOrThrow() }
        val holder = remember(effect) { LieMeltShaderHolder(effect) }
        DisposableEffect(holder) {
            onDispose { holder.close() }
        }

        val measurer = rememberTextMeasurer(cacheSize = 2)
        val density = LocalDensity.current
        val lieStyle = remember {
            SmoothFonts.displayStyle(
                sizeSp = 156f,
                weight = FontWeight.Black,
                color = SmoothPalette.StrawberryRed,
                lineHeightSp = 166f,
                letterSpacingSp = 4f,
                textAlign = TextAlign.Center,
            )
        }

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
            ) {
                val wPx = with(density) { maxWidth.roundToPx().coerceAtLeast(120) }
                val hPx = with(density) { maxHeight.roundToPx().coerceAtLeast(120) }
                val layout = remember(lieStyle, wPx) {
                    measurer.measure(AnnotatedString("LIE"), style = lieStyle)
                }
                val baselineNorm = remember(layout, hPx) {
                    ((8f + layout.getLineBaseline(0)) / hPx.toFloat()).coerceIn(0.10f, 0.75f)
                }
                val source = remember(layout, wPx, hPx) {
                    val surf = SkiaSurface.makeRasterN32Premul(wPx, hPx)
                    try {
                        surf.canvas.clear(0)
                        val c: ComposeCanvas = surf.canvas.asComposeCanvas()
                        c.save()
                        c.translate(((wPx - layout.size.width) / 2f).coerceAtLeast(0f), 8f)
                        TextPainter.paint(c, layout)
                        c.restore()
                        val img = surf.makeImageSnapshot()
                        val sh = img.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT)
                        LieRasterSource(img, sh)
                    } finally {
                        surf.close()
                    }
                }
                DisposableEffect(source) {
                    onDispose { source.close() }
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (size.width <= 1f || size.height <= 1f) return@Canvas
                    val shaderPaint = holder.prepare(
                        contentShader = source.shader,
                        widthPx = size.width,
                        heightPx = size.height,
                        melt = meltFactor,
                        baselineNorm = baselineNorm,
                    )
                    drawContext.canvas.drawRect(Rect(0f, 0f, size.width, size.height), shaderPaint)
                }
            }
        }
    }
}

// ============================================================================
// 2. smooth.fourPassExploded (s49 -> s50 magicMove)
// ============================================================================

internal data class PassPlateTransform(
    val focus: Float,
    val alpha: Float,
    val scale: Float,
    val shiftYDp: Float,
    val borderWidthDp: Float,
)

/**
 * Pure continuous interpolation for each plate (`passIndex` `1..4`) given continuous [activePass]
 * (`1f..4f`). Zero midpoint thresholds or discrete jumps across `s49 -> s50` `magicMove`.
 */
internal fun computePassPlateTransform(passIndex: Int, activePass: Float): PassPlateTransform {
    val dist = passIndex.toFloat() - activePass.coerceIn(1f, 4f)
    val rawFocus = (1f - abs(dist)).coerceIn(0f, 1f)
    val focus = easeInOutCubic(rawFocus)
    val pushSign = if (dist < 0f) -1f else 1f
    val pushAway = pushSign * (1f - focus) * 10f * abs(dist).coerceIn(0f, 1.5f)
    val liftUp = -14f * focus
    return PassPlateTransform(
        focus = focus,
        alpha = 0.38f + 0.62f * focus,
        scale = 0.96f + 0.045f * focus,
        shiftYDp = liftUp + pushAway,
        borderWidthDp = 1.5f + 2.0f * focus,
    )
}

/**
 * Atomic 4-pass Attempt #9 exploded pipeline stack (`s49`, `s50`). Pass titles and descriptions
 * live as native `.deck.json` text nodes beside this specimen.
 */
internal fun SpecimenBuilder.registerFourPassExplodedSpecimen() {
    val activePass = float(
        name = "activePass",
        default = 1f,
        range = 1f..4f,
        step = 0.05f,
        label = "Active Pass (1..4)",
    )

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val currentPass = activePass().coerceIn(1f, 4f)
        val density = LocalDensity.current

        ProvideSurfaceBackground(surfaceBg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
            ) {
                for (passIndex in 1..4) {
                    val xform = computePassPlateTransform(passIndex, currentPass)
                    val borderColor = lerp(tokens.hairline, tokens.ink, xform.focus)
                    val plateBg = if (tokens.isDark) SmoothPalette.OliveSlate else SmoothPalette.GhostWhite
                    val shiftYPx = with(density) { xform.shiftYDp.dp.toPx() }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .graphicsLayer {
                                alpha = xform.alpha
                                scaleX = xform.scale
                                scaleY = xform.scale
                                translationY = shiftYPx
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .background(plateBg, RoundedCornerShape(14.dp))
                            .border(xform.borderWidthDp.dp, borderColor, RoundedCornerShape(14.dp))
                            .padding(horizontal = 22.dp, vertical = 12.dp),
                    ) {
                        PassPlateDiagram(
                            passIndex = passIndex,
                            focus = xform.focus,
                            tokens = tokens,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PassPlateDiagram(
    passIndex: Int,
    focus: Float,
    tokens: SmoothCanvasTokens,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val fgStyle = remember(tokens.ink) {
        SmoothFonts.bodyStyle(sizeSp = 24f, weight = FontWeight.SemiBold, color = tokens.ink)
    }
    val codeStyle = remember(tokens.ink) {
        SmoothFonts.monoStyle(sizeSp = 20f, weight = FontWeight.Bold, color = tokens.ink)
    }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
            if (size.width <= 4f || size.height <= 4f) return@Canvas
            val midY = size.height / 2f
            val boundaryX = size.width * 0.72f
            when (passIndex) {
                1 -> {
                    // Pass 1: Continuous BananaCream backgroundOnly() highlight band across faded words
                    val hlLeft = size.width * 0.03f
                    val hlW = size.width * 0.90f
                    drawRoundRect(
                        color = SmoothPalette.BananaCream,
                        topLeft = Offset(hlLeft, midY - 19f),
                        size = Size(hlW, 38f),
                        cornerRadius = CornerRadius(6f, 6f),
                    )
                    val sample = measurer.measure(
                        AnnotatedString("Continuous highlight span"),
                        style = fgStyle.copy(color = SmoothPalette.OliveInk.copy(alpha = 0.45f)),
                    )
                    drawContext.canvas.save()
                    drawContext.canvas.translate(hlLeft + 14f, midY - sample.size.height / 2f)
                    TextPainter.paint(
                        drawContext.canvas,
                        sample,
                    )
                    drawContext.canvas.restore()
                }
                2 -> {
                    // Pass 2: Rounded inline-code chip pills behind monospace runs
                    val t1 = measurer.measure(AnnotatedString("saveLayer()"), style = codeStyle)
                    val t2 = measurer.measure(AnnotatedString("DstOut"), style = codeStyle)
                    val padX = 14f
                    val pill1Left = size.width * 0.04f
                    val pill1W = t1.size.width + padX * 2f
                    val pill2Left = pill1Left + pill1W + 26f
                    val pill2W = t2.size.width + padX * 2f
                    val chipFill = if (tokens.isDark) SmoothPalette.OliveInk.copy(alpha = 0.55f) else SmoothPalette.DustyOlive.copy(alpha = 0.16f)
                    val chipStroke = if (tokens.isDark) SmoothPalette.GhostWhite.copy(alpha = 0.5f) else SmoothPalette.OliveSlate.copy(alpha = 0.55f)
                    for ((left, w) in listOf(pill1Left to pill1W, pill2Left to pill2W)) {
                        drawRoundRect(
                            color = chipFill,
                            topLeft = Offset(left, midY - 18f),
                            size = Size(w, 36f),
                            cornerRadius = CornerRadius(6f, 6f),
                        )
                        drawRoundRect(
                            color = chipStroke,
                            topLeft = Offset(left, midY - 18f),
                            size = Size(w, 36f),
                            cornerRadius = CornerRadius(6f, 6f),
                            style = Stroke(width = 2f),
                        )
                    }
                    drawContext.canvas.save()
                    drawContext.canvas.translate(pill1Left + padX, midY - t1.size.height / 2f)
                    TextPainter.paint(drawContext.canvas, t1)
                    drawContext.canvas.restore()
                    drawContext.canvas.save()
                    drawContext.canvas.translate(pill2Left + padX, midY - t2.size.height / 2f)
                    TextPainter.paint(drawContext.canvas, t2)
                    drawContext.canvas.restore()
                }
                3 -> {
                    // Pass 3: Clamped turquoise selection rect strictly inside [0, revealedBoundary)
                    val selLeft = size.width * 0.03f
                    val tag = measurer.measure(
                        AnnotatedString("[0, boundary)"),
                        style = codeStyle.copy(color = SmoothPalette.OliveInk),
                    )
                    val clampX = maxOf(boundaryX, selLeft + tag.size.width + 26f).coerceAtMost(size.width * 0.92f)
                    val selW = (clampX - selLeft).coerceAtLeast(12f)
                    drawRoundRect(
                        color = SmoothPalette.Turquoise.copy(alpha = 0.60f),
                        topLeft = Offset(selLeft, midY - 19f),
                        size = Size(selW, 38f),
                        cornerRadius = CornerRadius(5f, 5f),
                    )
                    drawLine(
                        color = tokens.ink,
                        start = Offset(clampX, 6f),
                        end = Offset(clampX, size.height - 6f),
                        strokeWidth = 3f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f)),
                    )
                    drawContext.canvas.save()
                    drawContext.canvas.translate(selLeft + 12f, midY - tag.size.height / 2f)
                    TextPainter.paint(drawContext.canvas, tag)
                    drawContext.canvas.restore()
                }
                else -> {
                    // Pass 4: Foreground MultiParagraph + soft DstOut gradient fade mask
                    val layout = measurer.measure(
                        AnnotatedString("Native MultiParagraph"),
                        style = fgStyle,
                    )
                    val yOff = (size.height - layout.size.height) / 2f
                    clipRect(left = 0f, top = 0f, right = (boundaryX + 52f).coerceAtMost(size.width), bottom = size.height) {
                        drawContext.canvas.save()
                        drawContext.canvas.translate(size.width * 0.03f, yOff)
                        TextPainter.paint(drawContext.canvas, layout)
                        drawContext.canvas.restore()
                    }
                    // Soft DstOut-style fade veil over the revealing tail edge
                    val bgMask = if (tokens.isDark) SmoothPalette.OliveSlate else SmoothPalette.GhostWhite
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, bgMask),
                            startX = boundaryX - 36f,
                            endX = boundaryX + 44f,
                        ),
                        topLeft = Offset(boundaryX - 36f, 2f),
                        size = Size(88f, size.height - 4f),
                    )
                    drawLine(
                        color = SmoothPalette.StrawberryRed,
                        start = Offset(boundaryX, 6f),
                        end = Offset(boundaryX, size.height - 6f),
                        strokeWidth = 2.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f)),
                    )
                }
            }
        }
    }
}

// ============================================================================
// 3. smooth.fifteenScriptWall (s51 — bare ghost-white REAL victory!)
// ============================================================================

internal data class ScriptStreamRow(
    val tag: String,
    val tokens: List<String>,
    val isEmoji: Boolean = false,
    val joinWithSpace: Boolean = true,
)

internal val FIFTEEN_SCRIPTS: List<ScriptStreamRow> = listOf(
    ScriptStreamRow("01 · LATIN", listOf("Smooth", "word", "fade")),
    ScriptStreamRow("02 · GREEK", listOf("Ομαλή", "ροή", "κειμένου")),
    ScriptStreamRow("03 · CYRILLIC", listOf("Плавный", "поток", "текста")),
    ScriptStreamRow("04 · ARABIC", listOf("تدفق", "النص", "بسلاسة")),
    ScriptStreamRow("05 · HEBREW", listOf("זרימת", "טקסט", "חלקה")),
    ScriptStreamRow("06 · DEVANAGARI", listOf("सहज", "पाठ", "प्रवाह")),
    ScriptStreamRow("07 · THAI", listOf("ระบบ", "สตรีม", "ข้อความ"), joinWithSpace = false),
    ScriptStreamRow("08 · JAPANESE", listOf("滑らか", "な", "文字", "表示"), joinWithSpace = false),
    ScriptStreamRow("09 · CHINESE", listOf("流畅", "的", "文本", "渐显"), joinWithSpace = false),
    ScriptStreamRow("10 · KOREAN", listOf("부드러운", "텍스트", "흐름")),
    ScriptStreamRow("11 · BENGALI", listOf("মসৃণ", "লেখা", "প্রবাহ")),
    ScriptStreamRow("12 · TAMIL", listOf("மென்", "தமிழ்", "உரை")),
    ScriptStreamRow("13 · GUJARATI", listOf("સરળ", "લખાણ", "પ્રવાહ")),
    ScriptStreamRow("14 · GURMUKHI", listOf("ਸੁਖਾਲਾ", "ਪਾਠ", "ਪ੍ਰਵਾਹ")),
    ScriptStreamRow("15 · EMOJI ZWJ", listOf("👩‍🚀", "🏗️", "🤩", "✨"), isEmoji = true),
)

internal fun computeFifteenScriptWordAlpha(
    itemIdx: Int,
    tokIdx: Int,
    tokCount: Int,
    cycleMs: Long,
    reducedMotion: Boolean,
): Float {
    if (reducedMotion) return 1f
    val phaseShift = (itemIdx % 5) * 0.05f
    val tokFrac = tokIdx.toFloat() / tokCount.coerceAtLeast(1)

    fun fadeInAlphaAt(baseProgress: Float): Float {
        val localProgress = ((baseProgress - phaseShift + 0.08f) / 0.88f).coerceIn(0.18f, 1f)
        return easeOutCubic(((localProgress - tokFrac * 0.72f) / 0.28f).coerceIn(0.08f, 1f))
    }

    val clampedCycleMs = cycleMs.coerceIn(0L, 4_499L)
    val baseProgress = (clampedCycleMs / 3_600f).coerceIn(0f, 1f)
    val fadeAlpha = fadeInAlphaAt(baseProgress)
    if (clampedCycleMs <= 3_600L) return fadeAlpha

    val startAlpha = fadeInAlphaAt(0f)
    val tailT = easeInOutCubic(((clampedCycleMs - 3_600f) / 900f).coerceIn(0f, 1f))
    return fadeAlpha + (startAlpha - fadeAlpha) * tailT
}

/**
 * Bare `ghost-white` REAL victory (`s51`) streaming 15 distinct scripts simultaneously via
 * `loop("time", 9_000L)` with inner cycle strictly dividing `9_000L` (`4_500L` per sweep).
 */
internal fun SpecimenBuilder.registerFifteenScriptWallSpecimen() {
    val time = loop(name = "time", label = "15 Scripts Stream", periodMs = 9_000L)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val elapsedMs = effectiveLoopMillis(time, stillSnapshotMs = 1_550L)
        // Inner 4,500 ms cycle strictly divides 9,000 ms loop period (2 exact loops per 9,000 ms).
        val cycleMs = elapsedMs % 4_500L

        val scriptStyle = remember(tokens.ink) {
            SmoothFonts.googleSansStyle(sizeSp = 19f, weight = FontWeight.Medium, color = tokens.ink, lineHeightSp = 32f)
        }
        val emojiStyle = remember(tokens.ink) {
            SmoothFonts.emojiStyle(sizeSp = 19f, color = tokens.ink).copy(lineHeight = 32.sp)
        }
        val tagStyle = remember(tokens.muted) {
            SmoothFonts.monoStyle(sizeSp = 14f, weight = FontWeight.Bold, color = tokens.muted, lineHeightSp = 18f)
        }

        ProvideSurfaceBackground(surfaceBg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (rowIdx in 0 until 5) {
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        for (colIdx in 0 until 3) {
                            val itemIdx = rowIdx * 3 + colIdx
                            val rowSpec = FIFTEEN_SCRIPTS[itemIdx]
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, tokens.hairline, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BasicText(
                                    text = rowSpec.tag,
                                    maxLines = 1,
                                    softWrap = false,
                                    style = tagStyle,
                                )
                                // Laid out once; each word is painted with its own alpha in draw, so
                                // the fade never re-measures (per-word SpanStyle alpha re-shaped all
                                // 15 scripts every frame).
                                FadingTokensLine(
                                    tokens = rowSpec.tokens,
                                    joinWithSpace = rowSpec.joinWithSpace,
                                    style = if (rowSpec.isEmoji) emojiStyle else scriptStyle,
                                    alphaOf = { tokIdx ->
                                        computeFifteenScriptWordAlpha(
                                            itemIdx = itemIdx,
                                            tokIdx = tokIdx,
                                            tokCount = rowSpec.tokens.size,
                                            cycleMs = cycleMs,
                                            reducedMotion = reducedMotion,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// 4. smooth.inlineCodeChipDemo (s52 -> s53 magicMove inside Glass Loupe)
// ============================================================================

/** One line of words measured once, each word painted with its own alpha (clipped to its glyph span). */
@Composable
private fun FadingTokensLine(
    tokens: List<String>,
    joinWithSpace: Boolean,
    style: TextStyle,
    alphaOf: (Int) -> Float,
) {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val text = remember(tokens, joinWithSpace) { tokens.joinToString(if (joinWithSpace) " " else "") }
    val ranges = remember(tokens, joinWithSpace) {
        var start = 0
        tokens.mapIndexed { i, w ->
            if (i > 0 && joinWithSpace) start += 1
            val r = start until start + w.length
            start += w.length
            r
        }
    }
    val density = LocalDensity.current
    Canvas(modifier = Modifier.fillMaxWidth().height(with(density) { style.lineHeight.toDp() })) {
        val layout = measurer.measure(
            text = AnnotatedString(text),
            style = style,
            maxLines = 1,
            softWrap = false,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = size.width.toInt().coerceAtLeast(1)),
        )
        for ((i, r) in ranges.withIndex()) {
            if (r.isEmpty()) continue
            val a = alphaOf(i).coerceIn(0f, 1f)
            if (a <= 0.001f) continue
            var left = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            for (o in r) {
                if (o >= layout.layoutInput.text.length) break
                val b = layout.getBoundingBox(o)
                left = minOf(left, b.left)
                right = maxOf(right, b.right)
            }
            if (left > right) continue
            clipRect(left = left, top = 0f, right = right, bottom = size.height) {
                drawText(layout, alpha = a)
            }
        }
    }
}

// ============================================================================
// 4b. smooth.inlineCodeChipDemo helpers
// ============================================================================

internal data class ChipBandMetrics(
    val bandHeightPx: Float,
    val neighborSpacingEm: Float,
    val outerCornerPx: Float,
    val innerSliceCornerPx: Float,
    val clipMarkerAlpha: Float,
    val emojiAlpha: Float,
)

/**
 * Pure continuous interpolation for inline-code chip geometry across `s52 -> s53` `magicMove`
 * (`fixMix: 0 -> 1`) and `s53` Beat 0 -> Beat 1 (`polishMix: 0 -> 1`), with zero `0.5` snaps.
 */
internal fun resolveInlineChipMetrics(
    fixMix: Float,
    polishMix: Float,
    crushedBandPx: Float,
    tallestBandPx: Float,
    twoDpPx: Float,
    threeDpPx: Float,
    eightDpPx: Float,
): ChipBandMetrics {
    val fix = fixMix.coerceIn(0f, 1f)
    val polish = polishMix.coerceIn(0f, 1f)
    val targetBand = tallestBandPx + twoDpPx
    val bandHeight = crushedBandPx + (targetBand - crushedBandPx) * fix
    val outerCorner = eightDpPx + (threeDpPx - eightDpPx) * polish
    val innerCorner = outerCorner * (1f - polish)
    return ChipBandMetrics(
        bandHeightPx = bandHeight,
        neighborSpacingEm = 0.4f * fix,
        outerCornerPx = outerCorner,
        innerSliceCornerPx = innerCorner,
        clipMarkerAlpha = 1f - fix,
        emojiAlpha = polish,
    )
}

internal fun buildInlineCodeChipSpec(
    fixMix: Float,
    polishMix: Float,
    inkColor: Color,
    proseFontFamily: androidx.compose.ui.text.font.FontFamily?,
    monoFontFamily: androidx.compose.ui.text.font.FontFamily?,
    sansFontFamily: androidx.compose.ui.text.font.FontFamily?,
    emojiFontFamily: androidx.compose.ui.text.font.FontFamily?,
): InlineCodeChipBuildResult {
    val fix = fixMix.coerceIn(0f, 1f)
    val polish = polishMix.coerceIn(0f, 1f)
    val prefix = "Inline "
    val leadSpace = " "
    val chipPart1 = "code "
    val chipEmoji = "🏗️"
    val chipPart2 = " العربية 漢字"
    val trailSpace = " "
    val suffix = "now "
    val endEmoji = "🤩"

    val chipStart = prefix.length + leadSpace.length
    val chipEnd = chipStart + chipPart1.length + chipEmoji.length + chipPart2.length
    val lineHeightSp = 34f + (54f - 34f) * fix
    val neighborEm = (0.4f * fix).em
    val endEmojiColor = if (polish <= 0.002f) Color.Transparent else inkColor.copy(alpha = polish)

    val baseStyle = TextStyle(
        fontFamily = proseFontFamily,
        fontSize = 25.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = lineHeightSp.sp,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
        color = inkColor,
    )

    val proseAnnotated = buildAnnotatedString {
        append(prefix)
        withStyle(SpanStyle(letterSpacing = neighborEm)) {
            append(leadSpace)
        }
        withStyle(SpanStyle(fontFamily = monoFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.Transparent)) {
            append(chipPart1)
        }
        withStyle(SpanStyle(fontFamily = emojiFontFamily, fontSize = 22.sp, color = Color.Transparent)) {
            append(chipEmoji)
        }
        withStyle(SpanStyle(fontFamily = sansFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Medium, color = Color.Transparent)) {
            append(chipPart2)
        }
        withStyle(SpanStyle(letterSpacing = neighborEm)) {
            append(trailSpace)
        }
        append(suffix)
        withStyle(SpanStyle(fontFamily = emojiFontFamily, fontSize = 30.sp, color = endEmojiColor)) {
            append(endEmoji)
        }
    }

    val chipAnnotated = buildAnnotatedString {
        withStyle(SpanStyle(color = Color.Transparent)) {
            append(prefix)
        }
        withStyle(SpanStyle(letterSpacing = neighborEm, color = Color.Transparent)) {
            append(leadSpace)
        }
        withStyle(SpanStyle(fontFamily = monoFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = inkColor)) {
            append(chipPart1)
        }
        withStyle(SpanStyle(fontFamily = emojiFontFamily, fontSize = 22.sp, color = inkColor)) {
            append(chipEmoji)
        }
        withStyle(SpanStyle(fontFamily = sansFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Medium, color = inkColor)) {
            append(chipPart2)
        }
        withStyle(SpanStyle(letterSpacing = neighborEm, color = Color.Transparent)) {
            append(trailSpace)
        }
        withStyle(SpanStyle(color = Color.Transparent)) {
            append(suffix)
        }
        withStyle(SpanStyle(fontFamily = emojiFontFamily, fontSize = 30.sp, color = Color.Transparent)) {
            append(endEmoji)
        }
    }

    return InlineCodeChipBuildResult(
        baseStyle = baseStyle,
        proseAnnotated = proseAnnotated,
        chipAnnotated = chipAnnotated,
        chipStart = chipStart,
        chipEnd = chipEnd,
    )
}

internal data class InlineCodeChipBuildResult(
    val baseStyle: TextStyle,
    val proseAnnotated: AnnotatedString,
    val chipAnnotated: AnnotatedString,
    val chipStart: Int,
    val chipEnd: Int,
)

internal const val INLINE_CHIP_WRAP_WIDTH_DP: Int = 236

/**
 * Atomic wrapped inline-code chip demo (`s52`, `s53`) placed inside a native `glass` loupe.
 * Demonstrates `14 px` crushed chip clipping `🏗️` (`fixMix = 0f`) morphing smoothly via `magicMove`
 * to `0.4em` neighbor spacing + `tallestChipBand + 2.dp` clearance (`fixMix = 1f`), and `3 dp`
 * outer corners + square slice caps + monochrome `Noto Emoji` `🤩` (`polishMix = 1f`).
 */
internal fun SpecimenBuilder.registerInlineCodeChipDemoSpecimen() {
    val fixMix = float(
        name = "fixMix",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Fix LineHeight & Spacing",
    )
    val polishMix = float(
        name = "polishMix",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "3dp Caps & Monochrome Emoji",
    )

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val fix = fixMix().coerceIn(0f, 1f)
        val polish = polishMix().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 8)
        val density = LocalDensity.current

        val proseFontFamily = remember { SmoothFonts.bodyStyle(30f).fontFamily }
        val monoFontFamily = remember { SmoothFonts.monoStyle(26f).fontFamily }
        val sansFontFamily = remember { SmoothFonts.googleSansStyle(26f).fontFamily }
        val emojiFontFamily = remember { SmoothFonts.emojiStyle(26f).fontFamily }

        val spec = remember(fix, polish, tokens.ink, proseFontFamily, monoFontFamily, sansFontFamily, emojiFontFamily) {
            buildInlineCodeChipSpec(
                fixMix = fix,
                polishMix = polish,
                inkColor = tokens.ink,
                proseFontFamily = proseFontFamily,
                monoFontFamily = monoFontFamily,
                sansFontFamily = sansFontFamily,
                emojiFontFamily = emojiFontFamily,
            )
        }
        val chipStart = spec.chipStart
        val chipEnd = spec.chipEnd
        val baseStyle = spec.baseStyle
        val proseAnnotated = spec.proseAnnotated
        val chipAnnotated = spec.chipAnnotated

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(horizontal = 32.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Fixed wrap width (225 dp) forces `code 🏗️` | `العربية 漢字` identically across all fixMix in 0..1
                val wrapW = with(density) { INLINE_CHIP_WRAP_WIDTH_DP.dp.roundToPx() }
                    .coerceIn(190, with(density) { maxWidth.roundToPx() }.coerceAtLeast(210))
                val wrapWDp = with(density) { wrapW.toDp() }
                val layout: TextLayoutResult = remember(chipAnnotated, baseStyle, wrapW) {
                    measurer.measure(
                        text = chipAnnotated,
                        style = baseStyle,
                        constraints = Constraints(maxWidth = wrapW),
                    )
                }

                val crushedPx = with(density) { 14.dp.toPx() }
                val twoDpPx = with(density) { 2.dp.toPx() }
                val threeDpPx = with(density) { 3.dp.toPx() }
                val eightDpPx = with(density) { 8.dp.toPx() }

                // Glyph-tight chip band height (30 dp + 2 dp clearance = 32 dp) independent of lineHeightSp
                val tallestChipPx = with(density) { 30.dp.toPx() }
                val glyphCenterOffsetPx = with(density) { 7.dp.toPx() }
                val metrics = resolveInlineChipMetrics(
                    fixMix = fix,
                    polishMix = polish,
                    crushedBandPx = crushedPx,
                    tallestBandPx = tallestChipPx,
                    twoDpPx = twoDpPx,
                    threeDpPx = threeDpPx,
                    eightDpPx = eightDpPx,
                )

                val chipBgColor = if (tokens.isDark) {
                    SmoothPalette.OliveSlate
                } else {
                    lerp(
                        SmoothPalette.BananaCream.copy(alpha = 0.56f),
                        // Polished chips settle on a realistic code-chip grey (teal is reserved for selection).
                        Color(0xFFE2E6EE),
                        polish,
                    )
                }
                val chipStrokeColor = if (tokens.isDark) SmoothPalette.GhostWhite.copy(alpha = 0.55f) else lerp(SmoothPalette.OliveSlate, SmoothPalette.OliveInk, polish)
                val chipPath = remember { Path() }

                Box(modifier = Modifier.width(wrapWDp)) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        if (size.width <= 1f || size.height <= 1f) return@Canvas
                        val firstLine = layout.getLineForOffset(chipStart)
                        val lastLine = layout.getLineForOffset((chipEnd - 1).coerceAtLeast(chipStart))
                        val padX = 8f
                        for (lineIdx in firstLine..lastLine) {
                            var segLeft = Float.POSITIVE_INFINITY
                            var segRight = Float.NEGATIVE_INFINITY
                            for (ci in chipStart until chipEnd) {
                                if (layout.getLineForOffset(ci) != lineIdx) continue
                                val b = layout.getBoundingBox(ci)
                                segLeft = minOf(segLeft, b.left)
                                segRight = maxOf(segRight, b.right)
                            }
                            if (!segLeft.isFinite() || segRight <= segLeft) continue

                            val segMidY = layout.getLineBaseline(lineIdx) - glyphCenterOffsetPx
                            val pillTop = segMidY - metrics.bandHeightPx / 2f
                            val pillRect = Rect(
                                left = segLeft - padX,
                                top = pillTop,
                                right = segRight + padX,
                                bottom = pillTop + metrics.bandHeightPx,
                            )
                            val leftRadius = if (lineIdx == firstLine) metrics.outerCornerPx else metrics.innerSliceCornerPx
                            val rightRadius = if (lineIdx == lastLine) metrics.outerCornerPx else metrics.innerSliceCornerPx
                            val rr = RoundRect(
                                rect = pillRect,
                                topLeft = CornerRadius(leftRadius, leftRadius),
                                bottomLeft = CornerRadius(leftRadius, leftRadius),
                                topRight = CornerRadius(rightRadius, rightRadius),
                                bottomRight = CornerRadius(rightRadius, rightRadius),
                            )
                            chipPath.reset()
                            chipPath.addRoundRect(rr)
                            drawPath(path = chipPath, color = chipBgColor)
                            clipRect(
                                left = pillRect.left,
                                top = pillRect.top,
                                right = pillRect.right,
                                bottom = pillRect.bottom,
                            ) {
                                TextPainter.paint(drawContext.canvas, layout)
                            }
                            drawPath(path = chipPath, color = chipStrokeColor, style = Stroke(width = 2.2f))

                            // Red clip indicators at top & bottom of crushed 14 px band (fade out as fixMix -> 1)
                            if (metrics.clipMarkerAlpha > 0.02f) {
                                drawLine(
                                    color = SmoothPalette.StrawberryRed.copy(alpha = metrics.clipMarkerAlpha),
                                    start = Offset(pillRect.left, pillRect.top),
                                    end = Offset(pillRect.right, pillRect.top),
                                    strokeWidth = 3f,
                                )
                                drawLine(
                                    color = SmoothPalette.StrawberryRed.copy(alpha = metrics.clipMarkerAlpha),
                                    start = Offset(pillRect.left, pillRect.bottom),
                                    end = Offset(pillRect.right, pillRect.bottom),
                                    strokeWidth = 3f,
                                )
                            }
                        }
                    }

                    BasicText(
                        text = proseAnnotated,
                        style = baseStyle,
                    )
                }
            }
        }
    }
}
