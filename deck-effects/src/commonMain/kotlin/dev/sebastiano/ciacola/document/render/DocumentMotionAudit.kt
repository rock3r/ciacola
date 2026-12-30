package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.withoutSteps
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.SlideLayerComposition
import dev.sebastiano.ciacola.effects.v2.composeSlideTransition

/** What is wrong with a motion. */
enum class MotionFaultKind {
    /** The element is in another place, size or angle from one moment to the next. */
    Jump,

    /** The element shows all at once. */
    PopIn,

    /** The element goes away all at once. */
    PopOut,

    /** The element turns back twice in three frames. */
    DoubleReversal,

    /** The element has a value that is not a number, or is too large to draw. */
    NotANumber,
}

/** When in the motion a fault happens. */
enum class MotionFaultPlace { FirstFrame, During, LastFrame }

/** One fault that [auditDocumentMotion] found. */
@Immutable
data class MotionFinding(
    val slideId: String,
    /** The step whose builds play, where 0 is the arrival of the slide. `null` in a slide transition. */
    val step: Int?,
    /** The slide that a transition goes to. `null` in a step. */
    val toSlideId: String?,
    /** The slide that has the element: one of the two slides of a transition. */
    val elementSlideId: String,
    /** The element, or `null` when the whole slide moves in a transition. */
    val elementId: String?,
    val kind: MotionFaultKind,
    val place: MotionFaultPlace,
    /** The time from the start of the step or the transition. */
    val timeMs: Float,
    /**
     * How big the fault is: stage pixels for a jump and a double reversal, a share of the whole (0 to 1) for
     * a pop, and 0 for a value that is not a number.
     */
    val size: Double,
)

/**
 * Plays every step and every slide transition of [document] without drawing it, and lists the elements
 * whose motion breaks. Skipped slides do not play, so the audit leaves them out.
 *
 * Every element is compared with its state at rest before the first frame and after the last one, and with
 * itself from frame to frame at 60 frames a second. See [checkSeries] for how a fault is told from a fast
 * motion.
 *
 * These cuts are meant, so they are not faults:
 * - `appear`, and a build, piece or move that is shorter than one frame: they are how a deck asks for a cut.
 * - The transition `none`, and Magic Move without `fadeUnmatched`: the same, for slides and lone objects.
 * - An emphasis or a channel with a square or saw wave, two keyframes at one time or an empty window:
 *   those shapes have steps by definition.
 * - The steps of a build with `fps`. The audit plays such a build smoothly, so it still finds other faults in it.
 *
 * These things are not measured, so they never give a finding:
 * - What a text, a chart or a table shows while it comes in by pieces (`keyboard`, `by: word`, `by: series`
 *   and the like), and the letters of `scramble` and `fontCycle`: the pieces are drawn from the text layout.
 * - Effects that a shader or a repeater draws, particles, video frames and what a specimen draws.
 * - Properties that switch halfway by design: fills and strokes of different kinds, images, line styles and
 *   heads, the mode of a loupe, the kind of a shape, the clip of a container that travels.
 * - The place of an element that its container or its alignment puts there. It is known only after layout.
 * - The size of an element that has none for a part of the step.
 * - The content of a container that travels in a Magic Move, and the middle of the other transitions.
 * - An element that leaves its place and is back before the next frame, unless it is away just before a
 *   build or a move ends (see [sampleTimes]).
 *
 * [specimens] gives the length of the builds that play a specimen. Without it, they are left out.
 */
fun auditDocumentMotion(
    document: DeckDocument,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
): List<MotionFinding> = DocumentMotionAudit(ZoomNavigation.resolveReprises(document), specimens) {}.run()

/**
 * The part of [auditDocumentMotion] about the steps of the slide [slideId]. It reads no other slide.
 *
 * The return slides of [document] have to be filled in ([ZoomNavigation.resolveReprises]). [checkActive] is
 * called before each step and each element, and can throw to stop the audit.
 */
fun auditSlideSteps(
    document: DeckDocument,
    slideId: String,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    checkActive: () -> Unit = {},
): List<MotionFinding> = DocumentMotionAudit(document, specimens, checkActive).runSteps(slideId)

/**
 * The part of [auditDocumentMotion] about the transition from [fromSlideId] to [toSlideId]. It reads no
 * other slide. See [auditSlideSteps] for [document] and [checkActive].
 */
