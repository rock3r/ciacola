package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The deck check looks at text as the stage draws it: where, in which colors, and on which steps. */
class DrawnTextLintTest {

    private val darkGradient = Fill.Gradient(
        GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))),
    )

    private fun text(
        id: String,
        frame: FrameSpec,
        value: RichTextValue = RichTextValue.Plain("Label"),
        color: String = "#FFFFFF",
        size: Double = 40.0,
        rotation: Double = 0.0,
        scale: ScaleValue? = null,
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = id,
        frame = frame,
        rotation = rotation,
        scale = scale,
        text = TextPayload(value = value, color = color, size = size),
        builds = builds,
    )

    private fun deck(nodes: List<NodeSpec>, background: Fill = Fill.Solid("#111111"), beats: Int = 1) = DeckDocument(
        id = "drawn-text-lint",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1", background = background, beats = List(beats) { BeatSpec() }, nodes = nodes)),
    )

    private fun check(document: DeckDocument): List<DocumentLintIssue> = runBlocking {
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues }
    }

    private fun List<DocumentLintIssue>.flagged(code: String): List<String?> = filter { it.code == code }.map { it.nodeId }

    private fun runs(vararg runs: TextRun) = RichTextValue.Runs(runs.toList())

    private val wide = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 100.0)

    @Test
    fun `text whose words have their own readable color passes over a gradient`() {
        // No word is drawn in the dark color of the text itself.
        val node = text("title", wide, runs(TextRun("White ", color = "#FFFFFF"), TextRun("words", color = "#EEEEEE")), color = "#202020")
        assertEquals(emptyList(), check(deck(listOf(node), darkGradient)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `one unreadable word over a gradient is found`() {
        val node = text("title", wide, runs(TextRun("White and "), TextRun("dark", color = "#202020")))
        assertEquals(listOf<String?>("title"), check(deck(listOf(node), darkGradient)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a word is compared with its own highlight over a gradient`() {
        // Black on red is 3.7:1, enough for text of this size. Black on the gradient is not readable.
        val word = TextRun("black", color = "#000000", background = "#D00000")
        val node = text("title", wide, runs(TextRun("White and "), word), size = 60.0)
        assertEquals(emptyList(), check(deck(listOf(node), darkGradient)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a hidden word does not count as unreadable`() {
        val node = text("title", wide, runs(TextRun("White and "), TextRun("hidden", color = "#00000000")))
        assertEquals(emptyList(), check(deck(listOf(node))).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a label turned on its side is checked where it is drawn`() {
        // Both turn about their centre: "inside" covers x 80 to 140, "outside" y -150 to 450.
        val issues = check(
            deck(
                listOf(
                    text("inside", FrameSpec(x = -190.0, y = 500.0, w = 600.0, h = 60.0), rotation = -90.0),
                    text("outside", FrameSpec(x = 700.0, y = 120.0, w = 600.0, h = 60.0), rotation = 90.0),
                ),
            ),
        )
        assertEquals(listOf<String?>("outside"), issues.flagged("STAGE_OUT_OF_BOUNDS"))
    }

    @Test
    fun `scaled text is checked at the size it is drawn at`() {
        // At half size "small" covers x 450 to 1450. At double size "large" covers x -300 to 1300.
        val issues = check(
            deck(
                listOf(
                    text("small", FrameSpec(x = -50.0, y = 200.0, w = 2000.0, h = 100.0), scale = ScaleValue.Uniform(0.5)),
                    text("large", FrameSpec(x = 100.0, y = 600.0, w = 800.0, h = 100.0), scale = ScaleValue.Uniform(2.0)),
                ),
            ),
        )
        assertEquals(listOf<String?>("large"), issues.flagged("STAGE_OUT_OF_BOUNDS"))
    }

    @Test
    fun `scaled text needs the contrast of the size it is drawn at`() {
        // This gray has a contrast between 3 and 4.5 on both backgrounds: enough for large text only.
        fun flagged(size: Double, scale: Double, background: Fill): List<String?> {
            val label = text("label", wide, color = "#6E6E6E", size = size)
            val group = NodeSpec(
                id = "group",
                frame = FrameSpec(x = 0.0, y = 0.0, w = 1500.0, h = 800.0),
                scale = ScaleValue.Uniform(scale),
                stack = ContainerPayload(children = listOf(label)),
            )
            return check(deck(listOf(group), background)).flagged("LOW_CONTRAST")
        }
        for (background in listOf(Fill.Solid("#111111"), darkGradient)) {
            assertEquals(emptyList(), flagged(size = 60.0, scale = 1.0, background), "30 sp")
            assertEquals(listOf<String?>("label"), flagged(size = 60.0, scale = 0.7, background), "drawn at 21 sp")
            assertEquals(listOf<String?>("label"), flagged(size = 40.0, scale = 1.0, background), "20 sp")
            assertEquals(emptyList(), flagged(size = 40.0, scale = 1.3, background), "drawn at 26 sp")
        }
    }

    @Test
    fun `turned text whose outer box is as large as the slide is still checked`() {
        // A thin line of text turned by 30 degrees has an outer box of about 1955 x 1187, which it mostly leaves empty.
        val line = text("line", FrameSpec(x = -100.0, y = 200.0, w = 2200.0, h = 100.0), rotation = 30.0)
        assertEquals(listOf<String?>("line"), check(deck(listOf(line))).flagged("STAGE_OUT_OF_BOUNDS"))
    }

    @Test
    fun `the fix moves a turned label back inside the slide`() {
        // Drawn at x -30 to 30 and y 230 to 830, so it moves right by 59, just inside the safe margin.
        val document = deck(listOf(text("label", FrameSpec(x = -300.0, y = 500.0, w = 600.0, h = 60.0), rotation = -90.0)))
        val issue = check(document).single { it.code == "STAGE_OUT_OF_BOUNDS" }
        val frame = assertNotNull(lintFixPatch(issue, document))["frame"]!!.jsonObject
        assertEquals(-241.0, frame["x"]!!.jsonPrimitive.content.toDouble())
        assertEquals(500.0, frame["y"]!!.jsonPrimitive.content.toDouble())
    }

    @Test
    fun `a label turned on its side does not overlap the text beside it`() {
        // Not turned, the label would lie across the body text.
        val label = text("label", FrameSpec(x = -190.0, y = 500.0, w = 600.0, h = 60.0), rotation = -90.0)
        val body = text("body", FrameSpec(x = 200.0, y = 480.0, w = 300.0, h = 100.0))
        assertEquals(emptyList(), check(deck(listOf(label, body))).flagged("TEXT_OVERLAP"))
    }

    @Test
    fun `text over a scaled shape is compared with the shape`() {
        // The frame of the shape ends above the text, but the shape is drawn three times as large.
        val shape = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 500.0, y = 400.0, w = 400.0, h = 100.0),
            scale = ScaleValue.Uniform(3.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#F5F5F5")),
        )
        val label = text("label", FrameSpec(x = 550.0, y = 520.0, w = 300.0, h = 60.0))
        assertEquals(listOf<String?>("label"), check(deck(listOf(shape, label))).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `text that leaves and enters again is checked again`() {
        // It leaves on step 2 and enters again on step 3, where another text already is.
        val returning = text(
            "returning",
            wide,
            builds = listOf(
                Build.Enter(beat = 0, effect = "dissolve"),
                Build.Exit(beat = 1, effect = "dissolve"),
                Build.Enter(beat = 2, effect = "dissolve"),
            ),
        )
        val other = text("other", wide, builds = listOf(Build.Enter(beat = 2, effect = "dissolve")))
        val overlaps = check(deck(listOf(returning, other), beats = 3)).filter { it.code == "TEXT_OVERLAP" }
        assertEquals(listOf(2), overlaps.map { it.beatIndex })
    }

    private fun box(id: String, x: Double, y: Double, w: Double, h: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = w, h = h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    private val white = Fill.Solid("#FFFFFF")

    private val highlighted = runs(TextRun("Highlighted words", color = "#000000", background = "#FFFFFF"))

    /** Two lines with two empty lines between them: the first ends above y 290, the last starts below it. */
    private fun twoLines(first: String, last: String) =
        runs(TextRun("First words", color = first), TextRun("\n\n\n"), TextRun("Last words", color = last))

    private val tall = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 400.0)

    private val whiteAboveBlack = listOf(
        box("above", 100.0, 100.0, 1200.0, 190.0, "#FFFFFF"),
        box("below", 100.0, 290.0, 1200.0, 500.0, "#000000"),
    )

    @Test
    fun `faded text on a faded highlight is found`() {
        val node = text("title", wide, highlighted).copy(opacity = 0.1)
        assertEquals(listOf<String?>("title"), check(deck(listOf(node), white)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `text on a highlight inside a faded group is found`() {
        val group = NodeSpec(
            id = "group",
            frame = wide,
            opacity = 0.1,
            stack = ContainerPayload(children = listOf(text("title", FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0), highlighted))),
        )
        assertEquals(listOf<String?>("title"), check(deck(listOf(group), white)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `slightly faded text on a highlight still passes`() {
        // The highlight stays light, although the slide behind it is dark.
        val node = text("title", wide, highlighted).copy(opacity = 0.9)
        assertEquals(emptyList(), check(deck(listOf(node))).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `translucent words are compared with their own highlight`() {
        val word = TextRun("light", color = "#E6FFFFFF", background = "#202020")
        val node = text("title", wide, runs(TextRun("Black and ", color = "#000000"), word))
        assertEquals(emptyList(), check(deck(listOf(node), white)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `each line is compared with what is under its own letters`() {
        val node = text("title", tall, twoLines(first = "#000000", last = "#FFFFFF"))
        assertEquals(emptyList(), check(deck(whiteAboveBlack + node)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a line that is unreadable over its own area is found`() {
        // The last line is dark on black. The first one is readable.
        val node = text("title", tall, twoLines(first = "#000000", last = "#202020"))
        assertEquals(listOf<String?>("title"), check(deck(whiteAboveBlack + node)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `lines behind a shape are compared with what is under their own letters`() {
        val cover = box("cover", 150.0, 150.0, 1000.0, 500.0, "#808080")
        val readable = text("title", tall, twoLines(first = "#000000", last = "#FFFFFF"))
        assertEquals(emptyList(), check(deck(whiteAboveBlack + readable + cover)).flagged("LOW_CONTRAST"))
        val unreadable = text("title", tall, twoLines(first = "#000000", last = "#202020"))
        assertEquals(listOf<String?>("title"), check(deck(whiteAboveBlack + unreadable + cover)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `lines of a turned text are compared with what is under their own letters`() {
        // Turned by 90 degrees, the first line is at the right, from x 930 to 1000, and the last one left of x 880.
        val shapes = listOf(
            box("left", 400.0, 100.0, 505.0, 800.0, "#000000"),
            box("right", 905.0, 100.0, 300.0, 800.0, "#FFFFFF"),
        )
        val frame = FrameSpec(x = 500.0, y = 300.0, w = 600.0, h = 400.0)
        val readable = text("title", frame, twoLines(first = "#000000", last = "#FFFFFF"), rotation = 90.0)
        assertEquals(emptyList(), check(deck(shapes + readable)).flagged("LOW_CONTRAST"))
        val unreadable = text("title", frame, twoLines(first = "#FFFFFF", last = "#FFFFFF"), rotation = 90.0)
        assertEquals(listOf<String?>("title"), check(deck(shapes + unreadable)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a shape beside turned text does not count as its background`() {
        // The word starts near x 620, y 250 and goes down to the right. The shape is below it, inside the box around the text.
        val label = text("label", FrameSpec(x = 500.0, y = 450.0, w = 600.0, h = 100.0), rotation = 45.0)
        val shape = box("shape", 500.0, 450.0, 160.0, 310.0, "#FFFFFF")
        assertEquals(emptyList(), check(deck(listOf(shape, label))).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `a shape over the letters of a turned text does not count as its background`() {
        // Turned by 90 degrees about x 960, y 540, the word starts at the top right of its box and goes down from y 90.
        val label = text("label", FrameSpec(x = 510.0, y = 440.0, w = 900.0, h = 200.0), rotation = 90.0)
        val cover = box("cover", 1000.0, 80.0, 70.0, 200.0, "#FFFFFF")
        assertEquals(emptyList(), check(deck(listOf(label, cover), darkGradient)).flagged("LOW_CONTRAST"))
        // The same shape behind the word is its background.
        assertEquals(listOf<String?>("label"), check(deck(listOf(cover, label), darkGradient)).flagged("LOW_CONTRAST"))
    }

    @Test
    fun `text in a scaled or turned container is checked where it is drawn`() {
        fun group(child: NodeSpec, frame: FrameSpec, scale: Double = 1.0, rotation: Double = 0.0) = NodeSpec(
            id = "${child.id}-group",
            frame = frame,
            scale = ScaleValue.Uniform(scale),
            rotation = rotation,
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(child)),
        )
        val stage = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0)
        val nodes = listOf(
            // At half size it covers x 1060 to 1510. At full size it would end at x 2060.
            group(text("half", FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 100.0)), stage.copy(x = 960.0), scale = 0.5),
            // At double size it covers x 1600 to 2400. At full size it would end at x 1200.
            group(text("double", FrameSpec(x = 800.0, y = 200.0, w = 400.0, h = 100.0)), stage, scale = 2.0),
            // Turned over about x 200, y 700, it covers x -500 to 100. Not turned, it would cover x 300 to 900.
            group(
                text("turned", FrameSpec(x = 100.0, y = 50.0, w = 600.0, h = 60.0)),
                FrameSpec(x = 200.0, y = 700.0, w = 900.0, h = 200.0),
                rotation = 180.0,
            ),
        )
        assertEquals(listOf<String?>("double", "turned"), check(deck(nodes)).flagged("STAGE_OUT_OF_BOUNDS").sortedBy { it })
    }

    @Test
    fun `text over a table is checked in each theme that changes the table`() {
        // The text and the slide have fixed colors. The header is dark in the light theme, and light in the dark one.
        val table = NodeSpec(
            id = "table",
            frame = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 200.0),
            table = TablePayload(rows = listOf(listOf("", "")), headerFill = "foreground"),
        )
        val label = text("label", FrameSpec(x = 300.0, y = 260.0, w = 500.0, h = 60.0))
        val document = deck(listOf(table, label)).copy(
            themes = linkedMapOf("light" to DeckThemeSpec(preset = "keynoteLight"), "dark" to DeckThemeSpec(preset = "stageDark")),
        )
        assertEquals(listOf<String?>("dark"), check(document).filter { it.code == "LOW_CONTRAST" }.map { it.themeName })
    }
}
