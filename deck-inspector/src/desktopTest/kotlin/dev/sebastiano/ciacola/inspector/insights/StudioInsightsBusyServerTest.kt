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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Rule

/** A server that is busy for a moment fails one `Check deck`, not every later one. */
class StudioInsightsBusyServerTest {
    @get:Rule
    val folders = TestFoldersRule()

    /** Flags every slide text as filler. While [isBusy], it answers the first model questions and refuses the rest. */
    private class BusyServer : SystemOneDecisionClient {
        private val battery = SlideCalibrationBatteryLoader.loadBundled()
        var isBusy = true
        var calibrationQuestions = 0

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse = error("Not called directly by evaluator")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            val check = battery.checkById(questionId)!!
            val item = battery.items.firstOrNull { it.checkId == questionId && it.toInput().toStateJson(check.inputKind) == state }
            if (item != null) calibrationQuestions++
            if (isBusy && calibrationQuestions > 3) throw SystemOneHttpException(503, "Service Unavailable")
            val problem = if (item != null) item.expected == Verdict.Fail else questionId == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER
            val probability = if (problem == check.problemWhenTrue) 0.92 else 0.08
            return AveragedAnswer.Noul(questionId, probability, List(samples) { probability })
        }

        override fun close() = Unit
    }

    private val deck = DeckDocument(
        id = "busy-server",
        title = "Busy server",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "body",
                        frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Certainly! Filler."), style = "body"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `Check deck works again when the server is no longer busy`() = runBlocking {
        val root = Files.createTempDirectory("ciacola-insights-busy-")
        folders.deleteAfterTest(root)
        val server = BusyServer()
        val lint = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        val insights = StudioInsightsController(
            lintController = lint,
            appPaths = CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            ),
            evaluatorFactory = { p, _ ->
                SystemOneInsightsEvaluator(client = server, verdictCache = InsightsVerdictCache(p), logger = InsightsLogger(p))
            },
        )
        try {
            insights.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            insights.selectLevel(InsightsLevel.All)
            insights.checkDeck(this)
            insights.awaitCopyCheckForTest()
            assertNotNull(insights.copyInsightsError)

            server.isBusy = false
            insights.checkDeck(this)
            insights.awaitCopyCheckForTest()
            assertNull(insights.copyInsightsError)
            assertTrue(lint.issues.any { it.source == DocumentLintSource.CopyInsight })

            // The model passed now, so the next check does not test it again.
            val asked = server.calibrationQuestions
            insights.checkDeck(this)
            insights.awaitCopyCheckForTest()
            assertNull(insights.copyInsightsError)
            assertEquals(asked, server.calibrationQuestions)
        } finally {
            insights.close()
            lint.close()
        }
    }
}
