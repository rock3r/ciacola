package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The node `repeat`: copy layout, ramps, motion, determinism and its lint. */
class RepeaterTest {

    @Test
    fun `a line repeat places copy k at k steps, farthest first, with ramps from near to far`() {
        val spec = RepeatSpec(
            count = 4,
            step = Vec2(2.0, 3.0),
            opacity = RepeatRamp(from = 1.0, to = 0.4),
            scale = RepeatRamp(from = 1.0, to = 0.7),
            colors = RepeatColorRamp(from = "accent", to = "#000000"),
        )
        val copies = RepeaterMath.layout(spec, 100f, 50f)
        assertEquals(4, copies.size)
        assertEquals(listOf(8f, 6f, 4f, 2f), copies.map { it.dx })
        assertEquals(listOf(12f, 9f, 6f, 3f), copies.map { it.dy })
        assertEquals(0.4f, copies.first().alpha, 1e-5f)
        assertEquals(1f, copies.last().alpha, 1e-5f)
        assertEquals(0.7f, copies.first().scale, 1e-5f)
        assertEquals(1f, copies.first().colorT, 1e-5f)
        assertEquals(0f, copies.last().colorT, 1e-5f)
    }

    @Test
    fun `without colors the copies keep the content colours`() {
        val copies = RepeaterMath.layout(RepeatSpec(count = 3), 10f, 10f)
        assertTrue(copies.all { it.colorT.isNaN() })
        assertEquals(RepeatDefaults.LINE_COUNT, RepeaterMath.layout(RepeatSpec(), 10f, 10f).size)
    }

