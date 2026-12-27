package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.DeckAgentCliCapture
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.render.StagePickMatch
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class CapturePickTest {

    private val dissolve = TransitionSpec(type = TransitionType.Dissolve, durationMs = 1_000, curve = Curve.Linear)

    private fun box(id: String, x: Double, y: Double, w: Double, h: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, w, h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    private fun slide(id: String, vararg nodes: NodeSpec, beats: Int = 1, transition: TransitionSpec = dissolve) = SlideSpec(
        id = id,
        title = id,
        background = Fill.Solid("#000000"),
        beats = List(beats) { BeatSpec() },
        nodes = nodes.toList(),
        transition = transition,
    )

    /** Captures one frame per target of a deck with [slides]. */
    private fun capture(slides: List<SlideSpec>, frames: List<FrameTarget>): CaptureResult {
        val dir = Files.createTempDirectory("ciacola-pick-")
        try {
            Files.writeString(
                Files.createDirectories(dir.resolve("pick.assets")).resolve("red.svg"),
                """<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" fill="#FF0000"/></svg>""",
            )
            val deck = dir.resolve("pick.deck.json")
            Files.writeString(deck, CanonicalJson.print(DeckDocument(id = "pick", title = "Pick", slides = slides)))
            return CaptureService().capture(
                CaptureRequest(
                    deck = deck.toString(),
                    decksDir = dir.toString(),
                    frames = frames,
                    // A quarter of the stage, so a mix-up of pixels and stage units shows.
                    width = 480,
                    height = 270,
                    outDir = dir.resolve("out").toString(),
                ),
            )
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun picks(slide: SlideSpec, beat: Int, atMs: Int?, vararg points: PickPoint): List<CapturePick> =
        capture(listOf(slide), points.map { FrameTarget(slide = slide.id, beat = beat, atMs = atMs, pick = it) })
            .files.map { assertNotNull(it.pick) }

    private val CapturePick.ids: List<String> get() = elements.map { it.id }

    @Test
    fun `a moving element is found where it is now and not where it was`() {
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject { putJsonObject("frame") { put("x", 1_100) } },
            durationMs = 1_000,
            curve = Curve.Linear,
        )
        val mover = box("mover", 100.0, 100.0, 200.0, 200.0, "#FF0000").copy(builds = listOf(change))
        val (now, before, after) = picks(
            slide("move", mover, beats = 2), beat = 1, atMs = 500, PickPoint(700.0, 200.0), PickPoint(200.0, 200.0), PickPoint(1_200.0, 200.0),
        )

        assertEquals(listOf("mover"), now.ids)
        assertEquals("#FF0000", now.color)
        val element = now.elements.single()
        assertEquals("shape", element.kind)
        assertEquals("move", element.slideId)
        assertEquals(1_100.0, element.frame!!.x, 1.0)
        assertEquals(600.0, element.drawn!!.x, 5.0)
        assertEquals(-500.0, element.transform.translateX, 5.0)
        assertEquals(1.0, element.opacity)
        val build = element.builds.single()
        assertEquals("change", build.kind)
        assertNull(build.effect)
        assertEquals(1, build.beat)
        assertEquals(0.5, build.progress, 0.01)

        for (empty in listOf(before, after)) {
            assertEquals(emptyList(), empty.ids)
            assertEquals("#000000", empty.color)
        }
    }

    @Test
    fun `the topmost element comes first and hidden ones are left out`() {
        val inside = box("inside", 300.0, 0.0, 300.0, 100.0, "#FFFFFF")
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(500.0, 500.0, 400.0, 400.0),
            opacity = 0.5,
            stack = ContainerPayload(children = listOf(inside), surface = SurfaceSpec(fill = Fill.Solid("#00FF00")), clip = true),
        )
        val later = box("later", 0.0, 0.0, 1_920.0, 1_080.0, "#FFFF00")
            .copy(builds = listOf(Build.Enter(beat = 1, effect = "dissolve")))
        val clear = box("clear", 0.0, 0.0, 1_920.0, 1_080.0, "#FF00FF").copy(opacity = 0.0)
        val (overlap, child, cutOff) = picks(
            slide("layers", box("low", 400.0, 400.0, 400.0, 400.0, "#0000FF"), card, later, clear, beats = 2),
            beat = 0,
            atMs = null,
            PickPoint(600.0, 700.0),
            PickPoint(850.0, 550.0),
            // Inside the frame of "inside", outside the container that clips it.
            PickPoint(950.0, 550.0),
        )

        assertEquals(listOf("card", "low"), overlap.ids)
        assertEquals(listOf(0.5, 1.0), overlap.elements.map { it.opacity })
        assertEquals(listOf("inside", "card"), child.ids)
        assertEquals(listOf("card"), child.elements.first().containers)
        assertEquals(0.5, child.elements.first().opacity)
        assertEquals(800.0, child.elements.first().frame!!.x)
        assertEquals(emptyList(), child.elements.first().builds)
        assertEquals(emptyList(), cutOff.ids)
        assertEquals("#000000", cutOff.color)
    }

    @Test
    fun `an element is found through its own rotation and scale`() {
        // Drawn from 1400 to 1600 across and from 550 to 950 down.
        val turned = box("turned", 1_400.0, 700.0, 200.0, 100.0, "#00FFFF").copy(rotation = 90.0, scale = ScaleValue.Uniform(2.0))
        val (inside, outside) = picks(slide("turn", turned), beat = 0, atMs = null, PickPoint(1_500.0, 900.0), PickPoint(1_680.0, 750.0))

        val element = inside.elements.single()
        assertEquals("#00FFFF", inside.color)
        assertEquals(700.0, element.frame!!.y)
        assertEquals(550.0, element.drawn!!.y, 0.5)
        assertEquals(400.0, element.drawn!!.h, 0.5)
        assertEquals(90.0, element.transform.rotation!!, 0.1)
        assertEquals(2.0, element.transform.scaleX!!, 0.01)
        assertEquals(0.0, element.transform.translateX, 0.1)
        assertNull(element.transform.corners)
        assertEquals(emptyList(), outside.ids)
    }

    @Test
    fun `the part that a wipe still hides is not listed`() {
        val wipe = Build.Enter(beat = 1, effect = "wipe", direction = "leftToRight", durationMs = 1_000, curve = Curve.Linear)
        val wiped = box("wiped", 0.0, 0.0, 1_000.0, 200.0, "#FFFFFF").copy(builds = listOf(wipe))
        val (shown, hidden) = picks(slide("wipe", wiped, beats = 2), beat = 1, atMs = 500, PickPoint(200.0, 100.0), PickPoint(800.0, 100.0))

        assertEquals(listOf("wiped"), shown.ids)
        assertEquals("#FFFFFF", shown.color)
        assertEquals("enter" to "wipe", shown.elements.single().builds.single().let { it.kind to it.effect })
        assertEquals(emptyList(), hidden.ids)
        assertEquals("#000000", hidden.color)
    }

    @Test
    fun `a connector counts only on its line`() {
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "from", to = "to", fromAnchor = "right", toAnchor = "left"))
        val (line, beside) = picks(
            slide("connect", box("from", 100.0, 700.0, 100.0, 100.0, "#FFFFFF"), box("to", 700.0, 700.0, 100.0, 100.0, "#FFFFFF"), link),
            beat = 0,
            atMs = null,
            PickPoint(450.0, 750.0),
            PickPoint(450.0, 800.0),
        )
        assertEquals(listOf("link"), line.ids)
        assertNull(line.elements.single().frame)
        assertEquals(emptyList(), beside.ids)
    }

    @Test
    fun `a connector that a build turns in 3D is found where it is drawn`() {
        val drum = Build.Enter(beat = 1, effect = "drum", durationMs = 1_000)
        val ends = listOf(box("from", 400.0, 150.0, 100.0, 100.0, "#FF0000"), box("to", 1_400.0, 150.0, 100.0, 100.0, "#FF0000"))
        val link = NodeSpec(
            id = "link",
            connector = ConnectorPayload(
                from = "from", to = "to", fromAnchor = "right", toAnchor = "left", stroke = StrokeSpec(color = "#FFFFFF", width = 40.0),
            ),
        )
        val turned = slide("turned", *ends.toTypedArray(), link.copy(builds = listOf(drum)), beats = 2)
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 1_920.0, 1_080.0),
            stack = ContainerPayload(children = ends + link),
            builds = listOf(drum),
        )
        // The middles of pixels from the top to the bottom of the stage, halfway along the line.
        val column = (2..1_078 step 8).map { PickPoint(958.0, it.toDouble()) }
        for (slide in listOf(turned, slide("inTurned", group, beats = 2))) {
            val picks = picks(slide, beat = 1, atMs = 300, *column.toTypedArray())
            val lineColor = picks.map { it.color }.filter { it != "#000000" }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            assertNotNull(lineColor, "${slide.id}: the line is not in the picture")
            for (pick in picks) {
                // The other colours are the edges of the line, where a pixel is only partly covered.
                if (pick.color == lineColor) assertEquals(listOf("link"), pick.ids, "${slide.id}: on the line at ${pick.y}")
                if (pick.color == "#000000") assertEquals(emptyList(), pick.ids, "${slide.id}: beside the line at ${pick.y}")
            }
            // The line is at 180 to 220 without the turn.
            val flat = picks.filter { it.y in 185.0..215.0 }
            assertTrue(flat.isNotEmpty() && flat.all { it.color == "#000000" && it.ids.isEmpty() }, "${slide.id}: the place without the turn")
        }
    }

    @Test
    fun `the surface of a container fades apart from its children`() {
        val byChild = Build.Enter(
            beat = 1,
            effect = "dissolve",
            by = DeliveryBy.Child,
            stagger = Stagger(manual = mapOf("first" to 300, "second" to 600)),
            durationMs = 400,
            curve = Curve.Linear,
        )
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(500.0, 500.0, 400.0, 400.0),
            stack = ContainerPayload(
                children = listOf(box("first", 0.0, 0.0, 100.0, 100.0, "#FFFFFF"), box("second", 200.0, 200.0, 100.0, 100.0, "#FFFFFF")),
                surface = SurfaceSpec(fill = Fill.Solid("#00FF00")),
            ),
            builds = listOf(byChild),
        )
        val slide = slide("fade", card, beats = 2)

        // The build plays, but its first piece has not started.
        val waiting = picks(slide, beat = 1, atMs = 150, PickPoint(850.0, 850.0)).single()
        assertEquals("#000000", waiting.color)
        assertEquals(emptyList(), waiting.ids)

        val (onFirst, onSecond) = picks(slide, beat = 1, atMs = 500, PickPoint(550.0, 550.0), PickPoint(750.0, 750.0))
        assertEquals(listOf("first", "card"), onFirst.ids)
        // The fade of the surface does not count again for the child.
        for (element in onFirst.elements) assertEquals(0.5, element.opacity, 0.05, element.id)
        assertEquals(listOf("card"), onSecond.ids)
    }

    @Test
    fun `the part of a fill that is not drawn in yet is not listed`() {
        val draw = Build.Enter(beat = 1, effect = "lineDraw", durationMs = 1_000, curve = Curve.Linear)
        val bar = box("bar", 0.0, 0.0, 1_000.0, 200.0, "#FFFFFF").copy(builds = listOf(draw))
        val (shown, hidden) = picks(slide("draw", bar, beats = 2), beat = 1, atMs = 500, PickPoint(200.0, 100.0), PickPoint(800.0, 100.0))
        assertEquals("#FFFFFF", shown.color)
        assertEquals(listOf("bar"), shown.ids)
        assertEquals("#000000", hidden.color)
        assertEquals(emptyList(), hidden.ids)
    }

    @Test
    fun `a shape that paints nothing is not listed`() {
        val clear = box("clear", 0.0, 0.0, 400.0, 400.0, "#00000000")
        val empty = clear.copy(id = "empty", shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val pick = picks(slide("nothing", box("low", 0.0, 0.0, 400.0, 400.0, "#0000FF"), clear, empty), beat = 0, atMs = null, PickPoint(200.0, 200.0))
        assertEquals(listOf("low"), pick.single().ids)
    }

    @Test
    fun `elements whose colours are all transparent are not listed`() {
        val clear = "#00000000"
        val clearGradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, clear), GradientStop(1.0, clear))))
        val frame = FrameSpec(0.0, 0.0, 400.0, 400.0)
        fun words(id: String, value: RichTextValue, color: String? = null) =
            NodeSpec(id = id, frame = frame, text = TextPayload(value = value, size = 80.0, color = color))
        val rows = listOf(listOf("One", "Two"), listOf("Three", "Four"))
        val hidden = listOf(
            NodeSpec(id = "gradient", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = clearGradient)),
            NodeSpec(id = "surface", frame = frame, stack = ContainerPayload(surface = SurfaceSpec(fill = clearGradient))),
            words("text", RichTextValue.Plain("Words"), color = clear),
            words("blank", RichTextValue.Plain("  ")),
            words("run", RichTextValue.Runs(listOf(TextRun("Words", color = clear)))),
            NodeSpec(
                id = "table",
                frame = frame,
                table = TablePayload(rows = rows, textColor = clear, headerFill = clear, bandFill = clear, lineColor = clear),
            ),
            NodeSpec(id = "markColor", mark = MarkPayload(anchor = "shown", color = clear)),
            NodeSpec(id = "markOpacity", mark = MarkPayload(anchor = "shown", opacity = 0.0)),
        )
        // Each of these has one part that shows.
        val shown = listOf(
            words("shown", RichTextValue.Runs(listOf(TextRun("Words", color = "#FFFFFF"))), color = clear),
            NodeSpec(id = "lines", frame = frame, table = TablePayload(rows = rows, textColor = clear, headerFill = clear)),
        )
        val pick = picks(slide("clear", *(shown + hidden).toTypedArray()), beat = 0, atMs = null, PickPoint(200.0, 200.0)).single()
        assertEquals(listOf("lines", "shown"), pick.ids)
        assertEquals(List(2) { StagePickMatch.Frame }, pick.elements.map { it.match })
    }

    @Test
    fun `a solid border is above what the container holds`() {
        fun card(id: String, y: Double, dash: List<Double>?, radius: Double? = null) = NodeSpec(
            id = id,
            frame = FrameSpec(0.0, y, 400.0, 400.0),
            stack = ContainerPayload(
                children = listOf(box("in-$id", 0.0, 0.0, 400.0, 400.0, "#FF0000")),
                surface = SurfaceSpec(stroke = StrokeSpec(color = "#00FF00", width = 40.0, dash = dash), cornerRadius = radius),
            ),
        )
        val (border, middle, dashed, curve) = picks(
            slide(
                "borders",
                card("solid", 0.0, null),
                card("dashed", 500.0, listOf(80.0, 80.0)),
                card("round", 0.0, null, 200.0).copy(frame = FrameSpec(500.0, 0.0, 400.0, 400.0)),
            ),
            beat = 0,
            atMs = null,
            PickPoint(20.0, 200.0),
            PickPoint(200.0, 200.0),
            PickPoint(20.0, 700.0),
            // On the round border, but far from the straight edges of the frame.
            PickPoint(572.0, 72.0),
        )
        assertEquals("#00FF00", border.color)
        assertEquals(listOf("solid", "in-solid"), border.ids)
        assertEquals(StagePickMatch.Paint, border.elements.first().match)
        assertEquals("#FF0000", middle.color)
        assertEquals(listOf("in-solid", "solid"), middle.ids)
        assertEquals(StagePickMatch.Frame, middle.elements.last().match)
        assertEquals("#FF0000", dashed.color)
        assertEquals(listOf("in-dashed", "dashed"), dashed.ids)
        assertEquals("#00FF00", curve.color)
        assertEquals(listOf("round", "in-round"), curve.ids)
    }

    @Test
    fun `an image with a transparent tint is not listed`() {
        fun image(id: String, x: Double, src: String, tint: String?) =
            NodeSpec(id = id, frame = FrameSpec(x, 0.0, 400.0, 400.0), image = ImagePayload(src = src, tint = tint))
        val (plain, clear, missing) = picks(
            slide(
                "images",
                image("plain", 0.0, "red.svg", null),
                image("clear", 500.0, "red.svg", "#00000000"),
                // A placeholder shows in its place.
                image("missing", 1_000.0, "not-there.png", "#00000000"),
            ),
            beat = 0,
            atMs = null,
            PickPoint(200.0, 200.0),
            PickPoint(700.0, 200.0),
            PickPoint(1_200.0, 200.0),
        )
        assertEquals("#FF0000", plain.color)
        assertEquals(listOf("plain"), plain.ids)
        assertEquals("#000000", clear.color)
        assertEquals(emptyList(), clear.ids)
        assertEquals(listOf("missing"), missing.ids)
    }

    @Test
    fun `a table counts only the colours that it uses`() {
        val clear = "#00000000"
        val rows = listOf(listOf("One", "Two"), listOf("Three", "Four"))
        val base = TablePayload(rows = rows, headerRows = 0, headerColumns = 0, banded = false, textColor = clear, lineColor = clear)
        fun listed(table: TablePayload): Boolean {
            val node = NodeSpec(id = "table", frame = FrameSpec(0.0, 0.0, 400.0, 400.0), table = table)
            return picks(slide("table", node), beat = 0, atMs = null, PickPoint(200.0, 200.0)).single().ids.isNotEmpty()
        }
        assertFalse(listed(base), "the header and the bands are not used")
        assertTrue(listed(base.copy(headerRows = 1)), "a header row")
        assertTrue(listed(base.copy(headerColumns = 1)), "a header column")
        assertTrue(listed(base.copy(banded = true)), "bands")
        assertFalse(listed(base.copy(banded = true, headerRows = 1, headerFill = clear)), "a header and one row have no band")
        val oneRow = base.copy(rows = rows.take(1), lineColor = null)
        assertFalse(listed(oneRow), "one row has no lines")
        assertTrue(listed(oneRow.copy(headerColumns = 1, headerFill = clear)), "a line after the header column")
        assertFalse(listed(base.copy(rows = listOf(listOf("", " ")), textColor = "#FFFFFF")), "no text")
    }

    @Test
    fun `a transparent connector is not listed`() {
        val ends = arrayOf(box("from", 100.0, 700.0, 100.0, 100.0, "#FFFFFF"), box("to", 700.0, 700.0, 100.0, 100.0, "#FFFFFF"))
        fun onLine(stroke: StrokeSpec?): CapturePick {
            val payload = ConnectorPayload(from = "from", to = "to", fromAnchor = "right", toAnchor = "left", stroke = stroke)
            return picks(slide("link", *ends, NodeSpec(id = "link", connector = payload)), beat = 0, atMs = null, PickPoint(450.0, 750.0)).single()
        }
        val clear = onLine(StrokeSpec(color = "#00000000", width = 20.0))
        assertEquals("#000000", clear.color)
        assertEquals(emptyList(), clear.ids)
        // Without a stroke of its own, it draws in the accent.
        assertEquals(StagePickMatch.Paint, onLine(null).elements.single().match)
        // The point can be in a gap of a dashed line.
        val dashed = onLine(StrokeSpec(color = "#FFFFFF", width = 20.0, dash = listOf(20.0, 20.0)))
        assertEquals(StagePickMatch.Frame, dashed.elements.single().match)
    }

    @Test
    fun `an element says whether it surely paints at the point`() {
        val round = box("round", 0.0, 0.0, 400.0, 400.0, "#FF0000").let { it.copy(shape = it.shape!!.copy(cornerRadius = 100.0)) }
        val circle = box("circle", 500.0, 0.0, 400.0, 400.0, "#FF0000").let { it.copy(shape = it.shape!!.copy(geometry = ShapeGeometry.Ellipse)) }
        val outline = NodeSpec(
            id = "outline",
            frame = FrameSpec(1_000.0, 0.0, 400.0, 400.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#FF0000", width = 4.0)),
        )
        val (middle, corner, besideCircle, inOutline) = picks(
            slide("sure", round, circle, outline),
            beat = 0,
            atMs = null,
            PickPoint(200.0, 200.0),
            PickPoint(8.0, 8.0),
            PickPoint(508.0, 8.0),
            PickPoint(1_200.0, 200.0),
        )
        assertEquals("#FF0000", middle.color)
        assertEquals(StagePickMatch.Paint, middle.elements.single().match)
        for ((id, pick) in listOf("round" to corner, "circle" to besideCircle, "outline" to inOutline)) {
            assertEquals("#000000", pick.color, id)
            assertEquals(listOf(id), pick.ids)
            assertEquals(StagePickMatch.Frame, pick.elements.single().match, id)
        }
    }

    @Test
    fun `a loupe is noted only where its lens is drawn`() {
        fun loupeSlide(loupe: LoupePayload) = slide(
            "loupe",
            NodeSpec(
                id = "loupe",
                frame = FrameSpec(0.0, 0.0, 1_920.0, 1_080.0),
                loupe = loupe.copy(children = listOf(box("target", 200.0, 200.0, 100.0, 100.0, "#FF0000"))),
            ),
        )
        fun noted(loupe: LoupePayload, vararg points: PickPoint): List<Boolean> =
            picks(loupeSlide(loupe), beat = 0, atMs = null, *points).map { it.note != null }

        // At the right edge, halfway down. The second point is in the lens's square, outside its circle.
        val callout = LoupePayload(target = "target", diameter = 400.0)
        assertEquals(
            listOf(true, false, false),
            noted(callout, PickPoint(1_680.0, 540.0), PickPoint(1_510.0, 354.0), PickPoint(960.0, 540.0)),
        )

        // Centred on the anchor: from 900 to 1100 across, and from 400 to 600 down.
        val round = LoupePayload(target = "target", mode = LoupeModes.GLASS, size = 200.0, anchor = Vec2(1_000.0, 500.0))
        val points = arrayOf(PickPoint(1_000.0, 500.0), PickPoint(915.0, 415.0), PickPoint(1_150.0, 500.0), PickPoint(250.0, 250.0))
        assertEquals(listOf(true, false, false, false), noted(round, *points))
        val square = round.copy(shape = LoupeShapes.ROUNDED_RECT, aspectRatio = 1.0, cornerRadius = 10.0)
        assertEquals(listOf(true, true, false, false), noted(square, *points))
        // Flat glass that does not magnify draws no lens.
        assertEquals(List(4) { false }, noted(round.copy(zoom = 1.0, thickness = 0.0), *points))
    }

    @Test
    fun `a slide change lists the elements of both slides`() {
        val slides = listOf(
            slide("old", box("same", 0.0, 0.0, 400.0, 400.0, "#FF0000")),
            slide("new", box("same", 100.0, 100.0, 400.0, 400.0, "#00FF00")),
        )
        val file = capture(slides, listOf(FrameTarget(slide = "new", atMs = 500, pick = PickPoint(200.0, 200.0)))).files.single()
        val pick = assertNotNull(file.pick)
        assertEquals("transition", file.start.phase)
        assertEquals(listOf("new" to "same", "old" to "same"), pick.elements.map { it.slideId to it.id })
        assertEquals(0.5, pick.elements.first().opacity, 0.05)
        assertEquals(listOf(100.0, 0.0), pick.elements.map { it.frame!!.x })
        assertNull(pick.veilOpacity)
    }

    @Test
    fun `a Magic Move is refused`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1_000)
        val slides = listOf(
            slide("old", box("same", 0.0, 0.0, 400.0, 400.0, "#FF0000"), transition = move),
            slide("new", box("same", 900.0, 0.0, 400.0, 400.0, "#FF0000"), transition = move),
        )
        val error = assertFailsWith<CaptureException> {
            capture(slides, listOf(FrameTarget(slide = "new", atMs = 500, pick = PickPoint(200.0, 200.0))))
        }
        assertTrue("Magic Move" in error.message.orEmpty(), error.message)
        // At rest after it, the same point works.
        val rest = capture(slides, listOf(FrameTarget(slide = "new", pick = PickPoint(1_000.0, 200.0))))
        assertEquals(listOf("same"), assertNotNull(rest.files.single().pick).ids)
    }

    @Test
    fun `the option is read and a bad value is rejected with a message`() {
        fun parse(vararg flags: String) = DeckAgentCliCapture.parseRequest(arrayOf("--deck=d", *flags))
        fun rejects(expected: String, vararg flags: String) {
            val error = assertFails { parse(*flags) }
            assertTrue(expected in error.message.orEmpty(), "${flags.toList()}: ${error.message}")
        }
        val frames = "--capture-frames"
        val request = parse(frames, "--slide=1", "--at-ms=0,5", "--pick=960, 540.5")
        assertEquals(List(2) { PickPoint(960.0, 540.5) }, request.frames.map { it.pick })
        assertEquals(request, CaptureJson.decodeRequest(CaptureJson.encodeRequest(request)))
        for (bad in listOf("", "960", "960,", "1,2,3", "here,there", "NaN,1")) {
            rejects("Invalid --pick value '$bad' (expected x,y in stage units", frames, "--slide=1", "--pick=$bad")
        }
        rejects("--pick does not work with --around or --sheet", frames, "--around=5", "--pick=1,1")
        rejects("--pick only works with --capture-frames", "--capture-video", "--from=1", "--to=2", "--pick=1,1")

        for (outside in listOf(PickPoint(1_920.0, 5.0), PickPoint(-1.0, 5.0), PickPoint(5.0, 1_080.0))) {
            val error = assertFailsWith<CaptureException> { picks(slide("one"), 0, null, outside) }
            assertTrue("is outside the stage (1920x1080)" in error.message.orEmpty(), error.message)
        }
    }

    @Test
    fun `the JSON has a pick only for a frame that asked for one`() {
        val target = FrameTarget(slide = "one")
        val result = capture(listOf(slide("one", box("a", 0.0, 0.0, 9.0, 9.0, "#FFFFFF"))), listOf(target, target.copy(pick = PickPoint(1.0, 1.0))))
        assertNull(result.files[0].pick)
        assertNotNull(result.files[1].pick)
        assertEquals(result, CaptureJson.decodeResult(CaptureJson.encodeResult(result)))
        assertFalse("\"pick\":" in CaptureJson.encodeResult(result.copy(files = result.files.take(1))))
    }
}
