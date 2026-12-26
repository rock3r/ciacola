package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.SpeakerStyleGuide
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.lint.DeckBriefResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckVisualInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.visual.ComposeSlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureRequest
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import java.nio.file.Path

/**
 * Headless `--visual-critique` for `:deck:lintDeck`: renders the deck's stills in one theme, gates
 * the configured model on the visual calibration battery, and returns deduplicated
 * `VisualInsight` findings (including fit with [styleGuide]), exactly like Hector's
 * **Visual critique…**.
 */
internal object DeckVisualCritiqueCli {

    private val defaultEvaluatorFactory: (CiacolaAppPaths) -> VisualCritiqueEvaluator =
        { paths -> VisualCritiqueEvaluator(appPaths = paths) }

    /** Overridable in tests to avoid network calls and in-process rendering. */
    internal var evaluatorFactory: (CiacolaAppPaths) -> VisualCritiqueEvaluator = defaultEvaluatorFactory

    /** Overridable in tests to avoid in-process rendering of the deck. */
    internal var rendererFactoryOverride: SlideStillRendererFactory? = null

    fun resetForTests() {
        evaluatorFactory = defaultEvaluatorFactory
        rendererFactoryOverride = null
    }

    suspend fun critique(
        entry: DeckEntry,
        source: DeckSource,
        decksDir: Path?,
        document: DeckDocument,
        themeName: String?,
        config: InsightsConfig,
        mechanicalIssues: List<DocumentLintIssue>,
        slideIndices0Based: List<Int>?,
        ignoreStore: InsightsIgnoreStore?,
        styleGuide: SpeakerStyleGuide? = null,
        appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    ): List<DocumentLintIssue> {
        val theme = themeName ?: DocumentThemeResolver.resolveActiveThemeName(document)
        val assetsRootDir = when (source) {
            is DeckSource.File -> (source.assetsDir ?: source.file.toAbsolutePath().normalize().parent)?.toString()
            is DeckSource.Resource -> entry.assetsResourceDir
        }
        val fontsDir = resolveDeckFontsDir(source) ?: decksDir?.toString()
        val deckFile = (source as? DeckSource.File)?.file
        val deckDir = deckFile?.parent ?: decksDir
        val assetsDir = (source as? DeckSource.File)?.assetsDir
        // Only used for its asset fingerprint cache, so changed image files bust cached stills.
        return DocumentDeckLintEngine(specimens = entry.specimens).use { fingerprintEngine ->
            val assetFingerprints = { doc: DeckDocument, slideIndex: Int ->
                fingerprintEngine.computeAssetFingerprints(deckDir, doc, slideIndex, assetsDir = assetsDir)
            }
            val renderer = rendererFactoryOverride
                ?: ComposeSlideStillRendererFactory(entry.specimens, assetsRootDir, fontsDir)
            val coordinator = SlideStillCaptureCoordinator(
                store = VisualCaptureStore(appPaths, document.id),
                rendererFactory = renderer,
                specimens = entry.specimens,
                assetFingerprints = assetFingerprints,
            )
            val capture = coordinator.capture(document, VisualCaptureRequest(themeNames = listOf(theme)))
            val targets = slideIndices0Based?.mapNotNullTo(HashSet()) { document.slides.getOrNull(it)?.id }
            val playing = document.slides.filterNot { it.skipped }
            for ((still, reason) in capture.failed) {
                if (targets != null && still.slideId !in targets) continue
                val number = playing.indexOfFirst { it.id == still.slideId } + 1
                System.err.println("Warning: The visual critique skipped slide $number (${still.slideId}), which could not be drawn: $reason")
            }
            evaluatorFactory(appPaths).use { evaluator ->
                val calibration = evaluator.calibrate(config)
                if (!calibration.passed) {
                    throw SystemOneCalibrationException(
                        calibrationResult = calibration,
                        message = "Configured SystemOne model failed visual calibration: " +
                            (calibration.failureReason ?: "accuracy below floor"),
                    )
                }
                DocumentDeckVisualInsights.evaluate(
                    document = document,
                    themeName = theme,
                    stills = capture.allStills,
                    config = config,
                    evaluator = evaluator,
                    specimens = entry.specimens,
                    deckBrief = DeckBriefResolver.resolve(deckFile, document.id),
                    styleGuide = styleGuide?.criticExcerpt,
                    mechanicalIssues = mechanicalIssues,
                    targetSlideIds = targets,
                    ignoreStore = ignoreStore,
                    assetFingerprints = { _, index -> capture.assetFingerprints[index].orEmpty() },
                )
            }
        }
    }
}
