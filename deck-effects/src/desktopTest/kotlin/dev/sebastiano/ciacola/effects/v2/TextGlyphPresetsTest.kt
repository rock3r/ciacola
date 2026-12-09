package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure evaluation of `outlineDraw`, `auroraFill` and `hairlineBuild`: arguments, rest poses and determinism. */
class TextGlyphPresetsTest {

    private val em = 100f
    private val eps = 1e-3f

    private fun pieceContext(textBounds: Rect? = Rect(0f, 0f, 1200f, 240f)) = EffectEvalContext(
        nodeBounds = Rect(0f, 0f, 60f, 120f),
        piece = PieceContext(emPx = em, textBounds = textBounds),
    )

    private fun eval(
        id: String,
        kind: EffectBuildKind,
        progress: Float,
        args: EffectArgs = EffectArgs.Empty,
        ctx: EffectEvalContext = pieceContext(),
    ): LayerState = MotionPresets.evaluate(assertNotNull(MotionPresets.resolve(id, kind, args)), progress, ctx)

    @Test
    fun `the glyph presets resolve as motion presets`() {
        for (id in TextGlyphPresetDeclarations.ids) {
            assertTrue(MotionPresets.isPreset(id), id)
            assertTrue(BuildEffects.get(id) != null, "$id must be in the effects registry")
        }
        assertEquals(setOf(EffectBuildKind.Emphasis), BuildEffects.get(TextGlyphPresetDeclarations.AURORA_FILL)!!.supportedKinds)
    }

    @Test
    fun `outlineDraw traces, fills and lands at rest`() {
        val id = TextGlyphPresetDeclarations.OUTLINE_DRAW
        val args = EffectArgs(mapOf("strokeColor" to Color.Red, "strokeWidth" to 0.05f, "trace" to 0.5f, "fillAt" to 0.6f))
        val start = assertIs<GlyphPaint.Outline>(eval(id, EffectBuildKind.Enter, 0f, args).glyphPaint)
        assertEquals(0f, start.fillAlpha, eps)
        assertTrue(start.dashPx < 0.25f, "nothing is traced at the start")

        val early = assertIs<GlyphPaint.Outline>(eval(id, EffectBuildKind.Enter, 0.2f, args).glyphPaint)
        val later = assertIs<GlyphPaint.Outline>(eval(id, EffectBuildKind.Enter, 0.4f, args).glyphPaint)
        assertTrue(early.dashPx > 0f && later.dashPx > early.dashPx, "the trace grows: ${early.dashPx} -> ${later.dashPx}")
        assertEquals(5f, early.strokeWidthPx, eps)
        assertEquals(Color.Red, early.strokeColor)
        assertEquals(0f, early.fillAlpha, eps)

        // Past `trace` the whole contour is stroked; past `fillAt` the fill comes in as the stroke fades.
        val filling = assertIs<GlyphPaint.Outline>(eval(id, EffectBuildKind.Enter, 0.8f, args).glyphPaint)
        assertEquals(Float.POSITIVE_INFINITY, filling.dashPx)
        assertTrue(filling.fillAlpha in 0.01f..0.99f, "${filling.fillAlpha}")
        assertEquals(1f - filling.fillAlpha, filling.strokeColor.alpha, 0.01f)

        assertTrue(eval(id, EffectBuildKind.Enter, 1f, args).isIdentity, "a finished enter is the resting text")
        assertTrue(eval(id, EffectBuildKind.Exit, 0f, args).isIdentity, "an exit starts at rest")
        val leaving = assertIs<GlyphPaint.Outline>(eval(id, EffectBuildKind.Exit, 0.9f, args).glyphPaint)
        assertEquals(0f, leaving.fillAlpha, eps)
    }

