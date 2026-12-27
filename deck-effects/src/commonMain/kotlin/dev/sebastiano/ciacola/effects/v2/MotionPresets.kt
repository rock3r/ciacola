package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.MotionChannelMath
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionKeyframeSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.MotionWaveSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.WaveShape
import kotlin.math.abs
import kotlin.math.round

/**
 * Motion presets: typographic build effects evaluated from per-piece motion channels.
 *
 * Each preset turns its declared arguments into a default set of [MotionChannelSpec]s (see
 * [resolve]); a build's `channels` map is then layered over those defaults field by field, so an
 * author can change one curve, window, amplitude or keyframe list without restating the rest.
 * [evaluate] runs per piece and per frame on the resolved result, so callers resolve once per frame
 * and evaluate many pieces.
 *
 * Units: lengths are in em of the piece's font size, rotation in degrees.
 */
object MotionPresets {
    /** [EffectArgs] key carrying a build's `channels` overrides (`Map<String, MotionChannelSpec>`). */
    const val CHANNELS_ARG: String = "channels"

    private val OUT_EXPO: Curve = Curve.Bezier(0.16, 1.0, 0.3, 1.0)
    private val IN_EXPO: Curve = Curve.Bezier(0.7, 0.0, 0.84, 0.0)
    private val OUT_QUINT: Curve = Curve.Bezier(0.22, 1.0, 0.36, 1.0)
    private val IN_QUINT: Curve = Curve.Bezier(0.64, 0.0, 0.78, 0.0)
    private val IN_OUT_CUBIC: Curve = Curve.Bezier(0.65, 0.0, 0.35, 1.0)
    private const val DEFAULT_PERSPECTIVE_EM: Float = 6f

    /** Fade share that settles `pulse` and `colorPulse` swells that would not end at rest by themselves. */
    private const val SWELL_SETTLE: Double = 0.15

    /** Facing value below which a piece turning away from the viewer has fully faded. */
    private const val BACK_FACE_FADE: Float = 0.12f

    /** Extra masked travel past the mask, in em, for ink that overhangs the piece's box. */
    private const val MASK_CLEAR_MARGIN_EM: Float = 0.25f

    fun isPreset(effectId: String): Boolean = effectId in MotionPresetDeclarations.ids

    /**
     * Resolved channel set for one build, independent of which piece is drawn.
     *
     * [focusSweep] is set for `focusPull` used as an emphasis: blur and opacity then follow a
     * focal point travelling across the text, unless `channels` overrides them.
     *
     * [revealAlongX] and [revealAlongY] say which axes the reveal mask's tight [revealPaddingEm]
     * edges sit on, i.e. the axes the piece moves along. The other axis gets a generous 1 em.
     */
    @Immutable
    data class ResolvedMotion(
        val effectId: String,
        val kind: EffectBuildKind,
        val channels: Map<String, MotionChannelSpec>,
        val revealPaddingEm: Float?,
        val focusSweep: FocusSweep? = null,
        val revealAlongX: Boolean = false,
        val revealAlongY: Boolean = true,
        val scramble: ScrambleStyle? = null,
        /** Camera distance for the 3D channels, in em of the piece's font size. */
        val perspectiveEm: Float = DEFAULT_PERSPECTIVE_EM,
        /** How far behind each piece its 3D rotations pivot, in em: 0 flips in place, more rolls a drum. */
        val depthEm: Float = 0f,
        /** Ripple shape for the `distort` channel; channel overrides on other presets use [LiquidStyle.Default]. */
        val liquid: LiquidStyle? = null,
        /** Colour the `tint` channel pulls towards; channel overrides on other presets use [DEFAULT_TINT]. */
        val tint: Color? = null,
        /** Glyph paint of `outlineDraw` and `auroraFill` (see [TextGlyphPresets]). */
        val glyph: TextGlyphPresets.Style? = null,
        /**
         * Share of the build the pieces' starts travel across, first piece to last, for the emphasis
         * pack ([EmphasisPresets.sweptProgress]); `null` plays every piece on the build's own progress.
         */
        val sweep: Float? = null,
        /** Per-piece `tint` colour cycle of `rainbow`, which then replaces [tint]. */
        val hue: EmphasisPresets.HueCycle? = null,
    )

    /** `tint` colour when a build sets none and no theme accent was supplied. */
    val DEFAULT_TINT: Color = Color(0xFFFF9F0A)

    /** Ripple wavelength ([scaleEm], in em), [flow] (cycles over the build) and [seed] for `distort`. */
    @Immutable
    data class LiquidStyle(val scaleEm: Float, val flow: Float, val seed: Int) {
        companion object {
            val Default: LiquidStyle = LiquidStyle(scaleEm = 0.9f, flow = 1.5f, seed = 1)
        }
    }

    /**
     * How a `scramble` channel draws its substitutes: glyphs from [characters], swapped [swaps]
     * times across the piece's progress and drawn at [dim] opacity. Builds that animate `scramble`
     * without one (a `channels` override on another preset) use [Default].
     */
    @Immutable
    data class ScrambleStyle(
        val characters: String,
        val swaps: Float,
        val dim: Float,
        val seed: Int,
        val fonts: List<String> = emptyList(),
    ) {
        companion object {
            val Default: ScrambleStyle = ScrambleStyle(
                characters = MotionPresetDeclarations.SCRAMBLE_CHARSETS.getValue("glyphs"),
                swaps = 14f,
                dim = 0.55f,
                seed = 1,
            )
        }
    }

    @Immutable
    data class FocusSweep(
        val radiusEm: Float,
        val restOpacity: Float,
        val focusFrom: Float,
        val focusTo: Float,
        val focusWidthEm: Float,
        val settle: Boolean,
    )

