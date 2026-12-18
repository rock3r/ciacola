package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.structuralEqualityPolicy
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.TrackKind
import java.util.IdentityHashMap

/**
 * One entry of the time-aligned header band: a slide segment, a beat tick inside it, or the
 * transition join leading to the next slide. All entries share the track time coordinates.
 */
@Immutable
sealed interface HeaderBandEntry {
    val sceneIndex: Int

    /** Tie-breaker inside one slide: segment (0) < beats (1) < outgoing transition (2). */
    val kindOrder: Int
    val startMs: Int
    val endMs: Int
    val key: String

    @Immutable
    data class Slide(
        override val sceneIndex: Int,
        val slideId: String,
        val label: String,
        val title: String,
        override val startMs: Int,
        override val endMs: Int,
        val beatCount: Int,
    ) : HeaderBandEntry {
        override val kindOrder: Int get() = 0
        override val key: String get() = "slide:$slideId"
    }

    @Immutable
    data class Beat(
        val info: DocumentBeatHeaderInfo,
        val label: String,
    ) : HeaderBandEntry {
        override val sceneIndex: Int get() = info.sceneIndex
        override val kindOrder: Int get() = 1
        override val startMs: Int get() = info.startMs
        override val endMs: Int get() = info.startMs + info.segmentMs
        override val key: String get() = "beat:${info.slideId}:${info.beatIndex}"
    }

    @Immutable
    data class Transition(
        val info: DocumentTransitionHeaderInfo,
        val label: String,
    ) : HeaderBandEntry {
        override val sceneIndex: Int get() = info.fromSceneIndex
        override val kindOrder: Int get() = 2
        override val startMs: Int get() = info.startMs
        override val endMs: Int get() = info.startMs + info.segmentMs
        override val key: String get() = "trans:${info.fromSlideId}:${info.toSlideId}"
    }
}

/**
 * [this] entry with its times set to 0, for the header band's composition. A bar drag re-plans the
 * deck on every move: the steps after the dragged bar start later, and the dragged build's step gets
 * a new delay in its [BeatSpec]. Their keys, labels and kinds stay the same. A step keeps no
 * [BeatSpec] here, since the band does not show it. A transition keeps its length: it decides whether
 * the join plays a transition.
 */
internal fun HeaderBandEntry.withoutTimes(): HeaderBandEntry = when (this) {
    is HeaderBandEntry.Slide -> copy(startMs = 0, endMs = 0)
    is HeaderBandEntry.Beat -> copy(info = info.copy(startMs = 0, segmentMs = 0, beatSpec = NO_BEAT_SPEC))
    is HeaderBandEntry.Transition -> copy(info = info.copy(startMs = 0))
}

private val NO_BEAT_SPEC = BeatSpec()

/**
 * The header band's entries ([buildHeaderBandEntries]) split by kind, with lookups by key and scene.
 * Each lookup is built the first time it is read.
 */
@Immutable
internal class HeaderBandEntries(val all: List<HeaderBandEntry>) {
    val slides: List<HeaderBandEntry.Slide> by lazy(LazyThreadSafetyMode.NONE) { all.filterIsInstance<HeaderBandEntry.Slide>() }
    val beats: List<HeaderBandEntry.Beat> by lazy(LazyThreadSafetyMode.NONE) { all.filterIsInstance<HeaderBandEntry.Beat>() }
    val transitions: List<HeaderBandEntry.Transition> by lazy(LazyThreadSafetyMode.NONE) {
        all.filterIsInstance<HeaderBandEntry.Transition>()
    }
    val transitionsByFromScene: Map<Int, HeaderBandEntry.Transition> by lazy(LazyThreadSafetyMode.NONE) {
        transitions.associateBy { it.info.fromSceneIndex }
    }
    val transitionsByToScene: Map<Int, HeaderBandEntry.Transition> by lazy(LazyThreadSafetyMode.NONE) {
        transitions.associateBy { it.info.toSceneIndex }
    }
    private val byKey: Map<String, HeaderBandEntry> by lazy(LazyThreadSafetyMode.NONE) { all.associateBy { it.key } }
    private val indexByEntry: IdentityHashMap<HeaderBandEntry, Int> by lazy(LazyThreadSafetyMode.NONE) {
        IdentityHashMap<HeaderBandEntry, Int>(all.size).also { map -> all.forEachIndexed { i, entry -> map[entry] = i } }
    }

