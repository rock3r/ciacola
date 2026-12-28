package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.PathTrimState
import dev.sebastiano.ciacola.effects.v2.StageTravel
import dev.sebastiano.ciacola.theme.DeckTheme

/**
 * Platform-independent description of how a document `text` node should be rendered on the current
 * frame (bridging `commonMain` motion evaluation to `desktopMain` `MagicTextV2Renderer`).
 */
@Immutable
sealed interface DocumentTextRenderState {
    /**
     * Resting paragraph: single `drawText(wholeLayout)`.
     *
     * [axesInFlight] marks a payload whose `axes` are part way through a whole-run interpolation
     * (a `change` build or a Magic Move). The platform renderer may then lay the text out without
     * those axes and draw its glyphs at the interpolated coordinates, instead of building a font
     * family for every step.
     */
    @Immutable
    data class Rest(
        val payload: TextPayload,
        val characterDeliveryNode: Boolean = false,
        val axesInFlight: Boolean = false,
    ) : DocumentTextRenderState

    /**
     * Active morph between [from] and [to] at [elapsedMs] using [schedule].
     *
     * [fromFit] and [toFit] are the frames that "Shrink text to fit" fits each side to, or `null` for
     * a side that keeps its authored size. They are the frames at the two ends of the morph, not the
     * moving one, so each side is fitted once and the last frame matches the text at rest.
     *
     * [restIfSameFit] is set when the text is the same on both sides and only its fit can differ. When
     * both sides fit at the same size, the text renders in that resting state and does not morph.
     */
    @Immutable
    data class Morph(
        val from: TextPayload,
        val to: TextPayload,
        val by: MorphBy,
        val pruneStopwords: Boolean,
        val schedule: PieceSchedule?,
        val totalDurationMs: Int,
        val elapsedMs: Float,
        val moveCurve: CurveV2,
        val interpolateLayoutSize: Boolean,
        val fromMinWidthPx: Int = 0,
        val toMinWidthPx: Int = 0,
        val fromMaxWidthPx: Int = Int.MAX_VALUE,
        val toMaxWidthPx: Int = Int.MAX_VALUE,
        val fromMaxWidthIsInner: Boolean = false,
        val toMaxWidthIsInner: Boolean = false,
        val characterDeliveryNode: Boolean = false,
        val clockSegment: DocSegment? = null,
        val trackStartMs: Int = 0,
        val fromFit: TextFitFrame? = null,
        val toFit: TextFitFrame? = null,
        val restIfSameFit: Rest? = null,
        val digits: MorphDigits? = null,
        /** Steps per second of the build; [elapsedMs] is already the time of a step. */
        val fps: Int? = null,
    ) : DocumentTextRenderState

    /** Piece-level build (enter/exit/emphasis) on unchanged text (`word`, `character`, `paragraph`). */
    @Immutable
    data class Build(
        val payload: TextPayload,
        val by: DeliveryBy,
        val effectId: String,
        val kind: EffectBuildKind,
        val args: EffectArgs,
        val curve: CurveV2?,
        val schedule: PieceSchedule?,
        val totalDurationMs: Int,
        val elapsedMs: Float,
        val characterDeliveryNode: Boolean = false,
        val clockSegment: DocSegment? = null,
        val trackStartMs: Int = 0,
        /** Steps per second of the build; [elapsedMs] is already the time of a step. */
        val fps: Int? = null,
        /** See [dev.sebastiano.ciacola.effects.v2.EffectEvalContext.stageTravel]. */
        val stageTravel: StageTravel? = null,
    ) : DocumentTextRenderState
}

/**
 * The frame that "Shrink text to fit" fits a text to: [height] in document units and [widthPx], both
 * with the surface padding included. A `null` [widthPx] uses the width the text view wraps at.
 */
@Immutable
data class TextFitFrame(val widthPx: Int?, val height: Double)

/**
 * Samples an SVG path data string at arc-length fraction [fraction] in `[0, 1]` and returns the
 * displacement relative to the path's starting point (`pos(fraction * len) - pos(0)`), in
 * document coordinates (used by `Build.Change.path`).
 */
