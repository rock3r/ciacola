package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import kotlin.math.floor

/**
 * The glyph painting motion presets (`outlineDraw`, `auroraFill`) and the `hairlineBuild` defaults.
 *
 * [MotionPresets] resolves them like any other preset; their glyph paint comes from [evaluate],
 * which only text pieces can draw. Everything is a pure function of the piece's progress, so
 * scrubbing, stills and video export see the same frames.
 */
object TextGlyphPresets {

    /** Longest glyph contour, in em, that the trace covers at constant speed before it speeds up. */
    private const val TRACE_EM: Float = 4f

    /** `auroraFill` colours when neither the build nor a theme names any. */
    val DEFAULT_AURORA_COLORS: List<Color> = listOf(Color(0xFFFF9F0A), Color(0xFF5AC8FA), Color(0xFFBF5AF2))

    /** Per-build glyph paint settings carried by [MotionPresets.ResolvedMotion.glyph]. */
    sealed interface Style

    @Immutable
    data class OutlineStyle(
        val strokeColor: Color,
        val strokeWidthEm: Float,
        val trace: Float,
        val fillAt: Float,
    ) : Style

    /**
     * `auroraFill` settings. [fadeIn] and [fadeOut] are shares of one pass. With [seamless], a
     * repeated or looping build fades in on its first pass and out on its last only, and the lights
     * keep drifting across the passes in between.
     */
    @Immutable
    data class AuroraStyle(
        val colors: List<Color>,
        val speed: Float,
        val scale: Float,
        val fadeIn: Float,
        val fadeOut: Float,
        val seamless: Boolean = false,
    ) : Style

    fun resolveOutlineDraw(kind: EffectBuildKind, args: EffectArgs): MotionPresets.ResolvedMotion = MotionPresets.ResolvedMotion(
        effectId = TextGlyphPresetDeclarations.OUTLINE_DRAW,
        kind = kind,
        channels = emptyMap(),
        revealPaddingEm = null,
        glyph = OutlineStyle(
            strokeColor = args.color("strokeColor", TextGlyphPresetDeclarations.OUTLINE_FALLBACK_COLOR),
            strokeWidthEm = args.float("strokeWidth", 0.025f).coerceIn(0.002f, 0.3f),
            trace = args.float("trace", 0.7f).coerceIn(0.05f, 1f),
            fillAt = args.float("fillAt", 0.55f).coerceIn(0f, 1f),
        ),
    )

    fun resolveAuroraFill(kind: EffectBuildKind, args: EffectArgs): MotionPresets.ResolvedMotion = MotionPresets.ResolvedMotion(
        effectId = TextGlyphPresetDeclarations.AURORA_FILL,
        kind = kind,
        channels = emptyMap(),
        revealPaddingEm = null,
        glyph = AuroraStyle(
            colors = auroraColors(args),
            speed = args.float("speed", 1f).coerceIn(0f, 20f),
            scale = args.float("scale", 0.45f).coerceIn(0.05f, 3f),
            fadeIn = auroraFade(args, TextGlyphPresetDeclarations.AURORA_FADE_IN),
            fadeOut = auroraFade(args, TextGlyphPresetDeclarations.AURORA_FADE_OUT),
            seamless = args.boolean(TextGlyphPresetDeclarations.AURORA_SEAMLESS, false),
        ),
    )

    /** `fadeIn` or `fadeOut`, falling back to the older single `fade` and then the default. */
    private fun auroraFade(args: EffectArgs, name: String): Float {
        val fallback = args.float(TextGlyphPresetDeclarations.AURORA_LEGACY_FADE, TextGlyphPresetDeclarations.AURORA_DEFAULT_FADE)
        return args.float(name, fallback).coerceIn(0f, 0.5f)
    }

    /**
     * `hairlineBuild` is `rise` with a tight mask and no fade: each piece climbs out from below its
     * own line box. Its own defaults fill in the arguments the build leaves out.
     */
    fun hairlineRiseArgs(args: EffectArgs): EffectArgs {
        val defaults = mapOf("distance" to 1f, "revealPadding" to 0.08f, "fadeWindow" to 0f)
        val missing = defaults.filterKeys { it !in args.values }
        // The mask is what makes it a line build, so it is always on.
        return EffectArgs(missing + args.values + ("reveal" to true))
    }

    /**
     * Glyph paint for one piece at its (curved) [progress], or `null` when it draws normally.
     * Whole-node delivery has no glyphs to paint (no [PieceContext.textBounds]), so it gets `null`
     * and [wholeNodeAlpha] instead. A repeated build passes its [repeat] curve and the [rawProgress]
     * across all its passes, which a seamless aurora reads instead of the folded [progress].
     */
    fun evaluate(
        style: Style,
        kind: EffectBuildKind,
        progress: Float,
        emPx: Float,
        context: EffectEvalContext,
        repeat: CurveV2.Repeat? = null,
        rawProgress: Float = progress,
    ): GlyphPaint? {
        if (context.piece.textBounds == null) return null
        return when (style) {
            is OutlineStyle -> outline(style, kind, progress, emPx)
            is AuroraStyle -> aurora(style, progress, context, repeat, rawProgress)
        }
    }

    /**
     * How lit an aurora is ([mix], `0..1`) and how far its lights have drifted ([phase], in cycles).
     */
    @Immutable
    data class AuroraFrame(val mix: Float, val phase: Float)

