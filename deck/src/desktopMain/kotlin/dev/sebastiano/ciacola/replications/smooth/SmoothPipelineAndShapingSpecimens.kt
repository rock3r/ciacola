package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

const val SMOOTH_PIPELINE_RIPPLE_STACK_REF: String = "smooth.pipelineRippleStack"
const val SMOOTH_FLOW_ROW_SHAPING_TRAP_REF: String = "smooth.flowRowShapingTrap"
const val SMOOTH_COLOR_PRODUCER_SAMPLE_REF: String = "smooth.colorProducerSample"
const val SMOOTH_ROLLING_COUNTER_REF: String = "smooth.rollingCounter"

private data class PipelineLayerSpec(
    val title: String,
    val isCache: Boolean = false,
    val isBasicText: Boolean = false,
)

private val PIPELINE_LAYERS: List<PipelineLayerSpec> = listOf(
    PipelineLayerSpec("BasicText", isBasicText = true),
    PipelineLayerSpec("TextAnnotatedStringNode"),
    PipelineLayerSpec("MultiParagraphLayoutCache", isCache = true),
    PipelineLayerSpec("MultiParagraph"),
    PipelineLayerSpec("Paragraph"),
)

internal data class PipelineLayerMotion(
    val alpha: Float,
    val yShiftPx: Int,
)

/**
 * Computes deterministic entrance alpha and upward damped spring ripple displacement for pill [index]
 * (`0 = BasicText .. layerCount - 1 = Paragraph`) as `BasicText` enters first and later pills
 * enter from below, rippling earlier pills (`k > index`) upward.
 * Holds settled (`alpha = 1f, yShiftPx = 0`) when [cacheSpotlight] `> 0f` (`s15` or `s14 -> s15`),
 * when [basicTextHighlight] `> 0f` (`s14` B1 and first half of `s14 -> s15` transition), or when
 * [rawProgress] reaches `>= 0.99f` so `s14 -> s15` `magicMove` never rewinds.
 */
internal fun computePipelineLayerMotion(
    index: Int,
    layerCount: Int,
    rawProgress: Float,
    cacheSpotlight: Float = 0f,
    basicTextHighlight: Float = 0f,
): PipelineLayerMotion {
    if (cacheSpotlight > 0.01f || basicTextHighlight > 0.01f) {
        return PipelineLayerMotion(alpha = 1f, yShiftPx = 0)
    }
    val p = rawProgress.coerceIn(0f, 1f)
    if (p >= 0.99f) {
        return PipelineLayerMotion(alpha = 1f, yShiftPx = 0)
    }
    val startFrac = index.coerceAtLeast(0) * 0.13f
    val localFrac = ((p - startFrac) / 0.26f).coerceIn(0f, 1f)
    val enterEase = easeOutCubic(localFrac)
    val arriveShift = (1f - enterEase) * 44f

    var rippleSum = 0f
    if (localFrac > 0.45f) {
        val selfT = (localFrac - 0.45f) / 0.55f
        rippleSum += sin(selfT * 2f * PI.toFloat()) * exp(-4.0f * selfT) * 5f
    }
    for (k in (index + 1) until layerCount) {
        val laterLandFrac = k * 0.13f + 0.22f
        val propDelay = 0.025f * (k - index)
        val dt = p - (laterLandFrac + propDelay)
        if (dt > 0f) {
            val attenuation = 1f / (1f + 0.45f * (k - index))
            rippleSum += -sin(dt * 20f) * exp(-10f * dt) * (9f * attenuation)
        }
    }
    val settleFade = 1f - smoothstep(0.88f, 0.99f, p)
    return PipelineLayerMotion(
        alpha = enterEase,
        yShiftPx = ((arriveShift + rippleSum) * settleFade).roundToInt(),
    )
}

/**
 * Atomic 5-pill Compose text pipeline stack with damped inter-pill spring ripples. Static sidebar
 * tags (`Measure`, `Semantics`, `Selection`, `Draw`) live as native `.deck.json` nodes on `s14`.
 */
