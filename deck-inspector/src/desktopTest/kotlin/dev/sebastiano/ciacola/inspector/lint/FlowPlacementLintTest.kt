package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** The deck check places the children of a row or column where the stage draws them. */
class FlowPlacementLintTest {

    private val theme = DeckThemeSpec(preset = "stageDark")

    /** A box of 200 x 100. */
    private fun box(id: String, w: Double? = 200.0, h: Double? = 100.0, weight: Double? = null, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = FrameSpec(w = w, h = h), weight = weight, builds = builds, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun row(container: ContainerPayload, frame: FrameSpec? = FrameSpec(100.0, 100.0, 1000.0, 400.0)) =
        NodeSpec(id = "flow", frame = frame, row = container)

    private fun column(container: ContainerPayload, frame: FrameSpec? = FrameSpec(100.0, 100.0, 400.0, 900.0)) =
        NodeSpec(id = "flow", frame = frame, column = container)

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "flow-placement",
        stage = StageSize(1920, 1080),
        defaultTheme = "dark",
        themes = mapOf("dark" to theme),
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun boundsAt(beat: Int, node: NodeSpec): Map<String, Rect> {
        val document = deck(node)
        return DocumentDeckLintLayout.layoutSlideAtBeat(document.slides.single(), beat, document, theme)
            .associate { it.node.id to it.bounds }
    }

    private fun lefts(node: NodeSpec, beat: Int = 0) = boundsAt(beat, node).filterKeys { it != "flow" }.mapValues { it.value.left }

    private fun tops(node: NodeSpec, beat: Int = 0) = boundsAt(beat, node).filterKeys { it != "flow" }.mapValues { it.value.top }

    @Test
    fun `every justify value places the children as the stage does`() {
        // Two boxes take 400 of 1000. A gap of 50 leaves 550 free, and no gap leaves 600.
        val expected = mapOf(
            null to listOf(100f, 350f),
            "start" to listOf(100f, 350f),
            "center" to listOf(375f, 625f),
            "end" to listOf(650f, 900f),
            "right" to listOf(650f, 900f),
            "bottom" to listOf(100f, 350f),
            "spaceBetween" to listOf(100f, 900f),
            "spaceAround" to listOf(250f, 750f),
            "spaceEvenly" to listOf(300f, 700f),
        )
        val actual = expected.mapValues { (justify, _) ->
            lefts(row(ContainerPayload(children = listOf(box("a"), box("b")), gap = 50.0, justify = justify))).values.toList()
        }
        assertEquals(expected, actual)
        // The boxes are 100 high in a column of 900, so 650 is free with the gap.
        val inColumn = listOf("center", "bottom", "right").associateWith { justify ->
            tops(column(ContainerPayload(children = listOf(box("a"), box("b")), gap = 50.0, justify = justify))).values.toList()
        }
        assertEquals(mapOf("center" to listOf(425f, 575f), "bottom" to listOf(750f, 900f), "right" to listOf(100f, 250f)), inColumn)
    }

    @Test
    fun `alignItems places the children across the row or column`() {
        val children = listOf(box("a"))
        val inRow = listOf("center", "end", "bottom", "right", "stretch").associateWith {
            tops(row(ContainerPayload(children = children, alignItems = it))).getValue("a")
        }
        assertEquals(mapOf("center" to 250f, "end" to 400f, "bottom" to 400f, "right" to 100f, "stretch" to 100f), inRow)
        val inColumn = listOf("center", "end", "right", "bottom").associateWith {
            lefts(column(ContainerPayload(children = children, alignItems = it))).getValue("a")
        }
        assertEquals(mapOf("center" to 200f, "end" to 300f, "right" to 300f, "bottom" to 100f), inColumn)
    }

    @Test
    fun `padding comes off before the children are placed`() {
        val padded = ContainerPayload(
            children = listOf(box("a")),
            padding = PaddingSpec(left = 100.0, top = 60.0, right = 0.0, bottom = 0.0),
            justify = "center",
            alignItems = "center",
        )
        // The room is 900 x 340 and starts at 200, 160.
        assertEquals(Rect(550f, 280f, 750f, 380f), boundsAt(0, row(padded)).getValue("a"))
    }

    @Test
    fun `a child that is not on stage keeps its place`() {
        val node = row(
            ContainerPayload(
                children = listOf(box("late", builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))), box("b"), box("gone", builds = listOf(Build.Exit(beat = 1, effect = "dissolve")))),
                gap = 50.0,
            ),
        )
        assertEquals(mapOf("b" to 350f, "gone" to 600f), lefts(node, beat = 0))
        assertEquals(mapOf("late" to 100f, "b" to 350f), lefts(node, beat = 1))
    }

    @Test
    fun `a weighted child that is not on stage keeps its share`() {
        val node = row(
            ContainerPayload(
                children = listOf(box("late", w = null, weight = 1.0, builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))), box("b", w = null, weight = 1.0)),
                gap = 100.0,
            ),
        )
        assertEquals(Rect(650f, 100f, 1100f, 200f), boundsAt(0, node).getValue("b"))
    }

    @Test
    fun `a weighted child with its own width is centered on its share`() {
        val node = row(ContainerPayload(children = listOf(box("a", weight = 1.0), box("b", weight = 1.0))))
        assertEquals(mapOf("a" to 250f, "b" to 750f), lefts(node))
    }

    @Test
    fun `a row without a size is as large as its children`() {
        val container = ContainerPayload(children = listOf(box("a"), box("b", h = 300.0)), gap = 50.0, justify = "end", alignItems = "end")
        val bounds = boundsAt(0, row(container, frame = FrameSpec(x = 300.0, y = 200.0)))
        assertEquals(Rect(300f, 200f, 750f, 500f), bounds.getValue("flow"))
        assertEquals(Rect(300f, 400f, 500f, 500f), bounds.getValue("a"))
        // A weighted child makes the row take all the room up to the edge of the stage.
        val filled = row(ContainerPayload(children = listOf(box("a", w = null, weight = 1.0))), frame = FrameSpec(x = 300.0, y = 200.0))
        assertEquals(Rect(300f, 200f, 1920f, 300f), boundsAt(0, filled).getValue("flow"))
    }

    @Test
    fun `a column inside a centered row is placed by the size of its children`() {
        val inner = NodeSpec(id = "inner", column = ContainerPayload(children = listOf(box("a"), box("b")), gap = 20.0))
        val bounds = boundsAt(0, row(ContainerPayload(children = listOf(inner), justify = "center", alignItems = "center")))
        // 200 x 220 in the middle of 1000 x 400.
        assertEquals(Rect(500f, 190f, 700f, 410f), bounds.getValue("inner"))
        assertEquals(310f, bounds.getValue("b").top)
    }

    @Test
    fun `text that only the estimate makes too high does not overlap the text below it`() = runBlocking {
        // The estimate wraps the first text onto two lines, which are higher than the room of 164.
        fun text(id: String, value: String, size: Double) =
            NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(value), size = size, color = "#FFFFFF"))
        val children = listOf(text("title", "one stable scene state", 96.0), text("subtitle", "the visual keeps moving", 60.0))
        val document = deck(column(ContainerPayload(children = children, gap = 12.0, justify = "center"), FrameSpec(400.0, 400.0, 1008.0, 164.0)))
        val issues = DocumentDeckLintEngine().use { it.lintFullDeck(document).issues }
        assertEquals(emptyList(), issues.filter { it.code == "TEXT_OVERLAP" }.map { it.detail })
    }

    @Test
    fun `text that a row pushes to the edge of the slide is found`() = runBlocking {
        val label = NodeSpec(
            id = "label",
            frame = FrameSpec(w = 200.0, h = 100.0),
            text = TextPayload(value = RichTextValue.Plain("Label"), size = 40.0, color = "#FFFFFF"),
        )
        suspend fun bleeds(justify: String?): List<String?> {
            val document = deck(row(ContainerPayload(children = listOf(label), justify = justify), FrameSpec(200.0, 400.0, 1720.0, 200.0)))
            return DocumentDeckLintEngine().use { it.lintFullDeck(document).issues }.filter { it.code == "SAFE_AREA_BLEED" }.map { it.nodeId }.distinct()
        }
        assertEquals(emptyList(), bleeds(null).filter { it == "label" })
        assertEquals(listOf<String?>("label"), bleeds("end").filter { it == "label" })
    }
}
