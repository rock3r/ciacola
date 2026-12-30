package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** "1 resolved since last check" is about findings that are gone from the deck, not about findings that the author hid. */
class HiddenFindingTrendTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun deck(heading: String) = DeckDocument(
        id = "hidden-trend",
        title = "Hidden trend",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "h1",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 110.0),
                        text = TextPayload(value = RichTextValue.Plain(heading), style = "body"),
                    ),
                ),
            ),
        ),
    )

    /** Checks a deck with one finding, runs [test], and closes everything. `check` returns the summary of a new check. */
    private fun withCheckedDeck(test: suspend (lint: DocumentDeckLintController, check: suspend () -> String) -> Unit) {
        val root = Files.createTempDirectory("ciacola-hidden-trend-")
        folders.deleteAfterTest(root)
        runBlocking {
            val lint = DocumentDeckLintController(DeckDocumentStore(deck("🚀 Ship cleanly"), initialLoad = DeckLoadState.Loaded))
            lint.ignoreStore = InsightsIgnoreStore(root.resolve("deck.insights-ignores.json"), warn = {})
            var now = 1_000L
            val insights = StudioInsightsController(lintController = lint, appPaths = testAppPaths(root), clockMillis = { now })
            try {
                insights.selectLevel(InsightsLevel.Structure)
                // This scope ends when all that the check started has ended, the trend too.
                suspend fun runCheck() = coroutineScope {
                    now += 1_000L
                    insights.checkDeck(this)
                }
                runCheck()
                assertEquals(listOf("EMOJI_AS_ICON"), lint.issues.map { it.code })
                test(lint) {
                    runCheck()
                    InsightsTrend.summary(assertNotNull(insights.lastTrendDelta))
                }
            } finally {
                insights.close()
                lint.close()
            }
        }
    }

    @Test
    fun `a hidden finding is not resolved, and is not new when it shows again`() = withCheckedDeck { lint, check ->
        val finding = lint.issues.single()
        assertIs<InsightsIgnoreUpdateResult.Updated>(lint.hideInsight(finding))
        assertEquals("No change since last check", check())
        assertEquals(0, lint.insightCount)

        assertTrue(lint.unhideInsight(finding))
        assertEquals("No change since last check", check())
        assertEquals(1, lint.insightCount)
    }

    @Test
    fun `a finding that is gone from the deck is resolved, and one that comes back is new`() = withCheckedDeck { lint, check ->
        lint.store.edit("Edit") { deck("Ship cleanly") }
        assertEquals("1 resolved since last check", check())
        lint.store.edit("Edit") { deck("🚀 Ship cleanly") }
        assertEquals("1 new since last check", check())
    }
}