    /** Builds the channel set for [effectId] from [args], or `null` when it is not a preset. */
    fun resolve(effectId: String, kind: EffectBuildKind, args: EffectArgs): ResolvedMotion? {
        val base = when (effectId) {
            MotionPresetDeclarations.RISE -> resolveRise(kind, args)
            MotionPresetDeclarations.FOCUS_PULL -> resolveFocusPull(kind, args)
            MotionPresetDeclarations.WAVE -> resolveWave(effectId, kind, args)
            MotionPresetDeclarations.TRACKING_BREATHE -> resolveTrackingBreathe(kind, args)
            MotionPresetDeclarations.AXIS_WAVE -> resolveAxisWave(kind, args)
            MotionPresetDeclarations.AXIS_RISE -> resolveAxisRise(kind, args)
            MotionPresetDeclarations.SCRAMBLE -> resolveScramble(kind, args)
            MotionPresetDeclarations.FONT_CYCLE -> resolveFontCycle(kind, args)
            MotionPresetDeclarations.DRUM -> resolveDrum(kind, args)
            MotionPresetDeclarations.FLIP -> resolveFlip(kind, args)
            MotionPresetDeclarations.LIQUID -> resolveLiquid(kind, args)
            MotionPresetDeclarations.PULSE -> resolvePulse(kind, args)
            MotionPresetDeclarations.SPIN -> resolveSpin(kind, args)
            MotionPresetDeclarations.SHAKE -> resolveShake(kind, args)
            MotionPresetDeclarations.COLOR_PULSE -> resolveColorPulse(kind, args)
            TextGlyphPresetDeclarations.OUTLINE_DRAW -> TextGlyphPresets.resolveOutlineDraw(kind, args)
            TextGlyphPresetDeclarations.AURORA_FILL -> TextGlyphPresets.resolveAuroraFill(kind, args)
            TextGlyphPresetDeclarations.HAIRLINE_BUILD ->
                resolveRise(kind, TextGlyphPresets.hairlineRiseArgs(args)).copy(effectId = TextGlyphPresetDeclarations.HAIRLINE_BUILD)
            else -> EmphasisPresets.resolve(effectId, kind, args) ?: return null
        }
        val overrides = channelOverrides(args)
        if (overrides.isEmpty()) return base
        val merged = LinkedHashMap(base.channels)
        for ((name, spec) in overrides) {
            merged[name] = spec.mergedOver(base.channels[name])
        }
        // An explicit opacity or blur override takes over from the procedural focus sweep.
        val sweep = base.focusSweep?.takeIf {
            MotionChannelNames.BLUR !in overrides && MotionChannelNames.OPACITY !in overrides
        }
        return base.copy(channels = merged, focusSweep = sweep)
    }

    /**
     * Evaluates [resolved] for one piece at raw build [progress] (`0..1`).
     *
     * [curve], when set, remaps the piece's progress before the channels apply their own curves.
     */
    fun evaluate(
        resolved: ResolvedMotion,
        progress: Float,
        context: EffectEvalContext,
        curve: CurveV2? = null,
    ): LayerState {
        val raw = progress.coerceIn(0f, 1f)
        if (context.reducedMotion) {
            return LayerEffects.evaluateDissolve(resolved.kind, raw, null)
        }
        val shaped = curve?.sample(raw)?.coerceIn(0f, 1f) ?: raw
        val piece = context.piece
        // The emphasis pack staggers its pieces itself, so it also works on whole text drawn by character.
        val p = resolved.sweep?.let { EmphasisPresets.sweptProgress(shaped, EmphasisPresets.piecePosition(piece), it) } ?: shaped
        val em = emPx(context)

        fun value(name: String): Double {
            val spec = resolved.channels[name] ?: return MotionChannelNames.restValue(name)
            return MotionChannelMath.evaluate(
                spec = spec,
                progress = p,
                pieceIndex = piece.index,
                restValue = MotionChannelNames.restValue(name),
                lineIndex = piece.line,
            )
        }

        var opacity = value(MotionChannelNames.OPACITY).toFloat()
        val glyph = resolved.glyph
        if (glyph != null) opacity *= TextGlyphPresets.wholeNodeAlpha(glyph, resolved.kind, p, context)
        var blurEm = value(MotionChannelNames.BLUR).toFloat()
        resolved.focusSweep?.let { sweep ->
            val weight = focusWeight(sweep, p, context, em)
            blurEm += sweep.radiusEm * weight
            opacity *= 1f - (1f - sweep.restOpacity) * weight
        }
        val tracking = value(MotionChannelNames.TRACKING).toFloat()
        val trackingSlots = piece.indexInLine - (piece.lineLength - 1) / 2f
        val scale = value(MotionChannelNames.SCALE).toFloat()

        val clip = resolved.revealPaddingEm?.let { padEm ->
            val finished = when (resolved.kind) {
                EffectBuildKind.Enter -> raw >= 1f
                EffectBuildKind.Exit -> raw <= 0f
                EffectBuildKind.Emphasis -> false
            }
            if (finished) {
                EffectClip.None
            } else {
                // The tight edge sits across the movement; the generous 1 em on the other axis
                // keeps italic overhangs, accents and neighbours' kerning intact.
                val pad = padEm * em
                val padX = if (resolved.revealAlongX) pad else em
                val padY = if (resolved.revealAlongY) pad else em
                EffectClip.RestBounds(padLeft = padX, padTop = padY, padRight = padX, padBottom = padY)
            }
        } ?: EffectClip.None

        val perspective = perspective3D(resolved, context, em, ::value)
        // A piece turning away from the viewer fades out instead of showing its mirrored back.
        val reach = maskClearingReach(resolved, clip, context, em)
        val offsetX = value(MotionChannelNames.OFFSET_X).toFloat() * reach
        val translationX = piece.trackingRunPx?.let { offsetX * em + tracking * it } ?: ((offsetX + tracking * trackingSlots) * em)
        val translationY = value(MotionChannelNames.OFFSET_Y).toFloat() * reach * em
        if (perspective != null) {
            // Pieces carry their translation through the 3D placement; a whole node's graphics layer
            // applies it flat on top, so its camera view ignores it.
            val placed = piece.textBounds != null
            val facing = perspective.facing(if (placed) translationX else 0f, if (placed) translationY else 0f)
            opacity *= smoothstep(facing / BACK_FACE_FADE)
        }

        return LayerState(
            alpha = opacity.coerceIn(0f, 1f),
            translationX = translationX,
            translationY = translationY,
            scaleX = scale * value(MotionChannelNames.SCALE_X).toFloat(),
            scaleY = scale * value(MotionChannelNames.SCALE_Y).toFloat(),
            rotationZ = value(MotionChannelNames.ROTATION).toFloat(),
            blurRadiusPx = (blurEm * em).coerceAtLeast(0f),
            clip = clip,
            axisOffsets = axisOffsets(resolved, ::value),
            scramble = glyphScramble(resolved, p, piece.index, ::value),
            perspective = perspective,
            distortion = liquidDistortion(resolved, p, em, ::value),
            colorMatrix = tintMatrix(resolved, ::value, resolved.hue?.let { EmphasisPresets.hueAt(it, p, EmphasisPresets.piecePosition(piece)) }),
            glyphPaint = glyph?.let { TextGlyphPresets.evaluate(it, resolved.kind, p, em, context, curve as? CurveV2.Repeat, raw) },
        )
    }

