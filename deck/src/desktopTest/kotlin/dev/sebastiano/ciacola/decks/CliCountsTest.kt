package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.capture.CaptureTimeline
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.StateTimeSpan
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The messages of the command line count in words: "1 file", "2 files", never "file(s)". */
class CliCountsTest {
    private val root: Path = Files.createTempDirectory("ciacola-cli-counts-")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    private fun fileCommand(vararg args: String): String {
        val out = ByteArrayOutputStream()
        val stream = PrintStream(out, true, StandardCharsets.UTF_8)
        val code = DeckDocumentFileCli.run(arrayOf(*args), stream, stream)
        val text = out.toString(StandardCharsets.UTF_8)
        assertEquals(0, code, text)
        return text
    }

    @Test
    fun `only one thing has no plural`() {
        assertEquals(listOf("0 files", "1 file", "2 files"), (0..2).map { countOf(it, "file") })
    }

    @Test
    fun `pack and unpack say how many files`() {
        val deck = root.resolve("talk.deck.json")
        Files.writeString(deck, CanonicalJson.print(DeckDocument(id = "talk", title = "Talk", slides = listOf(SlideSpec(id = "s", title = "S")))))

        val packed = fileCommand("--pack", "--deck=$deck")
        val unpacked = fileCommand("--unpack", "--deck=${root.resolve("talk.ciacola")}")

        assertTrue(Regex("^Packed (1 file|\\d+ files) into ", RegexOption.MULTILINE).containsMatchIn(packed), packed)
        assertTrue(Regex("^Unpacked (1 file|\\d+ files)\\. ", RegexOption.MULTILINE).containsMatchIn(unpacked), unpacked)
    }

    @Test
    fun `a beat that does not exist says how many there are`() {
        val timeline = CaptureTimeline(
            DeckTimelineSnapshot(
                totalDurationMs = 4_000,
                slides = emptyList(),
                eventBeats = emptyList(),
                tracks = emptyList(),
                stateSpans = listOf(
                    StateTimeSpan(0, 0, 0, 0, 1_000, isBoundary = false, isHold = true),
                    StateTimeSpan(1, 1, 0, 1_000, 1_000, isBoundary = false, isHold = true),
                    StateTimeSpan(2, 1, 1, 2_000, 1_000, isBoundary = false, isHold = true),
                ),
            ),
        )

        val one = assertFailsWith<IllegalArgumentException> { timeline.transitionMs(0, 5) }
        val two = assertFailsWith<IllegalArgumentException> { timeline.transitionMs(1, 5) }

        assertContains(one.message.orEmpty(), "(1 beat, numbered from 0)")
        assertContains(two.message.orEmpty(), "(2 beats, numbered from 0)")
    }
}
