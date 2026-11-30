package dev.sebastiano.ciacola.inspector.visual.critique

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.inspector.visual.ComposeSlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureBeats
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureRequest
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import java.nio.file.Files
import java.nio.file.Path

/** Capture cache directory name for the calibration fixture deck (never a real deck ID). */
const val VISUAL_CALIBRATION_FIXTURE_CACHE_ID: String = "_visual-calibration-fixture"

/**
 * Renders the bundled fixture deck in-process, exactly like deck stills, and caches the PNGs under
 * `CiacolaAppPaths.cacheDir/visual-critique/_visual-calibration-fixture/`. Only the first run (or a
 * fixture or renderer change) renders anything.
 */
class RenderedVisualFixtureStills(
    private val cacheDir: Path,
    private val rendererFactory: SlideStillRendererFactory = ComposeSlideStillRendererFactory(
        specimens = DeckSpecimenRegistry.Empty,
        assetsRootDir = null,
        fontsDir = null,
    ),
) : VisualFixtureStillSource {

    constructor(appPaths: CiacolaAppPaths) : this(
        cacheDir = VisualCaptureStore(appPaths, VISUAL_CALIBRATION_FIXTURE_CACHE_ID).deckDir,
    )

    override suspend fun stills(battery: VisualCritiqueBattery, fixtureDeckJson: String): Map<String, ByteArray> {
        val document = when (val decoded = DeckDocumentCodec.decode(fixtureDeckJson)) {
            is DeckDecodeResult.Success -> decoded.document
            is DeckDecodeResult.Failure -> error(
                "Visual calibration fixture deck is invalid: " +
                    decoded.errors.joinToString("; ") { "${it.code} at ${it.address}: ${it.message}" },
            )
            is DeckDecodeResult.ReadOnlyNewerFormat -> error("Visual calibration fixture deck: ${decoded.message}")
        }
        val coordinator = SlideStillCaptureCoordinator(VisualCaptureStore(cacheDir), rendererFactory)
        val result = coordinator.capture(
            document = document,
            request = VisualCaptureRequest(
                themeNames = listOf(battery.fixtureTheme),
                beats = VisualCaptureBeats.FinalBeat,
                includeNeighbors = false,
            ),
        )
        val wanted = battery.referencedSlideIds
        return result.allStills
            .filter { it.key.slideId in wanted }
            .associate { it.key.slideId to Files.readAllBytes(it.pngPath) }
    }
}
