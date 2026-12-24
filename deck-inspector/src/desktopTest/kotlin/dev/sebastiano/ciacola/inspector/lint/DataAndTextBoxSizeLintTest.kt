package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking

/** The deck check gives a table, a chart and a text box the size that the stage gives them. */
class DataAndTextBoxSizeLintTest {

    private val theme = DeckThemeSpec(preset = "stageDark")

    private val table = TablePayload(rows = listOf(listOf("Tool", "Time"), listOf("Gradle", "6 s")), headerFill = "#FFFFFF")

    private fun tableNode(frame: FrameSpec?) = NodeSpec(id = "data", frame = frame, table = table)

    private fun chartNode(frame: FrameSpec?) = NodeSpec(
        id = "data",
        frame = frame,
        chart = ChartPayload(categories = listOf("a", "b"), series = listOf(ChartSeries("Time", listOf(1.0, 2.0)))),
    )

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "data-size",
        stage = StageSize(1920, 1080),
        defaultTheme = "dark",
        themes = mapOf("dark" to theme),
        slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())),
    )

    private fun laidOut(document: DeckDocument) =
        DocumentDeckLintLayout.layoutSlideAtBeat(document.slides.single(), 0, document, theme)

    private fun boundsOfData(node: NodeSpec): Rect = laidOut(deck(node)).single { it.node.id == "data" }.bounds

    @Test
    fun `a table or chart without a size fills the room it has`() {
        for (node in listOf(::tableNode, ::chartNode)) {
            assertEquals(Rect(0f, 0f, 1920f, 1080f), boundsOfData(node(null)))
            assertEquals(Rect(100f, 200f, 1920f, 1080f), boundsOfData(node(FrameSpec(x = 100.0, y = 200.0))))
            assertEquals(Rect(100f, 200f, 700f, 1080f), boundsOfData(node(FrameSpec(x = 100.0, y = 200.0, w = 600.0))))
            assertEquals(Rect(100f, 200f, 700f, 500f), boundsOfData(node(FrameSpec(100.0, 200.0, 600.0, 300.0))))
        }
    }

    @Test
    fun `a table or chart in a column takes the room that is left`() {
        val header = NodeSpec(
            id = "header",
            frame = FrameSpec(w = 200.0, h = 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        for (node in listOf(tableNode(null), chartNode(null))) {
            val column = NodeSpec(
                id = "column",
                frame = FrameSpec(100.0, 100.0, 400.0, 900.0),
                column = ContainerPayload(children = listOf(header, node)),
            )
            assertEquals(Rect(100f, 200f, 500f, 1000f), boundsOfData(column))
        }
    }

    @Test
    fun `text over a table without a size is not compared with the slide background`() {
        // White text on the white header of the table. On the dark slide alone it is easy to read.
        val label = NodeSpec(
            id = "label",
            frame = FrameSpec(1200.0, 200.0, 400.0, 100.0),
            text = TextPayload(value = RichTextValue.Plain("Label"), size = 40.0, color = "#FFFFFF"),
        )
        val document = deck(tableNode(null), label)
        val nodes = laidOut(document)
        val decision = DocumentDeckLintLayout.evaluateStaticContrast(
            nodes.single { it.node.id == "label" }, nodes, document.slides.single(), document, theme,
        )
        assertIs<StaticContrastDecision.RequiresPixelRender>(decision)
    }

    @Test
    fun `a text box that runs off the slide is found, whatever height its frame has`() = runBlocking {
        // Ten lines of 100 units start at 400, so they end below the slide at 1080.
        val box = NodeSpec(
            id = "label",
            frame = FrameSpec(200.0, 400.0, 1200.0, 100.0),
            text = TextPayload(
                value = RichTextValue.Plain(List(10) { "a" }.joinToString("\n")),
                size = 100.0,
                color = "#FFFFFF",
                layout = TextLayouts.BOX,
            ),
        )
        val issues = DocumentDeckLintEngine().use { it.lintFullDeck(deck(box)).issues }
        assertEquals(listOf<String?>("label"), issues.filter { it.code == "STAGE_OUT_OF_BOUNDS" }.map { it.nodeId })
    }

    @Test
    fun `a text box without a width does not wrap in a narrow parent`() = runBlocking {
        // One line of 75 units, near the bottom of the slide. Wrapped in 200 units it would run off the slide.
        val box = NodeSpec(
            id = "label",
            text = TextPayload(
                value = RichTextValue.Plain("A line wider than its parent"),
                size = 60.0,
                color = "#FFFFFF",
                layout = TextLayouts.BOX,
            ),
        )
        val children = ContainerPayload(children = listOf(box))
        val frame = FrameSpec(200.0, 900.0, 200.0, 100.0)
        for (parent in listOf(NodeSpec(id = "parent", frame = frame, stack = children), NodeSpec(id = "parent", frame = frame, column = children))) {
            val document = deck(parent)
            assertEquals(75f, laidOut(document).single { it.node.id == "label" }.bounds.height)
            val issues = DocumentDeckLintEngine().use { it.lintFullDeck(document).issues }
            assertEquals(emptyList(), issues.filter { it.code == "STAGE_OUT_OF_BOUNDS" }.map { it.nodeId })
        }
    }

    @Test
    fun `a text box that runs past the bottom of its row is found when it leaves the slide`() = runBlocking {
        val box = NodeSpec(
            id = "label",
            frame = FrameSpec(w = 600.0, h = 1200.0),
            text = TextPayload(
                value = RichTextValue.Plain(List(10) { "a" }.joinToString("\n")),
                size = 100.0,
                color = "#FFFFFF",
                layout = TextLayouts.BOX,
            ),
        )
        for (align in listOf("start", "center", "end")) {
            val row = NodeSpec(
                id = "row",
                frame = FrameSpec(200.0, 900.0, 800.0, 100.0),
                row = ContainerPayload(children = listOf(box), alignItems = align),
            )
            // The text starts at the top of the row, which is as high as the place that it takes there.
            assertEquals(Rect(200f, 900f, 800f, 2150f), laidOut(deck(row)).single { it.node.id == "label" }.bounds, align)
            val issues = DocumentDeckLintEngine().use { it.lintFullDeck(deck(row)).issues }
            assertEquals(listOf<String?>("label"), issues.filter { it.code == "STAGE_OUT_OF_BOUNDS" }.map { it.nodeId }, align)
        }
    }
}
