package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.studio.LatestDeckChoice
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** A deck file that the system or the command line asks the app to open. */
@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class OpenFileRequestsTest {
    private val root: Path = Files.createTempDirectory("ciacola-open-requests-").toRealPath()
    private val recentStore = RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME))
    private val requests = OpenFileRequests()
    private val hosts = mutableListOf<StudioAppHost>()
    private val hostJobs = mutableListOf<Job>()
    private val stalledDisks = mutableListOf<StalledDispatcher>()
    private val lints = mutableListOf<DocumentDeckLintController>()

    /** The decks that Studio was asked to open, the way Open… asks. */
    private val opened = mutableListOf<DeckEntry>()
    private lateinit var fileCommands: DeckFileCommands
    private val choices = LatestDeckChoice()
    private val workspace = createLoadedTestDeckStore().let { store ->
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = lint(store),
        )
    }

    private fun lint(store: DeckDocumentStore) = DocumentDeckLintController(store).also { lints += it }

    @AfterTest
    fun cleanUp() {
        lints.forEach { it.close() }
        hosts.forEach { it.close() }
        // The recent decks can still be written, and that uses the folder.
        stalledDisks.forEach {
            it.answers = true
            it.runAll()
        }
        runBlocking { withTimeoutOrNull(10_000) { hostJobs.joinAll() } }
        root.deleteRecursively()
    }

    private suspend fun launchFor(entry: DeckEntry): StudioLaunch {
        val recovery = root.resolve("recovery")
        val session = preOpenDeckSession(entry, recoveryRootDir = recovery, loadToken = 0)
        return StudioLaunch(root, root.resolve(".storyboard"), recovery, session, mutableListOf(), firstDeckWasChosen = true)
    }

    private fun host(io: CoroutineDispatcher = Dispatchers.IO): StudioAppHost {
        if (io is StalledDispatcher) stalledDisks += io
        val job = SupervisorJob().also { hostJobs += it }
        val scope = CoroutineScope(job + Dispatchers.Default.limitedParallelism(1))
        return StudioAppHost(
            initialLaunch = null,
            recentDecks = RecentDecks(recentStore, scope),
            scope = scope,
            io = io,
            openRequests = requests,
            openLaunch = ::launchFor,
        ).also { hosts += it }
    }

    private fun deck(name: String): Path = createNewDeck(NewDeckChoice(root, name))

    /** The part of the app that takes requests: the welcome window's, or Studio's once a deck is open. */
    private fun ComposeUiTest.showApp(host: StudioAppHost) = setContent {
        if (host.launch == null) OpenRequestedFilesFromWelcome(host) else StudioPart(host)
    }

    private fun ComposeUiTest.showStudio(host: StudioAppHost) = setContent { StudioPart(host) }

    @Composable
    private fun StudioPart(host: StudioAppHost) {
        fileCommands = studioDeckFileCommands(
            host, workspace, rememberCoroutineScope(), choices, openFile = { null }, openDeck = { opened += it }, closeDeck = {},
        )
    }

    private fun ComposeUiTest.await(condition: () -> Boolean) = waitUntil(timeoutMillis = 30_000) {
        Snapshot.sendApplyNotifications()
        condition()
    }

    /** Another deck takes the place of the open one, as at the end of a deck switch. */
    private fun switchDeck() {
        val store = createLoadedTestDeckStore()
        workspace.updateBindings(
            newStore = store,
            newTimelineController = DocumentTimelineController(store),
            newElementController = DocumentElementInspectorController(store),
            newThemeController = DocumentThemeInspectorController(store),
            newLintController = lint(store),
            newSyncController = null,
        )
    }

    @Test
    fun aRequestFromBeforeTheHostOpensFromTheWelcomeWindow() = runComposeUiTest {
        val file = deck("Talk")
        thread { requests.submit(listOf(file)) }.join()
        val host = host()
        showApp(host)
        await { host.launch != null }
        assertEquals("talk", host.launch?.sessions?.active?.entry?.id)
        assertNull(requests.pending)
        waitForIdle()
        assertNull(workspace.notice)
    }

    @Test
    fun onlyTheFirstOfSeveralFilesOpensAndStudioSaysSo() = runComposeUiTest {
        requests.submit(listOf(deck("Talk"), deck("Other")))
        val host = host()
        showApp(host)
        await { workspace.notice != null }
        assertEquals("talk", host.launch?.sessions?.active?.entry?.id)
        assertEquals("Ciacola opens one deck at a time. “Other.ciacola” was not opened.", workspace.notice?.message)
        assertEquals(StudioNotice.Kind.Information, workspace.notice?.kind)
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aMissingFileSaysSoInTheWelcomeWindow() = runComposeUiTest {
        requests.submit(listOf(root.resolve("gone.ciacola")))
        val host = host()
        showApp(host)
        await { host.problem != null }
        assertEquals("Could not open “gone.ciacola”: the file is not there any more.", host.problem?.message)
        assertNull(host.launch)
    }

    @Test
    fun withADeckOpenTheFileTakesTheWayOfOpen() = runComposeUiTest {
        val file = deck("Talk")
        showStudio(host())
        waitForIdle()
        thread { requests.submit(listOf(file)) }.join()
        await { opened.isNotEmpty() }
        assertEquals(listOf<String?>(file.toString()), opened.map { it.externalFilePath })
        assertNull(requests.pending)
        assertNull(workspace.notice)
    }

    @Test
    fun theMessageAboutOtherFilesStaysWhenTheNewDeckShows() = runComposeUiTest {
        showStudio(host())
        requests.submit(listOf(deck("Talk"), deck("Other"), deck("Third")))
        await { workspace.notice != null }
        assertEquals("talk", opened.single().id)
        val before = assertNotNull(workspace.notice)
        assertEquals("Ciacola opens one deck at a time. 2 other files were not opened.", before.message)

        runOnIdle { switchDeck() }
        await { workspace.notice != null }
        assertEquals(before.message, workspace.notice?.message)

        // It belongs to that deck only.
        runOnIdle { switchDeck() }
        waitForIdle()
        assertNull(workspace.notice)
    }

    @Test
    fun aFileThatIsGoneOrIsNoDeckSaysSoInStudio() = runComposeUiTest {
        showStudio(host())
        requests.submit(listOf(root.resolve("gone.ciacola")))
        await { workspace.notice != null }
        assertEquals("Could not open “gone.ciacola”: the file is not there any more.", workspace.notice?.message)
        assertEquals(StudioNotice.Kind.Error, workspace.notice?.kind)

        val notes = Files.writeString(root.resolve("notes.txt"), "Not a deck")
        requests.submit(listOf(notes))
        await { workspace.notice?.message?.contains("notes.txt") == true }
        assertEquals(
            "Could not open “notes.txt”: the name of a deck file ends in .ciacola or .deck.json.",
            workspace.notice?.message,
        )
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aShowGoesOnAndStudioSaysAfterItWhatDidNotOpen() = runComposeUiTest {
        showStudio(host())
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        assertTrue(workspace.isStageShownToAudience)
        requests.submit(listOf(deck("Talk")))
        await { true }
        waitForIdle()
        assertNull(workspace.notice, "nothing shows during the show")

        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        await { workspace.notice != null }
        assertEquals(
            "“Talk.ciacola” was not opened because you were presenting. To open it, choose File ▸ Open…",
            workspace.notice?.message,
        )
        assertEquals(emptyList(), opened)
        assertNull(requests.pending)
    }

    @Test
    fun twoFilesInOneFullscreenShowAreBothNamedInTheCount() = runComposeUiTest {
        showStudio(host())
        runOnIdle { workspace.syncFullscreenPresenting(true) }
        requests.submit(listOf(deck("Talk")))
        await { true }
        waitForIdle()
        requests.submit(listOf(deck("Other")))
        await { true }
        waitForIdle()
        runOnIdle { workspace.syncFullscreenPresenting(false) }
        await { workspace.notice != null }
        assertEquals(
            "2 files were not opened because you were presenting. To open one, choose File ▸ Open…",
            workspace.notice?.message,
        )
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aShowThatStartsWhileTheFileIsReadIsNotInterrupted() = runComposeUiTest {
        val disk = StalledDispatcher()
        showStudio(host(io = disk))
        requests.submit(listOf(deck("Talk")))
        await { disk.isWaiting }
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        disk.runAll()
        waitForIdle()
        runOnIdle { workspace.switchMode(StudioMode.Edit) }
        await { workspace.notice != null }
        assertTrue("because you were presenting" in workspace.notice?.message.orEmpty())
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aFileOnADiskThatDoesNotAnswerDoesNotKeepTheNextOneFromOpening() = runComposeUiTest {
        val disk = StalledDispatcher()
        showStudio(host(io = disk))
        requests.submit(listOf(deck("Slow")))
        await { disk.isWaiting }
        disk.answers = true
        requests.submit(listOf(deck("Talk")))
        await { opened.isNotEmpty() }
        assertEquals("talk", opened.single().id)
        await { workspace.notice != null }
        assertEquals("Ciacola opens one deck at a time. “Slow.ciacola” was not opened.", workspace.notice?.message)

        // The first disk answers after all.
        disk.runAll()
        waitForIdle()
        assertEquals("talk", opened.single().id)
    }

    private fun recent(file: Path) = RecentDeckItem(RecentDeck(file.toString(), title = file.fileName.toString()))

    @Test
    fun aRecentDeckOnASlowDiskDoesNotReplaceTheOneChosenAfterIt() = runComposeUiTest {
        val disk = StalledDispatcher()
        val slow = recent(deck("Slow"))
        val talk = recent(deck("Talk"))
        showStudio(host(io = disk))
        runOnIdle { fileCommands.onOpenRecent(slow) }
        await { disk.isWaiting }
        disk.answers = true
        runOnIdle { fileCommands.onOpenRecent(talk) }
        await { opened.isNotEmpty() }

        // The first disk answers after all.
        disk.runAll()
        waitForIdle()
        assertEquals(listOf("talk"), opened.map { it.id })
    }

    @Test
    fun aRecentDeckOnASlowDiskDoesNotReplaceAFileFromTheSystem() = runComposeUiTest {
        val disk = StalledDispatcher()
        val slow = recent(deck("Slow"))
        val talk = deck("Talk")
        showStudio(host(io = disk))
        runOnIdle { fileCommands.onOpenRecent(slow) }
        await { disk.isWaiting }
        disk.answers = true
        requests.submit(listOf(talk))
        await { opened.isNotEmpty() }

        disk.runAll()
        waitForIdle()
        assertEquals(listOf("talk"), opened.map { it.id })
    }

    /** The application waits for its own effects when it quits. */
    @Test
    fun aDiskThatDoesNotAnswerDoesNotKeepTheCallerFromEnding() {
        val disk = StalledDispatcher()
        val host = host(io = disk)
        val file = deck("Slow")
        val calls = listOf<suspend () -> DeckEntry>(
            { host.entryOf(file) },
            { host.createDeckFile(NewDeckChoice(root, "New"), openFile = null) },
        )
        for (call in calls) {
            runBlocking {
                val effect = launch(Dispatchers.Default) { call() }
                withTimeout(30_000) { while (!disk.isWaiting) delay(5) }
                effect.cancel()
                val ended = withTimeoutOrNull(5_000) { effect.join() }
                // Without this, a call that still waits would keep the test from ending.
                disk.runAll()
                assertNotNull(ended, "the call ended")
            }
        }
    }

    @Test
    fun aSingleArgumentIsAFileUnlessItIsACommandOrAnOption() {
        val file = root.resolve("talk.ciacola")
        assertEquals(file, OpenFileRequests.fromArguments(arrayOf(file.toString())).pending?.file)
        assertEquals(Path.of("talk.ciacola").toAbsolutePath(), deckFileArgument(arrayOf("talk.ciacola")))
        assertFalse(DeckCli.isCommand(arrayOf("talk.ciacola")))

        for (command in listOf("lint", "help", "--help", "agent", "pack")) {
            assertTrue(DeckCli.isCommand(arrayOf(command)), command)
            assertNull(deckFileArgument(arrayOf(command)), command)
        }
        for (args in listOf(emptyArray<String>(), arrayOf(""), arrayOf("-psn_0_1234"), arrayOf("a.ciacola", "b.ciacola"))) {
            assertNull(OpenFileRequests.fromArguments(args).pending, args.joinToString())
        }
    }
}

/** A disk that does not answer until [runAll]. While [answers] is true, new reads go through. */
internal class StalledDispatcher : CoroutineDispatcher() {
    private val waiting = ConcurrentLinkedQueue<Runnable>()

    @Volatile
    var answers = false

    val isWaiting: Boolean get() = waiting.isNotEmpty()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (answers) Dispatchers.IO.dispatch(context, block) else waiting += block
    }

    fun runAll() {
        while (true) (waiting.poll() ?: return).run()
    }
}
