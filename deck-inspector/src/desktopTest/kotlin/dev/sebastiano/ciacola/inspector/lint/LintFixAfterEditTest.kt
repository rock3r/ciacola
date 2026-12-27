package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * While the checks are paused, the list keeps findings from before the last edits. Their fixes work on
 * the slide as it is now. A finding that an edit solved leaves the list when its fix is used, and a fix
 * that needs a new check is not offered until then.
 */
@OptIn(ExperimentalTestApi::class)
class LintFixAfterEditTest {

    private val solid = Fill.Solid("#111111")
    private val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))))

    private fun text(id: String, frame: FrameSpec, color: String = "#F5F5F5", value: String = "Label", size: Double = 24.0) = NodeSpec(
        id = id,
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain(value), size = size, color = color),
    )

    private val offSlide = text("off", FrameSpec(1800.0, 300.0, 400.0, 60.0))

    /** A controller that checked a slide with [nodes] on [steps] steps, and is paused since then. */
    private fun checkedAndPaused(
        vararg nodes: NodeSpec,
        steps: Int = 1,
        background: Fill = solid,
        sync: SyncState = SyncState.Saved,
    ): DocumentDeckLintController {
        val document = DeckDocument(
            id = "fix-after-edit",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
            slides = listOf(SlideSpec(id = "s", background = background, beats = List(steps) { BeatSpec() }, nodes = nodes.toList())),
        )
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded, initialSync = sync))
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        controller.pauseForPresenting()
        return controller
    }

    private fun DocumentDeckLintController.issue(code: String, nodeId: String = "off", beat: Int = 0) =
        allIssues.single { it.code == code && it.nodeId == nodeId && it.beatIndex == beat }

    private fun DocumentDeckLintController.node(id: String) = store.document.slides.single().nodes.single { it.id == id }

    private fun DocumentDeckLintController.editNode(id: String, change: (NodeSpec) -> NodeSpec) =
        store.edit("Edit") { DocumentThemeResolver.updateNodeInSlide(it, "s", id, change) }

    /** Uses the fix of [issue], which an edit already solved: the deck stays, without an undo step, and the row goes. */
    private fun DocumentDeckLintController.assertSolved(issue: DocumentLintIssue, fixId: String? = null) {
        val document = store.document
        val undoSteps = store.undoHistoryLabels()
        assertFalse(fixIssue(issue, fixId), "there is nothing to fix")
        assertEquals(document, store.document)
        assertEquals(undoSteps, store.undoHistoryLabels())
        assertTrue(allIssues.none { it.id == issue.id }, "the issue leaves the list")
    }

    /** Shows the Issues panel with the row of [issue] selected, so that its actions show. */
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

    private fun ComposeUiTest.resumeAndCheck(controller: DocumentDeckLintController) {
        runOnIdle { controller.resumeAfterPresenting(controller.ownScope) }
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        waitForIdle()
    }

    @Test
    fun `the fix of a second step does not move an element that the first fix already moved`() {
        checkedAndPaused(offSlide, steps = 2).use { controller ->
            val first = controller.issue("STAGE_OUT_OF_BOUNDS", beat = 0)
            val second = controller.issue("STAGE_OUT_OF_BOUNDS", beat = 1)
            assertTrue(controller.fixIssue(first))
            val fixed = controller.node("off")
            assertEquals(1491.0, fixed.frame?.x)
            controller.assertSolved(second)
            assertEquals(fixed, controller.node("off"))
        }
    }

    @Test
    fun `the fix of an element that was moved by hand starts from its new place`() {
        checkedAndPaused(offSlide).use { controller ->
            controller.editNode("off") { it.copy(frame = it.frame?.copy(x = 1700.0)) }
            assertTrue(controller.fixIssue(controller.issue("STAGE_OUT_OF_BOUNDS")))
            assertEquals(1491.0, controller.node("off").frame?.x)
        }
    }

    @Test
    fun `an edit during a check counts as an edit after it`() = runBlocking {
        checkedAndPaused(offSlide).use { controller ->
            controller.resumeAfterPresenting(controller.ownScope)
            controller.afterSingleSlideCheck = { controller.editNode("off") { it.copy(frame = it.frame?.copy(x = 1700.0)) } }
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            controller.afterSingleSlideCheck = null
            assertEquals(1700.0, controller.node("off").frame?.x)
            assertTrue(controller.fixIssue(controller.issue("STAGE_OUT_OF_BOUNDS")))
            assertEquals(1491.0, controller.node("off").frame?.x)
        }
    }

    @Test
    fun `text that got a readable color by hand keeps it`() {
        checkedAndPaused(text("dim", FrameSpec(200.0, 300.0, 400.0, 60.0), color = "#222222")).use { controller ->
            controller.editNode("dim") { it.copy(text = it.text?.copy(color = "#FFD54F")) }
            controller.assertSolved(controller.issue("LOW_CONTRAST", "dim"))
            assertEquals("#FFD54F", controller.node("dim").text?.color)
        }
    }

    @Test
    fun `a fix is not written to another step after a step was removed`() {
        val moves = Build.Change(beat = 2, set = buildJsonObject { putJsonObject("frame") { put("x", 1800.0) } })
        val node = offSlide.copy(frame = FrameSpec(200.0, 300.0, 400.0, 60.0), builds = listOf(moves))
        // The second edit has as many steps as the checked slide again.
        val edits = listOf<(DeckDocument) -> DeckDocument>(
            { DeckStructureEdits.deleteBeat(it, "s", 1, DeckSpecimenRegistry.Empty) },
            { DeckStructureEdits.insertBeat(DeckStructureEdits.deleteBeat(it, "s", 1, DeckSpecimenRegistry.Empty), "s", 2, DeckSpecimenRegistry.Empty) },
        )
        for (edit in edits) {
            checkedAndPaused(node, steps = 3).use { controller ->
                val issue = controller.issue("STAGE_OUT_OF_BOUNDS", beat = 2)
                controller.store.edit("Edit steps", edit)
                val edited = controller.store.document
                assertFalse(controller.fixIssue(issue))
                assertEquals(edited, controller.store.document)
            }
        }
    }

    @Test
    fun `the fixes of different elements work one after the other`() {
        // On a gradient, the check reads the colors from a picture of the slide.
        for (background in listOf(solid, gradient)) {
            val dim = text("dim", FrameSpec(200.0, 600.0, 400.0, 60.0), color = "#222222")
            val dark = text("dark", FrameSpec(200.0, 800.0, 400.0, 60.0), color = "#1A1A1A")
            checkedAndPaused(offSlide, dim, dark, background = background).use { controller ->
                assertTrue(controller.fixIssue(controller.issue("STAGE_OUT_OF_BOUNDS")))
                assertTrue(controller.fixIssue(controller.issue("LOW_CONTRAST", "dim")))
                assertTrue(controller.fixIssue(controller.issue("LOW_CONTRAST", "dark")))
                assertEquals(1491.0, controller.node("off").frame?.x)
                assertEquals("foreground", controller.node("dim").text?.color)
                assertEquals("foreground", controller.node("dark").text?.color)
            }
        }
    }

    @Test
    fun `text that fits its frame after an edit is not changed again`() {
        val heading = "A heading that runs well past the end of its second line, onto a third and a fourth"
        for (fixId in listOf(TextOverflowFixes.FIT_FRAME, TextOverflowFixes.SHRINK_TEXT)) {
            checkedAndPaused(text("tall", FrameSpec(100.0, 100.0, 700.0, 170.0), value = heading, size = 72.0)).use { controller ->
                controller.editNode("tall") { it.copy(frame = it.frame?.copy(h = 600.0)) }
                controller.assertSolved(controller.issue(DocumentTextOverflowLint.CODE, "tall"), fixId)
            }
        }
    }

    @Test
    fun `a read-only deck offers no fix`() = runComposeUiTest {
        val controller = checkedAndPaused(offSlide, sync = SyncState.ReadOnly("Read-only fixture"))
        val issue = controller.issue("STAGE_OUT_OF_BOUNDS")
        showPanel(controller, issue)
        onNodeWithTag("ciacola-doc-lint-show-${issue.id}", useUnmergedTree = true).assertExists()
        fixButton(issue).assertDoesNotExist()
        controller.close()
    }

    @Test
    fun `a row does not measure after an edit and goes when its fix finds nothing to do`() = runComposeUiTest {
        val controller = checkedAndPaused(offSlide)
        val issue = controller.issue("STAGE_OUT_OF_BOUNDS")
        showPanel(controller, issue)

        runOnIdle { controller.editNode("off") { it.copy(frame = it.frame?.copy(x = 1000.0)) } }
        waitForIdle()
        // Only a new layout tells that the element is on the slide now, and a row does not make one.
        fixButton(issue).assertExists()

        fixButton(issue).performClick()
        waitForIdle()
        assertEquals(1000.0, controller.node("off").frame?.x)
        row(issue).assertDoesNotExist()
        controller.close()
    }

    @Test
    fun `a contrast fix that needs a new picture of the slide is not offered again before the next check`() = runComposeUiTest {
        // On a gradient, the check reads the colors from a picture. Another text then moves under this one.
        val other = text("other", FrameSpec(200.0, 800.0, 400.0, 60.0), color = "#141414")
        val dim = text("dim", FrameSpec(200.0, 300.0, 400.0, 60.0), color = "#222222")
        val controller = checkedAndPaused(other, dim, background = gradient)
        val issue = controller.issue("LOW_CONTRAST", "dim")
        showPanel(controller, issue)
        runOnIdle { controller.editNode("other") { it.copy(frame = it.frame?.copy(y = 300.0)) } }
        waitForIdle()

        val edited = controller.store.document
        fixButton(issue).performClick()
        waitForIdle()
        assertEquals(edited, controller.store.document)
        row(issue).assertExists()
        fixButton(issue).assertDoesNotExist()

        resumeAndCheck(controller)
        fixButton(issue).assertExists()
        controller.close()
    }

    @Test
    fun `a row has no Fix button when its step was replaced and gets it back with the next check`() = runComposeUiTest {
        val controller = checkedAndPaused(offSlide, steps = 2)
        val issue = controller.issue("STAGE_OUT_OF_BOUNDS", beat = 1)
        showPanel(controller, issue)
        fixButton(issue).assertExists()

        // The checked step is replaced by a new one, and the element is still outside the slide on it. The new step
        // has notes: a deck that is equal to the one before is no edit, and its fix would still be right.
        runOnIdle {
            controller.store.edit("Edit steps") { document ->
                val without = DeckStructureEdits.deleteBeat(document, "s", 1, DeckSpecimenRegistry.Empty)
                val replaced = DeckStructureEdits.insertBeat(without, "s", 1, DeckSpecimenRegistry.Empty)
                replaced.copy(slides = replaced.slides.map { it.copy(beats = listOf(it.beats[0], BeatSpec(notes = "New"))) })
            }
        }
        waitForIdle()
        row(issue).assertExists()
        fixButton(issue).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-lint-paused-banner", useUnmergedTree = true).assertExists()

        resumeAndCheck(controller)
        fixButton(issue).assertExists()
        controller.close()
    }
}
