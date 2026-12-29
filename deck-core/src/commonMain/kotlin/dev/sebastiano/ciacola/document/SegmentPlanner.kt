package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.theme.REDUCED_MOTION_FADE_DURATION_MS
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Pure, layout-free, composition-free motion planner.
 *
 * Single source of timing for Timeline bars, carriers, `after` resolution, and renderers.
 */
object SegmentPlanner {

    internal const val DEFAULT_DURATION_MS: Int = 500

    /**
     * Plans a single beat segment on [slideId] (`beat = 0` is the slide's Entrance `Start -> Value(0)`;
     * `beat > 0` is `Value(beat - 1) -> Value(beat)`).
     */
    fun planSegment(
        document: DeckDocument,
        slideId: String,
        beat: Int,
        reducedMotion: Boolean = false,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
        themeName: String? = document.defaultTheme,
    ): SegmentPlan {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return SegmentPlan.Empty
        if (beat !in slide.beats.indices) return SegmentPlan.Empty

        val beatSpec = slide.beats[beat]
        val themeMotion = resolveThemeMotion(document, themeName)
        val themeTypography = resolveThemeTypography(document, themeName)
        val flatNodes = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
        val flatById = flatNodes.associateBy { it.node.id }
        val resolveCache = SegmentStaggerOrdering.BeatResolveCache()

        // Collect all build tasks participating on this beat.
        val tasks = mutableListOf<BuildTask>()
        val taskIdByNodeAndBuildIdx = HashMap<Pair<String, Int>, Int>()
        val lastTaskIdxByNode = HashMap<String, Int>()
        val taskIdxByNodeAndBuildId = HashMap<Pair<String, String>, Int>()

        for (entry in flatNodes) {
            val node = entry.node
            var prevTaskOnSameNode: Int? = null
            for ((bIdx, build) in node.builds.withIndex()) {
                val step = perBeatStep(node, bIdx, build, beat, slide.beats.lastIndex, effects)
                if (build.beat != beat && step == null) continue
                // Clip playback builds drive the image's own playhead, not segment tracks.
                if (build is Build.Playback || build is Build.Sim) continue
                // Beat 0 (the Entrance) plays enters, exits and emphasis; a beat-0 change is the resting base.
                if (beat == 0 && build is Build.Change) continue

                val taskIndex = tasks.size
                val phase = phaseOf(build)
                val geomKey = SegmentStaggerOrdering.placeKey(
                    entry = entry,
                    elements = flatById,
                    beat = if (phase == SlotPhase.Exit && beat > 0) beat - 1 else beat,
                    stage = document.stage,
                    resolveCache = resolveCache,
                )
                tasks += BuildTask(
                    index = taskIndex,
                    nodeEntry = entry,
                    buildIndex = bIdx,
                    build = build,
                    phase = phase,
                    prevSameNodeTask = prevTaskOnSameNode,
                    sortKey = geomKey,
                    step = step,
                )
                taskIdByNodeAndBuildIdx[node.id to bIdx] = taskIndex
                lastTaskIdxByNode[node.id] = taskIndex
                build.id?.let { taskIdxByNodeAndBuildId[node.id to it] = taskIndex }
                prevTaskOnSameNode = taskIndex
            }
        }

        // Also include declared specimen tracks active on this beat. A return slide shows them finished.
        val specimenTracks = if (slide.settledFromBeat != null) {
            emptyList()
        } else {
            collectSpecimenTracks(flatNodes, beat, specimens, reducedMotion, themeMotion)
        }

        if (tasks.isEmpty() && specimenTracks.isEmpty()) {
            return SegmentPlan.Empty
        }

        // Resolve `after` pointers to task indices, ignoring invalid/cross-beat/self/later references.
        val afterTargetByTask = IntArray(tasks.size) { -1 }
        for (task in tasks) {
            val afterRaw = task.build.after ?: continue
            val hashIdx = afterRaw.indexOf('#')
            val targetNodeId = if (hashIdx >= 0) afterRaw.substring(0, hashIdx) else afterRaw
            val targetBuildId = if (hashIdx >= 0) afterRaw.substring(hashIdx + 1) else null
            val targetTaskIdx = if (targetBuildId != null) {
                taskIdxByNodeAndBuildId[targetNodeId to targetBuildId]
            } else {
                lastTaskIdxByNode[targetNodeId]
            } ?: continue
            val targetTask = tasks[targetTaskIdx]
            if (targetTask.nodeEntry.node.id == task.nodeEntry.node.id && targetTask.buildIndex >= task.buildIndex) {
                continue // Cannot point at self or later build on same node.
            }
            afterTargetByTask[task.index] = targetTaskIdx
        }

        // Topological sort (Kahn's algorithm, ties broken by document order `task.index`).
        val orderedTaskIndices = stableTopologicalOrder(tasks, afterTargetByTask)

        // Compute rank per participating unsequenced node (exit uses before-beat geometry,
        // move/enter uses after-beat geometry; ties within 8 units share a rank).
        val unsequencedNodeRank = computeNodeRanks(
            tasks = tasks,
            afterTargetByTask = afterTargetByTask,
            stagger = beatSpec.stagger,
        )

        val unsequencedRankCount = (unsequencedNodeRank.values.maxOrNull() ?: 0) + 1

        val resolvedTracks = arrayOfNulls<TrackPlan>(tasks.size)
        for (tIdx in orderedTaskIndices) {
            val task = tasks[tIdx]
            val build = task.build
            val prevEnd = task.prevSameNodeTask?.let { resolvedTracks[it]?.endMs }
            val afterIdx = afterTargetByTask[tIdx]
            val afterEnd = if (afterIdx >= 0) resolvedTracks[afterIdx]?.endMs else null

            val isSequenced = prevEnd != null || afterEnd != null
            val dependencyEndMs = if (isSequenced) maxOf(prevEnd ?: 0, afterEnd ?: 0) else 0
            val buildDelay = build.delayMs ?: 0

            val startMs = if (reducedMotion) {
                0
            } else if (isSequenced) {
                dependencyEndMs + buildDelay
            } else {
                val phaseDelay = phaseTiming(beatSpec.phases, task.phase)?.delayMs ?: 0
                val stagger = beatSpec.stagger
                val nodeId = task.nodeEntry.node.id
                val staggerDelay = when {
                    stagger == null -> 0
                    nodeId in stagger.manual -> stagger.manual.getValue(nodeId)
                    else -> StaggerShaping.delayMs(stagger, unsequencedNodeRank[nodeId] ?: 0, unsequencedRankCount)
                }
                phaseDelay + staggerDelay + buildDelay
            }

            resolvedTracks[tIdx] = buildTrackPlan(
                task = task,
                stage = document.stage,
                startMs = startMs,
                beatPhases = beatSpec.phases,
                themeMotion = themeMotion,
                reducedMotion = reducedMotion,
                effects = effects,
                isSequenced = isSequenced,
                dependencyEndMs = dependencyEndMs,
                themeTypography = themeTypography,
            ).let { if (reducedMotion || build.fps == null) it else it.copy(fps = build.fps) }
        }

        val allTracks = buildList(tasks.size + specimenTracks.size) {
            for (t in resolvedTracks) {
                if (t != null) add(t)
            }
            addAll(specimenTracks)
        }
        val segmentMs = allTracks.maxOfOrNull { it.endMs } ?: 0
        return SegmentPlan(tracks = allTracks, segmentMs = segmentMs)
    }

