package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ClipPlayback
import dev.sebastiano.ciacola.document.ClipPlayhead
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.clipRetainKey
import dev.sebastiano.ciacola.document.render.isPlayableDocumentClip
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Resolves `(slideId, beatIndex)` hotspot reports from [PlaybackFrameBudgetSampler] into
 * plain-English [DocumentLintIssue] insights (`LintSeverity.Insight`, code
 * [PlaybackInsightRules.FRAME_BUDGET_DROP]), attributes an unambiguous heavy element when one is
 * active on that beat, and filters against [InsightsIgnoreStore].
 */
object DocumentDeckPlaybackInsights {

    private data class CandidateNode(
        val node: NodeSpec,
        val weight: Int,
    )

    /**
     * Converts recorded [hotspots] into filtered [DocumentLintIssue] items ready for `Issues → Insights`
     * and headless CLI reports.
     */
    fun buildIssues(
        document: DeckDocument,
        hotspots: List<PlaybackHotspotReport>,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        themeName: String? = null,
        ignoreStore: InsightsIgnoreStore? = null,
        thresholds: PlaybackFrameBudgetThresholds = PlaybackFrameBudgetThresholds(),
    ): List<DocumentLintIssue> {
        if (hotspots.isEmpty()) return emptyList()

        val slideIndexById = HashMap<String, Int>(document.slides.size)
        document.slides.forEachIndexed { idx, slide -> slideIndexById[slide.id] = idx }

        val raw = hotspots.mapNotNull { report ->
            val slideIdx = slideIndexById[report.slideId] ?: return@mapNotNull null
            val slide = document.slides.getOrNull(slideIdx) ?: return@mapNotNull null
            val beatIdx = report.beatIndex.coerceIn(0, (slide.beats.size - 1).coerceAtLeast(0))
            val hotspotNode = attributeHotspotNode(slide = slide, beatIndex = beatIdx, specimens = specimens)
            val nodeId = hotspotNode?.id
            val bounds = hotspotNode?.frame?.let { f ->
                val x = (f.x ?: 0.0).toFloat()
                val y = (f.y ?: 0.0).toFloat()
                val w = (f.w ?: 0.0).toFloat()
                val h = (f.h ?: 0.0).toFloat()
                if (w > 0f && h > 0f) Rect(x, y, x + w, y + h) else Rect.Zero
            } ?: Rect.Zero

            val approxFps = report.effectiveFps.roundToInt().coerceIn(1, 120)
            val targetMsText = String.format(Locale.US, "%.1f", thresholds.targetFrameBudgetMs)
            // A custom CLI budget (e.g. 33.3 ms for software rendering) is a different fps target.
            val targetFps = (1_000.0 / thresholds.targetFrameBudgetMs).roundToInt().coerceAtLeast(1)
            val p95Text = String.format(Locale.US, "%.1f", report.p95FrameMs)
            val maxText = String.format(Locale.US, "%.1f", report.maxFrameMs)
            val reasonSentence = when (report.reason) {
                PlaybackDropReason.SustainedSlowCadence ->
                    "Playback dropped to ~${approxFps} fps on ${DeckDisplayNames.beatDisplayName(beatIdx)} (p95 ${p95Text} ms vs ${targetMsText} ms ${targetFps} fps budget across ${report.sampleCount} frames)."
                PlaybackDropReason.ConsecutiveSlowFrames ->
                    "Playback dropped below ${targetFps} fps on ${DeckDisplayNames.beatDisplayName(beatIdx)} (~${approxFps} fps, ${report.maxConsecutiveSlowFrames} consecutive slow frames, p95 ${p95Text} ms)."
                PlaybackDropReason.ConfirmedMultiFrameStall ->
                    "Playback stalled on ${DeckDisplayNames.beatDisplayName(beatIdx)} (peak ${maxText} ms, p95 ${p95Text} ms vs ${targetMsText} ms budget)."
            }
            val title = "Dropped below ${targetFps} fps (~${approxFps} fps)"
            val detail = if (nodeId != null) {
                "$reasonSentence Heavy active element '$nodeId'."
            } else {
                reasonSentence
            }

            DocumentLintIssue(
                id = "insight:${PlaybackInsightRules.FRAME_BUDGET_DROP}:${slide.id}:b$beatIdx",
                code = PlaybackInsightRules.FRAME_BUDGET_DROP,
                severity = LintSeverity.Insight,
                source = DocumentLintSource.PlaybackPerformance,
                slideIndex = slideIdx,
                slideId = slide.id,
                beatIndex = beatIdx,
                nodeId = nodeId,
                themeName = themeName,
                title = title,
                detail = detail,
                stageBounds = bounds,
            )
        }

        return applyIgnores(raw, ignoreStore)
    }

