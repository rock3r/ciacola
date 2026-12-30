package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement

/**
 * Passes calibration, and reports a problem in the texts of the deck when [hasProblem] says so for the check
 * and what is sent. The first question completes [started], and no answer comes before [gate] is complete.
 */
internal class ScriptedCopyClient(
    val started: CompletableDeferred<Unit> = CompletableDeferred(),
    val gate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    private val hasProblem: (checkId: String, state: String) -> Boolean,
) : SystemOneDecisionClient {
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
        val problem = if (calibration != null) calibration.expected == Verdict.Fail else hasProblem(questionId, state.toString())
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

internal class InsightsStudio(
    val scope: CoroutineScope,
    val store: DeckDocumentStore,
    val lint: DocumentDeckLintController,
    val insights: StudioInsightsController,
) {
    fun copyFindings(): List<DocumentLintIssue> = lint.issues.filter { it.source == DocumentLintSource.CopyInsight }
}

internal fun testAppPaths(root: Path) = CiacolaAppPaths(
    configDir = root.resolve("config"),
    cacheDir = root.resolve("cache"),
    logDir = root.resolve("logs"),
    dataDir = root.resolve("data"),
)

/** Runs [test] with Insights at `All` on [document] and [client] as the model. */
internal fun withInsightsStudio(
    folders: TestFoldersRule,
    document: DeckDocument,
    client: ScriptedCopyClient,
    test: suspend InsightsStudio.() -> Unit,
) {
    val root = Files.createTempDirectory("ciacola-insights-studio-")
    folders.deleteAfterTest(root)
    runBlocking {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val lint = DocumentDeckLintController(store)
        val insights = StudioInsightsController(
            lintController = lint,
            appPaths = testAppPaths(root),
            evaluatorFactory = { paths, _ ->
                SystemOneInsightsEvaluator(client = client, verdictCache = InsightsVerdictCache(paths), logger = InsightsLogger(paths))
            },
        )
        try {
            insights.updateBackendSettings(
                provider = InsightsProviderKind.Local,
                endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
                model = "clef-flash-local",
            )
            insights.selectLevel(InsightsLevel.All)
            InsightsStudio(this, store, lint, insights).test()
        } finally {
            insights.close()
            lint.close()
        }
    }
}
