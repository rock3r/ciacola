package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation

/**
 * Incremental analytical planner cache for Timeline Studio.
 *
 * Caches beat [SegmentPlan]s per slide and cross-slide transition [SegmentPlan]s per adjacent
 * non-skipped slide pair. Editing slide `N` re-plans ONLY slide `N` and its transitions
 * `N-1 -> N` and `N -> N+1`, then recomputes master-timeline offsets as an O(S) prefix sum.
 */
class DocumentTimelinePlannerCache {

    private sealed interface CachedBeatTrackTemplate {
        val trackId: String
        val blockId: String
        val rowLabel: String
        val rowName: String
        val rowKind: String?
        val category: TrackCategory
        val trackPlan: TrackPlan

        data class Specimen(
            override val trackId: String,
            override val blockId: String,
            override val rowLabel: String,
            override val rowName: String,
            override val rowKind: String?,
            override val trackPlan: TrackPlan,
            val specimenRef: String,
            val trackName: String,
            val blockLabel: String,
        ) : CachedBeatTrackTemplate {
            override val category: TrackCategory get() = TrackCategory.Build
        }

        data class SlideBuild(
            override val trackId: String,
            override val blockId: String,
            override val rowLabel: String,
            override val rowName: String,
            override val rowKind: String?,
            override val category: TrackCategory,
            override val trackPlan: TrackPlan,
            val nodeKind: NodeKind?,
            val buildIndex: Int,
            val buildId: String?,
            val blockLabel: String,
            val isTextMorph: Boolean,
            val isTextDelivery: Boolean,
            val isUnsequenced: Boolean,
            val typesWholeText: Boolean,
            val staggerCount: Int?,
            val leadAnchorMs: Int?,
            val startTrigger: TimelineStartTrigger,
            val autoReverse: Boolean,
        ) : CachedBeatTrackTemplate
    }

    private data class CachedBeatTemplate(
        val beatIndex: Int,
        val segmentMs: Int,
        val beatSpec: BeatSpec,
        val participatingNodeIds: List<String>,
        val tracks: List<CachedBeatTrackTemplate>,
    )

    private data class CachedTransitionTrackTemplate(
        val trackId: String,
        val blockId: String,
        val trackPlan: TrackPlan,
        val nodeKind: NodeKind?,
        val isTextMorph: Boolean,
        val category: TrackCategory,
        val fixedLabel: String?,
        val labelSuffix: String,
        val rowName: String,
        val rowKind: String,
        val sharedKey: String?,
        val staggerCount: Int?,
    )

    private data class CachedSlideEntry(
        val slide: SlideSpec,
        val theme: DeckThemeSpec?,
        val palette: SlidePaletteSpec?,
        val stage: StageSize,
        val fonts: List<DeckFontDeclaration>,
        val reducedMotion: Boolean,
        val specimens: DeckSpecimenRegistry,
        val effects: BuildEffectRegistry,
        val beatPlans: List<SegmentPlan>,
        val nodesById: Map<String, NodeSpec>,
        val loopDecls: List<CachedLoopDecl>,
        val beatTemplates: List<CachedBeatTemplate>,
        val totalBeatTrackCount: Int,
        val estimatedBytes: Long,
    )

    private data class CachedTransitionEntry(
        val fromSlide: SlideSpec,
        val toSlide: SlideSpec,
        val theme: DeckThemeSpec?,
        val stage: StageSize,
        val fonts: List<DeckFontDeclaration>,
        val reducedMotion: Boolean,
        val specimens: DeckSpecimenRegistry,
        val effects: BuildEffectRegistry,
        val plan: SegmentPlan,
        val effectiveSpec: TransitionSpec,
        val segmentMs: Int,
        val participatingNodeIds: List<String>,
        val tracks: List<CachedTransitionTrackTemplate>,
        val estimatedBytes: Long,
    )

    private val slideCache = LinkedHashMap<String, CachedSlideEntry>()
    private val transitionCache = LinkedHashMap<Pair<String, String>, CachedTransitionEntry>()

    val cachedSlideCount: Int get() = slideCache.size
    val cachedTransitionCount: Int get() = transitionCache.size

    fun clear() {
        slideCache.clear()
        transitionCache.clear()
    }

    /**
     * Builds (or incrementally updates) the analytical [DocumentTimelineSnapshot] for [document].
     */
    fun buildSnapshot(
        document: DeckDocument,
        themeName: String? = document.defaultTheme,
        reducedMotion: Boolean = false,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    ): DocumentTimelineSnapshot {
        return buildDrawnSnapshot(withReturnSlideElements(document), themeName, reducedMotion, specimens, effects)
    }

