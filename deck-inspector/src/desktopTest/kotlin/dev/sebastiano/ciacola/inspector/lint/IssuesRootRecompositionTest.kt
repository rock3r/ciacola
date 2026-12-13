package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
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
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The Issues panel root reads only what it shows, so an edit that leaves the listed issues and their
 * sentences equal does not recompose it (#229), and each row gets its sentence ready-made (#235).
 */
@OptIn(ExperimentalTestApi::class)
class IssuesRootRecompositionTest {

    private val rootCompositions = AtomicInteger()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun doc(): DeckDocument = DeckDocument(
        id = "issues-root",
        title = "Issues root",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(id = "intro", title = "Welcome", background = Fill.Solid("#111827")),
            SlideSpec(
                id = "s2",
                title = "Contrast trouble",
                background = Fill.Solid("#111827"),
                nodes = listOf(
                    NodeSpec(
                        id = "dim",
                        frame = FrameSpec(x = 200.0, y = 400.0, w = 500.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Barely visible"), color = "#111827", size = 40.0),
                    ),
                    NodeSpec(
                        id = "edge",
                        frame = FrameSpec(x = 1800.0, y = 900.0, w = 400.0, h = 300.0),
                        text = TextPayload(value = RichTextValue.Plain("Off the edge"), size = 40.0),
                    ),
                ),
            ),
            SlideSpec(
                id = "s3",
                title = "Elsewhere",
                nodes = listOf(
                    NodeSpec(
                        id = "other",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 600.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Another slide"), size = 48.0),
                    ),
                ),
            ),
        ),
    )

    private fun DeckDocument.withNode(id: String, change: (NodeSpec) -> NodeSpec): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) change(n) else n }) },
    )

    /** Runs [edit] [times] times, idling after each, and returns how often the Issues root composed meanwhile. */
    private fun ComposeUiTest.rootCompositionsDuring(times: Int, edit: (Int) -> Unit): Int {
        waitForIdle()
        val start = rootCompositions.get()
        repeat(times) { i ->
            runOnIdle { edit(i) }
            waitForIdle()
        }
        return rootCompositions.get() - start
    }

    @Test
    fun `an edit that leaves the listed issues equal does not recompose the Issues root`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        runBlocking { controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark")) }
        assertTrue(controller.issues.isNotEmpty(), "the fixture has issues to list")
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.IssuesPanelRoot) rootCompositions.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1100.dp, 600.dp)) {
                    DocumentDeckLintPanel(controller = controller, currentSlideIndex = 1, autoAuditCurrentSlide = false)
                }
            }
        }

        // A node on another slide, each edit then saved as autosave does: no listed issue changes.
        val otherSlide = rootCompositionsDuring(EDITS) { i ->
            store.edit("Opacity of other") { d -> d.withNode("other") { it.copy(opacity = 0.9 - i * 0.05) } }
            store.markSaved(store.revision)
        }
        // A node on the listed slide whose change leaves every sentence equal.
        val sameSlide = rootCompositionsDuring(EDITS) { i ->
            store.edit("Opacity of edge") { d -> d.withNode("edge") { it.copy(opacity = 0.9 - i * 0.05) } }
        }
        // Picking issues: only the rows show the selection.
        val issueIds = controller.issues.map { it.id }
        val selection = rootCompositionsDuring(EDITS) { i -> controller.selectedIssueId = issueIds[i % issueIds.size] }
        // The text a sentence quotes: the root shows the new sentence.
        val renamed = rootCompositionsDuring(1) {
            store.edit("Text of dim") { d ->
                d.withNode("dim") { it.copy(text = it.text?.copy(value = RichTextValue.Plain("Now renamed"))) }
            }
        }

        println("#229 Issues root recompositions over $EDITS changes each:")
        println("  edit a node on another slide and save: $otherSlide")
        println("  edit a node on the listed slide:       $sameSlide")
        println("  select an issue:                       $selection")
        println("  rename a quoted node (1 edit):         $renamed")

        assertEquals(0, otherSlide, "Issues root, a node on another slide edited")
        assertEquals(0, sameSlide, "Issues root, a node edited without changing any sentence")
        assertEquals(0, selection, "Issues root, an issue selected")
        assertEquals(1, renamed, "the Issues root still shows a changed sentence")
        onNodeWithText("“Now renamed” is hard to read", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a host that recomposes on every edit does not recompose the Issues root`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        runBlocking { controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark")) }
        val hostCompositions = AtomicInteger()
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.IssuesPanelRoot) rootCompositions.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                // Like the Studio dock host, which reads the document to find the current slide.
                store.revision
                hostCompositions.incrementAndGet()
                val scope = rememberCoroutineScope()
                Box(Modifier.size(1100.dp, 600.dp)) {
                    DocumentDeckLintPanel(
                        controller = controller,
                        currentSlideIndex = 1,
                        autoAuditCurrentSlide = false,
                    )
                }
            }
        }
        val hostStart = run { waitForIdle(); hostCompositions.get() }
        val root = rootCompositionsDuring(EDITS) { i ->
            store.edit("Opacity of other") { d -> d.withNode("other") { it.copy(opacity = 0.9 - i * 0.05) } }
        }
        println("#229 host recompositions ${hostCompositions.get() - hostStart}, Issues root recompositions $root")
        assertTrue(hostCompositions.get() - hostStart >= EDITS, "the host recomposes on every edit")
        assertEquals(0, root, "the Issues root skips when its host recomposes with equal arguments")
    }

    @Test
    fun `row models carry the sentence, fix and hidden state`() {
        val d = doc()
        val contrast = DocumentLintIssue(
            id = "i1", code = "LOW_CONTRAST", severity = LintSeverity.Error, source = DocumentLintSource.StaticContrast,
            slideIndex = 1, slideId = "s2", nodeId = "dim", themeName = "dark",
            title = "Low text contrast (1.00:1)", detail = "[dark] 'dim' contrast 1.00:1 < WCAG 4.5:1 (static).",
        )
        val insight = contrast.copy(id = "i2", code = "SOMETHING", severity = LintSeverity.Insight, nodeId = null, detail = "a remark")
        val groups = lintGroupModels(listOf(contrast, insight), d) { it.id == "i2" }
        val rows = groups.single().rows
        assertEquals(listOf("i1", "i2"), rows.map { it.issue.id })
        assertEquals(plainLintSentence(contrast, d), rows[0].sentence)
        assertEquals(lintFixDescription(contrast), rows[0].fixDescription)
        assertEquals(listOf(false, true), rows.map { it.hidden })
        assertEquals(null, rows[1].fixDescription)
    }

    private companion object {
        const val EDITS = 5
    }
}