    /**
     * Plans a cross-slide transition `fromSlideId -> toSlideId`.
     */
    fun planTransition(
        document: DeckDocument,
        fromSlideId: String,
        toSlideId: String,
        reducedMotion: Boolean = false,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
        themeName: String? = document.defaultTheme,
    ): SegmentPlan {
        val fromSlide = document.slides.firstOrNull { it.id == fromSlideId } ?: return SegmentPlan.Empty
        val toSlide = document.slides.firstOrNull { it.id == toSlideId } ?: return SegmentPlan.Empty
        val themeMotion = resolveThemeMotion(document, themeName)
        val transition = fromSlide.transition ?: themeMotion?.transition ?: TransitionSpec(type = TransitionType.Dissolve)

        if (transition.type == TransitionType.None) {
            return SegmentPlan.Empty
        }

        if (reducedMotion) {
            val track = TrackPlan(
                nodeId = "@transition:$fromSlideId->$toSlideId",
                buildId = null,
                startMs = 0,
                endMs = REDUCED_MOTION_FADE_DURATION_MS,
                curve = Curve.EaseInOut,
                pieces = null,
                kind = TrackKind.TransitionSlide,
            )
            return SegmentPlan(tracks = listOf(track), segmentMs = REDUCED_MOTION_FADE_DURATION_MS)
        }

        if (transition.type != TransitionType.MagicMove) {
            val delay = transition.delayMs ?: 0
            val curve = transition.curve ?: themeMotion?.curve ?: defaultTransitionCurve(transition.type)
            val dur = resolveCurveDurationMs(
                curve = curve,
                explicitDurationMs = transition.durationMs,
                fallbackDurationMs = themeMotion?.durationMs ?: DEFAULT_DURATION_MS,
            )
            val track = TrackPlan(
                nodeId = "@transition:$fromSlideId->$toSlideId",
                buildId = null,
                startMs = delay,
                endMs = delay + dur,
                curve = curve,
                pieces = null,
                kind = TrackKind.TransitionSlide,
            )
            return SegmentPlan(tracks = listOf(track), segmentMs = track.endMs)
        }

        // Magic Move: plan matched travelling nodes (Move phase), unmatched A nodes (Exit), unmatched B nodes (Enter).
        val matchResult = CrossSlideGeometry.matchCrossSlidePairs(fromSlide, toSlide, document.stage)
        val matchedIds = matchResult.pairs.mapTo(hashSetOf()) { it.nodeId }
        val matchedFromIds = matchResult.pairs.mapTo(hashSetOf()) { it.fromNodeId }
        val fromLastBeat = fromSlide.beats.lastIndex.coerceAtLeast(0)

        // The outermost matched node owns the move; descendants inside a matched travelling
        // container MUST NOT receive separate unmatched Exit / Enter tracks. Neither do objects in a
        // container that has left already or enters later: the transition does not draw them.
        val fromFlatNodes = SegmentStaggerOrdering.flattenSlideNodes(fromSlide.nodes)
        val exitNodes = fromFlatNodes.filter { entry ->
            isPresentWithContainers(entry) { JsonMergePatch.isNodePresentAtBeat(it, fromLastBeat) } &&
                entry.node.id !in matchedFromIds &&
                entry.ancestors.none { it.id in matchedFromIds }
        }
        val enterNodes = SegmentStaggerOrdering.flattenSlideNodes(toSlide.nodes).filter { entry ->
            isPresentWithContainers(entry) { JsonMergePatch.isNodePresentAtStart(it) } &&
                entry.node.id !in matchedIds &&
                entry.ancestors.none { it.id in matchedIds }
        }

        val phases = transition.phases
        val stagger = transition.stagger
        val defaultDuration = transition.durationMs ?: themeMotion?.durationMs ?: DEFAULT_DURATION_MS
        val defaultCurve = transition.curve ?: themeMotion?.curve ?: Curve.EaseInOut

        // Compute ranks: Exit by A's geometry, Move & Enter by B's geometry.
        val resolveCacheA = SegmentStaggerOrdering.BeatResolveCache()
        val resolveCacheB = SegmentStaggerOrdering.BeatResolveCache()
        val fromFlatById = fromFlatNodes.associateBy { it.node.id }
        val exitRanks = SegmentStaggerOrdering.computeGeometryRanks(
            items = MagicMoveUnmatchedTiming.withOwnStagger(exitNodes).map { it.node.id to SegmentStaggerOrdering.placeKey(it, fromFlatById, fromLastBeat, document.stage, resolveCacheA) },
            stagger = stagger,
        )
        val toFlatNodes = SegmentStaggerOrdering.flattenSlideNodes(toSlide.nodes)
        val toFlatById = toFlatNodes.associateBy { it.node.id }
        val moveRanks = SegmentStaggerOrdering.computeGeometryRanks(
            items = matchResult.pairs.map { p ->
                val toEntry = toFlatById.getValue(p.nodeId)
                p.nodeId to SegmentStaggerOrdering.placeKey(toEntry, toFlatById, 0, document.stage, resolveCacheB)
            },
            stagger = stagger,
        )
        val enterRanks = SegmentStaggerOrdering.computeGeometryRanks(
            items = MagicMoveUnmatchedTiming.withOwnStagger(enterNodes).map { it.node.id to SegmentStaggerOrdering.placeKey(it, toFlatById, 0, document.stage, resolveCacheB) },
            stagger = stagger,
        )

        val tracks = mutableListOf<TrackPlan>()

        // Exit tracks
        // Without fade, unmatched objects cut: out as the transition starts, in once the moves end.
        val cut = !transition.fadeUnmatched
        // A top-level node's own `magicMove` timing replaces the phase's; its descendants share its track (MagicMoveUnmatchedTiming).
        val exitPhase = MagicMoveUnmatchedTiming.phaseOf(transition, themeMotion, exiting = true)
        tracks += MagicMoveUnmatchedTiming.sideTracks(exitNodes, exiting = true, exitPhase, if (cut) transition.delayMs ?: 0 else null) {
            staggerDelayFor(it, exitRanks, stagger)
        }

        // Travelling (Move) tracks
        val movePhaseTiming = phases?.move
        val moveBaseDelay = (transition.delayMs ?: 0) + (movePhaseTiming?.delayMs ?: 0)
        val moveCurve = movePhaseTiming?.curve ?: defaultCurve
        val moveDur = resolveCurveDurationMs(moveCurve, movePhaseTiming?.durationMs, defaultDuration)
        // `trackStart` already includes `transition.delayMs + phases.move.delayMs`, so slot
        // schedules evaluated relative to `trackStart` must not add `phases.move.delayMs` twice.
        val relativeParentPhases = phases?.relativeToMove()
        for (pair in matchResult.pairs) {
            val st = staggerDelayFor(pair.nodeId, moveRanks, stagger)
            val trackStart = moveBaseDelay + st
            val element = transition.elements[pair.nodeId]
            val (elCurve, elDur) = MagicMoveElementTiming.resolve(element, moveCurve, moveDur)
            if (pair.kind == NodeKind.Text) {
                val fromText = pair.fromNode.text?.value?.plainText.orEmpty()
                val toText = pair.toNode.text?.value?.plainText.orEmpty()
                val morphSpec = transition.text[pair.nodeId] ?: pair.toNode.text?.morph ?: pair.fromNode.text?.morph
                if (pair.fromNode.text != pair.toNode.text || morphSpec != null) {
                    val effectiveMorph = morphSpec ?: TextMorphSpec()
                    val schedule = buildTextMorphPieceSchedule(
                        fromText = fromText,
                        toText = toText,
                        morph = effectiveMorph,
                        parentPhases = MagicMoveElementTiming.textParentPhases(element, relativeParentPhases),
                        fallbackCurve = elCurve,
                        fallbackDurationMs = elDur,
                    )
                    tracks += TrackPlan(
                        nodeId = pair.nodeId,
                        buildId = null,
                        startMs = trackStart,
                        endMs = trackStart + schedule.spanMs,
                        curve = elCurve,
                        pieces = schedule,
                        kind = TrackKind.TransitionMove,
                    )
                    continue
                }
            }
            tracks += TrackPlan(
                nodeId = pair.nodeId,
                buildId = null,
                startMs = trackStart,
                endMs = trackStart + elDur,
                curve = elCurve,
                pieces = null,
                kind = TrackKind.TransitionMove,
            )
        }

        // Enter tracks
        val cutInMs = unmatchedCutInMs(tracks, transition)
        val enterPhase = MagicMoveUnmatchedTiming.phaseOf(transition, themeMotion, exiting = false)
        tracks += MagicMoveUnmatchedTiming.sideTracks(enterNodes, exiting = false, enterPhase, if (cut) cutInMs else null) {
            staggerDelayFor(it, enterRanks, stagger)
        }

        // If neither slide has nodes (background-only Magic Move), still produce a background dissolve track.
        if (tracks.isEmpty()) {
            val delay = transition.delayMs ?: 0
            val dur = resolveCurveDurationMs(defaultCurve, transition.durationMs, defaultDuration)
            tracks += TrackPlan(
                nodeId = "@transition:$fromSlideId->$toSlideId",
                buildId = null,
                startMs = delay,
                endMs = delay + dur,
                curve = defaultCurve,
                pieces = null,
                kind = TrackKind.TransitionSlide,
            )
        }

        // Children of a moving container that exist on one slide only have no track, but the segment waits for them.
        val childrenEndMs = if (cut) 0 else MagicMoveUnmatchedTiming.oneSidedChildrenEndMs(matchResult.pairs, fromLastBeat, exitPhase, enterPhase)
        return SegmentPlan(
            tracks = tracks,
            segmentMs = maxOf(tracks.maxOfOrNull { it.endMs } ?: 0, childrenEndMs),
        )
    }

