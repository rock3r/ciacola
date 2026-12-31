package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.onTimelinePlanForTesting
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Studio follows the store through [StudioWorkspaceSyncEffects]. A burst of reloads of the deck file
 * must plan the timeline off the UI thread, a few times at most, while a local edit still plans on the
 * UI thread at once.
 */
@OptIn(ExperimentalTestApi::class)
class StudioTimelineReloadSyncTest {

    /** A small deck whose first build lasts longer for every [version], so each version plans differently. */
    private fun document(version: Int): DeckDocument = DeckDocument(
        id = "reload-sync",
        title = "Reload sync",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = (0 until 4).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = (0 until 3).map { n ->
                    NodeSpec(
                        id = "s$s-n$n",
                        frame = FrameSpec(x = 100.0 + n * 300.0, y = 200.0, w = 260.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Node $n")),
                        builds = listOf(
                            Build.Enter(beat = 1, effect = "dissolve", durationMs = 300 + if (s == 0 && n == 0) version * 10 else 0),
                        ),
                    )
                },
            )
        },
    )

    /** The snapshot a fresh controller plans for [document], on the calling thread. */
    private fun planned(document: DeckDocument) =
        DocumentTimelineController(store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)).snapshot.snapshot

    @Test
    fun aBurstOfReloadsPlansOffTheUiThreadAndALocalEditPlansAtOnce() = runComposeUiTest {
        val store = DeckDocumentStore(document(0), initialLoad = DeckLoadState.Loaded)
        val lintController = DocumentDeckLintController(store = store, specimens = DeckSpecimenRegistry.Empty)
        lateinit var timelineController: DocumentTimelineController
        var uiThread: Thread? = null
        val planThreads = ConcurrentLinkedQueue<Thread>()

        setContent {
            val scope = rememberCoroutineScope()
            timelineController = remember { DocumentTimelineController(store = store) }
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = lintController,
                )
            }
            SideEffect { uiThread = Thread.currentThread() }
            StudioWorkspaceSyncEffects(
                workspace = workspace,
                activeSlideId = null,
                activeBeatIndex = 0,
                lintResumeScope = scope,
            )
        }
        waitForIdle()
        val ui = checkNotNull(uiThread)
        val burstIsOver = CountDownLatch(1)
        timelineController.onTimelinePlanForTesting = {
            planThreads += Thread.currentThread()
            // A slow plan, as on a large deck: off the UI thread, nobody waits for it. It lasts until the
            // burst is over, however long the burst takes, so the number of plans does not depend on how
            // fast the computer is.
            if (Thread.currentThread() !== ui) burstIsOver.await(PLAN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        val reloads = 30
        val expected = planned(document(reloads))
        try {
            for (version in 1..reloads) {
                store.applyExternalChange(document(version))
                mainClock.advanceTimeByFrame()
                Thread.sleep(10)
            }
        } finally {
            burstIsOver.countDown()
        }
        waitUntil(timeoutMillis = 20_000) { timelineController.snapshot.snapshot == expected }

        val reloadPlans = planThreads.toList()
        assertTrue(reloadPlans.isNotEmpty() && reloadPlans.none { it === ui }, "Reloads planned on the UI thread: ${reloadPlans.map { it.name }}")
        assertTrue(reloadPlans.size in 1..4, "$reloads reloads must give 1 to 4 plans, got ${reloadPlans.size}")

        // A local edit (undo, an inspector field) still plans on the UI thread, in the next frame.
        planThreads.clear()
        val edited = document(999)
        store.edit("Edit") { edited }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(planned(edited), timelineController.snapshot.snapshot)
        assertTrue(planThreads.isNotEmpty() && planThreads.all { it === ui }, "A local edit planned off the UI thread: ${planThreads.map { it.name }}")
    }

    private companion object {
        const val PLAN_TIMEOUT_SECONDS = 60L
    }
}