    /** [entry] as these entries have it, found by its key, or [entry] itself when it is gone. */
    @Suppress("UNCHECKED_CAST")
    fun <T : HeaderBandEntry> byKey(entry: T): T = (byKey[entry.key] as? T)?.takeIf { it::class == entry::class } ?: entry

    /** The place of this very [entry] object in [all], or -1. */
    fun indexOf(entry: HeaderBandEntry): Int = indexByEntry[entry] ?: -1

    /** These entries with their times set to 0 ([HeaderBandEntry.withoutTimes]). */
    fun withoutTimes(): HeaderBandEntries = HeaderBandEntries(all.map { it.withoutTimes() })

    /** Whether [live] has these entries in the same order, ignoring times. These entries have no times. */
    fun isShapeOf(live: HeaderBandEntries): Boolean {
        if (live.all.size != all.size) return false
        for (i in all.indices) {
            if (!all[i].isShapeOf(live.all[i])) return false
        }
        return true
    }

    override fun equals(other: Any?): Boolean = other is HeaderBandEntries && other.all == all

    override fun hashCode(): Int = all.hashCode()
}

/**
 * Whether [live] equals [this] entry without its times ([withoutTimes]). It compares field by field,
 * so a re-plan does not copy each entry just to compare it.
 */
private fun HeaderBandEntry.isShapeOf(live: HeaderBandEntry): Boolean = when (this) {
    is HeaderBandEntry.Slide -> live is HeaderBandEntry.Slide &&
        sceneIndex == live.sceneIndex && slideId == live.slideId && label == live.label && title == live.title &&
        beatCount == live.beatCount
    is HeaderBandEntry.Beat -> live is HeaderBandEntry.Beat &&
        label == live.label && info.slideId == live.info.slideId && info.sceneIndex == live.info.sceneIndex &&
        info.beatIndex == live.info.beatIndex && info.participatingNodeIds == live.info.participatingNodeIds
    is HeaderBandEntry.Transition -> live is HeaderBandEntry.Transition &&
        label == live.label && info.fromSlideId == live.info.fromSlideId && info.toSlideId == live.info.toSlideId &&
        info.fromSceneIndex == live.info.fromSceneIndex && info.toSceneIndex == live.info.toSceneIndex &&
        info.segmentMs == live.info.segmentMs && info.transitionSpec == live.info.transitionSpec &&
        info.participatingNodeIds == live.info.participatingNodeIds
}

/**
 * The header band's entries for the current plan ([live]), and the same entries without their
 * times ([shape]) for the band's composition.
 *
 * A bar drag re-plans the deck on every move. The steps after the dragged bar start later, but the
 * entries keep their keys, labels and kinds, so [shape] stays the same object and the band does not
 * recompose. The band reads the times when it lays out, draws and handles events: [current] maps an
 * entry of [shape] to the same entry of [live].
 *
 * [shape] is copied only when the entries change in more than their times. [current] finds an entry
 * by its place in [shape], so it does not build a key on each call.
 */
@Stable
internal class HeaderBandTimes(build: () -> HeaderBandEntries) {
    private val liveState = derivedStateOf(structuralEqualityPolicy(), build)
    private var lastLive: HeaderBandEntries? = null
    private var lastShape: HeaderBandEntries? = null

    /** The entries without their times. Composition reads this. */
    val shape: State<HeaderBandEntries> = derivedStateOf(referentialEqualityPolicy()) { shapeOf(live()) }

    /** The current plan's entries. */
    fun live(): HeaderBandEntries = liveState.value

    /** [entry] of [shape] (or of an older shape) with its current times, or [entry] itself when it is gone. */
    @Suppress("UNCHECKED_CAST")
    fun <T : HeaderBandEntry> current(entry: T): T {
        val now = live()
        val index = shapeOf(now).indexOf(entry)
        if (index >= 0) {
            val found = now.all[index]
            if (found::class == entry::class) return found as T
        }
        return now.byKey(entry)
    }

    private fun shapeOf(now: HeaderBandEntries): HeaderBandEntries {
        val previous = lastShape
        if (now === lastLive && previous != null) return previous
        val shape = if (previous != null && previous.isShapeOf(now)) previous else now.withoutTimes()
        lastLive = now
        lastShape = shape
        return shape
    }
}

/** Ordering used everywhere headers are listed: `(sceneIndex, kindOrder, startMs)`. */
internal val HEADER_BAND_ORDER: Comparator<HeaderBandEntry> =
    compareBy<HeaderBandEntry>({ it.sceneIndex }, { it.kindOrder }, { it.startMs })

