package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `s51` flowing fifteen-script wall. */
class SmoothBackportCH34SpecimensTest {

    @Test
    fun `fifteen-script flow streams every word in once and then holds`() {
        for ((itemIdx, row) in FIFTEEN_SCRIPTS.withIndex()) {
            for (tokIdx in row.tokens.indices) {
                assertEquals(0f, computeScriptFlowWordAlpha(itemIdx, tokIdx, row.tokens.size, 0f), "nothing is shown before the stream")
                assertEquals(1f, computeScriptFlowWordAlpha(itemIdx, tokIdx, row.tokens.size, 1f), 0.0001f, "every word is in at the end")
                var previous = 0f
                for (step in 0..20) {
                    val alpha = computeScriptFlowWordAlpha(itemIdx, tokIdx, row.tokens.size, step / 20f)
                    assertTrue(alpha >= previous, "alpha never drops while streaming")
                    previous = alpha
                }
            }
            // Words of one script arrive in order.
            val mid = 0.4f
            val alphas = row.tokens.indices.map { computeScriptFlowWordAlpha(itemIdx, it, row.tokens.size, mid) }
            assertEquals(alphas.sortedDescending(), alphas)
        }
    }

    @Test
    fun `fifteen-script flow keeps every script's text and the deck uses it on s51`() {
        val text = buildFifteenScriptFlow(Color.Black, SpanStyle(), 1f).text.replace("\u2060", "")
        for (row in FIFTEEN_SCRIPTS) {
            val joined = row.tokens.joinToString(if (row.joinWithSpace) " " else "")
            assertTrue(joined in text, "Missing '$joined'")
        }

        val reg = AllDocumentDecks.smoothEntrance
        val decl = assertNotNull(reg.specimens.find(SMOOTH_FIFTEEN_SCRIPT_FLOW_REF))
        assertNotNull(decl.track("flow"))
        assertNull(decl.loop("time"), "a one-shot stream declares no loop")
        val doc = loadClasspathDeckDocument(DeckEntry(id = reg.id, title = reg.title, resourcePath = reg.resourcePath, specimens = reg.specimens))
        val wall = doc.slides.first { it.id == "s51" }.nodes.first { it.id == "s51:script-wall" }
        assertEquals(SMOOTH_FIFTEEN_SCRIPT_FLOW_REF, wall.specimen?.ref)
    }
}
