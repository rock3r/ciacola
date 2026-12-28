package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.ExportCoordinator
import dev.bnorm.storyboard.easel.export.ExportStatus
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A finished export says so and offers to show its file. The exports here are real ones, only without the save dialog. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class ExportFinishedNoticeTest {
    private val dir: Path = Files.createTempDirectory("ciacola-export-notice-")
    private val workspace = run {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }
    private val coordinator = ExportCoordinator().apply { observer = StudioExportObserver(workspace) }

    @AfterTest
    fun cleanUp() = dir.deleteRecursively()

    /** Exports one slide to [target], or closes the save dialog when it is `null`. */
    private fun export(target: Path?) {
        val resolved = DeckAgentCli.resolveAndDecodeDeck("foundation", null)
        val document = assertIs<DeckDecodeResult.Success>(resolved.decodeResult).document
        val storyboard = DeckAgentCli.buildHeadlessStoryboard(
            entry = resolved.entry,
            source = resolved.source,
            document = document,
            themeName = DocumentThemeResolver.resolveActiveThemeName(document),
            forVideo = false,
            decksDir = resolved.decksDir,
        )
        runBlocking { StoryboardImageExporter(coordinator) { target }.export(storyboard, Storyboard.Index(0, 0)) }
    }

    @Test
    fun `a finished export names its file until the author closes the message`() {
        val target = dir.resolve("My slide.png")
        export(target)
        assertTrue(Files.isRegularFile(target))
        val notice = assertNotNull(workspace.notice, "nothing says that the export is ready")
        assertEquals(StudioNotice(notice.seq, "Exported “My slide.png”.", StudioNotice.Kind.Success, target), notice)

        // The message is not about an edit, so later edits do not make it stale.
        workspace.duplicateSlide()
        workspace.undo()
        assertEquals(notice, workspace.notice)
        workspace.dismissNotice(notice.seq)
        assertNull(workspace.notice)
    }

    @Test
    fun `an export that writes no file shows no message`() {
        export(null)
        assertNull(coordinator.status)
        assertNull(workspace.notice)
        export(dir.resolve("no such folder").resolve("slide.png"))
        assertIs<ExportStatus.Failed>(coordinator.status)
        assertNull(workspace.notice)
    }

    @Test
    fun `a new export removes the message of the last one, but no other message`() {
        export(dir.resolve("slide.png"))
        assertNotNull(workspace.notice)
        export(dir.resolve("no such folder").resolve("slide.png"))
        assertNull(workspace.notice, "the older message stays beside the failure")

        workspace.showNotice("Could not open “talk”.", StudioNotice.Kind.Error)
        export(dir.resolve("no such folder").resolve("slide.png"))
        assertEquals("Could not open “talk”.", workspace.notice?.message)
    }

    @Test
    fun `the link shows the file of the current message`() = runComposeUiTest {
        val shown = CopyOnWriteArrayList<Path>()
        val first = dir.resolve("first.pdf")
        val second = dir.resolve("a very long name ".repeat(12) + ".mp4")
        workspace.showExported(first)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(700.dp, 100.dp)) {
                    StudioNoticeBanner(workspace.notice, onDismiss = workspace::dismissNotice, onShowFile = shown::add)
                }
            }
        }
        onNodeWithText("Exported “first.pdf”.").assertIsDisplayed()
        onNodeWithText(revealInFileManagerLabel()).performClick()
        waitUntil { shown == listOf(first) }

        // The link stays in view beside a long name, and it does not keep the first file.
        runOnIdle { workspace.showExported(second) }
        waitForIdle()
        onNodeWithText(revealInFileManagerLabel()).assertIsDisplayed().performClick()
        waitUntil { shown == listOf(first, second) }

        runOnIdle { workspace.showNotice("Deleted “Intro”.", StudioNotice.Kind.Information) }
        waitForIdle()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertIsDisplayed()
        onNodeWithText(revealInFileManagerLabel()).assertDoesNotExist()
    }
}