    /**
     * When a Magic Move without `fadeUnmatched` brings unmatched objects in: once every matched
     * object has finished moving (the transition's delay when nothing moves). Children of matched
     * containers that exist on one slide only cut at the same moments as top-level objects.
     */
    fun unmatchedCutInMs(tracks: List<TrackPlan>, transition: TransitionSpec): Int =
        tracks.filter { it.kind == TrackKind.TransitionMove }.maxOfOrNull { it.endMs } ?: (transition.delayMs ?: 0)

    /**
     * Computes the per-slide plan invalidation cache key:
     * `hash(slide N, resolved active theme, palettes referenced, fonts, specimen declarations
     * referenced, loopPeriodsMs, stage size, last-beat nodes of slide N-1, beat-0 nodes of slide N+1)`.
     */
    fun slidePlanCacheKey(
        document: DeckDocument,
        slideIndex: Int,
        themeName: String? = document.defaultTheme,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): String = SlidePlanCacheKeys.slidePlanCacheKey(document, slideIndex, themeName, specimens)

    fun slideLintCacheKey(
        document: DeckDocument,
        slideIndex: Int,
        themeName: String? = document.defaultTheme,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        assetFingerprints: Map<String, String> = emptyMap(),
        fontResolverTag: String = "default",
    ): String = SlidePlanCacheKeys.slideLintCacheKey(
        document = document,
        slideIndex = slideIndex,
        themeName = themeName,
        specimens = specimens,
        assetFingerprints = assetFingerprints,
        fontResolverTag = fontResolverTag,
    )