expect fun sampleSvgPathOffset(pathData: String, fraction: Float): Offset

/**
 * Remembers an opaque platform font resolver handle (on desktop: `DeckFontResolver`) keyed on
 * `document.fonts`, `fontsDir` and [extraFontDirs], which are searched before `fontsDir`.
 */
@Composable
expect fun rememberDocumentFontResolverHandle(
    document: DeckDocument,
    fontsDir: String?,
    extraFontDirs: List<String> = emptyList(),
): Any?

/**
 * Resolves [familyName] against [fontResolverHandle] onto [style], clamping weights to loaded
 * faces when available and applying static variable font [axes] coordinates.
 */
expect fun resolveDocumentFontStyle(
    fontResolverHandle: Any?,
    familyName: String?,
    style: TextStyle,
    axes: Map<String, Double> = emptyMap(),
): TextStyle

/**
 * Default coordinates, keyed by axis tag, of the variable font axes [familyName] declares through
 * [fontResolverHandle]; empty for static or unknown fonts.
 */
expect fun documentFontAxisDefaults(
    fontResolverHandle: Any?,
    familyName: String?,
    italic: Boolean,
): Map<String, Double>

/**
 * Applies a full [LayerState] (including blur, colorMatrix, Wipe/Iris clip). With [fadeUnbounded],
 * the alpha does not cut off content outside the node frame (see [unboundedFade]). [overflow] grows
 * the layer by what the node draws past its frame, so a translucent or filtered frame keeps it.
 */
expect fun Modifier.applyDocumentLayerState(
    state: LayerState,
    fadeUnbounded: Boolean = false,
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
): Modifier

/** Deferred [applyDocumentLayerState] reading [stateProvider] inside layer/draw scopes. */
expect fun Modifier.applyDocumentLayerState(
    fadeUnbounded: Boolean = false,
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
    stateProvider: () -> LayerState,
): Modifier

/** Applies a Content-tier SkSL shader (`trace`, `sparkle`, `shimmer`) on platforms that support it. */
expect fun Modifier.applyDocumentContentEffect(
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    args: EffectArgs,
    reducedMotion: Boolean,
): Modifier

/**
 * Deferred [applyDocumentContentEffect] reading [effectProvider] inside `graphicsLayer`. When [ink]
 * is given, the effect sweeps across the content's measured ink rather than the whole frame.
 * [overflow] grows the effect's layer by what the node draws past its frame, so it is not cut off.
 * With [measuresInk] off, the effect reads [ink] and leaves the measuring to another effect of the node.
 */
expect fun Modifier.applyDocumentContentEffect(
    effectProvider: () -> ContentEffectInvocation?,
    reducedMotion: Boolean,
    ink: ContentEffectInk? = null,
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
    measuresInk: Boolean = true,
): Modifier

/** Renders a document `text` node via `DeckTextRenderer` (`MagicTextV2Renderer`) with deferred content and optional `surface` framing. */
@Composable
expect fun DocumentTextPayloadView(
    renderState: () -> DocumentTextRenderState,
    surface: SurfaceSpec?,
    document: DeckDocument,
    theme: DeckTheme,
    colorResolver: DocumentColorResolver,
    fontResolverHandle: Any?,
    density: Density,
    reducedMotion: Boolean,
    deckId: String,
    assetsRootDir: String?,
    maxWidthPx: Int,
    modifier: Modifier,
    surfaceProvider: (() -> SurfaceSpec?)? = null,
    maxWidthPxProvider: (() -> Int)? = null,
    /** Where the text sits inside a text area's frame; `null` keeps it at the top, as before. */
    verticalAlign: Alignment.Vertical? = null,
    /**
     * For a text area that shrinks its text to fit: the frame height, in document units, that the
     * text must fit in, at rest and while a build plays. `null` renders the text at its authored
     * size. A text morph carries its own two frames ([DocumentTextRenderState.Morph.fromFit]).
     */
    autofitHeight: Double? = null,
    /**
     * The live [autofitHeight], read each time the text is fitted, for a node with a change build.
     * When set, it replaces [autofitHeight]: a change build that changes the frame height, or
     * turns the area into a box, refits the text while it plays.
     */
    autofitHeightProvider: (() -> Double?)? = null,
    /** Fades what [surface] paints, read while drawing, for a text that a build plays by pieces. */
    surfaceAlphaProvider: (() -> Float)? = null,
)

