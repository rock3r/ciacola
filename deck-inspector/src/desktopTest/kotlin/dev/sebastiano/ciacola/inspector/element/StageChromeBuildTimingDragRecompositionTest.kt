package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A drag on a Timeline bar writes a build's start on every pointer move: the build's own delay, or
 * its step's stagger. The direct edit overlay with a text selected (outline, resize handles, the
 * text toolbar, all in `StageWindowChrome`) shows nothing that depends on that time, so it must not
 * recompose on a move. Before this was the case, the overlay read the live document and the store's
 * revision, and its stage key bindings read the live slide and the open transaction. So each move
 * recomposed the overlay and all of its chrome. The first move on a saved deck also changes the
 * store's sync state, which the chrome read to know whether the deck is read-only.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class StageChromeBuildTimingDragRecompositionTest {

    private class ScopeCounter : CompositionObserver {
        val scopes = AtomicInteger()

        @Composable
        fun Attach() {
            val composition = currentComposer.composition
            DisposableEffect(composition) {
                val handle = composition.setObserver(this@ScopeCounter)
                onDispose { handle?.dispose() }
            }
        }

        override fun onScopeEnter(scope: RecomposeScope) {
            scopes.incrementAndGet()
        }

        override fun onBeginComposition(composition: ObservableComposition) = Unit
        override fun onEndComposition(composition: ObservableComposition) = Unit
        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit
        override fun onScopeExit(scope: RecomposeScope) = Unit
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private fun line(id: String, y: Double, beat: Int, delayMs: Int? = null, x: Double = 200.0) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 800.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Line $id")),
        builds = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = 300, delayMs = delayMs)),
    )

    private fun doc(manualMs: Int? = null, delayMs: Int? = null, ax: Double = 200.0) = DeckDocument(
        id = "stage-chrome-drag",
        title = "Stage chrome drag",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(3) { b ->
                    if (b == 1 && manualMs != null) BeatSpec(stagger = Stagger(manual = mapOf("a" to manualMs))) else BeatSpec()
                },
                nodes = listOf(line("a", 300.0, beat = 1, delayMs = delayMs, x = ax), line("b", 500.0, beat = 1), line("c", 700.0, beat = 2)),
            ),
        ),
    )

    /**
     * [doc] with a dissolve to a second slide. A drag on the transition's bar writes its delay, and a
     * drag on an element's transition bar writes that element's stagger offset ([manualMs] for `a`).
     */
    private fun transitionDoc(delayMs: Int? = null, manualMs: Int? = null, ax: Double = 200.0): DeckDocument {
        val transition = TransitionSpec(
            type = TransitionType.Dissolve,
            delayMs = delayMs,
            durationMs = 500,
            stagger = manualMs?.let { Stagger(manual = mapOf("a" to it)) },
        )
        val next = SlideSpec(id = "s2", nodes = listOf(line("d", 300.0, beat = 0)))
        return doc(ax = ax).let { d -> d.copy(slides = d.slides.map { it.copy(transition = transition) } + next) }
    }

    private fun ComposeUiTest.scopesDuring(counter: ScopeCounter, change: () -> Unit): Int {
        waitForIdle()
        val start = counter.scopes.get()
        runOnIdle { change() }
        waitForIdle()
        return counter.scopes.get() - start
    }

    @Test
    fun `moving a build start does not recompose the stage chrome of the selection`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 1)
            selectNode("a")
        }
        val counter = ScopeCounter()
        setContent {
            counter.Attach()
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides StageInspectionRegistry()) {
                    Box(Modifier.size(1920.dp, 1080.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 1f / density.density)
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-selection-outline").assertExists("the selection shows")

        // The first move marks the saved deck unsaved. The chrome asks whether the deck is read-only,
        // which the store works out from its sync state, so that move is measured too.
        assertEquals(SyncState.Saved, store.sync, "the deck starts saved")
        val staggerMoves = (1..DRAG_MOVES).map { step ->
            scopesDuring(counter) { store.edit("Move animation start") { doc(manualMs = step * 25) } }
        }
        val delayMoves = (1..DRAG_MOVES).map { step ->
            scopesDuring(counter) { store.edit("Move animation start") { doc(manualMs = DRAG_MOVES * 25, delayMs = step * 25) } }
        }
        assertEquals(SyncState.Dirty, store.sync, "the moves marked the deck unsaved")
        println("Stage chrome scopes per move: stagger $staggerMoves, delay $delayMoves")
        (staggerMoves + delayMoves).forEachIndexed { move, scopes ->
            assertTrue(scopes <= MAX_SCOPES_PER_MOVE, "move ${move + 1} entered $scopes scopes, more than $MAX_SCOPES_PER_MOVE")
        }

        // An edit outside build timing still reaches the chrome: moving the selected node recomposes it.
        val frameEdit = scopesDuring(counter) {
            store.edit("Move") { doc(manualMs = DRAG_MOVES * 25, delayMs = DRAG_MOVES * 25, ax = 600.0) }
        }
        assertTrue(frameEdit > MAX_SCOPES_PER_MOVE, "a frame edit entered only $frameEdit scopes: the chrome missed it")
    }

    /**
     * A drag on the slide transition's bar writes the transition's delay, and a drag on an element's
     * transition bar writes its stagger offset. Both are stored on the slide the stage shows. Before
     * this, the chrome compared the slide with its transition, so each move recomposed all of it.
     */
    @Test
    fun `moving a transition start does not recompose the stage chrome of the selection`() = runComposeUiTest {
        val store = DeckDocumentStore(transitionDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 1)
            selectNode("a")
        }
        val counter = ScopeCounter()
        setContent {
            counter.Attach()
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides StageInspectionRegistry()) {
                    Box(Modifier.size(1920.dp, 1080.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 1f / density.density)
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-selection-outline").assertExists("the selection shows")

        val delayMoves = (1..DRAG_MOVES).map { step ->
            scopesDuring(counter) { store.edit("Move transition delay") { transitionDoc(delayMs = step * 25) } }
        }
        val staggerMoves = (1..DRAG_MOVES).map { step ->
            scopesDuring(counter) { store.edit("Move transition start") { transitionDoc(delayMs = DRAG_MOVES * 25, manualMs = step * 25) } }
        }
        println("Stage chrome scopes per transition move: delay $delayMoves, stagger $staggerMoves")
        (delayMoves + staggerMoves).forEachIndexed { move, scopes ->
            assertTrue(scopes <= MAX_SCOPES_PER_MOVE, "move ${move + 1} entered $scopes scopes, more than $MAX_SCOPES_PER_MOVE")
        }

        // An edit outside the timing still reaches the chrome: moving the selected node recomposes it.
        val frameEdit = scopesDuring(counter) {
            store.edit("Move") { transitionDoc(delayMs = DRAG_MOVES * 25, manualMs = DRAG_MOVES * 25, ax = 600.0) }
        }
        assertTrue(frameEdit > MAX_SCOPES_PER_MOVE, "a frame edit entered only $frameEdit scopes: the chrome missed it")
    }

    private companion object {
        const val DRAG_MOVES = 6

        /**
         * No chrome body runs. Each scope that reads a timing-insensitive derived state is entered and
         * skipped, which is about six scopes. Before the fix, a move entered 46 or 47 scopes.
         */
        const val MAX_SCOPES_PER_MOVE = 8
    }
}
