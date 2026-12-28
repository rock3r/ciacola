package dev.sebastiano.ciacola.capture

import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.document.StageSize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One capture job: still frames, contact sheets, motion strips, video clips and a loop check of one deck.
 *
 * The request is transport-neutral. The command-line tool builds it from flags, and any other
 * caller (for example a running Studio that reads it from a local socket) can send the same JSON.
 * All times are on the Studio Timeline's time axis, in milliseconds.
 */
@Serializable
data class CaptureRequest(
    /** Deck ID (for example `foundation`) or path to a `.deck.json` file. */
    val deck: String,
    /** Directory scanned for `*.deck.json` files when [deck] is an ID. `null` uses the default. */
    val decksDir: String? = null,
    val frames: List<FrameTarget> = emptyList(),
    val videos: List<VideoTarget> = emptyList(),
    val sheets: List<SheetTarget> = emptyList(),
    /** Size of a frame. Without both, frames take the shape of the deck's stage, inside 1280x720. */
    val width: Int? = null,
    val height: Int? = null,
    /** Theme name. `null` uses the deck's active theme. */
    val theme: String? = null,
    /** Output directory. `null` writes into a fresh temporary directory. */
    val outDir: String? = null,
    /** Also look for loops that jump when they start again. */
    val loopSeams: LoopSeamTarget? = null,
    val strips: List<StripTarget> = emptyList(),
) {
    /** The size this request gives, or `null` when it depends on the deck. */
    internal val givenSize: IntSize? get() = if (width == null && height == null) null else IntSize(width ?: 1280, height ?: 720)

    internal fun frameSize(stage: StageSize): IntSize = givenSize ?: defaultPictureSize(stage)
}

/**
 * One still frame.
 *
 * Set either [timeMs] (deck time) or [slide]. With [slide], [beat] picks the beat (default 0) and
 * [atMs] is the offset into the transition that leads into that beat. Without [atMs] the frame
 * shows the beat at rest. [loopMs] sets the loop clock (time since the slide started); without it
 * the loop clock follows the deck time. [pick] also reports what the frame shows at that point.
 */
@Serializable
data class FrameTarget(
    val slide: String? = null,
    val beat: Int? = null,
    val atMs: Int? = null,
    val timeMs: Int? = null,
    val loopMs: Long? = null,
    val pick: PickPoint? = null,
)

/**
 * One video clip. Use exactly one of these forms:
 * - [from] and [to]: from one beat at rest to another beat at rest;
 * - [fromMs] and [toMs]: a deck time range;
 * - [loopAt] and [loopDurationMs]: hold one beat at rest and play its loops for that long.
 */
@Serializable
data class VideoTarget(
    val from: SlideBeat? = null,
    val to: SlideBeat? = null,
    val fromMs: Int? = null,
    val toMs: Int? = null,
    val loopAt: SlideBeat? = null,
    val loopDurationMs: Int? = null,
    val fps: Int = 30,
)

/** A slide (ID, or 1-based number among non-skipped slides) and a 0-based beat. */
@Serializable
data class SlideBeat(val slide: String, val beat: Int = 0)

/** The outcome of a [CaptureRequest]: every file written, with where in the deck it shows. */
@Serializable
data class CaptureResult(
    val deckId: String,
    val theme: String,
    val width: Int,
    val height: Int,
    /** Absolute path of the output directory. */
    val outDir: String,
    /** Absolute path of `capture.json`, a copy of this result next to the files. */
    val manifest: String,
    /** Total length of the deck's Timeline, in milliseconds. */
    val timelineDurationMs: Int,
    val files: List<CaptureFile>,
    /** Only for a request with [CaptureRequest.loopSeams]. */
    val loopSeams: LoopSeamReport? = null,
)

@Serializable
data class CaptureFile(
    /** `png` or `mp4`. */
    val kind: String,
    /** Absolute path. */
    val path: String,
    /** Where the file starts (for a single frame, the only moment it shows). */
    val start: CaptureMoment,
    /** Where a video, a contact sheet or a motion strip ends. `null` for a single frame. */
    val end: CaptureMoment? = null,
    val fps: Int? = null,
    val frameCount: Int? = null,
    /** The grid and the tiles, only for the PNG of a contact sheet. */
    val sheet: SheetInfo? = null,
    /** How to read the picture, only for the PNG of a motion strip. */
    val strip: StripInfo? = null,
    /** What is at the point of [FrameTarget.pick], only for a frame that asked for it. */
    val pick: CapturePick? = null,
    /**
     * SHA-256 of the pixels of a single frame, as RGBA bytes row by row. The same moment of the same deck
     * gives the same value on the same machine. `null` for a contact sheet, a motion strip or a video.
     */
    val pixelHash: String? = null,
)

@Serializable
data class CaptureMoment(
    /** 1-based number among non-skipped slides. */
    val slideNumber: Int,
    val slideId: String,
    /** 0-based beat: the beat at rest, or the beat the transition leads into. */
    val beat: Int,
    /** `rest` or `transition`. */
    val phase: String,
    /** Offset into the transition that leads into [beat]. `null` at rest. */
    val atMs: Int? = null,
    /** Length of the transition that leads into [beat]. */
    val transitionMs: Int,
    /** Deck time on the Studio Timeline. */
    val timeMs: Int,
    /** Loop clock: time since the slide started. */
    val loopMs: Long,
)

/** JSON encoding for [CaptureRequest] and [CaptureResult]. */
object CaptureJson {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    fun encodeRequest(request: CaptureRequest): String = json.encodeToString(CaptureRequest.serializer(), request)

    fun decodeRequest(text: String): CaptureRequest = json.decodeFromString(CaptureRequest.serializer(), text)

    fun encodeResult(result: CaptureResult): String = json.encodeToString(CaptureResult.serializer(), result)

    fun decodeResult(text: String): CaptureResult = json.decodeFromString(CaptureResult.serializer(), text)
}
