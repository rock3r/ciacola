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
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import org.junit.Rule

/** `Check slide` leaves the copy check of the whole deck, and the findings on the other slides, alone. */
class StudioInsightsSlideCheckTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun slide(id: String, text: String = "Certainly! Filler on $id.") = SlideSpec(
        id = id,
        title = id,
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id-body",
                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                text = TextPayload(value = RichTextValue.Plain(text), style = "body"),
            ),
        ),
    )

    /** Flags every text as filler and passes calibration. It answers once [gate] opens. */
    private class GatedClient(private val started: CompletableDeferred<Unit>, private val gate: CompletableDeferred<Unit>) : SystemOneDecisionClient {
        private val battery = SlideCalibrationBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse = error("Not called directly by evaluator")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            started.complete(Unit)
            gate.await()
            val check = battery.checkById(questionId)
            val calibration = check?.let { c ->
                battery.items.firstOrNull { it.checkId == questionId && it.toInput().toStateJson(c.inputKind) == state }
            }
            val problem = if (calibration != null) calibration.expected == Verdict.Fail else questionId == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER
            val probability = if (problem == (check?.problemWhenTrue ?: true)) 0.92 else 0.08
            return AveragedAnswer.Noul(
                questionId = questionId,
                probability = probability,
                samples = List(samples) { probability },
                reportedModels = listOf(config.model),
            )
        }

        override fun close() = Unit
    }

    private class Studio(
        val scope: CoroutineScope,
        val store: DeckDocumentStore,
        val lint: DocumentDeckLintController,
        val insights: StudioInsightsController,
        val started: CompletableDeferred<Unit>,
        val gate: CompletableDeferred<Unit>,
    ) {
        fun slidesWithCopyFindings(): Set<String> =
            lint.issues.filter { it.source == DocumentLintSource.CopyInsight }.mapTo(HashSet()) { it.slideId }

        /** Starts `Check deck`, and waits until only its copy check still runs. `Check slide` is enabled from then on. */
        suspend fun startDeckCheck() {
            insights.checkDeck(scope)
            started.await()
            withTimeout(30_000) { while (lint.isAuditing) delay(10) }
            assertTrue(insights.isRunningCopyInsights)
        }
    }

    /** Insights at `All` with a model that works, on a deck where each of the three slides has filler. */
    private fun withStudio(test: suspend Studio.() -> Unit) = runBlocking {
        val root = Files.createTempDirectory("ciacola-insights-slide-check-")
        try {
            val paths = CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
            val document = DeckDocument(id = "slide-check", title = "Slide check", slides = listOf(slide("s1"), slide("s2"), slide("s3")))
            val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val insights = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                evaluatorFactory = { p, _ ->
                    SystemOneInsightsEvaluator(
                        client = GatedClient(started, gate),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            insights.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            insights.selectLevel(InsightsLevel.All)
            Studio(this, store, lint, insights, started, gate).test()
            insights.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(root)
        }
    }

    @Test
    fun `a slide check does not stop the copy check of the deck`() = withStudio {
        startDeckCheck()
        insights.checkSlide(scope, slideIndex = 1)
        gate.complete(Unit)
        insights.awaitCopyCheckForTest()
        assertEquals(setOf("s1", "s2", "s3"), slidesWithCopyFindings())
    }

    @Test
    fun `a slide check after an edit checks the new text and the rest of the deck`() = withStudio {
        startDeckCheck()
        // The running check has the old text of s2, so its findings there would be dropped.
        assertTrue(store.edit("Rewrite s2") { deck -> deck.copy(slides = listOf(deck.slides[0], slide("s2", "Certainly! Other filler."), deck.slides[2])) })
        insights.checkSlide(scope, slideIndex = 1)
        gate.complete(Unit)
        insights.awaitCopyCheckForTest()
        assertEquals(setOf("s1", "s2", "s3"), slidesWithCopyFindings())
    }

    @Test
    fun `a slide check without a model keeps the copy findings of the other slides`() = withStudio {
        gate.complete(Unit)
        insights.checkDeck(scope)
        insights.awaitCopyCheckForTest()
        assertEquals(setOf("s1", "s2", "s3"), slidesWithCopyFindings())

        insights.updateModel("")
        insights.checkSlide(scope, slideIndex = 1)
        assertEquals(setOf("s1", "s3"), slidesWithCopyFindings())
    }
}
