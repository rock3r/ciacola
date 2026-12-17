package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * The timeline re-plans document changes off the UI thread, once per burst of changes, and ends on
 * the same snapshot as a synchronous plan of the latest document.
 */
class TimelineSnapshotSyncTest {

    private val uiThreadName = "timeline-sync-test-ui"
    private val uiExecutor = Executors.newSingleThreadExecutor { Thread(it, uiThreadName).apply { isDaemon = true } }
    private val ui = uiExecutor.asCoroutineDispatcher()

    @AfterTest
    fun tearDown() {
        ui.close()
    }

    /** A small deck whose first build lasts longer for every [version], so each version plans differently. */
    private fun document(version: Int): DeckDocument = DeckDocument(
        id = "sync-test",
        title = "Sync test",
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

    private fun synchronousPlan(
        controller: DocumentTimelineController,
        document: DeckDocument = controller.store.document,
    ): DocumentTimelineSnapshot =
        DocumentTimelinePlannerCache().buildSnapshot(
            document = document,
            themeName = controller.activeThemeName,
            reducedMotion = controller.isReducedMotion,
            specimens = controller.specimens,
            effects = controller.effects,
        )

    @Test
    fun aBurstOfDocumentChangesPlansAFewTimesOffTheUiThreadAndKeepsItResponsive() = runBlocking {
        val store = DeckDocumentStore(initialDocument = document(0), initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        val planThreads = ConcurrentLinkedQueue<String>()
        controller.snapshotSync.onPlanForTesting = {
            planThreads += Thread.currentThread().name
            // A slow plan, as on a large deck: the UI thread must not wait for it.
            Thread.sleep(PLAN_MILLIS)
        }
        val plansBefore = controller.snapshotSync.planCountForTesting
        val revisions = 30
        // Planned here, not on the UI thread, so the wait below does not stall the UI thread itself.
        val expected = synchronousPlan(controller, document(revisions))

        var maxUiGapMs = 0L
        withContext(ui) {
            val sync = launch { controller.keepSnapshotInSync(Dispatchers.Default) }
            val ticker = launch {
                var last = System.nanoTime()
                while (isActive) {
                    delay(5)
                    val now = System.nanoTime()
                    maxUiGapMs = maxOf(maxUiGapMs, (now - last) / 1_000_000)
                    last = now
                }
            }
            // External writes arrive faster than one plan takes.
            for (version in 1..revisions) {
                store.applyExternalChange(document(version))
                delay(10)
            }
            withTimeout(20_000) {
                while (controller.snapshot.snapshot != expected.snapshot) delay(20)
            }
            ticker.cancelAndJoin()
            sync.cancelAndJoin()
        }

        val plans = controller.snapshotSync.planCountForTesting - plansBefore
        assertTrue(plans in 1..3, "$revisions changes must give 1 to 3 plans, got $plans")
        // Coroutine debug mode appends " @coroutine#N" to thread names.
        assertTrue(planThreads.isNotEmpty() && planThreads.none { it.startsWith(uiThreadName) }, "Plans ran on the UI thread: $planThreads")
        assertTrue(maxUiGapMs < PLAN_MILLIS / 2, "The UI thread stalled for $maxUiGapMs ms while plans took $PLAN_MILLIS ms")

        // The applied snapshot is the one a synchronous plan of the latest document gives.
        assertEquals(expected.snapshot, controller.snapshot.snapshot)
        assertEquals(expected.trackRefsByTrackId, controller.snapshot.trackRefsByTrackId)
        assertEquals(expected.beatHeaders, controller.snapshot.beatHeaders)
        assertEquals(expected.transitionHeaders, controller.snapshot.transitionHeaders)
    }

    @Test
    fun anEditDuringABackgroundPlanDoesNotWaitForItAndIsNotReplacedByIt() = runBlocking {
        val store = DeckDocumentStore(initialDocument = document(0), initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        // Only background plans are slow: each one waits until the test lets it finish. The edit's
        // own plan on the UI thread is quick. A refresh that waited for the background plan could
        // only return once that plan had finished, however fast or slow the machine is.
        val backgroundPlanStarted = CountDownLatch(1)
        val finishBackgroundPlan = CountDownLatch(1)
        val backgroundPlanFinished = AtomicBoolean(false)
        controller.snapshotSync.onPlanForTesting = {
            if (!Thread.currentThread().name.startsWith(uiThreadName)) {
                backgroundPlanStarted.countDown()
                finishBackgroundPlan.await(60, TimeUnit.SECONDS)
                backgroundPlanFinished.set(true)
            }
        }

        var editRefreshMs = 0L
        var backgroundFinishedBeforeTheEditRefreshed = false
        withContext(ui) {
            store.applyExternalChange(document(1))
            val background = launch { controller.snapshotSync.refreshInBackground(Dispatchers.Default) }
            val started = withContext(Dispatchers.IO) { backgroundPlanStarted.await(60, TimeUnit.SECONDS) }
            assertTrue(started, "The background plan never started")
            // An edit lands while the background plan of version 1 still runs, and refreshes at once.
            store.applyExternalChange(document(2))
            val t0 = System.nanoTime()
            controller.refreshSnapshot()
            editRefreshMs = (System.nanoTime() - t0) / 1_000_000
            backgroundFinishedBeforeTheEditRefreshed = backgroundPlanFinished.get()
            finishBackgroundPlan.countDown()
            background.join()
        }

        assertFalse(backgroundFinishedBeforeTheEditRefreshed, "The edit's refresh waited $editRefreshMs ms for the background plan")
        val expected = synchronousPlan(controller)
        assertEquals(expected.snapshot, controller.snapshot.snapshot, "The older background plan replaced the edit's snapshot")
    }

    @Test
    fun aBackgroundPlanSupersededByANewerReloadIsNotApplied() = runBlocking {
        val store = DeckDocumentStore(initialDocument = document(0), initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        val initial = controller.snapshot
        controller.snapshotSync.onPlanForTesting = {
            if (!Thread.currentThread().name.startsWith(uiThreadName)) Thread.sleep(PLAN_MILLIS)
        }

        withContext(ui) {
            store.applyExternalChange(document(1))
            val background = launch { controller.snapshotSync.refreshInBackground(Dispatchers.Default) }
            delay(PLAN_MILLIS / 4)
            // A newer reload lands while version 1 is planned: the version 1 plan is now obsolete.
            store.applyExternalChange(document(2))
            background.join()
        }

        assertTrue(controller.snapshot === initial, "An obsolete background plan was applied")
    }

    @Test
    fun aTimelineEditWithARefFromASnapshotBehindAReloadChangesNothing() = runBlocking {
        val target = Build.Enter(beat = 2, effect = "dissolve", durationMs = 300)
        fun withBuilds(builds: List<Build>) = document(0).let { doc ->
            doc.copy(
                slides = doc.slides.mapIndexed { i, slide ->
                    if (i != 0) {
                        slide
                    } else {
                        slide.copy(
                            beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                            nodes = slide.nodes.map { if (it.id == "s0-n0") it.copy(builds = builds) else it },
                        )
                    }
                },
            )
        }
        val store = DeckDocumentStore(initialDocument = withBuilds(listOf(target)), initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        val staleRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "s0-n0" && it.buildIndex == 0 }

        // A reload inserts another build before the target, so the target moves to index 1. Nothing
        // plans the reload yet: the snapshot, and the ref taken from it, still describe the old document.
        val inserted = Build.Enter(beat = 1, effect = "fade", durationMs = 500)
        val reloaded = withBuilds(listOf(inserted, target))
        store.applyExternalChange(reloaded)

        val applied = withContext(ui) { controller.resizeTrackBarDuration(staleRef, newDurationMs = 900) }

        assertEquals(false, applied, "An edit with a ref from a snapshot behind the store must be refused")
        assertEquals(listOf(inserted, target), store.document.slides[0].nodes.single { it.id == "s0-n0" }.builds)
        assertTrue(store.document === reloaded, "The refused edit changed the document")
        // The refusal re-planned the snapshot, so the next edit sees the reloaded document's refs.
        assertTrue(!controller.snapshotSync.isBehindStore(), "The snapshot is still behind the store")
        val freshRef = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "s0-n0" && it.buildIndex == 1 }
        assertTrue(withContext(ui) { controller.resizeTrackBarDuration(freshRef, newDurationMs = 900) })
        val builds = store.document.slides[0].nodes.single { it.id == "s0-n0" }.builds
        assertEquals(inserted, builds[0], "Resizing the target changed the other build")
        assertTrue(builds[1] != target, "Resizing with the fresh ref did not change the target")
    }

    @Test
    fun anEditAfterAReloadIsUndoneBeforeItsPlanLandsApplies() = runBlocking {
        val original = document(0)
        val store = DeckDocumentStore(initialDocument = original, initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "s0-n0" }
        controller.snapshotSync.onPlanForTesting = {
            if (!Thread.currentThread().name.startsWith(uiThreadName)) Thread.sleep(PLAN_MILLIS)
        }

        var applied = false
        withContext(ui) {
            val sync = launch { controller.keepSnapshotInSync(Dispatchers.Default) }
            delay(50)
            store.applyExternalChange(document(1))
            delay(PLAN_MILLIS / 4)
            // The reload is still being planned. Undo restores the original document instance, at a
            // newer revision than the one the snapshot was planned from.
            store.undo()
            assertTrue(store.document === original, "Undo did not restore the original document")
            delay(50)
            // The follower reused the snapshot for the undo, so it is in step with the store again.
            assertTrue(!controller.snapshotSync.isBehindStore(), "Reusing the snapshot left it behind the store")
            applied = controller.resizeTrackBarDuration(ref, newDurationMs = 900)
            delay(PLAN_MILLIS)
            sync.cancelAndJoin()
        }

        assertTrue(applied, "The edit was refused")
        assertTrue(store.document !== original, "The edit did not change the document")
        assertTrue(!controller.snapshotSync.isBehindStore(), "The snapshot is behind the store after the edit")
    }

    @Test
    fun anEditAfterAReloadIsUndoneAppliesEvenWhenNothingRefreshedMeanwhile() = runBlocking {
        val original = document(0)
        val store = DeckDocumentStore(initialDocument = original, initialLoad = DeckLoadState.Loaded)
        val controller = withContext(ui) { DocumentTimelineController(store = store) }
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "s0-n0" }

        store.applyExternalChange(document(1))
        store.undo()

        // The snapshot was planned from this same document, so its refs are right and the edit applies.
        assertTrue(withContext(ui) { controller.resizeTrackBarDuration(ref, newDurationMs = 900) }, "The edit was refused")
        assertTrue(store.document !== original, "The edit did not change the document")
        assertTrue(!controller.snapshotSync.isBehindStore(), "The snapshot is still behind the store")
    }

    private companion object {
        const val PLAN_MILLIS = 400L
    }
}