    /** Colour matrix for the `tint` channel, or `null` while it is at rest. */
    private fun tintMatrix(resolved: ResolvedMotion, value: (String) -> Double, pieceTint: Color? = null): FloatArray? {
        if (MotionChannelNames.TINT !in resolved.channels) return null
        val amount = value(MotionChannelNames.TINT).toFloat()
        if (!(amount > 0.001f) || !amount.isFinite()) return null
        return tintColorMatrix(pieceTint ?: resolved.tint ?: DEFAULT_TINT, amount.coerceAtMost(1f))
    }

    /** 4×5 matrix that moves RGB [amount] of the way towards [color], leaving alpha unchanged. */
    fun tintColorMatrix(color: Color, amount: Float): FloatArray {
        val keep = 1f - amount
        return floatArrayOf(
            keep, 0f, 0f, 0f, color.red * amount,
            0f, keep, 0f, 0f, color.green * amount,
            0f, 0f, keep, 0f, color.blue * amount,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** Ripple from the `distort` channel, or `null` while it is at rest. */
    private fun liquidDistortion(resolved: ResolvedMotion, progress: Float, em: Float, value: (String) -> Double): LiquidDistortion? {
        if (MotionChannelNames.DISTORT !in resolved.channels) return null
        val amount = value(MotionChannelNames.DISTORT).toFloat() * em
        if (!(amount > 0.01f) || !amount.isFinite()) return null
        val style = resolved.liquid ?: LiquidStyle.Default
        return LiquidDistortion(
            amountPx = amount,
            wavelengthPx = (style.scaleEm * em).coerceAtLeast(1f),
            phase = progress * style.flow,
            seed = style.seed,
        )
    }

    /**
     * 3D placement from the `rotationX`, `rotationY` and `offsetZ` channels, or `null` while they
     * are all at rest. Pieces share the text box's centre as their vanishing point.
     */
    private fun perspective3D(
        resolved: ResolvedMotion,
        context: EffectEvalContext,
        em: Float,
        value: (String) -> Double,
    ): Perspective3D? {
        val rx = value(MotionChannelNames.ROTATION_X).toFloat()
        val ry = value(MotionChannelNames.ROTATION_Y).toFloat()
        val tz = value(MotionChannelNames.OFFSET_Z).toFloat() * em
        // Whole turns land back at rest, so the piece draws flat again.
        if (rx % 360f == 0f && ry % 360f == 0f && tz == 0f) return null
        if (!rx.isFinite() || !ry.isFinite() || !tz.isFinite()) return null
        val box = context.nodeBounds
        val text = context.piece.textBounds
        // The camera stays clear of the layer itself, even for a large whole-node layer.
        val distance = maxOf(resolved.perspectiveEm * em, box.maxDimension * 1.5f, 1f)
        return Perspective3D(
            rotationX = rx,
            rotationY = ry,
            translationZ = tz,
            depth = resolved.depthEm * em,
            distance = distance,
            originX = if (text != null) text.center.x - box.center.x else 0f,
            originY = if (text != null) text.center.y - box.center.y - context.piece.pivotShiftPx else 0f,
        )
    }

    private fun glyphScramble(
        resolved: ResolvedMotion,
        progress: Float,
        pieceIndex: Int,
        value: (String) -> Double,
    ): GlyphScramble? {
        val hasGlyphs = MotionChannelNames.SCRAMBLE in resolved.channels
        val hasFonts = MotionChannelNames.FONT_CYCLE in resolved.channels
        if (!hasGlyphs && !hasFonts) return null
        val style = resolved.scramble ?: ScrambleStyle.Default
        val fraction = if (hasGlyphs && style.characters.isNotEmpty()) value(MotionChannelNames.SCRAMBLE).toFloat() else 0f
        val fontFraction = if (hasFonts && style.fonts.isNotEmpty()) value(MotionChannelNames.FONT_CYCLE).toFloat() else 0f
        if (!(fraction > 0f) && !(fontFraction > 0f)) return null
        return GlyphScramble(
            fraction = fraction.coerceIn(0f, 1f),
            step = (progress * style.swaps).toInt(),
            seed = style.seed * 7919 + pieceIndex,
            characters = style.characters,
            dim = style.dim,
            fontFraction = fontFraction.coerceIn(0f, 1f),
            fonts = style.fonts,
        )
    }

    /** Non-zero `axis.<tag>` channel values, keyed by tag. */
    private fun axisOffsets(resolved: ResolvedMotion, value: (String) -> Double): Map<String, Float> {
        var out: LinkedHashMap<String, Float>? = null
        for (name in resolved.channels.keys) {
            val tag = MotionChannelNames.axisTagOrNull(name) ?: continue
            val v = value(name).toFloat()
            if (v == 0f || !v.isFinite()) continue
            if (out == null) out = LinkedHashMap()
            out[tag] = v
        }
        return out ?: emptyMap()
    }

    /** Convenience for single-shot callers: resolve then evaluate. */
    fun evaluateLayer(
        effectId: String,
        kind: EffectBuildKind,
        progress: Float,
        context: EffectEvalContext,
        args: EffectArgs,
        curve: CurveV2?,
    ): LayerState {
        val resolved = resolve(effectId, kind, args) ?: return LayerEffects.evaluateDissolve(kind, progress, curve)
        return evaluate(resolved, progress, context, curve)
    }

    /**
     * Left-to-right rank of each piece inside its line, for spatial channels such as tracking.
     * Pieces arrive in logical order, which runs right-to-left for RTL runs, so ranks come from
     * the pieces' horizontal centres instead. Ties keep logical order.
     */
    fun visualRanksInLine(lines: IntArray, centerX: FloatArray): IntArray {
        require(lines.size == centerX.size) { "lines and centerX must have the same size" }
        val order = lines.indices.sortedWith(compareBy<Int>({ lines[it] }, { centerX[it] }))
        val ranks = IntArray(lines.size)
        var previousLine = Int.MIN_VALUE
        var rank = 0
        for (i in order) {
            if (lines[i] != previousLine) {
                previousLine = lines[i]
                rank = 0
            }
            ranks[i] = rank++
        }
        return ranks
    }

    /**
     * How far each piece moves for one em of tracking when the pieces have several font [sizes], or `null`
     * when all have the same size. The gap between two pieces grows with the mean of their sizes, so a
     * large piece never moves over a small one. [ranks] are from [visualRanksInLine]. Each line stays centred.
     */
    fun trackingRunsInLine(lines: IntArray, ranks: IntArray, sizes: FloatArray): FloatArray? {
        if (sizes.isEmpty() || sizes.all { it == sizes[0] }) return null
        val order = lines.indices.sortedWith(compareBy<Int>({ lines[it] }, { ranks[it] }))
        val runs = FloatArray(lines.size)
        var start = 0
        for (k in order.indices) {
            val piece = order[k]
            if (lines[piece] != lines[order[start]]) start = k
            if (k > start) runs[piece] = runs[order[k - 1]] + (sizes[order[k - 1]] + sizes[piece]) / 2f
            if (k == order.lastIndex || lines[order[k + 1]] != lines[piece]) {
                val middle = runs[piece] / 2f
                for (i in start..k) runs[order[i]] -= middle
            }
        }
        return runs
    }

    // ── Presets ─────────────────────────────────────────────────────────────────────────────────

    private fun resolveRise(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val direction = args.direction8("direction", EffectDirection8.BottomToTop).unitVector()
        val distance = args.float("distance", 0.9f).toDouble()
        val reveal = args.boolean("reveal", true)
        val revealPadding = args.float("revealPadding", 0.12f)
        val fadeWindow = args.float("fadeWindow", 0.35f).toDouble().coerceIn(0.0, 1.0)
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        val dx = direction.x * distance
        val dy = direction.y * distance
        when (kind) {
            EffectBuildKind.Enter, EffectBuildKind.Emphasis -> {
                if (dx != 0.0) channels[MotionChannelNames.OFFSET_X] = MotionChannelSpec(from = -dx, to = 0.0, curve = OUT_EXPO)
                if (dy != 0.0) channels[MotionChannelNames.OFFSET_Y] = MotionChannelSpec(from = -dy, to = 0.0, curve = OUT_EXPO)
                if (fadeWindow > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(0.0, fadeWindow))
                }
            }
            EffectBuildKind.Exit -> {
                if (dx != 0.0) channels[MotionChannelNames.OFFSET_X] = MotionChannelSpec(from = 0.0, to = dx, curve = IN_EXPO)
                if (dy != 0.0) channels[MotionChannelNames.OFFSET_Y] = MotionChannelSpec(from = 0.0, to = dy, curve = IN_EXPO)
                if (fadeWindow > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(
                        from = 1.0,
                        to = 0.0,
                        window = listOf(1.0 - fadeWindow, 1.0),
                    )
                }
            }
        }
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.RISE,
            kind = kind,
            channels = channels,
            revealPaddingEm = if (reveal && kind != EffectBuildKind.Emphasis) revealPadding else null,
            revealAlongX = dx != 0.0,
            revealAlongY = dy != 0.0,
        )
    }