    /** Filters [DocumentLintSource.PlaybackPerformance] issues against [ignoreStore]. */
    fun applyIgnores(
        issues: List<DocumentLintIssue>,
        ignoreStore: InsightsIgnoreStore?,
    ): List<DocumentLintIssue> {
        if (ignoreStore == null || issues.isEmpty()) return issues
        val perfIssues = issues.filter { it.source == DocumentLintSource.PlaybackPerformance }
        if (perfIssues.isEmpty()) return issues
        val kept = ignoreStore.filterUnignored(
            items = perfIssues,
            ruleOf = { it.code },
            slideIdOf = { it.slideId },
            nodeIdOf = { it.nodeId },
        )
        val keptIds = kept.mapTo(HashSet(kept.size)) { it.id }
        return issues.filter { it.source != DocumentLintSource.PlaybackPerformance || it.id in keptIds }
    }

    /**
     * Determines whether a resting slide beat has continuous active motion (mounted specimen loops,
     * live particles simulation or an emphasis build looping on the beat, all stopped by
     * [reducedMotion] and [ambientLoopsPaused], or a playing animated clip, which neither stops). Nodes are resolved at [beatIndex], so a `change` build that
     * swaps an image is judged on what is actually drawn. [isPlayableClip] decides whether a
     * GIF/WebP is animating now; callers that can read the deck's assets and live playheads pass
     * [playableClipProbe] so single-frame files and finished or paused clips count as stills, as
     * they do in the renderer.
     */
    fun hasContinuousMotionAtBeat(
        slide: SlideSpec,
        beatIndex: Int,
        specimens: DeckSpecimenRegistry,
        session: RenderSession? = null,
        reducedMotion: Boolean = false,
        ambientLoopsPaused: Boolean = false,
        isPlayableClip: PlayableClipProbe = PlayableClipProbe { _, _, image -> if (image.isAnimatedAsset()) null else false },
    ): Boolean {
        // Reduced motion and paused ambient loops stop specimens, particles and held emphasis
        // loops, but not animated clips, which keep playing in the renderer either way.
        val ambientMotion = !reducedMotion && !ambientLoopsPaused
        var hasLoopingOrLiveNode = false
        visitNodes(JsonMergePatch.resolveSlideNodesAtBeat(slide, beatIndex), beatIndex) { node, hiddenByAncestor ->
            // The renderer keeps an emphasis with `repeat: loop` running while its beat is held.
            if (ambientMotion &&
                node.builds.any { it is Build.Emphasis && it.beat == beatIndex && it.repeat == BuildRepeat.Loop }
            ) {
                hasLoopingOrLiveNode = true
            }
            when {
                node.kind == NodeKind.Particles && node.particles != null -> if (ambientMotion) hasLoopingOrLiveNode = true
                node.kind == NodeKind.Specimen && node.specimen != null && ambientMotion -> {
                    val decl = specimens.find(node.specimen!!.ref)
                    if (decl != null && decl.loops.isNotEmpty()) {
                        val anyMounted = session == null || decl.loops.any { loop ->
                            session.isLoopMounted(loop.loopId(decl.id, slide.id, node.id))
                        }
                        if (anyMounted) hasLoopingOrLiveNode = true
                    }
                }
                node.kind == NodeKind.Image && node.image != null && node.image!!.isAnimatedAsset() -> {
                    // Mirrors the renderer: a clip before its `enter`, after its `exit`, or inside a
                    // container that is not present is held and does not play.
                    val present = !hiddenByAncestor && JsonMergePatch.isNodePresentAtBeat(node, beatIndex)
                    if (present && isClipPlaying(slide.id, node, beatIndex, isPlayableClip)) hasLoopingOrLiveNode = true
                }
            }
        }
        return hasLoopingOrLiveNode
    }

