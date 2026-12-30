package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.export.ExportCoordinator
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.ExportStoppingLeave
import dev.sebastiano.ciacola.inspector.sync.LocalSyncDialogsDrawInline
import dev.sebastiano.ciacola.inspector.sync.RunningExportTestTags
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.welcome.deckEntryToOpen
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Close Deck and Quit ask first while an export runs. The switch, the deck files and the export coordinator are the
 * real ones. The export waits at its save dialog, so it runs until the test ends it or Studio stops it.
 */
@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class LeaveWhileExportingTest {
    private val root: Path = Files.createTempDirectory("ciacola-leave-exporting-").toRealPath()
    private val open = writeDeck("open")
    private val talk = writeDeck("talk")
    private val sessions = StudioDeckSessionHolder(runBlocking { openSession(deckEntryToOpen(open), loadToken = 0) })
    private val lints = mutableListOf<DocumentDeckLintController>()
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loads = DeckLoads(loadScope)
    private val workspace = sessions.active.store.let { store ->
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = newLint(store),
        )
    }
    private val notesGuard = RefusedNotesGuard(workspace) { null }

    /** Unconfined, so an export starts, stops and ends before the call that does it returns. */
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val coordinator = ExportCoordinator()

    /** The answer of the save dialog. `null` ends the export. */
    private var chosenFile = CompletableDeferred<Path?>()

    /** What a stopped export still does before it ends. */
    private var cleanUpWork = CompletableDeferred(Unit)
    private val exporter = StoryboardImageExporter(coordinator) {
        try {
            chosenFile.await()
        } finally {
            withContext(NonCancellable) { cleanUpWork.await() }
        }
    }
    private val exportGuard = RunningExportGuard {
        DesktopExportActions(
            isExporting = { coordinator.isExporting },
            exportPdf = {},
            exportVideo = {},
            cancelExport = { coordinator.cancel() },
        )
    }
    private lateinit var deckSwitch: StudioDeckSwitch
    private var closes = 0
    private var quits = 0

    @AfterTest
    fun cleanUp() {
        cleanUpWork.complete(Unit)
        runBlocking {
            exportScope.coroutineContext.job.cancelAndJoin()
            withTimeoutOrNull(10_000) { loadScope.coroutineContext.job.cancelAndJoin() }
        }
        lints.forEach { it.close() }
        sessions.close()
        // A save can still write its last file when a test ends.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (runCatching { root.deleteRecursively() }.isFailure && System.nanoTime() < deadline) Thread.sleep(50)
    }

    private fun newLint(store: DeckDocumentStore) = DocumentDeckLintController(store).also { lints += it }

    private fun text(id: String, title: String = id) =
        CanonicalJson.print(DeckDocument(id = id, title = title, slides = listOf(SlideSpec(id = "s1"))))

    private fun writeDeck(id: String): Path = Files.writeString(root.resolve("$id.deck.json"), text(id))

    private suspend fun openSession(entry: DeckEntry, loadToken: Int): ActiveDeckSession =
        preOpenDeckSession(entry, root.resolve("recovery"), loadToken, decksDirProperty = null, dataDir = root.resolve("data"))

    /** The parts of the Studio root that leave decks, and the dialog. */
    @Composable
    private fun Studio() {
        val session = sessions.active
        val store = session.store
        val sync = rememberDocumentSyncController(store, session.fileSync, session.entry, session.documentCopy)
        val lint = remember(store) { newLint(store) }
        val timeline = remember(store) { DocumentTimelineController(store) }
        val element = remember(store) { DocumentElementInspectorController(store) }
        val theme = remember(store) { DocumentThemeInspectorController(store) }
        workspace.swapControllers(store, timeline, element, theme, lint, sync, null)
        deckSwitch = rememberStudioDeckSwitch(
            sessions, workspace, notesGuard, rememberCoroutineScope(), loads,
            openSession = ::openSession,
            openWithoutStudio = {},
            exportGuard = exportGuard,
        ) {}
        RunningExportDialogHost(exportGuard)
    }

    private fun ComposeUiTest.showStudio() {
        setKeymapContent {
            CompositionLocalProvider(LocalSyncDialogsDrawInline provides true) {
                CiacolaJewelTheme(isDark = true) { Box(Modifier.size(900.dp, 600.dp)) { Studio() } }
            }
        }
        waitForIdle()
    }

    private fun export() {
        chosenFile = CompletableDeferred()
        exportScope.launch { exporter.export(Storyboard.build(title = "Talk") {}, Storyboard.Index(0, 0)) }
        assertTrue(coordinator.isExporting, "precondition: the export runs")
    }

    private fun ComposeUiTest.showStudioWithExport() {
        showStudio()
        runOnIdle { export() }
        waitForIdle()
    }

    private fun closeDeck() = deckSwitch.chooseToClose(LeaveRest.None) { closes++ }

    private fun quit() = deckSwitch.chooseToLeave { quits++ }

    private fun ComposeUiTest.await(condition: () -> Boolean) = waitUntil(timeoutMillis = 30_000) {
        Snapshot.sendApplyNotifications()
        condition()
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.assertAsks(stopLabel: String) {
        waitForIdle()
        onNodeWithTag(RunningExportTestTags.DIALOG).assertExists()
        onNodeWithTag(RunningExportTestTags.BTN_STOP).assertTextEquals(stopLabel)
        assertNothingHappened()
    }

    /** The export runs, and the deck is open and is not even being saved. */
    private fun assertNothingHappened() {
        assertTrue(coordinator.isExporting, "the export goes on")
        assertFalse(deckSwitch.isLeavingDeck(), "nothing is saved or closed before the answer")
        assertEquals(0, closes + quits)
    }

    private fun ComposeUiTest.assertDoesNotAsk() {
        waitForIdle()
        onNodeWithTag(RunningExportTestTags.DIALOG).assertDoesNotExist()
        assertNull(exportGuard.asksAbout)
    }

    @Test
    fun closeDeckAsksAndThenStopsTheExport() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { closeDeck() }
        assertAsks("Stop Export and Close Deck")
        onNodeWithText(ExportStoppingLeave.CloseDeck.consequence).assertExists()

        click(RunningExportTestTags.BTN_STOP)
        assertFalse(coordinator.isExporting, "the export stops")
        await { closes == 1 }
        assertDoesNotAsk()
        assertEquals(0, quits)
    }

    @Test
    fun quitAsksAndThenStopsTheExport() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { quit() }
        assertAsks("Stop Export and Quit")
        onNodeWithText(ExportStoppingLeave.Quit.consequence).assertExists()

        click(RunningExportTestTags.BTN_STOP)
        assertFalse(coordinator.isExporting, "the export stops")
        await { quits == 1 }
        assertDoesNotAsk()
        assertEquals(0, closes)
    }

    @Test
    fun keepExportingChangesNothingAndTheNextLeaveAsksAgain() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { closeDeck() }
        assertAsks("Stop Export and Close Deck")
        click(RunningExportTestTags.BTN_KEEP)
        assertDoesNotAsk()
        assertNothingHappened()

        runOnIdle { quit() }
        assertAsks("Stop Export and Quit")
        onNodeWithTag(RunningExportTestTags.BTN_KEEP).assertIsFocused()
        onNodeWithTag(RunningExportTestTags.BTN_KEEP).performKeyInput { pressKey(Key.Escape) }
        assertDoesNotAsk()
        assertNothingHappened()
    }

    @Test
    fun theQuestionGoesAwayWhenTheExportEnds() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { quit() }
        assertAsks("Stop Export and Quit")

        runOnIdle { chosenFile.complete(null) }
        assertDoesNotAsk()
        assertFalse(coordinator.isExporting)
        assertFalse(deckSwitch.isLeavingDeck(), "the author stays in the deck")

        // The question about the ended export does not come back with the next one.
        runOnIdle { export() }
        assertDoesNotAsk()
        assertNothingHappened()
    }

    @Test
    fun aSecondLeaveReplacesTheQuestion() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { closeDeck() }
        assertAsks("Stop Export and Close Deck")
        runOnIdle { quit() }
        // Finds exactly one dialog, or fails.
        assertAsks("Stop Export and Quit")

        click(RunningExportTestTags.BTN_STOP)
        await { quits == 1 }
        assertEquals(0, closes)
    }

    @Test
    fun withoutAnExportNothingAsks() = runComposeUiTest {
        showStudio()
        runOnIdle { closeDeck() }
        assertDoesNotAsk()
        await { closes == 1 }
        runOnIdle { quit() }
        assertDoesNotAsk()
        await { quits == 1 }
    }

    /** Opening a deck keeps the Studio window, which the export belongs to. */
    @Test
    fun anotherDeckOpensWithoutAQuestionAndTheExportGoesOn() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        assertDoesNotAsk()
        await { sessions.active.entry.id == "talk" }
        assertDoesNotAsk()
        assertTrue(coordinator.isExporting)
    }

    @Test
    fun aDeckChosenDuringTheQuestionTakesItsPlace() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { quit() }
        assertAsks("Stop Export and Quit")
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        assertDoesNotAsk()
        await { sessions.active.entry.id == "talk" }
        assertTrue(coordinator.isExporting)
        assertEquals(0, quits)
    }

    @Test
    fun theQuestionAboutASaveConflictComesAfterThisOne() = runComposeUiTest {
        showStudioWithExport()
        runOnIdle { sessions.active.store.edit { it.copy(title = "Mine") } }
        Files.writeString(open, text("open", title = "Theirs"))
        val sync = assertNotNull(workspace.syncController)
        runOnIdle { quit() }
        assertAsks("Stop Export and Quit")
        assertIs<CloseGuardState.Idle>(sync.closeGuard)

        click(RunningExportTestTags.BTN_STOP)
        await { sync.closeGuard is CloseGuardState.Confirming }
        assertDoesNotAsk()
        assertEquals(0, quits)
    }

    @Test
    fun aLeaveWhileTheExportStopsDoesNotAskAgain() {
        cleanUpWork = CompletableDeferred()
        export()
        exportGuard.askBefore(ExportStoppingLeave.Quit) { quits++ }
        assertEquals(ExportStoppingLeave.Quit, exportGuard.asksAbout)
        exportGuard.stopAndLeave()
        assertEquals(1, quits)
        assertTrue(coordinator.isExporting, "precondition: it still removes its unfinished file")

        exportGuard.askBefore(ExportStoppingLeave.Quit) { quits++ }
        assertNull(exportGuard.asksAbout)
        assertEquals(2, quits)

        // The author stayed after all, and starts another export.
        cleanUpWork.complete(Unit)
        assertFalse(coordinator.isExporting)
        exportGuard.exportEnded()
        export()
        exportGuard.askBefore(ExportStoppingLeave.Quit) { quits++ }
        assertEquals(ExportStoppingLeave.Quit, exportGuard.asksAbout)
        assertEquals(2, quits)
    }
}