fun auditSlideTransition(
    document: DeckDocument,
    fromSlideId: String,
    toSlideId: String,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    checkActive: () -> Unit = {},
): List<MotionFinding> = DocumentMotionAudit(document, specimens, checkActive).runTransition(fromSlideId, toSlideId)

private class DocumentMotionAudit(
    private val document: DeckDocument,
    private val specimens: DeckSpecimenRegistry,
    private val checkActive: () -> Unit,
) {
    private val themeSpec = resolveActiveThemeSpec(document)
    private val theme = resolveDeckTheme(document)
    private val stageSize = Size(document.stage.width.toFloat(), document.stage.height.toFloat())
    private val stageW = stageSize.width.toDouble()
    private val stageH = stageSize.height.toDouble()
    private val colors = HashMap<String?, DocumentColorResolver>()
    private val findings = ArrayList<MotionFinding>()

    fun run(): List<MotionFinding> {
        val slides = document.slides.filterNot { it.skipped }
        for ((index, slide) in slides.withIndex()) {
            auditSteps(slide)
            slides.getOrNull(index + 1)?.let { auditTransition(slide, it) }
        }
        return findings
    }

    fun runSteps(slideId: String): List<MotionFinding> {
        document.slides.firstOrNull { it.id == slideId }?.let(::auditSteps)
        return findings
    }

    fun runTransition(fromSlideId: String, toSlideId: String): List<MotionFinding> {
        val from = document.slides.firstOrNull { it.id == fromSlideId }
        val to = document.slides.firstOrNull { it.id == toSlideId }
        if (from != null && to != null) auditTransition(from, to)
        return findings
    }

    private fun auditSteps(slide: SlideSpec) {
        // A slide that returns to another one arrives as it was left, so it has no steps to play.
        if (slide.settledFromBeat != null) return
        for (beat in slide.beats.indices) {
            checkActive()
            auditStep(slide, beat)
        }
    }

    private fun probe(slide: SlideSpec, plan: SegmentPlan) = SlideMotionProbe(slide, plan, stageSize, colorsOf(slide))

    private fun colorsOf(slide: SlideSpec): DocumentColorResolver = colors.getOrPut(slide.palette) {
        DocumentColorResolver(
            themeSpec = themeSpec,
            baseTheme = theme,
            slidePaletteSpec = slide.palette?.let { document.palettes[it] },
        )
    }

    private fun auditStep(slide: SlideSpec, beat: Int) {
        val plan = skipInvalid { SegmentPlanner.planSegment(document, slide.id, beat, specimens = specimens).withoutSteps() } ?: return
        if (plan.segmentMs <= 0) return
        val probe = probe(slide, plan)
        val effMs = plan.segmentMs.toFloat()
        val segment = if (beat == 0) DocSegment.Entrance(slide.id) else DocSegment.Beat(slide.id, beat - 1)
        val before = if (beat == 0) DocSegment.AtStart(slide.id) else DocSegment.Rest(slide.id, beat - 1)
        val loop = if (slideLoopsAtBeat(slide, beat)) HeldLoop(plan, effMs) else null
        val first = Moment(DeckClock(before, 0f, 0f))
        val last = Moment(DeckClock(DocSegment.Rest(slide.id, beat), 0f, 0f), loop)
        val grid = sampleTimes(plan).map { it to Moment(DeckClock(segment, it.timeMs, effMs)) }
        val allMoments = listOf(first) + grid.map { it.second } + last
        val seamMoments = listOf(first, grid.first().second, grid.last().second, last)

        // The elements that pop take what is inside them along. Only the outer one is reported.
        val pops = HashMap<SlideElement, List<SeriesFault>>()
        for (element in probe.elements) {
            checkActive()
            if (element.raw.kind == NodeKind.Particles) continue
            val isActive = probe.isActive(element)
            val faults = skipInvalid {
                val traits = probe.traits(element) { if (probe.isActive(it)) allMoments else seamMoments }
                val samples = ArrayList<PoseSample>()
                samples += PoseSample(0f, probe.pose(element, first, traits), SamplePlace.Before)
                for ((time, moment) in if (isActive) grid else listOf(grid.first(), grid.last())) {
                    samples += PoseSample(time.timeMs, probe.pose(element, moment, traits), SamplePlace.During, time.onGrid)
                }
                samples += PoseSample(effMs, probe.pose(element, last, traits), SamplePlace.After)
                checkSeries(
                    PoseSeries(
                        samples = samples,
                        segmentMs = effMs,
                        isSampledThroughout = isActive,
                        measuresVisibility = traits.getValue(element).measuresVisibility,
                        cuts = probe.cuts(element),
                        shakes = probe.shakes(element),
                        poseAt = { t -> probe.pose(element, Moment(DeckClock(segment, t, effMs)), traits) },
                    ),
                )
            }.orEmpty()
            val outer = element.ancestors.flatMap { pops[it].orEmpty() }
            val own = faults.filterNot { fault -> fault.isPop && outer.any { it.kind == fault.kind && it.timeMs in fault.timeMs - 1f..fault.timeMs + 1f } }
            pops[element] = faults.filter { it.isPop }
            for (fault in own) report(slide.id, beat, null, slide.id, element.raw.id, fault)
        }
    }

    private fun auditTransition(from: SlideSpec, to: SlideSpec) {
        checkActive()
        val transition = effectiveSlideTransition(from, themeSpec)
        if (transition.type == TransitionType.None) return
        val plan = skipInvalid { SegmentPlanner.planTransition(document, from.id, to.id, specimens = specimens) } ?: return
        if (plan.segmentMs <= 0) return
        if (transition.type == TransitionType.MagicMove) {
            auditMagicMove(from, to, transition, plan)
        } else {
            skipInvalid { auditSlideLayers(from, to, transition, plan) }
        }
    }

    /**
     * A transition that moves whole slides has to start with the first slide at rest and end with the second
     * one at rest. The middle is not compared: a flip or a cube swaps the slides there on purpose.
     */
    private fun auditSlideLayers(from: SlideSpec, to: SlideSpec, transition: TransitionSpec, plan: SegmentPlan) {
        val track = plan.tracks.firstOrNull { it.kind == TrackKind.TransitionSlide } ?: return
        if (track.durationMs < AUDIT_FRAME_MS) return
        val zoomRect = if (transition.type == TransitionType.Zoom) zoomTransitionRect(transition, from, to, stageSize) else null
        val composed = transition.toSlideTransitionV2(colorsOf(from), themeSpec?.motion, zoomRect)
        fun poseAt(timeMs: Float, outgoing: Boolean): MotionPose {
            val progress = ((timeMs - track.startMs) / track.durationMs).coerceIn(0f, 1f)
            val composition = composeSlideTransition(composed, progress, stageSize)
            val slide = if (outgoing) composition.slideA else composition.slideB
            return slidePose(slide, composition.veil?.alpha ?: 0f)
        }
        val rest = MotionPose(layerCorners(stageW, stageH, LayerState.Identity, Affine2D.Identity), 1.0, 1.0)
        val times = sampleTimes(plan)
        val end = plan.segmentMs.toFloat()
        for (outgoing in listOf(true, false)) {
            val poses = times.map { PoseSample(it.timeMs, poseAt(it.timeMs, outgoing), SamplePlace.During) }
            val broken = poses.firstOrNull { !it.pose.isUsable }
            val samples = when {
                broken != null -> listOf(broken)
                outgoing -> listOf(PoseSample(0f, rest, SamplePlace.Before), poses.first())
                else -> listOf(poses.last(), PoseSample(end, rest, SamplePlace.After))
            }
            val slideId = if (outgoing) from.id else to.id
            for (fault in checkSeries(seamsOnly(samples, end))) report(from.id, null, to.id, slideId, null, fault)
        }
    }

    private fun slidePose(slide: SlideLayerComposition, veilAlpha: Float): MotionPose {
        val shows = if (slide.visible) layerVisibility(slide.layer, stageW, stageH) else 0.0
        return MotionPose(layerCorners(stageW, stageH, slide.layer, Affine2D.Identity), 1.0, shows * (1.0 - veilAlpha))
    }

    private fun seamsOnly(samples: List<PoseSample>, segmentMs: Float) = PoseSeries(
        samples = samples,
        segmentMs = segmentMs,
        isSampledThroughout = false,
        measuresVisibility = true,
        cuts = emptyList(),
        shakes = emptyList(),
        poseAt = { samples.first().pose },
    )

    private fun auditMagicMove(from: SlideSpec, to: SlideSpec, transition: TransitionSpec, plan: SegmentPlan) {
        val fromProbe = probe(from, SegmentPlan.Empty)
        val toProbe = probe(to, SegmentPlan.Empty)
        val leaving = Moment(DeckClock(DocSegment.Rest(from.id, from.beats.lastIndex.coerceAtLeast(0)), 0f, 0f))
        val arriving = Moment(DeckClock(DocSegment.AtStart(to.id), 0f, 0f))
        val pairs = skipInvalid { CrossSlideGeometry.matchCrossSlidePairs(from, to, document.stage).pairs } ?: return
        for (pair in pairs) {
            checkActive()
            if (pair.kind == NodeKind.Particles) continue
            val track = plan.tracks.firstOrNull { it.kind == TrackKind.TransitionMove && it.nodeId == pair.nodeId } ?: continue
            val start = fromProbe.element(pair.fromNodeId) ?: continue
            val end = toProbe.element(pair.nodeId) ?: continue
            val faults = skipInvalid {
                val before = fromProbe.restOnStage(start, leaving)
                val after = toProbe.restOnStage(end, arriving)
                val travels = pair.isDocumentDetermined && before.isPlaced && after.isPlaced
                val w = if (before.width != null && after.width != null) null else UNKNOWN_WIDTH
                val h = if (before.height != null && after.height != null) null else UNKNOWN_HEIGHT
                checkMove(plan, track, before.pose(w, h, travels, stageSize), after.pose(w, h, travels, stageSize)) { t ->
                    travellingPose(pair, track, DeckClock(DocSegment.Cross(from.id, to.id), t, plan.segmentMs.toFloat()), transition, to, from, w, h, travels)
                }
            }
            for (fault in faults.orEmpty()) report(from.id, null, to.id, to.id, pair.nodeId, fault)
        }
        auditLoneObjects(from, to, transition, plan, fromProbe, toProbe, leaving, arriving)
    }

    private fun travellingPose(
        pair: MatchedPair,
        track: TrackPlan,
        clock: DeckClock,
        transition: TransitionSpec,
        to: SlideSpec,
        from: SlideSpec,
        width: Double?,
        height: Double?,
        travels: Boolean,
    ): MotionPose {
        val move = DocumentMotionEvaluator.evaluateTravellingNode(
            pair = pair,
            moveTrack = track,
            clock = clock,
            transitionSpec = transition,
            colorResolver = colorsOf(from),
            toSlideTransition = to.transition,
            fromSlideLastBeat = from.beats.lastIndex.coerceAtLeast(0),
            themeMotion = themeSpec?.motion,
        )
        val node = move.resolvedNode
        val shift = Affine2D.translation(move.pathOffset.x.toDouble(), move.pathOffset.y.toDouble())
        return StageRest(
            affine = if (travels) shift * move.transform.toAffine() else null,
            width = node.frame?.w,
            height = node.layoutFrameHeight,
            opacity = move.opacity.toDouble(),
        ).pose(width, height, travels, stageSize)
    }

    /** The objects that are on one of the two slides only. They fade, or play the effect of the transition. */
    private fun auditLoneObjects(
        from: SlideSpec,
        to: SlideSpec,
        transition: TransitionSpec,
        plan: SegmentPlan,
        fromProbe: SlideMotionProbe,
        toProbe: SlideMotionProbe,
        leaving: Moment,
        arriving: Moment,
    ) {
        fun atRest(id: String, exiting: Boolean): NodeSpec? {
            val probe = if (exiting) fromProbe else toProbe
            return probe.element(id)?.let { probe.frame(it, if (exiting) leaving else arriving).resolvedNode }
        }
        val effectsAt = HashMap<Float, MagicMoveUnmatchedEffects>()
        fun effects(t: Float) = effectsAt.getOrPut(t) {
            MagicMoveUnmatchedEffects.evaluate(
                transition = transition,
                plan = plan,
                tMs = t,
                nodesById = { id -> atRest(id, exiting = true) ?: atRest(id, exiting = false) },
                stageSize = stageSize,
                density = AUDIT_DENSITY,
                reducedMotion = false,
                colorResolver = colorsOf(from),
                nodeOnSide = { id, exiting -> atRest(id, exiting) },
            )
        }
        for (track in plan.tracks) {
            val exiting = when (track.kind) {
                TrackKind.TransitionExit -> true
                TrackKind.TransitionEnter -> false
                else -> continue
            }
            checkActive()
            val probe = if (exiting) fromProbe else toProbe
            val element = probe.element(track.nodeId) ?: continue
            if (element.raw.kind == NodeKind.Particles) continue
            if (MagicMoveUnmatchedEffects.effectFor(transition, element.raw, exiting) in CUT_EFFECTS) continue
            val faults = skipInvalid {
                val rest = probe.restOnStage(element, if (exiting) leaving else arriving)
                val shown = rest.pose(null, null, rest.isPlaced, stageSize)
                val hidden = MotionPose(shown.corners, 1.0, 0.0)
                checkMove(plan, track, if (exiting) shown else hidden, if (exiting) hidden else shown) { t ->
                    val layer = effects(t).let { if (exiting) it.exits else it.enters }[track.nodeId]
                        ?: LayerState(alpha = if (exiting) 1f - track.progressAt(t) else track.progressAt(t))
                    rest.pose(null, null, rest.isPlaced, stageSize, layer)
                }
            }
            for (fault in faults.orEmpty()) report(from.id, null, to.id, if (exiting) from.id else to.id, track.nodeId, fault)
        }
    }

    /** Checks one object of a Magic Move against its states at rest on the two slides. */
    private fun checkMove(
        plan: SegmentPlan,
        track: TrackPlan,
        before: MotionPose,
        after: MotionPose,
        poseAt: (Float) -> MotionPose,
    ): List<SeriesFault> {
        val end = plan.segmentMs.toFloat()
        val samples = listOf(PoseSample(0f, before, SamplePlace.Before)) +
            sampleTimes(plan).map { PoseSample(it.timeMs, poseAt(it.timeMs), SamplePlace.During, it.onGrid) } +
            PoseSample(end, after, SamplePlace.After)
        return checkSeries(
            PoseSeries(
                samples = samples,
                segmentMs = end,
                isSampledThroughout = true,
                measuresVisibility = true,
                cuts = if (track.durationMs < AUDIT_FRAME_MS) listOf(track.range()) else emptyList(),
                shakes = emptyList(),
                poseAt = poseAt,
            ),
        )
    }

    private fun report(slideId: String, step: Int?, toSlideId: String?, elementSlideId: String, elementId: String?, fault: SeriesFault) {
        findings += MotionFinding(slideId, step, toSlideId, elementSlideId, elementId, fault.kind, fault.place, fault.timeMs, fault.size)
    }
}

