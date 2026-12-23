package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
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
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.SlideStillRenderSession
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueBatteryLoader
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.inspector.visual.critique.VisualFixtureStillSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement

@OptIn(ExperimentalPathApi::class)
class StudioVisualCritiqueControllerTest {

    private val battery = VisualCritiqueBatteryLoader.loadBundled()

    private fun slide(id: String) = SlideSpec(
        id = id,
        title = id,
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id:body",
                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                text = TextPayload(value = RichTextValue.Plain("Text of $id"), style = "body"),
            ),
        ),
    )

    private val doc = DeckDocument(
        id = "visual-critique-controller-test",
        title = "Visual critique controller test",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark"),
            "light" to DeckThemeSpec(preset = "keynoteLight"),
        ),
        slides = listOf(slide("a"), slide("b"), slide("c")),
    )

    /** Records the themes it renders; each PNG is `deck:<slideId>` so the fake model can tell stills apart. */
    private inner class RecordingRenderer : SlideStillRendererFactory {
        val themes = CopyOnWriteArraySet<String>()

        override fun open(document: DeckDocument, themeName: String, width: Int, height: Int): SlideStillRenderSession {
            themes += themeName
            return object : SlideStillRenderSession {
                override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray =
                    "deck:${document.slides[sceneIndex].id}".toByteArray()

                override fun close() = Unit
            }
        }
    }

    /** Answers calibration correctly and reports no deck problems, holding deck questions until [gate] completes. */
    private inner class GatedClient(private val gate: CompletableDeferred<Unit>) : SystemOneDecisionClient {
        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            val (checkId, _) = request.questions.entries.single()
            val check = battery.checkById(checkId)!!
            val ids = request.images.orEmpty().map { url ->
                String(Base64.getDecoder().decode(url.removePrefix("data:image/png;base64,")))
            }
            // Calibration items share stills (style guide items differ only by their speaker notes).
            val item = battery.items.firstOrNull {
                it.checkId == checkId && it.slideIds == ids &&
                    check.stateJson(it.deckBrief, battery.calibrationStyleGuide, it.speakerNotes) == request.state
            }
            if (item == null) gate.await()
            val hasProblem = item?.expected == Verdict.Fail
            val pTrue = if (hasProblem == check.problemWhenTrue) 0.92 else 0.08
            return SystemOneResponse(model = "fake-clef", answers = mapOf(checkId to SystemOneAnswer.Noul(noul = pTrue)))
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

    /** Insights at `All` with a fake model, and the critique controller attached to it. */
    private fun controllers(
        root: Path,
        gate: CompletableDeferred<Unit>,
        renderer: RecordingRenderer,
    ): Triple<DocumentDeckLintController, StudioInsightsController, StudioVisualCritiqueController> {
        val paths = CiacolaAppPaths(
            configDir = root.resolve("config"),
            cacheDir = root.resolve("cache"),
            logDir = root.resolve("logs"),
            dataDir = root.resolve("data"),
        )
        val lint = DocumentDeckLintController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val insights = StudioInsightsController(lintController = lint, appPaths = paths)
        insights.updateBackendSettings(
            provider = InsightsProviderKind.Local,
            endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
            model = "clef-flash-local",
        )
        insights.selectLevel(InsightsLevel.All)

        val visual = StudioVisualCritiqueController(
            insights = insights,
            coordinator = SlideStillCaptureCoordinator(VisualCaptureStore(paths, doc.id), renderer),
            specimens = DeckSpecimenRegistry.Empty,
            deckFileProvider = { null },
            themeNameProvider = { "light" },
            evaluatorFactory = { p, _ ->
                VisualCritiqueEvaluator(
                    client = GatedClient(gate),
                    fixtureStills = VisualFixtureStillSource { b, _ -> b.referencedSlideIds.associateWith { it.toByteArray() } },
                    battery = battery,
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            },
        )
        insights.visualCritique = visual
        return Triple(lint, insights, visual)
    }

    @Test
    fun `critiques the theme Studio shows and stops cleanly when Insights leaves All`() {
        val root = Files.createTempDirectory("visual-critique-controller")
        try {
            runBlocking {
                val gate = CompletableDeferred<Unit>()
                val renderer = RecordingRenderer()
                val (lint, insights, visual) = controllers(root, gate, renderer)

                visual.start(this)
                withTimeout(30_000) { while (visual.state !is VisualCritiqueRunState.Critiquing) delay(10) }
                assertEquals(setOf("light"), renderer.themes)

                insights.selectLevel(InsightsLevel.Structure)
                assertEquals(VisualCritiqueRunState.Idle, visual.state)
                assertFalse(visual.isRunning)

                gate.complete(Unit)
                insights.selectLevel(InsightsLevel.All)
                assertTrue(visual.canRun)
                visual.start(this)
                withTimeout(30_000) { while (visual.isRunning) delay(10) }
                assertIs<VisualCritiqueRunState.Completed>(visual.state)
                assertEquals(0, (visual.state as VisualCritiqueRunState.Completed).findingCount)

                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * A cancel runs on the scope's thread. When the background thread writes the progress itself, a
     * cancel can land between its check of the run and its write, and the critique then looks as if it
     * runs for ever.
     */
    @Test
    fun `writes the progress of a critique on the thread that cancels it`() {
        val root = Files.createTempDirectory("visual-critique-progress")
        val writers = CopyOnWriteArraySet<Thread>()
        val states = CopyOnWriteArraySet<Any>()
        val onWrite = Snapshot.registerGlobalWriteObserver { written ->
            val value = (written as? State<*>)?.value
            if (value is VisualCritiqueRunState) {
                writers += Thread.currentThread()
                states += value::class
            }
        }
        try {
            runBlocking {
                val (lint, insights, visual) = controllers(root, CompletableDeferred(Unit), RecordingRenderer())
                visual.start(this)
                withTimeout(30_000) { while (visual.isRunning) delay(10) }
                assertIs<VisualCritiqueRunState.Completed>(visual.state)
                assertTrue(VisualCritiqueRunState.Critiquing::class in states, "progress still reaches the state: $states")
                assertEquals(setOf(Thread.currentThread()), writers.toSet())
                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            onWrite.dispose()
            root.deleteRecursively()
        }
    }
}
