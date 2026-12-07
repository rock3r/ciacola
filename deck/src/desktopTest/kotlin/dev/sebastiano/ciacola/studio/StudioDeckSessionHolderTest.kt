package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.loadFoundationTestDocument
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.IdentityHashMap
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The deck session and its file sync survive a remount of the Studio composition (what a code
 * reload does). Only a real deck switch or the app exit closes a sync, and each sync closes once.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class StudioDeckSessionHolderTest {
    private val dir: Path = Files.createTempDirectory("ciacola-session-holder-")
    private val closeCalls = IdentityHashMap<DeckFileSync, Int>()
    private val opened = mutableListOf<DeckFileSync>()

    @AfterTest
    fun cleanUp() {
        opened.forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    private fun countingClose(sync: DeckFileSync) {
        closeCalls[sync] = (closeCalls[sync] ?: 0) + 1
        sync.close()
    }

    private fun writeAtomically(target: Path, doc: DeckDocument) {
        val tmp = target.parent.resolve(".ext-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc))
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun openSession(name: String, loadToken: Int): ActiveDeckSession {
        val file = dir.resolve("$name.deck.json")
        writeAtomically(file, loadFoundationTestDocument().copy(title = "$name v1"))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(
            targetFile = file,
            recoveryRootDir = dir.resolve("recovery"),
            store = store,
            pollIntervalMs = 20L,
            specimenRegistry = AllDocumentDecks.foundation.specimens,
        )
        runBlocking { assertEquals(DeckLoadState.Loaded, sync.open()) }
        opened += sync
        return ActiveDeckSession(
            entry = DeckEntry(id = name, title = name, externalFilePath = file.toString()),
            source = DeckSource.File(file, assetsDir = null),
            store = store,
            fileSync = sync,
            loadToken = loadToken,
        )
    }

    /** Shows the active session's sync effect, then removes it and shows it again (a remount). */
    private fun ComposeUiTest.mountThenRemount(holder: StudioDeckSessionHolder): () -> Unit {
        var mounted by mutableStateOf(true)
        setContent {
            if (mounted) ActiveDeckFileSyncEffect(holder.active.fileSync)
        }
        waitForIdle()
        return {
            mounted = false
            waitForIdle()
            mounted = true
            waitForIdle()
        }
    }

    private fun ComposeUiTest.assertExternalEditReloads(session: ActiveDeckSession, title: String) {
        val sync = requireNotNull(session.fileSync)
        val before = sync.externalReloadCount
        writeAtomically(sync.targetFile, session.store.document.copy(title = title))
        waitUntil(timeoutMillis = 5_000) { sync.externalReloadCount > before }
        assertEquals(title, session.store.document.title)
    }

    @Test
    fun remountKeepsExternalEditReloadWorkingForTheInitialSession() = runComposeUiTest {
        val initial = openSession("initial", loadToken = 0)
        val holder = StudioDeckSessionHolder(initial, closeSync = ::countingClose)
        val remount = mountThenRemount(holder)

        remount()

        assertFalse(requireNotNull(initial.fileSync).isClosed, "a remount must not close the sync")
        assertEquals(initial, holder.active, "a remount keeps the active session")
        assertExternalEditReloads(initial, "initial v2")
        assertTrue(closeCalls.isEmpty())
    }

    @Test
    fun remountKeepsExternalEditReloadWorkingForASwitchedToSession() = runComposeUiTest {
        val initial = openSession("initial", loadToken = 0)
        val switched = openSession("switched", loadToken = 1)
        val holder = StudioDeckSessionHolder(initial, closeSync = ::countingClose)
        val remount = mountThenRemount(holder)

        holder.switchTo(switched)
        waitForIdle()
        remount()

        assertEquals(switched, holder.active, "a remount does not fall back to the launch session")
        assertEquals(1, holder.switchCount)
        assertFalse(requireNotNull(switched.fileSync).isClosed)
        assertExternalEditReloads(switched, "switched v2")
    }

    @Test
    fun realDeckSwitchClosesTheOldSyncAndEachSyncReleasesItsLockOnce() = runComposeUiTest {
        val initial = openSession("initial", loadToken = 0)
        val switched = openSession("switched", loadToken = 1)
        val holder = StudioDeckSessionHolder(initial, closeSync = ::countingClose)
        val remount = mountThenRemount(holder)

        holder.switchTo(switched)
        waitForIdle()
        assertTrue(requireNotNull(initial.fileSync).isClosed, "a real switch closes the old sync")
        assertEquals(1, closeCalls[initial.fileSync])

        remount()
        holder.close()
        holder.close()

        assertEquals(1, closeCalls[initial.fileSync], "the old lock is released once")
        assertEquals(1, closeCalls[switched.fileSync], "the app exit releases the active lock once")

        // The released lock lets another writer open the deck file again.
        val reopenedStore = DeckDocumentStore()
        val reopened = DeckFileSync(
            targetFile = requireNotNull(initial.fileSync).targetFile,
            recoveryRootDir = dir.resolve("recovery"),
            store = reopenedStore,
            specimenRegistry = AllDocumentDecks.foundation.specimens,
        )
        opened += reopened
        runBlocking { assertEquals(DeckLoadState.Loaded, reopened.open()) }
        assertFalse(reopenedStore.isReadOnly, "the old sync no longer holds the lock")
    }

    @Test
    fun afterManySwitchesTheHolderReferencesOnlyTheActiveSync() {
        val sessions = (0..4).map { openSession("deck$it", loadToken = it) }
        val holder = StudioDeckSessionHolder(sessions.first(), closeSync = ::countingClose)
        sessions.drop(1).forEach { holder.switchTo(it) }

        val active = requireNotNull(holder.active.fileSync)
        assertEquals(listOf(active), syncsReachableFrom(holder), "a closed sync keeps its document and undo history alive")
        sessions.dropLast(1).forEach { assertEquals(1, closeCalls[it.fileSync], "every replaced sync closes once") }

        // DeckFileSync.close() is idempotent, so the holder needs no record of what it closed.
        val old = requireNotNull(sessions.first().fileSync)
        old.close()
        assertTrue(old.isClosed)
        holder.close()
        assertEquals(1, closeCalls[active])
    }

    /** Every [DeckFileSync] that the holder's own fields point at, directly or through a collection or state. */
    private fun syncsReachableFrom(holder: StudioDeckSessionHolder): List<DeckFileSync> {
        fun expand(value: Any?): List<Any?> = when (value) {
            is DeckFileSync -> listOf(value)
            is ActiveDeckSession -> listOf(value.fileSync)
            is androidx.compose.runtime.State<*> -> expand(value.value)
            is Iterable<*> -> value.flatMap(::expand)
            is Map<*, *> -> value.keys.flatMap(::expand) + value.values.flatMap(::expand)
            is Array<*> -> value.flatMap(::expand)
            else -> emptyList()
        }
        return StudioDeckSessionHolder::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .flatMap { field -> field.isAccessible = true; expand(field.get(holder)) }
            .filterIsInstance<DeckFileSync>()
            .distinct()
    }

    @Test
    fun staleSwitchTokensAreRecognized() {
        val holder = StudioDeckSessionHolder(openSession("initial", loadToken = 0), closeSync = ::countingClose)
        val first = holder.nextSwitchToken()
        assertTrue(holder.isLatestSwitchToken(first))
        val second = holder.nextSwitchToken()
        assertFalse(holder.isLatestSwitchToken(first))
        assertTrue(holder.isLatestSwitchToken(second))
    }
}
