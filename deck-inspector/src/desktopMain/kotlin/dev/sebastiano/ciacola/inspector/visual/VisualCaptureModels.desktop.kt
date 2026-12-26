package dev.sebastiano.ciacola.inspector.visual

import dev.sebastiano.ciacola.document.StageSize
import kotlin.math.ceil
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** Format version of the persisted [VisualCaptureManifest]; a mismatch discards the old manifest. */
const val CURRENT_VISUAL_CAPTURE_FORMAT_VERSION: Int = 1

/** Default still render size, matching `:deck:renderSlides`. */
const val DEFAULT_VISUAL_CAPTURE_WIDTH: Int = 1280
const val DEFAULT_VISUAL_CAPTURE_HEIGHT: Int = 720

/** Which beats of each slide a visual capture renders. */
enum class VisualCaptureBeats {
    /** Only the fully built final beat of each slide (the default for holistic critique). */
    FinalBeat,

    /** Every beat of each slide. */
    AllBeats,
}

/** Stable identity of one captured still: a slide beat rendered in one theme. */
@Serializable
data class SlideStillKey(
    val slideId: String,
    val beatIndex: Int,
    val themeName: String,
)

/** One slide beat the planner wants rendered, with the content hash it will be stored under. */
data class VisualCaptureTarget(
    val key: SlideStillKey,
    /** Index of the slide in `DeckDocument.slides` (skipped slides included). */
    val documentSlideIndex: Int,
    /** Index of the slide among non-skipped slides, matching `Storyboard.Index.sceneIndex`. */
    val sceneIndex: Int,
    val contentHash: String,
)

/** A persisted still and the slide content hash it was rendered from. */
@Serializable
data class VisualCaptureEntry(
    val key: SlideStillKey,
    val contentHash: String,
    /** PNG file name, relative to the deck's capture directory. */
    val png: String,
    val capturedAtEpochMs: Long,
)

/** Persisted record of the last visual capture for one deck, under `CiacolaAppPaths.cacheDir`. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class VisualCaptureManifest(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_VISUAL_CAPTURE_FORMAT_VERSION,
    val deckId: String,
    val width: Int,
    val height: Int,
    val entries: List<VisualCaptureEntry> = emptyList(),
) {
    fun entryFor(key: SlideStillKey): VisualCaptureEntry? = entries.firstOrNull { it.key == key }
}

/**
 * Incremental capture plan.
 *
 * - [toCapture]: stills whose slide content hash changed since the last capture, or whose PNG is
 *   missing, in deck order.
 * - [reused]: stills whose persisted PNG still matches the current content hash.
 * - [critiqueSlideIds]: slides a critique pass should look at, in deck order: every changed slide
 *   plus its immediate non-skipped neighbours, so cross-slide pacing has context. Neighbour stills
 *   come from [reused] when unchanged.
 */
data class VisualCapturePlan(
    val toCapture: List<VisualCaptureTarget>,
    val reused: List<VisualCaptureEntry>,
    val changedSlideIds: List<String>,
    val critiqueSlideIds: List<String>,
)

/** Input for one capture run. The stills have the shape of the deck's stage and fit in [width] by [height]. */
data class VisualCaptureRequest(
    val themeNames: List<String>,
    val width: Int = DEFAULT_VISUAL_CAPTURE_WIDTH,
    val height: Int = DEFAULT_VISUAL_CAPTURE_HEIGHT,
    val beats: VisualCaptureBeats = VisualCaptureBeats.FinalBeat,
    val includeNeighbors: Boolean = true,
) {
    init {
        require(width > 0 && height > 0) { "Capture size must be positive, got ${width}x$height" }
    }

    /** This request with the largest size in it that has the shape of [stage], so that the slide fills its still. */
    fun shapedLike(stage: StageSize): VisualCaptureRequest {
        val scale = minOf(width.toDouble() / stage.width, height.toDouble() / stage.height)
        // Rounded up, as the stage does when it fits a slide in a space.
        fun fit(side: Int, limit: Int) = ceil(side * scale - 1e-6).toInt().coerceIn(1, limit)
        return copy(width = fit(stage.width, width), height = fit(stage.height, height))
    }
}

/** A still available on disk for a critique pass. */
data class CapturedStill(
    val key: SlideStillKey,
    val contentHash: String,
    val pngPath: java.nio.file.Path,
    /** `true` when this run rendered it, `false` when it was reused from the previous capture. */
    val freshlyCaptured: Boolean,
)

/** Result of a capture run. */
data class VisualCaptureResult(
    val plan: VisualCapturePlan,
    /** Stills for every slide in [VisualCapturePlan.critiqueSlideIds], in deck order. */
    val critiqueStills: List<CapturedStill>,
    val capturedCount: Int,
    val reusedCount: Int,
    /** Stills for every requested slide beat and theme, in deck order, whether changed or not. */
    val allStills: List<CapturedStill> = critiqueStills,
    /** Asset fingerprints per document slide index, as read when the stills were planned. */
    val assetFingerprints: Map<Int, Map<String, String>> = emptyMap(),
    /** The stills that could not be drawn, each with the reason. [allStills] does not have them. */
    val failed: Map<SlideStillKey, String> = emptyMap(),
)

/** Observable progress of a capture run. */
sealed interface VisualCaptureState {
    data object Idle : VisualCaptureState

    data class Running(val done: Int, val total: Int) : VisualCaptureState

    data class Completed(val result: VisualCaptureResult) : VisualCaptureState

    /** Cancelled by the user or by entering Present mode; [done] stills were kept. */
    data class Cancelled(val done: Int, val byPresentMode: Boolean) : VisualCaptureState

    data class Failed(val message: String) : VisualCaptureState
}
