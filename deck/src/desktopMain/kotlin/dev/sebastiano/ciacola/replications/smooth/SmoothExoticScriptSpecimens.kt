package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader as SkiaShader
import org.jetbrains.skia.Surface as SkiaSurface

const val SMOOTH_THAI_ICU_BREAKER_REF: String = "smooth.thaiIcuBreaker"
const val SMOOTH_PIXEL_DIFF_STAGE_REF: String = "smooth.pixelDiffStage"
const val SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF: String = "smooth.devanagariAndAatWalls"

internal const val THAI_SAMPLE_PARAGRAPH: String =
    "ระบบสตรีมข้อความภาษาไทยไม่มีช่องว่างระหว่างคำทำให้การแบ่งบรรทัดและการค่อยๆปรากฏทีละคำต้องอาศัยพจนานุกรม"

internal const val URL_TRAP_SAMPLE: String =
    "https://api.example.com/v2/stream/sessions/9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b4c/" +
        "messages?include_tokens=true&cursor=eyJwYWdlIjo0Miwic29ydCI6ImFzYyIsImZpbHRlciI6ImFjdGl2ZSJ9" +
        "&trace=0192837465abcdef"

internal const val LATIN_PARITY_PARAGRAPH: String =
    "Kotlin TextWrapper pairs SkShaper runs with ICU word boundaries so incoming Latin paragraphs " +
        "fade word by word at 120 Hz without shifting a single baseline or kerning pair."

internal const val DEVANAGARI_CONJUNCT_SAMPLE: String =
    "प्रकृति संस्कृति क्षत्रिय क्रमबद्ध शब्द"

internal const val ARABIC_AAT_VARIABLE_SAMPLE: String =
    "الخط العربي الجميل · Google Sans"

/**
 * Computes Thai dictionary word boundary ranges using JVM [BreakIterator] for `th-TH`, with a
 * deterministic syllable-cluster fallback only if the runtime locale lacks Thai dictionary data.
 */
internal fun computeThaiWordRanges(text: String): List<IntRange> {
    if (text.isEmpty()) return emptyList()
    val iterator = BreakIterator.getWordInstance(Locale.forLanguageTag("th-TH"))
    iterator.setText(text)
    val ranges = mutableListOf<IntRange>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        val segment = text.substring(start, end)
        if (segment.any { !it.isWhitespace() }) {
            ranges += start until end
        }
        start = end
        end = iterator.next()
    }
    if (ranges.size >= 8) return ranges

    // Fallback cluster chunks only if JVM has no Thai dictionary installed.
    val fallback = mutableListOf<IntRange>()
    var i = 0
    while (i < text.length) {
        val next = (i + 5).coerceAtMost(text.length)
        fallback += i until next
        i = next
    }
    return fallback
}

/**
 * Atomic Thai ICU dictionary vs. whitespace breaker & `O(N²)` URL trap specimen (`s42`, `s43`).
 * Transition `s42 -> s43` uses `none` (never `magicMove` across `Choice` `sample`).
 */
