package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.LocalNodeRecompositionObserver
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Typing in a 300-word text block on the real slide renderer (#162): each keystroke must fit the
 * frame budget, and must not recompose the whole stage. The test types 40 characters at the end of
 * the block, times the two frames that show each one (the field's frame writes the live preview, the
 * slide's frame reflows the text), counts the recompose scopes they enter, and checks that no
 * other node on the slide recomposes.
 *
 * The time is the CPU time of the thread that runs the frames, not wall time, so a busy machine
 * does not fail the test. It is still a coarse check: the printed `IN_PLACE_300_WORDS` line is the
 * measurement to compare across changes.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class InPlaceTypingFrameBudgetTest {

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
        override fun onScopeDisposed(scope: RecomposeScope) = Unit
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
    }

    /** The foundation deck's largest slide first, with its longest resting text node holding 300 words. */
    private fun deckWith300Words(): Pair<DeckDocument, String> {
        val doc = loadFoundationTestDocument()
        val largest = doc.slides.filter { !it.skipped }.maxBy { DocumentThemeResolver.flattenNodes(it.nodes).size }
        val target = DocumentThemeResolver.flattenNodes(largest.nodes)
            .filter { it.text != null && JsonMergePatch.isNodePresentAtBeat(it, 0) && it.builds.none { b -> b is Build.Enter } }
            .maxBy { it.text?.value?.plainText?.length ?: 0 }
        val words = List(WORDS) { WORD_POOL[it % WORD_POOL.size] }.joinToString(" ")
        val first = doc.copy(slides = listOf(largest) + (doc.slides - largest))
        val (withWords, _) = DeckStructureEdits.applyWholeTextReplacement(first, largest.id, target.id, beat = 0, newText = words, allBeats = true)
        return withWords to target.id
    }

    @Test
    fun typingInA300WordBlockFitsTheFrameBudgetAndDoesNotRecomposeTheWholeStage() = runComposeUiTest {
        val (doc, nodeId) = deckWith300Words()
        val store = createLoadedTestDeckStore(doc)
        val registry = StageInspectionRegistry()
        val counter = ScopeCounter()
        // Every stage node that composes, by id: a keystroke must compose the edited node only.
        val nodeCompositions = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val controller = DocumentElementInspectorController(store = store)
        var showStage by mutableStateOf(false)

        var uiThread: Thread? = null
        setKeymapContent {
            counter.Attach()
            SideEffect { uiThread = Thread.currentThread() }
            if (!showStage) return@setKeymapContent
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens),
            )
            val animatic = rememberAnimatic(storyboard = { sb })
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        CompositionLocalProvider(LocalNodeRecompositionObserver provides { key -> nodeCompositions.merge(key, 1, Int::plus) }) {
                            DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) { Easel(animatic) }
                        }
                    }
                }
            }
        }
        runOnIdle { controller.selectLocation(doc.slides.first().id, 0) }
        waitForIdle()
        // The scopes of one whole stage composition: the yardstick for "recomposes the whole stage".
        val beforeStage = counter.scopes.get()
        showStage = true
        waitForIdle()
        val wholeStage = counter.scopes.get() - beforeStage

        runOnIdle { assertTrue(controller.startInlineTextEdit(nodeId)) }
        waitForIdle()
        val words = controller.inlineOriginalText.split(' ').size
        assertEquals(WORDS, words, "the block holds $WORDS words")
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.performTextInput("a") // The caret is at the end: warm the path once.
        waitForIdle()

        val stageNodes = nodeCompositions.keys.count { it.startsWith("node:") }
        val threads = ManagementFactory.getThreadMXBean()
        // The CPU time of a burst of keystrokes, best of up to MAX_ATTEMPTS bursts. CPU time leaves
        // out the wait for a core on a busy machine; the retry absorbs what load still adds (a slower
        // core, cold caches, unfinished JIT compilation). A real regression makes every burst slow.
        // Every burst must recompose the edited node only, so that check stays strict.
        val recomposedNodes = HashSet<String>()
        val attemptMedians = ArrayList<Double>()
        var warm = emptyList<Double>()
        var warmScopes = emptyList<Int>()
        var typed = 0
        for (attempt in 1..MAX_ATTEMPTS) {
            val nodesBefore = HashMap(nodeCompositions)
            mainClock.autoAdvance = false
            val frames = ArrayList<Double>()
            val scopes = ArrayList<Int>()
            repeat(KEYSTROKES) {
                field.performTextInput("x")
                val startScopes = counter.scopes.get()
                // CPU time of this thread, which runs the frames: wall time on a busy machine measures the machine.
                val ui = checkNotNull(uiThread).threadId()
                val start = threads.getThreadCpuTime(ui) + threads.currentThreadCpuTime
                mainClock.advanceTimeByFrame() // The field's frame: the preview writes the document.
                mainClock.advanceTimeByFrame() // The slide's frame: the renderer reflows the text.
                frames += (threads.getThreadCpuTime(ui) + threads.currentThreadCpuTime - start) / 1_000_000.0
                scopes += counter.scopes.get() - startScopes
            }
            typed += KEYSTROKES
            mainClock.autoAdvance = true
            recomposedNodes += nodeCompositions.filter { (key, count) -> key.startsWith("node:") && count != nodesBefore[key] }.keys
            waitForIdle()
            val attemptWarm = frames.drop(WARM_UP).sorted()
            val attemptMedian = attemptWarm[attemptWarm.size / 2]
            attemptMedians += attemptMedian
            if (warm.isEmpty() || attemptMedian < warm[warm.size / 2]) {
                warm = attemptWarm
            }
            warmScopes = (warmScopes + scopes.drop(WARM_UP)).sorted()
            if (attemptMedian <= FRAME_BUDGET_MS) break
        }
        // The live preview write alone: the document edit one keystroke makes, without any frame.
        val writes = (0 until KEYSTROKES).map { i ->
            runOnIdle {
                val text = controller.inlineOriginalText + "y".repeat(i + 1)
                val start = System.nanoTime()
                controller.previewInlineTextEdits(emptyList(), text)
                (System.nanoTime() - start) / 1_000_000.0
            }
        }.drop(WARM_UP).sorted()
        runOnIdle { controller.previewInlineTextEdits(emptyList(), controller.inlineOriginalText + "a" + "x".repeat(typed)) }
        waitForIdle()

        val drawn = assertNotNull(registry.textLayoutOf(nodeId), "the renderer reports the block's layout")
        assertTrue(drawn.layout.layoutInput.text.text.endsWith("a" + "x".repeat(typed)), "every keystroke reached the slide")

        val median = warm[warm.size / 2]
        val p95 = warm[(warm.size * 95) / 100]
        println(
            "IN_PLACE_300_WORDS node=$nodeId stageNodes=$stageNodes recomposedNodes=$recomposedNodes wholeStageScopes=$wholeStage keystroke(two frames, thread CPU) median=%.2fms p95=%.2fms max=%.2fms attemptMedians=%s; previewWrite median=%.2fms; scopes median=%d max=%d".format(
                median, p95, warm.last(), attemptMedians.joinToString { "%.2f".format(it) }, writes[writes.size / 2], warmScopes[warmScopes.size / 2], warmScopes.last(),
            ),
        )
        assertEquals(setOf("node:$nodeId"), recomposedNodes, "typing recomposes the edited node only, of $stageNodes on the stage")
        assertTrue(
            warmScopes.last() < wholeStage,
            "a keystroke enters ${warmScopes.last()} scopes; the whole stage has $wholeStage",
        )
        assertTrue(
            median <= FRAME_BUDGET_MS,
            "a keystroke's median frame time is over the %.2f ms budget in all %d bursts: %s ms".format(
                FRAME_BUDGET_MS, attemptMedians.size, attemptMedians.joinToString { "%.2f".format(it) },
            ),
        )
    }

    private companion object {
        const val WORDS = 300
        const val KEYSTROKES = 40
        const val WARM_UP = 5

        /** Bursts of [KEYSTROKES] keystrokes to try before the frame budget fails. */
        const val MAX_ATTEMPTS = 3

        private val isCi: Boolean = System.getenv("CI").equals("true", ignoreCase = true) ||
            System.getenv("GITHUB_ACTIONS").equals("true", ignoreCase = true)

        /**
         * One 60 Hz frame: both frames of a keystroke together must fit it. Shared CI runners are
         * slower and their CPU time is not known, so they get two frames, as `FrameBudgets` in
         * deck-effects gives them a larger budget. A keystroke that recomposed the whole stage costs
         * far more than either budget, and the recomposition checks above catch it on any machine.
         */
        val FRAME_BUDGET_MS: Double = if (isCi) 2 * 1000.0 / 60.0 else 1000.0 / 60.0

        val WORD_POOL = listOf("stage", "text", "flows", "into", "the", "slide", "with", "real", "glyphs", "and", "kerning", "every", "frame")
    }
}
