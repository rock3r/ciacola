package dev.sebastiano.ciacola.document.render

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
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A word that stays in the code from one Build Step to the next has the colour of the step on the stage. */
class CodeColourAfterChangeTest {

    /** Code that changes from [first] to [second], with comments and strings in pure red. */
    private fun deck(first: String, second: String) = DeckDocument(
        id = "colours",
        stage = compactStage(),
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("code.comment" to "#FF0000", "code.string" to "#FF0000")),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 20.0, y = 40.0, w = 360.0, h = 120.0),
                        code = CodePayload(value = first, language = "kotlin"),
                        builds = listOf(
                            Build.Change(beat = 1, set = buildJsonObject { putJsonObject("code") { put("value", second) } }),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun RenderedFrame.redPixels(): Int =
        (0 until 400).sumOf { x -> (0 until 240).count { y -> pixelRgba(x, y).let { it[0] > 150 && it[1] < 70 && it[2] < 70 } } }

    private fun assertRedOnFirstStepOnly(first: String, second: String) {
        DocumentStageHarness(deck(first, second)).use { h ->
            assertTrue(h.jumpAndSettle(Storyboard.Index(0, 0)).redPixels() > 0, "step 1 draws $first in red")
            assertEquals(0, h.jumpAndSettle(Storyboard.Index(0, 1)).redPixels(), "step 2 draws $second")
        }
    }

    @Test
    fun `uncommented code loses the colour of the comment`() = assertRedOnFirstStepOnly("// total price", "total price")

    @Test
    fun `a word that leaves a string loses the colour of the string`() = assertRedOnFirstStepOnly("\"total price\"", "total price")
}
