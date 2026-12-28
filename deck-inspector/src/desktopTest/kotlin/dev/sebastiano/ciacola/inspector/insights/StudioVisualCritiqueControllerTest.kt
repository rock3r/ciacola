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
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.StructuralInsightRules
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.SlideStillRenderSession
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueBatteryLoader
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueCheckIds
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.inspector.visual.critique.VisualFixtureStillSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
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
    private inner class RecordingRenderer(private val broken: String? = null) : SlideStillRendererFactory {
        val themes = CopyOnWriteArraySet<String>()

        override fun open(document: DeckDocument, themeName: String, width: Int, height: Int): SlideStillRenderSession {
            themes += themeName
            return object : SlideStillRenderSession {
                override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray {
                    val id = document.slides[sceneIndex].id
                    check(id != broken) { "$id is broken" }
                    return "deck:$id".toByteArray()
                }

                override fun close() = Unit
            }
        }
    }

    /**
     * Answers calibration correctly, holding deck questions until [gate] completes. It then reports a
     * problem for each deck question when [deckHasProblems], or none.
     */
    private inner class GatedClient(
        private val gate: CompletableDeferred<Unit>,
        private val deckHasProblems: Boolean,
    ) : SystemOneDecisionClient {
        @Volatile
        var closed = false
            private set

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
            val hasProblem = if (item == null) deckHasProblems else item.expected == Verdict.Fail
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

        override fun close() {
            closed = true
        }
    }

    /** Insights at `All` with a fake model, and the critique controller attached to it. */
    private fun controllers(
        root: Path,
        gate: CompletableDeferred<Unit>,
        renderer: RecordingRenderer,
        deckHasProblems: Boolean = false,
        clients: MutableList<GatedClient> = CopyOnWriteArrayList(),
        assetFingerprints: (DeckDocument, Int) -> Map<String, String> = { _, _ -> emptyMap() },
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
            coordinator = SlideStillCaptureCoordinator(
                store = VisualCaptureStore(paths, doc.id),
                rendererFactory = renderer,
                assetFingerprints = assetFingerprints,
            ),
            specimens = DeckSpecimenRegistry.Empty,
            deckFileProvider = { null },
            themeNameProvider = { "light" },
            evaluatorFactory = { p, _ ->
                VisualCritiqueEvaluator(
                    client = GatedClient(gate, deckHasProblems).also { clients += it },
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

    @Test
    fun `changing the model stops a critique that runs with the old one`() {
        val root = Files.createTempDirectory("visual-critique-backend")
        try {
            runBlocking {
                val gate = CompletableDeferred<Unit>()
                val (lint, insights, visual) = controllers(root, gate, RecordingRenderer(), deckHasProblems = true)
                visual.start(this)
                withTimeout(30_000) { while (visual.state !is VisualCritiqueRunState.Critiquing) delay(10) }

                insights.updateBackendSettings(model = "another-model")
                assertFalse(visual.isRunning)
                assertEquals(VisualCritiqueRunState.Cancelled(byPresentMode = false), visual.state)

                gate.complete(Unit)
                delay(200)
                assertEquals(0, lint.issues.count { it.source == DocumentLintSource.VisualInsight })
                assertTrue(visual.canRun)

                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a slide that cannot be drawn is named and the others are critiqued`() {
        val root = Files.createTempDirectory("visual-critique-broken")
        try {
            runBlocking {
                val (lint, insights, visual) =
                    controllers(root, CompletableDeferred(Unit), RecordingRenderer(broken = "b"), deckHasProblems = true)
                visual.start(this)
                withTimeout(30_000) { while (visual.isRunning) delay(10) }
                assertEquals(listOf(2), assertIs<VisualCritiqueRunState.Completed>(visual.state).undrawnSlides)
                assertEquals(
                    setOf("a", "c"),
                    lint.issues.filter { it.source == DocumentLintSource.VisualInsight }.map { it.slideId }.toSet(),
                )
                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /** The status line in Hector's popup says how many findings the author gets to see in Issues. */
    @Test
    fun `counts the findings that Issues shows, without hidden ones and slides edited meanwhile`() {
        val root = Files.createTempDirectory("visual-critique-count")
        try {
            runBlocking {
                val gate = CompletableDeferred<Unit>()
                val (lint, insights, visual) = controllers(root, gate, RecordingRenderer(), deckHasProblems = true)
                lint.ignoreStore = InsightsIgnoreStore(root.resolve("deck.insights-ignores.json"), warn = {})
                fun shown() = lint.issues.count { it.source == DocumentLintSource.VisualInsight }
                suspend fun finishedCount(): Int {
                    withTimeout(30_000) { while (visual.isRunning) delay(10) }
                    return assertIs<VisualCritiqueRunState.Completed>(visual.state).findingCount
                }

                // Every slide changes while the model looks at the old pictures: no finding applies any more.
                visual.start(this)
                withTimeout(30_000) { while (visual.state !is VisualCritiqueRunState.Critiquing) delay(10) }
                assertTrue(
                    lint.store.edit("Edit every slide") { deck ->
                        deck.copy(slides = deck.slides.map { it.copy(nodes = it.nodes.map { node -> node.copy(opacity = 0.5) }) })
                    },
                )
                gate.complete(Unit)
                assertEquals(0, finishedCount())
                assertEquals(0, shown())

                visual.start(this)
                val all = finishedCount()
                assertTrue(all > 1, "the critique of the edited deck has findings")
                assertEquals(all, shown())

                val hidden = lint.issues.first { it.source == DocumentLintSource.VisualInsight }
                assertIs<InsightsIgnoreUpdateResult.Updated>(lint.hideInsight(hidden))
                visual.start(this)
                assertEquals(all - 1, finishedCount())
                assertEquals(all - 1, shown())

                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /** The critique repeats a problem in other words, and Hide means that the author does not want to read it. */
    @Test
    fun `a finding that repeats a hidden Insight is left out`() {
        val root = Files.createTempDirectory("visual-critique-hidden")
        try {
            runBlocking {
                val (lint, insights, visual) = controllers(root, CompletableDeferred(Unit), RecordingRenderer(), deckHasProblems = true)
                lint.ignoreStore = InsightsIgnoreStore(root.resolve("deck.insights-ignores.json"), warn = {})
                assertTrue(
                    lint.store.edit("Fill slide a") { deck ->
                        val full = deck.slides.first().nodes.map { node ->
                            node.copy(text = node.text!!.copy(value = RichTextValue.Plain(List(80) { "word" }.joinToString(" "))))
                        }
                        deck.copy(slides = listOf(deck.slides.first().copy(nodes = full)) + deck.slides.drop(1))
                    },
                )
                lint.startFullDeckAudit(this).join()
                val density = lint.issues.single { it.code == StructuralInsightRules.STAGE_DENSITY }
                assertIs<InsightsIgnoreUpdateResult.Updated>(lint.hideInsight(density))

                visual.start(this)
                withTimeout(30_000) { while (visual.isRunning) delay(10) }
                assertIs<VisualCritiqueRunState.Completed>(visual.state)
                assertEquals(
                    setOf("b", "c"),
                    lint.allIssues.filter { it.code == VisualCritiqueCheckIds.FOCAL_POINT }.map { it.slideId }.toSet(),
                )
                visual.close()
                insights.close()
                lint.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * Studio closes the controller when the author opens another deck. A second critique has all its
     * pictures already, so it reads the image files and goes on to the model without a point where the
     * cancel stops it. An evaluator made then has a network client that nothing closes.
     */
    @Test
    fun `a critique that runs while its deck closes leaves no open client`() {
        val root = Files.createTempDirectory("visual-critique-close")
        val reading = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val holdReads = AtomicBoolean(false)
        val clients = CopyOnWriteArrayList<GatedClient>()
        try {
            runBlocking {
                val (lint, insights, visual) = controllers(
                    root = root,
                    gate = CompletableDeferred(Unit),
                    renderer = RecordingRenderer(),
                    clients = clients,
                    assetFingerprints = { _, _ ->
                        if (holdReads.get()) {
                            reading.countDown()
                            goOn.await(30, TimeUnit.SECONDS)
                        }
                        emptyMap()
                    },
                )
                visual.start(this)
                withTimeout(30_000) { while (visual.isRunning) delay(10) }
                assertIs<VisualCritiqueRunState.Completed>(visual.state)
                assertEquals(1, clients.size)

                holdReads.set(true)
                // The scope ends only when the cancelled run is really over.
                coroutineScope {
                    visual.start(this)
                    withTimeout(30_000) { while (reading.count > 0) delay(10) }
                    visual.close()
                    goOn.countDown()
                }
                assertEquals(emptyList(), clients.filterNot { it.closed }, "clients that nothing closed")

                insights.close()
                lint.close()
            }
        } finally {
            goOn.countDown()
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