    /**
     * The live playhead wins when [probe] reports one (the presenter may have paused or resumed the
     * clip with `P`); otherwise the beat's playback commands decide.
     */
    private fun isClipPlaying(slideId: String, node: NodeSpec, beatIndex: Int, probe: PlayableClipProbe): Boolean {
        val image = node.image ?: return false
        probe.isPlaying(slideId, node.id, image)?.let { return it }
        val clipState = ClipPlayback.stateAtBeat(image, node.builds, beatIndex)
        return clipState.playing && !clipState.showPoster
    }

    /**
     * Resolves the `(slideId, beatIndex)` currently owning active motion from [segment]. The
     * outgoing half of a cross-slide transition belongs to the slide's final beat ([lastBeatOf]),
     * which is the beat the renderer draws it at.
     */
    fun activeLocationForSegment(
        segment: DocSegment?,
        progress: Float,
        lastBeatOf: (slideId: String) -> Int = { 0 },
    ): PlaybackBeatKey? = when (segment) {
        is DocSegment.Rest -> PlaybackBeatKey(segment.slideId, segment.beat)
        is DocSegment.AtStart -> PlaybackBeatKey(segment.slideId, 0)
        is DocSegment.Entrance -> PlaybackBeatKey(segment.slideId, 0)
        is DocSegment.Beat -> PlaybackBeatKey(segment.slideId, segment.fromBeat + 1)
        is DocSegment.Cross -> {
            if (progress >= 0.5f) {
                PlaybackBeatKey(segment.toSlideId, 0)
            } else {
                PlaybackBeatKey(segment.fromSlideId, lastBeatOf(segment.fromSlideId).coerceAtLeast(0))
            }
        }
        null -> null
    }

    internal fun attributeHotspotNode(
        slide: SlideSpec,
        beatIndex: Int,
        specimens: DeckSpecimenRegistry,
    ): NodeSpec? {
        val candidates = ArrayList<CandidateNode>()
        // Score what is drawn at the beat: nodes resolved through `change` builds, skipping absent
        // nodes and hidden subtrees unless a build animates them on this beat (an exit in progress).
        visitNodes(JsonMergePatch.resolveSlideNodesAtBeat(slide, beatIndex), beatIndex) { node, hiddenByAncestor ->
            val animatedHere = node.builds.any { buildTargetsBeat(it, beatIndex) }
            if (hiddenByAncestor || (!JsonMergePatch.isNodePresentAtBeat(node, beatIndex) && !animatedHere)) {
                return@visitNodes
            }
            var weight = 0
            if (node.kind == NodeKind.Particles && node.particles != null) {
                weight += 4
            }
            val specimenRef = node.specimen?.ref
            if (specimenRef != null) {
                val decl = specimens.find(specimenRef)
                if (decl != null && decl.loops.isNotEmpty()) weight += 4
                if (specimenRef.contains("shader", ignoreCase = true) || specimenRef.contains("mesh", ignoreCase = true)) {
                    weight += 2
                }
            }
            if (node.builds.any { build -> buildTargetsBeat(build, beatIndex) && isExpensiveBuild(build) }) {
                weight += 3
            }
            if (node.kind == NodeKind.Image && node.image?.isAnimatedAsset() == true) {
                val clipState = ClipPlayback.stateAtBeat(node.image!!, node.builds, beatIndex)
                if (clipState.playing && !clipState.showPoster) weight += 2
            }
            if (weight > 0) {
                candidates += CandidateNode(node, weight)
            }
        }
        if (candidates.isEmpty()) return null
        val maxWeight = candidates.maxOf { it.weight }
        val top = candidates.filter { it.weight == maxWeight }
        return if (top.size == 1) top.single().node else null
    }

    private fun buildTargetsBeat(build: Build, beatIndex: Int): Boolean = when (build) {
        is Build.Enter -> build.beat == beatIndex
        is Build.Exit -> build.beat == beatIndex
        is Build.Emphasis -> build.beat == beatIndex
        is Build.Change -> build.beat == beatIndex
        is Build.Playback -> build.beat == beatIndex
        is Build.Sim -> build.beat == beatIndex
    }