/**
 * The vertical alignment of a text area's text, or `null` for the top: the default, which adds no
 * modifier so existing text renders exactly as before. Text boxes hug their text and need none.
 */
fun TextPayload.textAreaVerticalAlignment(): Alignment.Vertical? = when {
    isTextBox -> null
    verticalAlign == TextVerticalAligns.MIDDLE -> Alignment.CenterVertically
    verticalAlign == TextVerticalAligns.BOTTOM -> Alignment.Bottom
    else -> null
}

/**
 * How far below the top of its [space] a text area draws its text, [textHeight] tall: 0 for the top.
 * Both heights leave out the surface padding, or both include it. Text taller than its space starts at
 * the top, whatever its alignment, because the stage never lays text out taller than its frame.
 */
fun TextPayload.textAreaTop(textHeight: Int, space: Int): Int {
    val align = textAreaVerticalAlignment() ?: return 0
    val room = space.coerceAtLeast(0)
    return align.align(textHeight.coerceAtMost(room), room)
}

/** The bias of a text's vertical placement in its frame: -1 at the top, 0 in the middle, 1 at the bottom. */
internal fun TextPayload?.textAreaVerticalBias(): Float = when {
    this == null || isTextBox -> -1f
    verticalAlign == TextVerticalAligns.MIDDLE -> 0f
    verticalAlign == TextVerticalAligns.BOTTOM -> 1f
    else -> -1f
}

/**
 * The vertical alignment of [text], read at layout time. A change build that changes `verticalAlign`
 * moves the text evenly from one place to the other ([TextPayload.verticalBias]). One that turns a text
 * area into a text box moves the text on the frame it applies, not when the step settles. A text box,
 * or no text, aligns to the top, which places the text as no alignment does.
 */
internal fun liveTextVerticalAlignment(text: () -> TextPayload?): Alignment.Vertical =
    Alignment.Vertical { size, space ->
        val payload = text()
        val align = payload?.verticalBias?.let { BiasAlignment.Vertical(it) } ?: payload?.textAreaVerticalAlignment() ?: Alignment.Top
        align.align(size, space)
    }

/**
 * The vertical alignment of a text that Magic Move carries from [from] to [to]. When both ends sit
 * the same way, this is the plain alignment of [to] (`null` for the top). Otherwise the placement
 * moves from the source alignment at progress 0 to the destination alignment at progress 1, so the
 * text does not jump on the first frame. [progress] is read at layout time, so the move only
 * re-places the text.
 */
internal fun travellingTextVerticalAlignment(
    from: TextPayload?,
    to: TextPayload?,
    progress: () -> Float,
): Alignment.Vertical? {
    val fromBias = from.textAreaVerticalBias()
    val toBias = to.textAreaVerticalBias()
    if (fromBias == toBias) return (to ?: from)?.textAreaVerticalAlignment()
    return Alignment.Vertical { size, space ->
        val p = progress().coerceIn(0f, 1f)
        BiasAlignment.Vertical(fromBias + (toBias - fromBias) * p).align(size, space)
    }
}

/** Renders a document `shape` node (`rect`, `ellipse`, `line`, `path`) with optional Path-tier `lineDraw`. */
@Composable
expect fun DocumentShapePayloadView(
    payload: ShapePayload,
    colorResolver: DocumentColorResolver,
    density: Density,
    deckId: String,
    assetsRootDir: String?,
    pathTrim: PathTrimState?,
    modifier: Modifier,
    shapeReferenceSize: Size? = null,
    payloadProvider: (() -> ShapePayload)? = null,
    pathTrimProvider: (() -> PathTrimState?)? = null,
    shapeReferenceSizeProvider: (() -> Size?)? = null,
)