private val SeriesFault.isPop: Boolean get() = kind == MotionFaultKind.PopIn || kind == MotionFaultKind.PopOut

/** A change that does not decode has its own check, so the audit leaves out what it belongs to. */
private inline fun <T> skipInvalid(block: () -> T): T? = try {
    block()
} catch (_: IllegalArgumentException) {
    null
}

/** A time to look at. [onGrid] is true when it is one frame after the last one like it. */
internal class SampleTime(val timeMs: Float, val onGrid: Boolean)

/**
 * Every frame of [plan] at 60 frames a second, its last moment, and every moment a track or a piece starts
 * or ends: a build often breaks there, and those times are seldom on a frame.
 *
 * It also has a time just before each track ends. An eased curve can round to its end value a little before
 * the end, and an element that is wrong only in that time looks right in all other samples. This costs one
 * more pose for each moving element and each end: about 3 percent for one build of half a second.
 */
internal fun sampleTimes(plan: SegmentPlan): List<SampleTime> {
    val end = plan.segmentMs.toFloat()
    // The first moment is always in it, also when the whole step takes one millisecond.
    val grid = listOf(0f) + generateSequence(1) { it + 1 }.map { it * AUDIT_FRAME_MS }.takeWhile { it < end - 1f }
    val times = grid.mapTo(ArrayList()) { SampleTime(it, onGrid = true) }
    times += SampleTime(end, onGrid = end - grid.last() >= AUDIT_FRAME_MS / 2f)
    val edges = plan.tracks.flatMap { track ->
        listOf(track.startMs, track.endMs) + track.pieces?.slots.orEmpty().flatMap { listOf(track.startMs + it.startMs, track.startMs + it.endMs) }
    }
    for (edge in edges.distinct()) {
        val time = edge.toFloat()
        if (time <= 0f || time >= end) continue
        if (times.none { it.timeMs in time - 1f..time + 1f }) times += SampleTime(time, onGrid = false)
    }
    for (trackEnd in plan.tracks.map { it.endMs }.distinct()) {
        val time = trackEnd - BREAK_MS
        if (time <= 0f || trackEnd > plan.segmentMs) continue
        if (times.none { it.timeMs > time && it.timeMs <= trackEnd + 1f }) times += SampleTime(trackEnd.toFloat(), onGrid = false)
        times += SampleTime(time, onGrid = false)
    }
    return times.sortedBy { it.timeMs }
}
