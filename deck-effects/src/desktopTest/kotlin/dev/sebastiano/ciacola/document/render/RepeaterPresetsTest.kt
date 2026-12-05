package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatColorRamp
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeaterMath
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.RepeaterPresets
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `depthStack` and `letterField`: preset states, looping, reduced motion and the evaluator path. */
class RepeaterPresetsTest {

    private val none = EffectArgs()

    @Test
    fun `depthStack turns the stack through whole turns and is at rest at both ends`() {
        val quarter = RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 0.25f, none, false)
        assertEquals(90f, assertNotNull(quarter.repeat).turnDeg, 1e-3f)
        assertEquals(LayerState.Identity, RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 0f, none, false))
        assertEquals(LayerState.Identity, RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 1f, none, false))
        val two = EffectArgs.of("turns" to 2)
        assertEquals(360f, RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 0.5f, two, false).repeat!!.turnDeg, 1e-3f)
    }

    @Test
    fun `depthStack swing sways back and forth`() {
        val args = EffectArgs.of("swing" to 30, "cycles" to 1)
        val quarter = RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 0.25f, args, false)
        val threeQuarters = RepeaterPresets.evaluate(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, 0.75f, args, false)
        assertEquals(30f, quarter.repeat!!.turnDeg, 1e-3f)
        assertEquals(-30f, threeQuarters.repeat!!.turnDeg, 1e-3f)
    }

    @Test
    fun `reduced motion keeps the repeat still`() {
        for (id in MotionPresetDeclarations.REPEATER_PRESETS) {
            assertEquals(LayerState.Identity, RepeaterPresets.evaluate(id, EffectBuildKind.Emphasis, 0.4f, none, reducedMotion = true))
        }
        val enter = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Enter, 0.4f, none, reducedMotion = true)
        assertNull(enter.repeat)
    }

    @Test
    fun `letterField enters from nothing and lands at rest`() {
        val start = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Enter, 0f, none, false)
        assertEquals(0f, start.alpha)
        val mid = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Enter, 0.5f, none, false)
        assertEquals(0.5f, assertNotNull(mid.repeat).reveal, 1e-4f)
        assertEquals(LayerState.Identity, RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Enter, 1f, none, false))
        val exit = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Exit, 0.25f, none, false)
        assertEquals(0.75f, exit.repeat!!.reveal, 1e-4f)
    }

    @Test
    fun `letterField emphasis runs a wave and fades it in and out`() {
        val mid = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Emphasis, 0.5f, none, false).repeat!!
        assertEquals(1f, mid.wave, 1e-4f)
        assertTrue(mid.radial)
        val edge = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Emphasis, 0.03f, none, false).repeat!!
        assertTrue(edge.wave < 0.5f)
        val wave = RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Emphasis, 0.5f, EffectArgs.of("mode" to "wave"), false)
        assertEquals(false, wave.repeat!!.radial)
    }

    @Test
    fun `the presets are registered with the runtime and evaluate the same state every time`() {
        for (id in MotionPresetDeclarations.REPEATER_PRESETS) {
            assertNotNull(BuildEffects.declarations[id], id)
        }
        val a = (0..20).map { RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Emphasis, it / 20f, none, false) }
        val b = (0..20).map { RepeaterPresets.evaluate(MotionPresetDeclarations.LETTER_FIELD, EffectBuildKind.Emphasis, it / 20f, none, false) }
        assertEquals(a, b)
    }

    // --- Every setting ends at rest ---------------------------------------------------------

    /** What a state shows: the original, then each copy, as (dx, dy, scale, turn, visible alpha). */
    private fun visible(state: LayerState, nodeRepeat: RepeatSpec?): List<FloatArray> {
        val motion = state.repeat
        val spec = nodeRepeat ?: motion?.fallback
        val effective = if (nodeRepeat != null && motion != null) motion.copy(copiesAlpha = 1f) else motion
        val originalAlpha = if (spec == null || spec.original) (motion?.originalAlpha ?: 1f) else 0f
        val out = mutableListOf(floatArrayOf(0f, 0f, 1f, 0f, originalAlpha * state.alpha))
        if (spec != null) {
            for (c in RepeaterMath.layout(spec, 200f, 80f, effective)) {
                out += floatArrayOf(c.dx, c.dy, c.scale, c.rotationDeg, c.alpha * state.alpha)
            }
        }
        return out
    }

    private fun assertSameView(before: List<FloatArray>, end: List<FloatArray>, label: String) {
        val n = maxOf(before.size, end.size)
        for (i in 0 until n) {
            val a = before.getOrNull(i)
            val b = end.getOrNull(i)
            if (a == null || b == null) {
                val only = a ?: b!!
                assertTrue(only[4] <= 0.01f, "$label: copy $i shows (alpha ${only[4]}) on one side only")
                continue
            }
            assertTrue(abs(a[4] - b[4]) <= 0.01f, "$label: copy $i alpha ${a[4]} vs ${b[4]}")
            if (maxOf(a[4], b[4]) <= 0.01f) continue
            assertTrue(abs(a[0] - b[0]) <= 0.5f && abs(a[1] - b[1]) <= 0.5f, "$label: copy $i at ${a[0]},${a[1]} vs ${b[0]},${b[1]}")
            assertTrue(abs(a[2] - b[2]) <= 0.01f && abs(a[3] - b[3]) <= 0.5f, "$label: copy $i scale/turn ${a[2]}/${a[3]} vs ${b[2]}/${b[3]}")
        }
    }

    private fun assertEndsAtRest(id: String, kind: EffectBuildKind, args: EffectArgs, label: String) {
        val stack = RepeatSpec(count = 30, step = Vec2(4.0, 4.0), colors = RepeatColorRamp("#FFFFFF", "#000000"))
        val field = RepeatSpec(layout = RepeatLayouts.GRID, columns = 9, rows = 7, spacing = Vec2(220.0, 90.0))
        for (nodeRepeat in listOf(stack, field, null)) {
            val before = RepeaterPresets.evaluate(id, kind, 1f - 1e-6f, args, false)
            val end = RepeaterPresets.evaluate(id, kind, 1f, args, false)
            assertSameView(visible(before, nodeRepeat), visible(end, nodeRepeat), "$label, repeat=${nodeRepeat?.layout ?: "none"}")
        }
    }

    @Test
    fun `every depthStack setting ends where it rests`() {
        for (turns in 0..20) {
            assertEndsAtRest(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, EffectArgs.of("turns" to turns), "turns $turns")
        }
        // Every value the declaration allows (0.5 to 50 in halves), plus off-grid values the runtime rounds.
        val cycles = (1..100).map { it / 2f } + listOf(0f, 0.25f, 1.25f, 2.7f, 49.9f)
        for (swing in listOf(30, 180)) {
            for (c in cycles) {
                val args = EffectArgs.of("swing" to swing, "cycles" to c)
                assertEndsAtRest(MotionPresetDeclarations.DEPTH_STACK, EffectBuildKind.Emphasis, args, "swing $swing cycles $c")
            }
        }
    }

    @Test
    fun `every letterField setting ends where it rests`() {
        for (kind in listOf(EffectBuildKind.Enter, EffectBuildKind.Exit, EffectBuildKind.Emphasis)) {
            for (mode in MotionPresetDeclarations.LETTER_FIELD_MODES) {
                for (cycles in listOf(0.25f, 1f, 1.25f, 2.7f)) {
                    for (fade in listOf(0f, 0.02f, 0.15f, 0.5f)) {
                        val args = EffectArgs.of("mode" to mode, "cycles" to cycles, "fade" to fade, "spread" to 0.7f)
                        assertEndsAtRest(MotionPresetDeclarations.LETTER_FIELD, kind, args, "$kind $mode cycles $cycles fade $fade")
                    }
                }
            }
        }
    }

    @Test
    fun `sways round to whole or half counts`() {
        assertEquals(0.5f, RepeaterPresets.sways(0f))
        assertEquals(0.5f, RepeaterPresets.sways(0.6f))
        assertEquals(1.5f, RepeaterPresets.sways(1.25f))
        assertEquals(3f, RepeaterPresets.sways(3.1f))
    }

    @Test
    fun `the fallback repeats follow the args`() {
        val stack = RepeaterPresets.depthStackFallback(EffectArgs.of("count" to 12, "distance" to 5, "angle" to 0))
        assertEquals(12, stack.count)
        assertEquals(5.0, stack.step!!.x, 1e-6)
        assertEquals(0.0, stack.step!!.y, 1e-6)
        val field = RepeaterPresets.letterFieldFallback(EffectArgs.of("columns" to 5, "rows" to 3))
        assertEquals(RepeatLayouts.GRID, field.layout)
        assertEquals(5, field.columns)
    }

    private fun doc(node: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "repeater",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun evaluate(d: DeckDocument, t: Float): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = 8000f),
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = 1),
            stageSize = Size(1920f, 1080f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        )
    }

    @Test
    fun `a looping depthStack reaches the node through the evaluator and never stops between loops`() {
        val node = NodeSpec(
            id = "word",
            frame = FrameSpec(0.0, 0.0, 600.0, 200.0),
            text = TextPayload(value = RichTextValue.Plain("DEPTH")),
            repeat = RepeatSpec(count = 30, step = Vec2(4.0, 4.0), colors = RepeatColorRamp("accent", "#1A1426")),
            builds = listOf(
                Build.Emphasis(
                    beat = 1,
                    effect = MotionPresetDeclarations.DEPTH_STACK,
                    args = mapOf("turns" to JsonPrimitive(1)),
                    durationMs = 4000,
                    repeat = BuildRepeat.Loop,
                ),
            ),
        )
        val d = doc(node)
        assertEquals(90f, assertNotNull(evaluate(d, 1000f).layerState.repeat).turnDeg, 0.5f)
        // The second loop repeats the first.
        assertEquals(evaluate(d, 1000f).layerState, evaluate(d, 5000f).layerState)
        assertEquals(evaluate(d, 2345f).layerState, evaluate(d, 2345f).layerState)
    }
}