internal fun SpecimenBuilder.registerPipelineRippleStackSpecimen() {
    val cacheSpotlight = float(
        name = "cacheSpotlight",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Cache Spotlight",
    )
    val basicTextHighlight = float(
        name = "basicTextHighlight",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "BasicText Highlight",
    )
    val cacheKeyReveal = float(
        name = "cacheKeyReveal",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Cache Key Reveal",
    )
    val keyBust = float(
        name = "keyBust",
        default = 0f,
        range = 0f..1f,
        step = 0.05f,
        label = "Cache Key Bust",
    )
    val stackIn = track(name = "stackIn", beat = 0, durationMs = 1_400)

    content {
        val tokens = canvasTokens()
        val cacheSpot = cacheSpotlight().coerceIn(0f, 1f)
        val basicHighlight = basicTextHighlight().coerceIn(0f, 1f)
        val cacheKeyAlpha = cacheKeyReveal().coerceIn(0f, 1f)
        val bustAlpha = keyBust().coerceIn(0f, 1f)
        val rawProgress = if (reducedMotion || purpose == RenderPurpose.Still || cacheSpot > 0.01f || basicHighlight > 0.01f) {
            1f
        } else {
            stackIn().coerceIn(0f, 1f)
        }

        ProvideSurfaceBackground(tokens.background) {
            // No opaque fill: during the s13→s14 Magic Move the slide background is still
            // crossfading, and a fill here showed as a pale box over the specimen's frame.
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                PIPELINE_LAYERS.forEachIndexed { idx, layer ->
                    val motion = computePipelineLayerMotion(
                        index = idx,
                        layerCount = PIPELINE_LAYERS.size,
                        rawProgress = rawProgress,
                        cacheSpotlight = cacheSpot,
                        basicTextHighlight = basicHighlight,
                    )
                    val dimAlpha = if (layer.isCache) 1f else 1f - 0.75f * cacheSpot
                    val highlightFrac = when {
                        layer.isCache -> cacheSpot
                        layer.isBasicText -> basicHighlight
                        else -> 0f
                    }
                    val fill = lerp(tokens.background, SmoothPalette.BananaCream, highlightFrac)
                    val textColor = lerp(tokens.ink, SmoothPalette.OliveInk, highlightFrac)
                    val border = lerp(tokens.hairline, SmoothPalette.OliveInk, highlightFrac)
                    val shape = RoundedCornerShape(10.dp)

                    ProvideSurfaceBackground(fill) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(0, motion.yShiftPx) }
                                .alpha(motion.alpha * dimAlpha)
                                .clip(shape)
                                .background(fill, shape)
                                .border((1.5f + 0.5f * highlightFrac).dp, border, shape)
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                BasicText(
                                    text = layer.title,
                                    style = SmoothFonts.monoStyle(19f, FontWeight.Bold, textColor),
                                )
                                if (cacheSpot > 0.01f && layer.isCache && cacheKeyAlpha > 0.01f) {
                                    Row(
                                        modifier = Modifier.alpha(cacheKeyAlpha * cacheSpot),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val keyText = buildAnnotatedString {
                                            append("(text, ")
                                            withStyle(
                                                SpanStyle(
                                                    color = lerp(SmoothPalette.OliveSlate, SmoothPalette.StrawberryRed, bustAlpha),
                                                    fontWeight = FontWeight.Medium,
                                                    textDecoration = if (bustAlpha > 0.35f) TextDecoration.LineThrough else null,
                                                ),
                                            ) {
                                                append("spanStyles")
                                            }
                                            append(", style, constraints)")
                                        }
                                        BasicText(
                                            text = keyText,
                                            style = SmoothFonts.monoStyle(15f, FontWeight.Medium, SmoothPalette.OliveSlate),
                                        )
                                        if (bustAlpha > 0.05f) {
                                            BasicText(
                                                text = "KEY BUSTED",
                                                modifier = Modifier
                                                    .alpha(bustAlpha)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(SmoothPalette.StrawberryRed)
                                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = SmoothFonts.monoStyle(14f, FontWeight.Bold, SmoothPalette.GhostWhite),
                                            )
                                        }
                                    }
                                }
                            }
                            if (layer.isBasicText && basicHighlight > 0.01f) {
                                BasicText(
                                    text = "← you are here",
                                    modifier = Modifier.alpha(basicHighlight),
                                    style = SmoothFonts.monoStyle(16f, FontWeight.Bold, SmoothPalette.OliveInk),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun SpecimenBuilder.registerFlowRowShapingTrapSpecimen() {
    val mode = choice(
        name = "mode",
        default = "ascii",
        choices = listOf("ascii", "latinDetail", "arabicHebrew", "streaming"),
        label = "Script Mode",
    )
    val shatter = track(name = "shatter", beat = 1, durationMs = 900)
    val sentence = float(name = "sentence", default = 1f, range = 0f..1f, label = "Sentence In")
    val split = float(name = "split", default = 1f, range = 0f..1f, label = "Split Into Boxes")
    val fading = float(name = "fading", default = 1f, range = 0f..1f, label = "Fade Loop")
    // latinDetail only: which fragment animates (0 ligature, 1 kerning, 2 ZWJ; -1 all of them), and
    // how long one joined -> split cycle takes.
    val focus = float(name = "focus", default = -1f, range = -1f..2f, label = "Animated Fragment")
    val cycle = float(name = "cycleMs", default = 6_000f, range = 1_500f..6_000f, label = "Snap Cycle (ms)")
    val time = loop(name = "time", label = "FlowRow Loop", periodMs = 6_000L)

    content {
        val tokens = canvasTokens()
        val elapsedMs = effectiveLoopMillis(time, stillSnapshotMs = 2_400L)
        val isStillOrReduced = reducedMotion || purpose == RenderPurpose.Still
        val shatterProgress = if (isStillOrReduced) {
            if (beat >= 1) 1f else 0f
        } else {
            shatter().coerceIn(0f, 1f)
        }
        val activeMode = mode()

        ProvideSurfaceBackground(tokens.background) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.background)
                    .then(stageInteractiveModifier())
                    .padding(vertical = 8.dp),
            ) {
                when (activeMode) {
                    "ascii" -> AsciiFlowRowView(
                        elapsedMs = elapsedMs,
                        sentence = sentence().coerceIn(0f, 1f),
                        split = split().coerceIn(0f, 1f),
                        fading = fading().coerceIn(0f, 1f),
                        tokens = tokens,
                    )
                    "latinDetail" -> LatinDetailFlowRowView(
                        elapsedMs = elapsedMs,
                        animateSnap = !isStillOrReduced,
                        focus = kotlin.math.round(focus()).toInt(),
                        cycleMs = cycle().toLong().coerceIn(1_500L, 6_000L),
                        tokens = tokens,
                    )
                    "streaming" -> StreamingFlowRowView(
                        elapsedMs = elapsedMs,
                        isStill = isStillOrReduced,
                        tokens = tokens,
                    )
                    else -> ArabicHebrewShatterView(shatterProgress = shatterProgress, tokens = tokens)
                }
            }
        }
    }
}

/**
 * The sample sentence as one `Text` per word. [sentence] fades it in as plain running text, [split]
 * pulls the words apart into boxes, and [fading] blends in the per-word fade loop.
 */
@Composable
private fun AsciiFlowRowView(
    elapsedMs: Long,
    sentence: Float,
    split: Float,
    fading: Float,
    tokens: SmoothCanvasTokens,
) {
    val words = listOf("Freshly", "brewed", "coffee", "warms", "the", "quiet", "morning", "desk", "beside", "the", "open", "window")
    // The fade loop starts from its first frame when `fading` kicks in (after the boxing), not
    // wherever the shared loop clock happens to be.
    val anchor = remember { LoopAnchor() }
    if (fading <= 0f) anchor.ms = -1L else if (anchor.ms < 0L) anchor.ms = elapsedMs
    // 12 words x 140 ms stagger + 220 ms fade settle by ~1.9 s; hold briefly, then fade again.
    val localMs = if (anchor.ms < 0L) 0L else Math.floorMod(elapsedMs - anchor.ms, ASCII_FADE_CYCLE_MS)
    val s = easeOutCubic(split)
    fun wordAlpha(idx: Int): Float {
        val loopAlpha = easeOutCubic(((localMs - idx * 140L).toFloat() / 220f).coerceIn(0f, 1f)).coerceAtLeast(0.12f)
        return sentence * (1f + (loopAlpha - 1f) * fading)
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((10f * s).dp)) {
            words.take(6).forEachIndexed { idx, w ->
                FlowWordNode(word = w, alpha = wordAlpha(idx), split = s, tokens = tokens)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy((10f * s).dp)) {
            words.drop(6).forEachIndexed { idx, w ->
                FlowWordNode(word = w, alpha = wordAlpha(idx + 6), split = s, tokens = tokens)
            }
        }
    }
}

private const val ASCII_FADE_CYCLE_MS: Long = 2_600L

/** Loop time at which the ascii fade loop started; `-1` while it hasn't. */
private class LoopAnchor {
    var ms: Long = -1L
}

@Composable
private fun FlowWordNode(
    word: String,
    alpha: Float,
    split: Float,
    tokens: SmoothCanvasTokens,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .alpha(alpha)
            .border(1.dp, tokens.hairline.copy(alpha = tokens.hairline.alpha * split), shape)
            .padding(horizontal = (3f + 9f * split).dp, vertical = 6.dp),
    ) {
        BasicText(
            text = word,
            style = SmoothFonts.bodyStyle(22f, FontWeight.Medium, color = tokens.ink),
        )
    }
}

