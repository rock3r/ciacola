package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.TableDelivery
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.MagicMoveUnmatchedTiming
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.autofitFrameHeight
import dev.sebastiano.ciacola.document.drawnTimeAt
import dev.sebastiano.ciacola.document.needsTextMorph
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectEvalContext
import dev.sebastiano.ciacola.effects.v2.EffectTier
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.PathTrimState
import dev.sebastiano.ciacola.effects.v2.PieceContext
import dev.sebastiano.ciacola.effects.v2.StageTravel
import kotlinx.serialization.json.JsonElement
import kotlin.math.roundToInt

/** Active Content-tier SkSL shader invocation for a node on the current frame. */
@Immutable
data class ContentEffectInvocation(
    val effectId: String,
    val kind: EffectBuildKind,
    val progress: Float,
    val args: EffectArgs,
)

/** Per-child delivery override propagated from a parent container's `by: child` enter/exit/emphasis build. */
@Immutable
data class ChildDeliveryOverride(
    val layerState: LayerState,
    val contentEffect: ContentEffectInvocation? = null,
)

/** Complete evaluated visual & motion state for a single node on a slide at the current [DeckClock]. */
@Immutable
data class EvaluatedNodeFrame(
    val resolvedNode: NodeSpec,
    val layerState: LayerState,
    val pathTrim: PathTrimState?,
    val contentEffect: ContentEffectInvocation?,
    /** What the container's `by: child` build adds around [contentEffect] when the node plays its own effect too. */
    val containerContentEffect: ContentEffectInvocation?,
    val textState: DocumentTextRenderState?,
    val childDeliveries: Map<String, ChildDeliveryOverride>,
    val motionPathDelta: Offset,
    val isEffectivelyHidden: Boolean,
    val specimenFromParams: Map<String, JsonElement>,
    val specimenToParams: Map<String, JsonElement>?,
    val specimenParamProgress: Float,
    val specimenTrackProgress: (TrackHandle) -> Float,
    val shapeReferenceSize: Size? = null,
    val isOnStage: Boolean = true, // On stage by the timeline (see isNodeOnStage); opacity plays no part.
    val placementBlend: PlacementBlend? = null,
    /** What the node's layer adds to its whole-pixel place while a `change` moves it (see [changePlaceFraction]). */
    val placeFraction: Offset = Offset.Zero,
    val surfaceAlpha: Float = 1f, // Fade of the node's own surface while a build plays by pieces (see pieceSurfaceAlpha).
    val turnsOrScales: Boolean = false, // Only for a container: see [ContainerPlace.isPlain].
    val stageTravel: StageTravel? = null, // For pieces that the node draws itself.
)

/** Evaluated travelling state for a matched cross-slide `magicMove` node in the root overlay. */
@Immutable
data class EvaluatedTravellingNode(
    val pair: MatchedPair,
    val resolvedNode: NodeSpec,
    val transform: DecomposedTransform,
    val opacity: Float,
    val moveProgress: Float,
    val exitAlpha: Float,
    val enterAlpha: Float,
    val textState: DocumentTextRenderState?,
    val specimenFromParams: Map<String, JsonElement>,
    val specimenToParams: Map<String, JsonElement>?,
    val specimenParamProgress: Float,
    val shapeReferenceSize: Size? = null,
    /** Stage-unit offset from the straight move onto the element's `transition.elements` path. */
    val pathOffset: Offset = Offset.Zero,
)

/** Evaluated travelling state for a matched descendant inside a matched cross-slide container. */
@Immutable
data class EvaluatedTravellingDescendant(
    val fromNode: NodeSpec,
    val toNode: NodeSpec,
    val resolvedNode: NodeSpec,
    val moveProgress: Float,
    val textState: DocumentTextRenderState?,
    val specimenFromParams: Map<String, JsonElement>,
    val specimenToParams: Map<String, JsonElement>?,
    val specimenParamProgress: Float,
    val rawFromNode: NodeSpec = fromNode,
    val rawToNode: NodeSpec = toNode,
    val shapeReferenceSize: Size? = null,
)

/**
 * Pure per-frame node evaluator bridging `SegmentPlan` + `DeckClock` to `BuildEffects` and
 * `MagicTextV2Renderer`.
 */
object DocumentMotionEvaluator {

    /**
     * Returns `true` if [rawNode] uses character-level delivery (`by: character`, `keyboard`, or
     * character morph) on any beat or on either the outgoing ([slideTransition]) or incoming
     * ([incomingTransition]) slide transition so optional ligatures stay consistently disabled at
     * rest and in motion.
     */
    fun isCharacterDeliveryNode(
        rawNode: NodeSpec,
        slideTransition: TransitionSpec? = null,
        incomingTransition: TransitionSpec? = null,
    ): Boolean {
        if (rawNode.kind != NodeKind.Text) return false
        if (rawNode.text?.morph?.by == MorphBy.Character) return true
        if (slideTransition?.text?.get(rawNode.id)?.by == MorphBy.Character) return true
        if (incomingTransition?.text?.get(rawNode.id)?.by == MorphBy.Character) return true
        for (build in rawNode.builds) {
            when (build) {
                is Build.Enter -> if (build.by == DeliveryBy.Character || build.effect == BuildEffects.KEYBOARD || PieceDelivery.glyphDrawUnit(build.effect, build.by) != null) return true
                is Build.Exit -> if (build.by == DeliveryBy.Character || build.effect == BuildEffects.KEYBOARD || PieceDelivery.glyphDrawUnit(build.effect, build.by) != null) return true
                is Build.Emphasis -> if (build.by == DeliveryBy.Character || PieceDelivery.glyphDrawUnit(build.effect, build.by) != null) return true
                is Build.Change -> if (build.morph?.by == MorphBy.Character) return true
                is Build.Playback, is Build.Sim -> Unit
            }
        }
        return false
    }