/**
 * Clip playback binding of an `image` node whose source may be an animated GIF/WebP.
 *
 * @property payload the node's image payload resolved at the current beat.
 * @property builds the node's raw builds (its `playback` builds drive the playhead).
 * @property retainKey session-unique key of the node's playhead.
 * @property beat the beat whose playback state is shown, or `null` when the node's slide is not
 *   the one the clock is on.
 * @property live the clip plays (an animated `Present` mount); otherwise only the poster frame shows.
 * @property present the node is shown at [beat]; a hidden node holds its frame and takes no clicks.
 * @property scrubbable hovering shows the progress bar and clicking or dragging seeks (show mode).
 * @property mirrorOf session whose playhead for [retainKey] a non-live mount shows instead of the
 *   poster (the presenter's `Current` preview, magicMove overlays carrying a playing clip).
 * @property waitsOnPoster the poster shows even when [mirrorOf] has a playhead: the clip belongs to a
 *   slide that is still arriving.
 * @property change the two images that the node changes between now, or `null` when it keeps its image.
 */
@Immutable
data class DocumentImagePlayback(
    val payload: ImagePayload,
    val builds: List<Build>,
    val retainKey: String,
    val session: RenderSession,
    val beat: Int?,
    val live: Boolean,
    val present: Boolean,
    val scrubbable: Boolean,
    val mirrorOf: RenderSession? = null,
    val waitsOnPoster: Boolean = false,
    val change: DocumentImageChange? = null,
)

/**
 * The two images of a node during a `change` build or a `magicMove`.
 *
 * @property slideId the slide whose clip playheads the node shows.
 * @property nodeId the node's id on [slideId].
 * @property incomingArrives [incoming] belongs to the next slide, so a new clip has not started yet.
 */
@Immutable
data class DocumentImageChange(
    val outgoing: ImagePayload,
    val incoming: ImagePayload,
    val slideId: String,
    val nodeId: String,
    val incomingArrives: Boolean,
)

/**
 * Renders a document `image` node (raster PNG/JPG/WebP or vector `.svg`) with `fit` and `tint`.
 * Animated GIF/WebP sources play when [playback] is live and otherwise show their poster frame.
 */
@Composable
expect fun DocumentImagePayloadView(
    deckId: String,
    src: String,
    fit: String,
    tint: Color?,
    assetsRootDir: String?,
    modifier: Modifier,
    playback: DocumentImagePlayback? = null,
    payloadProvider: (() -> ImagePayload)? = null,
    colorResolver: DocumentColorResolver? = null,
)

/** Renders a `Fill.Image` background fill inside a slide, container, or shape. */
@Composable
expect fun DocumentImageFillView(
    deckId: String,
    src: String,
    fit: String,
    tint: Color?,
    assetsRootDir: String?,
    modifier: Modifier,
)

/** Resolves a cached [Painter] (raster or SVG) for [src] inside a draw scope without recomposing. */
internal expect fun loadDocumentImagePainter(
    deckId: String,
    src: String,
    assetsRootDir: String?,
): Painter?

/** Goes up each time the file of [src] is reloaded: what was loaded before is then out of date. */
internal expect fun documentImageVersion(deckId: String, src: String, assetsRootDir: String?): IntState

/**
 * Renders a document `connector` node between registered anchors with optional Path-tier `lineDraw`.
 * With an [elementId], it reports the line it draws to the stage inspection registry.
 * [restDirections] says where its elements rest before and after the movement that plays now, if one does.
 */
@Composable
expect fun DocumentConnectorPayloadView(
    payload: ConnectorPayload,
    colorResolver: DocumentColorResolver,
    density: Density,
    pathTrim: PathTrimState?,
    modifier: Modifier,
    pathTrimProvider: (() -> PathTrimState?)? = null,
    payloadProvider: (() -> ConnectorPayload)? = null,
    elementId: String? = null,
    restDirections: (() -> ConnectorRestDirections?)? = null,
)