/**
 * Builds the header band entries for [docSnapshot], ordered by construction so a zero-length
 * transition `s1 → s2` always sorts after every beat of `s1` and before `s2`'s first beat,
 * even though it shares a timestamp with `s2`'s base beat.
 */
internal fun buildHeaderBandEntries(
    docSnapshot: DocumentTimelineSnapshot,
    slideTitleProvider: (slideId: String, sceneIndex: Int) -> String? = { _, _ -> null },
): List<HeaderBandEntry> {
    val slides = docSnapshot.snapshot.slides
    val beatsByScene = docSnapshot.beatHeaders.groupBy { it.sceneIndex }
    val transByScene = docSnapshot.transitionHeaders.associateBy { it.fromSceneIndex }
    val out = ArrayList<HeaderBandEntry>(slides.size + docSnapshot.beatHeaders.size + docSnapshot.transitionHeaders.size)
    for (slide in slides) {
        val beats = beatsByScene[slide.sceneIndex].orEmpty()
        val slideId = beats.firstOrNull()?.slideId
            ?: transByScene[slide.sceneIndex]?.fromSlideId
            ?: "scene-${slide.sceneIndex}"
        val segStart = beats.minOfOrNull { it.startMs } ?: slide.startMs
        val segEnd = transByScene[slide.sceneIndex]?.startMs ?: slide.endMs
        val title = slideTitleProvider(slideId, slide.sceneIndex)?.trim()?.takeIf { it.isNotEmpty() }
        out += HeaderBandEntry.Slide(
            sceneIndex = slide.sceneIndex,
            slideId = slideId,
            label = if (title != null) "${slide.sceneIndex + 1} · $title" else "Slide ${slide.sceneIndex + 1}",
            title = title ?: "Slide ${slide.sceneIndex + 1}",
            startMs = segStart,
            endMs = segEnd.coerceAtLeast(segStart),
            beatCount = slide.beatCount,
        )
    }
    for (b in docSnapshot.beatHeaders) {
        out += HeaderBandEntry.Beat(b, TimelineDisplayNames.beatLabel(b.beatIndex))
    }
    for (t in docSnapshot.transitionHeaders) {
        val toTitle = slideTitleProvider(t.toSlideId, t.toSceneIndex)?.takeIf { it.isNotBlank() }
            ?: "Slide ${t.toSceneIndex + 1}"
        out += HeaderBandEntry.Transition(t, "→ $toTitle · ${TimelineDisplayNames.transitionTypeName(t.transitionSpec.type)}")
    }
    out.sortWith(HEADER_BAND_ORDER)
    return out
}

/**
 * Track rows visible for [mode]: `CurrentSlide` keeps rows of [activeSceneIndex] plus ambient
 * loops whose clock key is declared or referenced by that slide (never loops of other slides).
 * [query] matches plain labels and raw track ids.
 *
 * `CurrentSlide` also lists the element tracks of the transition into the slide (a Magic Move
 * from the previous slide), after the slide's own rows, the same way it lists the transition out
 * of it. Those rows are listed under [activeSceneIndex] ([TimelineTrackRow.sceneIndex]), so
 * [groupTrackRowsByElement] merges a moved or entering element into its row on this slide.
 * Slide-wide transition tracks stay with the slide they leave.
 */
internal fun filterTracksForScope(
    docSnapshot: DocumentTimelineSnapshot,
    mode: TimelineTrackFilterMode,
    activeSceneIndex: Int,
    query: String,
): List<TimelineTrackRow> {
    val tracks = docSnapshot.snapshot.tracks
    val scoped = when (mode) {
        TimelineTrackFilterMode.CurrentSlide -> {
            val own = tracks.filter { row ->
                when {
                    row.sceneIndex != null -> row.sceneIndex == activeSceneIndex
                    else -> trackBelongsToScene(docSnapshot.trackRefsByTrackId[row.trackId], activeSceneIndex)
                }
            }
            val incoming = tracks.mapNotNull { row ->
                val ref = docSnapshot.trackRefsByTrackId[row.trackId] as? DocumentTimelineTrackRef.TransitionTrackBar
                if (ref != null && ref.toSceneIndex == activeSceneIndex && !ref.isSlideWide()) {
                    row.copy(sceneIndex = activeSceneIndex)
                } else {
                    null
                }
            }
            own + incoming
        }
        TimelineTrackFilterMode.AllSlides -> tracks
    }
    val q = query.trim().lowercase()
    if (q.isEmpty()) return scoped
    return scoped.filter { row -> row.label.lowercase().contains(q) || row.trackId.lowercase().contains(q) }
}

