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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The checks that the Linter window starts through its Insights callbacks run in the lint
 * controller's own scope (#238). They keep running when the window leaves composition, and closing
 * the controller cancels them.
 */
@OptIn(ExperimentalTestApi::class)
class LintWindowChecksScopeTest {

    private fun deck(): DeckDocument = DeckDocument(
        id = "lint-window-scope-deck",
        title = "Lint Window Scope Deck",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"),
            ),
        ),
        slides = List(2) { idx ->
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

    /** A window whose slide check runs like Insights does: in the scope the window passes. */
    private fun windowFor(controller: DocumentDeckLintController, onJob: (Job) -> Unit) = DocumentDeckLintWindow(
        controller = controller,
        onExternalCheckSlide = { scope, slideIndex ->
            onJob(scope.launch { controller.lintSlideNow(slideIndex = slideIndex, themeNames = listOf("dark")) })
        },
    )

    @Test
    fun aSlideCheckFromTheWindowKeepsRunningAfterTheWindowLeavesComposition() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, ownerContext = Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = {
            started.complete(Unit)
            gate.await()
        }
        var job: Job? = null
        val window = windowFor(controller) { job = it }
        var shown by mutableStateOf(true)
        try {
            setContent {
                Box(Modifier.size(960.dp, 480.dp)) {
                    if (shown) window.Content()
                }
            }
            onNodeWithTag("ciacola-doc-lint-audit-slide", useUnmergedTree = true).performClick()
            waitUntil(timeoutMillis = 5_000) { started.isCompleted }

            // The window's content leaves composition while the check is still running.
            shown = false
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-panel", useUnmergedTree = true).assertDoesNotExist()

            gate.complete(Unit)
            waitUntil(timeoutMillis = 10_000) { controller.auditScope == LintAuditScope.Slide }
            val finished = assertNotNull(job)
            assertTrue(!finished.isCancelled, "leaving composition does not cancel the check")
            assertEquals(0, controller.lastAuditedSlideIndex)
            assertTrue(controller.allIssues.any { it.slideId == "s1" }, "the check publishes: ${controller.allIssues}")
        } finally {
            gate.complete(Unit)
            controller.close()
        }
    }

    @Test
    fun closingTheControllerCancelsASlideCheckFromTheWindow() {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, ownerContext = Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = {
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        var job: Job? = null
        val window = windowFor(controller) { job = it }
        try {
            runComposeUiTest {
                setContent { Box(Modifier.size(960.dp, 480.dp)) { window.Content() } }
                onNodeWithTag("ciacola-doc-lint-audit-slide", useUnmergedTree = true).performClick()
                waitUntil(timeoutMillis = 5_000) { started.isCompleted }
            }
            val running = assertNotNull(job)
            assertTrue(running.isActive, "the check outlives the window's composition")

            controller.close()
            runBlocking { withTimeout(5_000) { running.join() } }

            assertTrue(running.isCancelled, "close() cancels the check")
            assertEquals(LintAuditScope.None, controller.auditScope)
        } finally {
            controller.close()
        }
    }
}