    /**
     * Evaluates a node's resolved properties, transforms, layer/path/content build effects, text
     * state, child delivery slots, and specimen tracks for `(slide, clock, segmentPlan)`.
     */
    fun evaluateNode(
        rawNode: NodeSpec,
        slide: SlideSpec,
        clock: DeckClock,
        segmentPlan: SegmentPlan,
        stageSize: Size,
        densityValue: Float,
        colorResolver: DocumentColorResolver,
        reducedMotion: Boolean,
        specimenDecl: SpecimenDeclaration? = null,
        inheritedDelivery: ChildDeliveryOverride? = null,
        magicMoveUnmatchedAlpha: Float = 1f,
        incomingTransition: TransitionSpec? = null,
        resolveNodeAtBeat: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAtBeat,
        resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
        heldLoop: HeldLoop? = null,
        // False for a child of a row or column, which ignores the position in the frame.
        placedByFrame: Boolean = true,
        containerPlace: ContainerPlace? = null, // The container of the node; `null` on the slide itself.
    ): EvaluatedNodeFrame {
        val lastBeat = slide.beats.lastIndex.coerceAtLeast(0)
        val (fromBeat, toBeat, activeBuildBeat, isRestingOnSlide) = resolveSlideBeatsForClock(
            slide = slide,
            clock = clock,
            lastBeat = lastBeat,
        )

        val fromNode = resolveNodeAtBeat(rawNode, fromBeat)
        val toNode = if (toBeat == fromBeat) fromNode else resolveNodeAtBeat(rawNode, toBeat)

        // 1. Visibility & resting state outside an active Enter/Exit build.
        var baseLayer = inheritedDelivery?.layerState ?: LayerState.Identity
        var contentEffect: ContentEffectInvocation? = inheritedDelivery?.contentEffect
        var containerContentEffect: ContentEffectInvocation? = null
        var pathTrim: PathTrimState? = null
        val childDeliveries = LinkedHashMap<String, ChildDeliveryOverride>()
        var textBuildState: DocumentTextRenderState.Build? = null
        var surfaceAlpha = 1f

        val activeBuildsWithIndex: List<Pair<Int, Build>> = if (activeBuildBeat != null) {
            rawNode.builds.withIndex()
                .filter { it.value.beat == activeBuildBeat }
                .map { it.index to it.value }
        } else {
            emptyList()
        }

        val heldBuilds = if (isRestingOnSlide) heldLoopBuilds(rawNode, toBeat, heldLoop, reducedMotion) else emptyList()
        val hasActiveEnter = activeBuildsWithIndex.any { it.second is Build.Enter }
        val hasActiveExit = activeBuildsWithIndex.any { it.second is Build.Exit }

        // Nodes on slide B with a beat-0 `enter` build are pending entrance throughout
        // both Cross(A, B) AND AtStart(B); they only animate in during Entrance(B). A reprise arrives settled.
        val isPreEntrance = slide.settledFromBeat == null &&
            ((clock.segment as? DocSegment.AtStart)?.slideId == slide.id || (clock.segment as? DocSegment.Cross)?.toSlideId == slide.id)

        val checkBeatForVisibility = when {
            isPreEntrance || activeBuildBeat == 0 -> -1 // The Entrance starts from the pre-entrance state.
            isRestingOnSlide -> toBeat
            else -> fromBeat
        }

        val isInitiallyHidden = isHiddenAtBeat(rawNode.builds, checkBeatForVisibility)
        var nodeVisibleByTimeline = !isInitiallyHidden || hasActiveEnter

        // 2. Interpolate active Change builds sequentially (in list order) and motion path delta.
        var resolvedNode = if (isRestingOnSlide) toNode else fromNode
        var motionPathDelta = Offset.Zero
        var textMorphState: DocumentTextRenderState.Morph? = null
        var axesInFlight = false
        var specimenParamProgress = if (isRestingOnSlide) 1f else 0f
        var fromSpecParams = fromNode.specimen?.params.orEmpty()
        var toSpecParams: Map<String, JsonElement>? = if (toBeat != fromBeat) toNode.specimen?.params else null
        var shapeRefSize: Size? = null
        var placementBlend: PlacementBlend? = null
        var placeFraction = Offset.Zero
        var lastCompletedBuildIdx: Int? = null

        if (!isRestingOnSlide && activeBuildBeat != null) {
            val changeBuilds = activeBuildsWithIndex.filter { it.second is Build.Change }
            if (changeBuilds.isNotEmpty()) {
                if (reducedMotion && changeBuilds.size > 1) {
                    val firstEntry = changeBuilds.first()
                    val lastEntry = changeBuilds.last()
                    val firstChange = firstEntry.second as Build.Change
                    val lastChange = lastEntry.second as Build.Change
                    val track = findTrackPlan(segmentPlan, rawNode.id, TrackKind.Change, firstChange.id, firstEntry.first)
                        ?: findTrackPlan(segmentPlan, rawNode.id, TrackKind.Change, lastChange.id, lastEntry.first)
                    if (track != null) {
                        val easedP = track.progressAt(clock.t)
                        val finalTarget = resolveNodeAfterBuild(rawNode, lastEntry.first)
                        resolvedNode = interpolateNodeProperties(
                            from = fromNode,
                            to = finalTarget,
                            t = easedP,
                            colorResolver = colorResolver,
                            interpolateFramePosition = true,
                            blendTable = true,
                        )
                        placementBlend = PlacementBlend.between(fromNode, finalTarget, easedP)
                        if (placedByFrame && placementBlend == null) placeFraction = changePlaceFraction(fromNode, finalTarget, resolvedNode, easedP)
                        shapeRefSize = resolveChangeShapeReferenceSize(
                            rawNode = rawNode,
                            fromNode = fromNode,
                            toNode = finalTarget,
                            fromUpToBeat = fromBeat,
                            fromUpToBuildIndex = null,
                            toUpToBeat = activeBuildBeat,
                            toUpToBuildIndex = lastEntry.first,
                            t = easedP,
                            resolveNodeAfterBuild = resolveNodeAfterBuild,
                        )
                        if (rawNode.kind == NodeKind.Specimen) {
                            specimenParamProgress = easedP
                            toSpecParams = finalTarget.specimen?.params
                        }
                        textMorphState = buildChangeTextMorphState(rawNode, fromNode, finalTarget, lastChange, track, clock)
                        axesInFlight = fromNode.text?.axes != finalTarget.text?.axes
                    }
                } else {
                    var currentState = fromNode
                    for ((bIdx, build) in changeBuilds) {
                        val change = build as Build.Change
                        val targetAfterThis = resolveNodeAfterBuild(rawNode, bIdx)
                        val track = findTrackPlan(segmentPlan, rawNode.id, TrackKind.Change, change.id, bIdx)
                            ?: break
                        val rawP = rawProgress(clock.t, track.startMs, track.durationMs)
                        if (rawP <= 0f) {
                            // Not started yet; stay at the state accumulated from completed earlier builds.
                            break
                        }
                        if (rawP >= 1f) {
                            // Completed; advance accumulated state and inspect any subsequent build on this beat.
                            lastCompletedBuildIdx = bIdx
                            currentState = targetAfterThis
                            if (rawNode.kind == NodeKind.Specimen && change.set.containsKey("specimen")) {
                                fromSpecParams = targetAfterThis.specimen?.params.orEmpty()
                                toSpecParams = targetAfterThis.specimen?.params
                                specimenParamProgress = 1f
                            }
                            continue
                        }
                        // Actively animating (0 < rawP < 1): interpolate strictly between currentState -> targetAfterThis.
                        val easedP = track.progressAt(clock.t)
                        val changePath = change.path
                        val hasMotionPath = !changePath.isNullOrBlank() && !reducedMotion
                        val interpolated = interpolateNodeProperties(
                            from = currentState,
                            to = targetAfterThis,
                            t = easedP,
                            colorResolver = colorResolver,
                            // When a motion path drives translation, hold pre-change (x, y) and apply
                            // changePathOffset once so the node does not move by 2Δ!
                            interpolateFramePosition = !hasMotionPath,
                            blendTable = true,
                        )
                        placementBlend = PlacementBlend.between(currentState, targetAfterThis, if (hasMotionPath) 0f else easedP)
                        shapeRefSize = resolveChangeShapeReferenceSize(
                            rawNode = rawNode,
                            fromNode = currentState,
                            toNode = targetAfterThis,
                            fromUpToBeat = if (lastCompletedBuildIdx != null) activeBuildBeat else fromBeat,
                            fromUpToBuildIndex = lastCompletedBuildIdx,
                            toUpToBeat = activeBuildBeat,
                            toUpToBuildIndex = bIdx,
                            t = easedP,
                            resolveNodeAfterBuild = resolveNodeAfterBuild,
                        )
                        if (hasMotionPath) {
                            motionPathDelta = changePathOffset(changePath!!, easedP, currentState, targetAfterThis, placedByFrame)
                        } else if (placedByFrame && placementBlend == null) {
                            placeFraction = changePlaceFraction(currentState, targetAfterThis, interpolated, easedP)
                        }
                        if (rawNode.kind == NodeKind.Specimen && change.set.containsKey("specimen")) {
                            fromSpecParams = currentState.specimen?.params.orEmpty()
                            toSpecParams = targetAfterThis.specimen?.params
                            specimenParamProgress = easedP
                        }
                        textMorphState = buildChangeTextMorphState(rawNode, currentState, targetAfterThis, change, track, clock)
                        axesInFlight = currentState.text?.axes != targetAfterThis.text?.axes
                        val aligned = alignedPathRotation(change, easedP, currentState.rotation, targetAfterThis.rotation, hasMotionPath)
                        currentState = if (aligned != null) interpolated.copy(rotation = aligned) else interpolated
                        break
                    }
                    resolvedNode = currentState
                }
            }
        }
        if (shapeRefSize == null && rawNode.kind == NodeKind.Shape) {
            val refBeat = when {
                isRestingOnSlide -> toBeat
                lastCompletedBuildIdx != null && activeBuildBeat != null -> activeBuildBeat
                else -> fromBeat
            }
            shapeRefSize = resolveAuthoredShapeReferenceSize(
                rawNode = rawNode,
                resolvedNode = resolvedNode,
                upToBeat = refBeat,
                resolveNodeAfterBuild = resolveNodeAfterBuild,
                upToBuildIndex = lastCompletedBuildIdx,
            )
        }

        // 3. Evaluate Enter / Exit / Emphasis builds active on this beat (or Beat-0 pre-entrance state).
        val onStage = isNodeOnStage(rawNode, isRestingOnSlide, isInitiallyHidden, activeBuildBeat, activeBuildsWithIndex, segmentPlan, clock.t)
        val nodeBoundsEstimate = estimateNodeBounds(resolvedNode, stageSize)
        val turnsOrScales = rawNode.children.isNotEmpty() && isTurnedOrScaled(resolvedNode, activeBuildsWithIndex)
        val travelPlace = if (!reducedMotion && activeBuildsWithIndex.any { it.second.crossesStageEdge() }) containerPlace ?: ContainerPlace.Slide else null
        val isPlaced = placedByFrame && placementBlend == null
        val evalContext = EffectEvalContext(
            nodeBounds = nodeBoundsEstimate,
            stageSize = stageSize,
            density = densityValue,
            reducedMotion = reducedMotion,
            emPx = wholeTextEmPx(resolvedNode, colorResolver, densityValue),
            stageTravel = travelPlace?.stageTravel(resolvedNode, isPlaced, turnsOrScales, stageSize, ofChildren = false),
        )
        val childTravel = travelPlace?.stageTravel(resolvedNode, isPlaced, turnsOrScales, stageSize, ofChildren = true)

        if (isPreEntrance) {
            val beat0Enter = rawNode.builds.firstOrNull { it is Build.Enter && it.beat == 0 } as? Build.Enter
            if (beat0Enter != null) {
                nodeVisibleByTimeline = false
                baseLayer = combineLayerStates(baseLayer, LayerState.Hidden)
                val canDrawPath = resolvedNode.kind == NodeKind.Shape || resolvedNode.kind == NodeKind.Connector || resolvedNode.kind == NodeKind.Mark
                if ((beat0Enter.effect == BuildEffects.LINE_DRAW || beat0Enter.effect == BuildEffects.DRAW) && !reducedMotion && canDrawPath) {
                    pathTrim = BuildEffects.evaluatePath(
                        effectId = beat0Enter.effect,
                        kind = EffectBuildKind.Enter,
                        progress = 0f,
                        args = buildEffectArgs(beat0Enter.args, beat0Enter.direction, colorResolver),
                        curve = beat0Enter.curve?.toCurveV2(),
                    )
                }
            }
        } else if ((!isRestingOnSlide && activeBuildBeat != null) || heldBuilds.isNotEmpty()) {
            // A held beat replays its looping builds on the clock of the segment that entered it. That clock
            // keeps no active segment: a text build would time its pieces by the transition that plays now.
            val buildPlan = if (heldBuilds.isEmpty()) segmentPlan else heldLoop!!.plan
            val buildClock = if (heldBuilds.isEmpty()) clock else clock.copy(segment = DocSegment.Rest(slide.id, toBeat), t = heldLoop!!.timeMs)
            // Single-value slots: a chained build that has not started must not replace the playing one.
            val textPick = BuildSlotPick<DocumentTextRenderState.Build>(buildClock.t)
            val pathPick = BuildSlotPick<PathTrimState>(buildClock.t)
            val contentPick = BuildSlotPick<ContentEffectInvocation>(buildClock.t)
            val childPicks = BuildSlotPicks<String, ChildDeliveryOverride>(buildClock.t)
            val surfacePick = BuildSlotPick<Float>(buildClock.t)
            val layerSize = resolvedNode.authoredSize()
            // The mode that the loupe's stage is composed with: a change of it shows when the beat has ended.
            val drawsGlass = { loupe: NodeSpec -> resolveNodeAtBeat(loupe, if (isRestingOnSlide) toBeat else fromBeat).loupe?.isGlass == true }
            for ((bIdx, build) in activeBuildsWithIndex + heldBuilds) {
                when (build) {
                    is Build.Enter -> {
                        if (enterWaitsForEarlierExit(rawNode, bIdx, buildPlan, buildClock.t, onStage)) continue
                        val track = findTrackPlan(buildPlan, rawNode.id, TrackKind.Enter, build.id, bIdx)
                        applyBuildEffect(
                            rawNode = rawNode,
                            resolvedNode = resolvedNode,
                            effectId = build.effect,
                            kind = EffectBuildKind.Enter,
                            by = build.by,
                            rawArgs = build.args,
                            channels = build.channels,
                            direction = build.direction,
                            curve = build.curve ?: track?.effectCurveOverride,
                            track = track,
                            clock = buildClock,
                            evalContext = if (build.by == DeliveryBy.Child && rawNode.children.isNotEmpty()) evalContext.copy(stageTravel = childTravel) else evalContext,
                            colorResolver = colorResolver,
                            reducedMotion = reducedMotion,
                            drawsGlass = drawsGlass,
                            onLayerState = { baseLayer = combineLayerStates(baseLayer, it, layerSize) },
                            onPathTrim = { pathPick.offer(it, track) },
                            onContentEffect = { contentPick.offer(it, track) },
                            onTextBuild = { textPick.offer(it, track) },
                            onChildDelivery = { childId, override -> childPicks.offer(childId, override, track) },
                            onSurfaceAlpha = { surfacePick.offer(it, track) },
                        )
                    }
                    is Build.Exit -> {
                        if (exitSupersededByLaterEnter(rawNode, bIdx, buildPlan, buildClock.t)) continue
                        val track = findTrackPlan(buildPlan, rawNode.id, TrackKind.Exit, build.id, bIdx)
                        applyBuildEffect(
                            rawNode = rawNode,
                            resolvedNode = resolvedNode,
                            effectId = build.effect,
                            kind = EffectBuildKind.Exit,
                            by = build.by,
                            rawArgs = build.args,
                            channels = build.channels,
                            direction = build.direction,
                            curve = build.curve ?: track?.effectCurveOverride,
                            track = track,
                            clock = buildClock,
                            evalContext = if (build.by == DeliveryBy.Child && rawNode.children.isNotEmpty()) evalContext.copy(stageTravel = childTravel) else evalContext,
                            colorResolver = colorResolver,
                            reducedMotion = reducedMotion,
                            drawsGlass = drawsGlass,
                            onLayerState = { baseLayer = combineLayerStates(baseLayer, it, layerSize) },
                            onPathTrim = { pathPick.offer(it, track) },
                            onContentEffect = { contentPick.offer(it, track) },
                            onTextBuild = { textPick.offer(it, track) },
                            onChildDelivery = { childId, override -> childPicks.offer(childId, override, track) },
                            onSurfaceAlpha = { surfacePick.offer(it, track) },
                        )
                    }
                    is Build.Emphasis -> {
                        val track = findTrackPlan(buildPlan, rawNode.id, TrackKind.Emphasis, build.id, bIdx)
                        applyBuildEffect(
                            rawNode = rawNode,
                            resolvedNode = resolvedNode,
                            effectId = build.effect,
                            kind = EffectBuildKind.Emphasis,
                            by = build.by,
                            rawArgs = build.args,
                            channels = build.channels,
                            direction = build.direction,
                            curve = build.curve ?: track?.effectCurveOverride,
                            track = track,
                            clock = buildClock,
                            evalContext = evalContext,
                            colorResolver = colorResolver,
                            reducedMotion = reducedMotion,
                            drawsGlass = drawsGlass,
                            onLayerState = { baseLayer = combineLayerStates(baseLayer, it, layerSize) },
                            onPathTrim = { pathPick.offer(it, track) },
                            onContentEffect = { contentPick.offer(it, track) },
                            onTextBuild = { textPick.offer(it, track) },
                            onChildDelivery = { childId, override -> childPicks.offer(childId, override, track) },
                            onSurfaceAlpha = { surfacePick.offer(it, track) },
                        )
                    }
                    is Build.Change, is Build.Playback, is Build.Sim -> Unit
                }
            }
            textBuildState = textPick.value
            pathPick.value?.let { pathTrim = it }
            contentPick.value?.let {
                containerContentEffect = contentEffect
                contentEffect = it
            }
            childPicks.forEach { childId, override -> childDeliveries[childId] = override }
            // A morph draws the text in place of its build by pieces, so the surface is whole too.
            if (textMorphState == null) surfacePick.value?.let { surfaceAlpha = it }
        }

        // If node was hidden before and has no active enter, force hidden.
        if (!nodeVisibleByTimeline && !hasActiveExit) {
            baseLayer = combineLayerStates(baseLayer, LayerState.Hidden)
        }

        // Builds by pieces hide text through its text state, which a morph replaces: a text that changes
        // while it is off stage must stay hidden.
        if (textMorphState != null && !onStage) {
            baseLayer = combineLayerStates(baseLayer, LayerState.Hidden)
        }

        // Apply unmatched Magic Move slide-transition alpha when applicable.
        if (magicMoveUnmatchedAlpha < 0.9999f) {
            baseLayer = baseLayer.copy(alpha = (baseLayer.alpha * magicMoveUnmatchedAlpha).coerceIn(0f, 1f))
        }

        // 4. Resolve text render state (Morph > piece-level Build > Rest).
        val resolvedTextPayload = resolvedNode.text
        val textState: DocumentTextRenderState? = if (resolvedTextPayload != null) {
            val charDelivery = isCharacterDeliveryNode(rawNode, slide.transition, incomingTransition)
            textMorphState ?: textBuildState ?: DocumentTextRenderState.Rest(
                payload = resolvedTextPayload,
                characterDeliveryNode = charDelivery,
                axesInFlight = axesInFlight,
            )
        } else {
            null
        }

        // 5. Specimen deterministic track progress evaluator.
        val specimenTrackProgress: (TrackHandle) -> Float = buildSpecimenTrackEvaluator(
            rawNode = rawNode,
            specimenDecl = specimenDecl,
            clock = clock,
            slide = slide,
            segmentPlan = segmentPlan,
            activeBuildBeat = activeBuildBeat,
            restingBeat = if (isRestingOnSlide) toBeat else null,
        )

        val effectivelyHidden = !nodeVisibleByTimeline ||
            baseLayer.alpha <= 0.0005f ||
            resolvedNode.opacity <= 0.0005

        return EvaluatedNodeFrame(
            resolvedNode = resolvedNode,
            layerState = baseLayer,
            pathTrim = pathTrim,
            contentEffect = contentEffect,
            containerContentEffect = containerContentEffect,
            textState = textState,
            childDeliveries = childDeliveries,
            motionPathDelta = motionPathDelta,
            isEffectivelyHidden = effectivelyHidden,
            specimenFromParams = fromSpecParams,
            specimenToParams = toSpecParams,
            specimenParamProgress = specimenParamProgress,
            specimenTrackProgress = specimenTrackProgress,
            shapeReferenceSize = shapeRefSize,
            isOnStage = onStage,
            placementBlend = placementBlend,
            placeFraction = placeFraction,
            surfaceAlpha = surfaceAlpha,
            turnsOrScales = turnsOrScales,
            stageTravel = evalContext.stageTravel,
        )
    }

