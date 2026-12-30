package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.ciacola.review.ReviewAnimationRef
import dev.sebastiano.ciacola.review.ReviewAnimationRequest

/**
 * Where a timeline context menu was opened: the clicked bar or beat tick, in its window's root
 * coordinates. [windowToken] identifies the window, so the composer can tell whether the anchor is
 * in the same window as the stage.
 */
internal data class TimelineMenuAnchor(val boundsInRoot: Rect, val windowToken: Any?)

/**
 * Turns a right-click in a track row into a [TimelineMenuAnchor]: the clicked bar when the click is
 * on one, otherwise the whole row. Plain fields, not state: they are read only when a menu opens.
 */
internal class TimelineRowAnchorTracker(private val windowToken: Any?) {
    var rowCoordinates: LayoutCoordinates? = null
    var laneCoordinates: LayoutCoordinates? = null
    private var barAnchor: TimelineMenuAnchor? = null

    /** Records the bar at [left]..[left]+[width] in lane coordinates, or no bar when [left] is null. */
    fun onSecondaryPress(left: Float?, width: Float?) {
        val lane = laneCoordinates?.takeIf { it.isAttached }
        barAnchor = if (left != null && width != null && lane != null) {
            // Only the part of the bar the lane shows: a bar scrolled half out of view is clipped.
            val laneWidth = lane.size.width.toFloat()
            val visibleLeft = left.coerceIn(0f, laneWidth)
            val visibleRight = (left + width).coerceIn(visibleLeft, laneWidth)
            val topLeft = runCatching { lane.localToRoot(Offset(visibleLeft, 0f)) }.getOrNull()
            topLeft?.let {
                TimelineMenuAnchor(Rect(it.x, it.y, it.x + (visibleRight - visibleLeft), it.y + lane.size.height), windowToken)
            }
        } else {
            null
        }
    }

    fun anchor(): TimelineMenuAnchor? = barAnchor ?: rowCoordinates?.takeIf { it.isAttached }?.let { row ->
        runCatching { row.boundsInRoot() }.getOrNull()?.let { TimelineMenuAnchor(it, windowToken) }
    }
}

@Composable
internal fun rememberTimelineRowAnchorTracker(key: Any): TimelineRowAnchorTracker {
    val windowToken = LocalWindowInfo.current
    return remember(key, windowToken) { TimelineRowAnchorTracker(windowToken) }
}

/** [this] as a [TimelineMenuAnchor] in the window identified by [LocalWindowInfo], when attached. */
internal fun LayoutCoordinates.timelineMenuAnchor(windowToken: Any?): TimelineMenuAnchor? =
    takeIf { it.isAttached }?.let { runCatching { it.boundsInRoot() }.getOrNull() }?.let { TimelineMenuAnchor(it, windowToken) }

/**
 * The "Ask Agent…" request for the animation behind [ref]: a build bar or a transition bar. Other
 * rows (specimen tracks, loops) give null, so the menu leaves the row out. A read-only deck gives
 * a request too: the agent edits the file, not Studio.
 */
internal fun DocumentTimelineController.askAgentRequestFor(
    ref: DocumentTimelineTrackRef?,
    elementLabel: String,
    anchor: TimelineMenuAnchor?,
): ReviewAnimationRequest? {
    val doc = store.document
    return when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> {
            val slide = doc.slides.firstOrNull { it.id == ref.slideId } ?: return null
            val build = slide.findNode(ref.nodeId)?.builds?.getOrNull(ref.buildIndex) ?: return null
            ReviewAnimationRequest(
                animation = ReviewAnimationRef(
                    kind = ReviewAnimationKind.Build,
                    slideId = ref.slideId,
                    nodeId = ref.nodeId,
                    buildIndex = ref.buildIndex,
                    buildId = build.id ?: ref.buildId,
                    beat = build.beat,
                    elementLabel = elementLabel,
                    summary = buildAnimationSummary(build, ref.trackPlan),
                ),
                sceneIndex = ref.sceneIndex,
                frameIndex = build.beat,
                anchorBoundsInRoot = anchor?.boundsInRoot,
                anchorWindowToken = anchor?.windowToken,
            )
        }
        is DocumentTimelineTrackRef.TransitionTrackBar -> {
            val from = doc.slides.firstOrNull { it.id == ref.fromSlideId } ?: return null
            transitionRequest(
                from = from,
                toSlideId = ref.toSlideId,
                fromSceneIndex = ref.fromSceneIndex,
                nodeId = ref.nodeId,
                nodeSlideId = ref.toSlideId.takeIf { ref.trackPlan.kind.namesArrivingElement },
                elementLabel = elementLabel,
                summary = from.transition?.let(::transitionSummary).orEmpty(),
                anchor = anchor,
            )
        }
        else -> null
    }
}

/**
 * The "Ask Agent…" request for the whole slide transition behind a header-band pill ([info]): no
 * element, so the comment is about the `transition` of the slide it leaves. A seam with no
 * transition (no pill) gives null.
 */
internal fun DocumentTimelineController.askAgentRequestForTransition(
    info: DocumentTransitionHeaderInfo,
    anchor: TimelineMenuAnchor?,
): ReviewAnimationRequest? {
    if (info.transitionSpec.type == TransitionType.None || info.segmentMs <= 0) return null
    val from = store.document.slides.firstOrNull { it.id == info.fromSlideId } ?: return null
    return transitionRequest(
        from = from,
        toSlideId = info.toSlideId,
        fromSceneIndex = info.fromSceneIndex,
        nodeId = null,
        nodeSlideId = null,
        elementLabel = "Slide ${info.fromSceneIndex + 1} → Slide ${info.toSceneIndex + 1}",
        // The pill shows the transition that plays, which can come from the deck's motion defaults.
        summary = transitionSummary(info.transitionSpec),
        anchor = anchor,
    )
}