/**
 * The slide a row is listed under in the `All` scope: its own scene, or for a shared loop row (which
 * belongs to every slide it plays on, so its own scene is `null`) the first of those slides.
 */
internal fun timelineRowGroupScene(row: TimelineTrackRow, ref: DocumentTimelineTrackRef?): Int? =
    row.sceneIndex ?: (ref as? DocumentTimelineTrackRef.LoopTrackBar)?.sceneIndices?.minOrNull() ?: row.blocks.firstOrNull()?.sceneIndex

/**
 * What the `All` scope says for [sceneIndex] when it lists no rows of its own: "No tracks on this
 * slide", naming any shared loop that plays there but is listed under an earlier slide.
 */
internal fun timelineNoTracksMessage(docSnapshot: DocumentTimelineSnapshot, sceneIndex: Int): String {
    val elsewhere = docSnapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
        .filter { sceneIndex in it.sceneIndices && it.sceneIndices.min() != sceneIndex }
        .sortedBy { it.sceneIndices.min() }
        .joinToString("; ") { "${it.label} is listed under Slide ${it.sceneIndices.min() + 1}" }
    return if (elsewhere.isEmpty()) "No tracks on this slide" else "No tracks on this slide · $elsewhere"
}

private fun trackBelongsToScene(ref: DocumentTimelineTrackRef?, sceneIndex: Int): Boolean = when (ref) {
    is DocumentTimelineTrackRef.LoopTrackBar -> sceneIndex in ref.sceneIndices
    is DocumentTimelineTrackRef.SlideBuildTrack -> ref.sceneIndex == sceneIndex
    is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.sceneIndex == sceneIndex
    is DocumentTimelineTrackRef.TransitionTrackBar -> ref.fromSceneIndex == sceneIndex
    null -> false
}

/** Whether this transition track moves the whole slide (`@transition…`) rather than one element. */
internal fun DocumentTimelineTrackRef.TransitionTrackBar.isSlideWide(): Boolean =
    nodeId.startsWith("@") || trackPlan.kind == TrackKind.TransitionSlide

/** Node id referenced by a timeline track (or `null` for synthetic whole-slide tracks). */
internal fun DocumentTimelineTrackRef.referencedNodeId(): String? = when (this) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> nodeId
    is DocumentTimelineTrackRef.SpecimenTrackBar -> nodeId
    is DocumentTimelineTrackRef.TransitionTrackBar -> nodeId.takeUnless { it.startsWith("@transition") }
    is DocumentTimelineTrackRef.LoopTrackBar -> nodeId
}

/** Whether this track belongs to [slideId] (transitions belong to both of their slides). */
internal fun DocumentTimelineTrackRef.belongsToSlide(slideId: String): Boolean = when (this) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> this.slideId == slideId
    is DocumentTimelineTrackRef.SpecimenTrackBar -> this.slideId == slideId
    is DocumentTimelineTrackRef.TransitionTrackBar -> fromSlideId == slideId || toSlideId == slideId
    is DocumentTimelineTrackRef.LoopTrackBar -> this.slideId == slideId
}

/** Absolute `[startMs, endMs]` covered by [row]'s first block, if any. */
internal fun TimelineTrackRow.timeRange(): Pair<Int, Int>? {
    val b = blocks.firstOrNull() ?: return null
    return b.startMs to (b.startMs + b.durationMs)
}

/**
 * The text a slide clip in the header band shows in [availablePx] (#515): the whole [label]
 * (`3 · Ambient`) when it fits, the label to be cut with an ellipsis when at least the number and the
 * name's first letter fit (`3 · A…`), and otherwise only the slide number (`3`), so even a narrow
 * clip at the minimum window size keeps a readable label. [widthOf] measures a text in pixels.
 */
internal fun slideChipLabel(label: String, sceneIndex: Int, availablePx: Int, widthOf: (String) -> Int): String {
    if (widthOf(label) <= availablePx) return label
    val number = "${sceneIndex + 1}"
    val name = label.substringAfter(" · ", missingDelimiterValue = "")
    if (name.isNotEmpty() && widthOf("$number · ${name.take(1)}…") <= availablePx) return label
    return number
}

/**
 * Visual horizontal bounds and title shift for one slide clip in [TimelineHeaderBand],
 * accounting for adjacent empty-seam hover springs that squeeze neighbors apart to make room
 * for the `+` squircle.
 */
