package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals

/** A copy of a text that its `align` places is drawn with the same lines as the original. */
class CopiedTextSizeTest {

    private val longer = buildJsonObject { put("value", "A longer text on the next step") }
    private val lines = "The parent gives this paragraph its full width, so it wraps only at the edge of the slide. "

    /** Where each element is laid out or, with [drawn], drawn: only that includes its `offset`. */
    private fun bounds(document: DeckDocument, beat: Int = 0, drawn: Boolean = false): Map<String, Rect> {
        val registry = StageInspectionRegistry()
        val config = DocumentRenderConfig(
            baseDensity = 1f,
            themeName = "dark",
            fontsDir = bundledFontsDirPath(),
            stageDecorator = ContentDecorator { inner ->
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) { inner() }
            },
        )
        return DocumentStageHarness(document, initialConfig = config).use { h ->
            h.jumpAndSettle(Storyboard.Index(0, beat), settleFrames = 6)
            registry.nodes.mapValues { if (drawn) it.value.drawnStageBounds else it.value.stageBounds }
        }
    }

    /** Compares a text and its copy on the first step, where the copy is made, and after the [change] of its text. */
    private fun assertCopyKeepsItsSize(value: String, align: String, change: JsonObject? = null, container: ((List<NodeSpec>) -> NodeSpec)? = null) {
        val text = NodeSpec(id = "text", align = align, text = TextPayload(value = RichTextValue.Plain(value), size = 24.0)).let { node ->
            if (change == null) node else node.copy(builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("text", change) })))
        }
        val copied = container?.invoke(listOf(text.copy(align = null)))?.copy(align = align) ?: text
        val document = DeckDocument(
            id = "copied-text",
            stage = compactStage(width = 960, height = 540),
            slides = listOf(SlideSpec(id = "s1", title = "Copied text", beats = List(2) { BeatSpec() }, nodes = listOf(copied))),
        )
        val drawn = bounds(document).getValue(copied.id)
        val frame = FrameSpec(drawn.left.toDouble(), drawn.top.toDouble(), drawn.width.toDouble(), drawn.height.toDouble())
        val (edited, ids) = DeckStructureEdits.duplicateNodes(document, "s1", listOf(copied.id), drawnFrames = mapOf(copied.id to frame))
        val after = bounds(edited)
        assertEquals(drawn, after.getValue(copied.id))
        assertEquals(drawn.size, after.getValue(ids.single()).size, "$align: the copy has the size of the original")
        val later = bounds(edited, beat = 1)
        assertEquals(later.getValue(copied.id).size, later.getValue(ids.single()).size, "$align: the same on the next step")
        fun distance(bounds: Map<String, Rect>) = bounds.getValue(ids.single()).topLeft - bounds.getValue(copied.id).topLeft
        assertEquals(distance(after), distance(later), "$align: the copy is as far from the original on the next step")
    }

    @Test
    fun `a paragraph over the full width keeps its lines`() = assertCopyKeepsItsSize(lines.repeat(4), "center")

    @Test
    fun `a short text at the right edge stays on one line`() = assertCopyKeepsItsSize("A short text", "bottomEnd")

    @Test
    fun `a text that a later step makes longer stays on one line`() =
        assertCopyKeepsItsSize("Short", "center", change = longer)

    @Test
    fun `a row whose text a later step makes longer grows with it`() =
        assertCopyKeepsItsSize("Short", "center", change = longer) { NodeSpec(id = "row", row = ContainerPayload(children = it)) }

    @Test
    fun `a column at the bottom edge keeps its height`() =
        assertCopyKeepsItsSize(lines.repeat(4), "bottomStart") { NodeSpec(id = "column", column = ContainerPayload(children = it)) }

    @Test
    fun `a stack keeps the full size it is drawn in`() =
        assertCopyKeepsItsSize("Short", "center", change = longer) { NodeSpec(id = "stack", stack = ContainerPayload(children = it)) }

    @Test
    fun `a copy in a stack that grows later moves with the original`() {
        val text = NodeSpec(id = "text", align = "center", text = TextPayload(value = RichTextValue.Plain("Short"), size = 24.0))
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(20.0, 20.0, 400.0, 200.0),
            stack = ContainerPayload(children = listOf(text)),
            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("w", 800) }) })),
        )
        val document = DeckDocument(
            id = "copied-text",
            stage = compactStage(width = 960, height = 540),
            slides = listOf(SlideSpec(id = "s1", title = "Copied text", beats = List(2) { BeatSpec() }, nodes = listOf(stack))),
        )
        val drawn = bounds(document).getValue("text").translate(-20f, -20f)
        val frame = FrameSpec(drawn.left.toDouble(), drawn.top.toDouble(), drawn.width.toDouble(), drawn.height.toDouble())
        val (edited, ids) = DeckStructureEdits.duplicateNodes(document, "s1", listOf("text"), drawnFrames = mapOf("text" to frame))
        for (beat in 0..1) {
            val after = bounds(edited, beat, drawn = true)
            assertEquals(Offset(24f, 24f), after.getValue(ids.single()).topLeft - after.getValue("text").topLeft, "step $beat")
        }
    }

    @Test
    fun `a paragraph that only changes its colour keeps its lines`() =
        assertCopyKeepsItsSize(lines.repeat(4), "center", change = buildJsonObject { put("color", "#FF0000") })
}
