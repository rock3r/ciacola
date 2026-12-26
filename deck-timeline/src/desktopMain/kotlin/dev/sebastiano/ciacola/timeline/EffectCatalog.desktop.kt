package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.EffectTier
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.TransitionSpec

/**
 * One group of the effect browser: layer effects, text, path, content and motion presets. A tier
 * the browser does not know yet gets a group named after the tier, so a new tier still shows up.
 */
@Immutable
internal data class EffectCategory(val key: String, val label: String)

/** One effect the browser offers for a build kind. */
@Immutable
internal data class EffectCatalogEntry(
    val declaration: BuildEffectDeclaration,
    val kind: BuildEffectEdits.Kind,
    val category: EffectCategory,
    val name: String,
    val caption: String,
)

@Immutable
internal data class EffectCatalogGroup(val category: EffectCategory, val entries: List<EffectCatalogEntry>)

/**
 * What a preview shows the effect on. Previews never use the element itself: they show fixed sample
 * content that every effect is known to draw well, so each tile reads the same whatever the deck.
 */
@Immutable
sealed interface EffectPreviewSubject {
    /** Sample text; several words or lines when the effect plays per piece. */
    @Immutable
    data class Text(val sample: String) : EffectPreviewSubject

    /** A filled rounded rectangle, for shape, connector and image elements. */
    @Immutable
    data object Shape : EffectPreviewSubject

    /** A glass loupe over a sample word, for the effects only a loupe can play. */
    @Immutable
    data object Loupe : EffectPreviewSubject

    /** A highlighter mark over a sample word, for the effects only a mark can play. */
    @Immutable
    data object Mark : EffectPreviewSubject

    /** No sample can show the effect. */
    @Immutable
    data object None : EffectPreviewSubject
}

/**
 * A preview of one effect: [build] sits on Build Step 1 of a one-slide sample deck whose only
 * element is [subject]. The preview sweeps the step's transition over [sweepMs] while it plays, and
 * rests at [stillFraction] of it otherwise.
 */
@Immutable
data class EffectPreviewRequest(
    val build: Build,
    val subject: EffectPreviewSubject,
    val sweepMs: Int,
    val stillFraction: Float,
)

/**
 * A preview of one slide transition: [transition] between two sample slides. The preview sweeps
 * it over [sweepMs] while it plays, and rests at [stillFraction] of it otherwise.
 */
@Immutable
data class TransitionPreviewRequest(
    val transition: TransitionSpec,
    val sweepMs: Int,
    val stillFraction: Float = 0.5f,
)

/**
 * The id of the zoom thumbnail on the first sample slide of a transition preview. A request whose
 * transition names it as `via` gets the thumbnail, which targets the second sample slide.
 */
const val TRANSITION_PREVIEW_ZOOM_VIA = "transition-preview-zoom"

/**
 * Draws effect and transition previews with the real effect code. Studio provides one; without it
 * the pickers show a plain placeholder. `playing` is true only while the choice is hovered or
 * focused, so a preview that is not looked at does no work after its first frame.
 */
@Stable
interface EffectPreviewRenderer {
    @Composable
    fun Preview(request: EffectPreviewRequest, playing: Boolean, modifier: Modifier)

    @Composable
    fun TransitionPreview(request: TransitionPreviewRequest, playing: Boolean, modifier: Modifier)
}

/**
 * Optional per-effect tuning of a preview. Effects without a hint (for example a preset added after
 * this list was written) get a preview derived from their declaration alone.
 */
@Immutable
internal data class EffectPreviewHint(
    val subject: EffectPreviewSubject? = null,
    val direction: String? = null,
    val sweepMs: Int? = null,
    /** How a whole-node preview delivers the text instead, for an effect that only moves pieces. */
    val by: DeliveryBy? = null,
)

/** The effect browser's model: built from the effect registry, never from a copy of it. */
internal object EffectCatalog {
    val LayerCategory = EffectCategory("layer", "Layer effects")
    val TextCategory = EffectCategory("text", "Text")
    val PathCategory = EffectCategory("path", "Path")
    val ContentCategory = EffectCategory("content", "Content")
    val MotionCategory = EffectCategory("motion", "Motion presets")

    private val tierCategories: Map<EffectTier, EffectCategory> = mapOf(
        EffectTier.Layer to LayerCategory,
        EffectTier.Text to TextCategory,
        EffectTier.Path to PathCategory,
        EffectTier.Content to ContentCategory,
    )

    private val categoryOrder = listOf(LayerCategory, TextCategory, PathCategory, ContentCategory, MotionCategory)

    private const val MIN_SWEEP_MS = 500
    private const val MAX_SWEEP_MS = 2400

