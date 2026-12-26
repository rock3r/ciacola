package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * A click on an issue of a slide that cannot be on the stage does nothing: the element ids of that slide
 * can also be on the slide that shows. All slides of this deck have a `title`, and the title of `second`
 * is hard to read.
 */
@OptIn(ExperimentalTestApi::class)
class SkippedSlideIssueClickTest {

    private fun text(id: String, color: String, y: Double = 100.0) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1000.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Label"), size = 60.0, color = color),
    )

    private fun slide(id: String, vararg nodes: NodeSpec) =
        SlideSpec(id = id, background = Fill.Solid("#101218"), beats = listOf(BeatSpec()), nodes = nodes.toList())

    private val deck = DeckDocument(
        id = "skipped-slide-issue",
        title = "Skipped slide issue",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            slide("first", text("title", "#F5F5F5"), text("other", "#F5F5F5", y = 400.0)),
            slide("second", text("title", "#1A1A1A")),
            slide("third", text("title", "#F5F5F5")),
        ),
    )

    private fun DeckDocument.skipping(slideId: String) =
        copy(slides = slides.map { if (it.id == slideId) it.copy(skipped = true) else it })

    private class Studio(val workspace: StudioWorkspaceController, val lint: DocumentDeckLintController, val animatic: Animatic) {
        val state get() = listOf(workspace.mode, workspace.activeTab, workspace.elementController.selectedNodeId, animatic.targetIndex)
    }

    private fun DocumentDeckLintController.issue(code: String): DocumentLintIssue = allIssues.single { it.code == code }

    /** Checks [document], makes [edit], and shows the Issues panel with the findings of that check. */
    private fun ComposeUiTest.showIssues(document: DeckDocument, docked: Boolean, edit: (DeckDocument) -> DeckDocument = { it }): Studio {
        val store: DeckDocumentStore = createLoadedTestDeckStore(document)
        val lint = DocumentDeckLintController(store)
        runBlocking { lint.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join() }
        lint.pauseForPresenting() // No new check: the list keeps the findings from before the edit.
        val edited = edit(document)
        if (edited != document) store.edit("Edit") { edited }
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = lint,
        )
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(edited), config = DocumentRenderConfig())
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            val scope = rememberCoroutineScope()
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1100.dp, 400.dp)) {
                    if (docked) {
                        StudioBottomIssuesDockBody(workspace, animatic, scope)
                    } else {
                        StudioIssuesDock(workspace, animatic, scope)
                    }
                }
            }
        }
        waitForIdle()
        return Studio(workspace, lint, animatic)
    }

    private fun ComposeUiTest.click(issue: DocumentLintIssue) {
        onNodeWithTag("ciacola-doc-lint-issue-${issue.id}", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /** Reviews the first slide with its element `other` selected, clicks the issue, and expects no change. */
    private fun ComposeUiTest.assertClickDoesNothing(studio: Studio, code: String) {
        runOnIdle {
            studio.workspace.switchMode(StudioMode.Review)
            studio.workspace.activeTab = StudioInspectorTab.Animate
            studio.workspace.elementController.selectNode("other")
        }
        waitForIdle()
        val before = studio.state
        assertEquals(listOf(StudioMode.Review, StudioInspectorTab.Animate, "other", Storyboard.Index(0, 0)), before)
        click(studio.lint.issue(code))
        assertEquals(before, studio.state)
        studio.lint.close()
    }

    @Test
    fun `an issue of a slide that was skipped after the check selects nothing`() = runComposeUiTest {
        assertClickDoesNothing(showIssues(deck, docked = true) { it.skipping("second") }, "LOW_CONTRAST")
    }

    @Test
    fun `the Issues panel without a timeline does the same`() = runComposeUiTest {
        assertClickDoesNothing(showIssues(deck, docked = false) { it.skipping("second") }, "LOW_CONTRAST")
    }

    @Test
    fun `an issue of a deleted slide selects nothing`() = runComposeUiTest {
        val studio = showIssues(deck, docked = true) { deck -> deck.copy(slides = deck.slides.filterNot { it.id == "second" }) }
        assertClickDoesNothing(studio, "LOW_CONTRAST")
    }

    @Test
    fun `an issue that a check finds on a skipped slide keeps the selection and the mode`() = runComposeUiTest {
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "title", to = "gone"))
        val document = deck.copy(slides = deck.slides.map { if (it.id == "second") it.copy(nodes = it.nodes + link) else it }).skipping("second")
        assertClickDoesNothing(showIssues(document, docked = true), "DANGLING_CONNECTOR_TO")
    }

    @Test
    fun `an issue of a slide after a skipped one still opens its slide and element`() = runComposeUiTest {
        val studio = showIssues(deck.skipping("first"), docked = true)
        runOnIdle {
            studio.workspace.switchMode(StudioMode.Review)
            studio.workspace.activeTab = StudioInspectorTab.Animate
        }
        click(studio.lint.issue("LOW_CONTRAST"))
        assertEquals(listOf(StudioMode.Edit, StudioInspectorTab.Design, "title", Storyboard.Index(0, 0)), studio.state)
        studio.lint.close()
    }

    @Test
    fun `an issue of another slide still goes to that slide`() = runComposeUiTest {
        val studio = showIssues(deck, docked = true)
        click(studio.lint.issue("LOW_CONTRAST"))
        assertEquals(listOf(StudioMode.Edit, StudioInspectorTab.Design, "title", Storyboard.Index(1, 0)), studio.state)
        studio.lint.close()
    }
}
