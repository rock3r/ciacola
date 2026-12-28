package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeGroupEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A slide looks the same before and after Group and Ungroup, at rest and while its elements move. */
class GroupedElementsRenderTest {

    private fun box(id: String, x: Double, y: Double, color: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 70.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = builds.toList(),
    )

    private val deck = DeckDocument(
        id = "grouped",
        stage = compactStage(),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#0F172A"),
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    box("under", 90.0, 60.0, "#334155"),
                    // It leaves the box of the group, and lands on half a unit.
                    box(
                        "mover", 40.4, 50.5, "#F97316",
                        Build.Change(
                            beat = 1,
                            durationMs = 1000,
                            set = buildJsonObject {
                                putJsonObject("frame") {
                                    put("x", 290)
                                    put("y", 170.5)
                                }
                                put("rotation", 30)
                            },
                        ),
                    ),
                    box("fader", 150.0, 100.0, "#22C55E", Build.Enter(beat = 2, effect = "moveIn", durationMs = 1000)),
                    NodeSpec(id = "line", connector = ConnectorPayload(from = "mover", to = "fader")),
                    NodeSpec(
                        id = "label",
                        frame = FrameSpec(60.0, 20.0, 160.0, 30.0),
                        text = TextPayload(value = RichTextValue.Plain("Label")),
                    ),
                ),
            ),
        ),
    )

    /** The slide at rest on each step, then in the middle of both steps. */
    private fun frames(document: DeckDocument): Map<String, RenderedFrame> = DocumentStageHarness(document).use { stage ->
        val frames = LinkedHashMap<String, RenderedFrame>()
        for (step in 0..2) frames["step $step"] = stage.jumpAndSettle(Storyboard.Index(0, step))
        for (step in 0..1) {
            for (part in listOf(0.3f, 0.6f)) {
                frames["$part of the way from step $step"] = stage.seekSegment(stage.valueStateIndex(0, step), part)
            }
        }
        frames
    }

    @Test
    fun `group and ungroup change no picture`() {
        val members = setOf("mover", "fader", "line", "label")
        val (grouped, groupId) = assertNotNull(NodeGroupEdits.group(deck, "s1", members))
        assertEquals(listOf("under", groupId), grouped.slides.single().nodes.map { it.id })
        val (ungrouped) = assertNotNull(NodeGroupEdits.ungroup(grouped, "s1", setOf(groupId)))

        val before = frames(deck)
        val moving = before.getValue("0.3 of the way from step 0")
        assertTrue(diffFrames(before.getValue("step 0"), moving).differingPixels > 100, "the element is on its way")
        assertTrue(diffFrames(before.getValue("step 1"), moving).differingPixels > 100, "and not there yet")

        for ((name, after) in mapOf("grouped" to frames(grouped), "ungrouped" to frames(ungrouped))) {
            for ((moment, expected) in before) assertFramesEqual(expected, after.getValue(moment), "$name, $moment")
        }
    }

    @Test
    fun `a turned text that the group limits in height stays in its place after Ungroup`() {
        val text = NodeSpec(
            id = "label",
            frame = FrameSpec(0.0, 0.0, 120.0),
            text = TextPayload(value = RichTextValue.Plain("One two three four five six"), size = 20.0),
            rotation = 30.0,
        )
        fun deckWith(node: NodeSpec) = deck.copy(slides = deck.slides.map { it.copy(nodes = listOf(node)) })
        fun picture(document: DeckDocument) =
            DocumentStageHarness(document).use { it.jumpAndSettle(Storyboard.Index(0, 0)) }
        val group = NodeSpec(id = "g", frame = FrameSpec(40.0, 20.0, 160.0, 30.0), stack = ContainerPayload(children = listOf(text)))
        val grouped = deckWith(group)
        val (ungrouped) = assertNotNull(NodeGroupEdits.ungroup(grouped, "s1", setOf("g"), mapOf("label" to FrameSpec(w = 120.0, h = 30.0))))
        val expected = picture(grouped)
        assertFramesEqual(expected, picture(ungrouped), "the first step")
        val free = picture(deckWith(text.copy(frame = FrameSpec(40.0, 20.0, 120.0))))
        assertTrue(diffFrames(expected, free).differingPixels > 100, "without a height, the text would move")
    }

    @Test
    fun `a turned text that its container limits in height stays in its place after Group`() {
        val text = NodeSpec(
            id = "label",
            frame = FrameSpec(0.0, 0.0, 120.0),
            text = TextPayload(value = RichTextValue.Plain("One two three four five six"), size = 20.0),
            rotation = 30.0,
        )
        fun deckWith(vararg children: NodeSpec): DeckDocument {
            val parent = NodeSpec(id = "p", frame = FrameSpec(40.0, 20.0, 300.0, 30.0), stack = ContainerPayload(children = children.toList()))
            return deck.copy(slides = deck.slides.map { it.copy(nodes = listOf(parent)) })
        }
        fun picture(document: DeckDocument) =
            DocumentStageHarness(document).use { it.jumpAndSettle(Storyboard.Index(0, 0)) }
        val low = box("low", 200.0, 100.0, "#F97316")
        val before = deckWith(text, low)
        val measured = mapOf("label" to FrameSpec(w = 120.0, h = 30.0))
        val (grouped) = assertNotNull(NodeGroupEdits.group(before, "s1", setOf("label", "low"), measured))
        val expected = picture(before)
        assertFramesEqual(expected, picture(grouped), "the first step")
        val tall = NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 300.0, 200.0), stack = ContainerPayload(children = listOf(text, low)))
        assertTrue(diffFrames(expected, picture(deckWith(tall))).differingPixels > 100, "without a height, the text would move")
    }
}
