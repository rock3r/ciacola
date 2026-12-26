package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The contrast fix is offered only when the foreground colour makes the text readable. */
@OptIn(ExperimentalTestApi::class)
class ContrastFixHelpsTest {

    private val dark = Fill.Solid("#111111")
    private val white = Fill.Solid("#FFFFFF")

    private fun label(color: String?, vararg runs: TextRun) = NodeSpec(
        id = "label",
        frame = FrameSpec(x = 200.0, y = 300.0, w = 1200.0, h = 100.0),
        text = TextPayload(
            value = if (runs.isEmpty()) RichTextValue.Plain("Fast and quiet") else RichTextValue.Runs(runs.toList()),
            color = color,
            size = 60.0,
        ),
    )

    /** [text] on a card in [color]. */
    private fun card(color: String, text: NodeSpec) = NodeSpec(
        id = "card",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 1600.0, h = 700.0),
        stack = ContainerPayload(children = listOf(text), surface = SurfaceSpec(fill = Fill.Solid(color))),
    )

    private fun deck(background: Fill?, node: NodeSpec, preset: String = "stageDark", steps: Int = 1, palette: SlidePaletteSpec? = null) = DeckDocument(
        id = "contrast-fix-helps",
        defaultTheme = "main",
        themes = mapOf("main" to DeckThemeSpec(preset = preset)),
        palettes = if (palette == null) emptyMap() else mapOf("own" to palette),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = background,
                palette = if (palette == null) null else "own",
                beats = List(steps) { BeatSpec() },
                nodes = listOf(node),
            ),
        ),
    )

    /** A controller that checked [document], and is paused since then. */
    private fun checkedAndPaused(document: DeckDocument): DocumentDeckLintController {
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("main")) }
        controller.pauseForPresenting()
        return controller
    }

    private fun DocumentDeckLintController.contrastIssue() = allIssues.singleOrNull { it.code == "LOW_CONTRAST" }

    private fun DocumentDeckLintController.runColors(): List<String?> {
        val label = assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, "label"))
        return (label.text?.value as RichTextValue.Runs).runs.map { it.color }
    }

    private fun contrastIssueOf(document: DeckDocument): DocumentLintIssue? = runBlocking {
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues.singleOrNull { it.code == "LOW_CONTRAST" } }
    }

    private fun assertNoFix(document: DeckDocument) {
        checkedAndPaused(document).use { controller ->
            val issue = assertNotNull(controller.contrastIssue(), "the text is hard to read")
            assertNull(lintFixPatch(issue, document), "the foreground colour does not help")
            assertFalse(controller.fixIssue(issue))
            assertEquals(document, controller.store.document)
            assertTrue(controller.allIssues.any { it.id == issue.id }, "the text is still hard to read")
        }
    }

    private fun assertFixHelps(document: DeckDocument) {
        checkedAndPaused(document).use { controller ->
            assertTrue(controller.fixIssue(assertNotNull(controller.contrastIssue(), "the text is hard to read")))
            assertNull(controller.contrastIssue(), "the issue leaves the list")
            assertNull(contrastIssueOf(controller.store.document), "a new check finds nothing")
        }
    }

    private fun ComposeUiTest.showPanel(controller: DocumentDeckLintController, issue: DocumentLintIssue) {
        controller.selectedIssueId = issue.id
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1100.dp, 320.dp)) {
                    DocumentDeckLintPanel(controller = controller, currentSlideIndex = 0, autoAuditCurrentSlide = false)
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.row(issue: DocumentLintIssue) = onNodeWithTag("ciacola-doc-lint-issue-${issue.id}", useUnmergedTree = true)

    private fun ComposeUiTest.fixButton(issue: DocumentLintIssue) = onNodeWithTag("ciacola-doc-lint-fix-${issue.id}", useUnmergedTree = true)

    @Test
    fun `a white slide of a dark theme has no fix`() = assertNoFix(deck(white, label("#999999")))

    @Test
    fun `a white gradient has no fix`() = assertNoFix(
        deck(Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#FFFFFF"), GradientStop(1.0, "#FAFAFA")))), label("#AAAAAA")),
    )

    @Test
    fun `a white card on a dark slide has no fix`() = assertNoFix(deck(dark, card("#FFFFFF", label("#999999"))))

    @Test
    fun `a dark card in a light theme has no fix`() = assertNoFix(deck(null, card("#0B0D12", label("#333333")), preset = "keynoteLight"))

    @Test
    fun `a word on a light highlight has no fix`() =
        assertNoFix(deck(dark, label("#FFD54F", TextRun("Fast "), TextRun("and quiet", color = "#DDDDDD", background = "#FFFFFF"))))

    @Test
    fun `the row of a text that the fix cannot help has no Fix button`() = runComposeUiTest {
        checkedAndPaused(deck(white, label("#999999"))).use { controller ->
            val issue = assertNotNull(controller.contrastIssue())
            showPanel(controller, issue)
            row(issue).assertExists()
            fixButton(issue).assertDoesNotExist()
        }
    }

    @Test
    fun `only the word that gets readable changes and the issue stays for the other one`() = runComposeUiTest {
        val text = label("#FFD54F", TextRun("Fast "), TextRun("and ", color = "#1A1A1A"), TextRun("quiet", color = "#DDDDDD", background = "#FFFFFF"))
        checkedAndPaused(deck(dark, text)).use { controller ->
            val issue = assertNotNull(controller.contrastIssue())
            showPanel(controller, issue)
            fixButton(issue).assertExists()
            runOnIdle { assertTrue(controller.fixIssue(issue)) }
            waitForIdle()
            assertEquals(listOf(null, "foreground", "#DDDDDD"), controller.runColors())
            row(issue).assertExists()
            fixButton(issue).assertDoesNotExist()
            assertNotNull(contrastIssueOf(controller.store.document), "a new check still finds the other word")
        }
    }

    /** The left half in dark gray and the right half in white. */
    private val halfDark = Fill.Gradient(
        GradientSpec(
            angle = 90.0,
            stops = listOf(GradientStop(0.0, "#606060"), GradientStop(0.5, "#606060"), GradientStop(0.5, "#FFFFFF"), GradientStop(1.0, "#FFFFFF")),
        ),
    )

    /** Two words in [color]: one near the left edge of the slide, and one in its right half. */
    private fun wideLabel(color: String): NodeSpec =
        label(color, TextRun("Fast" + "\u2003".repeat(18)), TextRun("quiet")).copy(frame = FrameSpec(x = 100.0, y = 300.0, w = 1720.0, h = 100.0))

    @Test
    fun `the fix helps the word over the dark part when the other one stays hard to read`() {
        checkedAndPaused(deck(halfDark, wideLabel("#999999"))).use { controller ->
            val issue = assertNotNull(controller.contrastIssue())
            assertEquals(setOf(0, 1), issue.unreadableRuns)
            assertEquals(setOf(0), issue.runsFixedByForeground)
            assertTrue(controller.fixIssue(issue))
            assertEquals(listOf("foreground", null), controller.runColors())
            assertNotNull(controller.contrastIssue(), "the other word is still hard to read")
        }
    }

    @Test
    fun `the fix leaves the word alone that is easy to read over its own part`() {
        checkedAndPaused(deck(halfDark, wideLabel("#808080"))).use { controller ->
            val issue = assertNotNull(controller.contrastIssue())
            assertEquals(setOf(0), issue.unreadableRuns)
            assertTrue(controller.fixIssue(issue))
            assertEquals(listOf("foreground", null), controller.runColors())
            assertNull(controller.contrastIssue(), "the issue leaves the list")
            assertNull(contrastIssueOf(controller.store.document), "a new check finds nothing")
        }
    }

    @Test
    fun `the fix still helps on a dark slide`() = assertFixHelps(deck(dark, label("#1A1A1A")))

    @Test
    fun `the fix still helps on a dark gradient`() = assertFixHelps(
        deck(Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818")))), label("#1A1A1A")),
    )

    @Test
    fun `the fix uses the ink of the slide palette`() =
        assertFixHelps(deck(white, label("#CCCCCC"), palette = SlidePaletteSpec(canvas = "#FFFFFF", ink = "#101010")))

    @Test
    fun `the fix still helps on a later step`() {
        val turnsDark = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("color", "#1A1A1A") } })
        assertFixHelps(deck(dark, label("#F5F5F5").copy(builds = listOf(turnsDark)), steps = 2))
    }
}
