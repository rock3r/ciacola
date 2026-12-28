package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Classification of a planned track inside a [SegmentPlan].
 */
enum class TrackKind {
    Enter,
    Exit,
    Emphasis,
    Change,
    SpecimenTrack,
    TransitionSlide,
    TransitionMove,
    TransitionExit,
    TransitionEnter,
}

enum class SlotPhase {
    Exit,
    Move,
    Enter,
}

/**
 * A single logical piece slot relative to its parent [TrackPlan]'s [TrackPlan.startMs].
 */
@Immutable
data class Slot(
    val address: String,
    val startMs: Int,
    val durationMs: Int,
    val curve: Curve,
    val phase: SlotPhase = SlotPhase.Move,
) {
    val endMs: Int get() = startMs + durationMs

    companion object {
        /** Reserved slot address present on every text morph schedule. */
        const val SIZE_ADDRESS: String = "@size"
    }
}

@Immutable
data class PieceSchedule(
    val slots: List<Slot>,
    /**
     * For a text morph, the delay each phase starts at before any stagger offset or hand-placed
     * word start. Slot starts add those on top, so they do not show the phase's own delay.
     */
    val phaseDelaysMs: Map<SlotPhase, Int> = emptyMap(),
    /** How long whole-text typing takes without its hand-set starts. `null` for any other schedule. */
    val typing: TypingLength? = null,
) {
    val spanMs: Int
        get() = slots.maxOfOrNull { it.endMs } ?: 0

    /** This schedule with the hand-set start of each piece that has one in [manual]. */
    fun withManualStarts(manual: Map<String, Int>): PieceSchedule =
        if (manual.isEmpty()) this else copy(slots = slots.map { slot -> manual[slot.address]?.let { slot.copy(startMs = it) } ?: slot })

    fun slot(address: String): Slot? = slots.firstOrNull { it.address == address }
}

@Immutable
data class TrackPlan(
    val nodeId: String,
    val buildId: String?,
    val startMs: Int,
    val endMs: Int,
    val curve: Curve,
    val pieces: PieceSchedule? = null,
    val kind: TrackKind = TrackKind.Change,
    val buildIndex: Int? = null,
    val warpSchedule: WarpSchedule? = null,
    /**
     * When `true`, neither the build, phase timing, nor effect declaration authored an explicit
     * curve override, so effect evaluators MUST keep their built-in Keynote curve(s).
     */
    val useEffectDefaultCurve: Boolean = false,
    /** `true` when this track was scheduled relative to a participating same-node or `after` dependency. */
    val isSequenced: Boolean = false,
    /** End time (ms) of the controlling dependency when [isSequenced] is `true`, or `0` otherwise. */
    val dependencyEndMs: Int = 0,
    /** Repetition of an emphasis build with `repeat` or `autoReverse`, or `null` for a single pass. */
    val repeat: TrackRepeat? = null,
    /** Steps per second of a build with `fps`, or `null` for smooth motion; see [drawnTimeAt]. */
    val fps: Int? = null,
) {
    /**
     * [pieces] with each slot stretched over a loop's [TrackRepeat.renderPasses], so the renderer
     * keeps drawing while the beat is held; [pieces] itself counts one iteration. `null` unless
     * this track loops.
     */
    val loopPieces: PieceSchedule? by lazy {
        val rep = repeat?.takeIf { it.loops } ?: return@lazy null
        val schedule = pieces ?: return@lazy null
        val span = rep.passMs * rep.renderPasses
        schedule.copy(slots = schedule.slots.map { it.copy(durationMs = span) })
    }

    val durationMs: Int get() = (endMs - startMs).coerceAtLeast(0)

    /**
     * Explicit curve override to pass into build effect evaluators, or `null` when the effect
     * should use its own built-in Keynote curve(s).
     */
    val effectCurveOverride: Curve? get() = if (useEffectDefaultCurve) null else curve

    /** Evaluates this track's eased progress at canonical segment time [canonicalTimeMs]. */
    fun progressAt(canonicalTimeMs: Float): Float =
        CurveEvaluator.evaluateAtMs(curve, drawnTimeAt(canonicalTimeMs) - startMs.toFloat(), durationMs)
}

