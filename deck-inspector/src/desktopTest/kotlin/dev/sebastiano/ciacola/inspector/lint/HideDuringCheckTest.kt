package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * A slide check reads the hide rules off the UI thread. A Hide or Unhide that lands after that read
 * but before the check publishes must survive: the check must not put the older rules back.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class HideDuringCheckTest {

    // The emoji title gives a Structural Insight that Hide can act on.
    private fun deck(): DeckDocument = DeckDocument(
        id = "hide-during-check",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"),
            ),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Opening",
                background = Fill.Solid("background"),
                nodes = listOf(
                    NodeSpec(
                        id = "emoji-title",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 820.0, h = 90.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("🚀 Ship faster without ceremony"),
                            color = "foreground",
                            size = 64.0,
                            style = "title",
                        ),
                    ),
                ),
            ),
        ),
    )

    private data class Setup(val dir: Path, val controller: DocumentDeckLintController, val insight: DocumentLintIssue)

    private fun withInsight(block: suspend (Setup) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("hide-during-check-")
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val ignoreStore = InsightsIgnoreStore(dir.resolve("hide-during-check.insights-ignores.json"))
        val controller = DocumentDeckLintController(store = store, deckDir = dir, ignoreStore = ignoreStore)
        try {
            controller.lintSlideNow(0, listOf("dark"))
            val insight = controller.issues.firstOrNull { it.severity == LintSeverity.Insight }
            checkNotNull(insight) { "the fixture yields an Insight: ${controller.allIssues}" }
            block(Setup(dir, controller, insight))
        } finally {
            controller.close()
            dir.deleteRecursively()
        }
    }

    /** Starts a check, runs [during] once it has read the sidecar but before it publishes, then lets it land. */
    private suspend fun DocumentDeckLintController.checkWith(during: () -> Unit) {
        val reachedPublish = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        afterSingleSlideCheck = {
            reachedPublish.complete(Unit)
            release.await()
        }
        coroutineScope {
            val check = async(Dispatchers.Default) { lintSlideNow(0, listOf("dark")) }
            withTimeout(10_000) { reachedPublish.await() }
            during()
            release.complete(Unit)
            check.await()
        }
        afterSingleSlideCheck = null
    }

    private fun DocumentDeckLintController.shows(issue: DocumentLintIssue) = issues.any { it.id == issue.id }

    private fun DocumentDeckLintController.hides(issue: DocumentLintIssue) = hiddenIssues.any { it.id == issue.id }

    @Test
    fun aHideDuringACheckStaysHiddenWhenTheCheckLands() = withInsight { (_, controller, insight) ->
        controller.checkWith {
            assertTrue(controller.hideInsight(insight) is InsightsIgnoreUpdateResult.Updated)
            assertFalse(controller.shows(insight), "Hide takes effect at once")
        }
        assertFalse(controller.shows(insight), "the check that read the sidecar before Hide does not bring it back")
        assertTrue(controller.hides(insight), "it stays in the hidden list")

        controller.lintSlideNow(0, listOf("dark"))
        assertFalse(controller.shows(insight), "the next check reads the new rule and keeps it hidden")
        assertTrue(controller.hides(insight))
    }

    @Test
    fun anUnhideDuringACheckStaysVisibleWhenTheCheckLands() = withInsight { (_, controller, insight) ->
        assertTrue(controller.hideInsight(insight) is InsightsIgnoreUpdateResult.Updated)
        controller.lintSlideNow(0, listOf("dark"))
        assertTrue(controller.hides(insight), "hidden before the check starts")

        controller.checkWith {
            assertTrue(controller.unhideInsight(insight))
            assertTrue(controller.shows(insight), "Unhide takes effect at once")
        }
        assertTrue(controller.shows(insight), "the check that read the sidecar before Unhide does not hide it again")
        assertFalse(controller.hides(insight))

        controller.lintSlideNow(0, listOf("dark"))
        assertTrue(controller.shows(insight), "the next check reads the new rules and keeps it visible")
    }

    @Test
    fun aRuleChangedOutsideStudioStillAppliesOnTheNextCheck() = withInsight { (dir, controller, insight) ->
        // With no Hide or Unhide in Studio meanwhile, the check's own sidecar read is what publishes.
        val other = InsightsIgnoreStore(dir.resolve("hide-during-check.insights-ignores.json"))
        val entry = InsightsIgnoreEntry(
            rule = insight.code,
            scope = defaultHideScope(insight),
            slideId = insight.slideId,
            nodeId = insight.nodeId,
        ).normalized()
        other.update { it.copy(ignores = it.ignores + entry) }
        controller.lintSlideNow(0, listOf("dark"))
        assertTrue(controller.hides(insight), "the sidecar edit made outside Studio applies: ${controller.hideRules}")
    }
}
