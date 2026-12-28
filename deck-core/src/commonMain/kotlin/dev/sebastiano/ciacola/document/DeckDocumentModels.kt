package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonClassDiscriminator

/** Current supported `<deckId>.deck.json` schema format version. */
const val CURRENT_DECK_FORMAT_VERSION: Int = 1

@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
data class DeckDocument(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_DECK_FORMAT_VERSION,
    val id: String,
    val title: String = "",
    val stage: StageSize = StageSize(),
    val themes: Map<String, DeckThemeSpec> = emptyMap(),
    val defaultTheme: String? = null,
    val fonts: List<DeckFontDeclaration> = emptyList(),
    val palettes: Map<String, SlidePaletteSpec> = emptyMap(),
    val loopPeriodsMs: Map<String, Long> = emptyMap(),
    val loopConfigs: Map<String, LoopConfigSpec> = emptyMap(),
    /** Blurs what moves: the part of a frame that the shutter is open, up to 1. `null` is off. See [LiveMotionBlur]. */
    val motionBlur: Double? = null,
    val slides: List<SlideSpec> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
data class StageSize(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val width: Int = 1920,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val height: Int = 1080,
)

@Immutable
@Serializable
data class DeckThemeSpec(
    val preset: String = "stageDark",
    val codeScheme: String? = null,
    val customCodeScheme: CodeSchemeSpec? = null,
    val colors: Map<String, String> = emptyMap(),
    val typography: Map<String, TextStyleOverride> = emptyMap(),
    val motion: ThemeMotionDefaults? = null,
)

@Immutable
@Serializable
data class CodeSchemeSpec(
    val id: String,
    val name: String,
    val appearance: String,
    val background: String,
    val foreground: String,
    val selectionBackground: String? = null,
    val lineHighlightBackground: String? = null,
    val lineNumberForeground: String? = null,
    val diffInserted: String? = null,
    val diffDeleted: String? = null,
    val diffChanged: String? = null,
    val tokens: Map<String, CodeTokenStyleSpec> = emptyMap(),
    val source: CodeSchemeSourceSpec? = null,
)

@Immutable
@Serializable
data class CodeTokenStyleSpec(
    val fg: String? = null,
    val bg: String? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
)

@Immutable
@Serializable
data class CodeSchemeSourceSpec(
    val family: String? = null,
    val upstream: String? = null,
    val license: String? = null,
    val revision: String? = null,
)

@Immutable
@Serializable
data class ThemeMotionDefaults(
    val durationMs: Int? = null,
    val curve: Curve? = null,
    val transition: TransitionSpec? = null,
)

@Immutable
@Serializable
data class TextStyleOverride(
    val font: String? = null,
    val size: Double? = null,
    val weight: Int? = null,
    val italic: Boolean? = null,
    val color: String? = null,
    val lineHeight: Double? = null,
    val tracking: Double? = null,
    val align: String? = null,
    /** Variable font axis coordinates keyed by 4-character OpenType tag (e.g. `wdth`, `GRAD`). */
    val axes: Map<String, Double> = emptyMap(),
)

@Immutable
@Serializable
data class SlidePaletteSpec(
    val canvas: String? = null,
    val ink: String? = null,
    val mutedInk: String? = null,
    val accent: String? = null,
    val surface: String? = null,
    val border: String? = null,
)

@Immutable
@Serializable
data class SlideSpec(
    val id: String,
    val title: String? = null,
    val skipped: Boolean = false,
    val palette: String? = null,
    val background: Fill? = null,
    val beats: List<BeatSpec> = listOf(BeatSpec()),
    val nodes: List<NodeSpec> = emptyList(),
    val transition: TransitionSpec? = null,
    /**
     * Shows another slide's content under this slide's own id, notes and transition: the way a
     * zoom navigation returns to its hub (see [ZoomNavigation]).
     */
    val reprise: String? = null,
    /** Merge patches applied to the reprised slide's nodes by id, e.g. to mark a visited zoom. */
    val overrides: Map<String, JsonObject> = emptyMap(),
    /**
     * Set on a resolved reprise (never serialized): the hub beat whose settled state it shows.
     * Renderers evaluate beat-dependent state the settled nodes do not carry themselves (specimen
     * tracks, clip playback, particle simulations) as resting on this beat, and never treat the
     * slide as not yet entered.
     */
    @Transient val settledFromBeat: Int? = null,
    /**
     * Set on a resolved reprise that shows a particle system (never serialized): what its particle
     * systems read from their slide instead of [nodes]. `null` on every other slide.
     */
    @Transient val simulation: SimulationSource? = null,
)

/**
 * The elements that the particle systems of a resolved reprise simulate with.
 *
 * A simulation starts when its node enters on the hub, and follows texts and nodes as the hub's first
 * step has them, even after they have left the hub. The settled [SlideSpec.nodes] of a reprise have
 * neither, so the renderer reads both from here.
 */
@Immutable
data class SimulationSource(
    /** The hub: its segment plans give the start of the entrances in [nodes]. */
    val slideId: String,
    /** The hub's nodes with all their builds, and with the reprise's overrides merged onto their first-step values. */
    val nodes: List<NodeSpec>,
)

@Immutable
@Serializable
data class BeatSpec(
    val notes: String? = null,
    val phases: Phases? = null,
    val stagger: Stagger? = null,
    val autoAdvanceMs: Int? = null,
)

@Immutable
@Serializable
data class FrameSpec(
    val x: Double? = null,
    val y: Double? = null,
    val w: Double? = null,
    val h: Double? = null,
)

@Immutable
@Serializable
data class Vec2(
    val x: Double,
    val y: Double,
)

@Immutable
@Serializable(with = ScaleValueSerializer::class)
sealed interface ScaleValue {
    val scaleX: Double
    val scaleY: Double

    @Immutable
    data class Uniform(val value: Double) : ScaleValue {
        override val scaleX: Double get() = value
        override val scaleY: Double get() = value
    }

    @Immutable
    data class NonUniform(val x: Double, val y: Double) : ScaleValue {
        override val scaleX: Double get() = x
        override val scaleY: Double get() = y
    }

    companion object {
        val Identity: ScaleValue = Uniform(1.0)
    }
}

@Immutable
@Serializable(with = PaddingSpecSerializer::class)
data class PaddingSpec(
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
) {
    constructor(all: Double) : this(left = all, top = all, right = all, bottom = all)

    val isUniform: Boolean
        get() = left == top && top == right && right == bottom
}

@Immutable
@Serializable(with = FillSerializer::class)
sealed interface Fill {
    @Immutable
    data class Solid(val color: String) : Fill

    @Immutable
    data class Gradient(val gradient: GradientSpec) : Fill

    @Immutable
    data class Image(val image: ImageFillSpec) : Fill
}

@Serializable
enum class GradientType {
    @SerialName("linear") Linear,
    @SerialName("radial") Radial,
}

@Immutable
@Serializable
data class GradientStop(
    val at: Double,
    val color: String,
)

@Immutable
@Serializable
data class GradientSpec(
    val type: GradientType = GradientType.Linear,
    val angle: Double? = null,
    val center: Vec2? = null,
    val radius: Double? = null,
    val stops: List<GradientStop>,
)

@Immutable
@Serializable
data class ImageFillSpec(
    val src: String,
    val fit: String? = null,
    val tint: String? = null,
)

@Immutable
@Serializable
data class StrokeSpec(
    val color: String,
    val width: Double = 1.0,
    val dash: List<Double>? = null,
    val cap: String? = null,
    val join: String? = null,
)

@Immutable
@Serializable
data class SurfaceSpec(
    val fill: Fill? = null,
    val stroke: StrokeSpec? = null,
    val cornerRadius: Double? = null,
    val padding: PaddingSpec? = null,
    /**
     * The two radii that [cornerRadius] is between while an animation changes it, or two equal values.
     * A radius draws at most half of the short side, and only the renderer knows the size of a surface
     * that follows its content. The renderer sets both; they are not part of the document. They are
     * plain numbers, not an object, because an animation makes them again on each frame.
     */
    @Transient val cornerRadiusFrom: Double = 0.0,
    @Transient val cornerRadiusTo: Double = 0.0,
)

@Immutable
@Serializable
data class TextRun(
    val text: String,
    val font: String? = null,
    val size: Double? = null,
    val weight: Int? = null,
    val italic: Boolean? = null,
    val color: String? = null,
    val tracking: Double? = null,
    val underline: Boolean? = null,
    val strike: Boolean? = null,
    val baselineShift: Double? = null,
    val background: String? = null,
    /** Per-tag axis coordinates merged over the enclosing text node's resolved axes. */
    val axes: Map<String, Double> = emptyMap(),
)

@Immutable
@Serializable(with = RichTextValueSerializer::class)
sealed interface RichTextValue {
    val plainText: String

    @Immutable
    data class Plain(val text: String) : RichTextValue {
        override val plainText: String get() = text
    }

    @Immutable
    data class Runs(val runs: List<TextRun>) : RichTextValue {
        override val plainText: String get() = runs.joinToString(separator = "") { it.text }
    }
}

/** How text splits into addressable fragments: a morph unit ([MorphBy]) or a delivery unit ([DeliveryBy]). */
sealed interface FragmentUnit

@Serializable
enum class MorphBy : FragmentUnit {
    @SerialName("word") Word,
    @SerialName("character") Character,
    @SerialName("line") Line,
    @SerialName("paragraph") Paragraph,
}

/** How the numbers of a text change, when they do not change like the words around them ([DigitRoll]). */
@Serializable
enum class MorphDigits {
    /** Each digit turns on its own wheel, as in the distance counter of a car. */
    @SerialName("odometer") Odometer,
}

@Immutable
@Serializable
data class TextMorphSpec(
    val by: MorphBy = MorphBy.Word,
    val pruneStopwords: Boolean = true,
    val phases: Phases? = null,
    val stagger: Stagger? = null,
    val digits: MorphDigits? = null,
)

@Immutable
@Serializable
data class TextPayload(
    val value: RichTextValue,
    val style: String? = null,
    val font: String? = null,
    val size: Double? = null,
    val weight: Int? = null,
    val italic: Boolean? = null,
    val color: String? = null,
    val lineHeight: Double? = null,
    val tracking: Double? = null,
    val align: String? = null,
    val surface: SurfaceSpec? = null,
    val morph: TextMorphSpec? = null,
    /** Per-tag axis coordinates merged over the theme typography role's axes. */
    val axes: Map<String, Double> = emptyMap(),
    /**
     * [TextLayouts.AREA] (the default when absent) keeps the text inside a fixed frame;
     * [TextLayouts.BOX] makes the height follow the text, with `frame.w` as the wrap width.
     */
    val layout: String? = null,
    /** Where text sits vertically inside a text area: [TextVerticalAligns] (default top). Boxes ignore it. */
    val verticalAlign: String? = null,
    /**
     * "Shrink text to fit" for a text area: when `true`, the text renders at a smaller size until
     * it fits the frame height. It never grows above its authored size and never changes the stored
     * size. Absent means off. Boxes ignore it.
     */
    val autofit: Boolean? = null,
    /**
     * Where the text sits between two values of [verticalAlign], from -1 (top) to 1 (bottom). Set only
     * while an animation moves it from one to the other. The renderer sets it; it is not part of the document.
     */
    @Transient val verticalBias: Float? = null,
) {
    /** True for a text box, whose height always follows its text. */
    val isTextBox: Boolean get() = layout == TextLayouts.BOX

    /** True for a text area that shrinks its text to fit the frame height. */
    val shrinksToFit: Boolean get() = !isTextBox && autofit == true
}

/** The frame height layout uses for this node: `null` for a text box, whose height follows its text. */
val NodeSpec.layoutFrameHeight: Double? get() = if (text?.isTextBox == true) null else frame?.h

/**
 * Where a node with this frame sits in its parent, or `null` when the frame gives no position and
 * the parent places it by its `align`. Either coordinate alone positions the node, and the other one
 * is then 0, as the renderer places it.
 */
val FrameSpec?.explicitPosition: Vec2?
    get() = if (this == null || (x == null && y == null)) null else Vec2(x ?: 0.0, y ?: 0.0)

/** True for a text box without `frame.w`: it is one line, as wide as its text. */
val NodeSpec.isWidthlessTextBox: Boolean get() = text?.isTextBox == true && frame?.w == null

/** The frame height a text area that shrinks its text to fit must fit in, or `null` when it does not shrink. */
val NodeSpec.autofitFrameHeight: Double? get() = frame?.h?.takeIf { text?.shrinksToFit == true }

/** Values of [TextPayload.layout], named after Keynote's two kinds of text. */
object TextLayouts {
    /** A text box: the height follows the text and `frame.w` is the wrap width. */
    const val BOX = "box"

    /** A text area: a fixed frame with the text inside it. Existing text nodes are areas. */
    const val AREA = "area"
    val ALL: Set<String> = setOf(BOX, AREA)
}

/** Values of [TextPayload.verticalAlign]. */
object TextVerticalAligns {
    const val TOP = "top"
    const val MIDDLE = "middle"
    const val BOTTOM = "bottom"
    val ALL: Set<String> = setOf(TOP, MIDDLE, BOTTOM)
}

@Immutable
@Serializable
data class CodePayload(
    val value: String,
    val language: String? = null,
    val highlightLines: List<Int> = emptyList(),
    val fit: String? = null,
    val surface: SurfaceSpec? = null,
    /**
     * Set only while an animation changes the padding. The renderer sets it; it is not part of the document.
     */
    @Transient val paddingBlend: CodePaddingBlend? = null,
)

@Serializable
enum class HeadStyle {
    @SerialName("none") None,
    @SerialName("open") Open,
    @SerialName("filled") Filled,
}

@Immutable
@Serializable
data class LineHeads(
    val start: HeadStyle = HeadStyle.None,
    val end: HeadStyle = HeadStyle.None,
)

@Immutable
@Serializable(with = ShapeGeometrySerializer::class)
sealed interface ShapeGeometry {
    @Immutable
    data object Rect : ShapeGeometry

    @Immutable
    data object Ellipse : ShapeGeometry

    @Immutable
    data object Line : ShapeGeometry

    @Immutable
    data class Path(val path: String) : ShapeGeometry
}

@Immutable
@Serializable
data class ShapePayload(
    val geometry: ShapeGeometry,
    val fill: Fill? = null,
    val stroke: StrokeSpec? = null,
    val cornerRadius: Double? = null,
    val heads: LineHeads? = null,
    /**
     * Set only while an animation changes a line. The renderer sets it; it is not part of the document.
     */
    @Transient val lineRun: LineRun? = null,
)

@Immutable
@Serializable
data class ImagePayload(
    val src: String,
    val fit: String? = null,
    val tint: String? = null,
    /** Animated sources only: wrap to [startMs] at the end instead of holding the last frame. */
    val loop: Boolean = false,
    /** Animated sources only: playback speed multiplier (`> 0`). */
    val playbackRate: Double = 1.0,
    /** Animated sources only: trim start in source milliseconds. */
    val startMs: Int? = null,
    /** Animated sources only: trim end in source milliseconds (defaults to the clip's duration). */
    val endMs: Int? = null,
    /** Animated sources only: frame (source milliseconds) shown before playback and in stills. */
    val posterMs: Int? = null,
    /** Animated sources only: total decoded full-canvas pixel budget (`width * height * frames`). */
    val maxPixels: Long? = null,
)

@Immutable
@Serializable
data class ConnectorPayload(
    val from: String,
    val to: String,
    val fromAnchor: String? = null,
    val toAnchor: String? = null,
    val style: String? = null,
    val stroke: StrokeSpec? = null,
    val heads: LineHeads? = null,
    val gap: Double? = null,
    /**
     * Set only while an animation changes the ends. The renderer sets it; it is not part of the document.
     */
    @Transient val endsBlend: ConnectorEndsBlend? = null,
)

@Immutable
@Serializable
data class SpecimenTrackOverride(
    val beat: Int? = null,
    val delayMs: Int? = null,
    val durationMs: Int? = null,
    val curve: Curve? = null,
)

@Immutable
@Serializable
data class SpecimenPayload(
    val ref: String,
    val params: Map<String, JsonElement> = emptyMap(),
    val tracks: Map<String, SpecimenTrackOverride> = emptyMap(),
)

@Immutable
@Serializable
data class ContainerPayload(
    val children: List<NodeSpec> = emptyList(),
    val gap: Double? = null,
    val padding: PaddingSpec? = null,
    val alignItems: String? = null,
    val justify: String? = null,
    val surface: SurfaceSpec? = null,
    val clip: Boolean = false,
)

enum class NodeKind(val payloadKey: String) {
    Text("text"),
    Code("code"),
    Shape("shape"),
    Image("image"),
    Connector("connector"),
    Specimen("specimen"),
    Stack("stack"),
    Row("row"),
    Column("column"),
    Loupe("loupe"),
    Particles("particles"),

    /** A thumbnail of another slide that a `zoom` transition flies into (see [ZoomPayload]). */
    Zoom("zoom"),

    /** A data chart (see [ChartPayload]). */
    Chart("chart"),

    /** A highlighter, underline, strike or box anchored to a range of a text node (see [MarkPayload]). */
    Mark("mark"),

    /** A grid of text cells (see [TablePayload]). */
    Table("table");

    companion object {
        val ALL_PAYLOAD_KEYS: Set<String> = entries.mapTo(linkedSetOf()) { it.payloadKey }
        fun fromPayloadKey(key: String): NodeKind? = entries.firstOrNull { it.payloadKey == key }
    }
}

@Immutable
@Serializable
data class NodeSpec(
    val id: String,
    /**
     * The author's name for this element, shown in the Layers tree and wherever Studio names the
     * element. When it is `null` or blank, Studio makes a name from the content (see `nodeDisplayName`).
     */
    val name: String? = null,
    /**
     * Magic Move pairing key: pairs with the node holding the same key on the neighbouring slide,
     * whatever their ids. A keyed node never pairs by id (like PowerPoint Morph's `!!` names).
     */
    val match: String? = null,
    /**
     * Magic Move: how this node arrives (`enter`, when the transition into its slide finds no partner
     * for it) or leaves (`exit`, on the transition out of its slide), overriding the transition's
     * `unmatchedEnter` / `unmatchedExit` and `direction` for this node only.
     */
    val magicMove: MagicMoveNodeMotion? = null,
    val frame: FrameSpec? = null,
    val align: String? = null,
    val weight: Double? = null,
    val offset: Vec2? = null,
    val opacity: Double = 1.0,
    val rotation: Double = 0.0,
    val scale: ScaleValue? = null,
    val origin: Vec2? = null,
    val interactive: String? = null,
    val text: TextPayload? = null,
    val code: CodePayload? = null,
    val shape: ShapePayload? = null,
    val image: ImagePayload? = null,
    val connector: ConnectorPayload? = null,
    val specimen: SpecimenPayload? = null,
    val stack: ContainerPayload? = null,
    val row: ContainerPayload? = null,
    val column: ContainerPayload? = null,
    val loupe: LoupePayload? = null,
    val particles: ParticlesPayload? = null,
    val zoom: ZoomPayload? = null,
    val chart: ChartPayload? = null,
    val mark: MarkPayload? = null,
    val table: TablePayload? = null,
    /** Draws the node's content more times behind it, each copy ramped a little further (see [RepeatSpec]). */
    val repeat: RepeatSpec? = null,
    val builds: List<Build> = emptyList(),
) {
    /** All non-null payload kinds declared on this node (valid nodes always have size == 1). */
    val payloadKinds: List<NodeKind>
        get() = buildList(1) {
            if (text != null) add(NodeKind.Text)
            if (code != null) add(NodeKind.Code)
            if (shape != null) add(NodeKind.Shape)
            if (image != null) add(NodeKind.Image)
            if (connector != null) add(NodeKind.Connector)
            if (specimen != null) add(NodeKind.Specimen)
            if (stack != null) add(NodeKind.Stack)
            if (row != null) add(NodeKind.Row)
            if (column != null) add(NodeKind.Column)
            if (loupe != null) add(NodeKind.Loupe)
            if (particles != null) add(NodeKind.Particles)
            if (zoom != null) add(NodeKind.Zoom)
            if (chart != null) add(NodeKind.Chart)
            if (mark != null) add(NodeKind.Mark)
            if (table != null) add(NodeKind.Table)
        }

    /** The single payload kind of this node, or `null` if invalid (0 or >1 payloads). */
    val kind: NodeKind?
        get() = payloadKinds.singleOrNull()

    /** Direct child nodes if this node is a container (`stack`, `row`, `column`, or `loupe`). */
    val children: List<NodeSpec>
        get() = stack?.children
            ?: row?.children
            ?: column?.children
            ?: loupe?.children
            ?: emptyList()
}

/** Per-node Magic Move motion for an unmatched object; see [NodeSpec.magicMove]. */
@Immutable
@Serializable
data class MagicMoveNodeMotion(
    val enter: UnmatchedMotion? = null,
    val exit: UnmatchedMotion? = null,
)

/**
 * A layer build effect (`fadeMove`, `moveIn`, `pop`, `zoom`, ...) that carries one unmatched object
 * in or out of a Magic Move, with its own `direction` (falling back to the transition's) and `args`
 * (e.g. `fadeMove`'s `distance`). [delayMs], [durationMs] and [curve] replace the transition's exit
 * or enter phase timing for this node; the node's stagger offset still adds on top of the delay.
 * Every field is optional: an unset one keeps the transition's value (`effect` the transition's
 * `unmatchedEnter` / `unmatchedExit`, or the fade).
 */
@Immutable
@Serializable
data class UnmatchedMotion(
    val effect: String? = null,
    val direction: String? = null,
    val args: Map<String, JsonElement> = emptyMap(),
    val delayMs: Int? = null,
    val durationMs: Int? = null,
    val curve: Curve? = null,
) {
    val isEmpty: Boolean
        get() = effect == null && direction == null && args.isEmpty() && delayMs == null && durationMs == null && curve == null
}

@Immutable
@Serializable
data class Timing(
    val delayMs: Int? = null,
    val durationMs: Int? = null,
    val curve: Curve? = null,
)

@Immutable
@Serializable
data class Phases(
    val exit: Timing? = null,
    val move: Timing? = null,
    val enter: Timing? = null,
)

@Serializable
enum class StaggerOrder {
    @SerialName("document") Document,
    @SerialName("topToBottom") TopToBottom,
    @SerialName("leftToRight") LeftToRight,
    @SerialName("readingOrder") ReadingOrder,
}

@Immutable
@Serializable
data class Stagger(
    val ms: Int = 0,
    val order: StaggerOrder = StaggerOrder.Document,
    val reverse: Boolean = false,
    val manual: Map<String, Int> = emptyMap(),
    /** How offsets spread across ranks; see [StaggerShaping]. */
    val distribution: StaggerDistribution = StaggerDistribution.Linear,
    /** Optional falloff curve over the normalized rank position. */
    val curve: Curve? = null,
    /** Spread of the last offset in ms; when set it replaces `ms * (count - 1)`. */
    val totalMs: Int? = null,
    /** Seed for [StaggerDistribution.Random]. */
    val seed: Int = 1,
)

@Serializable
enum class StaggerDistribution {
    @SerialName("linear") Linear,
    @SerialName("fromCenter") FromCenter,
    @SerialName("fromEdges") FromEdges,
    @SerialName("random") Random,
}

@Serializable
enum class DeliveryBy : FragmentUnit {
    @SerialName("whole") Whole,
    @SerialName("child") Child,
    @SerialName("paragraph") Paragraph,
    @SerialName("word") Word,
    @SerialName("character") Character,
    /** Chart axes, then one piece per series ([ChartDelivery]). */
    @SerialName("series") Series,
    /** Chart axes, then one piece per category ("set" in Keynote). */
    @SerialName("set") Set,
    /** Chart axes, then each value, series by series. */
    @SerialName("elementInSeries") ElementInSeries,
    /** Chart axes, then each value, category by category. */
    @SerialName("elementInSet") ElementInSet,
    /** One piece per table row, top to bottom ([TableDelivery]). */
    @SerialName("row") Row,
    /** One piece per table column, left to right. */
    @SerialName("column") Column,
    /** One piece per table cell, row by row. */
    @SerialName("cell") Cell,
}

@Immutable
@Serializable
data class SpringParams(
    val damping: Double,
    val stiffness: Double,
)

@Immutable
@Serializable(with = CurveSerializer::class)
sealed interface Curve {
    @Immutable
    data class Preset(val name: String) : Curve

    @Immutable
    data class Bezier(val x1: Double, val y1: Double, val x2: Double, val y2: Double) : Curve

    @Immutable
    data class Spring(val damping: Double, val stiffness: Double) : Curve

    companion object {
        val Linear: Curve = Preset("linear")
        val EaseInOut: Curve = Preset("easeInOut")
        val EaseOut: Curve = Preset("easeOut")
        val EaseIn: Curve = Preset("easeIn")
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
@JsonClassDiscriminator("kind")
sealed interface Build {
    val beat: Int
    val id: String?
    val after: String?
    val delayMs: Int?
    val durationMs: Int?
    val curve: Curve?

    /** Steps per second of a build that moves like stop motion, or `null` for smooth motion; see [BuildSteps]. */
    val fps: Int? get() = null

    @Immutable
    @Serializable
    @SerialName("enter")
    data class Enter(
        override val beat: Int,
        override val id: String? = null,
        val effect: String,
        val direction: String? = null,
        val args: Map<String, JsonElement> = emptyMap(),
        /** Per-channel overrides layered over the effect's own channels (motion presets). */
        val channels: Map<String, MotionChannelSpec> = emptyMap(),
        val by: DeliveryBy = DeliveryBy.Whole,
        val stagger: Stagger? = null,
        /** With a chart unit, each data piece arrives on its own beat from [beat] on ([ChartDelivery]). */
        val perBeat: Boolean = false,
        override val after: String? = null,
        override val delayMs: Int? = null,
        override val durationMs: Int? = null,
        override val curve: Curve? = null,
        override val fps: Int? = null,
    ) : Build

    @Immutable
    @Serializable
    @SerialName("exit")
    data class Exit(
        override val beat: Int,
        override val id: String? = null,
        val effect: String,
        val direction: String? = null,
        val args: Map<String, JsonElement> = emptyMap(),
        /** Per-channel overrides layered over the effect's own channels (motion presets). */
        val channels: Map<String, MotionChannelSpec> = emptyMap(),
        val by: DeliveryBy = DeliveryBy.Whole,
        val stagger: Stagger? = null,
        override val after: String? = null,
        override val delayMs: Int? = null,
        override val durationMs: Int? = null,
        override val curve: Curve? = null,
        override val fps: Int? = null,
    ) : Build

    @Immutable
    @Serializable
    @SerialName("emphasis")
    data class Emphasis(
        override val beat: Int,
        override val id: String? = null,
        val effect: String,
        val direction: String? = null,
        val args: Map<String, JsonElement> = emptyMap(),
        /** Per-channel overrides layered over the effect's own channels (motion presets). */
        val channels: Map<String, MotionChannelSpec> = emptyMap(),
        val by: DeliveryBy = DeliveryBy.Whole,
        val stagger: Stagger? = null,
        override val after: String? = null,
        override val delayMs: Int? = null,
        override val durationMs: Int? = null,
        override val curve: Curve? = null,
        override val fps: Int? = null,
        /** Iterations (`null` plays once) or a loop while the beat is held; see [BuildRepeat]. */
        val repeat: BuildRepeat? = null,
        /** Plays each iteration forward, then the same pass mirrored back. */
        val autoReverse: Boolean = false,
    ) : Build

    /**
     * Controls an animated `image` node's clip at [beat]. Playback state is derived by folding every
     * `playback` build up to the current beat, so it never depends on how the beat was reached.
     */
    @Immutable
    @Serializable
    @SerialName("playback")
    data class Playback(
        override val beat: Int,
        override val id: String? = null,
        val action: PlaybackAction,
        /** Source-time position for `play`, `pause` and `seek` (`seek` without it goes to the trim start). */
        val atMs: Int? = null,
        /** New playback rate (required for `rate`, optional on the other actions). */
        val rate: Double? = null,
    ) : Build {
        override val after: String? get() = null
        override val delayMs: Int? get() = null
        override val durationMs: Int? get() = null
        override val curve: Curve? get() = null
    }

    /** Scripted control of a `particles` simulation at [beat]; see [SimAction] and DECK-SCHEMA. */
    @Immutable
    @Serializable
    @SerialName("sim")
    data class Sim(
        override val beat: Int,
        override val id: String? = null,
        val action: SimAction,
        /** Emitter id for `start`, `stop` and `burst`; field id for `strength`; body id for `release`. */
        val target: String? = null,
        /** Particles spawned by a `burst`. */
        val count: Int? = null,
        override val delayMs: Int? = null,
        /** `strength`: the field's new strength multiplier, reached over [tweenMs] along [ease]. */
        val value: Double? = null,
        val tweenMs: Int? = null,
        val ease: Curve? = null,
        /** `release`: delay between consecutive pieces of the target, in milliseconds. */
        val staggerMs: Int? = null,
    ) : Build {
        override val after: String? get() = null
        override val durationMs: Int? get() = null
        override val curve: Curve? get() = null
    }

    @Immutable
    @Serializable
    @SerialName("change")
    data class Change(
        override val beat: Int,
        override val id: String? = null,
        val set: JsonObject,
        val path: String? = null,
        val alignToPath: Boolean = false, // pivot along `path`; see PathAlignment
        val alignOffset: Double? = null,
        val morph: TextMorphSpec? = null,
        override val after: String? = null,
        override val delayMs: Int? = null,
        override val durationMs: Int? = null,
        override val curve: Curve? = null,
        override val fps: Int? = null,
    ) : Build
}

@Serializable
enum class PlaybackAction {
    @SerialName("play") Play,
    @SerialName("pause") Pause,
    @SerialName("seek") Seek,
    @SerialName("rate") Rate,
}

@Serializable
enum class TransitionType {
    @SerialName("none") None,
    @SerialName("dissolve") Dissolve,
    @SerialName("magicMove") MagicMove,
    @SerialName("push") Push,
    @SerialName("slide") Slide,
    @SerialName("reveal") Reveal,
    @SerialName("wipe") Wipe,
    @SerialName("iris") Iris,
    @SerialName("fadeThroughColor") FadeThroughColor,

    /** The incoming slide opens from (`*Out`) or closes in to (`*In`) a centre seam. */
    @SerialName("split") Split,

    /** Zoom: the incoming slide grows from (`in`) or the outgoing one shrinks into (`out`) `center`. */
    @SerialName("scale") Scale,

    /** The slide turns over like a card in `direction`, its back never showing. */
    @SerialName("flip") Flip,

    /** Both slides turn as faces of a cube rotating in `direction`. */
    @SerialName("cube") Cube,

    /** Flies into a `zoom` node's slide (`via`), or with `direction: "out"` back into it. */
    @SerialName("zoom") Zoom,
}

/** Mask shape of a `wipe` transition. */
@Serializable
enum class WipeShape {
    @SerialName("edge") Edge,
    @SerialName("circle") Circle,
    @SerialName("diamond") Diamond,
    @SerialName("plus") Plus,
    @SerialName("bars") Bars,
}

@Immutable
@Serializable
data class TransitionSpec(
    val type: TransitionType = TransitionType.Dissolve,
    val direction: String? = null,
    val color: String? = null,
    val center: Vec2? = null,
    val delayMs: Int? = null,
    val durationMs: Int? = null,
    val curve: Curve? = null,
    val phases: Phases? = null,
    val stagger: Stagger? = null,
    val text: Map<String, TextMorphSpec> = emptyMap(),
    /** Magic Move: `false` cuts unmatched objects instead of fading them (out at the start, in at the end). */
    val fadeUnmatched: Boolean = true,
    /** `wipe` mask: a moving `edge` (default), a shape growing from `center`, or `bars` (blinds). */
    val shape: WipeShape? = null,
    /** Number of `bars` in a `wipe` (default 8). */
    val count: Int? = null,
    /**
     * Magic Move: build effects that unmatched objects leave and arrive with instead of a fade
     * (Keynote's object transitions), timed by the exit and enter phases; `direction` steers them.
     */
    val unmatchedExit: String? = null,
    val unmatchedEnter: String? = null,
    /** `zoom`: the id of the zoom node on the hub side (this slide zooming in, the next zooming out). */
    val via: String? = null,
    /**
     * Magic Move: per matched element move overrides, keyed by the destination node's id. An element
     * without an entry moves on the transition's shared move phase. Per element delays live in
     * `stagger.manual`.
     */
    val elements: Map<String, MagicMoveElementSpec> = emptyMap(),
)

/**
 * One matched element's own Magic Move: its move [durationMs] and [curve] replace the transition's
 * move phase for this element, and it travels along [path] (SVG path data in stage units, relative to
 * its start position) instead of a straight line. Unset fields keep the transition's values.
 */
@Immutable
@Serializable
data class MagicMoveElementSpec(
    val durationMs: Int? = null,
    val curve: Curve? = null,
    val path: String? = null,
) {
    val isEmpty: Boolean get() = durationMs == null && curve == null && path == null
}
