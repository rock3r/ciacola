package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StudioSessionState
import dev.sebastiano.ciacola.document.StudioSessionStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * [DeckSessionNavigationController] restores and saves the slide and build step of a deck in
 * `session.json`. These tests drive it with no composition and no Animatic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeckSessionNavigationControllerTest {
    private val slides = listOf(
        slide("intro", beats = 1),
        slide("hidden", beats = 1, skipped = true),
        slide("demo", beats = 3),
        slide("outro", beats = 2),
    )

    private class FakeNavigator(initial: Storyboard.Index = Storyboard.Index(0, 0)) : DeckSessionNavigator {
        override var currentIndex: Storyboard.Index by mutableStateOf(initial)
        val jumps = mutableListOf<Storyboard.Index>()

        override fun canJumpTo(index: Storyboard.Index): Boolean = true

        override suspend fun jumpTo(index: Storyboard.Index) {
            jumps += index
            currentIndex = index
        }

        fun moveTo(index: Storyboard.Index) {
            Snapshot.withMutableSnapshot { currentIndex = index }
        }
    }

    /** An in-memory `session.json` that records every write. */
    private class FakeSession(var state: StudioSessionState = StudioSessionState()) {
        val writes = mutableListOf<DeckSessionPosition>()
        val events = mutableListOf<String>()

        fun load(): StudioSessionState {
            events += "load"
            return state
        }

        fun save(position: DeckSessionPosition) {
            events += "save"
            writes += position
            state = state.copy(
                lastSlideIdByDeck = state.lastSlideIdByDeck + (position.deckId to position.slideId),
                lastBeatByDeck = state.lastBeatByDeck + (position.deckId to position.beatIndex),
            )
        }
    }

    private fun TestScope.controllerFor(session: FakeSession) = DeckSessionNavigationController(
        loadSession = session::load,
        savePosition = session::save,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        saveDebounceMs = DEBOUNCE,
    )

    @Test
    fun restoreJumpsToTheSavedSlideAndBeatAmongShownSlides() = runTest {
        val session = FakeSession(saved("deck", slideId = "demo", beat = 2))
        val navigator = FakeNavigator()

        controllerFor(session).restore("deck", slides, navigator)

        // "hidden" is skipped, so "demo" is the second shown slide.
        assertEquals(listOf(Storyboard.Index(1, 2)), navigator.jumps)
    }

    @Test
    fun restoreClampsABeatThatNoLongerExistsAndIgnoresAMissingSlide() {
        assertEquals(Storyboard.Index(2, 1), sessionRestoreTarget(saved("deck", "outro", beat = 9), "deck", slides))
        assertNull(sessionRestoreTarget(saved("deck", "deleted", beat = 0), "deck", slides))
        assertNull(sessionRestoreTarget(saved("other", "demo", beat = 0), "deck", slides))
    }

    @Test
    fun runRestoresOnlyOnEnterAndBeforeItSavesAnything() = runTest {
        val session = FakeSession(saved("deck", slideId = "outro", beat = 1))
        val navigator = FakeNavigator()
        val controller = controllerFor(session)

        val job = launch { controller.run("deck", restoreOnEnter = true, slides = { slides }, navigator = navigator) }
        advanceTimeBy(DEBOUNCE * 4)
        runCurrent()
        job.cancel()
        runCurrent()

        // The first slide the window opens on must never replace the saved position before restore reads it.
        assertEquals("load", session.events.first())
        assertEquals(listOf(Storyboard.Index(2, 1)), navigator.jumps)
        assertEquals("outro", session.state.lastSlideIdByDeck["deck"])
        assertEquals(1, session.state.lastBeatByDeck["deck"])
    }

    @Test
    fun runWithoutRestoreStaysOnTheCurrentSlide() = runTest {
        val session = FakeSession(saved("deck", slideId = "outro", beat = 1))
        val navigator = FakeNavigator()
        val controller = controllerFor(session)

        val job = launch { controller.run("deck", restoreOnEnter = false, slides = { slides }, navigator = navigator) }
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        job.cancel()
        runCurrent()

        assertEquals(emptyList(), navigator.jumps)
        assertEquals(listOf(DeckSessionPosition("deck", "intro", 0)), session.writes)
    }

    @Test
    fun savesTheNewPositionAfterTheDebounce() = runTest {
        val session = FakeSession()
        val navigator = FakeNavigator()
        val controller = controllerFor(session)
        val job = launch { controller.run("deck", restoreOnEnter = false, slides = { slides }, navigator = navigator) }
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        session.writes.clear()

        navigator.moveTo(Storyboard.Index(1, 2))
        runCurrent()
        advanceTimeBy(DEBOUNCE - 1)
        runCurrent()
        assertEquals(emptyList(), session.writes, "Nothing is written before the debounce ends")

        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(DeckSessionPosition("deck", "demo", 2)), session.writes)
        job.cancel()
    }

    @Test
    fun steppingQuicklyThroughTheDeckWritesOnlyTheLastPosition() = runTest {
        val session = FakeSession()
        val navigator = FakeNavigator()
        val controller = controllerFor(session)
        val job = launch { controller.run("deck", restoreOnEnter = false, slides = { slides }, navigator = navigator) }
        runCurrent()

        for (index in listOf(Storyboard.Index(1, 0), Storyboard.Index(1, 1), Storyboard.Index(1, 2), Storyboard.Index(2, 0))) {
            navigator.moveTo(index)
            runCurrent()
            advanceTimeBy(DEBOUNCE / 4)
        }
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()

        assertEquals(listOf(DeckSessionPosition("deck", "outro", 0)), session.writes)
        job.cancel()
    }

    @Test
    fun aDocumentEditThatKeepsTheSlideAndBeatWritesNothing() = runTest {
        val session = FakeSession()
        val navigator = FakeNavigator(Storyboard.Index(1, 1))
        var document by mutableStateOf(slides)
        val controller = controllerFor(session)
        val job = launch { controller.run("deck", restoreOnEnter = false, slides = { document }, navigator = navigator) }
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        assertEquals(1, session.writes.size)

        repeat(5) { edit ->
            Snapshot.withMutableSnapshot { document = document.map { it.copy(title = "edit $edit") } }
            runCurrent()
            advanceTimeBy(DEBOUNCE * 2)
            runCurrent()
        }
        assertEquals(1, session.writes.size, "Edits that leave the position alone must not rewrite session.json")

        // An edit that renames the current slide is a new position, so it is saved.
        Snapshot.withMutableSnapshot { document = document.map { if (it.id == "demo") it.copy(id = "demo-2") else it } }
        runCurrent()
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        assertEquals(DeckSessionPosition("deck", "demo-2", 1), session.writes.last())
        job.cancel()
    }

    @Test
    fun stoppingOrFlushingWritesThePositionStillWaitingForTheDebounce() = runTest {
        val session = FakeSession()
        val navigator = FakeNavigator()
        val controller = controllerFor(session)
        val job = launch { controller.run("deck", restoreOnEnter = false, slides = { slides }, navigator = navigator) }
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        session.writes.clear()

        navigator.moveTo(Storyboard.Index(1, 1))
        runCurrent()
        controller.flush()
        assertEquals(listOf(DeckSessionPosition("deck", "demo", 1)), session.writes, "flush writes at once")
        advanceTimeBy(DEBOUNCE * 2)
        runCurrent()
        assertEquals(1, session.writes.size, "A flushed position is not written again")

        navigator.moveTo(Storyboard.Index(2, 1))
        runCurrent()
        job.cancel()
        runCurrent()
        assertEquals(DeckSessionPosition("deck", "outro", 1), session.writes.last(), "A deck switch or closed window saves it")
    }

    @Test
    fun theStoreBackedControllerUpdatesOnlyThePositionInSessionJson() = runTest {
        val dir = Files.createTempDirectory("ciacola-session-nav-")
        try {
            val store = StudioSessionStore(dir.resolve("session.json"))
            store.save(StudioSessionState(activeDeckId = "deck", selectedThemeByDeck = mapOf("deck" to "light")))
            val controller = DeckSessionNavigationController(store)
            val navigator = FakeNavigator(Storyboard.Index(2, 1))
            val job = launch { controller.run("deck", restoreOnEnter = false, slides = { slides }, navigator = navigator) }
            runCurrent()
            job.cancel()
            runCurrent()

            val state = store.load()
            assertEquals("outro", state.lastSlideIdByDeck["deck"])
            assertEquals(1, state.lastBeatByDeck["deck"])
            assertEquals("deck", state.activeDeckId)
            assertEquals("light", state.selectedThemeByDeck["deck"])
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val DEBOUNCE = 200L

        fun slide(id: String, beats: Int, skipped: Boolean = false) =
            SlideSpec(id = id, skipped = skipped, beats = List(beats) { BeatSpec() })

        fun saved(deckId: String, slideId: String, beat: Int) = StudioSessionState(
            lastSlideIdByDeck = mapOf(deckId to slideId),
            lastBeatByDeck = mapOf(deckId to beat),
        )
    }
}