    /**
     * Evaluates a matched cross-slide `magicMove` pair for the root transition overlay.
     */
    fun evaluateTravellingNode(
        pair: MatchedPair,
        moveTrack: TrackPlan?,
        clock: DeckClock,
        transitionSpec: TransitionSpec,
        colorResolver: DocumentColorResolver,
        toSlideTransition: TransitionSpec? = null,
        fromSlideLastBeat: Int = 0,
        resolveFromNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
        resolveToNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
        unmatchedCutInMs: Int? = null,
        /** The theme's motion defaults the plan was made with. */
        themeMotion: ThemeMotionDefaults? = null,
    ): EvaluatedTravellingNode {
        val moveCurve = moveTrack?.curve ?: transitionSpec.phases?.move?.curve ?: transitionSpec.curve ?: Curve.EaseInOut
        val moveP = moveTrack?.progressAt(clock.t) ?: 0f

        // Without fadeUnmatched, children on one slide only cut like top-level objects: out as the
        // transition starts, in once every matched object has finished moving (zero-length tracks).
        val cut = !transitionSpec.fadeUnmatched
        val exitPhase = transitionSpec.phases?.exit
        val exitAlpha = if (cut) {
            1f - CurveEvaluator.evaluateAtMs(Curve.Linear, clock.t - (transitionSpec.delayMs ?: 0), 0).coerceIn(0f, 1f)
        } else if (exitPhase != null) {
            1f - unmatchedPhaseProgress(MagicMoveUnmatchedTiming.phaseOf(transitionSpec, themeMotion, exiting = true), clock)
        } else {
            (1f - moveP).coerceIn(0f, 1f)
        }

        val enterPhase = transitionSpec.phases?.enter
        val enterAlpha = if (cut) {
            val cutIn = unmatchedCutInMs ?: ((moveTrack?.endMs ?: 0).coerceAtLeast(transitionSpec.delayMs ?: 0))
            CurveEvaluator.evaluateAtMs(Curve.Linear, clock.t - cutIn, 0).coerceIn(0f, 1f)
        } else if (enterPhase != null) {
            unmatchedPhaseProgress(MagicMoveUnmatchedTiming.phaseOf(transitionSpec, themeMotion, exiting = false), clock)
        } else {
            moveP.coerceIn(0f, 1f)
        }

        val interpTransform = DecomposedTransform.lerp(pair.fromTransform, pair.toTransform, moveP.toDouble())
        val interpNode = interpolateNodeProperties(
            from = pair.fromNode,
            to = pair.toNode,
            t = moveP,
            colorResolver = colorResolver,
        )

        val textState: DocumentTextRenderState? = resolveTravellingTextRenderState(
            fromNode = pair.fromNode,
            toNode = pair.toNode,
            nodeId = pair.nodeId,
            fromEndpointMinWidthPx = null,
            toEndpointMinWidthPx = null,
            fromEndpointMaxWidthPx = null,
            toEndpointMaxWidthPx = null,
            fromEndpointSurfacePadPx = null,
            toEndpointSurfacePadPx = null,
            fallbackFromAvailableWidth = pair.fromAvailableWidth,
            fallbackToAvailableWidth = pair.toAvailableWidth,
            moveTrack = moveTrack,
            clock = clock,
            transitionSpec = transitionSpec,
            toSlideTransition = toSlideTransition,
            isDescendant = false,
            colorResolver = colorResolver,
        )

        val shapeRefSize = resolveTravellingShapeReferenceSize(
            rawFromNode = pair.rawFromNode,
            fromNode = pair.fromNode,
            rawToNode = pair.rawToNode,
            toNode = pair.toNode,
            fromSlideLastBeat = fromSlideLastBeat,
            moveProgress = moveP,
            resolveFromNodeAfterBuild = resolveFromNodeAfterBuild,
            resolveToNodeAfterBuild = resolveToNodeAfterBuild,
        )

        val containerOpacity = (pair.fromContainerOpacity + (pair.toContainerOpacity - pair.fromContainerOpacity) * moveP)
            .toFloat().coerceIn(0f, 1f)

        return EvaluatedTravellingNode(
            pair = pair,
            resolvedNode = interpNode,
            transform = interpTransform,
            opacity = interpNode.opacity.toFloat().coerceIn(0f, 1f) * containerOpacity,
            moveProgress = moveP,
            exitAlpha = exitAlpha,
            enterAlpha = enterAlpha,
            textState = textState,
            specimenFromParams = pair.fromNode.specimen?.params.orEmpty(),
            specimenToParams = pair.toNode.specimen?.params,
            specimenParamProgress = moveP,
            shapeReferenceSize = shapeRefSize,
            pathOffset = magicMovePathOffset(transitionSpec.elements[pair.nodeId]?.path, moveP),
        )
    }