    @Test
    fun `a grid skips its centre cell and draws the corners first`() {
        val spec = RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 3, spacing = Vec2(10.0, 20.0))
        val copies = RepeaterMath.layout(spec, 5f, 5f)
        assertEquals(8, copies.size)
        assertEquals(8, RepeaterMath.copyCount(spec))
        assertTrue(copies.none { it.dx == 0f && it.dy == 0f })
        assertEquals(setOf(10f, -10f), copies.take(4).map { it.dx }.toSet())
        assertEquals(setOf(20f, -20f), copies.take(4).map { it.dy }.toSet())
        // An even grid has no centre cell, so every cell is a copy.
        assertEquals(12, RepeaterMath.copyCount(RepeatSpec(layout = RepeatLayouts.GRID, columns = 4, rows = 3)))
    }

    @Test
    fun `every ramp gives from to the nearest copies and to to the farthest, in every layout`() {
        // Square pitch, so a copy's distance from the original is the length of its offset.
        val layouts = mapOf(
            "line" to RepeatSpec(count = 6, step = Vec2(3.0, 4.0)),
            "grid 3x3" to RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 3, spacing = Vec2(10.0, 10.0)),
            "grid 7x5" to RepeatSpec(layout = RepeatLayouts.GRID, columns = 7, rows = 5, spacing = Vec2(10.0, 10.0)),
            "grid 4x3" to RepeatSpec(layout = RepeatLayouts.GRID, columns = 4, rows = 3, spacing = Vec2(10.0, 10.0)),
            "grid 1x5" to RepeatSpec(layout = RepeatLayouts.GRID, columns = 1, rows = 5, spacing = Vec2(10.0, 10.0)),
        )
        val channels: Map<String, Pair<(RepeatSpec) -> RepeatSpec, (RepeatCopy) -> Float>> = mapOf(
            "opacity" to Pair({ s -> s.copy(opacity = RepeatRamp(1.0, 0.0)) }, { c -> c.alpha }),
            "scale" to Pair({ s -> s.copy(scale = RepeatRamp(1.0, 0.4)) }, { c -> c.scale }),
            "rotation" to Pair({ s -> s.copy(rotation = RepeatRamp(0.0, 90.0)) }, { c -> c.rotationDeg }),
            "colors" to Pair({ s -> s.copy(colors = RepeatColorRamp("#FFFFFF", "#000000")) }, { c -> c.colorT }),
        )
        val ends = mapOf("opacity" to (1f to 0f), "scale" to (1f to 0.4f), "rotation" to (0f to 90f), "colors" to (0f to 1f))
        for ((layoutName, layout) in layouts) {
            for ((channel, def) in channels) {
                for (original in listOf(true, false)) {
                    val case = "$layoutName, $channel, original=$original"
                    val copies = RepeaterMath.layout(def.first(layout.copy(original = original)), 50f, 50f)
                    val dist = copies.map { kotlin.math.hypot(it.dx, it.dy) }
                    val near = dist.min()
                    val far = dist.max()
                    assertTrue(far - near > 1e-3f, "$case: the layout needs copies at different distances")
                    val (from, to) = ends.getValue(channel)
                    copies.forEachIndexed { i, copy ->
                        val value = def.second(copy)
                        if (abs(dist[i] - near) < 1e-3f) assertEquals(from, value, 1e-5f, "$case: nearest copy $i")
                        if (abs(dist[i] - far) < 1e-3f) assertEquals(to, value, 1e-5f, "$case: farthest copy $i")
                    }
                    // Drawing order is farthest first, so the last copy drawn is a nearest one.
                    assertEquals(from, def.second(copies.last()), 1e-5f, "$case: last copy drawn")
                    assertEquals(to, def.second(copies.first()), 1e-5f, "$case: first copy drawn")
                }
            }
        }
    }

    @Test
    fun `a grid whose copies are all equally far gives them the from value`() {
        val copies = RepeaterMath.layout(
            RepeatSpec(layout = RepeatLayouts.GRID, columns = 2, rows = 2, opacity = RepeatRamp(1.0, 0.0)),
            10f,
            10f,
        )
        assertEquals(4, copies.size)
        assertTrue(copies.all { it.alpha == 1f })
    }

    @Test
    fun `a grid reveal still follows the distance from the centre`() {
        // The nearest cells sit one cell from the centre of a 3x3 grid, so they start revealing
        // at 1/sqrt(2) of the spread, not at once.
        val spec = RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 3)
        val copies = RepeaterMath.layout(spec, 10f, 10f, RepeatMotion(reveal = 0.3f, revealSpread = 0.7f))
        val start = 0.7f / kotlin.math.sqrt(2f)
        assertTrue(start > 0.3f)
        assertTrue(copies.all { it.alpha == 0f })
    }

    @Test
    fun `the grid pitch defaults to the node size`() {
        val copies = RepeaterMath.layout(RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 1), 100f, 40f)
        assertEquals(setOf(-110f, 110f), copies.map { it.dx }.toSet())
    }

    @Test
    fun `the layout is a pure function of its inputs`() {
        val spec = RepeatSpec(layout = RepeatLayouts.GRID, columns = 9, rows = 7, opacity = RepeatRamp(0.8, 0.2))
        val motion = RepeatMotion(wave = 0.7f, wavePhase = 0.37f, phasePerCopy = 0.12f, liftEm = 0.25f, swell = 0.15f, tiltDeg = 8f, dim = 0.5f)
        val a = RepeaterMath.layout(spec, 260f, 80f, motion)
        val b = RepeaterMath.layout(spec.copy(), 260f, 80f, motion.copy())
        assertEquals(a, b)
    }

    @Test
    fun `turning a line rotates its step`() {
        val copies = RepeaterMath.layout(RepeatSpec(count = 1, step = Vec2(10.0, 0.0)), 10f, 10f, RepeatMotion(turnDeg = 90f))
        assertEquals(0f, copies.single().dx, 1e-4f)
        assertEquals(10f, copies.single().dy, 1e-4f)
    }

    @Test
    fun `a reveal shows near copies before far ones`() {
        val spec = RepeatSpec(layout = RepeatLayouts.GRID, columns = 5, rows = 5)
        val half = RepeaterMath.layout(spec, 10f, 10f, RepeatMotion(reveal = 0.4f, revealSpread = 0.7f))
        assertTrue(half.first().alpha < half.last().alpha)
        assertTrue(RepeaterMath.layout(spec, 10f, 10f, RepeatMotion(reveal = 0f)).all { it.alpha == 0f })
        assertEquals(RepeaterMath.layout(spec, 10f, 10f), RepeaterMath.layout(spec, 10f, 10f, RepeatMotion()))
    }

    @Test
    fun `the hard cap bounds a huge repeat`() {
        assertEquals(RepeatDefaults.COPY_HARD_CAP, RepeaterMath.layout(RepeatSpec(count = 100_000), 1f, 1f).size)
        val grid = RepeatSpec(layout = RepeatLayouts.GRID, columns = 100, rows = 100)
        assertEquals(RepeatDefaults.COPY_HARD_CAP, RepeaterMath.layout(grid, 1f, 1f).size)
    }

    @Test
    fun `a wave travels left to right across the columns, a ripple out from the centre`() {
        val row = RepeatSpec(layout = RepeatLayouts.GRID, columns = 5, rows = 1, spacing = Vec2(100.0, 100.0))
        val wave = RepeatMotion(wave = 1f, wavePhase = 0.3f, phasePerCopy = 0.1f, liftEm = 1f, radial = false)
        fun liftAt(motion: RepeatMotion, dx: Float) = RepeaterMath.layout(row, 100f, 40f, motion).single { it.dx == dx }.dy
        // The rightmost column (dx 200) shows what the leftmost (dx -200) showed four columns of delay earlier.
        assertEquals(liftAt(wave.copy(wavePhase = 0.3f - 0.4f), -200f), liftAt(wave, 200f), 1e-4f)
        assertTrue(abs(liftAt(wave, -200f) - liftAt(wave, 200f)) > 1f, "a wave is not mirrored about the centre")
        val ripple = wave.copy(radial = true)
        assertEquals(liftAt(ripple, -200f), liftAt(ripple, 200f), 1e-4f, "a ripple is mirrored about the centre")
    }

    @Test
    fun `a huge grid loads, warns over budget and lays out only the hard cap`() {
        // 50000 × 50000 overflows an Int; the layout must not multiply or allocate that many cells.
        val json = """
            {"format": 1, "id": "huge", "slides": [{"id": "s0", "nodes": [
              {"id": "w", "text": {"value": "X"}, "repeat": {"layout": "grid", "columns": 50000, "rows": 50000}}
            ]}]}
        """.trimIndent()
        val result = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json))
        assertTrue(result.lintIssues.any { it.code == "REPEAT_OVER_BUDGET" }, "lint: ${result.lintIssues.map { it.code }}")
        val spec = result.document.slides.single().nodes.single().repeat!!
        assertEquals(RepeatDefaults.COPY_HARD_CAP, RepeaterMath.layout(spec, 10f, 10f).size)
    }

    private fun issuesFor(node: NodeSpec): List<DocumentIssue> {
        val doc = DeckDocument(
            id = "repeat",
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
        return DeckDocumentCodec.validate(doc).filter { it.code.startsWith("REPEAT_") || it.code.startsWith("EFFECT_ARG_") }
    }

    private fun textNode(repeat: RepeatSpec?, builds: List<Build> = emptyList()) = NodeSpec(
        id = "word",
        text = TextPayload(value = RichTextValue.Plain("DEPTH")),
        repeat = repeat,
        builds = builds,
    )

    @Test
    fun `a valid repeat lints cleanly`() {
        assertEquals(emptyList(), issuesFor(textNode(RepeatSpec(count = 30, step = Vec2(4.0, 4.0), colors = RepeatColorRamp("accent", "#1A1426")))))
        assertEquals(
            emptyList(),
            issuesFor(textNode(RepeatSpec(layout = RepeatLayouts.GRID, columns = 9, rows = 7, spacing = Vec2(200.0, 80.0)))),
        )
    }

    @Test
    fun `invalid repeat fields are lint errors`() {
        val codes = issuesFor(
            textNode(
                RepeatSpec(
                    count = -1,
                    layout = "spiral",
                    scale = RepeatRamp(from = 0.0),
                    opacity = RepeatRamp(to = 1.5),
                    colors = RepeatColorRamp("accent", "#12"),
                ),
            ),
        )
        val errors = codes.filter { it.severity == IssueSeverity.LintError }.map { it.code }.toSet()
        assertEquals(setOf("REPEAT_UNKNOWN_LAYOUT", "REPEAT_BAD_RANGE", "REPEAT_BAD_COLOR"), errors)
        assertEquals(3, codes.count { it.code == "REPEAT_BAD_RANGE" })
    }

    @Test
    fun `too many copies and fields the layout ignores are warnings`() {
        val over = issuesFor(textNode(RepeatSpec(count = RepeatDefaults.COPY_BUDGET + 1))).single()
        assertEquals("REPEAT_OVER_BUDGET", over.code)
        assertEquals(IssueSeverity.LintWarning, over.severity)
        val ignored = issuesFor(textNode(RepeatSpec(layout = RepeatLayouts.GRID, count = 3)))
        assertEquals(listOf("REPEAT_FIELD_IGNORED"), ignored.map { it.code })
    }

    @Test
    fun `preset args are range-checked and a preset without repeat warns`() {
        val build = Build.Emphasis(
            beat = 1,
            effect = MotionPresetDeclarations.DEPTH_STACK,
            args = mapOf("count" to JsonPrimitive(5000), "angle" to JsonPrimitive(45)),
        )
        val issues = issuesFor(textNode(repeat = null, builds = listOf(build)))
        assertTrue(issues.any { it.code.startsWith("EFFECT_ARG_") && it.address.endsWith("/args/count") }, issues.toString())
        assertTrue(issues.any { it.code == "REPEAT_PRESET_WITHOUT_REPEAT" })
        val field = Build.Enter(beat = 1, effect = MotionPresetDeclarations.LETTER_FIELD, args = mapOf("mode" to JsonPrimitive("spin")))
        assertTrue(issuesFor(textNode(RepeatSpec(layout = RepeatLayouts.GRID), listOf(field))).any { it.code.startsWith("EFFECT_ARG_") })
    }

    @Test
    fun `a repeat that a change build sets is linted, and counts for a preset`() {
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject { putJsonObject("repeat") { put("count", -1) } },
        )
        val bad = issuesFor(textNode(repeat = null, builds = listOf(change)))
        val range = bad.single { it.code == "REPEAT_BAD_RANGE" }
        assertTrue(range.address.endsWith("/set/repeat/count"), range.address)

        val adds = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("repeat") { put("count", 5) } })
        val preset = Build.Emphasis(beat = 1, effect = MotionPresetDeclarations.DEPTH_STACK)
        assertEquals(emptyList(), issuesFor(textNode(repeat = null, builds = listOf(adds, preset))))
    }

    @Test
    fun `both presets are declared in the registry with their args`() {
        val stack = assertIs<BuildEffectDeclaration>(BuildEffectRegistry.Standard.find(MotionPresetDeclarations.DEPTH_STACK))
        assertTrue(stack.args.map { it.name }.containsAll(setOf("turns", "swing", "cycles", "count", "distance", "angle", "nearColor", "farColor")))
        val field = assertIs<BuildEffectDeclaration>(BuildEffectRegistry.Standard.find(MotionPresetDeclarations.LETTER_FIELD))
        assertTrue(field.args.map { it.name }.containsAll(setOf("mode", "lift", "swell", "tilt", "dim", "columns", "rows")))
    }

    @Test
    fun `the sample deck decodes and lints cleanly`() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/decks/repeater.deck.json") }
            .first { it.isFile }
        val result = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val repeatIssues = result.lintIssues.filter { it.code.startsWith("REPEAT_") || it.code.startsWith("EFFECT_") }
        assertEquals(emptyList(), repeatIssues)
        assertTrue(result.document.slides.flatMap { it.nodes }.count { it.repeat != null } == 2)
    }
}