/** Whether a transition track of this kind has the id that its element has on the slide the transition leads to. */
private val TrackKind.namesArrivingElement: Boolean
    get() = this == TrackKind.TransitionMove || this == TrackKind.TransitionEnter

/** A transition request: it plays after the last Build Step of [from], so the comment sits there. */
private fun transitionRequest(
    from: SlideSpec,
    toSlideId: String,
    fromSceneIndex: Int,
    nodeId: String?,
    nodeSlideId: String?,
    elementLabel: String,
    summary: String,
    anchor: TimelineMenuAnchor?,
): ReviewAnimationRequest {
    val lastBeat = (from.beats.size - 1).coerceAtLeast(0)
    return ReviewAnimationRequest(
        animation = ReviewAnimationRef(
            kind = ReviewAnimationKind.Transition,
            slideId = from.id,
            toSlideId = toSlideId,
            nodeId = nodeId,
            nodeSlideId = nodeSlideId,
            beat = lastBeat,
            elementLabel = elementLabel,
            summary = summary,
        ),
        sceneIndex = fromSceneIndex,
        frameIndex = lastBeat,
        anchorBoundsInRoot = anchor?.boundsInRoot,
        anchorWindowToken = anchor?.windowToken,
    )
}

/** The "Ask Agent…" request for Build Step [beatIndex] of [slideId], or null when there is no such step. */
internal fun DocumentTimelineController.askAgentRequestForBeat(
    slideId: String,
    sceneIndex: Int,
    beatIndex: Int,
    anchor: TimelineMenuAnchor?,
): ReviewAnimationRequest? {
    val slide = store.document.slides.firstOrNull { it.id == slideId } ?: return null
    if (beatIndex !in slide.beats.indices) return null
    val animated = slide.allNodes().sumOf { node -> node.builds.count { it.beat == beatIndex } }
    return ReviewAnimationRequest(
        animation = ReviewAnimationRef(
            kind = ReviewAnimationKind.BuildStep,
            slideId = slideId,
            beat = beatIndex,
            summary = if (animated == 1) "1 animation starts on this Build Step" else "$animated animations start on this Build Step",
        ),
        sceneIndex = sceneIndex,
        frameIndex = beatIndex,
        anchorBoundsInRoot = anchor?.boundsInRoot,
        anchorWindowToken = anchor?.windowToken,
    )
}

/**
 * A one-line description of [build]: its kind and effect, then delay, duration and easing. Values
 * the deck does not set are marked "default"; the duration and easing then show what the timeline
 * plans to play ([plan]).
 */
internal fun buildAnimationSummary(build: Build, plan: TrackPlan?): String = buildList {
    add(
        when (build) {
            is Build.Enter -> "enter ${build.effect}"
            is Build.Exit -> "exit ${build.effect}"
            is Build.Emphasis -> "emphasis ${build.effect}"
            is Build.Change -> if (build.morph != null) "change (text morph)" else "change"
            is Build.Playback -> "playback ${build.action.name.lowercase()}"
            is Build.Sim -> "sim ${build.action.name.lowercase()}"
        },
    )
    build.after?.let { add("after $it") }
    add(build.delayMs?.let { "delay $it ms" } ?: "delay default (0 ms)")
    val plannedMs = plan?.let { (it.endMs - it.startMs).coerceAtLeast(0) }
    add(
        build.durationMs?.let { "duration $it ms" }
            ?: plannedMs?.let { "duration default ($it ms)" }
            ?: "duration default",
    )
    add(
        build.curve?.let { "easing ${curveLabel(it)}" }
            ?: when {
                plan == null || plan.useEffectDefaultCurve -> "easing default (the effect's own)"
                else -> "easing default (${curveLabel(plan.curve)})"
            },
    )
}.joinToString(" · ")

/** A one-line description of a slide transition: type, delay, duration and easing. */
internal fun transitionSummary(spec: TransitionSpec): String = buildList {
    add(buildString {
        append(spec.type.name.replaceFirstChar { it.lowercase() })
        spec.direction?.let { append(" ").append(it) }
    })
    add(spec.delayMs?.let { "delay $it ms" } ?: "delay default (0 ms)")
    add(spec.durationMs?.let { "duration $it ms" } ?: "duration default")
    add(spec.curve?.let { "easing ${curveLabel(it)}" } ?: "easing default")
}.joinToString(" · ")

/** How a [Curve] is written, close to its `.deck.json` form. */
internal fun curveLabel(curve: Curve): String = when (curve) {
    is Curve.Preset -> curve.name
    is Curve.Bezier -> "cubicBezier(${curve.x1}, ${curve.y1}, ${curve.x2}, ${curve.y2})"
    is Curve.Spring -> "spring(damping ${curve.damping}, stiffness ${curve.stiffness})"
}

private fun SlideSpec.allNodes(): List<NodeSpec> {
    val out = ArrayList<NodeSpec>()
    fun walk(list: List<NodeSpec>) {
        for (node in list) {
            out += node
            walk(node.children)
        }
    }
    walk(nodes)
    return out
}

private fun SlideSpec.findNode(nodeId: String): NodeSpec? = allNodes().firstOrNull { it.id == nodeId }
