package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalPathApi::class)
class StudioInsightsTrendTest {

    private fun deck(heading: String) = DeckDocument(
        id = "studio-trend-test",
        title = "Studio trend test",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "h1",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 110.0),
                        text = TextPayload(value = RichTextValue.Plain(heading), style = "body"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `check deck records a trend snapshot and publishes what changed since the last one`() {
        val root = Files.createTempDirectory("studio-insights-trend")
        try {
            runBlocking {
                val paths = CiacolaAppPaths(
                    configDir = root.resolve("config"),
                    cacheDir = root.resolve("cache"),
                    logDir = root.resolve("logs"),
                    dataDir = root.resolve("data"),
                )
                val store = DeckDocumentStore(deck("🚀 Ship cleanly"), initialLoad = DeckLoadState.Loaded)
                val lint = DocumentDeckLintController(store)
                var now = 1_000L
                val controller = StudioInsightsController(lintController = lint, appPaths = paths, clockMillis = { now })
                val history = InsightsTrendStore(paths)
                suspend fun awaitSnapshots(count: Int) =
                    withTimeout(30_000) { while (history.list(store.document.id).size < count) delay(10) }

                controller.selectLevel(InsightsLevel.Structure)
                controller.checkDeck(this)
                awaitSnapshots(1)
                assertNull(controller.lastTrendDelta, "The first check has nothing to compare against")
                val first = history.list(store.document.id).single()
                assertEquals(InsightsTrend.ORIGIN_STUDIO, first.origin)
                assertEquals("structure", first.level)
                assertEquals(listOf("EMOJI_AS_ICON"), first.findings.map { it.code })

                // A cancelled check records nothing.
                now = 1_500L
                controller.checkDeck(this)
                controller.cancelActiveChecks()
                delay(200)
                assertEquals(1, history.list(store.document.id).size)

                store.edit { it.copy(slides = deck("Ship cleanly").slides) }
                now = 2_000L
                controller.checkDeck(this)
                awaitSnapshots(2)
                val delta = withTimeout(30_000) {
                    while (controller.lastTrendDelta == null) delay(10)
                    controller.lastTrendDelta!!
                }
                assertEquals(1_000L, delta.previousRecordedAtMillis)
                assertEquals(1, delta.resolvedCount)
                assertEquals(0, delta.newCount)
                assertEquals(1, delta.changedSlideCount)
                assertEquals("1 resolved since last check", InsightsTrend.summary(delta))

                // At All without a usable model the copy check cannot run, so nothing is recorded.
                controller.selectLevel(InsightsLevel.All)
                now = 3_000L
                controller.checkDeck(this)
                delay(500)
                assertEquals(2, history.list(store.document.id).size)

                controller.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a check that records no trend does not leave the summary of an older check, and a cancelled check does`() {
        val root = Files.createTempDirectory("studio-insights-old-trend")
        try {
            runBlocking {
                val paths = CiacolaAppPaths(
                    configDir = root.resolve("config"),
                    cacheDir = root.resolve("cache"),
                    logDir = root.resolve("logs"),
                    dataDir = root.resolve("data"),
                )
                val store = DeckDocumentStore(deck("🚀 Ship cleanly"), initialLoad = DeckLoadState.Loaded)
                val lint = DocumentDeckLintController(store)
                var now = 1_000L
                val controller = StudioInsightsController(lintController = lint, appPaths = paths, clockMillis = { now })
                try {
                    /** Checks the deck and waits for all that the check starts, the trend too. */
                    suspend fun check(cancel: Boolean = false) = coroutineScope {
                        now += 1_000L
                        controller.checkDeck(this)
                        if (cancel) controller.cancelActiveChecks()
                    }
                    controller.selectLevel(InsightsLevel.Structure)
                    check()
                    store.edit { it.copy(slides = deck("Ship cleanly").slides) }
                    check()
                    val resolved = assertNotNull(controller.lastTrendDelta)
                    assertEquals("1 resolved since last check", InsightsTrend.summary(resolved))

                    // A cancelled check leaves the findings of the last one, and so its summary.
                    check(cancel = true)
                    assertEquals(resolved, controller.lastTrendDelta)

                    // The emoji is back. At All without a model, the check finds it but records no trend.
                    store.edit { it.copy(slides = deck("🚀 Ship cleanly").slides) }
                    controller.selectLevel(InsightsLevel.All)
                    check()
                    assertEquals(listOf("EMOJI_AS_ICON"), lint.issues.map { it.code })
                    assertNull(controller.lastTrendDelta, "nothing was resolved since the last check")
                } finally {
                    controller.close()
                    lint.close()
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