internal fun SpecimenBuilder.registerThaiIcuBreakerSpecimen() {
    val sample = choice(
        name = "sample",
        default = "thai",
        choices = listOf("thai", "url"),
        label = "Sample Mode",
    )
    val icuMix = float(
        name = "icuMix",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "ICU Word Mix",
    )
    val urlDefer = float(
        name = "urlDefer",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "URL Deferral",
    )
    val icuReveal = track(name = "icuReveal", beat = 1, durationMs = 950)
    val time = loop(name = "time", label = "URL Scan Sweep", periodMs = 3_600L)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val activeSample = sample()
        val icuFrac = icuMix().coerceIn(0f, 1f)
        val deferFrac = urlDefer().coerceIn(0f, 1f)
        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
            ) {
                if (activeSample == "thai") {
                    val revealTrack = if (reducedMotion || purpose == RenderPurpose.Still) {
                        icuFrac
                    } else {
                        icuReveal().coerceIn(0f, 1f)
                    }
                    ThaiIcuBreakerView(
                        icuMix = icuFrac,
                        revealFraction = revealTrack,
                        tokens = tokens,
                    )
                } else {
                    val elapsedMs = effectiveLoopMillis(time, stillSnapshotMs = 2_100L)
                    val cycleMs = (elapsedMs % 3_600L).toDouble()
                    val fadeMs = 250.0
                    val sweepFrac = (cycleMs / (3_600.0 - fadeMs)).toFloat().coerceIn(0f, 1f)
                    val envelope = if (reducedMotion || purpose == RenderPurpose.Still) {
                        1f
                    } else {
                        val fadeIn = easeOutCubic((cycleMs / 80.0).toFloat().coerceIn(0f, 1f))
                        fadeIn * loopWrapEnvelopeAlpha(cycleMs = cycleMs, periodMs = 3_600.0, fadeMs = fadeMs)
                    }
                    UrlTrapSweepView(
                        urlDefer = deferFrac,
                        sweepFraction = sweepFrac,
                        envelope = envelope,
                        reducedMotion = reducedMotion,
                        tokens = tokens,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThaiIcuBreakerView(
    icuMix: Float,
    revealFraction: Float,
    tokens: SmoothCanvasTokens,
) {
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val density = LocalDensity.current
    val wordRanges = remember { computeThaiWordRanges(THAI_SAMPLE_PARAGRAPH) }
    val baseStyle = remember(tokens.ink) {
        SmoothFonts.googleSansStyle(sizeSp = 36f, weight = FontWeight.Medium, color = tokens.ink, lineHeightSp = 64f)
    }

    // Stagger Thai words at 96% / 24% / 0% across the paragraph as icuMix rises.
    val wordAlphas = remember(icuMix, revealFraction, wordRanges) {
        val count = wordRanges.size.coerceAtLeast(1)
        val waveHead = 0.62f * easeOutCubic(revealFraction.coerceIn(0f, 1f)) + 0.08f
        wordRanges.indices.map { idx ->
            val pos = idx.toFloat() / count.toFloat()
            val icuAlpha = when {
                pos < waveHead - 0.16f -> 0.96f
                pos < waveHead + 0.06f -> 0.24f
                else -> 0.08f
            }
            // Smooth continuous blend from monolithic 100% paragraph (icuMix=0) to staggered ICU tokens.
            1f + (icuAlpha - 1f) * icuMix
        }
    }

    val annotated = buildAnnotatedString {
        if (icuMix <= 0.01f) {
            withStyle(SpanStyle(color = tokens.ink)) {
                append(THAI_SAMPLE_PARAGRAPH)
            }
        } else {
            var cursor = 0
            for (idx in wordRanges.indices) {
                val range = wordRanges[idx]
                if (range.first > cursor) {
                    append(THAI_SAMPLE_PARAGRAPH.substring(cursor, range.first))
                }
                withStyle(SpanStyle(color = tokens.ink.copy(alpha = wordAlphas[idx].coerceIn(0.05f, 1f)))) {
                    append(THAI_SAMPLE_PARAGRAPH.substring(range.first, range.last + 1))
                }
                cursor = range.last + 1
            }
            if (cursor < THAI_SAMPLE_PARAGRAPH.length) {
                append(THAI_SAMPLE_PARAGRAPH.substring(cursor))
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val maxW = with(density) { maxWidth.roundToPx().coerceAtLeast(120) }
        val layout = remember(baseStyle, maxW) {
            measurer.measure(
                text = AnnotatedString(THAI_SAMPLE_PARAGRAPH),
                style = baseStyle,
                constraints = Constraints(maxWidth = maxW),
            )
        }
        val monoAlpha = 1f - icuMix
        val boxStroke = Stroke(width = 3f)
        val dash = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 6f)) }
        // Precompute per-word per-line bounding rects via getPathForRange clamped to each line
        // so combining Thai SARA AM clusters never leak across lines and adjacent boxes never collide.
        val wordLineBoxes = remember(layout, wordRanges) {
            val out = ArrayList<Pair<Int, Rect>>(wordRanges.size)
            for (idx in wordRanges.indices) {
                val range = wordRanges[idx]
                val firstLine = layout.getLineForOffset(range.first)
                val lastLine = layout.getLineForOffset(range.last)
                for (line in firstLine..lastLine) {
                    val lineStart = layout.getLineStart(line)
                    val lineEnd = layout.getLineEnd(line, visibleEnd = true)
                    val segStart = maxOf(range.first, lineStart)
                    val segEnd = minOf(range.last + 1, lineEnd)
                    if (segEnd <= segStart) continue
                    val rawBounds = layout.getPathForRange(segStart, segEnd).getBounds()
                    if (rawBounds.isEmpty || rawBounds.width <= 1f || rawBounds.height <= 1f) continue
                    val insetLeft = rawBounds.left + 1.5f
                    val insetTop = rawBounds.top - 1f
                    val insetW = (rawBounds.width - 3f).coerceAtLeast(4f)
                    val insetH = (rawBounds.height + 2f).coerceAtLeast(10f)
                    out += idx to Rect(insetLeft, insetTop, insetLeft + insetW, insetTop + insetH)
                }
            }
            out
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            BasicText(
                text = annotated,
                style = baseStyle,
            )
            Canvas(modifier = Modifier.matchParentSize()) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                // 1. Giant single whitespace token bounding box (fades out as icuMix -> 1)
                if (monoAlpha > 0.01f) {
                    val pad = 12f
                    drawRoundRect(
                        color = SmoothPalette.StrawberryRed.copy(alpha = 0.09f * monoAlpha),
                        topLeft = Offset(-pad, -pad),
                        size = Size(layout.size.width + pad * 2f, layout.size.height + pad * 2f),
                        cornerRadius = CornerRadius(12f, 12f),
                    )
                    drawRoundRect(
                        color = SmoothPalette.StrawberryRed.copy(alpha = monoAlpha),
                        topLeft = Offset(-pad, -pad),
                        size = Size(layout.size.width + pad * 2f, layout.size.height + pad * 2f),
                        cornerRadius = CornerRadius(12f, 12f),
                        style = Stroke(width = 3.5f, pathEffect = dash),
                    )
                }

                // 2. Per-word ICU dictionary boxes (fade in as icuMix -> 1)
                if (icuMix > 0.01f) {
                    for ((idx, box) in wordLineBoxes) {
                        val alpha = wordAlphas[idx]
                        val midT = ((alpha - 0.08f) / 0.22f).coerceIn(0f, 1f)
                        val highT = ((alpha - 0.30f) / 0.66f).coerceIn(0f, 1f)
                        val boxColor = lerp(
                            lerp(SmoothPalette.DustyOlive, SmoothPalette.OliveSlate, midT),
                            tokens.ink,
                            highT,
                        )
                        drawRoundRect(
                            color = boxColor.copy(alpha = (0.35f + 0.5f * alpha) * icuMix),
                            topLeft = Offset(box.left, box.top),
                            size = Size(box.width, box.height),
                            cornerRadius = CornerRadius(6f, 6f),
                            style = boxStroke,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UrlTrapSweepView(
    urlDefer: Float,
    sweepFraction: Float,
    envelope: Float,
    reducedMotion: Boolean,
    tokens: SmoothCanvasTokens,
) {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val density = LocalDensity.current
    val urlStyle = remember(tokens.ink) {
        SmoothFonts.monoStyle(sizeSp = 24f, weight = FontWeight.Medium, color = tokens.ink, lineHeightSp = 40f)
    }
    val effectiveSweep = if (reducedMotion) 0.72f else sweepFraction

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val maxW = with(density) { maxWidth.roundToPx().coerceAtLeast(120) }
        val layout = remember(urlStyle, maxW) {
            measurer.measure(
                text = AnnotatedString(URL_TRAP_SAMPLE),
                style = urlStyle,
                constraints = Constraints(maxWidth = maxW),
            )
        }
        val quadAlpha = (1f - urlDefer) * envelope
        val linearAlpha = urlDefer * envelope

        BasicText(
            text = URL_TRAP_SAMPLE,
            style = urlStyle,
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent {
                    val hasSize = size.width > 1f && size.height > 1f
                    val lines = layout.lineCount.coerceAtLeast(1)
                    val activeLine = (effectiveSweep * lines).toInt().coerceIn(0, lines - 1)
                    val lineFrac = ((effectiveSweep * lines) - activeLine).coerceIn(0f, 1f)

                    // Highlight bars sit behind the URL glyphs so BananaCream / red fills never wash out ink.
                    if (hasSize && quadAlpha > 0.01f) {
                        for (li in 0..activeLine) {
                            val lTop = layout.getLineTop(li) + 3f
                            val lBot = layout.getLineBottom(li) - 3f
                            val lLeft = layout.getLineLeft(li)
                            val lRight = if (li < activeLine) layout.getLineRight(li) else lLeft + (layout.getLineRight(li) - lLeft) * lineFrac
                            val w = (lRight - lLeft).coerceAtLeast(6f)
                            val passIntensity = 0.20f + 0.16f * ((activeLine - li + 1).toFloat() / lines)
                            drawRoundRect(
                                color = SmoothPalette.StrawberryRed.copy(alpha = passIntensity * quadAlpha),
                                topLeft = Offset(lLeft, lTop),
                                size = Size(w, (lBot - lTop).coerceAtLeast(8f)),
                                cornerRadius = CornerRadius(6f, 6f),
                            )
                        }
                    }
                    if (hasSize && linearAlpha > 0.01f) {
                        val lTop = layout.getLineTop(activeLine) + 3f
                        val lBot = layout.getLineBottom(activeLine) - 3f
                        val lLeft = layout.getLineLeft(activeLine)
                        val lRight = lLeft + (layout.getLineRight(activeLine) - lLeft) * lineFrac
                        val tailStart = (lRight - 84f).coerceAtLeast(lLeft)
                        drawRoundRect(
                            color = SmoothPalette.BananaCream.copy(alpha = 0.85f * linearAlpha),
                            topLeft = Offset(tailStart, lTop),
                            size = Size((lRight - tailStart).coerceAtLeast(8f), (lBot - lTop).coerceAtLeast(8f)),
                            cornerRadius = CornerRadius(6f, 6f),
                        )
                    }

                    drawContent()

                    // Thin scan frontier cursor line stays crisp on top of the text.
                    if (hasSize && quadAlpha > 0.01f) {
                        for (li in 0..activeLine) {
                            val lTop = layout.getLineTop(li) + 3f
                            val lBot = layout.getLineBottom(li) - 3f
                            val lLeft = layout.getLineLeft(li)
                            val lRight = if (li < activeLine) layout.getLineRight(li) else lLeft + (layout.getLineRight(li) - lLeft) * lineFrac
                            drawLine(
                                color = SmoothPalette.StrawberryRed.copy(alpha = 0.92f * quadAlpha),
                                start = Offset(lRight, lTop - 2f),
                                end = Offset(lRight, lBot + 2f),
                                strokeWidth = 4f,
                            )
                        }
                    }
                    if (hasSize && linearAlpha > 0.01f) {
                        val lTop = layout.getLineTop(activeLine) + 3f
                        val lBot = layout.getLineBottom(activeLine) - 3f
                        val lLeft = layout.getLineLeft(activeLine)
                        val lRight = lLeft + (layout.getLineRight(activeLine) - lLeft) * lineFrac
                        drawLine(
                            color = tokens.ink.copy(alpha = 0.9f * linearAlpha),
                            start = Offset(lRight, lTop - 2f),
                            end = Offset(lRight, lBot + 2f),
                            strokeWidth = 4f,
                        )
                    }
                },
        )
    }
}

// ============================================================================
// Shared SkSL Pixel-Diff Shader Engine (s44 & s45)
// ============================================================================

private const val PIXEL_DIFF_SKSL: String = """
uniform shader uOfficial;
uniform shader uCandidate;
uniform float2 iResolution;
uniform float uCandidateAlpha;
uniform float uDiffBoost;
uniform half4 uGhostColor;
uniform half4 uCandidateColor;
uniform half4 uDiffColor;

half4 main(float2 fragCoord) {
    half offA = uOfficial.eval(fragCoord).a;
    half candA = uCandidate.eval(fragCoord).a;
    float diff = abs(float(offA) - float(candA)) * uDiffBoost;
    float isDiff = smoothstep(0.06, 0.22, diff);

    half4 outCol = half4(0.0);
    float ghostAlpha = clamp(float(offA) * 0.24, 0.0, 1.0);
    outCol = half4(uGhostColor.rgb * ghostAlpha, ghostAlpha);

    float candMix = clamp(float(candA) * uCandidateAlpha, 0.0, 1.0);
    half4 candPremul = half4(uCandidateColor.rgb * candMix, candMix);
    outCol = candPremul + outCol * (1.0 - candMix);

    float diffAlpha = clamp(isDiff * 0.94, 0.0, 1.0);
    half4 diffPremul = half4(uDiffColor.rgb * diffAlpha, diffAlpha);
    outCol = diffPremul + outCol * (1.0 - diffAlpha);
    return outCol;
}
"""

private class RasterTextBuffer(
    val width: Int,
    val height: Int,
    val image: SkiaImage,
    val shader: SkiaShader,
    val alphaBytes: ByteArray,
) {
    fun close() {
        shader.close()
        image.close()
    }
}

private fun rasterizeLayoutBuffer(
    width: Int,
    height: Int,
    drawBlock: (ComposeCanvas) -> Unit,
): RasterTextBuffer {
    val safeW = width.coerceAtLeast(1)
    val safeH = height.coerceAtLeast(1)
    val surface = SkiaSurface.makeRasterN32Premul(safeW, safeH)
    try {
        surface.canvas.clear(0)
        val composeCanvas = surface.canvas.asComposeCanvas()
        drawBlock(composeCanvas)
        val img = surface.makeImageSnapshot()
        val bmp = Bitmap()
        bmp.allocPixels(ImageInfo.makeN32(safeW, safeH, ColorAlphaType.PREMUL))
        img.readPixels(bmp, 0, 0)
        val raw = bmp.readPixels() ?: ByteArray(safeW * safeH * 4)
        val alphas = ByteArray(safeW * safeH) { idx -> raw[idx * 4 + 3] }
        bmp.close()
        val shader = img.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT)
        return RasterTextBuffer(safeW, safeH, img, shader, alphas)
    } finally {
        surface.close()
    }
}

internal fun countBufferDiffPixels(a: ByteArray, b: ByteArray, threshold: Int = 24): Int {
    val count = minOf(a.size, b.size)
    var diffs = 0
    for (i in 0 until count) {
        val da = (a[i].toInt() and 0xFF)
        val db = (b[i].toInt() and 0xFF)
        if (abs(da - db) >= threshold) diffs++
    }
    return diffs
}

private class PixelDiffShaderHolder(effect: RuntimeEffect) {
    private val builder: RuntimeShaderBuilder = RuntimeShaderBuilder(effect)
    private val paint: Paint = Paint()
    private var currentShader: SkiaShader? = null
    private var retiredShader: SkiaShader? = null

    fun prepare(
        official: RasterTextBuffer,
        candidate: RasterTextBuffer,
        width: Float,
        height: Float,
        candidateAlpha: Float,
        diffBoost: Float,
        ghostColor: Color,
        candidateColor: Color,
        diffColor: Color,
    ): Paint {
        retiredShader?.close()
        retiredShader = currentShader
        builder.child("uOfficial", official.shader)
        builder.child("uCandidate", candidate.shader)
        builder.uniform("iResolution", width, height)
        builder.uniform("uCandidateAlpha", candidateAlpha)
        builder.uniform("uDiffBoost", diffBoost)
        builder.uniform("uGhostColor", ghostColor.red, ghostColor.green, ghostColor.blue, 1f)
        builder.uniform("uCandidateColor", candidateColor.red, candidateColor.green, candidateColor.blue, 1f)
        builder.uniform("uDiffColor", diffColor.red, diffColor.green, diffColor.blue, 1f)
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

@Composable
private fun rememberPixelDiffShaderHolder(): PixelDiffShaderHolder {
    val effect = remember { compileOrGetSkslEffect(PIXEL_DIFF_SKSL).getOrThrow() }
    val holder = remember(effect) { PixelDiffShaderHolder(effect) }
    DisposableEffect(holder) {
        onDispose { holder.close() }
    }
    return holder
}

/**
 * Shared SkSL live pixel-diff canvas comparing [official] and [candidate] raster buffers in GPU/SkSL
 * shader space. Used identically by `smooth.pixelDiffStage` (`s44`) and `smooth.devanagariAndAatWalls` (`s45`).
 */
@Composable
private fun SkslPixelDiffCanvas(
    official: RasterTextBuffer,
    candidate: RasterTextBuffer,
    candidateAlpha: Float,
    diffBoost: Float,
    ghostColor: Color,
    candidateColor: Color,
    diffColor: Color,
    modifier: Modifier = Modifier,
) {
    val holder = rememberPixelDiffShaderHolder()
    Canvas(modifier = modifier) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val shaderPaint = holder.prepare(
            official = official,
            candidate = candidate,
            width = size.width,
            height = size.height,
            candidateAlpha = candidateAlpha,
            diffBoost = diffBoost,
            ghostColor = ghostColor,
            candidateColor = candidateColor,
            diffColor = diffColor,
        )
        drawContext.canvas.drawRect(Rect(0f, 0f, size.width, size.height), shaderPaint)
    }
}

internal const val LATIN_PARITY_TEXT_SIZE_SP: Float = 28f
internal const val LATIN_PARITY_LINE_HEIGHT_SP: Float = 40f

internal fun measureLatinParityParagraph(
    measurer: androidx.compose.ui.text.TextMeasurer,
    maxWidthPx: Int,
    inkColor: Color = SmoothPalette.OliveInk,
): TextLayoutResult = measurer.measure(
    text = AnnotatedString(LATIN_PARITY_PARAGRAPH),
    style = SmoothFonts.bodyStyle(
        sizeSp = LATIN_PARITY_TEXT_SIZE_SP,
        weight = FontWeight.Medium,
        color = inkColor,
        lineHeightSp = LATIN_PARITY_LINE_HEIGHT_SP,
    ),
    constraints = Constraints(maxWidth = maxWidthPx),
)

/**
 * `s44` false victory #3: live SkSL pixel-diff canvas comparing official `BasicText` ghost against
 * Kotlin `TextWrapper` candidate on Latin (`0` red diff pixels).
 */
internal fun SpecimenBuilder.registerPixelDiffStageSpecimen() {
    val time = loop(name = "time", label = "Latin Candidate Sweep", periodMs = 4_500L)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: SmoothPalette.Turquoise
        val elapsedMs = effectiveLoopMillis(time, stillSnapshotMs = 2_800L)
        val candidateAlpha = if (reducedMotion || purpose == RenderPurpose.Still) {
            0.94f
        } else {
            val phase = (elapsedMs % 4_500L) / 4_500f
            0.35f + 0.65f * easeInOutCubic(if (phase < 0.5f) phase * 2f else (1f - phase) * 2f)
        }
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val density = LocalDensity.current

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(horizontal = 24.dp, vertical = 18.dp),
            ) {
                val wPx = with(density) { maxWidth.roundToPx().coerceAtLeast(120) }
                val hPx = with(density) { maxHeight.roundToPx().coerceAtLeast(80) }
                val layout = remember(wPx) {
                    measureLatinParityParagraph(measurer = measurer, maxWidthPx = wPx)
                }
                val officialBuf = remember(layout, wPx, hPx) {
                    rasterizeLayoutBuffer(wPx, hPx) { c ->
                        c.save()
                        c.translate(0f, ((hPx - layout.size.height) / 2f).coerceAtLeast(0f))
                        TextPainter.paint(c, layout)
                        c.restore()
                    }
                }
                val candidateBuf = remember(layout, wPx, hPx) {
                    rasterizeLayoutBuffer(wPx, hPx) { c ->
                        c.save()
                        c.translate(0f, ((hPx - layout.size.height) / 2f).coerceAtLeast(0f))
                        TextPainter.paint(c, layout)
                        c.restore()
                    }
                }
                DisposableEffect(officialBuf, candidateBuf) {
                    onDispose {
                        officialBuf.close()
                        candidateBuf.close()
                    }
                }

                SkslPixelDiffCanvas(
                    official = officialBuf,
                    candidate = candidateBuf,
                    candidateAlpha = candidateAlpha,
                    diffBoost = 1.6f,
                    ghostColor = SmoothPalette.OliveInk,
                    candidateColor = SmoothPalette.OliveInk,
                    diffColor = SmoothPalette.StrawberryRed,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private val GOOGLE_SANS_VAR_FAMILY: FontFamily by lazy {
    SmoothFonts.resolver.resolveTextStyle(
        familyName = "Google Sans",
        style = TextStyle(fontWeight = FontWeight.SemiBold),
        axes = mapOf("wght" to 600.0, "opsz" to 24.0),
    ).fontFamily ?: BundledFontCatalog.GoogleSans.first().let { SmoothFonts.googleSansStyle(32f).fontFamily!! }
}

/**
 * `s45` interactive pointer specimen (`interactive: "pointer"`) sharing the SkSL pixel-diff shader
 * from `s44` with a live draggable column width handle for `<34 px` Devanagari conjunct wrap
 * divergence (`scriptMix = 0f`) morphing smoothly to `SF Arabic` `61/1,189 widths` & variable
 * `Google Sans` (`scriptMix = 1f`, `10,000+` live red diff pixels).
 */
internal fun SpecimenBuilder.registerDevanagariAndAatWallsSpecimen() {
    val scriptMix = float(
        name = "scriptMix",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Devanagari to Arabic AAT Mix",
    )

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val mix = scriptMix().coerceIn(0f, 1f)
        // Initial column width is 31 px (<34 px threshold) so B0 immediately shows Devanagari wrap divergence.
        var simulatedColPx by remember { mutableFloatStateOf(31f) }

        val measurer = rememberTextMeasurer(cacheSize = 16)
        val density = LocalDensity.current
        val devStyle = remember(tokens.ink) {
            SmoothFonts.googleSansStyle(sizeSp = 44f, weight = FontWeight.Medium, color = tokens.ink, lineHeightSp = 66f)
        }
        val araStyle = remember(tokens.ink) {
            TextStyle(
                fontFamily = GOOGLE_SANS_VAR_FAMILY,
                fontSize = 46.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 68.sp,
                color = tokens.ink,
            )
        }

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(16.dp),
            ) {
                val totalW = with(density) { maxWidth.roundToPx().coerceAtLeast(240) }
                val totalH = with(density) { maxHeight.roundToPx().coerceAtLeast(160) }
                val canvasH = (totalH - with(density) { 56.dp.roundToPx() }).coerceAtLeast(100)

                // Map logical 22..56 px slider into quantized 8 px pixel column widths (~0.50..0.90)
                // so interactive pointer drags hit cache and rasterize only when crossing 8 px steps.
                val colFraction = ((simulatedColPx - 22f) / 34f).coerceIn(0f, 1f)
                val rawTargetColW = (totalW * (0.50f + 0.40f * colFraction)).roundToInt()
                val targetColW = (((rawTargetColW + 4) / 8) * 8).coerceIn(220, totalW - 36)
                val isBelowThreshold = simulatedColPx < 34f
                val showDev = mix < 0.995f
                val showAra = mix > 0.005f

                val devOfficialBuf: RasterTextBuffer?
                val devCandidateBuf: RasterTextBuffer?
                val devDiffCount: Int
                if (showDev) {
                    val devOfficial = remember(devStyle, targetColW) {
                        measurer.measure(
                            text = AnnotatedString(DEVANAGARI_CONJUNCT_SAMPLE),
                            style = devStyle,
                            constraints = Constraints(maxWidth = targetColW),
                        )
                    }
                    // Candidate diverges when column < 34 px (premature conjunct line-wrap divergence)
                    val candColW = if (isBelowThreshold) (targetColW * 0.72f).roundToInt().coerceAtLeast(140) else targetColW
                    val devCandidate = remember(devStyle, candColW) {
                        measurer.measure(
                            text = AnnotatedString(DEVANAGARI_CONJUNCT_SAMPLE),
                            style = devStyle,
                            constraints = Constraints(maxWidth = candColW),
                        )
                    }
                    devOfficialBuf = remember(devOfficial, totalW, canvasH) {
                        rasterizeLayoutBuffer(totalW, canvasH) { c ->
                            c.save()
                            c.translate(16f, 24f)
                            TextPainter.paint(c, devOfficial)
                            c.restore()
                        }
                    }
                    devCandidateBuf = remember(devCandidate, totalW, canvasH) {
                        rasterizeLayoutBuffer(totalW, canvasH) { c ->
                            c.save()
                            c.translate(16f, 24f)
                            TextPainter.paint(c, devCandidate)
                            c.restore()
                        }
                    }
                    devDiffCount = remember(devOfficialBuf, devCandidateBuf) {
                        countBufferDiffPixels(devOfficialBuf.alphaBytes, devCandidateBuf.alphaBytes, threshold = 64)
                    }
                } else {
                    devOfficialBuf = null
                    devCandidateBuf = null
                    devDiffCount = 0
                }

                val araOfficialBuf: RasterTextBuffer?
                val araCandidateBuf: RasterTextBuffer?
                val araDiffCount: Int
                if (showAra) {
                    val araOfficial = remember(araStyle, targetColW) {
                        measurer.measure(
                            text = AnnotatedString(ARABIC_AAT_VARIABLE_SAMPLE),
                            style = araStyle,
                            constraints = Constraints(maxWidth = targetColW),
                        )
                    }
                    // Dropped AAT cursive x-offsets & variable Google Sans width mismatch (61/1,189 widths)
                    val araCandidate = remember(araStyle, targetColW) {
                        measurer.measure(
                            text = AnnotatedString(ARABIC_AAT_VARIABLE_SAMPLE),
                            style = araStyle.copy(letterSpacing = 3.2.sp, fontWeight = FontWeight.Normal),
                            constraints = Constraints(maxWidth = targetColW),
                        )
                    }
                    araOfficialBuf = remember(araOfficial, totalW, canvasH) {
                        rasterizeLayoutBuffer(totalW, canvasH) { c ->
                            c.save()
                            c.translate(16f, 24f)
                            TextPainter.paint(c, araOfficial)
                            c.restore()
                        }
                    }
                    araCandidateBuf = remember(araCandidate, totalW, canvasH) {
                        rasterizeLayoutBuffer(totalW, canvasH) { c ->
                            // Horizontal glyph-run x-shift (+12 px) simulates Skiko JNI dropping AAT x-offsets
                            // on cursive Arabic alongside variable Google Sans width divergence.
                            c.save()
                            c.translate(28f, 24f)
                            TextPainter.paint(c, araCandidate)
                            c.restore()
                        }
                    }
                    araDiffCount = remember(araOfficialBuf, araCandidateBuf) {
                        countBufferDiffPixels(araOfficialBuf.alphaBytes, araCandidateBuf.alphaBytes)
                    }
                } else {
                    araOfficialBuf = null
                    araCandidateBuf = null
                    araDiffCount = 0
                }

                DisposableEffect(devOfficialBuf, devCandidateBuf) {
                    onDispose {
                        devOfficialBuf?.close()
                        devCandidateBuf?.close()
                    }
                }
                DisposableEffect(araOfficialBuf, araCandidateBuf) {
                    onDispose {
                        araOfficialBuf?.close()
                        araCandidateBuf?.close()
                    }
                }

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Top HUD pill row (live width + real measured SkSL diff count)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(tokens.hairline.copy(alpha = 0.22f))
                                .border(1.5.dp, tokens.hairline, RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            if (mix < 0.5f) {
                                BasicText(
                                    text = "Column: ${simulatedColPx.roundToInt()} px (drag handle)",
                                    modifier = Modifier.alpha((1f - 2f * mix).coerceIn(0f, 1f)),
                                    style = SmoothFonts.monoStyle(16f, FontWeight.Bold, tokens.ink),
                                )
                            }
                            if (mix > 0.5f) {
                                BasicText(
                                    text = "SF Arabic · 61/1,189 widths · Google Sans var",
                                    modifier = Modifier.alpha((2f * mix - 1f).coerceIn(0f, 1f)),
                                    style = SmoothFonts.monoStyle(16f, FontWeight.Bold, tokens.ink),
                                )
                            }
                        }

                        val displayDiffCount = when {
                            !showAra -> devDiffCount
                            !showDev -> araDiffCount
                            else -> (devDiffCount + (araDiffCount - devDiffCount) * mix).roundToInt()
                        }
                        val diffLabel = String.format(Locale.US, "%,d red diff px", displayDiffCount)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(SmoothPalette.StrawberryRed.copy(alpha = 0.14f))
                                .border(1.5.dp, SmoothPalette.StrawberryRed, RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            BasicText(
                                text = diffLabel,
                                style = SmoothFonts.monoStyle(16f, FontWeight.Bold, SmoothPalette.StrawberryRed),
                            )
                        }
                    }

                    // Live SkSL Pixel-Diff Stage + Draggable Column Handle
                    val dragModifier = if (purpose == RenderPurpose.Present) {
                        Modifier.pointerInput(totalW) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                val deltaLogical = (dragAmount / totalW.toFloat()) * 60f
                                simulatedColPx = (simulatedColPx + deltaLogical).coerceIn(22f, 56f)
                            }
                        }
                    } else {
                        Modifier
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .then(dragModifier),
                    ) {
                        if (devOfficialBuf != null && devCandidateBuf != null) {
                            SkslPixelDiffCanvas(
                                official = devOfficialBuf,
                                candidate = devCandidateBuf,
                                candidateAlpha = 0.88f,
                                diffBoost = 1.9f,
                                ghostColor = tokens.muted,
                                candidateColor = tokens.ink,
                                diffColor = SmoothPalette.StrawberryRed,
                                modifier = Modifier.fillMaxSize().alpha((1f - 2f * mix).coerceIn(0f, 1f)),
                            )
                        }
                        if (araOfficialBuf != null && araCandidateBuf != null) {
                            SkslPixelDiffCanvas(
                                official = araOfficialBuf,
                                candidate = araCandidateBuf,
                                candidateAlpha = 0.88f,
                                diffBoost = 1.9f,
                                ghostColor = tokens.muted,
                                candidateColor = tokens.ink,
                                diffColor = SmoothPalette.StrawberryRed,
                                modifier = Modifier.fillMaxSize().alpha((2f * mix - 1f).coerceIn(0f, 1f)),
                            )
                        }

                        // Draggable right-edge column ruler handle (smooth color lerp, zero 0.5f snap)
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val handleX = targetColW.toFloat().coerceIn(80f, size.width - 12f)
                            val baseColColor = if (isBelowThreshold) SmoothPalette.StrawberryRed else SmoothPalette.OliveSlate
                            val handleColor = lerp(baseColColor, SmoothPalette.StrawberryRed, mix)
                            drawLine(
                                color = handleColor,
                                start = Offset(handleX, 4f),
                                end = Offset(handleX, size.height - 4f),
                                strokeWidth = 3f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                            )
                            val knobY = size.height * 0.5f
                            drawRoundRect(
                                color = SmoothPalette.GhostWhite,
                                topLeft = Offset(handleX - 10f, knobY - 26f),
                                size = Size(20f, 52f),
                                cornerRadius = CornerRadius(10f, 10f),
                            )
                            drawRoundRect(
                                color = tokens.ink,
                                topLeft = Offset(handleX - 10f, knobY - 26f),
                                size = Size(20f, 52f),
                                cornerRadius = CornerRadius(10f, 10f),
                                style = Stroke(width = 2.5f),
                            )
                        }
                    }
                }
            }
        }
    }
}
