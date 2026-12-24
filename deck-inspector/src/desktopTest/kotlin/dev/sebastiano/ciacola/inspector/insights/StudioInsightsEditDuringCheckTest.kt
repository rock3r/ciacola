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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Rule

/** A copy check that the author edits the deck under keeps its findings on the text that did not change. */
class StudioInsightsEditDuringCheckTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun slide(id: String, text: String) = SlideSpec(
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

    /** Flags every text as filler, passes calibration, and answers only once [gate] opens. */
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

    @Test
    fun `an edit during a deck check drops only the findings on the edited text`() = runBlocking {
        val root = Files.createTempDirectory("ciacola-insights-edit-during-check-")
        try {
            val paths = CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
            val doc = DeckDocument(
                id = "edit-during-check",
                title = "Edit during check",
                slides = listOf(slide("s1", "Certainly! Filler on slide 1."), slide("s2", "Certainly! Filler on slide 2.")),
            )
            val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
            val lint = DocumentDeckLintController(store)
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val controller = StudioInsightsController(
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
            controller.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            controller.selectLevel(InsightsLevel.All)
            controller.checkDeck(this)
            started.await()

            // While the model answers, the author rewrites slide 1 and adds a slide after it.
            assertTrue(
                store.edit("Rewrite slide 1") { deck ->
                    deck.copy(slides = listOf(slide("s1", "Direct concrete phrasing."), slide("new", "A new slide."), deck.slides[1]))
                },
            )
            gate.complete(Unit)
            controller.awaitCopyCheckForTest()

            val findings = lint.issues.filter { it.source == DocumentLintSource.CopyInsight }
            assertEquals(listOf("s2"), findings.map { it.slideId }.distinct())
            assertEquals(listOf(2), findings.map { it.slideIndex }.distinct(), "the finding is at the slide's place in the edited deck")

            controller.close()
            lint.close()
        } finally {
            folders.deleteAfterTest(root)
        }
    }
}