    private fun resolveFocusPull(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val radius = args.float("radius", 0.3f)
        val restOpacity = args.float("restOpacity", 0.45f).coerceIn(0f, 1f)
        val fromScale = args.float("fromScale", 1.06f).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        return when (kind) {
            EffectBuildKind.Enter -> {
                channels[MotionChannelNames.BLUR] = MotionChannelSpec(from = radius.toDouble(), to = 0.0, curve = OUT_QUINT)
                channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(0.0, 0.6))
                if (fromScale != 1.0) {
                    channels[MotionChannelNames.SCALE] = MotionChannelSpec(from = fromScale, to = 1.0, curve = OUT_QUINT)
                }
                ResolvedMotion(MotionPresetDeclarations.FOCUS_PULL, kind, channels, revealPaddingEm = null)
            }
            EffectBuildKind.Exit -> {
                channels[MotionChannelNames.BLUR] = MotionChannelSpec(from = 0.0, to = radius.toDouble(), curve = IN_QUINT)
                channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 1.0, to = 0.0, window = listOf(0.4, 1.0))
                if (fromScale != 1.0) {
                    channels[MotionChannelNames.SCALE] = MotionChannelSpec(from = 1.0, to = fromScale, curve = IN_QUINT)
                }
                ResolvedMotion(MotionPresetDeclarations.FOCUS_PULL, kind, channels, revealPaddingEm = null)
            }
            EffectBuildKind.Emphasis -> ResolvedMotion(
                effectId = MotionPresetDeclarations.FOCUS_PULL,
                kind = kind,
                channels = channels,
                revealPaddingEm = null,
                focusSweep = FocusSweep(
                    radiusEm = radius,
                    restOpacity = restOpacity,
                    focusFrom = args.float("focusFrom", 0f),
                    focusTo = args.float("focusTo", 1f),
                    focusWidthEm = args.float("focusWidth", 1.2f).coerceAtLeast(0.05f),
                    settle = args.boolean("settle", true),
                ),
            )
        }
    }

    private fun resolveWave(effectId: String, kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val shape = parseShape(args.string("shape", "sine"))
        val cycles = args.float("cycles", 2f).toDouble()
        val phasePerPiece = args.float("phasePerPiece", 0.08f).toDouble()
        val fade = args.float("fade", 0.15f).toDouble().coerceIn(0.0, 0.5)
        fun wave(amplitude: Double) = MotionWaveSpec(
            amplitude = amplitude,
            shape = shape,
            cycles = cycles,
            phasePerPiece = phasePerPiece,
            fade = fade,
        )
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        // Positive lift moves up the screen, which is negative y.
        val lift = args.float("amplitude", 0.18f).toDouble()
        if (lift != 0.0) channels[MotionChannelNames.OFFSET_Y] = MotionChannelSpec(wave = wave(-lift))
        val tilt = args.float("rotation", 0f).toDouble()
        if (tilt != 0.0) channels[MotionChannelNames.ROTATION] = MotionChannelSpec(wave = wave(tilt))
        val swell = args.float("scale", 0f).toDouble()
        if (swell != 0.0) channels[MotionChannelNames.SCALE] = MotionChannelSpec(wave = wave(swell))
        return ResolvedMotion(effectId, kind, channels, revealPaddingEm = null)
    }

    private fun resolveTrackingBreathe(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val amplitude = args.float("amplitude", 0.12f).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        if (amplitude != 0.0) {
            // 0.5 * (1 - cos): opens from rest to `amplitude` and closes again within each cycle.
            channels[MotionChannelNames.TRACKING] = MotionChannelSpec(
                wave = MotionWaveSpec(
                    amplitude = amplitude / 2.0,
                    offset = amplitude / 2.0,
                    shape = parseShape(args.string("shape", "sine")),
                    cycles = args.float("cycles", 1f).toDouble(),
                    phase = 0.25,
                    phasePerLine = args.float("phasePerLine", 0.15f).toDouble(),
                    fade = args.float("fade", 0.12f).toDouble().coerceIn(0.0, 0.5),
                ),
            )
        }
        return ResolvedMotion(MotionPresetDeclarations.TRACKING_BREATHE, kind, channels, revealPaddingEm = null)
    }

    private fun axisTag(args: EffectArgs): String =
        args.string("axis", "wght").takeIf { MotionChannelNames.axisTagOrNull(MotionChannelNames.axis(it)) != null } ?: "wght"

    private fun resolveAxisWave(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        val amplitude = args.float("amplitude", 200f).toDouble()
        val offset = args.float("offset", 0f).toDouble()
        if (amplitude != 0.0 || offset != 0.0) {
            channels[MotionChannelNames.axis(axisTag(args))] = MotionChannelSpec(
                wave = MotionWaveSpec(
                    amplitude = amplitude,
                    offset = offset,
                    shape = parseShape(args.string("shape", "sine")),
                    cycles = args.float("cycles", 2f).toDouble(),
                    phasePerPiece = args.float("phasePerPiece", 0.08f).toDouble(),
                    phasePerLine = args.float("phasePerLine", 0f).toDouble(),
                    fade = args.float("fade", 0.15f).toDouble().coerceIn(0.0, 0.5),
                ),
            )
        }
        return ResolvedMotion(MotionPresetDeclarations.AXIS_WAVE, kind, channels, revealPaddingEm = null)
    }

    /** `rise` with a variable-axis settle: the axis starts offset by `axisFrom` and eases to rest. */
    private fun resolveAxisRise(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val riseArgs = if (args.values.containsKey("distance")) args else EffectArgs(args.values + ("distance" to 0.5f))
        val rise = resolveRise(kind, riseArgs)
        val axisFrom = args.float("axisFrom", -300f).toDouble()
        val channels = LinkedHashMap(rise.channels)
        if (axisFrom != 0.0) {
            channels[MotionChannelNames.axis(axisTag(args))] = when (kind) {
                EffectBuildKind.Exit -> MotionChannelSpec(from = 0.0, to = axisFrom, curve = IN_QUINT)
                else -> MotionChannelSpec(from = axisFrom, to = 0.0, curve = OUT_QUINT)
            }
        }
        return rise.copy(effectId = MotionPresetDeclarations.AXIS_RISE, channels = channels)
    }

    /**
     * Decode reveal: pieces show cycling substitute glyphs that lock into the real text. Enter
     * fades in already scrambled and locks by `lockAt`; exit scrambles from `1 - lockAt` and fades
     * out at the end; emphasis scrambles quickly and decodes again over the rest of the build.
     */
    private fun resolveScramble(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val custom = args.string("characters", "")
        val characters = custom.filterNot { it.isWhitespace() || it.isSurrogate() }.ifEmpty {
            MotionPresetDeclarations.SCRAMBLE_CHARSETS[args.string("charset", "glyphs").trim()]
                ?: MotionPresetDeclarations.SCRAMBLE_CHARSETS.getValue("glyphs")
        }
        val style = ScrambleStyle(
            characters = characters,
            swaps = args.float("swaps", 14f).coerceIn(1f, 200f),
            dim = args.float("dim", 0.55f).coerceIn(0f, 1f),
            seed = args.int("seed", 1),
        )
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.SCRAMBLE,
            kind = kind,
            channels = lockInChannels(MotionChannelNames.SCRAMBLE, kind, args),
            revealPaddingEm = null,
            scramble = style,
        )
    }

    /**
     * Font cycling: pieces flick through the deck font families in `fonts` before settling on their
     * own, with the same enter, exit and emphasis timing as [resolveScramble].
     */
    private fun resolveFontCycle(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val fonts = args.string("fonts", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val style = ScrambleStyle(
            characters = "",
            swaps = args.float("swaps", 8f).coerceIn(1f, 200f),
            dim = 1f,
            seed = args.int("seed", 1),
            fonts = fonts,
        )
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.FONT_CYCLE,
            kind = kind,
            channels = lockInChannels(MotionChannelNames.FONT_CYCLE, kind, args),
            revealPaddingEm = null,
            scramble = style,
        )
    }

    /**
     * Default channels of the lock-in presets: [channel] runs 1 → 0 by `lockAt` on enter (after a
     * `fadeWindow` fade in), 0 → 1 from `1 - lockAt` on exit (fading out at the end), and peaks
     * early then settles by `lockAt` as an emphasis.
     */
    private fun lockInChannels(channel: String, kind: EffectBuildKind, args: EffectArgs): LinkedHashMap<String, MotionChannelSpec> {
        val lockAt = args.float("lockAt", 0.85f).toDouble().coerceIn(0.05, 1.0)
        val fade = args.float("fadeWindow", 0.1f).toDouble().coerceIn(0.0, 1.0)
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        when (kind) {
            EffectBuildKind.Enter -> {
                channels[channel] = MotionChannelSpec(from = 1.0, to = 0.0, window = listOf(0.0, lockAt))
                if (fade > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(0.0, fade))
                }
            }
            EffectBuildKind.Exit -> {
                channels[channel] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(1.0 - lockAt, 1.0))
                if (fade > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 1.0, to = 0.0, window = listOf(1.0 - fade, 1.0))
                }
            }
            EffectBuildKind.Emphasis -> {
                // Peaks over the first fifth, then locks in over the rest up to lockAt.
                val peak = (0.2 * lockAt).coerceAtMost(0.2)
                channels[channel] = MotionChannelSpec(
                    keyframes = listOf(
                        MotionKeyframeSpec(at = 0.0, value = 0.0),
                        MotionKeyframeSpec(at = peak, value = 1.0),
                        MotionKeyframeSpec(at = lockAt, value = 0.0),
                    ),
                )
            }
        }
        return channels
    }

    /**
     * Drum roll: pieces turn around a horizontal drum behind them, like the reels of a slot
     * machine. `up` rolls them up into place from below and away over the top; `down` reverses it.
     * As an emphasis they make `turns` full turns.
     */
    private fun resolveDrum(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val direction = args.direction8("direction", EffectDirection8.BottomToTop)
        val sign = if (direction.unitVector().y > 0f) -1.0 else 1.0
        val channels = turnChannels(MotionChannelNames.ROTATION_X, sign, kind, args)
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.DRUM,
            kind = kind,
            channels = channels,
            revealPaddingEm = null,
            perspectiveEm = args.float("perspective", DEFAULT_PERSPECTIVE_EM).coerceAtLeast(1f),
            depthEm = args.float("radius", 0.6f).coerceAtLeast(0f),
        )
    }

    /**
     * Card flip: pieces turn in place around their own vertical axis (`left` or `right`) or
     * horizontal axis (`up` or `down`), edge-on at the start of an enter and the end of an exit.
     * As an emphasis they make `turns` full turns.
     */
    private fun resolveFlip(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val v = args.direction8("direction", EffectDirection8.LeftToRight).unitVector()
        val horizontal = abs(v.x) >= abs(v.y)
        val channel = if (horizontal) MotionChannelNames.ROTATION_Y else MotionChannelNames.ROTATION_X
        val sign = if (horizontal) (if (v.x < 0f) -1.0 else 1.0) else (if (v.y > 0f) -1.0 else 1.0)
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.FLIP,
            kind = kind,
            channels = turnChannels(channel, sign, kind, args),
            revealPaddingEm = null,
            perspectiveEm = args.float("perspective", DEFAULT_PERSPECTIVE_EM).coerceAtLeast(1f),
        )
    }

    /**
     * Rotation for the 3D presets, always turning the same way ([sign]): from `-angle` to rest on
     * enter, rest to `angle` on exit, and `turns` whole turns as an emphasis (rounded, so it always
     * lands facing the viewer). A piece edge-on or facing away is faded by the back-face rule, and
     * enters and exits also fade over `fadeWindow`: the eased rotation swings fast near edge-on, so
     * without it a piece would pop to full opacity within a frame or two.
     */
    private fun turnChannels(channel: String, sign: Double, kind: EffectBuildKind, args: EffectArgs): LinkedHashMap<String, MotionChannelSpec> {
        val angle = args.float("angle", 90f).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        channels[channel] = when (kind) {
            EffectBuildKind.Enter -> MotionChannelSpec(from = -sign * angle, to = 0.0, curve = OUT_QUINT)
            EffectBuildKind.Exit -> MotionChannelSpec(from = 0.0, to = sign * angle, curve = IN_QUINT)
            EffectBuildKind.Emphasis -> MotionChannelSpec(
                from = 0.0,
                to = sign * 360.0 * round(args.float("turns", 1f).coerceAtLeast(0f)).toDouble(),
                curve = IN_OUT_CUBIC,
            )
        }
        val fade = args.float("fadeWindow", 0.2f).toDouble().coerceIn(0.0, 1.0)
        if (fade > 0.0) {
            when (kind) {
                EffectBuildKind.Enter ->
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(0.0, fade))
                EffectBuildKind.Exit ->
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 1.0, to = 0.0, window = listOf(1.0 - fade, 1.0))
                EffectBuildKind.Emphasis -> Unit
            }
        }
        return channels
    }

    /**
     * Liquid: pieces ripple as if seen through moving water. Enter starts fully rippled and settles
     * sharp as it fades in; exit ripples up as it fades out; emphasis swells and settles again. The
     * ripple flows `flow` cycles over the build.
     */
    private fun resolveLiquid(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val amount = args.float("amount", 0.2f).toDouble().coerceAtLeast(0.0)
        val fade = args.float("fadeWindow", 0.4f).toDouble().coerceIn(0.0, 1.0)
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        when (kind) {
            EffectBuildKind.Enter -> {
                channels[MotionChannelNames.DISTORT] = MotionChannelSpec(from = amount, to = 0.0, curve = OUT_QUINT)
                if (fade > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 0.0, to = 1.0, window = listOf(0.0, fade))
                }
            }
            EffectBuildKind.Exit -> {
                channels[MotionChannelNames.DISTORT] = MotionChannelSpec(from = 0.0, to = amount, curve = IN_QUINT)
                if (fade > 0.0) {
                    channels[MotionChannelNames.OPACITY] = MotionChannelSpec(from = 1.0, to = 0.0, window = listOf(1.0 - fade, 1.0))
                }
            }
            EffectBuildKind.Emphasis -> channels[MotionChannelNames.DISTORT] = MotionChannelSpec(
                keyframes = listOf(
                    MotionKeyframeSpec(at = 0.0, value = 0.0),
                    MotionKeyframeSpec(at = 0.3, value = amount, curve = OUT_QUINT),
                    MotionKeyframeSpec(at = 1.0, value = 0.0, curve = IN_OUT_CUBIC),
                ),
            )
        }
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.LIQUID,
            kind = kind,
            channels = channels,
            revealPaddingEm = null,
            liquid = LiquidStyle(
                scaleEm = args.float("scale", 0.9f).coerceAtLeast(0.05f),
                flow = args.float("flow", 1.5f),
                seed = args.int("seed", 1),
            ),
        )
    }

    /**
     * 0 → `amount` → 0 per cycle (`0.5 * (1 - cos)`). Whole cycles without a per-piece phase start
     * and end at rest on their own; any other combination gets a [SWELL_SETTLE] fade so every piece
     * still leaves and returns to rest continuously.
     */
    private fun swell(amount: Double, cycles: Double, phasePerPiece: Double = 0.0): MotionWaveSpec {
        val selfSettling = phasePerPiece == 0.0 && cycles == round(cycles)
        return MotionWaveSpec(
            amplitude = amount / 2.0,
            offset = amount / 2.0,
            cycles = cycles,
            phase = 0.25,
            phasePerPiece = phasePerPiece,
            fade = if (selfSettling) null else SWELL_SETTLE,
        )
    }

    /** Pulse: pieces swell to `1 + amount` and settle back, `cycles` times. */
    private fun resolvePulse(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val amount = args.float("amount", 0.15f).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        if (amount != 0.0) {
            channels[MotionChannelNames.SCALE] = MotionChannelSpec(
                wave = swell(amount, args.float("cycles", 1f).toDouble(), args.float("phasePerPiece", 0f).toDouble()),
            )
        }
        return ResolvedMotion(MotionPresetDeclarations.PULSE, kind, channels, revealPaddingEm = null)
    }

    /** Spin: pieces make `turns` whole turns in their own plane (rounded, so they land upright). */
    private fun resolveSpin(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val sign = if (args.boolean("clockwise", true)) 1.0 else -1.0
        val turns = round(args.float("turns", 1f).coerceAtLeast(0f)).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        if (turns != 0.0) {
            channels[MotionChannelNames.ROTATION] = MotionChannelSpec(from = 0.0, to = sign * 360.0 * turns, curve = IN_OUT_CUBIC)
        }
        return ResolvedMotion(MotionPresetDeclarations.SPIN, kind, channels, revealPaddingEm = null)
    }

    /** Shake: pieces jitter side to side (or up and down), fading the jitter in and out. */
    private fun resolveShake(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val amplitude = args.float("amplitude", 0.08f).toDouble()
        val vertical = args.string("axis", "horizontal").trim().lowercase() == "vertical"
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        if (amplitude != 0.0) {
            channels[if (vertical) MotionChannelNames.OFFSET_Y else MotionChannelNames.OFFSET_X] = MotionChannelSpec(
                wave = MotionWaveSpec(
                    amplitude = amplitude,
                    shape = parseShape(args.string("shape", "sine")),
                    cycles = args.float("cycles", 5f).toDouble(),
                    phasePerPiece = args.float("phasePerPiece", 0f).toDouble(),
                    fade = args.float("fade", 0.1f).toDouble().coerceIn(0.0, 0.5),
                    seed = args.int("seed", 1),
                ),
            )
        }
        return ResolvedMotion(MotionPresetDeclarations.SHAKE, kind, channels, revealPaddingEm = null)
    }

    /** Colour pulse: pieces flush towards `color` by up to `strength` and back, `cycles` times. */
    private fun resolveColorPulse(kind: EffectBuildKind, args: EffectArgs): ResolvedMotion {
        val strength = args.float("strength", 1f).coerceIn(0f, 1f).toDouble()
        val channels = LinkedHashMap<String, MotionChannelSpec>()
        if (strength != 0.0) {
            channels[MotionChannelNames.TINT] = MotionChannelSpec(wave = swell(strength, args.float("cycles", 1f).toDouble()))
        }
        return ResolvedMotion(
            effectId = MotionPresetDeclarations.COLOR_PULSE,
            kind = kind,
            channels = channels,
            revealPaddingEm = null,
            tint = args.color("color", DEFAULT_TINT),
        )
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    /**
     * Factor that stretches a masked travel so the piece leaves its mask completely.
     *
     * The reveal mask is the piece's own box ([EffectEvalContext.nodeBounds]: the whole node, or
     * one paragraph, word or glyph box) plus padding. The travel is set in em, and a box can be
     * taller than 1 em: a tall line height, several lines, or a whole node whose em is only a guess.
     * With a fade, the fade hides what stays inside the mask. Without one (`hairlineBuild`, or
     * `rise` with `fadeWindow: 0`), the travel grows until the piece clears the mask on one of its
     * axes, for every delivery mode. Faded builds keep a factor of 1.
     */
    private fun maskClearingReach(resolved: ResolvedMotion, clip: EffectClip, context: EffectEvalContext, em: Float): Float {
        if (clip !is EffectClip.RestBounds) return 1f
        if (MotionChannelNames.OPACITY in resolved.channels) return 1f
        val node = context.nodeBounds
        // A small margin covers ink that overhangs the box.
        val margin = MASK_CLEAR_MARGIN_EM * em
        fun needed(channel: String, extent: Float, pad: Float): Float? {
            val spec = resolved.channels[channel] ?: return null
            val span = maxOf(abs(spec.from ?: 0.0), abs(spec.to ?: 0.0)).toFloat() * em
            if (!(span > 0f)) return null
            return (extent + pad + margin) / span
        }
        val alongX = needed(MotionChannelNames.OFFSET_X, node.width, maxOf(clip.padLeft, clip.padRight))
        val alongY = needed(MotionChannelNames.OFFSET_Y, node.height, maxOf(clip.padTop, clip.padBottom))
        // Clearing the mask on either axis is enough, so the shorter stretch wins.
        val factor = listOfNotNull(alongX, alongY).minOrNull() ?: return 1f
        return if (factor.isFinite()) factor.coerceAtLeast(1f) else 1f
    }

    /**
     * Size of 1 em in px: the piece's font size when known, then the node's, otherwise one line of
     * the node's height (height / 1.2) for whole-node delivery, with `16 * density` as the last resort.
     */
    internal fun emPx(context: EffectEvalContext): Float {
        val piece = context.piece
        if (piece.emPx > 0f) return piece.emPx
        if (context.emPx > 0f) return context.emPx
        val lineGuess = context.nodeBounds.height / 1.2f
        return if (lineGuess.isFinite() && lineGuess > 1f) lineGuess else 16f * context.density
    }

    /**
     * 0 when the piece sits in the focal plane, 1 when it is fully out of focus. For a single
     * whole-node piece the focal point crosses the node, so it pulls into focus and out again.
     */
    private fun focusWeight(sweep: FocusSweep, progress: Float, context: EffectEvalContext, em: Float): Float {
        // Whole-node delivery has no text box: the node itself is the text the focal point crosses.
        val text = context.piece.textBounds ?: context.nodeBounds
        val focusFraction = sweep.focusFrom + (sweep.focusTo - sweep.focusFrom) * smoothstep(progress)
        val focusX = text.left + text.width * focusFraction
        val pieceX = context.nodeBounds.center.x
        val distanceEm = abs(pieceX - focusX) / em
        val w = (distanceEm / sweep.focusWidthEm).coerceIn(0f, 1f)
        val weight = smoothstep(w)
        if (!sweep.settle) return weight
        // Ease the blur in over the first and out over the last fifth so the text starts and ends sharp.
        val ramp = (minOf(progress, 1f - progress) / 0.2f).coerceIn(0f, 1f)
        return weight * smoothstep(ramp)
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun parseShape(raw: String): WaveShape = when (raw.trim().lowercase()) {
        "triangle" -> WaveShape.Triangle
        "square" -> WaveShape.Square
        "saw" -> WaveShape.Saw
        "noise" -> WaveShape.Noise
        else -> WaveShape.Sine
    }

    @Suppress("UNCHECKED_CAST")
    private fun channelOverrides(args: EffectArgs): Map<String, MotionChannelSpec> {
        val raw = args.values[CHANNELS_ARG] as? Map<*, *> ?: return emptyMap()
        val out = LinkedHashMap<String, MotionChannelSpec>(raw.size)
        for ((k, v) in raw) {
            if (k is String && v is MotionChannelSpec) out[k] = v
        }
        return out
    }
}
