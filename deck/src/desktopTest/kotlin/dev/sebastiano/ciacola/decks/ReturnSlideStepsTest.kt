package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.decodeDeckBytes
import java.nio.file.Files
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** A return slide plays one step, also when its `beats` list more. */
class ReturnSlideStepsTest {
    private val deckJson = """
        {
          "format": 1,
          "id": "return-steps",
          "title": "Return steps",
          "defaultTheme": "dark",
          "themes": { "dark": { "preset": "stageDark" } },
          "slides": [
            {
              "id": "hub",
              "beats": [{}, {}],
              "nodes": [
                { "id": "words", "frame": { "x": 100, "y": 100, "w": 600, "h": 120 }, "text": { "value": "Agenda" } }
              ]
            },
            { "id": "return", "reprise": "hub", "beats": [{}, {}] }
          ]
        }
    """.trimIndent()

    @Test
    fun stillsHaveOneImageForAReturnSlide() {
        val dir = Files.createTempDirectory("ciacola-return-steps-")
        try {
            val deck = dir.resolve("return-steps.deck.json").also { it.writeText(deckJson) }
            val out = dir.resolve("out")
            assertEquals(0, DeckAgentCli.runCli(arrayOf("--render-slides", "--deck=$deck", "--size=320x180", "--out=$out")))
            val images = Files.list(out).use { files -> files.map { it.name }.filter { it.endsWith(".png") }.sorted().toList() }
            assertEquals(listOf("001-hub-b00.png", "001-hub-b01.png", "002-return-b00.png"), images)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aVideoHoldsAReturnSlideAsLongAsAnyLastStep() {
        val document = assertIs<DeckDecodeResult.Success>(decodeDeckBytes(deckJson.toByteArray())).document
        for (range in listOf(null, listOf(1..2))) {
            val prepared = DeckAgentCli.prepareExportDocument(document, range).document
            val holds = listOf(Storyboard.Index(0, 0), Storyboard.Index(0, 1), Storyboard.Index(1, 0))
                .map { DeckAgentCli.exportHoldDuration(prepared, it) }
            assertEquals(listOf(1.seconds, 2.seconds, 2.seconds), holds, "slides $range")
        }
    }
}