    /** Eased progress of a one-sided child on [phase], timed as the planner times top-level objects. */
    private fun unmatchedPhaseProgress(phase: MagicMoveUnmatchedTiming.Phase, clock: DeckClock): Float =
        CurveEvaluator.evaluateFraction(phase.curve, rawProgress(clock.t, phase.baseDelayMs, phase.durationMs)).coerceIn(0f, 1f)

    /**
     * Evaluates a matched descendant `(fromNode, toNode)` inside a matched cross-slide travelling
     * container over the parent's [moveProgress] (the outermost matched container owns the
     * move, and matched descendants interpolate smoothly without fading out and back in).
     */
    fun evaluateTravellingDescendant(
        fromNode: NodeSpec,
        toNode: NodeSpec,
        moveProgress: Float,
        moveTrack: TrackPlan?,
        clock: DeckClock,
        transitionSpec: TransitionSpec,
        colorResolver: DocumentColorResolver,
        toSlideTransition: TransitionSpec? = null,
        rawFromNode: NodeSpec = fromNode,
        rawToNode: NodeSpec = toNode,
        fromSlideLastBeat: Int = 0,
        resolveFromNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
        resolveToNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
    ): EvaluatedTravellingDescendant {
        // The child turns the short way, like an object that travels by itself.
        val turn = DecomposedTransform.shortestTurn(fromNode.rotation, toNode.rotation)
        val interpNode = interpolateNodeProperties(
            from = if (turn == toNode.rotation - fromNode.rotation) fromNode else fromNode.copy(rotation = toNode.rotation - turn),
            to = toNode,
            t = moveProgress,
            colorResolver = colorResolver,
        )
        val shapeRefSize = resolveTravellingShapeReferenceSize(
            rawFromNode = rawFromNode,
            fromNode = fromNode,
            rawToNode = rawToNode,
            toNode = toNode,
            fromSlideLastBeat = fromSlideLastBeat,
            moveProgress = moveProgress,
            resolveFromNodeAfterBuild = resolveFromNodeAfterBuild,
            resolveToNodeAfterBuild = resolveToNodeAfterBuild,
        )
        val textState: DocumentTextRenderState? = resolveTravellingTextRenderState(
            fromNode = fromNode,
            toNode = toNode,
            nodeId = toNode.id,
            fromEndpointMinWidthPx = null,
            toEndpointMinWidthPx = null,
            fromEndpointMaxWidthPx = null,
            toEndpointMaxWidthPx = null,
            fromEndpointSurfacePadPx = null,
            toEndpointSurfacePadPx = null,
            fallbackFromAvailableWidth = null,
            fallbackToAvailableWidth = null,
            moveTrack = moveTrack,
            clock = clock,
            transitionSpec = transitionSpec,
            toSlideTransition = toSlideTransition,
            isDescendant = true,
            colorResolver = colorResolver,
        )
        return EvaluatedTravellingDescendant(
            fromNode = fromNode,
            toNode = toNode,
            resolvedNode = interpNode,
            moveProgress = moveProgress,
            textState = textState,
            specimenFromParams = fromNode.specimen?.params.orEmpty(),
            specimenToParams = toNode.specimen?.params,
            specimenParamProgress = moveProgress,
            rawFromNode = rawFromNode,
            rawToNode = rawToNode,
            shapeReferenceSize = shapeRefSize,
        )
    }

