package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionKeyframeSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure evaluation of the motion presets: rest poses, preset arguments, channel overrides and the
 * per-piece context (tracking spread, travelling waves, focus sweep).
 */
class MotionPresetsTest {

    private val em = 100f
    private val eps = 1e-3f

    private fun context(
        index: Int = 0,
        count: Int = 1,
        line: Int = 0,
        indexInLine: Int = index,
        lineLength: Int = count,
        pieceBox: Rect = Rect(0f, 0f, 60f, 120f),
        textBounds: Rect? = Rect(0f, 0f, 1000f, 120f),
        reducedMotion: Boolean = false,
    ) = EffectEvalContext(
        nodeBounds = pieceBox,
        reducedMotion = reducedMotion,
        piece = PieceContext(
            index = index,
            count = count,
            line = line,
            indexInLine = indexInLine,
            lineLength = lineLength,
            emPx = em,
            textBounds = textBounds,
        ),
    )

    private fun eval(
        id: String,
        kind: EffectBuildKind,
        progress: Float,
        args: EffectArgs = EffectArgs.Empty,
        ctx: EffectEvalContext = context(),
        curve: CurveV2? = null,
    ): LayerState = MotionPresets.evaluate(assertNotNull(MotionPresets.resolve(id, kind, args)), progress, ctx, curve)

    @Test
    fun `rise starts below its line behind a mask and lands at rest`() {
        val start = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0f)
        assertEquals(0f, start.alpha, eps)
        assertEquals(0.9f * em, start.translationY, eps)
        val mask = assertIs<EffectClip.RestBounds>(start.clip)
        assertEquals(0.12f * em, mask.padTop, eps)

