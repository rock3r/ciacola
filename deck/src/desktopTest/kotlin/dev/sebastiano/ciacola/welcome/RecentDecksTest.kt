package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.StudioSessionState
import dev.sebastiano.ciacola.document.StudioSessionStore
import dev.sebastiano.ciacola.loadFoundationTestDocument
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The recent decks: what the file holds, and what the rows say about each deck file. */
@OptIn(ExperimentalPathApi::class)
class RecentDecksTest {
    private val root: Path = Files.createTempDirectory("ciacola-recent-").toRealPath()
    private val file = root.resolve("config").resolve(RecentDecksStore.FILE_NAME)

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun deck(path: Path, openedAt: Long = 0L, realPath: Path = path) =
        RecentDeck(path.toString(), realPath.toString(), id = "id", title = path.fileName.toString(), openedAtMillis = openedAt)

    private fun writeDeck(path: Path, title: String): Path {
        Files.createDirectories(path.parent)
        return Files.writeString(path, CanonicalJson.print(loadFoundationTestDocument().copy(id = "talk", title = title)))
    }

    private fun waitUntil(condition: () -> Boolean) = runBlocking {
        withTimeout(30_000) { while (!condition()) delay(5) }
    }

    @Test
    fun theLatestDeckIsFirstAndTheListHasALimit() {
        val store = RecentDecksStore(file)
        for (n in 1..RecentDecksStore.MAX_RECENT_DECKS + 5) store.add(deck(root.resolve("$n.deck.json"), n.toLong()))
        val names = RecentDecksStore(file).load().map { it.title }
        assertEquals((25 downTo 6).map { "$it.deck.json" }, names)
    }

    @Test
    fun aDeckOpenedAgainMovesToTheTop() {
        val store = RecentDecksStore(file)
        val a = root.resolve("a.deck.json")
        val b = root.resolve("b.deck.json")
        store.add(deck(a, 1))
        store.add(deck(b, 2))
        store.add(deck(a, 3))
        assertEquals(listOf(a.toString() to 3L, b.toString() to 2L), store.load().map { it.path to it.openedAtMillis })
    }

    @Test
    fun aLinkToAFileMakesNoSecondEntry() {
        val target = writeDeck(root.resolve("a.deck.json"), "A")
        val link = Files.createSymbolicLink(root.resolve("link.deck.json"), target)
        val store = RecentDecksStore(file)
        store.add(deck(target, 1))
        store.add(deck(link, 2, realPath = Path.of(realPathOf(link))))
        assertEquals(listOf(link.toString()), store.load().map { it.path })
    }

    @Test
    fun anotherLetterCaseMakesNoSecondEntryWhereTheDiskIgnoresCase() {
        val lower = writeDeck(root.resolve("talk.deck.json"), "A")
        val upper = root.resolve("TALK.deck.json")
        val isOneFile = Files.exists(upper)
        val store = RecentDecksStore(file)
        store.add(deck(lower, 1))
        store.add(deck(upper, 2))
        assertEquals(if (isOneFile) 1 else 2, store.load().size)
    }

    @Test
    fun theSeedIsUsedOnceOnly() {
        var seeds = 0
        val seeded = deck(root.resolve("seed.deck.json"))
        fun store() = RecentDecksStore(file) { seeds++; seeded }
        assertEquals(listOf(seeded), store().load())
        store().clear()
        assertEquals(emptyList(), store().load(), "a list that the user cleared stays empty")
        assertEquals(1, seeds)
    }

    @Test
    fun aDamagedFileGivesAnEmptyListAndIsKept() {
        Files.createDirectories(file.parent)
        Files.writeString(file, "{ not json")
        val store = RecentDecksStore(file) { deck(root.resolve("seed.deck.json")) }
        assertEquals(emptyList(), store.load())
        assertEquals("{ not json", Files.readString(file), "reading changes nothing")

        val added = deck(root.resolve("a.deck.json"))
        assertEquals(listOf(added), store.add(added))
        assertEquals(listOf(added), RecentDecksStore(file).load())
        val copies = Files.list(file.parent).use { all -> all.filter { it != file }.map { Files.readString(it) }.toList() }
        assertEquals(listOf("{ not json"), copies)
    }

    @Test
    fun theDeckOfTheLastSessionStartsTheList() {
        val session = StudioSessionStore(root.resolve("session.json"))
        assertNull(recentDeckFromSession(session) { null }, "nothing is remembered yet")

        session.save(StudioSessionState(activeDeckId = "foundation"))
        assertNull(recentDeckFromSession(session) { null }, "an example is not a file")

        val inFolder = root.resolve("decks").resolve("my-talk.deck.json")
        val fromFolder = recentDeckFromSession(session) { id -> inFolder.takeIf { id == "foundation" } }
        assertEquals(inFolder.toString(), fromFolder?.path)
        assertEquals("My Talk", fromFolder?.title)

        val outside = root.resolve("outside.deck.json")
        session.save(StudioSessionState(activeDeckId = "x", activeDeckFile = outside.toString()))
        val fromFile = recentDeckFromSession(session) { inFolder }
        assertEquals(outside.toString(), fromFile?.path)
        assertTrue((fromFile?.openedAtMillis ?: 0L) > 0L)
    }

    @Test
    fun theAppListIsInTheConfigFolder() {
        val paths = CiacolaAppPaths.resolve(
            property = { null },
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.Linux,
            userHome = root.resolve("home"),
        )
        val store = RecentDecksStore.forApp(StudioSessionStore(root.resolve("session.json")), { null }, paths)
        assertEquals(paths.configDir.resolve("recent-decks.json"), store.file)
    }

    @Test
    fun theRowsShowWhatTheFilesSay() {
        val there = writeDeck(root.resolve("there.deck.json"), "New title")
        val gone = root.resolve("gone.deck.json")
        RecentDecksStore(file).run {
            add(deck(gone, 1))
            add(deck(there, 2))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recent = RecentDecks(RecentDecksStore(file), scope, io = Dispatchers.Unconfined)
        assertFalse(recent.isLoaded)
        recent.refresh()
        waitUntil { recent.items.size == 2 && recent.items.none { it.status == RecentDeckItem.Status.Checking } }
        assertEquals(listOf("New title", "gone.deck.json"), recent.items.map { it.deck.title })
        assertEquals(listOf(false, true), recent.items.map { it.isMissing })
        assertEquals("New title", RecentDecksStore(file).load().first().title, "the new title is saved")

        recent.remove(recent.items.last())
        assertEquals(listOf(there.toString()), recent.items.map { it.deck.path })
        assertTrue(Files.exists(there))
        recent.clear()
        assertEquals(emptyList(), recent.items)
        assertTrue(Files.exists(there), "the deck file stays")
        scope.cancel()
    }

    @Test
    fun aDiskThatDoesNotAnswerHoldsUpNoOtherRow() {
        val slow = root.resolve("slow.deck.json")
        val fast = root.resolve("fast.deck.json")
        RecentDecksStore(file).run {
            add(deck(fast, 1))
            add(deck(slow, 2))
        }
        val answer = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        val recent = RecentDecks(RecentDecksStore(file), scope, check = { deck ->
            if (deck.path == slow.toString()) answer.await()
            RecentDeckCheck(exists = true, deck)
        })
        fun statuses() = recent.items.map { it.status }
        try {
            recent.refresh()
            waitUntil { statuses() == listOf(RecentDeckItem.Status.Checking, RecentDeckItem.Status.Available) }
        } finally {
            answer.countDown()
        }
        waitUntil { statuses().all { it == RecentDeckItem.Status.Available } }
        scope.cancel()
    }
}
