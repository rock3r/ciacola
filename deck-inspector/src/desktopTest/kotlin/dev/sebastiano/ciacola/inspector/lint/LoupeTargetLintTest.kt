package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class LoupeTargetLintTest {

    @Test
    fun `a target that is off the slide is named as Studio names it with its build step`() = runBlocking {
        val card = NodeSpec(
            id = "n1",
            name = "Price card",
            frame = FrameSpec(w = 100.0, h = 50.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Exit(beat = 2, effect = "dissolve")),
        )
        val lens = NodeSpec(id = "n2", name = "Magnifier", loupe = LoupePayload(target = "n1", children = listOf(card)))
        val deck = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = listOf(lens))))

        val issue = DocumentDeckLintEngine().use { it.lintSingleSlide(deck, 0, includeStructuralInsights = false) }.issues
            .single { it.code == "LOUPE_TARGET_NOT_ON_SLIDE" }
        assertEquals(
            "\u201CMagnifier\u201D magnifies \u201CPrice card\u201D, which isn\u2019t on the slide on Build Step 3.",
            plainLintSentence(issue, deck),
        )
        assertEquals(2, issue.beatIndex)
    }
}