    private fun buildDrawnSnapshot(
        document: DeckDocument,
        themeName: String?,
        reducedMotion: Boolean,
        specimens: DeckSpecimenRegistry,
        effects: BuildEffectRegistry,
    ): DocumentTimelineSnapshot {
        val startNanos = System.nanoTime()
        val activeTheme = resolveActiveTheme(document, themeName)
        val activeSlides = ZoomNavigation.playedSlides(document)

        val replannedSlides = LinkedHashSet<String>()
        val replannedTransitions = LinkedHashSet<Pair<String, String>>()

        // 1. Re-plan ONLY slides whose inputs changed.
        val activeSlideIds = HashSet<String>(activeSlides.size * 2)
        val slideEntries = ArrayList<CachedSlideEntry>(activeSlides.size)
        for (slide in activeSlides) {
            activeSlideIds.add(slide.id)
            val palette = slide.palette?.let { document.palettes[it] }
            val existing = slideCache[slide.id]
            val hit = existing != null &&
                sameRefOrValue(existing.slide, slide) &&
                sameRefOrValue(existing.theme, activeTheme) &&
                sameRefOrValue(existing.palette, palette) &&
                existing.stage == document.stage &&
                sameRefOrValue(existing.fonts, document.fonts) &&
                existing.reducedMotion == reducedMotion &&
                existing.specimens === specimens &&
                existing.effects === effects

            val entry = if (hit) {
                existing!!
            } else {
                replannedSlides += slide.id
                val beatPlans = List(slide.beats.size) { beatIdx ->
                    SegmentPlanner.planSegment(
                        document = document,
                        slideId = slide.id,
                        beat = beatIdx,
                        reducedMotion = reducedMotion,
                        specimens = specimens,
                        effects = effects,
                        themeName = themeName,
                    )
                }
                val nodesById = flattenNodesById(slide.nodes)
                val loops = collectSlideLoops(slide, nodesById, specimens)
                val beatTemplates = buildBeatTemplates(slide, beatPlans, nodesById, specimens)
                val totalBeatTracks = beatTemplates.sumOf { it.tracks.size }
                var entryBytes = 256L + nodesById.size * 64L + loops.size * 128L + totalBeatTracks * 96L
                for (plan in beatPlans) {
                    entryBytes += estimateSegmentPlanBytes(plan)
                }
                CachedSlideEntry(
                    slide = slide,
                    theme = activeTheme,
                    palette = palette,
                    stage = document.stage,
                    fonts = document.fonts,
                    reducedMotion = reducedMotion,
                    specimens = specimens,
                    effects = effects,
                    beatPlans = beatPlans,
                    nodesById = nodesById,
                    loopDecls = loops,
                    beatTemplates = beatTemplates,
                    totalBeatTrackCount = totalBeatTracks,
                    estimatedBytes = entryBytes,
                ).also { slideCache[slide.id] = it }
            }
            slideEntries += entry
        }
        // Evict removed/skipped slides to keep memory bounded.
        if (slideCache.size > activeSlideIds.size) {
            slideCache.keys.retainAll(activeSlideIds)
        }

        // 2. Re-plan ONLY transitions whose adjacent slide inputs changed.
        val activeTransitionKeys = HashSet<Pair<String, String>>(activeSlides.size * 2)
        val transitionEntries = ArrayList<CachedTransitionEntry>((activeSlides.size - 1).coerceAtLeast(0))
        for (i in 0 until activeSlides.lastIndex) {
            val fromSlide = activeSlides[i]
            val toSlide = activeSlides[i + 1]
            val key = fromSlide.id to toSlide.id
            activeTransitionKeys.add(key)
            val existing = transitionCache[key]
            val hit = existing != null &&
                sameRefOrValue(existing.fromSlide, fromSlide) &&
                sameRefOrValue(existing.toSlide, toSlide) &&
                sameRefOrValue(existing.theme, activeTheme) &&
                existing.stage == document.stage &&
                sameRefOrValue(existing.fonts, document.fonts) &&
                existing.reducedMotion == reducedMotion &&
                existing.specimens === specimens &&
                existing.effects === effects

            val entry = if (hit) {
                existing!!
            } else {
                replannedTransitions += key
                val plan = SegmentPlanner.planTransition(
                    document = document,
                    fromSlideId = fromSlide.id,
                    toSlideId = toSlide.id,
                    reducedMotion = reducedMotion,
                    specimens = specimens,
                    effects = effects,
                    themeName = themeName,
                )
                val effectiveSpec = fromSlide.transition
                    ?: activeTheme?.motion?.transition
                    ?: TransitionSpec(type = TransitionType.Dissolve)
                val participatingNodes = plan.tracks
                    .filter { it.kind != TrackKind.TransitionSlide }
                    .map { it.nodeId }
                    .distinct()
                val trackTemplates = buildTransitionTemplates(
                    fromSlide = fromSlide,
                    toSlide = toSlide,
                    fromNodesById = slideEntries[i].nodesById,
                    toNodesById = slideEntries[i + 1].nodesById,
                    plan = plan,
                    effectiveSpec = effectiveSpec,
                    specimens = specimens,
                )
                val entryBytes = 192L + trackTemplates.size * 96L + estimateSegmentPlanBytes(plan)
                CachedTransitionEntry(
                    fromSlide = fromSlide,
                    toSlide = toSlide,
                    theme = activeTheme,
                    stage = document.stage,
                    fonts = document.fonts,
                    reducedMotion = reducedMotion,
                    specimens = specimens,
                    effects = effects,
                    plan = plan,
                    effectiveSpec = effectiveSpec,
                    segmentMs = plan.segmentMs.coerceAtLeast(0),
                    participatingNodeIds = participatingNodes,
                    tracks = trackTemplates,
                    estimatedBytes = entryBytes,
                ).also { transitionCache[key] = it }
            }
            transitionEntries += entry
        }
        if (transitionCache.size > activeTransitionKeys.size) {
            transitionCache.keys.retainAll(activeTransitionKeys)
        }

        // 3. Recompute master-timeline prefix sums and assemble track rows.
        var expectedTracks = 0
        var expectedBeats = 0
        for (entry in slideEntries) {
            expectedTracks += entry.totalBeatTrackCount + entry.loopDecls.size
            expectedBeats += entry.beatTemplates.size
        }
        for (entry in transitionEntries) {
            expectedTracks += entry.tracks.size
        }
        val slideBars = ArrayList<SlideSectionBar>(activeSlides.size)
        val eventBeats = ArrayList<EventBeatLine>(expectedBeats)
        val stateSpans = ArrayList<StateTimeSpan>(expectedBeats * 2 + transitionEntries.size)
        val trackRows = ArrayList<TimelineTrackRow>(expectedTracks)
        val beatHeaders = ArrayList<DocumentBeatHeaderInfo>(expectedBeats)
        val transitionHeaders = ArrayList<DocumentTransitionHeaderInfo>(transitionEntries.size)
        val trackRefsByTrackId = LinkedHashMap<String, DocumentTimelineTrackRef>(hashMapCapacity(expectedTracks))
        val slideBeatPlansOut = LinkedHashMap<String, List<SegmentPlan>>(hashMapCapacity(activeSlides.size))
        val transitionPlansOut = LinkedHashMap<Pair<String, String>, SegmentPlan>(hashMapCapacity(transitionEntries.size))

        var cursorMs = 0
        var globalStateIndex = 0
        var globalBeatIndex = 0
        val sharedLoopRowIndices = LinkedHashMap<String, Int>()
        val activeSharedLoopRunStartMs = HashMap<String, Int>()

        // Associate every loop clock key with ALL slides that declare/reference it, so the
        // `Slide` scope shows a loop only on slides that actually use it.
        val loopSceneIndices = LinkedHashMap<String, MutableSet<Int>>()
        for ((sceneIdx, entry) in slideEntries.withIndex()) {
            for (loop in entry.loopDecls) {
                loopSceneIndices.getOrPut(loop.loopId) { LinkedHashSet() } += sceneIdx
            }
        }

        for ((sceneIdx, entry) in slideEntries.withIndex()) {
            val slide = entry.slide
            val overlapInMs = if (sceneIdx > 0) {
                transitionEntries[sceneIdx - 1].segmentMs
            } else {
                0
            }
            val slideStartMs = (cursorMs - overlapInMs).coerceAtLeast(0)
            val trackSlideStartMs = cursorMs
            slideBeatPlansOut[slide.id] = entry.beatPlans

            val slideSharedLoopIds = entry.loopDecls.asSequence()
                .filter { !it.perNode }
                .map { it.loopId }
                .toHashSet()
            activeSharedLoopRunStartMs.keys.retainAll(slideSharedLoopIds)
            for (loopId in slideSharedLoopIds) {
                // -1 marks a run that starts on this slide; its start is resolved once beat times are known.
                activeSharedLoopRunStartMs.putIfAbsent(loopId, -1)
            }

            // Match Animatic.buildStates: scenes after Scene 0 start with a Frame.Start boundary state.
            val sceneStartStateIdx: Int? = if (sceneIdx > 0) globalStateIndex++ else null

            for (beatTemplate in entry.beatTemplates) {
                val beatIdx = beatTemplate.beatIndex
                val beatStartMs = cursorMs
                val segmentMs = beatTemplate.segmentMs

                beatHeaders += DocumentBeatHeaderInfo(
                    slideId = slide.id,
                    sceneIndex = sceneIdx,
                    beatIndex = beatIdx,
                    startMs = beatStartMs,
                    segmentMs = segmentMs,
                    beatSpec = beatTemplate.beatSpec,
                    participatingNodeIds = beatTemplate.participatingNodeIds,
                )

                // Emit segment animation span (if any) before resting click hold, aligned 1:1 with Animatic.buildStates:
                // - beatIdx == 0 && sceneIdx > 0: Frame.Start (sceneStartStateIdx) -> Value(0)
                // - beatIdx > 0: Value(beatIdx - 1) (globalStateIndex - 1) -> Value(beatIdx)
                if (segmentMs > 0) {
                    if (beatIdx == 0 && sceneStartStateIdx != null) {
                        stateSpans += StateTimeSpan(
                            stateIndex = sceneStartStateIdx,
                            sceneIndex = sceneIdx,
                            frameIndex = -1,
                            startMs = cursorMs,
                            durationMs = segmentMs,
                            isBoundary = true,
                            isHold = false,
                        )
                        cursorMs += segmentMs
                    } else if (beatIdx > 0) {
                        stateSpans += StateTimeSpan(
                            stateIndex = (globalStateIndex - 1).coerceAtLeast(0),
                            sceneIndex = sceneIdx,
                            frameIndex = beatIdx - 1,
                            startMs = cursorMs,
                            durationMs = segmentMs,
                            isBoundary = false,
                            isHold = false,
                        )
                        cursorMs += segmentMs
                    }
                }

                // Resting beat marker + hold on Frame.Value(beatIdx): a click, or the beat's auto-advance delay.
                val valueStateIndex = globalStateIndex++
                val holdStartMs = cursorMs
                // The deck's very last beat has nowhere to advance to, so it always rests like a click.
                val isDeckEnd = sceneIdx == slideEntries.lastIndex && beatIdx == slide.beats.lastIndex
                val holdMs = if (isDeckEnd) CLICK_HOLD_MS else beatHoldMs(beatTemplate.beatSpec)
                val effectiveBeatSegmentMs = if (beatIdx == 0 && sceneIdx > 0) {
                    overlapInMs + segmentMs
                } else {
                    segmentMs
                }
                eventBeats += EventBeatLine(
                    beatGlobalIndex = globalBeatIndex++,
                    stateIndex = valueStateIndex,
                    sceneIndex = sceneIdx,
                    frameIndex = beatIdx,
                    timeMs = holdStartMs,
                    segmentDurationMs = effectiveBeatSegmentMs,
                    isSlideBoundary = beatIdx == 0 && sceneIdx > 0,
                    isInjected = false,
                )
                stateSpans += StateTimeSpan(
                    stateIndex = valueStateIndex,
                    sceneIndex = sceneIdx,
                    frameIndex = beatIdx,
                    startMs = holdStartMs,
                    durationMs = holdMs,
                    isBoundary = false,
                    isHold = true,
                )
                cursorMs += holdMs

                // Emit track rows for every planned track in this beat using cached templates.
                for (tpl in beatTemplate.tracks) {
                    val trackPlan = tpl.trackPlan
                    val absStart = beatStartMs + trackPlan.startMs
                    val dur = trackPlan.durationMs
                    when (tpl) {
                        is CachedBeatTrackTemplate.Specimen -> {
                            val ref = DocumentTimelineTrackRef.SpecimenTrackBar(
                                trackId = tpl.trackId,
                                slideId = slide.id,
                                sceneIndex = sceneIdx,
                                beatIndex = beatIdx,
                                nodeId = trackPlan.nodeId,
                                specimenRef = tpl.specimenRef,
                                trackName = tpl.trackName,
                                segmentStartMs = beatStartMs,
                                trackPlan = trackPlan,
                            )
                            val block = TimelineBlockBar(
                                id = tpl.blockId,
                                trackId = tpl.trackId,
                                label = tpl.blockLabel,
                                category = TrackCategory.Build,
                                sceneIndex = sceneIdx,
                                triggerBeatInScene = beatIdx,
                                startMs = absStart,
                                durationMs = dur,
                                delayMs = trackPlan.startMs,
                            )
                            trackRows += TimelineTrackRow(
                                trackId = tpl.trackId,
                                label = tpl.rowLabel,
                                category = TrackCategory.Build,
                                sceneIndex = sceneIdx,
                                blocks = listOf(block),
                                name = tpl.rowName,
                                kind = tpl.rowKind,
                            )
                            trackRefsByTrackId[tpl.trackId] = ref
                        }
                        is CachedBeatTrackTemplate.SlideBuild -> {
                            val ref = DocumentTimelineTrackRef.SlideBuildTrack(
                                trackId = tpl.trackId,
                                slideId = slide.id,
                                sceneIndex = sceneIdx,
                                beatIndex = beatIdx,
                                nodeId = trackPlan.nodeId,
                                nodeKind = tpl.nodeKind,
                                buildIndex = tpl.buildIndex,
                                buildId = tpl.buildId,
                                segmentStartMs = beatStartMs,
                                trackPlan = trackPlan,
                                isTextMorph = tpl.isTextMorph,
                                isTextDelivery = tpl.isTextDelivery,
                                isUnsequenced = tpl.isUnsequenced,
                                typesWholeText = tpl.typesWholeText,
                            )
                            val block = TimelineBlockBar(
                                id = tpl.blockId,
                                trackId = tpl.trackId,
                                label = tpl.blockLabel,
                                category = tpl.category,
                                sceneIndex = sceneIdx,
                                triggerBeatInScene = beatIdx,
                                startMs = absStart,
                                durationMs = dur,
                                delayMs = trackPlan.startMs,
                                staggerCount = tpl.staggerCount,
                                leadAnchorMs = tpl.leadAnchorMs?.let { beatStartMs + it },
                                startTrigger = tpl.startTrigger,
                                isChained = trackPlan.isSequenced,
                                autoReverse = tpl.autoReverse,
                            )
                            trackRows += TimelineTrackRow(
                                trackId = tpl.trackId,
                                label = tpl.rowLabel,
                                category = tpl.category,
                                sceneIndex = sceneIdx,
                                blocks = listOf(block),
                                name = tpl.rowName,
                                kind = tpl.rowKind,
                            )
                            trackRefsByTrackId[tpl.trackId] = ref
                        }
                    }
                }
            }

            val slideOverlapOutMs = if (sceneIdx < transitionEntries.size) {
                transitionEntries[sceneIdx].segmentMs
            } else {
                0
            }
            val nextSlideSharedLoopIds = if (sceneIdx < slideEntries.lastIndex) {
                slideEntries[sceneIdx + 1].loopDecls.asSequence()
                    .filter { !it.perNode }
                    .map { it.loopId }
                    .toHashSet()
            } else {
                emptySet()
            }
            var loopHoldDeficitMs = 0
            val slideBeatStartsMs = beatHeaders.filter { it.sceneIndex == sceneIdx }.map { it.startMs }
            for (loop in entry.loopDecls) {
                if (!loop.perNode && activeSharedLoopRunStartMs[loop.loopId] == -1) {
                    activeSharedLoopRunStartMs[loop.loopId] =
                        document.loopRunStartMs(loop.loopId, slideStartMs, trackSlideStartMs, slideBeatStartsMs)
                }
            }
            for (loop in entry.loopDecls) {
                // Shared loops exempt intermediate slides (S_first .. S_last - 1) and expand only S_last.
                if (!loop.perNode && loop.loopId in nextSlideSharedLoopIds) continue
                val effectivePeriodMs = (document.loopPeriodsMs[loop.loopId] ?: loop.defaultPeriodMs)
                    .coerceAtLeast(1L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                // A shared loop keeps the resolved start (anchor + delay) of the slide where its run began.
                val runStartMs = activeSharedLoopRunStartMs[loop.loopId]?.takeIf { !loop.perNode }
                    ?: document.loopRunStartMs(loop.loopId, slideStartMs, trackSlideStartMs, slideBeatStartsMs)
                // Hold until the loop's start (which may lie past the current end) plus one full period.
                val deficitMs = (runStartMs + effectivePeriodMs - (cursorMs + slideOverlapOutMs)).coerceAtLeast(0)
                if (deficitMs > loopHoldDeficitMs) {
                    loopHoldDeficitMs = deficitMs
                }
            }
            // A last beat with `autoAdvanceMs` leaves the slide after that delay whatever its loops
            // are doing, so only a click hold stretches to show a full loop period.
            val leavesByItself = sceneIdx < transitionEntries.size && slide.beats.lastOrNull()?.autoAdvanceMs != null
            if (loopHoldDeficitMs > 0 && !leavesByItself) {
                val lastHoldIdx = stateSpans.indexOfLast { it.sceneIndex == sceneIdx && it.isHold }
                if (lastHoldIdx >= 0) {
                    val lastHold = stateSpans[lastHoldIdx]
                    stateSpans[lastHoldIdx] = lastHold.copy(durationMs = lastHold.durationMs + loopHoldDeficitMs)
                    cursorMs += loopHoldDeficitMs
                }
            }
            val holdEndMs = cursorMs

            // Emit specimen loop tracks spanning this slide + its incoming/outgoing transitions
            // (loops continue playing through transitions and merge seamlessly when shared across adjacent slides).
            appendSlideLoopTracks(
                document = document,
                slide = slide,
                sceneIdx = sceneIdx,
                loopDecls = entry.loopDecls,
                loopStartMs = slideStartMs,
                transitionEndMs = trackSlideStartMs,
                beatStartsMs = slideBeatStartsMs,
                loopEndMs = holdEndMs + slideOverlapOutMs,
                loopSceneIndices = loopSceneIndices,
                sharedLoopRowIndices = sharedLoopRowIndices,
                trackRows = trackRows,
                trackRefsByTrackId = trackRefsByTrackId,
            )

            // Cross-slide transition to next active slide (Animatic Frame.End -> next Frame.Start).
            var overlapOutMs = 0
            if (sceneIdx < transitionEntries.size) {
                val endStateIndex = globalStateIndex++
                val transEntry = transitionEntries[sceneIdx]
                val nextSlide = transEntry.toSlide
                val transPlan = transEntry.plan
                val transKey = slide.id to nextSlide.id
                transitionPlansOut[transKey] = transPlan

                val transStartMs = cursorMs
                val transDurationMs = transEntry.segmentMs
                overlapOutMs = transDurationMs

                transitionHeaders += DocumentTransitionHeaderInfo(
                    fromSlideId = slide.id,
                    toSlideId = nextSlide.id,
                    fromSceneIndex = sceneIdx,
                    toSceneIndex = sceneIdx + 1,
                    startMs = transStartMs,
                    segmentMs = transDurationMs,
                    transitionSpec = transEntry.effectiveSpec,
                    participatingNodeIds = transEntry.participatingNodeIds,
                )

                if (transDurationMs > 0) {
                    stateSpans += StateTimeSpan(
                        stateIndex = endStateIndex,
                        sceneIndex = sceneIdx,
                        frameIndex = slide.beats.size,
                        startMs = transStartMs,
                        durationMs = transDurationMs,
                        isBoundary = true,
                        isHold = false,
                    )
                    cursorMs += transDurationMs
                }

                val triggerBeat = slide.beats.lastIndex.coerceAtLeast(0)
                for (tpl in transEntry.tracks) {
                    val trackPlan = tpl.trackPlan
                    val ref = DocumentTimelineTrackRef.TransitionTrackBar(
                        trackId = tpl.trackId,
                        fromSlideId = slide.id,
                        toSlideId = nextSlide.id,
                        fromSceneIndex = sceneIdx,
                        toSceneIndex = sceneIdx + 1,
                        nodeId = trackPlan.nodeId,
                        nodeKind = tpl.nodeKind,
                        segmentStartMs = transStartMs,
                        trackPlan = trackPlan,
                        isTextMorph = tpl.isTextMorph,
                    )
                    val transLabel = tpl.fixedLabel ?: "→ Slide ${sceneIdx + 2} · ${tpl.labelSuffix}"
                    val block = TimelineBlockBar(
                        id = tpl.blockId,
                        trackId = tpl.trackId,
                        label = transLabel,
                        category = tpl.category,
                        sceneIndex = sceneIdx,
                        endSceneIndex = sceneIdx + 1,
                        triggerBeatInScene = triggerBeat,
                        startMs = transStartMs + trackPlan.startMs,
                        durationMs = trackPlan.durationMs,
                        delayMs = trackPlan.startMs,
                        sharedKey = tpl.sharedKey,
                        staggerCount = tpl.staggerCount,
                    )
                    trackRows += TimelineTrackRow(
                        trackId = tpl.trackId,
                        label = transLabel,
                        category = tpl.category,
                        sceneIndex = sceneIdx,
                        blocks = listOf(block),
                        name = tpl.rowName,
                        kind = tpl.rowKind,
                    )
                    trackRefsByTrackId[tpl.trackId] = ref
                }
            }

            slideBars += SlideSectionBar(
                sceneIndex = sceneIdx,
                label = TimelineDisplayNames.slideTitle(slide, sceneIdx, specimens),
                startMs = slideStartMs,
                endMs = cursorMs,
                overlapInMs = overlapInMs,
                overlapOutMs = overlapOutMs,
                beatCount = slide.beats.size,
            )
        }

        val elapsedNanos = System.nanoTime() - startNanos
        val estimatedBytes = estimateCacheMemoryBytes()

        return DocumentTimelineSnapshot(
            snapshot = DeckTimelineSnapshot(
                totalDurationMs = cursorMs.coerceAtLeast(CLICK_HOLD_MS),
                slides = slideBars,
                eventBeats = eventBeats,
                tracks = trackRows,
                stateSpans = stateSpans,
            ),
            beatHeaders = beatHeaders,
            transitionHeaders = transitionHeaders,
            trackRefsByTrackId = trackRefsByTrackId,
            blockRefsByBlockId = BlockRefMapView(trackRefsByTrackId),
            slideBeatPlans = slideBeatPlansOut,
            transitionPlans = transitionPlansOut,
            diagnostics = DocumentTimelinePlanDiagnostics(
                replannedSlideIds = replannedSlides,
                replannedTransitions = replannedTransitions,
                cachedSlideCount = slideCache.size,
                cachedTransitionCount = transitionCache.size,
                planDurationNanos = elapsedNanos,
                estimatedCacheMemoryBytes = estimatedBytes,
            ),
        )
    }

    /**
     * Conservative upper-bound estimate of retained JVM heap memory held by the planner cache
     * (objects + track plans + piece slots + maps) for cache budget telemetry (`<= 50 MB`).
     */
    fun estimateCacheMemoryBytes(): Long {
        var bytes = 256L
        for (entry in slideCache.values) {
            bytes += entry.estimatedBytes
        }
        for (entry in transitionCache.values) {
            bytes += entry.estimatedBytes
        }
        return bytes
    }

    private fun buildBeatTemplates(
        slide: SlideSpec,
        beatPlans: List<SegmentPlan>,
        nodesById: Map<String, NodeSpec>,
        specimens: DeckSpecimenRegistry,
    ): List<CachedBeatTemplate> = List(slide.beats.size) { beatIdx ->
        val beatPlan = beatPlans.getOrElse(beatIdx) { SegmentPlan.Empty }
        val participatingNodeIds = beatPlan.tracks
            .filter { it.kind != TrackKind.SpecimenTrack }
            .map { it.nodeId }
            .distinct()
        val trackTemplates = ArrayList<CachedBeatTrackTemplate>(beatPlan.tracks.size)
        for ((tIdx, trackPlan) in beatPlan.tracks.withIndex()) {
            val node = nodesById[trackPlan.nodeId]
            if (trackPlan.kind == TrackKind.SpecimenTrack) {
                val trackName = trackPlan.buildId ?: "track$tIdx"
                val trackId = "doc:${slide.id}:b$beatIdx:specimen:${trackPlan.nodeId}:$trackName"
                trackTemplates += CachedBeatTrackTemplate.Specimen(
                    trackId = trackId,
                    blockId = "$trackId#0",
                    rowLabel = TimelineDisplayNames.specimenTrackLabel(beatIdx, node, trackPlan.nodeId, trackName, specimens),
                    rowName = TimelineDisplayNames.nodeName(node, trackPlan.nodeId, specimens),
                    rowKind = TimelineDisplayNames.humanizeId(trackName),
                    trackPlan = trackPlan,
                    specimenRef = node?.specimen?.ref.orEmpty(),
                    trackName = trackName,
                    blockLabel = TimelineDisplayNames.humanizeId(trackName),
                )
            } else {
                val buildIndex = trackPlan.buildIndex ?: 0
                val build = node?.builds?.getOrNull(buildIndex)
                val isTextMorph = node?.text != null && build is Build.Change && trackPlan.pieces != null
                val isTextDelivery = node?.text != null && build !is Build.Change && trackPlan.pieces != null
                val isUnsequenced = !trackPlan.isSequenced
                val category = classifyTrackCategory(trackPlan, node, isTextMorph, isTextDelivery)
                val trackId = "doc:${slide.id}:b$beatIdx:${trackPlan.nodeId}:$buildIndex"
                trackTemplates += CachedBeatTrackTemplate.SlideBuild(
                    trackId = trackId,
                    blockId = "$trackId#0",
                    rowLabel = TimelineDisplayNames.buildTrackLabel(beatIdx, node, trackPlan.nodeId, specimens),
                    rowName = TimelineDisplayNames.nodeName(node, trackPlan.nodeId, specimens),
                    rowKind = TimelineDisplayNames.buildTypeName(build, trackPlan.kind),
                    category = category,
                    trackPlan = trackPlan,
                    nodeKind = node?.kind,
                    buildIndex = buildIndex,
                    buildId = trackPlan.buildId,
                    blockLabel = formatBuildLabel(trackPlan, build),
                    isTextMorph = isTextMorph,
                    isTextDelivery = isTextDelivery,
                    isUnsequenced = isUnsequenced,
                    typesWholeText = TimelineGroupBarEdit.typesWholeText(node, buildIndex, trackPlan),
                    staggerCount = trackPlan.pieces?.slots?.count { it.address != dev.sebastiano.ciacola.document.Slot.SIZE_ADDRESS },
                    leadAnchorMs = timelineLeadAnchorMs(trackPlan),
                    startTrigger = timelineStartTrigger(trackPlan, beatIdx),
                    autoReverse = (build as? Build.Emphasis)?.autoReverse == true,
                )
            }
        }
        CachedBeatTemplate(
            beatIndex = beatIdx,
            segmentMs = beatPlan.segmentMs.coerceAtLeast(0),
            beatSpec = slide.beats[beatIdx],
            participatingNodeIds = participatingNodeIds,
            tracks = trackTemplates,
        )
    }

    private fun buildTransitionTemplates(
        fromSlide: SlideSpec,
        toSlide: SlideSpec,
        fromNodesById: Map<String, NodeSpec>,
        toNodesById: Map<String, NodeSpec>,
        plan: SegmentPlan,
        effectiveSpec: TransitionSpec,
        specimens: DeckSpecimenRegistry,
    ): List<CachedTransitionTrackTemplate> {
        val fixedTargetTitle = DeckDisplayNames.slideName(toSlide, specimens)
        val templates = ArrayList<CachedTransitionTrackTemplate>(plan.tracks.size)
        for ((tIdx, trackPlan) in plan.tracks.withIndex()) {
            val node = toNodesById[trackPlan.nodeId] ?: fromNodesById[trackPlan.nodeId]
            val isTextMorph = trackPlan.kind == TrackKind.TransitionMove && trackPlan.pieces != null
            val category = when {
                isTextMorph -> TrackCategory.MagicText
                trackPlan.kind == TrackKind.TransitionMove -> TrackCategory.SharedElement
                else -> TrackCategory.Build
            }
            val trackId = "doc:trans:${fromSlide.id}->${toSlide.id}:${trackPlan.nodeId}:$tIdx"
            val isSlideTransition = trackPlan.nodeId.startsWith("@transition") || trackPlan.kind == TrackKind.TransitionSlide
            val labelSuffix = if (isSlideTransition) {
                TimelineDisplayNames.transitionTypeName(effectiveSpec.type)
            } else {
                val phase = when (trackPlan.kind) {
                    TrackKind.TransitionMove -> if (hasOwnMoveTiming(effectiveSpec, trackPlan.nodeId)) "Own move" else "Move"
                    TrackKind.TransitionExit -> "Exit"
                    TrackKind.TransitionEnter -> "Enter"
                    else -> TimelineDisplayNames.humanizeId(trackPlan.kind.name)
                }
                "$phase · ${TimelineDisplayNames.nodeName(node, trackPlan.nodeId, specimens)}"
            }
            templates += CachedTransitionTrackTemplate(
                trackId = trackId,
                blockId = "$trackId#0",
                trackPlan = trackPlan,
                nodeKind = node?.kind,
                isTextMorph = isTextMorph,
                category = category,
                fixedLabel = fixedTargetTitle?.let { "→ $it · $labelSuffix" },
                labelSuffix = labelSuffix,
                rowName = if (isSlideTransition) "Slide transition" else TimelineDisplayNames.nodeName(node, trackPlan.nodeId, specimens),
                rowKind = TimelineDisplayNames.transitionTrackTypeName(trackPlan.kind, effectiveSpec.type, isSlideTransition),
                sharedKey = if (trackPlan.kind == TrackKind.TransitionMove) trackPlan.nodeId else null,
                staggerCount = trackPlan.pieces?.slots?.count { it.address != dev.sebastiano.ciacola.document.Slot.SIZE_ADDRESS },
            )
        }
        return templates
    }

    private fun hashMapCapacity(expectedSize: Int): Int = ((expectedSize / 0.75f).toInt() + 1).coerceAtLeast(16)

    /**
     * Zero-allocation view mapping each single-block track's `"<trackId>#0"` block id to its
     * [DocumentTimelineTrackRef] in [byTrackId], avoiding duplicating a 900+ entry hash map on
     * every snapshot rebuild.
     */
    private class BlockRefMapView(
        private val byTrackId: Map<String, DocumentTimelineTrackRef>,
    ) : AbstractMap<String, DocumentTimelineTrackRef>() {
        override val size: Int get() = byTrackId.size

        override fun containsKey(key: String): Boolean = get(key) != null

        override fun get(key: String): DocumentTimelineTrackRef? {
            val hash = key.lastIndexOf('#')
            if (hash <= 0 || hash == key.lastIndex) return null
            for (i in hash + 1 until key.length) {
                if (key[i] !in '0'..'9') return null
            }
            return byTrackId[key.substring(0, hash)]
        }

        override val entries: Set<Map.Entry<String, DocumentTimelineTrackRef>>
            get() = byTrackId.entries.mapTo(LinkedHashSet(byTrackId.size * 2)) { (trackId, ref) ->
                java.util.AbstractMap.SimpleImmutableEntry("$trackId#0", ref)
            }
    }

    private fun estimateSegmentPlanBytes(plan: SegmentPlan): Long {
        var bytes = 64L
        for (track in plan.tracks) {
            bytes += 128L + track.nodeId.length * 2L + (track.buildId?.length ?: 0) * 2L
            val slots = track.pieces?.slots
            if (slots != null) {
                bytes += 48L + slots.size * 96L
            }
            if (track.warpSchedule != null) {
                bytes += 256L
            }
        }
        return bytes
    }

    private fun resolveActiveTheme(document: DeckDocument, themeName: String?): DeckThemeSpec? =
        themeName?.let { document.themes[it] } ?: document.themes.values.firstOrNull()

    private fun <T> sameRefOrValue(a: T, b: T): Boolean = (a === b) || (a == b)

    private fun flattenNodesById(roots: List<NodeSpec>): Map<String, NodeSpec> {
        val out = LinkedHashMap<String, NodeSpec>()
        fun visit(nodes: List<NodeSpec>) {
            for (n in nodes) {
                out[n.id] = n
                if (n.children.isNotEmpty()) visit(n.children)
            }
        }
        visit(roots)
        return out
    }

    private fun classifyTrackCategory(
        plan: TrackPlan,
        node: NodeSpec?,
        isTextMorph: Boolean,
        isTextDelivery: Boolean,
    ): TrackCategory = when {
        plan.warpSchedule != null -> TrackCategory.WarpCode
        isTextMorph || isTextDelivery -> TrackCategory.MagicText
        node?.connector != null -> TrackCategory.LineDraw
        plan.kind == TrackKind.TransitionMove -> TrackCategory.SharedElement
        else -> TrackCategory.Build
    }

    private fun formatBuildLabel(plan: TrackPlan, build: Build?): String = when (build) {
        is Build.Change -> if (plan.pieces != null) "Text morph" else if (plan.warpSchedule != null) "Code warp" else "Change"
        else -> TimelineDisplayNames.buildKindLabel(build, plan.kind)
    }
}