@Immutable
data class SegmentPlan(
    val tracks: List<TrackPlan>,
    val segmentMs: Int,
) {
    companion object {
        val Empty: SegmentPlan = SegmentPlan(emptyList(), 0)
    }
}

internal data class DocumentSortKey(
    val x: Double,
    val y: Double,
    val childPath: List<Int>,
    val documentOrder: Int,
)

/**
 * Per-slide plan and lint cache invalidation key calculators.
 */
internal object SlidePlanCacheKeys {

    fun slidePlanCacheKey(
        document: DeckDocument,
        slideIndex: Int,
        themeName: String? = document.defaultTheme,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): String {
        val slide = document.slides.getOrNull(slideIndex) ?: return ""
        val activeTheme = themeName?.let { document.themes[it] } ?: document.themes.values.firstOrNull()
        val referencedPalette = slide.palette?.let { document.palettes[it] }

        val prevSlide = (slideIndex - 1 downTo 0)
            .map { document.slides[it] }
            .firstOrNull { !it.skipped }
        val nextSlide = ((slideIndex + 1) until document.slides.size)
            .map { document.slides[it] }
            .firstOrNull { !it.skipped }

        val referencedSpecimens = linkedSetOf<String>()
        fun collectSpecs(nodes: List<NodeSpec>) {
            for (n in nodes) {
                n.specimen?.let { referencedSpecimens += it.ref }
                collectSpecs(n.children)
            }
        }
        collectSpecs(slide.nodes)
        prevSlide?.let { collectSpecs(it.nodes) }
        nextSlide?.let { collectSpecs(it.nodes) }

        val payload = buildJsonObject {
            put("stage", JsonMergePatch.strictJson.encodeToJsonElement(StageSize.serializer(), document.stage))
            put("slide", JsonMergePatch.strictJson.encodeToJsonElement(SlideSpec.serializer(), slide))
            if (activeTheme != null) {
                put("theme", JsonMergePatch.strictJson.encodeToJsonElement(DeckThemeSpec.serializer(), activeTheme))
            }
            if (referencedPalette != null) {
                put("palette", JsonMergePatch.strictJson.encodeToJsonElement(SlidePaletteSpec.serializer(), referencedPalette))
            }
            put(
                "fonts",
                JsonMergePatch.strictJson.encodeToJsonElement(
                    ListSerializer(dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration.serializer()),
                    document.fonts,
                ),
            )
            put(
                "loopPeriodsMs",
                buildJsonObject {
                    for ((k, v) in document.loopPeriodsMs.toSortedMap()) {
                        put(k, JsonPrimitive(v))
                    }
                },
            )
            if (document.loopConfigs.isNotEmpty()) {
                put(
                    "loopConfigs",
                    buildJsonObject {
                        for ((k, v) in document.loopConfigs.toSortedMap()) {
                            put(k, JsonMergePatch.strictJson.encodeToJsonElement(LoopConfigSpec.serializer(), v))
                        }
                    },
                )
            }
            put(
                "specimenDecls",
                buildJsonObject {
                    for (ref in referencedSpecimens.sorted()) {
                        val decl = specimens.find(ref)
                        put(ref, JsonPrimitive(decl?.let { specimenDeclarationFingerprint(it) } ?: "<missing>"))
                    }
                },
            )
            if (prevSlide != null) {
                val prevLastBeat = prevSlide.beats.lastIndex.coerceAtLeast(0)
                val resolvedPrev = prevSlide.nodes.map { JsonMergePatch.resolveNodeJsonAtBeat(it, prevLastBeat) }
                put("prevLastBeatNodes", JsonArray(resolvedPrev))
            }
            if (nextSlide != null) {
                val resolvedNext = nextSlide.nodes.map { JsonMergePatch.resolveNodeJsonAtBeat(it, 0) }
                put("nextBeat0Nodes", JsonArray(resolvedNext))
            }
        }
        return fnv1a128Hex(CanonicalJson.print(payload, rootDescriptor = null))
    }

