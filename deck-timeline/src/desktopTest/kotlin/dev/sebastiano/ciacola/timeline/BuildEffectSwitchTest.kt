package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Switching a build's effect keeps what the new effect can use and drops only what it cannot (#486):
 * the step, start, delay, duration and curve stay (but not the 0 ms of an instant effect); the direction, delivery unit, stagger and
 * `perBeat` stay while the new effect supports them.
 */
class BuildEffectSwitchTest {

    private val registry = BuildEffectRegistry.Standard
    private fun decl(id: String): BuildEffectDeclaration = checkNotNull(registry.find(id)) { "$id is declared" }

    private val curve = Curve.Bezier(0.2, 0.0, 0.0, 1.0)

    private val text = NodeSpec(
        id = "line",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("One two three"), style = "body"),
    )

    private val chart = NodeSpec(
        id = "bars",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 400.0),
        chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
    )

    @Test
    fun `start, delay, duration and curve stay across every kind`() {
        val enter = Build.Enter(beat = 2, id = "b", effect = "fadeMove", after = "title", delayMs = 120, durationMs = 700, curve = curve)
        for (kind in BuildEffectEdits.Kind.entries) {
            val target = if (kind == BuildEffectEdits.Kind.Emphasis) "jiggle" else "dissolve"
            val next = BuildEffectEdits.withEffect(enter, kind, decl(target), text)
            assertEquals(2, next.beat, "$kind keeps the step")
            assertEquals("b", next.id, "$kind keeps the id")
            assertEquals("title", next.after, "$kind keeps the start")
            assertEquals(120, next.delayMs, "$kind keeps the delay")
            assertEquals(700, next.durationMs, "$kind keeps the duration")
            assertEquals(curve, next.curve, "$kind keeps the curve")
        }
    }

    @Test
    fun `a Change replaced by an effect keeps its start and timing, and an effect turned into a Change keeps them too`() {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.3) }, after = "title", delayMs = 50, durationMs = 400, curve = curve)
        val exit = assertIs<Build.Exit>(BuildEffectEdits.withEffect(change, BuildEffectEdits.Kind.Exit, decl("dissolve"), text))
        assertEquals(listOf<Any?>(1, "title", 50, 400, curve), listOf(exit.beat, exit.after, exit.delayMs, exit.durationMs, exit.curve))

        val node = text.copy(builds = listOf(exit))
        val back = assertIs<Build.Change>(BuildChangeEdits.withBuildAsChange(node, 0).builds.single())
        assertEquals(listOf<Any?>(1, "title", 50, 400, curve), listOf(back.beat, back.after, back.delayMs, back.durationMs, back.curve))
        assertEquals(JsonPrimitive(1.0), back.set["opacity"], "the new Change starts where the element is")
    }

    @Test
    fun `an effect picked in place of an instant one gets its own duration`() {
        val appear = Build.Enter(beat = 1, effect = "appear", durationMs = 0)
        for (kind in BuildEffectEdits.Kind.entries) {
            val target = decl(if (kind == BuildEffectEdits.Kind.Emphasis) "jiggle" else "dissolve")
            assertEquals(target.defaultDurationMs, BuildEffectEdits.withEffect(appear, kind, target, text).durationMs, "$kind")
        }
        val kept = mapOf(appear.copy(durationMs = 300) to 300, Build.Enter(beat = 1, effect = "dissolve", durationMs = 0) to 0)
        for ((build, durationMs) in kept) {
            assertEquals(durationMs, BuildEffectEdits.withEffect(build, BuildEffectEdits.Kind.Enter, decl("fadeMove"), text).durationMs, "typed by the author")
        }
    }

    @Test
    fun `an instant effect picked in place of another one does not wait`() {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.3) }, durationMs = 400)
        for (kind in listOf(BuildEffectEdits.Kind.Enter, BuildEffectEdits.Kind.Exit)) {
            fun switched(from: Build) = BuildEffectEdits.withEffect(from, kind, decl("appear"), text).durationMs
            assertEquals(0, switched(Build.Exit(beat = 1, effect = "dissolve", durationMs = decl("dissolve").defaultDurationMs)), "$kind")
            assertEquals(0, switched(Build.Exit(beat = 1, effect = "dissolve", durationMs = 1200)), "$kind")
            assertEquals(0, switched(change), "$kind from a Change")
            assertEquals(300, switched(Build.Exit(beat = 1, effect = "appear", durationMs = 300)), "$kind, still the same effect")
        }
    }

    @Test
    fun `an instant effect does not keep a spring, which sets its own length`() {
        fun exitMs(curve: Curve): Int {
            val dissolve = Build.Exit(beat = 1, effect = "dissolve", durationMs = 500, curve = curve)
            val exit = BuildEffectEdits.withEffect(dissolve, BuildEffectEdits.Kind.Exit, decl("appear"), text)
            val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text.copy(builds = listOf(exit))))
            return SegmentPlanner.planSegment(DeckDocument(id = "d", slides = listOf(slide)), "s", beat = 1).tracks.single().durationMs
        }
        assertEquals(0, exitMs(Curve.Spring(0.8, 420.0)))
        assertEquals(0, exitMs(curve))
    }

    @Test
    fun `Keyboard types at its own speed unless the author chose a duration`() {
        fun switched(from: Build, to: String) = BuildEffectEdits.withEffect(from, BuildEffectEdits.Kind.Enter, decl(to), text).durationMs
        val dissolve = Build.Enter(beat = 1, effect = "dissolve", durationMs = decl("dissolve").defaultDurationMs)
        assertNull(switched(dissolve, "keyboard"), "the default of the old effect")
        assertNull(switched(Build.Enter(beat = 1, effect = "appear", durationMs = 0), "keyboard"))
        assertEquals(1200, switched(dissolve.copy(durationMs = 1200), "keyboard"), "typed by the author")
    }

    @Test
    fun `an effect picked in place of Keyboard does not last one keystroke`() {
        val keyboard = Build.Enter(beat = 1, effect = "keyboard", durationMs = 50)
        fun switched(from: Build) = BuildEffectEdits.withEffect(from, BuildEffectEdits.Kind.Enter, decl("fadeMove"), text).durationMs
        assertEquals(decl("fadeMove").defaultDurationMs, switched(keyboard))
        assertEquals(1200, switched(keyboard.copy(durationMs = 1200)), "typed by the author")
    }

    @Test
    fun `a tint on an element in the accent starts with another color`() {
        val accent = JsonPrimitive("foreground")
        fun colorOn(node: NodeSpec, effect: String = "colorPulse") = BuildEffectEdits.argsOf(
            BuildEffectEdits.withEffect(Build.Emphasis(beat = 1, effect = "pulse"), BuildEffectEdits.Kind.Emphasis, decl(effect), node),
        )["color"]
        fun shape(fill: Fill?, stroke: StrokeSpec? = null) = NodeSpec(id = "box", shape = ShapePayload(ShapeGeometry.Rect, fill = fill, stroke = stroke))
        fun words(color: String?, value: RichTextValue = RichTextValue.Plain("One")) = NodeSpec(id = "words", text = TextPayload(value = value, color = color))

        assertEquals(accent, colorOn(shape(Fill.Solid("accent"))))
        assertEquals(accent, colorOn(shape(Fill.Solid("accent")), "colorSweep"))
        assertEquals(accent, colorOn(shape(Fill.Solid("@palette.accent"))))
        assertEquals(accent, colorOn(shape(fill = null, stroke = StrokeSpec(color = "accent", width = 4.0))))
        assertEquals(accent, colorOn(words("accent")))
        fun line(stroke: String) = NodeSpec(
            id = "line",
            shape = ShapePayload(ShapeGeometry.Line, fill = Fill.Solid("accent"), stroke = StrokeSpec(color = stroke, width = 4.0)),
        )
        assertEquals(accent, colorOn(line("accent")))
        assertNull(colorOn(line("foreground")), "the fill of a line does not show")

        assertNull(colorOn(shape(Fill.Solid("surface"))), "the accent shows on another color")
        assertNull(colorOn(words(null)))
        assertNull(colorOn(words("accent", RichTextValue.Runs(listOf(TextRun(text = "One", color = "muted"))))), "it shows on some words")
        assertNull(colorOn(shape(Fill.Solid("accent")), "depthStack"))
    }

    @Test
    fun `the color that the author chose for a tint stays`() {
        val box = NodeSpec(id = "box", shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("accent")))
        val chosen = Build.Emphasis(beat = 1, effect = "colorPulse", args = mapOf("color" to JsonPrimitive("#FF0000")))
        assertEquals(chosen.args, BuildEffectEdits.argsOf(BuildEffectEdits.withEffect(chosen, BuildEffectEdits.Kind.Emphasis, decl("colorPulse"), box)))
    }

    @Test
    fun `a direction stays only when the new effect declares it`() {
        val enter = Build.Enter(beat = 1, effect = "fadeMove", direction = "up")
        assertEquals("up", BuildEffectEdits.directionOf(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("moveIn"), text)))
        assertNull(BuildEffectEdits.directionOf(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("dissolve"), text)))
    }

    @Test
    fun `arguments stay for the same effect and start from the new effect's defaults otherwise`() {
        val args = mapOf("distance" to JsonPrimitive(200.0))
        val enter = Build.Enter(beat = 1, effect = "fadeMove", args = args)
        assertEquals(args, BuildEffectEdits.argsOf(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("fadeMove"), text)))
        assertEquals(emptyMap(), BuildEffectEdits.argsOf(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("moveIn"), text)))
    }

    @Test
    fun `a zoom that changes between enter and exit swaps its start and end scale`() {
        val enterArgs = mapOf("fromScale" to JsonPrimitive(0.5), "originX" to JsonPrimitive(0.0))
        val exitArgs = mapOf("toScale" to JsonPrimitive(0.5), "originX" to JsonPrimitive(0.0))
        val enter = Build.Enter(beat = 1, effect = "zoom", args = enterArgs)
        val exit = BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("zoom"), text)
        assertEquals(exitArgs, BuildEffectEdits.argsOf(exit), "the exit shrinks to the size that the enter grew from")
        assertEquals(enterArgs, BuildEffectEdits.argsOf(BuildEffectEdits.withEffect(exit, BuildEffectEdits.Kind.Enter, decl("zoom"), text)))
        assertEquals(enterArgs, BuildEffectEdits.argsOf(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Enter, decl("zoom"), text)))
    }

    @Test
    fun `a piece unit and its stagger stay while the new effect can split the element`() {
        val stagger = Stagger(ms = 60)
        val enter = Build.Enter(beat = 1, effect = "fadeMove", by = DeliveryBy.Word, stagger = stagger)
        val exit = assertIs<Build.Exit>(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Exit, decl("dissolve"), text))
        assertEquals(DeliveryBy.Word, exit.by)
        assertEquals(stagger, exit.stagger)
    }

    @Test
    fun `an effect that paints the whole element drops the piece unit and the stagger that only pieces use`() {
        val enter = Build.Enter(beat = 1, effect = "fadeMove", by = DeliveryBy.Word, stagger = Stagger(ms = 60))
        val whole = assertIs<Build.Enter>(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Enter, decl("trace"), text))
        assertEquals(DeliveryBy.Whole, whole.by)
        assertNull(whole.stagger)
    }

    @Test
    fun `a stagger on a whole build stays as the author wrote it`() {
        val stagger = Stagger(ms = 60)
        val enter = Build.Enter(beat = 1, effect = "fadeMove", stagger = stagger)
        assertEquals(stagger, assertIs<Build.Enter>(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Enter, decl("trace"), text)).stagger)
    }

    @Test
    fun `perBeat stays while the chart still splits and goes when the new effect plays the chart whole`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true)
        val split = assertIs<Build.Enter>(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Enter, decl("fadeMove"), chart))
        assertEquals(DeliveryBy.Set, split.by)
        assertTrue(split.perBeat)

        val whole = assertIs<Build.Enter>(BuildEffectEdits.withEffect(enter, BuildEffectEdits.Kind.Enter, decl("trace"), chart))
        assertEquals(DeliveryBy.Whole, whole.by)
        assertFalse(whole.perBeat, "perBeat needs chart pieces, which a whole build does not have")
    }

    @Test
    fun `an emphasis's repeat stays only while the build is an emphasis`() {
        val emphasis = Build.Emphasis(beat = 1, effect = "jiggle", repeat = BuildRepeat.Count(3), autoReverse = true)
        val again = assertIs<Build.Emphasis>(BuildEffectEdits.withEffect(emphasis, BuildEffectEdits.Kind.Emphasis, decl("jiggle"), text))
        assertEquals(BuildRepeat.Count(3), again.repeat)
        assertTrue(again.autoReverse)
        assertIs<Build.Exit>(BuildEffectEdits.withEffect(emphasis, BuildEffectEdits.Kind.Exit, decl("dissolve"), text))
    }
}
