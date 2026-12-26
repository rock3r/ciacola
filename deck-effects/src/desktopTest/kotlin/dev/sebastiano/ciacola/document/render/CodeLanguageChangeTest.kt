package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Code that changes its language on a Build Step. Comments are pure red, and `//` starts a comment in Kotlin
 * but not in Python, so the same line is red in the one and has no red in the other.
 */
class CodeLanguageChangeTest {

    private val comment = "// total price"

    private fun node(code: CodePayload, change: Map<String, String>) = NodeSpec(
        id = "code",
        frame = FrameSpec(x = 20.0, y = 40.0, w = 360.0, h = 120.0),
        code = code,
        builds = listOf(
            Build.Change(beat = 1, durationMs = 1000, set = JsonObject(mapOf("code" to JsonObject(change.mapValues { JsonPrimitive(it.value) })))),
        ),
    )

    private fun <T> onStage(code: CodePayload, change: Map<String, String>, block: DocumentStageHarness.() -> T): T {
        val deck = DeckDocument(
            id = "languages",
            stage = compactStage(),
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("code.comment" to "#FF0000"))),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node(code, change)))),
        )
        return DocumentStageHarness(deck).use(block)
    }

    private fun RenderedFrame.redPixels(): Int =
        (0 until 400).sumOf { x -> (0 until 240).count { y -> pixelRgba(x, y).let { it[0] > 150 && it[1] < 70 && it[2] < 70 } } }

    /** All the green of the frame. The words lose it as they turn red, and nothing else on the stage changes. */
    private fun RenderedFrame.green(): Long =
        (0 until 400).sumOf { x -> (0 until 240).sumOf { y -> pixelRgba(x, y)[1].toLong() } }

    @Test
    fun `a change of language alone goes from the colours of one to those of the other`() {
        onStage(CodePayload(value = comment, language = "kotlin"), mapOf("language" to "python")) {
            val kotlin = jumpAndSettle(Storyboard.Index(0, 0))
            val python = jumpAndSettle(Storyboard.Index(0, 1))
            assertTrue(kotlin.redPixels() > 0, "a comment in Kotlin")
            assertEquals(0, python.redPixels(), "no comment in Python")

            val step = valueStateIndex(0, 0)
            assertTrue(seekSegment(step, 0f).redPixels() > 0, "the step starts with the colours of Kotlin")
            val middle = seekSegment(step, 0.5f).green()
            assertTrue(middle > kotlin.green() && middle < python.green(), "halfway, the colours are between the two")
            assertEquals(0, seekSegment(step, 0.97f).redPixels(), "the step ends with the colours of Python")
        }
    }

    @Test
    fun `a change of language alone goes back the same way`() {
        onStage(CodePayload(value = comment, language = "kotlin"), mapOf("language" to "python")) {
            val kotlin = jumpAndSettle(Storyboard.Index(0, 0)).green()
            val python = jumpAndSettle(Storyboard.Index(0, 1)).green()
            val (frames, _) = advanceAndCaptureMultiple(AdvanceDirection.Backward, listOf(0.03f, 0.5f, 0.97f))
            assertEquals(0, frames.getValue(0.97f).redPixels(), "going back starts with the colours of Python")
            assertTrue(frames.getValue(0.5f).green() in kotlin + 1 until python, "halfway, the colours are between the two")
            assertTrue(frames.getValue(0.03f).redPixels() > 0, "going back ends with the colours of Kotlin")
        }
    }

    @Test
    fun `new code in a new language arrives in the colours of that language`() {
        // All the words are new, so each side fades with the colours it has at rest.
        onStage(CodePayload(value = "alpha", language = "python"), mapOf("value" to comment, "language" to "kotlin")) {
            assertEquals(0, jumpAndSettle(Storyboard.Index(0, 0)).redPixels())
            assertTrue(jumpAndSettle(Storyboard.Index(0, 1)).redPixels() > 0, "a comment in Kotlin")
            assertTrue(seekSegment(valueStateIndex(0, 0), 0.97f).redPixels() > 0, "it is a comment before the step ends too")
        }
    }

    @Test
    fun `each language has a state of its own and another name for the same language has none`() {
        fun timeline(language: String?, next: String) =
            buildCodeStateTimeline(node(CodePayload(value = comment, language = language), mapOf("language" to next)), beatCount = 2)

        val changed = timeline("kotlin", "python")
        assertContentEquals(intArrayOf(0, 1), changed.beatToStateIndex)
        assertEquals(0, changed.stateIndexOf(CodePayload(value = comment, language = "kotlin")))
        assertEquals(1, changed.stateIndexOf(CodePayload(value = comment, language = "python")))

        assertContentEquals(intArrayOf(0, 0), timeline("kotlin", "kt").beatToStateIndex)
        assertContentEquals(intArrayOf(0, 0), timeline(null, "kotlin").beatToStateIndex, "code with no language is Kotlin")
    }
}
