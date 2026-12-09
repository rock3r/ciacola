package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionKeyframeSpec
import kotlin.math.floor
import kotlin.math.pow

/**
 * The text emphasis pack ([EmphasisPresetDeclarations]): emphasis effects built from the existing
 * per-piece motion channels. [MotionPresets] resolves and evaluates them like any other preset.
 *
 * Every channel is a keyframe list that starts and ends on the channel's rest value, so progress 0
 * and 1 always draw the text exactly as it rests. The `stagger` argument becomes
 * [MotionPresets.ResolvedMotion.sweep]: piece `i` of `n` starts `stagger * i / (n - 1)` of the way
 * into the build and plays over the remaining `1 - stagger` ([sweptProgress]).
 *
 * `sheen` is not a channel preset: it plays the Content-tier `shimmer` shader as an emphasis.
 */
object EmphasisPresets {

    private val OUT_QUAD: Curve = Curve.Bezier(0.25, 0.46, 0.45, 0.94)
    private val IN_QUAD: Curve = Curve.Bezier(0.55, 0.085, 0.68, 0.53)
    private val OUT_CUBIC: Curve = Curve.Bezier(0.33, 1.0, 0.68, 1.0)
    private val IN_OUT_CUBIC: Curve = Curve.Bezier(0.65, 0.0, 0.35, 1.0)
    private val IN_OUT_SINE: Curve = Curve.Bezier(0.37, 0.0, 0.63, 1.0)
    private val OUT_EXPO: Curve = Curve.Bezier(0.16, 1.0, 0.3, 1.0)

    /** How much lower each further `bounce` hop is than the one before. */
    private const val HOP_DECAY: Double = 0.45

    /** How far `wordPop` dips below rest, as a share of its swell, before it settles. */
    private const val POP_SETTLE: Double = 0.12

    /** Saturation and brightness of the `rainbow` hues. */
    private const val RAINBOW_SATURATION: Float = 0.75f

    /**
     * `rainbow` tint settings: [strength] at the plateau, [spread] hue turns across the pieces and
     * [speed] hue turns over the build.
     */
    @Immutable
    data class HueCycle(val strength: Float, val spread: Float, val speed: Float)

    /** `true` for the channel presets of the pack (not `sheen`). */
    fun isPreset(effectId: String): Boolean = effectId in EmphasisPresetDeclarations.ids

    /** Builds the channel set for [effectId] from [args], or `null` when it is not in the pack. */
    fun resolve(effectId: String, kind: EffectBuildKind, args: EffectArgs): MotionPresets.ResolvedMotion? {
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        var tint: Color? = null
        var hue: HueCycle? = null
        when (effectId) {
            EmphasisPresetDeclarations.BOUNCE -> {
                val height = args.float("height", 0.3f).toDouble()
                if (height != 0.0) channels[MotionChannelNames.OFFSET_Y] = MotionChannelSpec(keyframes = hops(height, args.int("hops", 1)))
            }
            EmphasisPresetDeclarations.WORD_POP -> {
                val amount = args.float("amount", 0.18f).toDouble()
                if (amount != 0.0) {
                    channels[MotionChannelNames.SCALE] = MotionChannelSpec(
                        keyframes = listOf(
                            MotionKeyframeSpec(at = 0.0, value = 1.0),
                            MotionKeyframeSpec(at = 0.35, value = 1.0 + amount, curve = OUT_CUBIC),
                            MotionKeyframeSpec(at = 0.7, value = 1.0 - amount * POP_SETTLE, curve = IN_OUT_CUBIC),
                            MotionKeyframeSpec(at = 1.0, value = 1.0, curve = IN_OUT_SINE),
                        ),
                    )
                }
            }
            EmphasisPresetDeclarations.SWING -> {
                val angle = args.float("angle", 10f).toDouble()
                if (angle != 0.0) channels[MotionChannelNames.ROTATION] = MotionChannelSpec(keyframes = swings(angle, args.int("swings", 2)))
            }
            EmphasisPresetDeclarations.BLUR_FOCUS -> {
                val radius = args.float("radius", 0.06f).toDouble().coerceAtLeast(0.0)
                if (radius > 0.0) channels[MotionChannelNames.BLUR] = MotionChannelSpec(keyframes = blurAndSnap(radius, 0.0))
                val dim = args.float("dim", 0.8f).toDouble().coerceIn(0.0, 1.0)
                if (dim < 1.0) channels[MotionChannelNames.OPACITY] = MotionChannelSpec(keyframes = blurAndSnap(dim, 1.0))
            }
            EmphasisPresetDeclarations.WEIGHT_PULSE -> {
                val amount = args.float("amount", 250f).toDouble()
                if (amount != 0.0) {
                    val axis = args.string("axis", AxisEffects.DEFAULT_AXIS).trim()
                        .takeIf { MotionChannelNames.axisTagOrNull(MotionChannelNames.axis(it)) != null } ?: AxisEffects.DEFAULT_AXIS
                    channels[MotionChannelNames.axis(axis)] = MotionChannelSpec(keyframes = swellAndSettle(amount, 0.4))
                }
            }
            EmphasisPresetDeclarations.COLOR_SWEEP -> {
                val strength = args.float("strength", 1f).toDouble().coerceIn(0.0, 1.0)
                if (strength > 0.0) channels[MotionChannelNames.TINT] = MotionChannelSpec(keyframes = swellAndSettle(strength, 0.3))
                tint = args.color("color", EmphasisPresetDeclarations.COLOR_SWEEP_FALLBACK)
            }
            EmphasisPresetDeclarations.RAINBOW -> {
                val strength = args.float("strength", 0.85f).coerceIn(0f, 1f)
                if (strength > 0f) {
                    channels[MotionChannelNames.TINT] = MotionChannelSpec(
                        keyframes = listOf(
                            MotionKeyframeSpec(at = 0.0, value = 0.0),
                            MotionKeyframeSpec(at = 0.2, value = strength.toDouble(), curve = IN_OUT_SINE),
                            MotionKeyframeSpec(at = 0.8, value = strength.toDouble()),
                            MotionKeyframeSpec(at = 1.0, value = 0.0, curve = IN_OUT_SINE),
                        ),
                    )
                }
                hue = HueCycle(strength = strength, spread = args.float("spread", 1f), speed = args.float("speed", 1f))
            }
            else -> return null
        }
        val stagger = if (effectId == EmphasisPresetDeclarations.RAINBOW) 0f else args.float("stagger", defaultStagger(effectId))
        return MotionPresets.ResolvedMotion(
            effectId = effectId,
            kind = kind,
            channels = channels,
            revealPaddingEm = null,
            tint = tint,
            sweep = stagger.coerceIn(0f, EmphasisPresetDeclarations.MAX_STAGGER).takeIf { it > 0f },
            hue = hue,
        )
    }