    // ── Internal planning helpers ───────────────────────────────────────────────────────────────

    private data class BuildTask(
        val index: Int,
        val nodeEntry: SegmentStaggerOrdering.FlatNodeEntry,
        val buildIndex: Int,
        val build: Build,
        val phase: SlotPhase,
        val prevSameNodeTask: Int?,
        val sortKey: DocumentSortKey,
        /** For a `perBeat` chart or table build, the data pieces (after `reverse`) this beat delivers. */
        val step: IntRange? = null,
    )

    /** Whether a build of [node] starts on [beat], or is a `perBeat` delivery that continues there. */
    internal fun hasBuildOn(node: NodeSpec, beat: Int, lastBeat: Int): Boolean = node.builds.withIndex().any { (index, build) ->
        build.beat == beat || perBeatStep(node, index, build, beat, lastBeat, BuildEffectRegistry.Standard) != null
    }

    /** The beats that the build of [node] at [buildIndex] plays on: its own, and the later ones of a `perBeat` delivery. */
    internal fun beatsOfBuild(node: NodeSpec, buildIndex: Int, lastBeat: Int, effects: BuildEffectRegistry): List<Int> {
        val build = node.builds[buildIndex]
        return (0..lastBeat).filter { it == build.beat || perBeatStep(node, buildIndex, build, it, lastBeat, effects) != null }
    }

    /**
     * The index of the first build of [node] that [planSegment] puts on the timeline of [beat], or `null`
     * when there is none. A manual delay of the node on that beat moves this build only: the others start
     * after it.
     */
    internal fun firstPlannedBuildOn(node: NodeSpec, beat: Int, lastBeat: Int): Int? =
        node.builds.indices.firstOrNull { isPlannedOn(node, it, beat, lastBeat) }

    /** Whether [planSegment] puts build [index] of [node] on the timeline of [beat]. A `perBeat` delivery is on several. */
    internal fun isPlannedOn(node: NodeSpec, index: Int, beat: Int, lastBeat: Int): Boolean {
        val build = node.builds[index]
        return build !is Build.Playback && build !is Build.Sim && !(beat == 0 && build is Build.Change) &&
            (build.beat == beat || perBeatStep(node, index, build, beat, lastBeat, BuildEffectRegistry.Standard) != null)
    }

    /**
     * The data pieces a `perBeat` chart or table enter [build] delivers on [beat] (see
     * [ChartDelivery.stepPieces]), or `null` when the build does not step or has nothing here.
     */
    private fun perBeatStep(node: NodeSpec, buildIndex: Int, build: Build, beat: Int, lastBeat: Int, effects: BuildEffectRegistry): IntRange? {
        if (build !is Build.Enter || !build.perBeat || !DataDelivery.isDataUnit(build.by) || beat < build.beat) return null
        if (ChartDelivery.deliveryEnded(node, buildIndex, beat)) return null
        // The delivery order is the node's when the build starts; a patch that does not decode (a
        // load error) leaves the build on its own beat.
        val resolved = ChartDelivery.nodeAtBuild(node, buildIndex) ?: return null
        if (!PieceDelivery.deliversPieces(effects.find(build.effect), build.by, resolved)) return null
        val count = DataDelivery.dataPieces(resolved, build.by).size
        return ChartDelivery.stepPieces(build.beat, beat, lastBeat, count).takeIf { !it.isEmpty() }
    }

