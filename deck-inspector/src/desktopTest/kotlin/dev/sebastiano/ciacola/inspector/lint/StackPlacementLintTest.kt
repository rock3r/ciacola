package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** The deck check places a node in a stack where the stage draws it. */
class StackPlacementLintTest {

    private val theme = DeckThemeSpec(preset = "stageDark")

    private fun label(frame: FrameSpec, align: String? = null) = NodeSpec(
        id = "label",
        frame = frame,
        align = align,
        text = TextPayload(value = RichTextValue.Plain("Label"), size = 40.0, color = "#FFFFFF"),
    )

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "stack-placement",
        stage = StageSize(1920, 1080),
        defaultTheme = "dark",
        themes = mapOf("dark" to theme),
        slides = listOf(SlideSpec(id = "s1", nodes = listOf(node))),
    )

    private fun boundsOfLabel(node: NodeSpec): Rect {
        val document = deck(node)
        return DocumentDeckLintLayout.layoutSlideAtBeat(document.slides.single(), 0, document, theme)
            .single { it.node.id == "label" }.bounds
    }

    @Test
    fun `a frame with one coordinate has the other at zero, whatever the alignment is`() {
        assertEquals(Rect(300f, 0f, 500f, 100f), boundsOfLabel(label(FrameSpec(x = 300.0, w = 200.0, h = 100.0), align = "center")))
        assertEquals(Rect(0f, 300f, 200f, 400f), boundsOfLabel(label(FrameSpec(y = 300.0, w = 200.0, h = 100.0), align = "center")))
    }

    @Test
    fun `text at the top edge because its frame has no y is found`() = runBlocking {
        val document = deck(label(FrameSpec(x = 300.0, w = 200.0, h = 100.0), align = "center"))
        val issues = DocumentDeckLintEngine().use { it.lintFullDeck(document).issues }
        assertEquals(listOf<String?>("label"), issues.filter { it.code == "SAFE_AREA_BLEED" }.map { it.nodeId })
    }

    @Test
    fun `every alignment name places a node as the stage does`() {
        // The free space around a 200 x 100 node on the stage is 1720 x 980.
        val expected = mapOf(
            "topStart" to (0f to 0f), "topLeft" to (0f to 0f),
            "topCenter" to (860f to 0f), "top" to (860f to 0f),
            "topEnd" to (1720f to 0f), "topRight" to (1720f to 0f),
            "centerStart" to (0f to 490f), "centerLeft" to (0f to 490f), "left" to (0f to 490f), "start" to (0f to 490f),
            "center" to (860f to 490f),
            "centerEnd" to (1720f to 490f), "centerRight" to (1720f to 490f), "right" to (1720f to 490f), "end" to (1720f to 490f),
            "bottomStart" to (0f to 980f), "bottomLeft" to (0f to 980f),
            "bottomCenter" to (860f to 980f), "bottom" to (860f to 980f),
            "bottomEnd" to (1720f to 980f), "bottomRight" to (1720f to 980f),
        )
        val actual = expected.mapValues { (align, _) ->
            boundsOfLabel(label(FrameSpec(w = 200.0, h = 100.0), align)).let { it.left to it.top }
        }
        assertEquals(expected, actual)
    }

    @Test
    fun `a stack aligns the children that have no alignment of their own`() {
        fun inStack(child: NodeSpec) = NodeSpec(
            id = "group",
            frame = FrameSpec(100.0, 100.0, 600.0, 400.0),
            stack = ContainerPayload(children = listOf(child), alignItems = "bottomEnd"),
        )
        val frame = FrameSpec(w = 200.0, h = 100.0)
        assertEquals(Rect(500f, 400f, 700f, 500f), boundsOfLabel(inStack(label(frame))))
        assertEquals(Rect(100f, 100f, 300f, 200f), boundsOfLabel(inStack(label(frame, align = "topStart"))))
    }

    /** The deck check, the size handles and the arrange commands ask for the same place. */
    @Test
    fun `a negative padding does not move the elements inside`() {
        val child = label(FrameSpec(x = 10.0, y = 10.0, w = 200.0, h = 100.0))
        fun stack(padding: Double) = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 300.0, y = 300.0, w = 600.0, h = 400.0),
            stack = ContainerPayload(children = listOf(child), padding = PaddingSpec(padding)),
        )
        assertEquals(Rect(310f, 310f, 510f, 410f), boundsOfLabel(stack(-40.0)))
        assertEquals(0.0 to 0.0, DocumentElementArrangeOps.containerContentInset(stack(-40.0)))
        assertEquals(12.0 to 12.0, DocumentElementArrangeOps.containerContentInset(stack(12.0)))
    }
}