    @Test
    fun `outlineDraw on a whole node only fades its fill in`() {
        val id = TextGlyphPresetDeclarations.OUTLINE_DRAW
        val whole = EffectEvalContext(nodeBounds = Rect(0f, 0f, 600f, 120f))
        val start = eval(id, EffectBuildKind.Enter, 0f, ctx = whole)
        assertNull(start.glyphPaint)
        assertEquals(0f, start.alpha, eps)
        assertTrue(eval(id, EffectBuildKind.Enter, 1f, ctx = whole).isIdentity)
    }

    @Test
    fun `auroraFill mixes in, drifts and settles back to rest`() {
        val id = TextGlyphPresetDeclarations.AURORA_FILL
        val colors = listOf(Color.Red, Color.Green, Color.Blue)
        val args = EffectArgs(mapOf("colors" to colors, "speed" to 2f, "scale" to 0.5f, "fade" to 0.2f))
        assertTrue(eval(id, EffectBuildKind.Emphasis, 0f, args).isIdentity)
        assertTrue(eval(id, EffectBuildKind.Emphasis, 1f, args).isIdentity)
        val mid = assertIs<GlyphPaint.Aurora>(eval(id, EffectBuildKind.Emphasis, 0.5f, args).glyphPaint)
        assertEquals(colors, mid.colors)
        assertEquals(1f, mid.phase, eps)
        assertEquals(1f, mid.mix, eps)
        assertEquals(600f, mid.radiusPx, eps)
        assertEquals(1200f, mid.boxWidth, eps)
        val easing = assertIs<GlyphPaint.Aurora>(eval(id, EffectBuildKind.Emphasis, 0.1f, args).glyphPaint)
        assertTrue(easing.mix in 0.01f..0.99f, "${easing.mix}")

        // Without a fade it holds the full mix, which a looping build needs.
        val noFade = EffectArgs(args.values + ("fade" to 0f))
        assertEquals(1f, assertIs<GlyphPaint.Aurora>(eval(id, EffectBuildKind.Emphasis, 0f, noFade).glyphPaint).mix, eps)
        // A whole node has no glyph pieces to paint.
        assertTrue(eval(id, EffectBuildKind.Emphasis, 0.5f, args, EffectEvalContext()).isIdentity)
    }