@Composable
private fun LatinDetailFlowRowView(
    elapsedMs: Long,
    animateSnap: Boolean,
    tokens: SmoothCanvasTokens,
    focus: Int = -1,
    cycleMs: Long = 6_000L,
) {
    // Joined for the first sixth of the cycle, then snaps apart over 7/60 of it (1 s and 700 ms at 6 s).
    val phaseMs = elapsedMs % cycleMs
    val holdMs = cycleMs / 6
    val snapMs = cycleMs * 7 / 60
    val snapT = if (!animateSnap) {
        1f
    } else if (phaseMs < holdMs) {
        0f
    } else {
        ((phaseMs - holdMs).toFloat() / snapMs).coerceIn(0f, 1f)
    }
    val showJoinedAnimated = snapT < 0.08f
    val recoilAnimated = if (!animateSnap || snapT <= 0.08f) {
        0f
    } else {
        val u = ((snapT - 0.08f) / 0.92f).coerceIn(0f, 1f)
        sin(u * 2.5f * PI.toFloat()) * exp(-5f * u) * 8f
    }
    // With a focus, only that fragment animates; the others rest joined, as they should look.
    fun joined(index: Int) = if (focus < 0 || focus == index) showJoinedAnimated else true
    fun recoil(index: Int) = if (focus < 0 || focus == index) recoilAnimated else 0f

    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Centered horizontal spacing keeps all three targets well inside s17's glass loupe safe margins.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(116.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Both states share one slot (sized to the wider one) so the target never shifts
            // sideways when it snaps between joined and split.
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.graphicsLayer { alpha = if (joined(0)) 1f else 0f }) {
                IntactFragment("office", tokens = tokens)
                }
                Box(Modifier.graphicsLayer { alpha = if (joined(0)) 0f else 1f }) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy((4f + recoil(0).coerceAtLeast(0f)).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SplitFragment("of", tokens = tokens)
                    SplitFragment("fice", tokens = tokens)
                }
                }
            }

            // Both states share one slot (sized to the wider one) so the target never shifts
            // sideways when it snaps between joined and split.
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.graphicsLayer { alpha = if (joined(1)) 1f else 0f }) {
                IntactFragment("To", tokens = tokens)
                }
                Box(Modifier.graphicsLayer { alpha = if (joined(1)) 0f else 1f }) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy((4f + recoil(1).coerceAtLeast(0f)).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SplitFragment("T", tokens = tokens)
                    SplitFragment("o", tokens = tokens)
                }
                }
            }

            // Both states share one slot (sized to the wider one) so the target never shifts
            // sideways when it snaps between joined and split.
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.graphicsLayer { alpha = if (joined(2)) 1f else 0f }) {
                IntactFragment("👩‍💻", isEmoji = true, tokens = tokens)
                }
                Box(Modifier.graphicsLayer { alpha = if (joined(2)) 0f else 1f }) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy((4f + recoil(2).coerceAtLeast(0f)).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SplitFragment("👩", isEmoji = true, tokens = tokens)
                    CompositionLocalProvider(LocalEffectiveBackgroundColor provides SmoothPalette.BananaCream) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(SmoothPalette.BananaCream)
                                .border(1.5.dp, SmoothPalette.StrawberryRed, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                        ) {
                            BasicText(
                                text = "ZWJ",
                                maxLines = 1,
                                softWrap = false,
                                style = SmoothFonts.monoStyle(20f, FontWeight.Bold, SmoothPalette.OliveInk),
                            )
                        }
                    }
                    SplitFragment("💻", isEmoji = true, tokens = tokens)
                }
                }
            }
        }
    }
}