    private val hints: Map<String, EffectPreviewHint> = mapOf(
        "keyboard" to EffectPreviewHint(sweepMs = 1600),
        "fadeMove" to EffectPreviewHint(direction = "up"),
        "moveIn" to EffectPreviewHint(direction = "left"),
        "wipe" to EffectPreviewHint(direction = "right"),
        "lineDraw" to EffectPreviewHint(subject = EffectPreviewSubject.Shape),
    )

    fun categoryOf(decl: BuildEffectDeclaration): EffectCategory = when {
        decl.id in MotionPresetDeclarations.ids -> MotionCategory
        else -> tierCategories[decl.tier] ?: EffectCategory(
            key = decl.tier.name.lowercase(),
            label = TimelineDisplayNames.humanizeId(decl.tier.name),
        )
    }

    /**
     * Every effect a [kind] build of a [nodeKind] node can use, grouped, in registry order within a group.
     * [isGlassLoupe] and [current] are for a loupe (see [BuildEffectEdits.effectsFor]).
     */
    fun entries(
        registry: BuildEffectRegistry,
        kind: BuildEffectEdits.Kind,
        nodeKind: NodeKind?,
        isGlassLoupe: Boolean = true,
        current: String? = null,
    ): List<EffectCatalogEntry> =
        BuildEffectEdits.effectsFor(registry, kind, nodeKind, isGlassLoupe, current).map { decl ->
            EffectCatalogEntry(
                declaration = decl,
                kind = kind,
                category = categoryOf(decl),
                name = TimelineDisplayNames.effectName(decl.id, exit = kind == BuildEffectEdits.Kind.Exit),
                caption = captionOf(decl),
            )
        }

    /** [entries] filtered by [query] and grouped; empty groups are left out. */
    fun groups(
        registry: BuildEffectRegistry,
        kind: BuildEffectEdits.Kind,
        nodeKind: NodeKind?,
        query: String,
        isGlassLoupe: Boolean = true,
        current: String? = null,
    ): List<EffectCatalogGroup> {
        val matching = entries(registry, kind, nodeKind, isGlassLoupe, current).filter { matches(it, query) }
        val byCategory = matching.groupBy { it.category }
        val known = categoryOrder.filter { it in byCategory }
        val extra = byCategory.keys.filter { it !in categoryOrder }
        return (known + extra).map { EffectCatalogGroup(it, byCategory.getValue(it)) }
    }

    /**
     * True when every word of [query] appears in the entry's name, id or group, ignoring case and
     * spaces, so "fade move", "fademove" and "fadeMove" all find the same effect.
     */
    fun matches(entry: EffectCatalogEntry, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val haystack = listOf(entry.name, entry.declaration.id, entry.category.label)
            .joinToString(" ")
            .lowercase()
        val compact = haystack.replace(" ", "")
        return words.all { it in haystack || it in compact }
    }

    fun captionOf(decl: BuildEffectDeclaration): String {
        val kinds = decl.supportedNodeKinds
        val restriction = when {
            kinds.size >= NodeKind.entries.size -> null
            kinds.size <= 2 -> kinds.joinToString(" and ") { TimelineDisplayNames.humanizeId(it.name) } + " only"
            else -> null
        }
        val durationMs = KeyboardTyping.newBuildDurationMs(decl)
        val duration = when {
            durationMs == null -> "At typing speed"
            durationMs <= 0 -> "Instant"
            else -> "$durationMs ms"
        }
        return listOfNotNull(restriction, duration).joinToString(" · ")
    }

    /**
     * What the preview of [decl] shows: a sample shape for shape-like elements (when the effect can
     * play on a shape), else sample text, else a sample loupe. Text that plays per piece ([by], or a
     * text effect that always types or sets it piece by piece) gets several words or lines.
     */
    fun subjectFor(decl: BuildEffectDeclaration, nodeKind: NodeKind?, by: DeliveryBy = DeliveryBy.Whole): EffectPreviewSubject {
        val kinds = decl.supportedNodeKinds
        val prefersShape = hints[decl.id]?.subject == EffectPreviewSubject.Shape || nodeKind in SHAPE_LIKE
        return when {
            NodeKind.Mark in kinds && (nodeKind == NodeKind.Mark || NodeKind.Text !in kinds) -> EffectPreviewSubject.Mark
            prefersShape && NodeKind.Shape in kinds -> EffectPreviewSubject.Shape
            NodeKind.Text in kinds -> EffectPreviewSubject.Text(sampleText(decl, by))
            NodeKind.Shape in kinds -> EffectPreviewSubject.Shape
            NodeKind.Loupe in kinds -> EffectPreviewSubject.Loupe
            else -> EffectPreviewSubject.None
        }
    }