    /**
     * Resolves the [DocumentTextRenderState] for a travelling `Text` node (top-level or descendant),
     * honoring Lookahead-captured endpoint constraint widths when available so reflowing or aligned
     * paragraphs morph cleanly between exact Slide A and Slide B layouts.
     */
    fun resolveTravellingTextRenderState(
        fromNode: NodeSpec,
        toNode: NodeSpec,
        nodeId: String,
        fromEndpointMinWidthPx: Int?,
        toEndpointMinWidthPx: Int?,
        fromEndpointMaxWidthPx: Int?,
        toEndpointMaxWidthPx: Int?,
        fromEndpointSurfacePadPx: Int?,
        toEndpointSurfacePadPx: Int?,
        fallbackFromAvailableWidth: Double?,
        fallbackToAvailableWidth: Double?,
        moveTrack: TrackPlan?,
        clock: DeckClock,
        transitionSpec: TransitionSpec,
        toSlideTransition: TransitionSpec? = null,
        isDescendant: Boolean = false,
        nestedSchedule: PieceSchedule? = null,
        fromEndpointLayoutWidthPx: Int? = null,
        toEndpointLayoutWidthPx: Int? = null,
        colorResolver: DocumentColorResolver? = null,
    ): DocumentTextRenderState? {
        val fromTxt = fromNode.text ?: return null
        val toTxt = toNode.text ?: return null
        val fromMaxIsInner = fromEndpointMaxWidthPx != null
        val toMaxIsInner = toEndpointMaxWidthPx != null
        val fromSurfPad = fromEndpointSurfacePadPx ?: 0
        val toSurfPad = toEndpointSurfacePadPx ?: 0
        val fromMinW = fromEndpointMinWidthPx ?: (fromNode.frame?.w?.let { (it.roundToInt() - fromSurfPad).coerceAtLeast(0) } ?: 0)
        val toMinW = toEndpointMinWidthPx ?: (toNode.frame?.w?.let { (it.roundToInt() - toSurfPad).coerceAtLeast(0) } ?: 0)
        val fromMaxW = fromEndpointMaxWidthPx ?: fallbackFromAvailableWidth?.roundToInt()?.coerceAtLeast(1) ?: Int.MAX_VALUE
        val toMaxW = toEndpointMaxWidthPx ?: fallbackToAvailableWidth?.roundToInt()?.coerceAtLeast(1) ?: Int.MAX_VALUE

        val sameUnwrappedLayout = fromEndpointLayoutWidthPx != null &&
            toEndpointLayoutWidthPx != null &&
            fromEndpointLayoutWidthPx > 0 &&
            fromEndpointLayoutWidthPx == toEndpointLayoutWidthPx &&
            fromEndpointLayoutWidthPx < fromMaxW &&
            toEndpointLayoutWidthPx < toMaxW
        var restIfSameFit: DocumentTextRenderState.Rest? = null
        if (!needsTextMorph(fromTxt, toTxt) && fromMinW == toMinW && fromSurfPad == toSurfPad && (fromMaxW == toMaxW || sameUnwrappedLayout)) {
            val charDelivery = isCharacterDeliveryNode(fromNode, transitionSpec) ||
                isCharacterDeliveryNode(toNode, toSlideTransition, transitionSpec)
            val rest = DocumentTextRenderState.Rest(
                payload = restPayloadAlongMove(fromTxt, toTxt, moveTrack, transitionSpec, clock, colorResolver),
                characterDeliveryNode = charDelivery,
                axesInFlight = fromTxt.axes != toTxt.axes,
            )
            // Frames of different heights can shrink the same text to different sizes: morph those.
            if (rest.axesInFlight || fromNode.autofitFrameHeight == toNode.autofitFrameHeight) return rest
            restIfSameFit = rest
        }

        val moveCurve = moveTrack?.curve ?: transitionSpec.phases?.move?.curve ?: transitionSpec.curve ?: Curve.EaseInOut
        val morphSpec = transitionSpec.text[nodeId] ?: toTxt.morph ?: fromTxt.morph ?: TextMorphSpec()
        val startMs = moveTrack?.startMs ?: 0
        val durMs = (moveTrack?.durationMs ?: clock.effMs.toInt()).coerceAtLeast(1)
        val elapsedMs = (clock.t - startMs.toFloat()).coerceIn(0f, durMs.toFloat())
        return DocumentTextRenderState.Morph(
            from = fromTxt,
            to = toTxt,
            by = morphSpec.by,
            pruneStopwords = morphSpec.pruneStopwords,
            schedule = if (isDescendant) nestedSchedule else moveTrack?.pieces,
            totalDurationMs = durMs,
            elapsedMs = elapsedMs,
            moveCurve = (morphSpec.phases?.move?.curve ?: moveCurve).toCurveV2(),
            // Text layout `@size` never interpolates during Cross(A, B);
            // uniform transform scaling is handled by the travelling node's graphicsLayer.
            interpolateLayoutSize = false,
            fromMinWidthPx = fromMinW,
            toMinWidthPx = toMinW,
            fromMaxWidthPx = fromMaxW,
            toMaxWidthPx = toMaxW,
            fromMaxWidthIsInner = fromMaxIsInner,
            toMaxWidthIsInner = toMaxIsInner,
            clockSegment = clock.segment.takeIf { clock.isActive },
            trackStartMs = startMs,
            fromFit = fromNode.textFitFrame(outerWidthPx(fromMaxW, if (fromMaxIsInner) fromSurfPad else 0)),
            toFit = toNode.textFitFrame(outerWidthPx(toMaxW, if (toMaxIsInner) toSurfPad else 0)),
            restIfSameFit = restIfSameFit,
            digits = morphSpec.digits,
        )
    }