@Composable
private fun IntactFragment(
    text: String,
    tokens: SmoothCanvasTokens,
    isEmoji: Boolean = false,
) {
    Box(
        modifier = Modifier
            .border(1.dp, tokens.hairline, RoundedCornerShape(6.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        BasicText(
            text = text,
            style = if (isEmoji) {
                SmoothFonts.emojiStyle(38f, tokens.ink)
            } else {
                SmoothFonts.editorialStyle(42f, FontWeight.Medium, italic = false, color = tokens.ink)
            },
        )
    }
}

@Composable
private fun SplitFragment(
    text: String,
    tokens: SmoothCanvasTokens,
    isEmoji: Boolean = false,
) {
    Box(
        modifier = Modifier
            .border(1.5.dp, SmoothPalette.StrawberryRed, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        BasicText(
            text = text,
            style = if (isEmoji) {
                SmoothFonts.emojiStyle(38f, tokens.ink)
            } else {
                SmoothFonts.editorialStyle(42f, FontWeight.Medium, italic = false, color = tokens.ink)
            },
        )
    }
}

@Composable
private fun ArabicHebrewShatterView(
    shatterProgress: Float,
    tokens: SmoothCanvasTokens,
) {
    val p = shatterProgress.coerceIn(0f, 1f)
    val ghostShiftFrac = smoothstep(0f, 0.35f, p)
    val cellsReveal = smoothstep(0.12f, 0.45f, p)
    val shatterT = ((p - 0.12f) / 0.88f).coerceIn(0f, 1f)
    val recoil = if (shatterT <= 0f) 0f else 1f - exp(-5.5f * shatterT) * cos(shatterT * 2.5f * PI.toFloat())
    val logicalCells = listOf("س", "لا", "م", "ש", "לו", "ם")
    val offsets = listOf(-28f, -15f, -4f, 6f, 17f, 30f)
    val rotations = listOf(-4.8f, 3.4f, -3.0f, 4.3f, -3.8f, 2.7f)

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = "سلام שלום",
            // Fade by mixing the colour towards the background instead of using alpha: an offscreen
            // alpha layer clips the meem's descender to the line box, and per-draw alpha darkens
            // where the joined Arabic glyphs overlap.
            modifier = Modifier.offset(y = (-68f * ghostShiftFrac).dp),
            style = SmoothFonts.googleSansStyle(
                52f,
                FontWeight.Bold,
                color = lerp(tokens.ink, tokens.background, 0.72f * ghostShiftFrac),
            ),
        )
        if (cellsReveal > 0.01f) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(y = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                logicalCells.forEachIndexed { idx, frag ->
                    val dx = (offsets[idx] * (recoil - 1f) * 2.4f + offsets[idx] * 0.2f * recoil).roundToInt()
                    val rot = rotations[idx] * recoil
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(dx, 0) }
                            // Fade each rotated cell in its own layer: fading the whole row would composite it
                            // offscreen at the row's bounds and clip the rotated corners while it fades.
                            .graphicsLayer {
                                rotationZ = rot
                                alpha = cellsReveal
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            }
                            .border(2.dp, SmoothPalette.StrawberryRed, RoundedCornerShape(6.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        BasicText(
                            text = frag,
                            style = SmoothFonts.googleSansStyle(40f, FontWeight.Bold, color = tokens.ink),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Atomic animated `ColorProducer` text sample (decoupled from its hairline divider,
 * `smooth.rollingCounter`, and native `s20:damageParticles`).
 */
internal fun SpecimenBuilder.registerColorProducerSampleSpecimen() {
    val hasBoldSpan = boolean(name = "hasBoldSpan", default = false, label = "Has Bold Span")
    // Animated stand-in for hasBoldSpan: 0 is plain, 1 is the bold highlighted span.
    val bold = float(name = "bold", default = 0f, range = 0f..1f, step = 0.05f, label = "Bold Span")
    val time = loop(name = "time", label = "ColorProducer Loop", periodMs = 5_000L)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val elapsedMs = effectiveLoopMillis(time, stillSnapshotMs = 2_400L)
        val rawBold = maxOf(bold().coerceIn(0f, 1f), if (hasBoldSpan()) 1f else 0f)
        val snap = reducedMotion || purpose == RenderPurpose.Still
        // Reduced motion and stills jump straight to where the change is heading.
        val boldProgress = if (snap && rawBold > 0f) 1f else rawBold
        val boldActive = boldProgress >= 1f
        val colorPhase = if (reducedMotion || purpose == RenderPurpose.Still) {
            0.75f
        } else {
            0.5f + 0.5f * sin((elapsedMs / 5_000f) * 2f * PI.toFloat())
        }
        // Pulse towards the deck's slate secondary highlight: red is reserved for "broken".
        val pulseColor = if (tokens.isDark) Color(0xFF5B7BA6) else Color(0xFF3D5A80)
        val textColor = lerp(tokens.ink, pulseColor, colorPhase)

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
                contentAlignment = Alignment.CenterStart,
            ) {
                val sample = buildAnnotatedString {
                    withStyle(SpanStyle(color = textColor, fontWeight = FontWeight.Normal)) {
                        append("Hello ")
                    }
                    if (boldActive) {
                        withStyle(
                            SpanStyle(
                                color = SmoothPalette.OliveInk,
                                background = SmoothPalette.BananaCream,
                                fontWeight = FontWeight.Black,
                            ),
                        ) {
                            append("world")
                        }
                    } else {
                        withStyle(SpanStyle(color = textColor, fontWeight = FontWeight.Normal)) {
                            append("world")
                        }
                    }
                }
                if (boldProgress > 0f && !boldActive) {
                    // The highlight wipes in first, then the weight ramps up to Black.
                    WeightRampText(
                        prefix = "Hello ",
                        word = "world",
                        style = remember { SmoothFonts.displayStyle(48f, FontWeight.Normal, SmoothPalette.OliveInk) },
                        prefixColor = textColor,
                        wordColor = SmoothPalette.OliveInk,
                        highlight = SmoothPalette.BananaCream,
                        weight = easeInOutCubic(((boldProgress - 0.3f) / 0.7f).coerceIn(0f, 1f)),
                        wipe = easeOutCubic((boldProgress / 0.4f).coerceIn(0f, 1f)),
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    BasicText(
                        text = sample,
                        style = SmoothFonts.displayStyle(48f, FontWeight.Normal, textColor),
                    )
                }
            }
        }
    }
}

/**
 * Atomic, reusable place-value rolling digit counter driven by a native beat track (`roll`) so
 * counters roll cleanly once on trigger instead of repeating on an ambient loop.
 */
internal fun SpecimenBuilder.registerRollingCounterSpecimen() {
    val text = string(name = "text", default = "1 layout", label = "Value Text")
    val fromText = string(name = "fromText", default = "", label = "Start Text")
    val sizeSp = float(name = "sizeSp", default = 20f, range = 12f..72f, step = 1f, label = "Font Size (sp)")
    val tone = choice(
        name = "tone",
        default = "ink",
        choices = listOf("ink", "muted", "danger"),
        label = "Color Tone",
    )
    val align = choice(
        name = "align",
        default = "start",
        choices = listOf("start", "center", "end"),
        label = "Alignment",
    )
    val countUp = boolean(name = "countUp", default = false, label = "Count Up (all digits move)")
    val roll = track(name = "roll", beat = 0, durationMs = 1_200)

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val valueText = text()
        val startText = fromText().takeIf { it.isNotEmpty() }
        val isStatic = startText != null && startText == valueText
        val progress = when {
            isStatic || reducedMotion || purpose == RenderPurpose.Still -> 1f
            else -> roll().coerceIn(0f, 1f)
        }
        val color = when (tone()) {
            "danger" -> SmoothPalette.StrawberryRed
            "muted" -> tokens.muted
            else -> tokens.ink
        }
        val contentAlignment = when (align()) {
            "center" -> Alignment.Center
            "end" -> Alignment.CenterEnd
            else -> Alignment.CenterStart
        }

        ProvideSurfaceBackground(surfaceBg) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier()),
                contentAlignment = contentAlignment,
            ) {
                RollingMetricCounter(
                    text = valueText,
                    fromText = startText,
                    progress = progress,
                    style = SmoothFonts.monoStyle(sizeSp = sizeSp(), weight = FontWeight.Bold, color = color),
                    reducedMotion = reducedMotion,
                    countUp = countUp(),
                )
            }
        }
    }
}