    /** The sample text for [decl] delivered by [by]: one word, a few words, or two lines. */
    fun sampleText(decl: BuildEffectDeclaration, by: DeliveryBy): String = when (pieceBy(decl, by)) {
        DeliveryBy.Paragraph -> SAMPLE_LINES
        DeliveryBy.Word, DeliveryBy.Character -> SAMPLE_WORDS
        else -> if (decl.tier == EffectTier.Text) SAMPLE_WORDS else SAMPLE_WORD
    }

    /** [by] when [decl] can play text per that piece, else whole. */
    fun pieceBy(decl: BuildEffectDeclaration, by: DeliveryBy): DeliveryBy = when {
        by !in TEXT_PIECES -> DeliveryBy.Whole
        !decl.supportsPieceDelivery || NodeKind.Text !in decl.supportedNodeKinds -> DeliveryBy.Whole
        decl.tier == EffectTier.Content || decl.tier == EffectTier.Path -> DeliveryBy.Whole
        else -> by
    }

    /**
     * The preview of [entry]: a build of the entry's kind with the effect's default arguments,
     * delivered by [by] when the effect can play text per that piece.
     */
    fun previewRequest(entry: EffectCatalogEntry, nodeKind: NodeKind?, by: DeliveryBy = DeliveryBy.Whole): EffectPreviewRequest {
        val decl = entry.declaration
        val hint = hints[decl.id]
        val direction = hint?.direction?.takeIf { it in decl.supportedDirections }
        val delivery = if (by == DeliveryBy.Whole) hint?.by ?: by else by
        val subject = subjectFor(decl, nodeKind, delivery)
        val pieces = if (subject is EffectPreviewSubject.Text) pieceBy(decl, delivery) else DeliveryBy.Whole
        val build = when (entry.kind) {
            BuildEffectEdits.Kind.Enter -> Build.Enter(
                beat = 1, effect = decl.id, direction = direction, by = pieces,
                durationMs = KeyboardTyping.newBuildDurationMs(decl), curve = decl.defaultCurve,
            )
            BuildEffectEdits.Kind.Emphasis -> Build.Emphasis(
                beat = 1, effect = decl.id, direction = direction, by = pieces,
                durationMs = KeyboardTyping.newBuildDurationMs(decl), curve = decl.defaultCurve,
            )
            BuildEffectEdits.Kind.Exit -> Build.Exit(
                beat = 1, effect = decl.id, direction = direction, by = pieces,
                durationMs = KeyboardTyping.newBuildDurationMs(decl), curve = decl.defaultCurve,
            )
        }
        val sweep = hint?.sweepMs ?: (decl.defaultDurationMs * if (pieces == DeliveryBy.Whole) 1 else 2)
        return EffectPreviewRequest(
            build = build,
            subject = subject,
            sweepMs = sweep.coerceIn(MIN_SWEEP_MS, MAX_SWEEP_MS),
            // A tile at rest shows a readable frame, never a word cut mid-motion: an entrance and
            // an emphasis rest on their last frame, an exit on its last frame before it leaves.
            stillFraction = when (entry.kind) {
                BuildEffectEdits.Kind.Exit -> if (decl.defaultDurationMs <= 0) 1f else 0f
                else -> 1f
            },
        )
    }

    /** Previews of every effect for every build kind, keyed `<kind>-<id>` and `<kind>-<id>-by-word`. */
    fun allPreviewRequests(registry: BuildEffectRegistry): Map<String, EffectPreviewRequest> = buildMap {
        for (kind in BuildEffectEdits.Kind.entries) {
            for (entry in entries(registry, kind, nodeKind = null)) {
                val key = "${kind.name.lowercase()}-${entry.declaration.id}"
                put(key, previewRequest(entry, nodeKind = null))
                if (pieceBy(entry.declaration, DeliveryBy.Word) == DeliveryBy.Word) {
                    put("$key-by-word", previewRequest(entry, nodeKind = null, by = DeliveryBy.Word))
                }
            }
        }
    }

    private val SHAPE_LIKE = setOf(NodeKind.Shape, NodeKind.Connector, NodeKind.Image)
    private val TEXT_PIECES = setOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character)
    const val SAMPLE_WORD: String = "Ciacola"
    const val SAMPLE_WORDS: String = "Make it move"
    const val SAMPLE_LINES: String = "Make it\nmove"
}

/**
 * Previews of every effect the browser can offer, keyed `<kind>-<id>` (plus `-by-word` for effects
 * that can play text word by word). For tools and tests that check each preview draws and moves.
 */
fun allEffectPreviewRequests(registry: BuildEffectRegistry = BuildEffectRegistry.Standard): Map<String, EffectPreviewRequest> =
    EffectCatalog.allPreviewRequests(registry)