internal data class SlideHeaderVisualSpan(
    val leftX: Float,
    val rightX: Float,
    /** Additional title nudge relative to `leftX` (negative nudges left neighbor's title away from a popping right seam). */
    val leftTitleNudgePx: Float,
)

internal fun computeSlideHeaderVisualSpan(
    baseLeftX: Float,
    baseRightX: Float,
    leftSeamPop: Float,
    rightSeamPop: Float,
    halfGapPx: Float,
    leftNeighborTitleBumpPx: Float,
    leftFixedReservePx: Float = 0f,
    rightFixedReservePx: Float = 0f,
): SlideHeaderVisualSpan {
    val leftSqueeze = leftFixedReservePx.coerceAtLeast(0f) + (halfGapPx * leftSeamPop).coerceAtLeast(0f)
    val rightSqueeze = rightFixedReservePx.coerceAtLeast(0f) + (halfGapPx * rightSeamPop).coerceAtLeast(0f)
    val rawWidth = (baseRightX - baseLeftX).coerceAtLeast(2f)
    val maxSqueezeTotal = (rawWidth - 4f).coerceAtLeast(0f)
    val totalRequested = leftSqueeze + rightSqueeze
    val scale = if (totalRequested > maxSqueezeTotal && totalRequested > 0f) {
        maxSqueezeTotal / totalRequested
    } else {
        1f
    }
    val effLeft = leftSqueeze * scale
    val effRight = rightSqueeze * scale
    val leftTitleNudge = if (rightSeamPop <= 0f || scale <= 0f) 0f else -(leftNeighborTitleBumpPx * rightSeamPop * scale)
    return SlideHeaderVisualSpan(
        leftX = baseLeftX + effLeft,
        rightX = (baseRightX - effRight).coerceAtLeast(baseLeftX + effLeft + 2f),
        leftTitleNudgePx = leftTitleNudge,
    )
}

/**
 * Left edge of the inline `+` (add build) button inside the visible part of the active slide
 * segment `[startX, endX]`, or `null` when that visible part is narrower than the button plus
 * [minSlackPx]. The result is clamped to `[visibleStart + 2, visibleEnd - btnPx - 2]`.
 */
internal fun addBeatButtonLeft(startX: Float, endX: Float, widthPx: Float, btnPx: Float, minSlackPx: Float): Float? {
    val visibleStart = startX.coerceAtLeast(0f)
    val visibleEnd = endX.coerceAtMost(widthPx)
    if (visibleEnd - visibleStart < btnPx + minSlackPx) return null
    val minLeft = visibleStart + 2f
    val maxLeft = visibleEnd - btnPx - 2f
    return (endX - btnPx - 3f).coerceIn(minLeft, maxLeft.coerceAtLeast(minLeft))
}

/**
 * Room a slide label leaves at its right edge: 4dp, or up to 4dp short of the Add Beat button at
 * [addBeatLeftPx] when it shows. The button sits at its settled place, clear of the seam beside it,
 * which can be further in than the span's own right edge.
 */
internal fun slideLabelReservedRightPx(
    spanRightX: Float,
    canvasWidthPx: Float,
    addBeatLeftPx: Float?,
    addBeatPx: Float,
    density: Float,
): Float {
    val gap = 4f * density
    if (addBeatLeftPx == null) return gap
    return (minOf(spanRightX, canvasWidthPx) - addBeatLeftPx + gap).coerceAtLeast(addBeatPx + gap)
}

internal fun slideLabelBoundsPx(
    spanLeftX: Float,
    spanRightX: Float,
    inPillHalfPx: Float,
    outPillHalfPx: Float,
    canvasWidthPx: Float,
    leftTitleNudgePx: Float,
    reservedRightPx: Float,
    density: Float,
): Pair<Float, Int>? {
    val padLeft = 6f * density
    val defaultLeft = (spanLeftX.coerceAtLeast(0f) + padLeft + leftTitleNudgePx).coerceAtLeast(spanLeftX + 3f * density)
    val pillClearedLeft = if (inPillHalfPx > 0f) {
        (spanLeftX + inPillHalfPx + 4f * density).coerceAtLeast(4f * density)
    } else {
        Float.NEGATIVE_INFINITY
    }
    val labelLeft = maxOf(defaultLeft, pillClearedLeft)
    val rightEdge = minOf(spanRightX - outPillHalfPx, canvasWidthPx)
    val labelMax = (rightEdge - labelLeft - reservedRightPx).toInt()
    // Room for at least a one-digit slide number (#515); [slideChipLabel] picks what fits.
    return if (labelMax >= 6 * density) labelLeft to labelMax else null
}