    /**
     * Determines whether a node with [builds] is hidden when resting at [beat] (`beat == -1` means
     * `AtStart` before beat 0's entrance).
     */
    internal fun isHiddenAtBeat(builds: List<Build>, beat: Int): Boolean {
        val shows = builds.withIndex().filter { it.value is Build.Enter || it.value is Build.Exit }
        if (shows.isEmpty()) return false
        // A node with an Enter build starts hidden until its first Enter beat.
        val firstEnter = shows.filter { it.value is Build.Enter }.minOfOrNull { it.value.beat }
        if (firstEnter != null && beat < firstEnter) return true
        // The last Enter or Exit at or before `beat` decides; on one beat they run in list order.
        val last = shows.filter { it.value.beat <= beat }.maxWithOrNull(compareBy({ it.value.beat }, { it.index }))
        return last?.value is Build.Exit
    }

    private fun applyBuildEffect(
        rawNode: NodeSpec,
        resolvedNode: NodeSpec,
        effectId: String,
        kind: EffectBuildKind,
        by: DeliveryBy,
        rawArgs: Map<String, JsonElement>,
        channels: Map<String, MotionChannelSpec>,
        direction: String?,
        curve: Curve?,
        track: TrackPlan?,
        clock: DeckClock,
        evalContext: EffectEvalContext,
        colorResolver: DocumentColorResolver,
        reducedMotion: Boolean,
        drawsGlass: (NodeSpec) -> Boolean,
        onLayerState: (LayerState) -> Unit,
        onPathTrim: (PathTrimState) -> Unit,
        onContentEffect: (ContentEffectInvocation) -> Unit,
        onTextBuild: (DocumentTextRenderState.Build) -> Unit,
        onChildDelivery: (String, ChildDeliveryOverride) -> Unit,
        onSurfaceAlpha: (Float) -> Unit,
    ) {
        // With reduced motion all builds of a step start together, and an emphasis, which stays at rest, must
        // not take the place of an enter or an exit.
        if (track == null || (reducedMotion && kind == EffectBuildKind.Emphasis)) return
        val args = buildEffectArgs(rawArgs, direction, colorResolver, channels).withThemeTint(effectId, colorResolver)
        val curveV2 = curve?.toCurveV2()
        val startMs = track.startMs
        val rawDurMs = track.durationMs
        val rawP = track.progressFor(clock.t, 0, rawDurMs, reducedMotion)
        val tier = BuildEffects.declarations[effectId]?.tier ?: EffectTier.Layer

        // A build moves only the lens of a loupe, never the content that it wraps. A glass lens draws `emerge`
        // and `melt` itself (DocumentLoupeContainer).
        fun movesOnlyLens(node: NodeSpec) = node.kind == NodeKind.Loupe && !(effectId in LoupeGlass.GLASS_EFFECTS && drawsGlass(node))
        if (movesOnlyLens(rawNode)) {
            onLayerState(loupeLensLayer(effectId, kind, rawP, evalContext, args, curveV2, track.curve.toCurveV2()))
            return
        }

        // Text-level delivery (word / character / paragraph or keyboard effect on text)
        // The planner leaves `pieces` empty when the unit cannot split this node or effect.
        // A glyph effect (tracking, axes, scramble, outline, aurora) on whole text is drawn by
        // character: the whole node has no glyphs to move or paint.
        val glyphBy = if (resolvedNode.text != null) PieceDelivery.glyphDrawUnit(effectId, by) else null
        val isTextPieceDelivery = resolvedNode.text != null &&
            (
                effectId == BuildEffects.KEYBOARD ||
                    glyphBy != null ||
                    (track.pieces != null && by != DeliveryBy.Child && by != DeliveryBy.Whole)
                )

        if (isTextPieceDelivery) {
            val durMs = track.textSpanMs(reducedMotion).coerceAtLeast(1)
            // Before the build starts (its delay) the elapsed time stays below 0, so an instant first
            // piece (appear, or the first character after skipped whitespace) is not shown early (#307).
            val elapsedMs = (track.drawnTimeAt(clock.t) - startMs.toFloat()).coerceIn(TEXT_BUILD_NOT_STARTED_MS, durMs.toFloat())
            val effectiveBy = when {
                glyphBy != null -> glyphBy
                effectId == BuildEffects.KEYBOARD && by == DeliveryBy.Whole -> DeliveryBy.Character
                else -> by
            }
            onSurfaceAlpha(pieceSurfaceAlpha(kind, effectId, track, clock.t, reducedMotion))
            onTextBuild(
                DocumentTextRenderState.Build(
                    payload = resolvedNode.text!!,
                    by = effectiveBy,
                    effectId = effectId,
                    kind = kind,
                    args = args,
                    curve = track.textCurve(curveV2, reducedMotion),
                    schedule = track.textSchedule(reducedMotion),
                    totalDurationMs = durMs,
                    elapsedMs = elapsedMs,
                    clockSegment = clock.segment.takeIf { clock.isActive },
                    trackStartMs = startMs,
                    fps = track.fps,
                    stageTravel = evalContext.stageTravel,
                ),
            )
            return
        }

        // Chart pieces (`by: series` and the other chart units) and table pieces (`by: row`, `column`,
        // `cell`) are drawn by the chart or table itself.
        if (resolvedNode.chart != null && ChartDelivery.isChartUnit(by) && track.pieces != null) return
        if (resolvedNode.table != null && TableDelivery.isTableUnit(by) && track.pieces != null) return

        // Container child-by-child staggered delivery (`by: child`)
        if (by == DeliveryBy.Child && rawNode.children.isNotEmpty() && track.pieces != null) {
            onSurfaceAlpha(pieceSurfaceAlpha(kind, effectId, track, clock.t, reducedMotion))
            val schedule = track.pieces
            for ((childIndex, child) in rawNode.children.withIndex()) {
                val slot = schedule?.slot(child.id)
                val childRawP = if (slot != null) {
                    track.progressFor(clock.t, slot.startMs, slot.durationMs, reducedMotion)
                } else {
                    rawP
                }
                val childCurve = if (track.useEffectDefaultCurve && curve == null) {
                    null
                } else {
                    slot?.curve?.toCurveV2() ?: curveV2
                }
                val childContext = evalContext.copy(
                    piece = PieceContext(index = childIndex, count = rawNode.children.size),
                    emPx = child.text?.let { textEmPx(it, colorResolver, evalContext.density) } ?: 0f,
                )
                if (movesOnlyLens(child)) {
                    val slotCurve = (slot?.curve ?: track.curve).toCurveV2()
                    onChildDelivery(child.id, ChildDeliveryOverride(loupeLensLayer(effectId, kind, childRawP, childContext, args, childCurve, slotCurve)))
                    continue
                }
                when (tier) {
                    EffectTier.Content -> {
                        val shapedP = childCurve?.sample(childRawP)?.coerceIn(0f, 1f) ?: childRawP
                        val content = ContentEffectInvocation(effectId, kind, shapedP, args)
                        onChildDelivery(child.id, ChildDeliveryOverride(LayerState.Identity, content))
                    }
                    else -> {
                        val ls = BuildEffects.evaluateLayer(
                            effectId = effectId,
                            kind = kind,
                            progress = childRawP,
                            context = childContext,
                            args = args,
                            curve = childCurve,
                        )
                        onChildDelivery(child.id, ChildDeliveryOverride(ls))
                    }
                }
            }
            return
        }

        // Whole-node build dispatch by tier
        when (tier) {
            EffectTier.Path -> {
                val canDrawPath = resolvedNode.kind == NodeKind.Shape || resolvedNode.kind == NodeKind.Connector || resolvedNode.kind == NodeKind.Mark
                if (reducedMotion || !canDrawPath) {
                    onLayerState(
                        BuildEffects.evaluateLayer(
                            effectId = BuildEffects.DISSOLVE,
                            kind = kind,
                            progress = rawP,
                            context = evalContext,
                            args = EffectArgs.Empty,
                            curve = curveV2,
                        ),
                    )
                } else {
                    onPathTrim(
                        BuildEffects.evaluatePath(
                            effectId = effectId,
                            kind = kind,
                            progress = rawP,
                            args = args,
                            curve = curveV2,
                        ),
                    )
                }
            }
            EffectTier.Content -> {
                val shapedP = curveV2?.sample(rawP)?.coerceIn(0f, 1f) ?: rawP
                onContentEffect(
                    ContentEffectInvocation(
                        effectId = effectId,
                        kind = kind,
                        progress = shapedP,
                        args = args,
                    ),
                )
            }
            EffectTier.Layer, EffectTier.Text -> {
                val effectiveEffect = if (effectId == BuildEffects.KEYBOARD) BuildEffects.DISSOLVE else effectId
                onLayerState(
                    BuildEffects.evaluateLayer(
                        effectId = effectiveEffect,
                        kind = kind,
                        progress = rawP,
                        context = evalContext,
                        args = args,
                        curve = curveV2,
                    ),
                )
            }
        }
    }