    private fun buildTrackPlan(
        task: BuildTask,
        stage: StageSize,
        startMs: Int,
        beatPhases: Phases?,
        themeMotion: ThemeMotionDefaults?,
        reducedMotion: Boolean,
        effects: BuildEffectRegistry,
        isSequenced: Boolean,
        dependencyEndMs: Int,
        themeTypography: Map<String, TextStyleOverride> = emptyMap(),
    ): TrackPlan {
        val node = task.nodeEntry.node
        val build = task.build
        val phaseTiming = phaseTiming(beatPhases, task.phase)

        if (reducedMotion) {
            return buildReducedMotionTrack(task, startMs, node, build, isSequenced, dependencyEndMs)
        }

        return when (build) {
            is Build.Enter, is Build.Exit, is Build.Emphasis -> {
                val effectId = when (build) {
                    is Build.Enter -> build.effect
                    is Build.Exit -> build.effect
                    is Build.Emphasis -> build.effect
                }
                var by = when (build) {
                    is Build.Enter -> build.by
                    is Build.Exit -> build.by
                    is Build.Emphasis -> build.by
                }
                // `keyboard` types whole text by character too (KeyboardTyping.typesWholeText).
                val typesWhole = KeyboardTyping.typesWholeText(effectId, by, node)
                if (typesWhole) by = DeliveryBy.Character
                val stagger = when (build) {
                    is Build.Enter -> build.stagger
                    is Build.Exit -> build.stagger
                    is Build.Emphasis -> build.stagger
                }
                val args = when (build) {
                    is Build.Enter -> build.args
                    is Build.Exit -> build.args
                    is Build.Emphasis -> build.args
                }
                val effectDecl = effects.find(effectId)
                // A unit the effect or node cannot split plays on the whole node (lint: BUILD_BY_UNSUPPORTED).
                // Chart and table pieces are those of the node when the build starts, after earlier changes.
                val dataNode = if (DataDelivery.isDataUnit(by)) ChartDelivery.nodeAtBuild(node, task.buildIndex) else null
                val inPieces = PieceDelivery.deliversPieces(effectDecl, by, dataNode ?: node, isEmphasis = build is Build.Emphasis)
                val explicitCurve = build.curve
                    ?: phaseTiming?.curve
                    ?: effectDecl?.defaultCurve
                val useEffectDefaultCurve = explicitCurve == null
                val playsOnSlots = inPieces && (by in PieceDelivery.TEXT_UNITS || ChartDelivery.isChartUnit(by))
                val curve = explicitCurve
                    ?: defaultBuildEffectDisplayCurve(effectId, build, playsOnSlots)
                val durationMs = resolveCurveDurationMs(
                    curve = curve,
                    explicitDurationMs = build.durationMs ?: phaseTiming?.durationMs,
                    fallbackDurationMs = effectDecl?.defaultDurationMs ?: themeMotion?.durationMs ?: DEFAULT_DURATION_MS,
                )
                val kind = when (build) {
                    is Build.Enter -> TrackKind.Enter
                    is Build.Exit -> TrackKind.Exit
                    is Build.Emphasis -> TrackKind.Emphasis
                }
                // Each piece plays every counted pass; a loop counts as one iteration.
                val repeat = (build as? Build.Emphasis)?.let { BuildRepeatTiming.trackRepeat(it.repeat, it.autoReverse, durationMs) }
                val spanMs = durationMs * (repeat?.passes ?: 1)

                if (!inPieces) {
                    TrackPlan(
                        nodeId = node.id,
                        buildId = build.id,
                        startMs = startMs,
                        endMs = startMs + spanMs,
                        curve = curve,
                        pieces = null,
                        kind = kind,
                        buildIndex = task.buildIndex,
                        useEffectDefaultCurve = useEffectDefaultCurve,
                        isSequenced = isSequenced,
                        dependencyEndMs = dependencyEndMs,
                        repeat = repeat,
                    )
                } else {
                    // Text pieces too are those of the text when the build starts.
                    val resolvedNode = dataNode ?: PieceDelivery.nodeWhenBuildStarts(node, build, task.buildIndex, by)
                    val schedule = if (DataDelivery.isDataUnit(by)) {
                        DataDelivery.schedule(resolvedNode, by, stagger, spanMs, curve, task.phase, build is Build.Exit, task.step)
                    } else buildDeliveryPieceSchedule(
                        node = resolvedNode,
                        entry = task.nodeEntry,
                        beat = build.beat,
                        stage = stage,
                        by = by,
                        stagger = stagger,
                        durationMs = if (typesWhole) KeyboardTyping.KEYSTROKE_MS else spanMs,
                        curve = curve,
                        phase = task.phase,
                        effectDecl = effectDecl,
                        args = args,
                        isExit = build is Build.Exit,
                        themeTypography = themeTypography,
                        fit = { if (typesWhole) KeyboardTyping.fitToDuration(it, build.durationMs ?: phaseTiming?.durationMs) else it },
                    )
                    TrackPlan(
                        nodeId = node.id,
                        buildId = build.id,
                        startMs = startMs,
                        // Empty text has no pieces: it keeps the build's whole-node timing.
                        endMs = startMs + if (schedule.slots.isEmpty()) spanMs else KeyboardTyping.trackSpanMs(schedule),
                        curve = curve,
                        pieces = schedule.takeIf { it.slots.isNotEmpty() },
                        kind = kind,
                        buildIndex = task.buildIndex,
                        useEffectDefaultCurve = useEffectDefaultCurve,
                        isSequenced = isSequenced,
                        dependencyEndMs = dependencyEndMs,
                        repeat = repeat,
                    )
                }
            }

            is Build.Playback, is Build.Sim -> error("Playback and sim builds never become segment tasks")

            is Build.Change -> {
                val curve = build.curve
                    ?: phaseTiming?.curve
                    ?: themeMotion?.curve
                    ?: Curve.EaseInOut
                val requestedDurationMs = resolveCurveDurationMs(
                    curve = curve,
                    explicitDurationMs = build.durationMs ?: phaseTiming?.durationMs,
                    fallbackDurationMs = themeMotion?.durationMs ?: DEFAULT_DURATION_MS,
                )

                // A change of the code, its language or its highlighted lines uses warpSchedule(tokenDurationMs, reducedMotion = false).
                if (node.kind == NodeKind.Code && isCodeWarpChange(build.set)) {
                    val ws = warpSchedule(requestedDurationMs, reducedMotion = false)
                    return TrackPlan(
                        nodeId = node.id,
                        buildId = build.id,
                        startMs = startMs,
                        endMs = startMs + ws.totalSpanMs,
                        curve = curve,
                        pieces = null,
                        kind = TrackKind.Change,
                        buildIndex = task.buildIndex,
                        warpSchedule = ws,
                        isSequenced = isSequenced,
                        dependencyEndMs = dependencyEndMs,
                    )
                }

                // Text change produces a PieceSchedule including mandatory `@size` slot.
                if (node.kind == NodeKind.Text && isTextMorphChange(node, build, task.buildIndex)) {
                    val beforeNode = JsonMergePatch.resolveNodeBeforeBuild(node, task.buildIndex)
                    val afterNode = JsonMergePatch.resolveNodeAfterBuild(node, task.buildIndex)
                    val fromText = beforeNode.text?.value?.plainText.orEmpty()
                    val toText = afterNode.text?.value?.plainText.orEmpty()
                    val morphSpec = build.morph ?: afterNode.text?.morph ?: beforeNode.text?.morph ?: TextMorphSpec()
                    val schedule = buildTextMorphPieceSchedule(
                        fromText = fromText,
                        toText = toText,
                        morph = morphSpec,
                        parentPhases = beatPhases?.forTextChange(isSequenced),
                        fallbackCurve = curve,
                        fallbackDurationMs = requestedDurationMs,
                    )
                    return TrackPlan(
                        nodeId = node.id,
                        buildId = build.id,
                        startMs = startMs,
                        endMs = startMs + schedule.spanMs,
                        curve = curve,
                        pieces = schedule,
                        kind = TrackKind.Change,
                        buildIndex = task.buildIndex,
                        isSequenced = isSequenced,
                        dependencyEndMs = dependencyEndMs,
                    )
                }

                TrackPlan(
                    nodeId = node.id,
                    buildId = build.id,
                    startMs = startMs,
                    endMs = startMs + requestedDurationMs,
                    curve = curve,
                    pieces = null,
                    kind = TrackKind.Change,
                    buildIndex = task.buildIndex,
                    isSequenced = isSequenced,
                    dependencyEndMs = dependencyEndMs,
                )
            }
        }
    }

