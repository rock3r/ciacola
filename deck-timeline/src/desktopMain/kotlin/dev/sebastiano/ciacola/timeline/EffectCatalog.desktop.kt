package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.EffectTier
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind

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
 * What a preview shows the effect on: sample text, a sample shape, or nothing when the effect only
 * works on node types the browser has no cheap sample for (a loupe, for example).
 */
@Immutable
sealed interface EffectPreviewSubject {
    @Immutable
    data class Text(val sample: String) : EffectPreviewSubject

    @Immutable
    data object Shape : EffectPreviewSubject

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
 * Draws an [EffectPreviewRequest] with the real effect code. Studio provides one; without it the
 * browser shows a plain placeholder. [playing] is true only while the entry is hovered or focused,
 * so a preview that is not looked at does no work after its first frame.
 */
@Stable
interface EffectPreviewRenderer {
    @Composable
    fun Preview(request: EffectPreviewRequest, playing: Boolean, modifier: Modifier)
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

    const val DEFAULT_SAMPLE_TEXT: String = "Ciacola"
    private const val MAX_SAMPLE_LENGTH = 18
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

    /** Every effect a [kind] build of a [nodeKind] node can use, grouped, in registry order within a group. */
    fun entries(registry: BuildEffectRegistry, kind: BuildEffectEdits.Kind, nodeKind: NodeKind?): List<EffectCatalogEntry> =
        BuildEffectEdits.effectsFor(registry, kind, nodeKind).map { decl ->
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
    ): List<EffectCatalogGroup> {
        val matching = entries(registry, kind, nodeKind).filter { matches(it, query) }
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
        val duration = if (decl.defaultDurationMs <= 0) "Instant" else "${decl.defaultDurationMs} ms"
        return listOfNotNull(restriction, duration).joinToString(" · ")
    }

    /** What the preview of [decl] shows: the element's own kind where the effect supports it. */
    fun subjectFor(decl: BuildEffectDeclaration, nodeKind: NodeKind?, nodeText: String?): EffectPreviewSubject {
        val supportsText = NodeKind.Text in decl.supportedNodeKinds
        val supportsShape = NodeKind.Shape in decl.supportedNodeKinds
        val prefersShape = hints[decl.id]?.subject == EffectPreviewSubject.Shape ||
            nodeKind == NodeKind.Shape || nodeKind == NodeKind.Connector
        return when {
            prefersShape && supportsShape -> EffectPreviewSubject.Shape
            supportsText -> EffectPreviewSubject.Text(sampleText(nodeText))
            supportsShape -> EffectPreviewSubject.Shape
            else -> EffectPreviewSubject.None
        }
    }

    /** The element's own text when it is short enough to read in a thumbnail, else a sample word. */
    fun sampleText(nodeText: String?): String {
        val firstLine = nodeText?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return when {
            firstLine.isEmpty() -> DEFAULT_SAMPLE_TEXT
            firstLine.length <= MAX_SAMPLE_LENGTH -> firstLine
            else -> firstLine.substringBeforeLast(' ', firstLine.take(MAX_SAMPLE_LENGTH))
                .take(MAX_SAMPLE_LENGTH)
                .ifBlank { DEFAULT_SAMPLE_TEXT }
        }
    }

    /** The preview of [entry]: a build of the entry's kind with the effect's default arguments. */
    fun previewRequest(entry: EffectCatalogEntry, nodeKind: NodeKind?, nodeText: String?): EffectPreviewRequest {
        val decl = entry.declaration
        val hint = hints[decl.id]
        val direction = hint?.direction?.takeIf { it in decl.supportedDirections }
        val build = when (entry.kind) {
            BuildEffectEdits.Kind.Enter -> Build.Enter(
                beat = 1, effect = decl.id, direction = direction, durationMs = decl.defaultDurationMs, curve = decl.defaultCurve,
            )
            BuildEffectEdits.Kind.Emphasis -> Build.Emphasis(
                beat = 1, effect = decl.id, direction = direction, durationMs = decl.defaultDurationMs, curve = decl.defaultCurve,
            )
            BuildEffectEdits.Kind.Exit -> Build.Exit(
                beat = 1, effect = decl.id, direction = direction, durationMs = decl.defaultDurationMs, curve = decl.defaultCurve,
            )
        }
        return EffectPreviewRequest(
            build = build,
            subject = subjectFor(decl, nodeKind, nodeText),
            sweepMs = (hint?.sweepMs ?: decl.defaultDurationMs).coerceIn(MIN_SWEEP_MS, MAX_SWEEP_MS),
            // An instant effect has no middle: it rests on its result.
            stillFraction = when {
                decl.defaultDurationMs <= 0 -> 1f
                else -> when (entry.kind) {
                    BuildEffectEdits.Kind.Enter -> 0.45f
                    BuildEffectEdits.Kind.Emphasis -> 0.3f
                    BuildEffectEdits.Kind.Exit -> 0.4f
                }
            },
        )
    }
}