    private fun defaultStagger(effectId: String): Float = when (effectId) {
        EmphasisPresetDeclarations.BOUNCE -> 0.5f
        EmphasisPresetDeclarations.WORD_POP -> 0.6f
        EmphasisPresetDeclarations.SWING -> 0.4f
        EmphasisPresetDeclarations.WEIGHT_PULSE -> 0.5f
        EmphasisPresetDeclarations.COLOR_SWEEP -> 0.6f
        else -> 0f
    }

    /**
     * Where a piece sits in reading order, `0` for the first and `1` for the last. A whole node (one
     * piece) sits at `0`.
     */
    fun piecePosition(piece: PieceContext): Float =
        if (piece.count > 1) (piece.index.toFloat() / (piece.count - 1)).coerceIn(0f, 1f) else 0f

    /**
     * The progress of the piece at [position] (`0..1`, see [piecePosition]) when the build is at
     * [progress] and the start travels [stagger] of the build across the pieces. Every piece is at
     * rest at build progress 0 and 1, whatever the stagger.
     */
    fun sweptProgress(progress: Float, position: Float, stagger: Float): Float {
        val s = stagger.coerceIn(0f, EmphasisPresetDeclarations.MAX_STAGGER)
        if (!(s > 0f)) return progress.coerceIn(0f, 1f)
        val start = s * position.coerceIn(0f, 1f)
        return ((progress - start) / (1f - s)).coerceIn(0f, 1f)
    }

    /** The `rainbow` colour of the piece at [position] when the build is at [progress]. */
    fun hueAt(cycle: HueCycle, progress: Float, position: Float): Color {
        val turns = position * cycle.spread + progress * cycle.speed
        val hue = (turns - floor(turns)) * 360f
        return Color.hsv(hue.coerceIn(0f, 359.999f), RAINBOW_SATURATION, 1f)
    }

    /** `bounce` lift: [count] hops up from rest and back, each [HOP_DECAY] as high as the one before. */
    private fun hops(height: Double, count: Int): List<MotionKeyframeSpec> {
        val n = count.coerceIn(1, 4)
        val keys = ArrayList<MotionKeyframeSpec>(2 * n + 1)
        keys += MotionKeyframeSpec(at = 0.0, value = 0.0)
        for (k in 0 until n) {
            val top = height * HOP_DECAY.pow(k)
            // Positive height lifts the piece, which is negative y.
            keys += MotionKeyframeSpec(at = (k + 0.5) / n, value = -top, curve = OUT_QUAD)
            keys += MotionKeyframeSpec(at = (k + 1.0) / n, value = 0.0, curve = IN_QUAD)
        }
        return keys
    }