    private fun buildReducedMotionTrack(
        task: BuildTask,
        startMs: Int,
        node: NodeSpec,
        build: Build,
        isSequenced: Boolean,
        dependencyEndMs: Int,
    ): TrackPlan {
        val kind = when (build) {
            is Build.Enter -> TrackKind.Enter
            is Build.Exit -> TrackKind.Exit
            is Build.Emphasis -> TrackKind.Emphasis
            is Build.Change, is Build.Playback, is Build.Sim -> TrackKind.Change
        }
        val isZeroAppear = (build is Build.Enter && build.effect == "appear") ||
            (build is Build.Exit && build.effect == "appear") ||
            (build.durationMs == 0)
        if (node.kind == NodeKind.Code && build is Build.Change && isCodeWarpChange(build.set)) {
            val ws = warpSchedule(build.durationMs ?: DEFAULT_DURATION_MS, reducedMotion = true)
            return TrackPlan(
                nodeId = node.id,
                buildId = build.id,
                startMs = startMs,
                endMs = startMs + ws.totalSpanMs,
                curve = Curve.EaseInOut,
                pieces = null,
                kind = kind,
                buildIndex = task.buildIndex,
                warpSchedule = ws,
                isSequenced = isSequenced,
                dependencyEndMs = dependencyEndMs,
            )
        }
        val dur = if (isZeroAppear) 0 else REDUCED_MOTION_FADE_DURATION_MS
        // A `perBeat` chart or table build fades this beat's pieces in together, so the node never fades whole.
        val dataNode = if (task.step != null) ChartDelivery.nodeAtBuild(node, task.buildIndex) else null
        val stepPieces = if (task.step != null && build is Build.Enter && dataNode != null) {
            DataDelivery.schedule(dataNode, build.by, build.stagger, dur, Curve.EaseInOut, task.phase, isExit = false, step = task.step)
                .let { schedule -> PieceSchedule(schedule.slots.map { it.copy(startMs = 0) }) }
        } else {
            null
        }
        return TrackPlan(
            nodeId = node.id,
            buildId = build.id,
            startMs = startMs,
            endMs = startMs + dur,
            curve = Curve.EaseInOut,
            pieces = stepPieces,
            kind = kind,
            buildIndex = task.buildIndex,
            isSequenced = isSequenced,
            dependencyEndMs = dependencyEndMs,
        )
    }

    private fun buildDeliveryPieceSchedule(
        node: NodeSpec,
        entry: SegmentStaggerOrdering.FlatNodeEntry,
        beat: Int,
        stage: StageSize,
        by: DeliveryBy,
        stagger: Stagger?,
        durationMs: Int,
        curve: Curve,
        phase: SlotPhase,
        effectDecl: BuildEffectDeclaration?,
        args: Map<String, kotlinx.serialization.json.JsonElement>,
        isExit: Boolean,
        themeTypography: Map<String, TextStyleOverride> = emptyMap(),
        /** Changes the automatic starts. The hand-set ones go on top, as they are. */
        fit: (PieceSchedule) -> PieceSchedule = { it },
    ): PieceSchedule {
        // `by: character` delivers a programming ligature in a ligating font as one unit (#306):
        // its characters keep their own addresses but share one rank, so they start together.
        var characterUnits: IntArray? = null
        val items: List<Pair<String, Int>> = when (by) {
            // A child that is off the slide for the whole step takes no turn, or the others would wait for it.
            DeliveryBy.Child -> node.children.filterNot { it.isAbsentThroughout(beat) }.mapIndexed { idx, child -> child.id to idx }
            DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character -> {
                val plain = node.text?.value?.plainText.orEmpty()
                val tokens = TextTokenizer.tokenizeForDelivery(plain, by)
                val text = node.text
                if (by == DeliveryBy.Character && text != null) {
                    val ligating = ProgrammingLigatures.ligatingRanges(text, themeTypography)
                    if (ligating.isNotEmpty()) characterUnits = ProgrammingLigatures.characterUnits(plain, tokens, ligating)
                }
                tokens.map { tok ->
                    val rankGroup = if (stagger?.order == StaggerOrder.TopToBottom) tok.lineIndex else -1
                    tok.address to rankGroup
                }
            }
            else -> emptyList()
        }

        if (items.isEmpty()) {
            return PieceSchedule(emptyList())
        }

        val count = items.size
        val units = characterUnits
        val unitCount = units?.let { (it.maxOrNull() ?: -1) + 1 } ?: count
        val reverse = (stagger?.reverse == true) xor (isExit && effectDecl?.id == "keyboard")
        val orderedIndices = if (reverse) (count - 1 downTo 0).toList() else (0 until count).toList()

        // Compute rank per item (for TopToBottom inside text, items on the same logical line share a rank).
        // Children rank by their stage geometry for the geometric orders; reverse flips the ranks
        // before the stagger distribution applies.
        val rankByOrigIndex = IntArray(count)
        if (by == DeliveryBy.Child && stagger != null && stagger.order != StaggerOrder.Document) {
            val childKeys = SegmentStaggerOrdering.childSortKeys(entry, beat, stage)
            val keys = items.mapNotNull { (id, _) -> childKeys[id]?.let { id to it } }
            val ranks = SegmentStaggerOrdering.computeGeometryRanks(keys, stagger.copy(reverse = reverse))
            for (i in items.indices) {
                rankByOrigIndex[i] = ranks[items[i].first] ?: i
            }
        } else if (stagger?.order == StaggerOrder.TopToBottom && by != DeliveryBy.Child) {
            val distinctLines = items.map { it.second }.distinct().let { if (reverse) it.reversed() else it }
            val lineRank = distinctLines.withIndex().associate { (r, line) -> line to r }
            for (i in items.indices) {
                rankByOrigIndex[i] = lineRank[items[i].second] ?: 0
            }
        } else if (units != null) {
            for (i in items.indices) {
                rankByOrigIndex[i] = if (reverse) unitCount - 1 - units[i] else units[i]
            }
        } else {
            for ((rank, origIdx) in orderedIndices.withIndex()) {
                rankByOrigIndex[origIdx] = rank
            }
        }

        val rankCount = (rankByOrigIndex.maxOrNull() ?: 0) + 1
        val slots = ArrayList<Slot>(count)
        for ((origIdx, item) in items.withIndex()) {
            val addr = item.first
            val rank = rankByOrigIndex[origIdx]
            val slotStart = when {
                effectDecl?.pieceStartMs != null -> effectDecl.pieceStartMs.invoke(rank, unitCount, stagger, args)
                stagger != null -> StaggerShaping.delayMs(stagger, rank, rankCount)
                else -> 0
            }
            slots += Slot(
                address = addr,
                startMs = slotStart,
                durationMs = durationMs,
                curve = curve,
                phase = phase,
            )
        }
        return fit(PieceSchedule(slots)).withManualStarts(stagger?.manual.orEmpty())
    }

