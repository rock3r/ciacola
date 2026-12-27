package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The text in the cells of a table is checked like other text: for its size, and against what is behind it. */
class TableTextLintTest {

    private val cells = listOf(listOf("Tool", "Time"), listOf("Gradle", "6 s"), listOf("Bazel", "5 s"))

    private fun table(payload: TablePayload, builds: List<Build> = emptyList()) = NodeSpec(
        id = "table",
        frame = FrameSpec(x = 300.0, y = 300.0, w = 900.0, h = 300.0),
        table = payload,
        builds = builds,
    )

    private fun flagged(code: String, vararg nodes: NodeSpec, steps: Int = 1): List<Pair<String?, Int>> {
        val document = DeckDocument(
            id = "table-text-lint",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#111111"), beats = List(steps) { BeatSpec() }, nodes = nodes.toList())),
        )
        val report = runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(document) } }
        return report.issues.filter { it.code == code }.map { it.nodeId to it.beatIndex }
    }

    private val found = listOf<Pair<String?, Int>>("table" to 0)

    @Test
    fun `small text in a table is found`() {
        assertEquals(found, flagged("TINY_STAGE_TEXT", table(TablePayload(rows = cells, textSize = 20.0))))
        val half = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 1800.0, h = 1000.0),
            scale = ScaleValue.Uniform(0.5),
            stack = ContainerPayload(children = listOf(table(TablePayload(rows = cells)))),
        )
        assertEquals(found, flagged("TINY_STAGE_TEXT", half), "the size that the slide shows counts")

        assertEquals(emptyList(), flagged("TINY_STAGE_TEXT", table(TablePayload(rows = cells))), "the default size is large enough")
        assertEquals(emptyList(), flagged("TINY_STAGE_TEXT", table(TablePayload(rows = listOf(listOf("", " ")), textSize = 20.0))), "no text")
    }

    @Test
    fun `a table with the default look gets no warning in the built-in themes`() {
        val headers = TablePayload(rows = cells, headerColumns = 1, banded = true)
        for (preset in listOf("stageDark", "keynoteLight")) {
            val document = DeckDocument(
                id = "default-table",
                defaultTheme = "theme",
                themes = mapOf("theme" to DeckThemeSpec(preset = preset)),
                slides = listOf(SlideSpec(id = "s1", nodes = listOf(table(headers)))),
            )
            val report = runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(document) } }
            assertEquals(emptyList(), report.issues.filter { it.nodeId == "table" }.map { it.code }, preset)
        }
    }

    @Test
    fun `text in a table is compared with the fill of its cell`() {
        val light = "#FFFFFF"
        assertEquals(emptyList(), flagged("LOW_CONTRAST", table(TablePayload(rows = cells, textColor = light))))
        assertEquals(found, flagged("LOW_CONTRAST", table(TablePayload(rows = cells, textColor = "#222222", headerFill = light))), "on the slide")
        assertEquals(found, flagged("LOW_CONTRAST", table(TablePayload(rows = cells, textColor = light, headerFill = light))), "on the header")
        assertEquals(
            found,
            flagged("LOW_CONTRAST", table(TablePayload(rows = cells, textColor = light, banded = true, bandFill = light))),
            "on the second row",
        )
        val noHeaderText = listOf(listOf("", "")) + cells.drop(1)
        assertEquals(emptyList(), flagged("LOW_CONTRAST", table(TablePayload(rows = noHeaderText, textColor = light, headerFill = light))), "no text there")
    }

    @Test
    fun `text in a scaled table needs the contrast of the size it is drawn at`() {
        // This gray has a contrast between 3 and 4.5 on the slide: enough for large text only.
        val large = table(TablePayload(rows = cells, headerRows = 0, textColor = "#6E6E6E", textSize = 60.0))
        assertEquals(emptyList(), flagged("LOW_CONTRAST", large), "30 sp")
        assertEquals(found, flagged("LOW_CONTRAST", large.copy(scale = ScaleValue.Uniform(0.7))), "drawn at 21 sp")
    }

    @Test
    fun `text in a table is compared with an element behind the table`() {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 200.0, y = 200.0, w = 1100.0, h = 500.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        )
        val header = "#333333"
        assertEquals(found, flagged("LOW_CONTRAST", card, table(TablePayload(rows = cells, textColor = "#FFFFFF", headerFill = header))))
        assertEquals(
            emptyList(),
            flagged("LOW_CONTRAST", card, table(TablePayload(rows = cells, textColor = "#111111", headerFill = "#DDDDDD"))),
            "dark text on the light card",
        )
    }

    @Test
    fun `only the cells that a step shows are checked`() {
        // Dark text is easy to read on the light header, and not in the rows below it.
        val rowByRow = Build.Enter(beat = 0, effect = "dissolve", by = DeliveryBy.Row, perBeat = true)
        val dark = TablePayload(rows = cells, textColor = "#222222", headerFill = "#FFFFFF")
        fun steps(vararg steps: Int) = steps.map { step -> Pair<String?, Int>("table", step) }
        assertEquals(steps(1, 2, 3), flagged("LOW_CONTRAST", table(dark, listOf(rowByRow)), steps = 4))
        val exit = Build.Exit(beat = 3, effect = "dissolve", by = DeliveryBy.Row)
        assertEquals(steps(1, 2), flagged("LOW_CONTRAST", table(dark, listOf(rowByRow, exit)), steps = 5), "the rows leave on step 3")

        val smallBelowEmptyHeader = TablePayload(rows = listOf(listOf("", "")) + cells.drop(1), textSize = 20.0)
        assertEquals(steps(1, 2, 3), flagged("TINY_STAGE_TEXT", table(smallBelowEmptyHeader, listOf(rowByRow)), steps = 4))
    }

    @Test
    fun `text in a cell is compared with what is behind its letters`() {
        // Each cell is 900 units wide, and its text is less than 60.
        fun label(align: TableAlign) =
            table(TablePayload(rows = List(3) { listOf("Go") }, headerRows = 0, textColor = "#FFFFFF", columnAlign = listOf(align)))
        fun light(x: Double, w: Double) = NodeSpec(
            id = "light",
            frame = FrameSpec(x = x, y = 200.0, w = w, h = 500.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        )
        assertEquals(found, flagged("LOW_CONTRAST", light(308.0, 60.0), label(TableAlign.Start)), "a light spot under the letters")
        assertEquals(emptyList(), flagged("LOW_CONTRAST", light(700.0, 450.0), label(TableAlign.Start)), "light in the empty part")
        assertEquals(emptyList(), flagged("LOW_CONTRAST", light(308.0, 60.0), label(TableAlign.End)))
        assertEquals(found, flagged("LOW_CONTRAST", light(1130.0, 60.0), label(TableAlign.End)))
    }

    @Test
    fun `text and fill of a faded table fade together`() {
        val black = table(TablePayload(rows = cells, headerRows = 3, textColor = "#000000", headerFill = "#FFFFFF"))
        // Letters #080808 on #888888 are 5.7:1.
        assertEquals(emptyList(), flagged("LOW_CONTRAST", black.copy(opacity = 0.5)))
        assertEquals(found, flagged("LOW_CONTRAST", black.copy(opacity = 0.3)))
    }

    @Test
    fun `text in a mirrored table is compared with what is behind it where the slide shows it`() {
        // Light behind the second column, up to its right edge and beyond.
        val light = NodeSpec(
            id = "light",
            frame = FrameSpec(x = 800.0, y = 200.0, w = 550.0, h = 500.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        )
        val firstColumn = table(TablePayload(rows = List(3) { listOf("Tool", "") }, headerRows = 0, textColor = "#FFFFFF"))
        assertEquals(emptyList(), flagged("LOW_CONTRAST", light, firstColumn), "on the dark side")
        val mirrored = ScaleValue.NonUniform(-1.0, 1.0)
        assertEquals(found, flagged("LOW_CONTRAST", light, firstColumn.copy(scale = mirrored)), "on the light side")
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 1500.0, h = 1000.0),
            scale = mirrored,
            stack = ContainerPayload(children = listOf(firstColumn)),
        )
        assertEquals(found, flagged("LOW_CONTRAST", light, group), "in a mirrored group")
    }

    @Test
    fun `a color that a later step sets is checked on that step`() {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("table", buildJsonObject { put("textColor", "#222222") }) })
        val node = table(TablePayload(rows = cells, textColor = "#FFFFFF", headerFill = "#333333"), builds = listOf(change))
        assertEquals(listOf<Pair<String?, Int>>("table" to 1), flagged("LOW_CONTRAST", node, steps = 2))
    }
}