    /**
     * The aurora's [AuroraFrame] at pass progress [progress]. With [AuroraStyle.seamless] and a
     * [repeat] of more than one pass, the ramps and the drift follow [rawProgress] across all
     * passes instead: the light fades in on the first pass, out on the last, and drifts on.
     */
    fun auroraFrame(style: AuroraStyle, progress: Float, repeat: CurveV2.Repeat? = null, rawProgress: Float = progress): AuroraFrame {
        val passes = repeat?.passes ?: 1
        if (!style.seamless || repeat == null || passes <= 1) {
            val p = progress.coerceIn(0f, 1f)
            return AuroraFrame(mix = ramp(p, 1f - p, style.fadeIn, style.fadeOut), phase = p * style.speed)
        }
        val position = rawProgress.coerceIn(0f, 1f).toDouble() * passes
        val fromStart = position.toFloat().coerceAtMost(1f)
        val toEnd = (passes - position).toFloat().coerceAtMost(1f)
        // Auto-reverse drifts back on every other pass; otherwise the lights keep circling.
        val drift = if (repeat.autoReverse) repeat.fold(rawProgress).toDouble() else position
        val cycles = drift * style.speed
        // The field repeats every whole cycle, so only the fraction matters; it stays precise in a long loop.
        return AuroraFrame(mix = ramp(fromStart, toEnd, style.fadeIn, style.fadeOut), phase = (cycles - floor(cycles)).toFloat())
    }

    /** Smooth ramp in over [fadeIn] of a pass after the start, and out over [fadeOut] before the end. */
    private fun ramp(fromStart: Float, toEnd: Float, fadeIn: Float, fadeOut: Float): Float {
        // Equal ramps keep the original single-share formula, so existing builds draw the same pixels.
        if (fadeIn == fadeOut) return if (fadeIn <= 0f) 1f else smoothstep(minOf(fromStart, toEnd) / fadeIn)
        val rampIn = if (fadeIn <= 0f) 1f else smoothstep(fromStart / fadeIn)
        val rampOut = if (fadeOut <= 0f) 1f else smoothstep(toEnd / fadeOut)
        return minOf(rampIn, rampOut)
    }

    /** Opacity of a whole node, which cannot draw glyph paint: `outlineDraw` then fades its fill in. */
    fun wholeNodeAlpha(style: Style, kind: EffectBuildKind, progress: Float, context: EffectEvalContext): Float {
        if (context.piece.textBounds != null || style !is OutlineStyle) return 1f
        return fillShare(style, traceProgress(kind, progress))
    }

    /** `outlineDraw` share of the fill at [q] (enter-direction progress). */
    fun fillShare(style: OutlineStyle, q: Float): Float {
        if (style.fillAt >= 0.999f) return if (q >= 1f) 1f else 0f
        return smoothstep((q - style.fillAt) / (1f - style.fillAt))
    }

    private fun traceProgress(kind: EffectBuildKind, progress: Float): Float =
        if (kind == EffectBuildKind.Exit) 1f - progress else progress

    private fun outline(style: OutlineStyle, kind: EffectBuildKind, progress: Float, emPx: Float): GlyphPaint? {
        val q = traceProgress(kind, progress).coerceIn(0f, 1f)
        val fill = fillShare(style, q)
        // Fully filled is the resting look: draw normally.
        if (fill >= 1f) return null
        val trace = smoothstep(q / style.trace)
        // Constant speed over most contours; the last quarter speeds up so even the longest
        // contour closes before the trace share ends.
        val late = ((trace - 0.75f) / 0.25f).coerceIn(0f, 1f)
        val dash = if (trace >= 1f) Float.POSITIVE_INFINITY else emPx * TRACE_EM * trace * (1f + 4f * late * late)
        val strokeAlpha = 1f - fill
        return GlyphPaint.Outline(
            dashPx = dash,
            strokeWidthPx = (style.strokeWidthEm * emPx).coerceAtLeast(0.5f),
            strokeColor = style.strokeColor.copy(alpha = style.strokeColor.alpha * strokeAlpha),
            fillAlpha = fill,
        )
    }

    private fun aurora(
        style: AuroraStyle,
        progress: Float,
        context: EffectEvalContext,
        repeat: CurveV2.Repeat?,
        rawProgress: Float,
    ): GlyphPaint? {
        val box = context.piece.textBounds ?: return null
        val (mix, phase) = auroraFrame(style, progress, repeat, rawProgress)
        if (mix <= 0.001f) return null
        return GlyphPaint.Aurora(
            colors = style.colors,
            phase = phase,
            radiusPx = (style.scale * maxOf(box.width, box.height)).coerceAtLeast(1f),
            mix = mix,
            boxWidth = box.width,
            boxHeight = box.height,
        )
    }

    /**
     * Colours from the `colors` arg: a list the theme already resolved, or a comma-separated string
     * of hex colours. Fewer than two usable colours fall back to [DEFAULT_AURORA_COLORS].
     */
    private fun auroraColors(args: EffectArgs): List<Color> {
        val colors = when (val raw = args.values["colors"]) {
            is List<*> -> raw.filterIsInstance<Color>()
            is String -> raw.split(',').mapNotNull { ParamResolver.parseHexColorOrNull(it.trim()) }
            else -> emptyList()
        }.take(3)
        return if (colors.size >= 2) colors else DEFAULT_AURORA_COLORS
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
