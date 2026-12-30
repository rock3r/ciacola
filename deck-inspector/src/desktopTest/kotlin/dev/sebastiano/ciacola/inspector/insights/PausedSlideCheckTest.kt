package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule

/** The deck file can change on disk while presenting. A copy check that waits for the end then still checks its own slide. */
class PausedSlideCheckTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun slide(id: String) = SlideSpec(
        id = id,
        nodes = listOf(
            NodeSpec(
                id = "$id-body",
                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                text = TextPayload(value = RichTextValue.Plain("Certainly! Filler on $id."), style = "body"),
            ),
        ),
    )

    private val deck = DeckDocument(id = "paused-check", title = "Paused check", slides = listOf(slide("s1"), slide("s2"), slide("s3")))

    /** Starts a check with [start], presents, changes the slides with [change], stops presenting, and then runs [verify]. */
    private fun afterPresenting(
        start: InsightsStudio.() -> Unit,
        change: (List<SlideSpec>) -> List<SlideSpec>,
        verify: suspend InsightsStudio.() -> Unit,
    ) {
        val client = ScriptedCopyClient(gate = CompletableDeferred()) { checkId, _ -> checkId == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER }
        withInsightsStudio(folders, deck, client) {
            start()
            client.started.await()
            assertTrue(insights.isRunningCopyInsights)
            insights.pauseForPresenting()
            store.applyExternalChange(store.document.copy(slides = change(store.document.slides)))
            client.gate.complete(Unit)
            insights.resumeAfterPresenting(scope)
            verify()
        }
    }

    private fun InsightsStudio.checkSecondSlide() = insights.checkSlide(scope, slideIndex = 1)

    private suspend fun InsightsStudio.assertFindingsOn(vararg slideIdsAndPositions: Pair<String, Int>) {
        insights.awaitCopyCheckForTest()
        assertEquals(slideIdsAndPositions.toSet(), copyFindings().map { it.slideId to it.slideIndex }.toSet())
    }

    @Test
    fun `it checks its slide at the new place when a slide was added before it`() =
        afterPresenting({ checkSecondSlide() }, { listOf(slide("new")) + it }) { assertFindingsOn("s2" to 2) }

    @Test
    fun `it checks its slide at the new place when the slides were moved`() =
        afterPresenting({ checkSecondSlide() }, { listOf(it[1], it[0], it[2]) }) { assertFindingsOn("s2" to 0) }

    @Test
    fun `it checks no other slide when its slide was deleted`() =
        afterPresenting({ checkSecondSlide() }, { slides -> slides.filter { it.id != "s2" } }) {
            assertFalse(insights.isRunningCopyInsights, "there is nothing to check")
            assertFindingsOn()
        }

    @Test
    fun `it checks its slide when the deck did not change`() =
        afterPresenting({ checkSecondSlide() }, { it }) { assertFindingsOn("s2" to 1) }

    @Test
    fun `a check of the deck checks every slide of the changed deck once`() =
        afterPresenting({ insights.checkDeck(scope) }, { listOf(slide("new")) + it.drop(1) }) {
            assertFindingsOn("new" to 0, "s2" to 1, "s3" to 2)
            assertEquals(3, copyFindings().size)
        }
}
