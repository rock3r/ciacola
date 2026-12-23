package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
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
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** With no issues the Issues panel shows no severity filter, not four zero counts (#517). */
@OptIn(ExperimentalTestApi::class)
class IssuesFilterWithoutIssuesTest {

    private val filterTags = LintSeverityFilter.entries.map { "ciacola-doc-lint-filter-${it.name.lowercase()}" }

    private fun deck(withProblem: Boolean) = DeckDocument(
        id = "issues-filter",
        title = "Issues filter",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Welcome",
                background = Fill.Solid("#111827"),
                nodes = if (withProblem) {
                    listOf(
                        NodeSpec(
                            id = "dim",
                            frame = FrameSpec(x = 200.0, y = 400.0, w = 500.0, h = 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Barely visible"), color = "#111827", size = 40.0),
                        ),
                    )
                } else {
                    emptyList()
                },
            ),
        ),
    )

    @Test
    fun `the severity filter appears only once there are issues`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(withProblem = false), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 320.dp)) {
                    DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                }
            }
        }
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        waitForIdle()
        assertTrue(controller.issues.isEmpty(), "The clean slide has no issues: ${controller.issues.map { it.code }}")
        for (tag in filterTags) onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
        // The check buttons stay where they are.
        onNodeWithTag("ciacola-doc-lint-audit-all", useUnmergedTree = true).assertIsDisplayed()

        runOnIdle { store.edit("Add a dim text") { deck(withProblem = true) } }
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        waitForIdle()
        assertTrue(controller.issues.isNotEmpty())
        for (tag in filterTags) onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
    }

    /** The filter is gone when every finding is hidden, so the choice it had must not keep them out of reach. */
    @OptIn(ExperimentalPathApi::class)
    @Test
    fun `a hidden insight shows again when the last visible issue is fixed under another filter`() = runComposeUiTest {
        val dir = Files.createTempDirectory("issues-hidden-filter-")
        val store = DeckDocumentStore(deck(withProblem = true), initialLoad = DeckLoadState.Loaded)
        val ignoreStore = InsightsIgnoreStore(dir.resolve("issues-filter.insights-ignores.json"))
        val controller = DocumentDeckLintController(store = store, deckDir = dir, ignoreStore = ignoreStore)
        try {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1_100.dp, 320.dp)) {
                        DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                    }
                }
            }
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            val insight = DocumentLintIssue(
                id = "playback:s1",
                code = PlaybackInsightRules.FRAME_BUDGET_DROP,
                severity = LintSeverity.Insight,
                source = DocumentLintSource.PlaybackPerformance,
                slideIndex = 0,
                slideId = "s1",
                title = "Slow playback",
                detail = "The slide dropped frames.",
            )
            runOnIdle {
                controller.mergePlaybackPerformanceInsights(listOf(insight))
                assertTrue(controller.hideInsight(insight) is InsightsIgnoreUpdateResult.Updated)
                controller.severityFilter = LintSeverityFilter.ErrorsOnly
                store.edit("Remove the dim text") { deck(withProblem = false) }
            }
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            waitForIdle()
            assertTrue(controller.issues.isEmpty(), "only the hidden insight is left: ${controller.issues.map { it.code }}")
            assertEquals(listOf(insight.id), controller.hiddenIssues.map { it.id })
            for (tag in filterTags) onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()

            onNodeWithTag("ciacola-doc-lint-show-hidden", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-lint-issue-${insight.id}", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            controller.close()
            dir.deleteRecursively()
        }
    }

    /** The severity filter is a Jewel segmented control (#152): one stop, arrows pick, the choice reads as selected. */
    @Test
    fun `the severity filter moves with the arrow keys`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(withProblem = true), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(1_100.dp, 320.dp)) {
                    DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                }
            }
        }
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        waitForIdle()
        val group = onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and hasAnyDescendant(hasTestTag(filterTags.first())),
            useUnmergedTree = true,
        )
        fun segment(filter: LintSeverityFilter) = onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and
                hasAnyDescendant(hasTestTag("ciacola-doc-lint-filter-${filter.name.lowercase()}")),
            useUnmergedTree = true,
        )
        segment(LintSeverityFilter.All).assertIsSelected()
        group.requestFocus()
        waitForIdle()
        group.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(LintSeverityFilter.ErrorsOnly, controller.severityFilter)
        segment(LintSeverityFilter.ErrorsOnly).assertIsSelected()
        segment(LintSeverityFilter.All).assertIsNotSelected()
        group.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals(LintSeverityFilter.All, controller.severityFilter)
    }

    /** Saves the empty Issues panel when `CIACOLA_SHOTS_DIR` is set (#517 evidence). */
    @Test
    fun `save issues panel without issues screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(true, false)) runComposeUiTest {
            val store = DeckDocumentStore(deck(withProblem = false), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentDeckLintController(store)
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_000.dp, 220.dp)) {
                        DocumentDeckLintPanel(controller = controller, autoAuditCurrentSlide = false)
                    }
                }
            }
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            waitForIdle()
            val theme = if (dark) "dark" else "light"
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "issues-no-issues-$theme-$suffix.png"))
        }
    }
}