    /**
     * Builds the [PieceSchedule] for a text morph, including one slot per [PureTextDiff] fragment
     * AND the mandatory `@size` slot carrying the Move phase's delay, duration, and curve.
     */
    internal fun buildTextMorphPieceSchedule(
        fromText: String,
        toText: String,
        morph: TextMorphSpec,
        parentPhases: Phases?,
        fallbackCurve: Curve,
        fallbackDurationMs: Int,
    ): PieceSchedule {
        val diff = TextTokenizer.diff(fromText, toText, morph.by, morph.pruneStopwords)
        val effectivePhases = morph.phases ?: parentPhases
        val stagger = morph.stagger
        val manual = ManualDelayKeys.byPieceAddress(stagger?.manual.orEmpty(), diff.exiting.map { it.address })
        // Unset phase fields take Keynote-like sequenced defaults; see TextMorphPhaseDefaults.
        val resolved = TextMorphPhaseDefaults.resolve(
            phases = effectivePhases,
            hasExit = diff.exiting.isNotEmpty(),
            hasEnter = diff.entering.isNotEmpty(),
            baseDurationMs = fallbackDurationMs,
            fallbackCurve = fallbackCurve,
            durationFor = { curve, requestedMs -> resolveCurveDurationMs(curve, requestedMs, fallbackDurationMs) },
        )

        fun phaseSpec(phase: SlotPhase): Triple<Int, Int, Curve> =
            resolved.getValue(phase).let { Triple(it.delayMs, it.durationMs, it.curve) }

        val (exitDelay, exitDur, exitCurve) = phaseSpec(SlotPhase.Exit)
        val (moveDelay, moveDur, moveCurve) = phaseSpec(SlotPhase.Move)
        val (enterDelay, enterDur, enterCurve) = phaseSpec(SlotPhase.Enter)

        val slots = ArrayList<Slot>(diff.fragments.size + 1)

        fun appendPhaseFragments(
            frags: List<TextDiffFragment>,
            phase: SlotPhase,
            phaseDelay: Int,
            phaseDur: Int,
            phaseCurve: Curve,
        ) {
            if (frags.isEmpty()) return
            val reverse = stagger?.reverse == true
            val ordered = if (reverse) frags.reversed() else frags
            val rankByAddr = HashMap<String, Int>(frags.size)
            if (stagger?.order == StaggerOrder.TopToBottom) {
                val distinctLines = ordered.map { it.lineIndex }.distinct()
                val lineRank = distinctLines.withIndex().associate { (r, ln) -> ln to r }
                for (f in frags) {
                    rankByAddr[f.address] = lineRank[f.lineIndex] ?: 0
                }
            } else {
                for ((rank, f) in ordered.withIndex()) {
                    rankByAddr[f.address] = rank
                }
            }

            val rankCount = (rankByAddr.values.maxOrNull() ?: 0) + 1
            for (frag in frags) {
                val rank = rankByAddr[frag.address] ?: 0
                val start = manual[frag.address]
                    ?: (phaseDelay + (stagger?.let { StaggerShaping.delayMs(it, rank, rankCount) } ?: 0))
                slots += Slot(
                    address = frag.address,
                    startMs = start,
                    durationMs = phaseDur,
                    curve = phaseCurve,
                    phase = phase,
                )
            }
        }

        appendPhaseFragments(diff.exiting, SlotPhase.Exit, exitDelay, exitDur, exitCurve)
        appendPhaseFragments(diff.kept, SlotPhase.Move, moveDelay, moveDur, moveCurve)
        appendPhaseFragments(diff.entering, SlotPhase.Enter, enterDelay, enterDur, enterCurve)

        // Mandatory `@size` slot on EVERY text morph (even with 0 kept fragments or empty endpoints).
        slots += Slot(
            address = Slot.SIZE_ADDRESS,
            startMs = moveDelay,
            durationMs = moveDur,
            curve = moveCurve,
            phase = SlotPhase.Move,
        )
        return PieceSchedule(slots, mapOf(SlotPhase.Exit to exitDelay, SlotPhase.Move to moveDelay, SlotPhase.Enter to enterDelay))
    }

    private fun collectSpecimenTracks(
        flatNodes: List<SegmentStaggerOrdering.FlatNodeEntry>,
        beat: Int,
        specimens: DeckSpecimenRegistry,
        reducedMotion: Boolean,
        themeMotion: ThemeMotionDefaults?,
    ): List<TrackPlan> {
        val out = mutableListOf<TrackPlan>()
        for (entry in flatNodes) {
            val sp = entry.node.specimen ?: continue
            val decl = specimens.find(sp.ref) ?: continue
            if (!isSpecimenPresentAtBeat(entry, beat)) continue
            for (trackDecl in decl.tracks) {
                val override = sp.tracks[trackDecl.name]
                val effectiveBeat = override?.beat ?: trackDecl.beat
                if (effectiveBeat != beat) continue
                val startMs = if (reducedMotion) 0 else (override?.delayMs ?: trackDecl.delayMs)
                val curve = override?.curve ?: trackDecl.curve
                val dur = if (reducedMotion) {
                    if ((override?.durationMs ?: trackDecl.durationMs) == 0) 0 else REDUCED_MOTION_FADE_DURATION_MS
                } else {
                    resolveCurveDurationMs(
                        curve = curve,
                        explicitDurationMs = override?.durationMs ?: trackDecl.durationMs,
                        fallbackDurationMs = themeMotion?.durationMs ?: DEFAULT_DURATION_MS,
                    )
                }
                out += TrackPlan(
                    nodeId = entry.node.id,
                    buildId = trackDecl.name,
                    startMs = startMs,
                    endMs = startMs + dur,
                    curve = if (reducedMotion) Curve.EaseInOut else curve,
                    pieces = null,
                    kind = TrackKind.SpecimenTrack,
                )
            }
        }
        return out
    }

