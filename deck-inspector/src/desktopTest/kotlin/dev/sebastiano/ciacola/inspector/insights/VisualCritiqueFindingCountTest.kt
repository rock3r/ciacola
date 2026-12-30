package dev.sebastiano.ciacola.inspector.insights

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
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.SlideStillRenderSession
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueBatteryLoader
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.inspector.visual.critique.VisualFixtureStillSource
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Rule

/** The status line of a finished critique says how many findings Issues shows, also after Hide and Unhide. */
class VisualCritiqueFindingCountTest {
    @get:Rule
    val folders = TestFoldersRule()

    private val battery = VisualCritiqueBatteryLoader.loadBundled()

    private val deck = DeckDocument(
        id = "visual-count",
        title = "Visual count",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf("a", "b", "c").map { id ->
            SlideSpec(
                id = id,
                nodes = listOf(
                    NodeSpec(
                        id = "$id:body",
                        frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Text of $id"), style = "body"),
                    ),
                ),
            )
        },
    )

    /** Each picture is `deck:<slideId>`, so that the model can tell it from a calibration picture. */
    private object NameRenderer : SlideStillRendererFactory {
        override fun open(document: DeckDocument, themeName: String, width: Int, height: Int): SlideStillRenderSession =
            object : SlideStillRenderSession {
                override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray = "deck:${document.slides[sceneIndex].id}".toByteArray()

                override fun close() = Unit
            }
    }

    /** Passes calibration and reports a problem for every question about the deck. */
    private inner class ProblemClient : SystemOneDecisionClient {
        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            val checkId = request.questions.keys.single()
            val check = battery.checkById(checkId)!!
            val ids = request.images.orEmpty().map { String(Base64.getDecoder().decode(it.removePrefix("data:image/png;base64,"))) }
            val item = battery.items.firstOrNull {
                it.checkId == checkId && it.slideIds == ids &&
                    check.stateJson(it.deckBrief, battery.calibrationStyleGuide, it.speakerNotes) == request.state
            }
            val hasProblem = item == null || item.expected == Verdict.Fail
            val probability = if (hasProblem == check.problemWhenTrue) 0.92 else 0.08
            return SystemOneResponse(model = "fake-clef", answers = mapOf(checkId to SystemOneAnswer.Noul(noul = probability)))
        }

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer = error("Visual critique must send images through ask()")

        override fun close() = Unit
    }

    @Test
    fun `the count of a finished critique follows Hide and Unhide`() {
        val root = Files.createTempDirectory("ciacola-visual-count-")
        folders.deleteAfterTest(root)
        val paths = testAppPaths(root)
        runBlocking {
            val lint = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
            lint.ignoreStore = InsightsIgnoreStore(root.resolve("deck.insights-ignores.json"), warn = {})
            val insights = StudioInsightsController(lintController = lint, appPaths = paths)
            insights.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            insights.selectLevel(InsightsLevel.All)
            val visual = StudioVisualCritiqueController(
                insights = insights,
                coordinator = SlideStillCaptureCoordinator(
                    store = VisualCaptureStore(paths, deck.id),
                    rendererFactory = NameRenderer,
                    assetFingerprints = { _, _ -> emptyMap() },
                ),
                specimens = DeckSpecimenRegistry.Empty,
                deckFileProvider = { null },
                evaluatorFactory = { p, _ ->
                    VisualCritiqueEvaluator(
                        client = ProblemClient(),
                        fixtureStills = VisualFixtureStillSource { b, _ -> b.referencedSlideIds.associateWith { it.toByteArray() } },
                        battery = battery,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                },
            )
            fun count() = assertIs<VisualCritiqueRunState.Completed>(visual.state).findingCount
            try {
                coroutineScope { visual.start(this) }
                val all = lint.issues.count { it.source == DocumentLintSource.VisualInsight }
                assertTrue(all > 1, "the critique has findings")
                assertEquals(all, count())

                val finding = lint.issues.first { it.source == DocumentLintSource.VisualInsight }
                assertIs<InsightsIgnoreUpdateResult.Updated>(lint.hideInsight(finding))
                assertEquals(all - 1, count())
                assertTrue(lint.unhideInsight(finding))
                assertEquals(all, count())
            } finally {
                visual.close()
                insights.close()
                lint.close()
            }
        }
    }
}