    /** The mix before fade in and out were split: one share for both ramps. */
    private fun legacyMix(p: Float, fade: Float): Float {
        if (fade <= 0f) return 1f
        val t = (minOf(p, 1f - p) / fade).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun auroraOf(args: Map<String, Any>): TextGlyphPresets.AuroraStyle =
        assertIs<TextGlyphPresets.AuroraStyle>(assertNotNull(MotionPresets.resolve(TextGlyphPresetDeclarations.AURORA_FILL, EffectBuildKind.Emphasis, EffectArgs(args))).glyph)

    @Test
    fun `auroraFill defaults and a legacy fade keep the old mix and drift`() {
        val samples = (0..40).map { it / 40f }
        for ((args, fade) in listOf(emptyMap<String, Any>() to 0.15f, mapOf<String, Any>("fade" to 0.3f) to 0.3f, mapOf<String, Any>("fade" to 0f) to 0f)) {
            val style = auroraOf(args + ("speed" to 1.5f))
            assertEquals(fade, style.fadeIn, eps)
            assertEquals(fade, style.fadeOut, eps)
            assertEquals(false, style.seamless)
            for (p in samples) {
                val frame = TextGlyphPresets.auroraFrame(style, p)
                assertEquals(legacyMix(p, fade), frame.mix, 0f, "mix at $p with fade $fade")
                assertEquals(p * 1.5f, frame.phase, 0f, "phase at $p")
            }
        }
        // Without seamless, a repeat folds per pass exactly as before.
        val style = auroraOf(emptyMap())
        val repeat = CurveV2.Repeat(null, passes = 3, autoReverse = false)
        assertEquals(TextGlyphPresets.auroraFrame(style, 0.5f), TextGlyphPresets.auroraFrame(style, 0.5f, repeat, rawProgress = 0.5f / 3f))
    }

    @Test
    fun `auroraFill fades in and out over their own shares`() {
        val style = auroraOf(mapOf("fadeIn" to 0.1f, "fadeOut" to 0.4f))
        assertEquals(1f, TextGlyphPresets.auroraFrame(style, 0.1f).mix, eps, "fully in after fadeIn")
        assertEquals(1f, TextGlyphPresets.auroraFrame(style, 0.6f).mix, eps, "fully lit until fadeOut starts")
        assertEquals(0.5f, TextGlyphPresets.auroraFrame(style, 0.05f).mix, eps, "half way through the fade in")
        assertEquals(0.5f, TextGlyphPresets.auroraFrame(style, 0.8f).mix, eps, "half way through the fade out")
        assertEquals(0f, TextGlyphPresets.auroraFrame(style, 0f).mix, eps)
        assertEquals(0f, TextGlyphPresets.auroraFrame(style, 1f).mix, eps)
        // One of the two set to zero holds that end lit.
        val noOut = auroraOf(mapOf("fadeIn" to 0.2f, "fadeOut" to 0f))
        assertEquals(1f, TextGlyphPresets.auroraFrame(noOut, 1f).mix, eps)
        assertEquals(0f, TextGlyphPresets.auroraFrame(noOut, 0f).mix, eps)
        // Out-of-range shares are clamped to half a pass.
        assertEquals(0.5f, auroraOf(mapOf("fadeIn" to 2f)).fadeIn, eps)
    }

    @Test
    fun `a seamless repeat fades only at the ends and keeps drifting`() {
        val style = auroraOf(mapOf("fadeIn" to 0.2f, "fadeOut" to 0.2f, "speed" to 0.25f, "seamless" to true))
        val repeat = CurveV2.Repeat(null, passes = 4, autoReverse = false)
        fun at(raw: Float) = TextGlyphPresets.auroraFrame(style, repeat.fold(raw), repeat, raw)
        assertEquals(0f, at(0f).mix, eps)
        assertEquals(0.5f, at(0.1f / 4f).mix, eps, "the first pass fades in")
        // Every pass boundary in the middle stays fully lit, where a plain repeat goes dark.
        for (boundary in 1..3) {
            val raw = boundary / 4f
            assertEquals(1f, at(raw).mix, eps, "lit at pass boundary $boundary")
            assertEquals(0f, TextGlyphPresets.auroraFrame(style.copy(seamless = false), repeat.fold(raw)).mix, eps)
        }
        assertEquals(0.5f, at(1f - 0.1f / 4f).mix, eps, "the last pass fades out")
        assertEquals(0f, at(1f).mix, eps)
        // The drift goes on across passes: a quarter cycle per pass at speed 0.25.
        assertEquals(0.25f, at(1f / 4f).phase, eps)
        assertEquals(0.625f, at(2.5f / 4f).phase, eps)
        assertEquals(0f, at(1f).phase, eps, "four quarter cycles come back to the start")
        // Auto-reverse drifts back on the odd passes.
        val mirrored = CurveV2.Repeat(null, passes = 4, autoReverse = true)
        val back = TextGlyphPresets.auroraFrame(style, mirrored.fold(1.25f / 4f), mirrored, 1.25f / 4f)
        assertEquals(0.75f * 0.25f, back.phase, eps)
        // A loop horizon of many passes keeps the phase in one cycle.
        val loop = CurveV2.Repeat(null, passes = 7200, autoReverse = false)
        val late = TextGlyphPresets.auroraFrame(style, loop.fold(0.73f), loop, 0.73f)
        assertTrue(late.phase in 0f..1f, "${late.phase}")
        assertEquals(1f, late.mix, eps)
    }

    @Test
    fun `seamless reaches the rendered paint through the repeated curve`() {
        val id = TextGlyphPresetDeclarations.AURORA_FILL
        val repeat = CurveV2.Repeat(null, passes = 2, autoReverse = false)
        val ctx = pieceContext()
        fun mixAt(args: Map<String, Any>, raw: Float): Float? {
            val resolved = assertNotNull(MotionPresets.resolve(id, EffectBuildKind.Emphasis, EffectArgs(args)))
            return (MotionPresets.evaluate(resolved, raw, ctx, curve = repeat).glyphPaint as? GlyphPaint.Aurora)?.mix
        }
        assertEquals(1f, assertNotNull(mixAt(mapOf("seamless" to true), 0.5f)), eps)
        val plain = mixAt(emptyMap(), 0.5f)
        assertTrue(plain == null || plain < 0.01f, "a plain repeat is dark between passes: $plain")
    }

    @Test
    fun `auroraFill colours come from hex strings or fall back to the defaults`() {
        val id = TextGlyphPresetDeclarations.AURORA_FILL
        val hex = eval(id, EffectBuildKind.Emphasis, 0.5f, EffectArgs(mapOf("colors" to "#FF0000, #0000FF"))).glyphPaint
        assertEquals(listOf(Color.Red, Color.Blue), assertIs<GlyphPaint.Aurora>(hex).colors)
        val unresolved = eval(id, EffectBuildKind.Emphasis, 0.5f, EffectArgs(mapOf("colors" to "accent"))).glyphPaint
        assertEquals(TextGlyphPresets.DEFAULT_AURORA_COLORS, assertIs<GlyphPaint.Aurora>(unresolved).colors)
    }

    @Test
    fun `glyph presets are pure functions of progress`() {
        val cases = listOf(
            TextGlyphPresetDeclarations.OUTLINE_DRAW to EffectBuildKind.Enter,
            TextGlyphPresetDeclarations.AURORA_FILL to EffectBuildKind.Emphasis,
            TextGlyphPresetDeclarations.HAIRLINE_BUILD to EffectBuildKind.Enter,
        )
        for ((id, kind) in cases) {
            for (p in listOf(0.13f, 0.5f, 0.77f)) {
                val a = eval(id, kind, p)
                val b = eval(id, kind, p)
                assertEquals(a, b, "$id at $p")
                assertEquals(a.hashCode(), b.hashCode(), "$id at $p")
            }
        }
    }

    @Test
    fun `hairlineBuild is a masked rise without a fade`() {
        val id = TextGlyphPresetDeclarations.HAIRLINE_BUILD
        val resolved = assertNotNull(MotionPresets.resolve(id, EffectBuildKind.Enter, EffectArgs.Empty))
        assertEquals(id, resolved.effectId)
        assertEquals(0.08f, resolved.revealPaddingEm)
        assertTrue(MotionChannelNames.OPACITY !in resolved.channels, "no fade by default")
        val start = eval(id, EffectBuildKind.Enter, 0f)
        assertEquals(1f, start.alpha, eps)
        // With no fade, the climb clears the mask: the 120 px box, 0.08 em padding and 0.25 em margin.
        assertEquals(120f + 0.08f * em + 0.25f * em, start.translationY, eps)
        assertIs<EffectClip.RestBounds>(start.clip)
        assertTrue(eval(id, EffectBuildKind.Enter, 1f).isIdentity)

        // The same as `rise` with reveal on, the tighter mask and no fade.
        val rise = eval(
            MotionPresetDeclarations.RISE,
            EffectBuildKind.Enter,
            0.3f,
            EffectArgs(mapOf("distance" to 1f, "revealPadding" to 0.08f, "fadeWindow" to 0f)),
        )
        assertEquals(rise, eval(id, EffectBuildKind.Enter, 0.3f))
        // Authored args win over the defaults, but the mask stays on.
        val custom = assertNotNull(
            MotionPresets.resolve(id, EffectBuildKind.Enter, EffectArgs(mapOf("distance" to 0.5f, "reveal" to false, "fadeWindow" to 0.2f))),
        )
        assertTrue(custom.revealPaddingEm != null && MotionChannelNames.OPACITY in custom.channels)
        assertEquals(em * 0.5f, MotionPresets.evaluate(custom, 0f, pieceContext()).translationY, eps)
    }
}
