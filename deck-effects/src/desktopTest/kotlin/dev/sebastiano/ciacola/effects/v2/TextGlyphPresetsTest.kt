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
