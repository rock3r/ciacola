package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.RepeatColorRamp
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatMotion
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The repeater presets: build effects that animate a node's `repeat` copies (see [RepeatSpec])
 * instead of per-piece channels. Each returns a [LayerState] whose [LayerState.repeat] the node
 * repeater draws; the state is a pure function of the build progress.
 *
 * - `depthStack` (emphasis): turns the direction of a `line` repeat through whole turns, or sways
 *   it back and forth, so a solid extrusion swings round its text. It ends where it starts, so it
 *   loops seamlessly with `"repeat": "loop"`.
 * - `letterField` (enter, exit, emphasis): an entrance reveals the field from the centre out (an
 *   exit hides it again, edge first); an emphasis runs a ripple or a left-to-right wave through it.
 *
 * When the node has no `repeat`, the preset draws a default one built from its own args, faded in
 * and out with the build so the copies never pop.
 */
object RepeaterPresets {

    fun isRepeaterPreset(effectId: String): Boolean = effectId in MotionPresetDeclarations.REPEATER_PRESETS

    /** Default far colour of a `depthStack` drawn without a node `repeat`. */
    val DEFAULT_FAR: Color = Color(0xFF1A1426)

    /** Share of the build a borrowed (no node `repeat`) set of copies fades in and out over. */
    private const val FALLBACK_FADE: Float = 0.12f

    fun evaluate(effectId: String, kind: EffectBuildKind, progress: Float, args: EffectArgs, reducedMotion: Boolean): LayerState {
        val raw = progress.coerceIn(0f, 1f)
        return when (effectId) {
            MotionPresetDeclarations.DEPTH_STACK -> depthStack(kind, raw, args, reducedMotion)
            MotionPresetDeclarations.LETTER_FIELD -> letterField(kind, raw, args, reducedMotion)
            else -> LayerEffects.evaluateDissolve(kind, raw, null)
        }
    }

    private fun depthStack(kind: EffectBuildKind, p: Float, args: EffectArgs, reducedMotion: Boolean): LayerState {
        if (kind != EffectBuildKind.Emphasis) return LayerEffects.evaluateDissolve(kind, p, null)
        // At rest the node's own repeat shows unchanged; reduced motion keeps it there.
        if (reducedMotion || p <= 0f || p >= 1f) return LayerState.Identity
        val swing = args.float("swing", 0f)
        val turn = if (swing > 0f) {
            swing * sin(2f * PI.toFloat() * sways(args.float("cycles", 1f)) * p)
        } else {
            // Linear, so a looping build turns at a steady rate with no stop between iterations.
            args.float("turns", 1f).roundToInt() * 360f * p
        }
        return LayerState(
            repeat = RepeatMotion(
                turnDeg = turn,
                copiesAlpha = 1f,
                fallback = depthStackFallback(args),
            ).withFallbackEnvelope(p),
        )
    }

    /** The default stack a `depthStack` draws on a node without `repeat`: dark at the back, accent in front. */
    fun depthStackFallback(args: EffectArgs): RepeatSpec {
        val angle = args.float("angle", 45f) * (PI / 180.0)
        val distance = args.float("distance", 3f).toDouble()
        val near = args.color("nearColor", MotionPresets.DEFAULT_TINT)
        val far = args.color("farColor", DEFAULT_FAR)
        return RepeatSpec(
            count = args.int("count", 30).coerceAtLeast(1),
            layout = RepeatLayouts.LINE,
            step = Vec2(distance * cos(angle), distance * sin(angle)),
            colors = RepeatColorRamp(from = hex(near), to = hex(far)),
        )
    }

    private fun letterField(kind: EffectBuildKind, p: Float, args: EffectArgs, reducedMotion: Boolean): LayerState {
        if (reducedMotion) {
            return if (kind == EffectBuildKind.Emphasis) LayerState.Identity else LayerEffects.evaluateDissolve(kind, p, null)
        }
        val fallback = letterFieldFallback(args)
        val spread = args.float("spread", 0.7f).coerceIn(0f, 1f)
        return when (kind) {
            EffectBuildKind.Enter, EffectBuildKind.Exit -> {
                // Enter reveals from the centre out; exit plays the same reveal backwards.
                val reveal = if (kind == EffectBuildKind.Enter) p else 1f - p
                if (reveal >= 1f) return LayerState.Identity
                val original = smoothstep(reveal / 0.3f)
                LayerState(
                    alpha = if (reveal <= 0f) 0f else 1f,
                    repeat = RepeatMotion(reveal = reveal, revealSpread = spread, originalAlpha = original, fallback = fallback)
                        .withFallbackEnvelope(p),
                )
            }
            EffectBuildKind.Emphasis -> {
                if (p <= 0f || p >= 1f) return LayerState.Identity
                val fade = args.float("fade", 0.15f).coerceIn(MIN_WAVE_FADE, 0.5f)
                LayerState(
                    repeat = RepeatMotion(
                        wave = envelope(p, fade),
                        wavePhase = args.float("cycles", 1f) * p,
                        phasePerCopy = args.float("phasePerCopy", 0.12f),
                        radial = args.string("mode", "ripple").trim().lowercase() != "wave",
                        liftEm = args.float("lift", 0.25f),
                        swell = args.float("swell", 0.15f),
                        tiltDeg = args.float("tilt", 8f),
                        dim = args.float("dim", 0.5f).coerceIn(0f, 1f),
                        fallback = fallback,
                    ).withFallbackEnvelope(p),
                )
            }
        }
    }

    /** The default field a `letterField` draws on a node without `repeat`. */
    fun letterFieldFallback(args: EffectArgs): RepeatSpec = RepeatSpec(
        layout = RepeatLayouts.GRID,
        columns = args.int("columns", 9).coerceIn(1, 60),
        rows = args.int("rows", 7).coerceIn(1, 60),
        scale = RepeatRamp(from = 1.0, to = args.float("farScale", 0.7f).toDouble().coerceAtLeast(0.05)),
        opacity = RepeatRamp(from = 0.85, to = args.float("farOpacity", 0.2f).toDouble().coerceIn(0.0, 1.0)),
    )

    /**
     * A preset's own default copies show only while it plays: [copiesAlpha][RepeatMotion.copiesAlpha]
     * fades them in and out (the renderer applies it only when it borrows [RepeatMotion.fallback]).
     */
    private fun RepeatMotion.withFallbackEnvelope(p: Float): RepeatMotion = copy(copiesAlpha = envelope(p, FALLBACK_FADE))

    /** Smallest wave fade share: with none, the wave would still be up when the build ends. */
    private const val MIN_WAVE_FADE: Float = 0.02f

    /**
     * Sways rounded to the nearest half, at least one half: `sin(2π × cycles)` is 0 only for whole
     * and half counts, so only they end where they start.
     */
    internal fun sways(cycles: Float): Float = maxOf(0.5f, (cycles * 2f).roundToInt() / 2f)

    private fun envelope(p: Float, fade: Float): Float {
        if (fade <= 0f) return 1f
        val ramp = minOf(p / fade, (1f - p) / fade).coerceIn(0f, 1f)
        return smoothstep(ramp)
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun hex(c: Color): String = "#" + (c.toArgb().toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
}