    fun slideLintCacheKey(
        document: DeckDocument,
        slideIndex: Int,
        themeName: String? = document.defaultTheme,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        assetFingerprints: Map<String, String> = emptyMap(),
        fontResolverTag: String = "default",
    ): String {
        val baseKey = slidePlanCacheKey(document, slideIndex, themeName, specimens)
        val slide = document.slides.getOrNull(slideIndex) ?: return baseKey
        val zoomed = document.zoomedSlides(slide)
        val images = zoomed.flatMapTo(slide.imageSources().toMutableSet()) { it.imageSources() }
        val extra = buildString {
            append(baseKey).append('|').append(fontResolverTag)
            for (asset in (images + document.fonts.mapNotNull { it.src }).sorted()) {
                append('|').append(asset).append('=').append(assetFingerprints[asset].orEmpty())
            }
            for (target in zoomed) append("|zoom:").append(zoomedSlideKey(document, target, specimens))
            slide.simulation?.let { append("|simulation:").append(CanonicalJson.print(simulationJson(document, it), rootDescriptor = null)) }
        }
        return fnv1a128Hex(extra)
    }

    /**
     * What the particle systems of a reprise read from its hub: serializing the slide leaves it out.
     * The hub's beats time the entrances of [SimulationSource.nodes].
     */
    private fun simulationJson(document: DeckDocument, source: SimulationSource): JsonObject = buildJsonObject {
        put("nodes", JsonMergePatch.strictJson.encodeToJsonElement(ListSerializer(NodeSpec.serializer()), source.nodes))
        val beats = document.slides.firstOrNull { it.id == source.slideId }?.beats.orEmpty().map { it.copy(notes = null) }
        put("beats", JsonMergePatch.strictJson.encodeToJsonElement(ListSerializer(BeatSpec.serializer()), beats))
    }

    /** What a zoom thumbnail of [target] draws: its content, palette and specimens, but not its notes or transition. */
    private fun zoomedSlideKey(document: DeckDocument, target: SlideSpec, specimens: DeckSpecimenRegistry): String {
        val drawn = target.copy(title = null, skipped = false, transition = null, beats = target.beats.map { it.copy(notes = null) })
        val refs = linkedSetOf<String>()
        fun collectSpecs(nodes: List<NodeSpec>) {
            for (n in nodes) {
                n.specimen?.let { refs += it.ref }
                collectSpecs(n.children)
            }
        }
        collectSpecs(target.nodes)
        val payload = buildJsonObject {
            put("slide", JsonMergePatch.strictJson.encodeToJsonElement(SlideSpec.serializer(), drawn))
            put("settledFromBeat", JsonPrimitive(target.settledFromBeat))
            target.simulation?.let { put("simulation", simulationJson(document, it)) }
            target.palette?.let { document.palettes[it] }?.let {
                put("palette", JsonMergePatch.strictJson.encodeToJsonElement(SlidePaletteSpec.serializer(), it))
            }
            for (ref in refs.sorted()) {
                put("specimen:$ref", JsonPrimitive(specimens.find(ref)?.let { specimenDeclarationFingerprint(it) } ?: "<missing>"))
            }
        }
        return fnv1a128Hex(CanonicalJson.print(payload, rootDescriptor = null))
    }

    private fun specimenDeclarationFingerprint(decl: SpecimenDeclaration): String = buildString {
        append(decl.id).append('|').append(decl.label)
        for (p in decl.params) {
            append("|p:").append(p.name).append('=').append(p.defaultValue)
        }
        for (t in decl.tracks) {
            append("|t:").append(t.name).append('@').append(t.beat).append(':').append(t.delayMs).append('+').append(t.durationMs)
        }
        for (l in decl.loops) {
            append("|l:").append(l.name).append(':').append(l.periodMs).append(':').append(l.perNode)
        }
    }

    /** Deterministic 128-bit FNV-1a hex hash (pure Kotlin commonMain). */
    fun fnv1a128Hex(input: String): String {
        var h1 = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        var h2 = 0x100000001b3L
        val prime1 = 0x100000001b3L
        val prime2 = -0x542c8f512929c3b5L
        for (ch in input) {
            val v = ch.code.toLong()
            h1 = (h1 xor v) * prime1
            h2 = (h2 xor (v + 31L)) * prime2
        }
        return h1.toULong().toString(16).padStart(16, '0') +
            h2.toULong().toString(16).padStart(16, '0')
    }
}
