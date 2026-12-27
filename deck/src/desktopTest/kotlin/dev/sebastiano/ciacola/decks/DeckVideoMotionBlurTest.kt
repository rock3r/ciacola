package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `export-video --motion-blur`: its option, and a deck with a particle system that is drawn for real. */
class DeckVideoMotionBlurTest {
    private val folder = Files.createTempDirectory("ciacola-motion-blur-")
    private val oldFactory = DeckAgentCli.videoExporterFactory

    @AfterTest
    fun cleanUp() {
        DeckAgentCli.videoExporterFactory = oldFactory
        folder.toFile().deleteRecursively()
    }

    @Test
    fun `the option takes no value, a number of samples, true or false`() {
        assertEquals(8, parseMotionBlur("--motion-blur")?.samples)
        assertEquals(8, parseMotionBlur("--motion-blur=true")?.samples)
        assertEquals(12, parseMotionBlur("--motion-blur=12")?.samples)
        assertNull(parseMotionBlur("--motion-blur=false"))
        for (value in listOf("", "0", "1", "33", "lots")) {
            val message = assertFailsWith<IllegalStateException> { parseMotionBlur("--motion-blur=$value") }.message.orEmpty()
            assertTrue("from 2 to 32" in message, message)
        }
    }

    @Test
    fun `a wrong value and a command without the option are refused`() {
        val (code, err) = run("--export-video", "--deck=nope", "--motion-blur=100")
        assertEquals(1, code)
        assertTrue("Invalid --motion-blur value '100'" in err, err)
        val (otherCode, otherErr) = run("--render-slides", "--deck=nope", "--motion-blur")
        assertEquals(1, otherCode)
        assertTrue("--motion-blur does not work with render-slides" in otherErr, otherErr)
    }

    @Test
    fun `check-only looks at the blurred frames, also backward and with chosen slides`() {
        val deck = writeDeck()
        val sharp = export(deck, "--check-only", "--backward", "--slides=2")
        val blurred = export(deck, "--check-only", "--backward", "--slides=2", "--motion-blur=4")
        assertEquals(sharp.size, blurred.size)
        assertTrue(sharp.indices.any { !sharp[it].contentEquals(blurred[it]) }, "some frame is blurred")
    }

    @Test
    fun `particles are at the same place at the end with and without blur`() {
        val deck = writeDeck()
        val sharp = export(deck)
        val blurred = export(deck, "--motion-blur=4")
        assertEquals(sharp.size, blurred.size)
        // The last frame is sharp. It shows particles that have moved since the first slide.
        assertContentEquals(sharp.last(), blurred.last())
        assertFalse(sharp.last().contentEquals(sharp[sharp.size - 2]), "the particles move while the slide rests")
        assertFalse(sharp[sharp.size - 2].contentEquals(blurred[blurred.size - 2]), "and are blurred before the end")
    }

    @Test
    fun `the motion blur of the deck is in a normal video, and not under the blur of the video`() {
        val sharp = export(writeDeck())
        val blurredVideo = export(writeDeck(), "--motion-blur=4")
        val deckBlur = export(writeDeck(motionBlur = 1.0))
        val both = export(writeDeck(motionBlur = 1.0), "--motion-blur=4")
        assertEquals(sharp.size, deckBlur.size)
        assertTrue(sharp.indices.any { !sharp[it].contentEquals(deckBlur[it]) }, "the card is blurred in a normal video")
        assertEquals(blurredVideo.size, both.size)
        for (i in blurredVideo.indices) assertContentEquals(blurredVideo[i], both[i], "frame $i is blurred twice")
    }

    /** The frames that the encoder and the flash check get. */
    private fun export(deck: Path, vararg options: String): List<ByteArray> {
        val frames = ArrayList<ByteArray>()
        DeckAgentCli.videoExporterFactory = { fps, hold, size, onBeatSpan, backward, _, motionBlur ->
            StoryboardVideoExporter(
                fps = fps,
                ffmpegChecker = { true },
                sinkFactory = { path, _, _, _ ->
                    object : VideoFrameSink {
                        override suspend fun writeFrame(rgbaBytes: ByteArray) {
                            frames += rgbaBytes.copyOf()
                        }

                        override suspend fun finish() {
                            if ("--check-only" !in options) Files.write(path, byteArrayOf(0))
                        }

                        override fun abort() = Unit
                    }
                },
                holdDurationForState = hold,
                outputSize = size,
                onBeatSpan = onBeatSpan,
                backward = backward,
                motionBlur = motionBlur,
            )
        }
        val out = if ("--check-only" in options) emptyArray() else arrayOf("--out=${folder.resolve("out.mp4")}")
        val (code, err) = run("--export-video", "--deck=$deck", "--fps=20", "--size=192x108", *out, *options)
        assertEquals(0, code, err)
        return frames
    }

    /** Two slides of two steps. A card moves on the second step, next to a fountain of particles. */
    private fun writeDeck(motionBlur: Double? = null): Path {
        val slides = listOf("a", "b").joinToString(",") { id ->
            """
            { "id": "$id", "background": "#000000", "beats": [ { "autoAdvanceMs": 200 }, { "autoAdvanceMs": 200 } ],
              "nodes": [
                { "id": "$id-card", "frame": { "x": 100, "y": 700, "w": 300, "h": 200 },
                  "stack": { "children": [ { "id": "$id-label", "text": { "value": "Card", "color": "#000000" } } ], "surface": { "fill": "#FFFFFF" } },
                  "builds": [ { "kind": "change", "beat": 1, "durationMs": 330,
                    "set": { "frame": { "x": 1400, "y": 700, "w": 300, "h": 200 } } } ] },
                { "id": "$id-fountain", "frame": { "x": 560, "y": 100, "w": 800, "h": 500 },
                  "particles": { "seed": 7, "preRollMs": 500, "emitters": [
                    { "id": "f", "rate": 40, "speed": 600, "spread": 90, "size": 40, "colors": [ "#FFFFFF" ] } ] } }
              ] }
            """
        }
        val json = """
            { "format": 1, "id": "blur", "title": "Blur", "defaultTheme": "dark",
              "themes": { "dark": { "preset": "stageDark", "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
              ${motionBlur?.let { "\"motionBlur\": $it," }.orEmpty()}
              "slides": [ $slides ] }
        """
        return Files.writeString(folder.resolve("blur.deck.json"), json)
    }

    private fun run(vararg args: String): Pair<Int, String> {
        val oldErr = System.err
        val err = ByteArrayOutputStream()
        System.setErr(PrintStream(err, true, Charsets.UTF_8))
        return try {
            DeckAgentCli.runCli(arrayOf(*args)) to err.toString(Charsets.UTF_8)
        } finally {
            System.setErr(oldErr)
        }
    }
}