    private fun computeNodeRanks(
        tasks: List<BuildTask>,
        afterTargetByTask: IntArray,
        stagger: Stagger?,
    ): Map<String, Int> {
        // First unsequenced task per node supplies that node's sort key.
        val items = LinkedHashMap<String, DocumentSortKey>()
        for (task in tasks) {
            if (task.prevSameNodeTask == null && afterTargetByTask[task.index] < 0) {
                items.putIfAbsent(task.nodeEntry.node.id, task.sortKey)
            }
        }
        return SegmentStaggerOrdering.computeGeometryRanks(items.entries.map { it.key to it.value }, stagger)
    }

    private fun stableTopologicalOrder(
        tasks: List<BuildTask>,
        afterTargetByTask: IntArray,
    ): List<Int> {
        val n = tasks.size
        val inDegree = IntArray(n)
        val dependents = Array(n) { mutableListOf<Int>() }

        for (task in tasks) {
            val deps = linkedSetOf<Int>()
            task.prevSameNodeTask?.let { deps += it }
            val afterIdx = afterTargetByTask[task.index]
            if (afterIdx >= 0) deps += afterIdx
            inDegree[task.index] = deps.size
            for (d in deps) {
                dependents[d] += task.index
            }
        }

        val ready = sortedSetOf<Int>()
        for (i in 0 until n) {
            if (inDegree[i] == 0) ready += i
        }

        val result = ArrayList<Int>(n)
        val emitted = BooleanArray(n)
        while (ready.isNotEmpty()) {
            val next = ready.first()
            ready.remove(next)
            result += next
            emitted[next] = true
            for (dep in dependents[next]) {
                inDegree[dep]--
                if (inDegree[dep] == 0) {
                    ready += dep
                }
            }
        }

        // Cycle fallback: emit remaining nodes in document order (treating cyclic `after` as absent).
        if (result.size < n) {
            for (i in 0 until n) {
                if (!emitted[i]) {
                    afterTargetByTask[i] = -1
                    result += i
                }
            }
        }
        return result
    }

    private fun phaseOf(build: Build): SlotPhase = when (build) {
        is Build.Exit -> SlotPhase.Exit
        is Build.Change, is Build.Emphasis, is Build.Playback, is Build.Sim -> SlotPhase.Move
        is Build.Enter -> SlotPhase.Enter
    }

    private fun phaseTiming(phases: Phases?, phase: SlotPhase): Timing? = when (phase) {
        SlotPhase.Exit -> phases?.exit
        SlotPhase.Move -> phases?.move
        SlotPhase.Enter -> phases?.enter
    }

    private fun resolveCurveDurationMs(
        curve: Curve,
        explicitDurationMs: Int?,
        fallbackDurationMs: Int,
    ): Int = when (curve) {
        is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
        else -> (explicitDurationMs ?: fallbackDurationMs).coerceAtLeast(0)
    }

    private fun resolveThemeMotion(document: DeckDocument, themeName: String?): ThemeMotionDefaults? =
        (themeName?.let { document.themes[it] } ?: document.themes.values.firstOrNull())?.motion

    private fun resolveThemeTypography(document: DeckDocument, themeName: String?): Map<String, TextStyleOverride> =
        (themeName?.let { document.themes[it] } ?: document.themes.values.firstOrNull())?.typography.orEmpty()

    private fun staggerDelayFor(nodeId: String, ranks: Map<String, Int>, stagger: Stagger?): Int = when {
        stagger == null -> 0
        nodeId in stagger.manual -> stagger.manual.getValue(nodeId)
        else -> StaggerShaping.delayMs(stagger, ranks[nodeId] ?: 0, (ranks.values.maxOrNull() ?: 0) + 1)
    }

    /** Whether [setObj] changes what a code card shows: the code, its language or the highlighted lines. */
    internal fun isCodeWarpChange(setObj: JsonObject): Boolean {
        val codeObj = setObj["code"] as? JsonObject ?: return false
        return "value" in codeObj || "language" in codeObj || "highlightLines" in codeObj
    }

    internal fun defaultTransitionCurve(type: TransitionType): Curve = when (type) {
        TransitionType.Push -> Curve.Preset("keynote.push")
        TransitionType.Slide -> Curve.Preset("keynote.slide")
        TransitionType.Reveal -> Curve.Preset("keynote.reveal")
        else -> Curve.EaseInOut
    }

    /**
     * The curve that Studio shows for a [build] without a curve: the one that its effect plays. The effect
     * keeps its own curve ([TrackPlan.effectCurveOverride] is `null`), so this value does not move anything.
     * With [playsOnSlots] it does: text and chart pieces take their curve from the slots of the plan.
     */
    internal fun defaultBuildEffectDisplayCurve(effectId: String, build: Build, playsOnSlots: Boolean = false): Curve = when (effectId) {
        // A content effect without a curve gets the plain progress.
        "appear", "trace", "sparkle", "shimmer", EmphasisPresetDeclarations.SHEEN, LoupeGlass.EMERGE, LoupeGlass.MELT -> Curve.Linear
        "fadeMove" -> if (build is Build.Exit) Curve.Preset("keynote.fadeMoveExit") else Curve.Preset("keynote.fadeMovePos")
        "moveIn" -> if (build is Build.Exit) Curve.Preset("keynote.moveOut") else Curve.Preset("keynote.moveIn")
        "zoom" -> when {
            build !is Build.Exit -> Curve.EaseOut
            !playsOnSlots && zoomExitGrowsAway(build) -> Curve.Preset("keynote.zoomBigExit")
            else -> Curve.EaseIn
        }
        "blur" -> Curve.EaseOut
        "pop" -> Curve.Preset("keynote.pop")
        else -> Curve.EaseInOut
    }

    /** Whether a zoom exit ends so large that the effect plays its own curve for that. The same limit as `LayerEffects.evaluateZoom`. */
    private fun zoomExitGrowsAway(build: Build.Exit): Boolean =
        ((build.args["toScale"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: 0f) > 1.5f

    private fun isTextMorphChange(node: NodeSpec, build: Build.Change, buildIndex: Int): Boolean {
        val textObj = build.set["text"] as? JsonObject ?: return false
        if ("value" in textObj || "size" in textObj || "color" in textObj || "weight" in textObj) return true
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).text ?: return false
        val after = JsonMergePatch.resolveNodeAfterBuild(node, buildIndex).text ?: return false
        return needsTextMorph(before, after)
    }
}