    /** `swing` tilt: alternating sides, each smaller than the last, [count] full swings, ending upright. */
    private fun swings(angle: Double, count: Int): List<MotionKeyframeSpec> {
        val segments = 2 * count.coerceIn(1, 6)
        val keys = ArrayList<MotionKeyframeSpec>(segments + 1)
        keys += MotionKeyframeSpec(at = 0.0, value = 0.0)
        for (j in 1 until segments) {
            val decay = 1.0 - (j - 1).toDouble() / (segments - 1)
            val side = if (j % 2 == 1) 1.0 else -1.0
            keys += MotionKeyframeSpec(at = j.toDouble() / segments, value = angle * side * decay, curve = IN_OUT_SINE)
        }
        keys += MotionKeyframeSpec(at = 1.0, value = 0.0, curve = IN_OUT_SINE)
        return keys
    }

    /** From [rest] to [peak] by [peakAt], then eased back to [rest] by the end. */
    private fun swellAndSettle(peak: Double, peakAt: Double, rest: Double = 0.0): List<MotionKeyframeSpec> = listOf(
        MotionKeyframeSpec(at = 0.0, value = rest),
        MotionKeyframeSpec(at = peakAt, value = peak, curve = OUT_CUBIC),
        MotionKeyframeSpec(at = 1.0, value = rest, curve = IN_OUT_CUBIC),
    )

    /** `blurFocus`: eases to [peak], holds it a moment, then snaps back to [rest]. */
    private fun blurAndSnap(peak: Double, rest: Double): List<MotionKeyframeSpec> = listOf(
        MotionKeyframeSpec(at = 0.0, value = rest),
        MotionKeyframeSpec(at = 0.45, value = peak, curve = IN_OUT_CUBIC),
        MotionKeyframeSpec(at = 0.6, value = peak),
        MotionKeyframeSpec(at = 1.0, value = rest, curve = OUT_EXPO),
    )

    private val allNodes: Set<EffectNodeKind> = EffectNodeKind.entries.toSet()
    private val emphasisOnly: Set<EffectBuildKind> = setOf(EffectBuildKind.Emphasis)

    private fun stagger() = EffectParamSpec("stagger", EffectParamType.Float, minValue = 0f, maxValue = EmphasisPresetDeclarations.MAX_STAGGER)

    private fun channels() = EffectParamSpec(MotionPresets.CHANNELS_ARG, EffectParamType.Channels)

    /** The pack's declarations for [BuildEffects], `sheen` included. */
    val effectDeclarations: List<EffectDeclaration> = listOf(
        EffectDeclaration(
            id = EmphasisPresetDeclarations.BOUNCE,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("height", EffectParamType.Float, minValue = 0f, maxValue = 3f),
                EffectParamSpec("hops", EffectParamType.Int, minValue = 1f, maxValue = 4f),
                stagger(),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.WORD_POP,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(EffectParamSpec("amount", EffectParamType.Float, minValue = 0f, maxValue = 2f), stagger(), channels()),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.SWING,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("angle", EffectParamType.Float, minValue = 0f, maxValue = 90f),
                EffectParamSpec("swings", EffectParamType.Int, minValue = 1f, maxValue = 6f),
                stagger(),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.BLUR_FOCUS,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("radius", EffectParamType.Float, minValue = 0f, maxValue = 1f),
                EffectParamSpec("dim", EffectParamType.Float, minValue = 0f, maxValue = 1f),
                stagger(),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.WEIGHT_PULSE,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = setOf(EffectNodeKind.Text),
            params = listOf(
                EffectParamSpec("axis", EffectParamType.String),
                EffectParamSpec("amount", EffectParamType.Float, minValue = -1000f, maxValue = 1000f),
                stagger(),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.COLOR_SWEEP,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("color", EffectParamType.Color),
                EffectParamSpec("strength", EffectParamType.Float, minValue = 0f, maxValue = 1f),
                stagger(),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.RAINBOW,
            tier = EffectTier.Layer,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("strength", EffectParamType.Float, minValue = 0f, maxValue = 1f),
                EffectParamSpec("spread", EffectParamType.Float, minValue = 0f, maxValue = 4f),
                EffectParamSpec("speed", EffectParamType.Float, minValue = 0f, maxValue = 10f),
                channels(),
            ),
        ),
        EffectDeclaration(
            id = EmphasisPresetDeclarations.SHEEN,
            tier = EffectTier.Content,
            supportedKinds = emphasisOnly,
            supportedNodeKinds = allNodes,
            params = listOf(
                EffectParamSpec("direction", EffectParamType.Direction8),
                EffectParamSpec("highlightColor", EffectParamType.Color),
                EffectParamSpec("intensity", EffectParamType.Float, minValue = 0f, maxValue = 3f),
            ),
        ),
    )
}