    private fun findTrackPlan(
        plan: SegmentPlan,
        nodeId: String,
        kind: TrackKind,
        buildId: String?,
        buildIndex: Int,
    ): TrackPlan? {
        if (buildId != null) {
            plan.tracks.firstOrNull { it.nodeId == nodeId && it.kind == kind && it.buildId == buildId }
                ?.let { return it }
        }
        return plan.tracks.firstOrNull { it.nodeId == nodeId && it.kind == kind && it.buildIndex == buildIndex }
    }

    /** The state of a node that [a] (its container's `by: child` build) and [b] (its own build) both move (see [combineBuildLayers]). */
    fun combineLayerStates(a: LayerState, b: LayerState, nodeSize: Size = Size.Zero): LayerState = combineBuildLayers(a, b, nodeSize)

    /** Interpolates all animatable properties between [from] and [to] at eased progress [t]. */
    fun interpolateNodeProperties(
        from: NodeSpec,
        to: NodeSpec,
        t: Float,
        colorResolver: DocumentColorResolver,
        interpolateFramePosition: Boolean = true,
        blendTable: Boolean = false,
    ): NodeSpec = interpolateDocumentNodeProperties(
        from = from,
        to = to,
        t = t,
        colorResolver = colorResolver,
        interpolateFramePosition = interpolateFramePosition,
        blendTable = blendTable,
    )

    internal fun interpolatePadding(a: PaddingSpec?, b: PaddingSpec?, t: Double): PaddingSpec =
        interpolateDocumentPadding(a, b, t)
}

/** A text build's elapsed time before it starts: below every piece's start, including an instant first piece. */
internal const val TEXT_BUILD_NOT_STARTED_MS: Float = -1f