    private fun isExpensiveBuild(build: Build): Boolean = when (build) {
        is Build.Emphasis -> build.effect == MotionPresetDeclarations.AXIS_WAVE ||
            build.effect == MotionPresetDeclarations.AXIS_RISE ||
            build.effect == MotionPresetDeclarations.SCRAMBLE
        is Build.Enter -> build.effect == MotionPresetDeclarations.AXIS_WAVE ||
            build.effect == MotionPresetDeclarations.AXIS_RISE
        is Build.Change -> build.morph != null
        is Build.Sim -> true
        is Build.Playback -> true
        is Build.Exit -> false
    }

    /**
     * Probes the deck's assets the way the renderer does, so single-frame or over-budget GIF/WebP
     * files are stills, and, when [session] is given, its live playheads: a clip that finished
     * (non-looping), was paused, or shows its poster is still, and one the presenter resumed plays.
     * Without a playhead yet, the beat's playback commands decide.
     */
    fun playableClipProbe(deckId: String, assetsRootDir: String?, session: RenderSession? = null): PlayableClipProbe =
        PlayableClipProbe { slideId, nodeId, image ->
            if (!isPlayableDocumentClip(deckId, image.src, assetsRootDir, image.maxPixels)) {
                false
            } else {
                session?.retainedOrNull<ClipPlayhead>(clipRetainKey(slideId, nodeId, image))?.let { !it.isIdle }
            }
        }

    /**
     * Every GIF/WebP payload [document] draws at any beat (after `change` builds), so a headless
     * profiler can decode them before it measures playback.
     */
    fun animatedClipPayloads(document: DeckDocument): Set<ImagePayload> {
        val out = LinkedHashSet<ImagePayload>()
        for (slide in document.slides) {
            if (slide.skipped) continue
            for (beat in 0..slide.beats.lastIndex.coerceAtLeast(0)) {
                visitNodes(JsonMergePatch.resolveSlideNodesAtBeat(slide, beat)) { node ->
                    node.image?.takeIf { it.isAnimatedAsset() }?.let(out::add)
                }
            }
        }
        return out
    }

    /** Final beat index of [slideId] in [document], for [activeLocationForSegment]. */
    fun lastBeatIn(document: DeckDocument): (String) -> Int = { slideId ->
        document.slides.firstOrNull { it.id == slideId }?.beats?.lastIndex ?: 0
    }

    private fun ImagePayload.isAnimatedAsset(): Boolean {
        val lower = src.lowercase()
        return lower.endsWith(".gif") || lower.endsWith(".webp")
    }

    private fun visitNodes(nodes: List<NodeSpec>, block: (NodeSpec) -> Unit) {
        for (node in nodes) {
            block(node)
            if (node.children.isNotEmpty()) visitNodes(node.children, block)
        }
    }

    private val HIDEABLE_CONTAINERS = setOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)

    /**
     * Visits [nodes] depth-first, telling [block] whether a Stack/Row/Column ancestor with builds is
     * absent at [beatIndex] (the renderer draws such subtrees invisible and holds their clips).
     */
    private fun visitNodes(
        nodes: List<NodeSpec>,
        beatIndex: Int,
        hiddenByAncestor: Boolean = false,
        block: (NodeSpec, Boolean) -> Unit,
    ) {
        for (node in nodes) {
            block(node, hiddenByAncestor)
            if (node.children.isEmpty()) continue
            val hidesChildren = hiddenByAncestor || (
                node.kind in HIDEABLE_CONTAINERS && node.builds.isNotEmpty() &&
                    !JsonMergePatch.isNodePresentAtBeat(node, beatIndex)
                )
            visitNodes(node.children, beatIndex, hidesChildren, block)
        }
    }
}

/**
 * Whether an animated image node is producing new frames right now: `true` or `false` when known
 * (a still asset, or a live playhead), `null` to fall back to the beat's playback commands.
 */
fun interface PlayableClipProbe {
    fun isPlaying(slideId: String, nodeId: String, image: ImagePayload): Boolean?
}