        val end = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 1f)
        assertEquals(1f, end.alpha, eps)
        assertEquals(0f, end.translationY, eps)
        assertEquals(EffectClip.None, end.clip)

        // The fade finishes early (fadeWindow 0.35) while position keeps easing.
        val mid = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f)
        assertEquals(1f, mid.alpha, eps)
        assertTrue(mid.translationY > 0f && mid.translationY < 0.9f * em)
    }

    @Test
    fun `rise arguments change direction, distance and masking`() {
        val down = eval(
            MotionPresetDeclarations.RISE,
            EffectBuildKind.Enter,
            0f,
            EffectArgs.of("direction" to "down", "distance" to 2f, "reveal" to false),
        )
        assertEquals(-2f * em, down.translationY, eps)
        assertEquals(EffectClip.None, down.clip)

        val exitEnd = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Exit, 1f)
        assertEquals(0f, exitEnd.alpha, eps)
        assertEquals(-0.9f * em, exitEnd.translationY, eps)
        assertEquals(EffectClip.None, eval(MotionPresetDeclarations.RISE, EffectBuildKind.Exit, 0f).clip)
    }

    @Test
    fun `rise reveal mask puts the tight edge across the movement`() {
        val vertical = assertIs<EffectClip.RestBounds>(eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.2f).clip)
        assertEquals(0.12f * em, vertical.padTop, eps)
        assertEquals(1f * em, vertical.padLeft, eps)

        val sideways = assertIs<EffectClip.RestBounds>(
            eval(
                MotionPresetDeclarations.RISE,
                EffectBuildKind.Enter,
                0.2f,
                EffectArgs.of("direction" to "right", "revealPadding" to 0.05f),
            ).clip,
        )
        assertEquals(0.05f * em, sideways.padLeft, eps)
        assertEquals(0.05f * em, sideways.padRight, eps)
        assertEquals(1f * em, sideways.padTop, eps)
        // The 0.9 em travel starts outside the mask, so the piece is actually revealed.
        val start = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0f, EffectArgs.of("direction" to "right"))
        assertTrue(abs(start.translationX) > sideways.padLeft + eps)
    }

    @Test
    fun `channel overrides replace single fields and add new channels`() {
        val args = EffectArgs.of(
            MotionPresets.CHANNELS_ARG to mapOf(
                // Only the curve changes: from/to still come from `distance`.
                "offsetY" to MotionChannelSpec(curve = Curve.Linear),
                "rotation" to MotionChannelSpec(
                    keyframes = listOf(MotionKeyframeSpec(0.0, -10.0), MotionKeyframeSpec(1.0, 0.0)),
                ),
            ),
        )
        val half = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, args)
        assertEquals(0.45f * em, half.translationY, eps)
        assertEquals(-5f, half.rotationZ, eps)
    }

    @Test
    fun `build curve remaps progress before the channels`() {
        val linear = EffectArgs.of(MotionPresets.CHANNELS_ARG to mapOf("offsetY" to MotionChannelSpec(curve = Curve.Linear)))
        val remapped = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, linear, curve = CurveV2.EaseIn)
        val plain = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, linear)
        assertTrue(remapped.translationY > plain.translationY, "${remapped.translationY} vs ${plain.translationY}")
    }

    @Test
    fun `wave lifts pieces in a travelling wave and returns to rest`() {
        val args = EffectArgs.of("fade" to 0.2f)
        for (p in listOf(0f, 1f)) {
            assertEquals(0f, eval(MotionPresetDeclarations.WAVE, EffectBuildKind.Emphasis, p, args).translationY, eps)
        }
        val a = eval(MotionPresetDeclarations.WAVE, EffectBuildKind.Emphasis, 0.4f, args, context(index = 0, count = 8))
        val b = eval(MotionPresetDeclarations.WAVE, EffectBuildKind.Emphasis, 0.4f, args, context(index = 3, count = 8))
        assertTrue(abs(a.translationY - b.translationY) > 1f, "${a.translationY} vs ${b.translationY}")
        assertTrue(abs(a.translationY) <= 0.18f * em + eps)

        val tilt = eval(
            MotionPresetDeclarations.WAVE,
            EffectBuildKind.Emphasis,
            0.125f,
            EffectArgs.of("amplitude" to 0f, "rotation" to 12f, "fade" to 0f, "phasePerPiece" to 0f),
        )
        assertEquals(12f, tilt.rotationZ, eps)
        assertEquals(0f, tilt.translationY, eps)
    }

    @Test
    fun `tracking breathe spreads glyphs around the line centre`() {
        val args = EffectArgs.of("amplitude" to 0.2f, "fade" to 0f, "phasePerLine" to 0f)
        fun at(indexInLine: Int, progress: Float) = eval(
            MotionPresetDeclarations.TRACKING_BREATHE,
            EffectBuildKind.Emphasis,
            progress,
            args,
            context(index = indexInLine, count = 5, indexInLine = indexInLine, lineLength = 5),
        ).translationX

        assertEquals(0f, at(0, 0f), eps)
        assertEquals(-0.4f * em, at(0, 0.5f), eps)
        assertEquals(0f, at(2, 0.5f), eps)
        assertEquals(0.4f * em, at(4, 0.5f), eps)
        assertEquals(0f, at(4, 1f), eps)
    }

    @Test
    fun `tracking ranks follow visual order so rtl lines spread outwards`() {
        // Line 0 is RTL: logical order runs from the right edge. Line 1 is LTR.
        val lines = intArrayOf(0, 0, 0, 1, 1)
        val centres = floatArrayOf(250f, 150f, 50f, 30f, 90f)
        val ranks = MotionPresets.visualRanksInLine(lines, centres)
        assertEquals(listOf(2, 1, 0, 0, 1), ranks.toList())

        val args = EffectArgs.of("amplitude" to 0.2f, "fade" to 0f, "phasePerLine" to 0f)
        val firstLogical = eval(
            MotionPresetDeclarations.TRACKING_BREATHE,
            EffectBuildKind.Emphasis,
            0.5f,
            args,
            context(index = 0, count = 3, indexInLine = ranks[0], lineLength = 3),
        )
        // The rightmost glyph moves right even though it comes first logically.
        assertTrue(firstLogical.translationX > 0f, "${firstLogical.translationX}")
    }

    @Test
    fun `focus pull sweep blurs pieces by distance from the focal point`() {
        val args = EffectArgs.of("radius" to 0.3f, "focusWidth" to 1f, "settle" to false)
        val near = eval(
            MotionPresetDeclarations.FOCUS_PULL,
            EffectBuildKind.Emphasis,
            0.5f,
            args,
            context(pieceBox = Rect(470f, 0f, 530f, 120f)),
        )
        val far = eval(
            MotionPresetDeclarations.FOCUS_PULL,
            EffectBuildKind.Emphasis,
            0.5f,
            args,
            context(pieceBox = Rect(0f, 0f, 60f, 120f)),
        )
        assertEquals(0f, near.blurRadiusPx, eps)
        assertEquals(1f, near.alpha, eps)
        assertEquals(0.3f * em, far.blurRadiusPx, eps)
        assertEquals(0.45f, far.alpha, eps)

        val settled = EffectArgs.of("radius" to 0.3f, "focusWidth" to 1f)
        for (p in listOf(0f, 1f)) {
            val s = eval(MotionPresetDeclarations.FOCUS_PULL, EffectBuildKind.Emphasis, p, settled, context(pieceBox = Rect(0f, 0f, 60f, 120f)))
            assertEquals(0f, s.blurRadiusPx, eps)
        }
    }

    @Test
    fun `focus pull emphasis on a whole node sweeps across the node itself`() {
        val wholeNode = EffectEvalContext(nodeBounds = Rect(0f, 0f, 1600f, 320f))
        val args = EffectArgs.of("radius" to 0.3f)
        fun at(p: Float) = eval(MotionPresetDeclarations.FOCUS_PULL, EffectBuildKind.Emphasis, p, args, wholeNode)
        val emWhole = 320f / 1.2f
        // Focal point near the left edge, far from the node centre: blurred.
        assertTrue(at(0.25f).blurRadiusPx > 0.1f * emWhole, "${at(0.25f).blurRadiusPx}")
        // Focal point on the centre: sharp. Settles sharp at both ends.
        assertEquals(0f, at(0.5f).blurRadiusPx, eps)
        assertEquals(0f, at(0f).blurRadiusPx, eps)
        assertEquals(0f, at(1f).blurRadiusPx, eps)
    }

    @Test
    fun `focus pull enter resolves from blurred and enlarged to sharp`() {
        val start = eval(MotionPresetDeclarations.FOCUS_PULL, EffectBuildKind.Enter, 0f)
        assertEquals(0.3f * em, start.blurRadiusPx, eps)
        assertEquals(1.06f, start.scaleX, eps)
        val end = eval(MotionPresetDeclarations.FOCUS_PULL, EffectBuildKind.Enter, 1f)
        assertEquals(0f, end.blurRadiusPx, eps)
        assertEquals(1f, end.scaleX, eps)
        assertEquals(1f, end.alpha, eps)
    }

    @Test
    fun `axis wave swings the axis per piece and rests at both ends`() {
        for (p in listOf(0f, 1f)) {
            assertTrue(eval(MotionPresetDeclarations.AXIS_WAVE, EffectBuildKind.Emphasis, p).axisOffsets.isEmpty())
        }
        val a = eval(MotionPresetDeclarations.AXIS_WAVE, EffectBuildKind.Emphasis, 0.4f, ctx = context(index = 0, count = 8))
        val b = eval(MotionPresetDeclarations.AXIS_WAVE, EffectBuildKind.Emphasis, 0.4f, ctx = context(index = 3, count = 8))
        val wa = assertNotNull(a.axisOffsets["wght"])
        val wb = assertNotNull(b.axisOffsets["wght"])
        assertTrue(abs(wa - wb) > 1f, "$wa vs $wb")
        assertTrue(abs(wa) <= 200f + eps)
        // Nothing else moves.
        assertEquals(0f, a.translationY, eps)
        assertEquals(1f, a.alpha, eps)

        val width = eval(
            MotionPresetDeclarations.AXIS_WAVE,
            EffectBuildKind.Emphasis,
            0.125f,
            EffectArgs.of("axis" to "wdth", "amplitude" to 0f, "offset" to -20f, "fade" to 0f),
        )
        assertEquals(mapOf("wdth" to -20f), width.axisOffsets)

        val badTag = eval(MotionPresetDeclarations.AXIS_WAVE, EffectBuildKind.Emphasis, 0.4f, EffectArgs.of("axis" to "weight"))
        assertTrue("wght" in badTag.axisOffsets, "${badTag.axisOffsets}")
    }

    @Test
    fun `axis rise settles the axis while it rises`() {
        val start = eval(MotionPresetDeclarations.AXIS_RISE, EffectBuildKind.Enter, 0f)
        assertEquals(-300f, start.axisOffsets.getValue("wght"), eps)
        assertEquals(0.5f * em, start.translationY, eps)
        assertIs<EffectClip.RestBounds>(start.clip)

        val end = eval(MotionPresetDeclarations.AXIS_RISE, EffectBuildKind.Enter, 1f)
        assertTrue(end.axisOffsets.isEmpty(), "${end.axisOffsets}")
        assertEquals(0f, end.translationY, eps)

        val exitEnd = eval(
            MotionPresetDeclarations.AXIS_RISE,
            EffectBuildKind.Exit,
            1f,
            EffectArgs.of("axis" to "wdth", "axisFrom" to 25f, "distance" to 0f),
        )
        assertEquals(25f, exitEnd.axisOffsets.getValue("wdth"), eps)
        assertEquals(0f, exitEnd.translationY, eps)
    }

    @Test
    fun `axis channel overrides work on any preset`() {
        val args = EffectArgs.of(
            MotionPresets.CHANNELS_ARG to mapOf("axis.GRAD" to MotionChannelSpec(from = 0.0, to = 100.0, curve = Curve.Linear)),
        )
        val half = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, args)
        assertEquals(50f, half.axisOffsets.getValue("GRAD"), eps)
        assertTrue(!half.isIdentity)
    }

    @Test
    fun `scramble enters scrambled and decodes by lockAt`() {
        val start = eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.02f)
        val scramble = assertNotNull(start.scramble)
        assertEquals(1f, scramble.fraction, 0.05f)
        assertEquals(0.55f, scramble.dim, eps)
        assertEquals(MotionPresetDeclarations.SCRAMBLE_CHARSETS.getValue("glyphs"), scramble.characters)
        assertTrue(start.alpha in 0.1f..0.3f, "${start.alpha}")

        val half = eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.425f)
        assertEquals(0.5f, assertNotNull(half.scramble).fraction, 0.01f)
        assertEquals(1f, half.alpha, eps)

        // Locked from lockAt onwards, and identity at rest.
        assertNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.85f).scramble)
        assertTrue(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 1f).isIdentity)
    }

    @Test
    fun `scramble exit and emphasis start and end on the real text`() {
        assertNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Exit, 0f).scramble)
        val exitEnd = eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Exit, 1f)
        assertEquals(1f, assertNotNull(exitEnd.scramble).fraction, eps)
        assertEquals(0f, exitEnd.alpha, eps)

        assertTrue(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Emphasis, 0f).isIdentity)
        assertEquals(1f, assertNotNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Emphasis, 0.17f).scramble).fraction, eps)
        assertTrue(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Emphasis, 1f).isIdentity)
    }

    @Test
    fun `scramble glyphs swap with progress and differ per piece`() {
        val args = EffectArgs.of("swaps" to 10f, "charset" to "binary")
        val a = assertNotNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.21f, args).scramble)
        val sameStep = assertNotNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.29f, args).scramble)
        val nextStep = assertNotNull(eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.31f, args).scramble)
        assertEquals("01", a.characters)
        assertEquals(2, a.step)
        assertEquals(a.step, sameStep.step)
        assertEquals(3, nextStep.step)
        val other = assertNotNull(
            eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.21f, args, ctx = context(index = 3, count = 4)).scramble,
        )
        assertTrue(a.seed != other.seed)

        val custom = eval(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, 0.2f, EffectArgs.of("characters" to "▲ ●"))
        assertEquals("▲●", assertNotNull(custom.scramble).characters)
    }

    @Test
    fun `glyph scramble locks characters from the start of the piece`() {
        val s = GlyphScramble(fraction = 0.5f, step = 0, seed = 1, characters = "ab")
        assertEquals(2, s.scrambledCount(4))
        assertEquals(1, s.scrambledCount(1))
        assertEquals(0, s.copy(fraction = 0f).scrambledCount(4))
        assertEquals(4, s.copy(fraction = 1f).scrambledCount(4))
        assertEquals(1, s.copy(fraction = 0.01f).scrambledCount(4))
        // Deterministic and spread over the character set.
        val picks = (0 until 200).map { GlyphScramble(1f, it, 7, "abcdefgh").substituteIndex(0) }
        assertEquals(picks, (0 until 200).map { GlyphScramble(1f, it, 7, "abcdefgh").substituteIndex(0) })
        assertEquals(8, picks.toSet().size)
        assertTrue(picks.all { it in 0 until 8 })
        assertEquals(0, s.substituteIndex(3, count = 1))
    }

    @Test
    fun `a scramble channel override works on any preset`() {
        val args = EffectArgs.of(
            MotionPresets.CHANNELS_ARG to mapOf("scramble" to MotionChannelSpec(from = 1.0, to = 0.0)),
        )
        val half = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, args)
        assertEquals(0.5f, assertNotNull(half.scramble).fraction, eps)
        assertEquals(MotionPresets.ScrambleStyle.Default.characters, half.scramble?.characters)
    }

    @Test
    fun `font cycle swaps families and settles on the piece's own`() {
        val args = EffectArgs.of("fonts" to " JetBrains Mono, Fredoka,,Fredoka ", "swaps" to 8f)
        val start = assertNotNull(eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Enter, 0.02f, args).scramble)
        assertEquals(listOf("JetBrains Mono", "Fredoka"), start.fonts)
        assertEquals(1f, start.fontFraction, 0.05f)
        assertEquals(0f, start.fraction, eps)
        assertEquals(0, start.scrambledCount(5))
        assertEquals(5, start.fontSwappedCount(5))
        assertTrue(start.fontIndex(0) in 0..1)
        assertTrue(eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Enter, 1f, args).isIdentity)

        val emphasis = assertNotNull(eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Emphasis, 0.17f, args).scramble)
        assertEquals(1f, emphasis.fontFraction, eps)
        assertNull(eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Exit, 0f, args).scramble)

        // With no fonts there is nothing to swap.
        assertNull(eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Enter, 0.5f).scramble)
    }

    @Test
    fun `font cycle takes extra channels such as a rise`() {
        val args = EffectArgs.of(
            "fonts" to "Fredoka",
            MotionPresets.CHANNELS_ARG to mapOf("offsetY" to MotionChannelSpec(from = 0.5, to = 0.0)),
        )
        val half = eval(MotionPresetDeclarations.FONT_CYCLE, EffectBuildKind.Enter, 0.5f, args)
        assertEquals(0.25f * em, half.translationY, eps)
        assertTrue(assertNotNull(half.scramble).fontFraction > 0f)
    }

    /** Screen position, relative to the pivot's resting place, of the point ([u], [v]) from the pivot. */
    private fun project(perspective: Perspective3D, u: Float, v: Float, tx: Float = 0f, ty: Float = 0f): Pair<Float, Float> {
        val h = perspective.homography(tx, ty)
        val w = h[6] * u + h[7] * v + h[8]
        return (h[0] * u + h[1] * v + h[2]) / w to (h[3] * u + h[4] * v + h[5]) / w
    }

    @Test
    fun `drum rolls pieces up from below the drum and lands flat`() {
        val start = eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Enter, 0f)
        // Edge-on at the start, so the back-face fade hides it.
        assertEquals(0f, start.alpha, eps)
        val startPerspective = assertNotNull(start.perspective)
        assertEquals(-90f, startPerspective.rotationX, eps)
        assertEquals(0.6f * em, startPerspective.depth, eps)
        assertEquals(6f * em, startPerspective.distance, eps)

        val early = assertNotNull(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Enter, 0.1f).perspective)
        assertTrue(early.rotationX < 0f && early.rotationX > -90f)
        assertTrue(project(early, 0f, 0f).second > 0f, "the piece starts below its line")

        assertTrue(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Enter, 1f).isIdentity)

        val down = assertNotNull(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Enter, 0.1f, EffectArgs.of("direction" to "down")).perspective)
        assertTrue(down.rotationX > 0f)
        assertTrue(project(down, 0f, 0f).second < 0f, "rolling down, the piece starts above its line")

        val exit = assertNotNull(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Exit, 0.9f).perspective)
        assertTrue(project(exit, 0f, 0f).second < 0f, "rolling up, the piece leaves over the top")
    }

    @Test
    fun `drum emphasis turns a full revolution and hides the back of the drum`() {
        val back = eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Emphasis, 0.5f)
        assertEquals(180f, assertNotNull(back.perspective).rotationX, 0.5f)
        assertEquals(0f, back.alpha, eps)
        assertTrue(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Emphasis, 1f).isIdentity)
        // Two turns pass through a whole turn half way, where the piece is flat and fully visible.
        val twice = eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Emphasis, 0.5f, EffectArgs.of("turns" to 2f))
        assertNull(twice.perspective)
        assertEquals(1f, twice.alpha, eps)
    }

    @Test
    fun `turns round to whole revolutions and shallow angles fade`() {
        // Half a turn would end facing away; it rounds to a whole turn and lands flat and visible.
        val end = eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Emphasis, 1f, EffectArgs.of("turns" to 0.6f))
        assertTrue(end.isIdentity)
        val half = assertNotNull(eval(MotionPresetDeclarations.DRUM, EffectBuildKind.Emphasis, 0.5f, EffectArgs.of("turns" to 0.6f)).perspective)
        assertEquals(180f, half.rotationX, 0.5f)

        // At 45° the back-face rule never hides the piece; the fade still brings it in and takes it out.
        val shallow = EffectArgs.of("angle" to 45f)
        assertEquals(0f, eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Enter, 0f, shallow).alpha, eps)
        assertEquals(0f, eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Exit, 1f, shallow).alpha, eps)
        assertEquals(1f, eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Exit, 0.5f, shallow).alpha, 0.05f)
        // At 90° the enter still ramps its opacity, so pieces do not pop in as they swing open.
        val steep = eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Enter, 0.05f, ctx = context(textBounds = Rect(0f, 0f, 60f, 120f)))
        assertTrue(steep.alpha < 0.5f)
        val none = assertNotNull(MotionPresets.resolve(MotionPresetDeclarations.FLIP, EffectBuildKind.Enter, EffectArgs.of("fadeWindow" to 0f)))
        assertNull(none.channels["opacity"])
    }

    @Test
    fun `flip turns pieces in place around their own axis`() {
        // A text box centred on the piece puts the vanishing point on its pivot.
        val centred = context(textBounds = Rect(0f, 0f, 60f, 120f))
        val half = assertNotNull(eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Enter, 0.1f, ctx = centred).perspective)
        assertTrue(half.rotationY < 0f)
        assertEquals(0f, half.rotationX, eps)
        assertEquals(0f, half.depth, eps)
        // The pivot stays put while the piece narrows.
        val (px, py) = project(half, 0f, 0f)
        assertEquals(0f, px, 0.01f)
        assertEquals(0f, py, 0.01f)
        val edge = project(half, 30f, 0f).first
        assertTrue(edge < 30f && edge > 0f)

        val vertical = assertNotNull(eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Enter, 0.1f, EffectArgs.of("direction" to "up")).perspective)
        assertTrue(vertical.rotationX < 0f)
        assertEquals(0f, vertical.rotationY, eps)
        assertTrue(eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Exit, 0f).isIdentity)
        assertEquals(0f, eval(MotionPresetDeclarations.FLIP, EffectBuildKind.Exit, 1f).alpha, eps)
    }

    @Test
    fun `perspective projects like a pinhole camera towards the text's centre`() {
        // Piece box centred at (30, 60); text centred at (500, 60).
        val args = EffectArgs.of(
            MotionPresets.CHANNELS_ARG to mapOf(
                "offsetZ" to MotionChannelSpec(from = 1.0, to = 1.0),
                "rotationY" to MotionChannelSpec(from = 30.0, to = 30.0),
            ),
        )
        val state = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 1f, args)
        val p = assertNotNull(state.perspective)
        assertEquals(470f, p.originX, eps)
        assertEquals(0f, p.originY, eps)
        val d = p.distance
        val u = 20f
        val v = -10f
        // Rotate (u, v, 0) by 30° around y, push it em towards the camera, then project around the origin.
        val b = Math.toRadians(30.0)
        val x = u * kotlin.math.cos(b)
        val z = -u * kotlin.math.sin(b) + em
        val scale = d / (d - z)
        val expectedX = (470 + (x - 470) * scale).toFloat()
        val expectedY = (v * scale).toFloat()
        val (sx, sy) = project(p, u, v)
        assertEquals(expectedX, sx, 0.01f)
        assertEquals(expectedY, sy, 0.01f)
    }

    @Test
    fun `back faces hide before an off-centre piece's projection mirrors`() {
        // Seen from a camera 470 px off to the side, a -60° turn already shows the back of the piece.
        val p = Perspective3D(rotationY = -60f, distance = 600f, originX = 470f)
        val left = project(p, -30f, 0f).first
        val right = project(p, 30f, 0f).first
        assertTrue(right < left, "the projection is mirrored")
        assertTrue(p.facing(0f, 0f) < 0f)
        // Centred on the camera, the same turn still faces it.
        assertEquals(0.5f, Perspective3D(rotationY = -60f, distance = 600f).facing(0f, 0f), 0.01f)
    }

    @Test
    fun `homography at rest is the identity`() {
        val h = Perspective3D(distance = 600f, originX = 200f, originY = -40f).homography(0f, 0f)
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        for (i in 0 until 9) assertEquals(identity[i], h[i], eps)
    }

    @Test
    fun `liquid enter settles from a flowing ripple to sharp text`() {
        val start = eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Enter, 0f)
        assertEquals(0f, start.alpha, eps)
        val ripple = assertNotNull(start.distortion)
        assertEquals(0.2f * em, ripple.amountPx, eps)
        assertEquals(0.9f * em, ripple.wavelengthPx, eps)
        assertEquals(0f, ripple.phase, eps)

        val half = assertNotNull(eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Enter, 0.5f, EffectArgs.of("flow" to 2f)).distortion)
        assertEquals(1f, half.phase, eps)
        assertTrue(half.amountPx < 0.2f * em)
        assertTrue(eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Enter, 1f).isIdentity)

        assertTrue(eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Exit, 0f).isIdentity)
        val exit = eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Exit, 1f)
        assertEquals(0f, exit.alpha, eps)
        assertEquals(0.2f * em, assertNotNull(exit.distortion).amountPx, eps)

        val swell = assertNotNull(eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Emphasis, 0.3f, EffectArgs.of("amount" to 0.5f)).distortion)
        assertEquals(0.5f * em, swell.amountPx, eps)
        assertTrue(eval(MotionPresetDeclarations.LIQUID, EffectBuildKind.Emphasis, 1f).isIdentity)
    }

    @Test
    fun `distort channel on another preset uses the default ripple`() {
        val args = EffectArgs.of(MotionPresets.CHANNELS_ARG to mapOf("distort" to MotionChannelSpec(from = 0.3, to = 0.0)))
        val ripple = assertNotNull(eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0f, args).distortion)
        assertEquals(0.3f * em, ripple.amountPx, eps)
        assertEquals(MotionPresets.LiquidStyle.Default.scaleEm * em, ripple.wavelengthPx, eps)
    }

    @Test
    fun `liquid shader compiles`() {
        val filter = LiquidDistortionFilter.make(LiquidDistortion(12f, 80f, 0.25f, 3), 10f, 20f, null)
        assertNotNull(filter).close()
    }

    @Test
    fun `reduced motion degrades to a dissolve`() {
        val state = eval(MotionPresetDeclarations.RISE, EffectBuildKind.Enter, 0.5f, ctx = context(reducedMotion = true))
        assertEquals(0f, state.translationY, eps)
        assertEquals(EffectClip.None, state.clip)
    }

    @Test
    fun `build effects registry dispatches presets`() {
        val viaRegistry = BuildEffects.evaluateLayer(
            effectId = MotionPresetDeclarations.RISE,
            kind = EffectBuildKind.Enter,
            progress = 0f,
            context = context(),
        )
        assertEquals(0.9f * em, viaRegistry.translationY, eps)
        for (id in MotionPresetDeclarations.ids) {
            assertNotNull(BuildEffects.get(id), id)
        }
        assertNull(MotionPresets.resolve(BuildEffects.DISSOLVE, EffectBuildKind.Enter, EffectArgs.Empty))
    }

    // ── Emphasis presets: pulse, spin, shake, colorPulse ────────────────────────────────────────

    private val emphasisPresets = listOf(
        MotionPresetDeclarations.PULSE,
        MotionPresetDeclarations.SPIN,
        MotionPresetDeclarations.SHAKE,
        MotionPresetDeclarations.COLOR_PULSE,
    )

    @Test
    fun `emphasis presets start and end at rest`() {
        for (id in emphasisPresets) {
            for (p in listOf(0f, 1f)) {
                for (index in 0 until 3) {
                    val state = eval(id, EffectBuildKind.Emphasis, p, ctx = context(index = index, count = 3))
                    assertEquals(0f, state.translationX, eps, "$id translationX at $p")
                    assertEquals(0f, state.translationY, eps, "$id translationY at $p")
                    assertEquals(1f, state.scaleX, eps, "$id scaleX at $p")
                    assertEquals(0f, state.rotationZ % 360f, eps, "$id rotation at $p")
                    assertNull(state.colorMatrix, "$id tint at $p")
                    assertEquals(1f, state.alpha, eps, "$id alpha at $p")
                }
            }
        }
    }

    @Test
    fun `pulse swells to one plus amount at the middle of each cycle`() {
        val peak = eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.5f)
        assertEquals(1.15f, peak.scaleX, eps)
        assertEquals(1.15f, peak.scaleY, eps)
        val twice = EffectArgs.of("amount" to 0.4f, "cycles" to 2f)
        assertEquals(1.4f, eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.25f, twice).scaleX, eps)
        assertEquals(1f, eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.5f, twice).scaleX, eps)
        assertEquals(1.4f, eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.75f, twice).scaleX, eps)
        val shrink = eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.5f, EffectArgs.of("amount" to -0.3f))
        assertEquals(0.7f, shrink.scaleX, eps)
    }

    @Test
    fun `spin turns whole turns in the chosen direction`() {
        val half = eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 0.5f)
        assertEquals(180f, half.rotationZ, eps)
        assertEquals(360f, eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 1f).rotationZ, eps)
        val ccw = EffectArgs.of("turns" to 2f, "clockwise" to false)
        assertEquals(-720f, eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 1f, ccw).rotationZ, eps)
        assertEquals(-360f, eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 0.5f, ccw).rotationZ, eps)
        // Fractional turns round, so the text always lands upright.
        val rounded = EffectArgs.of("turns" to 1.4f)
        assertEquals(360f, eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 1f, rounded).rotationZ, eps)
        // The in-out curve starts slowly.
        assertTrue(eval(MotionPresetDeclarations.SPIN, EffectBuildKind.Emphasis, 0.1f).rotationZ < 36f)
    }

    @Test
    fun `shake jitters along the chosen axis within its amplitude`() {
        val args = EffectArgs.of("fade" to 0f)
        // Five cycles: the first peak is at a twentieth of the build.
        assertEquals(0.08f * em, eval(MotionPresetDeclarations.SHAKE, EffectBuildKind.Emphasis, 0.05f, args).translationX, eps)
        var maxX = 0f
        for (i in 0..100) {
            val s = eval(MotionPresetDeclarations.SHAKE, EffectBuildKind.Emphasis, i / 100f)
            assertEquals(0f, s.translationY, eps)
            maxX = maxOf(maxX, abs(s.translationX))
        }
        assertTrue(maxX <= 0.08f * em + eps && maxX > 0.05f * em, "$maxX")
        val vertical = eval(MotionPresetDeclarations.SHAKE, EffectBuildKind.Emphasis, 0.05f, EffectArgs.of("fade" to 0f, "axis" to "vertical"))
        assertEquals(0f, vertical.translationX, eps)
        assertEquals(0.08f * em, vertical.translationY, eps)
    }

    @Test
    fun `shake noise is seeded and deterministic`() {
        fun noise(seed: Int) = EffectArgs.of("shape" to "noise", "seed" to seed)
        val samples = listOf(0.13f, 0.37f, 0.61f, 0.88f)
        fun run(seed: Int) = samples.map { eval(MotionPresetDeclarations.SHAKE, EffectBuildKind.Emphasis, it, noise(seed)) }
        assertEquals(run(7), run(7))
        assertTrue(run(7).map { it.translationX } != run(8).map { it.translationX })
    }

    @Test
    fun `emphasis presets are pure functions of progress, piece and args`() {
        for (id in emphasisPresets) {
            for (p in listOf(0.1f, 0.33f, 0.5f, 0.71f, 0.9f)) {
                for (index in 0 until 4) {
                    val ctx = context(index = index, count = 4)
                    assertEquals(eval(id, EffectBuildKind.Emphasis, p, ctx = ctx), eval(id, EffectBuildKind.Emphasis, p, ctx = ctx), "$id at $p")
                }
            }
        }
    }

    @Test
    fun `color pulse lerps rgb towards the tint and keeps alpha`() {
        val red = androidx.compose.ui.graphics.Color(0xFFFF0000)
        val peak = eval(MotionPresetDeclarations.COLOR_PULSE, EffectBuildKind.Emphasis, 0.5f, EffectArgs.of("color" to red))
        val m = assertNotNull(peak.colorMatrix)
        // Full strength at the peak: RGB becomes the tint, alpha passes through.
        assertEquals(0f, m[0], eps)
        assertEquals(1f, m[4], eps)
        assertEquals(0f, m[9], eps)
        assertEquals(0f, m[14], eps)
        assertEquals(1f, m[18], eps)
        assertEquals(0f, m[19], eps)
        val half = eval(
            MotionPresetDeclarations.COLOR_PULSE,
            EffectBuildKind.Emphasis,
            0.5f,
            EffectArgs.of("color" to red, "strength" to 0.5f),
        )
        val h = assertNotNull(half.colorMatrix)
        assertEquals(0.5f, h[0], eps)
        assertEquals(0.5f, h[4], eps)
        // Without a colour it falls back to the default tint.
        val fallback = assertNotNull(eval(MotionPresetDeclarations.COLOR_PULSE, EffectBuildKind.Emphasis, 0.5f).colorMatrix)
        assertEquals(MotionPresets.DEFAULT_TINT.red, fallback[4], eps)
    }

    @Test
    fun `emphasis presets rest under reduced motion`() {
        for (id in emphasisPresets) {
            for (p in listOf(0f, 0.5f, 1f)) {
                val state = eval(id, EffectBuildKind.Emphasis, p, ctx = context(reducedMotion = true))
                assertTrue(state.isIdentity, "$id at $p: $state")
            }
        }
    }

    @Test
    fun `emphasis preset channels can be overridden`() {
        val pulse = eval(
            MotionPresetDeclarations.PULSE,
            EffectBuildKind.Emphasis,
            0.5f,
            EffectArgs.of(MotionPresets.CHANNELS_ARG to mapOf("rotation" to MotionChannelSpec(from = 0.0, to = 20.0))),
        )
        assertEquals(1.15f, pulse.scaleX, eps)
        assertEquals(10f, pulse.rotationZ, eps)
        val spin = eval(
            MotionPresetDeclarations.SPIN,
            EffectBuildKind.Emphasis,
            0.5f,
            EffectArgs.of(MotionPresets.CHANNELS_ARG to mapOf("rotation" to MotionChannelSpec(curve = Curve.Linear))),
        )
        assertEquals(180f, spin.rotationZ, eps)
        // A tint channel on another preset uses the default tint colour.
        val tinted = eval(
            MotionPresetDeclarations.SHAKE,
            EffectBuildKind.Emphasis,
            0.5f,
            EffectArgs.of(MotionPresets.CHANNELS_ARG to mapOf("tint" to MotionChannelSpec(from = 0.0, to = 1.0))),
        )
        assertEquals(MotionPresets.DEFAULT_TINT.green * 0.5f, assertNotNull(tinted.colorMatrix)[9], eps)
    }

    @Test
    fun `phased and fractional swells settle at rest`() {
        val phased = EffectArgs.of("amount" to 0.12f, "phasePerPiece" to 0.2f)
        for (index in 0 until 4) {
            val ctx = context(index = index, count = 4)
            for (p in listOf(0f, 1f)) {
                val state = eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, p, phased, ctx)
                assertEquals(1f, state.scaleX, eps, "piece $index at $p")
            }
        }
        val half = EffectArgs.of("cycles" to 0.5f)
        for (p in listOf(0f, 1f)) {
            assertEquals(null, eval(MotionPresetDeclarations.COLOR_PULSE, EffectBuildKind.Emphasis, p, half).colorMatrix, "at $p")
            assertEquals(1f, eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, p, half).scaleX, eps, "at $p")
        }
    }

    @Test
    fun `emphasis presets play per word and per character piece`() {
        // A travelling pulse: each piece peaks at its own time.
        val args = EffectArgs.of("phasePerPiece" to 0.25f)
        val first = eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.5f, args, context(index = 0, count = 4))
        val second = eval(MotionPresetDeclarations.PULSE, EffectBuildKind.Emphasis, 0.5f, args, context(index = 1, count = 4))
        assertEquals(1.15f, first.scaleX, eps)
        assertTrue(second.scaleX < first.scaleX)
        for (id in emphasisPresets) {
            val decl = assertNotNull(MotionPresetDeclarations.all.firstOrNull { it.id == id })
            assertTrue(decl.supportsPieceDelivery && decl.isEmphasis, id)
            val registered = assertNotNull(BuildEffects.declarations[id], id)
            assertEquals(setOf(EffectBuildKind.Emphasis), registered.supportedKinds)
        }
    }
}
