package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `magic-move-pairs` prints. */
class DeckMagicMovePairsCliTest {
    private fun box(id: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 100.0, 120.0, 80.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun report(doc: DeckDocument): List<String> {
        val out = ByteArrayOutputStream()
        PrintStream(out, true, StandardCharsets.UTF_8).use { DeckMagicMovePairsCli.printPairs(doc, it) }
        return out.toString(StandardCharsets.UTF_8).lines().filter { it.isNotEmpty() }
    }

    @Test
    fun `a move into a reprise lists the hub's elements`() {
        val doc = DeckDocument(
            id = "talk",
            slides = listOf(
                SlideSpec(id = "hub", nodes = listOf(box("card", 600.0))),
                SlideSpec(id = "a", nodes = listOf(box("card", 100.0)), transition = TransitionSpec(type = TransitionType.MagicMove)),
                SlideSpec(id = "again", reprise = "hub"),
            ),
        )
        assertEquals(listOf("a -> again: 1 pair(s)", "  key=card kind=shape source=id ids=card"), report(doc))
    }
}
