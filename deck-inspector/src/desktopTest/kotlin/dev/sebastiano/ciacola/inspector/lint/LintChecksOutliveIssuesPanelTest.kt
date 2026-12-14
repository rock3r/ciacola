package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The checks that the Issues panel starts run in the lint controller's own scope (#238). They keep
 * running when the panel leaves composition, and closing the controller cancels them.
 */
@OptIn(ExperimentalTestApi::class)
class LintChecksOutliveIssuesPanelTest {

    private fun deck(): DeckDocument = DeckDocument(
        id = "outlive-panel-deck",
        title = "Outlive Panel Deck",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"),
            ),
        ),
        slides = List(3) { idx ->
            SlideSpec(
                id = "s${idx + 1}",
                title = "Slide ${idx + 1}",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "s${idx + 1}:body",
                        frame = FrameSpec(x = 120.0, y = 160.0, w = 720.0, h = 90.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("Line on slide ${idx + 1}"),
                            color = "#182030",
                            size = 40.0,
                        ),
                    ),
                ),
            )
        },
    )

    @Test
    fun aSlideCheckKeepsRunningAfterThePanelLeavesComposition() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, ownerContext = Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = {
            started.complete(Unit)
            gate.await()
        }
        var shown by mutableStateOf(true)
        try {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 320.dp)) {
                        if (shown) {
                            DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                        }
                    }
                }
            }
            onNodeWithTag("ciacola-doc-lint-audit-slide", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 5_000) { started.isCompleted }

            // The panel leaves composition while the check is still running.
            shown = false
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-panel", useUnmergedTree = true).assertDoesNotExist()

            gate.complete(Unit)
            waitUntil(timeoutMillis = 10_000) { controller.auditScope == LintAuditScope.Slide }
            assertEquals(0, controller.lastAuditedSlideIndex)
            assertTrue(controller.allIssues.any { it.slideId == "s1" }, "the check publishes: ${controller.allIssues}")
        } finally {
            gate.complete(Unit)
            controller.close()
        }
    }

    @Test
    fun closingTheControllerCancelsItsSlideCheck() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, ownerContext = Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = {
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val job = controller.checkSlide(slideIndex = 0, themeNames = listOf("dark"))
        withTimeout(5_000) { started.await() }

        controller.close()
        withTimeout(5_000) { job.join() }

        assertTrue(job.isCancelled, "close() cancels the check")
        assertEquals(LintAuditScope.None, controller.auditScope)
    }

    @Test
    fun closingTheControllerCancelsItsDeckCheck() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        // The deck check is dispatched to this test's own thread, so it cannot start before close().
        val controller = DocumentDeckLintController(store, ownerContext = coroutineContext.minusKey(Job))
        val job = controller.checkDeck(themeNames = listOf("dark"))
        assertTrue(controller.isAuditing)

        controller.close()
        withTimeout(5_000) { job.join() }

        assertTrue(job.isCancelled, "close() cancels the deck check")
        assertEquals(LintAuditScope.None, controller.auditScope)
        assertTrue(!controller.isAuditing)
    }
}
