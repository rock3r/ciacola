package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

@Immutable
enum class InsertElementKind {
    Text,
    Shape,
    Image,
}

@Immutable
data class NodeReferenceReport(
    val nodeId: String,
    val connectorIds: List<String>,
    val loupeIds: List<String>,
    val afterBuildOwners: List<String>,
) {
    val isEmpty: Boolean
        get() = connectorIds.isEmpty() && loupeIds.isEmpty() && afterBuildOwners.isEmpty()
}

/**
 * Pure document structure and provenance editing helpers.
 */
object DeckStructureEdits {

    /**
     * Inserts an empty beat at [atBeat] in slide [slideId]:
     * every build, specimen track and loop start with `beat >= atBeat` shifts by `+1`.
     * A track that plays on the step that its specimen declares gets that step written in the deck when it
     * shifts. [specimens] has no default, because without it such a track would stay behind.
     */
    fun insertBeat(document: DeckDocument, slideId: String, atBeat: Int, specimens: DeckSpecimenRegistry): DeckDocument =
        updateSlide(shiftLoopStarts(document, slideId, fromBeat = atBeat, by = 1), slideId) { slide ->
            val clamped = atBeat.coerceIn(0, slide.beats.size)
            val newBeats = slide.beats.toMutableList().apply { add(clamped, BeatSpec()) }
            val newNodes = nodesWithTrackSteps(slide, clamped, specimens).map { shiftNodeBeatsOnInsert(it, clamped) }
            slide.copy(beats = newBeats, nodes = newNodes)
        }

    /**
     * Deletes beat [beatIndex] (`>= 1`) in slide [slideId]:
     * - Builds on [beatIndex] move to `beatIndex - 1`, preserving order after existing builds on `beatIndex - 1`.
     * - When both beats change the code of an element, the merged beat has one change, with the later code
     *   ([MergedCodeChanges]).
     * - Higher beats (`> beatIndex`) shift down by 1, and so do loop starts on [beatIndex] or later.
     * - Deleted beat's notes are appended to beat `beatIndex - 1`.
     * - A deleted beat that animates something hands over its `autoAdvanceMs` (or its wait for a click),
     *   because the merged beat ends where the deleted one did. An empty beat just goes.
     * - Its manual delays go along with the elements that did not animate on `beatIndex - 1` yet.
     * - Its `phases` and `stagger` go along when nothing plays on `beatIndex - 1`. Otherwise that beat keeps
     *   its own, and the elements that move keep their stagger offsets as manual delays ([MergedStepTiming]).
     * - A specimen track moves like a build, also one that plays on the step that its specimen declares: see
     *   [insertBeat] for [specimens].
     */
    fun deleteBeat(document: DeckDocument, slideId: String, beatIndex: Int, specimens: DeckSpecimenRegistry): DeckDocument =
        updateSlide(shiftLoopStarts(document, slideId, fromBeat = beatIndex, by = -1), slideId) { slide ->
            require(beatIndex in 1..slide.beats.lastIndex) {
                "Cannot delete beat $beatIndex on slide '$slideId' (valid range 1..${slide.beats.lastIndex})."
            }
            val prevBeat = slide.beats[beatIndex - 1]
            val deletedBeat = slide.beats[beatIndex]
            val mergedNotes = when {
                prevBeat.notes.isNullOrBlank() -> deletedBeat.notes
                deletedBeat.notes.isNullOrBlank() -> prevBeat.notes
                else -> "${prevBeat.notes}\n${deletedBeat.notes}"
            }
            val entries = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
            // The tracks of a specimen that is not on the slide on that step do not play.
            fun animates(entry: SegmentStaggerOrdering.FlatNodeEntry, beat: Int) =
                SegmentPlanner.hasBuildOn(entry.node, beat, slide.beats.lastIndex) ||
                    entry.node.specimen?.trackSteps(specimens).orEmpty().containsValue(beat) && isSpecimenPresentAtBeat(entry, beat)
            val movedIds = entries.filter { animates(it, beatIndex) && !animates(it, beatIndex - 1) }.mapTo(HashSet()) { it.node.id }
            val mergedBeat = MergedStepTiming.of(document, slide, beatIndex, movedIds).copy(
                notes = mergedNotes,
                autoAdvanceMs = (if (entries.any { animates(it, beatIndex) }) deletedBeat else prevBeat).autoAdvanceMs,
            )
            val newBeats = slide.beats.toMutableList().apply {
                set(beatIndex - 1, mergedBeat)
                removeAt(beatIndex)
            }
            val pinning = computeBeatMergePinning(
                nodes = slide.nodes,
                targetBeat = beatIndex - 1,
            ) { _, build -> build.beat == beatIndex }
            val newNodes = nodesWithTrackSteps(slide, beatIndex, specimens).map { shiftNodeBeatsOnDelete(it, beatIndex, pinning) }
            slide.copy(beats = newBeats, nodes = newNodes)
        }.let { MergedCodeChanges.fold(it, slideId, beatIndex - 1) }

    /**
     * Deletes build [buildIndex] from node [nodeId] on slide [slideId]:
     * a build on the same beat whose `after` pointed at the deleted build now waits for what the deleted
     * one waited for ([BuildWaits]). So does the node's next build there when it has no `after` of its own,
     * because it no longer starts after the deleted one. A manual delay of the node goes from each beat
     * where it moved the deleted build. One that did not count goes too when its build no longer waits
     * ([ManualStarts]).
     * Later builds keep the place where they end, so their motion paths follow ([MotionPathEnds]).
     */
    fun deleteBuild(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
    ): DeckDocument = updateSlide(document, slideId) { slide ->
        val targetNode = findNode(slide.nodes, nodeId)
            ?: error("Node '$nodeId' not found on slide '$slideId'.")
        require(buildIndex in targetNode.builds.indices) {
            "Build index $buildIndex out of bounds for node '$nodeId'."
        }
        val deleted = targetNode.builds[buildIndex]
        val beat = deleted.beat
        val place = BuildWaits.Place(nodeId, buildIndex)
        val waits = BuildWaits(document, slideId)
        val deletedExactRef = deleted.id?.let { "$nodeId#$it" }
        val laterIndex = targetNode.builds.withIndex().firstOrNull { (idx, b) -> idx > buildIndex && b.playsOn(beat) }?.index
        val isOnlyOneOnBeat = targetNode.builds.withIndex().none { (idx, b) ->
            idx != buildIndex && b.beat == beat && b !is Build.Playback && b !is Build.Sim
        }

        // A build that now waits for an anonymous predecessor needs an id for it when a later build of the
        // node follows on the beat: the node's name alone would mean that later one.
        var assignedPredecessor: Pair<Int, String>? = null
        fun refTo(wait: BuildWaits.Wait, oldAfter: String?): String {
            wait.after?.let { return it }
            val index = wait.place.index
            val id = targetNode.builds[index].id
            if (laterIndex == null && (id == null || oldAfter == nodeId)) return nodeId
            if (id != null) return "$nodeId#$id"
            val (_, assignedId) = assignedPredecessor ?: run {
                val usedIds = targetNode.builds.mapNotNull { it.id }.toSet()
                (index to generateSequence(1) { it + 1 }.map { "b$it" }.first { it !in usedIds }).also { assignedPredecessor = it }
            }
            return "$nodeId#$assignedId"
        }

        /** The `after` of [build], which is at [at], once the deleted build is gone. */
        fun rewired(at: BuildWaits.Place, build: Build): String? {
            val after = build.after
            val target = if (build.beat == beat) waits.target(at) else null
            fun takenOver() = waits.remaining(at.nodeId, place) { it == place }?.let { refTo(it, after) }
            return when {
                build.beat != beat -> after
                target == place -> takenOver()
                // The node's next build started after the deleted one by list order.
                target == null && deleted.playsOn(beat) && at.nodeId == nodeId && at.index == laterIndex -> takenOver() ?: after
                // It named the deleted build but did not wait for it, so there is nothing to take over.
                target == null && after != null && (after == deletedExactRef || (after == nodeId && isOnlyOneOnBeat)) -> null
                else -> after
            }
        }

        val aftersByNode = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).associate { (n) ->
            n.id to n.builds.mapIndexed { idx, b -> rewired(BuildWaits.Place(n.id, idx), b) }
        }
        val rewiringNodes = slide.nodes.map { node ->
            rewriteNodeTree(node) { n ->
                val afters = aftersByNode.getValue(n.id)
                val builds = n.builds.mapIndexed { idx, b ->
                    val linked = if (b.after == afters[idx]) b else b.withAfter(afters[idx])
                    assignedPredecessor?.takeIf { n.id == nodeId && it.first == idx }?.let { linked.withId(it.second) } ?: linked
                }
                if (n.id != nodeId) {
                    n.copy(builds = builds)
                } else {
                    val edited = n.copy(builds = builds.filterIndexed { idx, _ -> idx != buildIndex })
                    MotionPathEnds.follow(n, edited) { if (it >= buildIndex) it + 1 else it }
                }
            }
        }
        slide.copy(nodes = rewiringNodes)
    }.let { deleted ->
        ManualStarts.followBuilds(document, deleted, slideId, nodeId) { if (it >= buildIndex) it + 1 else it }
    }

    /**
     * Adds [build] to node [nodeId] on slide [slideId] (inserting at [insertIndex] when provided,
     * otherwise immediately after the last existing build with `beat <= build.beat`).
     * What waited for the node's old last build on the beat still does ([EditedBuildLinks]).
     */
    fun addBuild(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        build: Build,
        insertIndex: Int? = null,
    ): DeckDocument = addBuildWithIndex(document, slideId, nodeId, build, insertIndex).first

    /**
     * Variant of [addBuild] that also returns the inserted build index in `node.builds`.
     */
    fun addBuildWithIndex(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        build: Build,
        insertIndex: Int? = null,
    ): Pair<DeckDocument, Int> {
        var insertedAt = 0
        val updated = updateSlide(document, slideId) { slide ->
            require(build.beat in slide.beats.indices) {
                "Build beat ${build.beat} out of bounds for slide '$slideId' (beats 0..${slide.beats.lastIndex})."
            }
            val targetNode = findNode(slide.nodes, nodeId)
                ?: error("Node '$nodeId' not found on slide '$slideId'.")
            val usedIds = targetNode.builds.mapNotNullTo(HashSet()) { it.id }
            val normalizedBuild = if (build.id != null && build.id in usedIds) {
                build.withId(null)
            } else {
                build
            }
            val newNodes = slide.nodes.map { root ->
                rewriteNodeTree(root) { n ->
                    if (n.id != nodeId) return@rewriteNodeTree n
                    val idx = insertIndex?.coerceIn(0, n.builds.size)
                        ?: (n.builds.indexOfLast { it.beat <= normalizedBuild.beat } + 1)
                    insertedAt = idx
                    val nextBuilds = n.builds.toMutableList().apply { add(idx, normalizedBuild) }
                    n.copy(builds = nextBuilds)
                }
            }
            slide.copy(nodes = newNodes)
        }
        return withLinksAfterInsert(document, updated, slideId, nodeId, insertedAt) to insertedAt
    }

    /** [after], which is [before] with a new build of [nodeId] at [insertedAt], with the waits and hand-set starts kept. */
    private fun withLinksAfterInsert(before: DeckDocument, after: DeckDocument, slideId: String, nodeId: String, insertedAt: Int): DeckDocument =
        EditedBuildLinks.follow(before, after, slideId, nodeId) { index ->
            when {
                index == insertedAt -> null
                index > insertedAt -> index - 1
                else -> index
            }
        }

    /**
     * Moves build [fromIndex] to [toIndex] on node [nodeId] in slide [slideId]. Both are on the same beat.
     * A build of the node that would wait for itself in the new order loses its `after`. When another build
     * now plays first on the beat and waits for nothing, it takes over the `after` of the old first one, so
     * the node keeps its place in the beat.
     * Each build keeps the place where it ends, so its motion path follows ([MotionPathEnds]).
     * A manual delay of the node goes from each beat where another build now plays first ([ManualStarts]).
     */
    fun moveBuild(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        fromIndex: Int,
        toIndex: Int,
    ): DeckDocument {
        var newOrder = emptyList<Int>()
        val moved = updateSlide(document, slideId) { slide ->
            val targetNode = findNode(slide.nodes, nodeId)
                ?: error("Node '$nodeId' not found on slide '$slideId'.")
            require(fromIndex in targetNode.builds.indices) {
                "Build index $fromIndex out of bounds for node '$nodeId'."
            }
            require(toIndex in targetNode.builds.indices) {
                "Target build index $toIndex out of bounds for node '$nodeId'."
            }
            require(targetNode.builds[toIndex].beat == targetNode.builds[fromIndex].beat) {
                "Cannot move build across beats ($fromIndex -> $toIndex)."
            }
            if (fromIndex == toIndex) return@updateSlide slide

            val originalIndices = targetNode.builds.indices.toMutableList()
            originalIndices.add(toIndex, originalIndices.removeAt(fromIndex))
            newOrder = originalIndices
            val reordered = originalIndices.map { targetNode.builds[it] }

            // Clear any same-node `after` pointing to self or a later build on the same node/beat.
            val idToIndex = HashMap<String, Int>()
            for ((idx, b) in reordered.withIndex()) {
                b.id?.let { idToIndex[it] = idx }
            }
            val sanitizedSelf = reordered.mapIndexed { idx, b ->
                val after = b.after ?: return@mapIndexed b
                if (after == nodeId) return@mapIndexed b.withAfter(null)
                if (after.startsWith("$nodeId#")) {
                    val targetId = after.substringAfter('#')
                    val targetIdx = idToIndex[targetId]
                    if (targetIdx == null || targetIdx >= idx || reordered[targetIdx].beat != b.beat) {
                        return@mapIndexed b.withAfter(null)
                    }
                }
                b
            }

            val newNodes = slide.nodes.map { root ->
                rewriteNodeTree(root) { n ->
                    if (n.id == nodeId) {
                        MotionPathEnds.follow(n, n.copy(builds = sanitizedSelf)) { originalIndices[it] }
                    } else {
                        n
                    }
                }
            }
            val loopFree = BuildStartEdits.withoutNewLoops(slide, slide.copy(nodes = newNodes), nodeId, originalIndices)
            withWaitOfFirst(document, slide, loopFree, nodeId, targetNode.builds[fromIndex].beat, originalIndices)
        }
        if (newOrder.isEmpty()) return moved
        return ManualStarts.followBuilds(document, moved, slideId, nodeId) { newOrder[it] }
    }

    /**
     * [reordered], which is the slide [before] of [document] with the builds of [nodeId] in another order. When
     * another build now plays first on [beat] and waits for nothing, it gets the `after` of the old first
     * build. That one waits for it now, by list order, so it needs no `after` of its own.
     */
    private fun withWaitOfFirst(
        document: DeckDocument,
        before: SlideSpec,
        reordered: SlideSpec,
        nodeId: String,
        beat: Int,
        originalIndices: List<Int>,
    ): SlideSpec {
        val oldBuilds = findNode(before.nodes, nodeId)?.builds ?: return reordered
        val oldFirst = oldBuilds.indexOfFirst { it.playsOn(beat) }
        val newFirst = originalIndices.indexOfFirst { oldBuilds[it].playsOn(beat) }
        if (oldFirst < 0 || originalIndices[newFirst] == oldFirst) return reordered
        if (BuildWaits(document, before.id).target(BuildWaits.Place(nodeId, oldFirst)) == null) return reordered
        val edited = updateSlide(document, before.id) { reordered }
        if (BuildWaits(edited, before.id).target(BuildWaits.Place(nodeId, newFirst)) != null) return reordered
        val movedWait = oldBuilds[oldFirst].after
        // A `perBeat` build plays on later beats too, where it does not follow the new first one.
        val keepsWait = (oldBuilds[oldFirst] as? Build.Enter)?.perBeat == true
        return reordered.copy(
            nodes = reordered.nodes.map { root ->
                rewriteNodeTree(root) { n ->
                    if (n.id != nodeId) return@rewriteNodeTree n
                    n.copy(
                        builds = n.builds.mapIndexed { idx, b ->
                            when {
                                idx == newFirst -> b.withAfter(movedWait)
                                originalIndices[idx] == oldFirst && !keepsWait -> b.withAfter(null)
                                else -> b
                            }
                        },
                    )
                }
            },
        )
    }

    /**
     * Duplicates build [buildIndex] on node [nodeId] in slide [slideId] (clearing `id` and `after`,
     * optionally targeting [targetBeat]), returning the updated [DeckDocument].
     * The copy ends where the original ends, but it can start in another place, so its motion path
     * follows ([MotionPathEnds]), as does the path of a build that now starts after the copy.
     * What waited for the original as the node's last build on the beat still does ([EditedBuildLinks]).
     */
    fun duplicateBuild(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        targetBeat: Int? = null,
    ): DeckDocument = duplicateBuildWithIndex(document, slideId, nodeId, buildIndex, targetBeat).first

    /** Variant of [duplicateBuild] that also returns the duplicated build index. */
    fun duplicateBuildWithIndex(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        targetBeat: Int? = null,
    ): Pair<DeckDocument, Int> {
        var insertedAt = 0
        val updated = updateSlide(document, slideId) { slide ->
            val targetNode = findNode(slide.nodes, nodeId)
                ?: error("Node '$nodeId' not found on slide '$slideId'.")
            require(buildIndex in targetNode.builds.indices) {
                "Build index $buildIndex out of bounds for node '$nodeId'."
            }
            val orig = targetNode.builds[buildIndex]
            val nextBeat = targetBeat ?: orig.beat
            require(nextBeat in slide.beats.indices) {
                "Target beat $nextBeat out of bounds for slide '$slideId'."
            }
            val copy = orig.withId(null).withAfter(null).withBeat(nextBeat)
            val newNodes = slide.nodes.map { root ->
                rewriteNodeTree(root) { n ->
                    if (n.id != nodeId) return@rewriteNodeTree n
                    val idx = if (targetBeat == null || targetBeat == orig.beat) {
                        buildIndex + 1
                    } else {
                        n.builds.indexOfLast { it.beat <= nextBeat } + 1
                    }
                    insertedAt = idx
                    val nextBuilds = n.builds.toMutableList().apply { add(idx, copy) }
                    MotionPathEnds.follow(n, n.copy(builds = nextBuilds)) { index ->
                        when {
                            index == idx -> buildIndex
                            index > idx -> index - 1
                            else -> index
                        }
                    }
                }
            }
            slide.copy(nodes = newNodes)
        }
        return withLinksAfterInsert(document, updated, slideId, nodeId, insertedAt) to insertedAt
    }

    /**
     * Reports all connectors, loupes, and `after` build references pointing to [nodeId] on [slide].
     */
    fun findNodeReferences(slide: SlideSpec, nodeId: String): NodeReferenceReport =
        DeckStructureAuthoringEdits.findNodeReferences(slide, nodeId)

    /**
     * Deletes node [nodeId] from slide [slideId]. When [removeReferences] is `true`,
     * removes connectors referencing [nodeId], unwraps/removes referencing loupes, and clears
     * `after` pointers to [nodeId] in the same edit. A connector or a mark that only a change build
     * moves to [nodeId] stays, and keeps the end or the text it had before that build. Particles stay
     * too, without the fields and bodies made from [nodeId] and what depends on those.
     */
    fun deleteNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        removeReferences: Boolean = false,
    ): DeckDocument = DeckStructureAuthoringEdits.deleteNode(document, slideId, nodeId, removeReferences)

    /**
     * Duplicates [nodeId] on [slideId], assigning fresh unique IDs to the node and its subtree,
     * offsetting its frame by `(offsetX, offsetY)`, and inserting it directly after the original.
     */
    fun duplicateNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        offsetX: Double = 24.0,
        offsetY: Double = 24.0,
    ): Pair<DeckDocument, String> {
        val (doc, ids) = duplicateNodes(document, slideId, listOf(nodeId), offsetX, offsetY)
        return doc to ids.first()
    }

    /**
     * Duplicates every node in [nodeIds] on [slideId] in one edit, returning `(updatedDoc, newNodeIds)`.
     * The new ids are none of [reservedIds] and pair with nothing (see [insertNode]). [drawnFrames] has the place, in its parent,
     * of each node that its parent places by `align`: its copy needs a position of its own to be offset.
     * The copies get the manual starts and the loop settings of their originals. The marks on a copied text
     * are copied too (see [CopiedMarks]), but their ids are not among the returned ones.
     */
    fun duplicateNodes(
        document: DeckDocument,
        slideId: String,
        nodeIds: List<String>,
        offsetX: Double = 24.0,
        offsetY: Double = 24.0,
        reservedIds: Set<String> = emptySet(),
        drawnFrames: Map<String, FrameSpec> = emptyMap(),
    ): Pair<DeckDocument, List<String>> =
        DeckStructureAuthoringEdits.duplicateNodes(document, slideId, nodeIds, offsetX, offsetY, reservedIds, drawnFrames)

    /**
     * Inserts a new default element of [kind] on [slideId], centered around `(centerX, centerY)`
     * (defaulting to the stage center), returning `(updatedDoc, newNodeId)`.
     *
     * Without a point, it goes 24 units right and down while an element of the slide has exactly that
     * position, so that several new elements in a row can be told apart. It stays on the stage.
     *
     * When [kind] is [InsertElementKind.Image], [imageSrc] must be a non-blank resolved asset path.
     * With its [imageAspect], the width divided by the height, the element has the proportions of the picture.
     * The new id is none of [reservedIds], such as the ids of deleted elements that something outside the
     * deck still names. No other element of the deck has it, so the element pairs with nothing in Magic Move.
     */
    fun insertNode(
        document: DeckDocument,
        slideId: String,
        kind: InsertElementKind,
        centerX: Double? = null,
        centerY: Double? = null,
        imageSrc: String? = null,
        reservedIds: Set<String> = emptySet(),
        imageAspect: Double? = null,
    ): Pair<DeckDocument, String> =
        DeckStructureAuthoringEdits.insertNode(document, slideId, kind, centerX, centerY, imageSrc, reservedIds, imageAspect)

    /**
     * Inserts an explicit [node] into [slideId] (at [index] when provided, else at the top of z-order).
     */
    fun insertNode(
        document: DeckDocument,
        slideId: String,
        node: NodeSpec,
        index: Int? = null,
    ): DeckDocument = DeckStructureAuthoringEdits.insertNode(document, slideId, node, index)

    /**
     * Returns a copy of [node] whose base [FrameSpec] coordinates and any `Build.Change` `frame.x` /
     * `frame.y` patch coordinates are shifted by `(dx, dy)` (snapped to half-pixel increments).
     */
    fun offsetNodeFrame(node: NodeSpec, dx: Double, dy: Double): NodeSpec =
        DeckStructureAuthoringEdits.offsetNodeFrame(node, dx, dy)

    /**
     * Pastes [nodes] onto [slideId], offsetting frames by `(offsetX, offsetY)` (or centering the group at
     * [targetStagePoint] when provided). [sourceSlideId] is the slide they were copied from. On another
     * slide, their builds start only after each other, and they keep the ids and `match` keys that are free
     * there, so Magic Move pairs them with their originals. The other copies get new ids that pair with nothing.
     * The ids are none of [reservedIds] (see [insertNode]). With [keepReservedIds], for elements that
     * were cut and go back on their slide, a node whose id is still free gets it back, with its `match`
     * and its settings on the transitions around the slide, even when the id is reserved.
     * The group is centred as it is on build step
     * [targetBeat]. [drawnFrames] has the measured size of the copied nodes, by their old id, and the
     * place of those that have no position of their own (see [duplicateNodes]). [settings] are what the
     * source slide kept for the nodes when they were copied (see [copiedNodeSettings]). [markIds] are those
     * of [nodes] that were copied only because their text was (see [CopiedMarks]). The returned ids leave them out.
     */
    fun insertCopiedNodes(
        document: DeckDocument,
        slideId: String,
        nodes: List<NodeSpec>,
        offsetX: Double = 0.0,
        offsetY: Double = 0.0,
        targetStagePoint: Pair<Double, Double>? = null,
        sourceSlideId: String = slideId,
        reservedIds: Set<String> = emptySet(),
        keepReservedIds: Boolean = false,
        targetBeat: Int = 0,
        drawnFrames: Map<String, FrameSpec> = emptyMap(),
        settings: CopiedNodeSettings = CopiedNodeSettings.None,
        markIds: Set<String> = emptySet(),
    ): Pair<DeckDocument, List<String>> = DeckStructureAuthoringEdits.insertCopiedNodes(
        document, slideId, nodes, offsetX, offsetY, targetStagePoint, sourceSlideId, reservedIds, keepReservedIds, targetBeat, drawnFrames,
        settings, markIds,
    )

    /**
     * How far paste number [paste] of [nodes] goes on [slideId], so that every copy still shows on build step
     * [targetBeat]: right and down, or left and up where the slide ends. [firstPaste] is the number of the first paste. [drawnFrames] is as in
     * [insertCopiedNodes].
     */
    fun pasteShift(
        document: DeckDocument,
        slideId: String,
        nodes: List<NodeSpec>,
        drawnFrames: Map<String, FrameSpec>,
        targetBeat: Int,
        paste: Int,
        firstPaste: Int,
    ): Vec2 = DeckStructureAuthoringEdits.pasteShift(document, slideId, nodes, drawnFrames, targetBeat, paste, firstPaste)

    /**
     * What [document] keeps for [nodeIds] on [slideId], and for the elements inside them, outside the
     * elements themselves: their manual starts, the settings of their own loops, and those on the
     * transitions and the return slides around it. A clipboard reads
     * this when it copies, because deleting the elements removes these settings.
     */
    fun copiedNodeSettings(document: DeckDocument, slideId: String, nodeIds: Collection<String>): CopiedNodeSettings =
        CopiedNodeSettings.of(document, slideId, nodeIds.toSet())

    /**
     * Inserts a clean new slide after [afterSlideId] (or at the end when `null`), returning
     * `(updatedDoc, newSlideId)`. The new id is none of [reservedIds], such as the ids of deleted
     * slides that something outside the deck still names. A new slide at the end of a section takes over
     * the zoom out to the hub (see [SectionZoomOuts]).
     */
    fun insertSlide(
        document: DeckDocument,
        afterSlideId: String? = null,
        title: String? = null,
        reservedIds: Set<String> = emptySet(),
    ): Pair<DeckDocument, String> = DeckStructureAuthoringEdits.insertSlide(document, afterSlideId, title, reservedIds)

    /**
     * Gives [nodeId] on [slideId] the author's [name] (see [NodeSpec.name]), trimmed. A blank or
     * `null` name removes it, so Studio names the element from its content again. Returns
     * [document] itself when nothing changes, or when the slide or the node does not exist.
     */
    fun setNodeName(document: DeckDocument, slideId: String, nodeId: String, name: String?): DeckDocument {
        val wanted = name?.trim()?.takeIf { it.isNotEmpty() }
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return document
        val node = findNode(slide.nodes, nodeId) ?: return document
        if (node.name == wanted) return document
        return updateSlide(document, slideId) { s ->
            s.copy(nodes = s.nodes.map { root -> rewriteNodeTree(root) { if (it.id == nodeId) it.copy(name = wanted) else it } })
        }
    }

    /** Brings [nodeId] one step forward (higher z-order / later in list) in its parent node list. */
    fun bringNodeForward(document: DeckDocument, slideId: String, nodeId: String): DeckDocument =
        bringNodesForward(document, slideId, setOf(nodeId))

    /** Sends [nodeId] one step backward (lower z-order / earlier in list) in its parent node list. */
    fun sendNodeBackward(document: DeckDocument, slideId: String, nodeId: String): DeckDocument =
        sendNodesBackward(document, slideId, setOf(nodeId))

    /**
     * Brings every node in [nodeIds] one step forward in its parent node list. A node that [isShown]
     * moves past the next shown sibling, together with the hidden ones before it.
     */
    fun bringNodesForward(
        document: DeckDocument,
        slideId: String,
        nodeIds: Set<String>,
        isShown: (NodeSpec) -> Boolean = { true },
    ): DeckDocument = DeckStructureAuthoringEdits.stepNodes(document, slideId, nodeIds, forward = true, isShown)

    /** Sends every node in [nodeIds] one step backward in its parent node list, like [bringNodesForward]. */
    fun sendNodesBackward(
        document: DeckDocument,
        slideId: String,
        nodeIds: Set<String>,
        isShown: (NodeSpec) -> Boolean = { true },
    ): DeckDocument = DeckStructureAuthoringEdits.stepNodes(document, slideId, nodeIds, forward = false, isShown)

    /** Whether [bringNodesForward] ([forward]) or [sendNodesBackward] moves any of [nodeIds] in [nodes] or their children. */
    fun canStepNodes(nodes: List<NodeSpec>, nodeIds: Set<String>, forward: Boolean, isShown: (NodeSpec) -> Boolean = { true }): Boolean =
        DeckStructureAuthoringEdits.canStepNodes(nodes, nodeIds, forward, isShown)

    /** Brings every node in [nodeIds] to the front (end) of its parent node list. */
    fun bringNodesToFront(document: DeckDocument, slideId: String, nodeIds: Set<String>): DeckDocument =
        DeckStructureAuthoringEdits.bringNodesToFront(document, slideId, nodeIds)

    /** Sends every node in [nodeIds] to the back (start) of its parent node list. */
    fun sendNodesToBack(document: DeckDocument, slideId: String, nodeIds: Set<String>): DeckDocument =
        DeckStructureAuthoringEdits.sendNodesToBack(document, slideId, nodeIds)

    /**
     * Applies an inline range edit to a text node at [beat] and remaps its `stagger.manual`
     * entries (including cross-slide `transition.text`) using [FragmentProvenance.remapForRangeEdit].
     *
     * With [allBeats], every beat gets the edited text of [beat]. A beat that showed the same text gets
     * the same edit on its own runs, so its formatting stays; a beat with other text loses it and
     * inherits the new text.
     */
    fun applyTextRangeEdit(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        edit: TextRangeEdit,
        allBeats: Boolean = false,
    ): Pair<DeckDocument, List<ManualDelayRemapNotice>> = applyTextNodeMutation(
        document, slideId, nodeId, beat, allBeats = allBeats,
        knownEdit = edit,
        transformValue = { RichTextValueEdits.applyRangeEdit(it, edit) },
        remap = { oldText, _, manual, by, isExit -> FragmentProvenance.remapForRangeEdit(oldText, edit, manual, by, isExit) },
    )

    /**
     * Applies a whole-text replacement (no edit range) to a text node at [beat] (or across every
     * beat when [allBeats] is `true`, preserving base `RichTextValue.Runs` styling and stripping
     * per-beat `text.value` overrides) and remaps all affected `stagger.manual` entries (including
     * cross-slide `transition.text`) via [FragmentProvenance.remapForReplacement].
     */
    fun applyWholeTextReplacement(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        newText: String,
        allBeats: Boolean = false,
    ): Pair<DeckDocument, List<ManualDelayRemapNotice>> = applyTextNodeMutation(
        document, slideId, nodeId, beat, allBeats = allBeats,
        transformValue = { RichTextValueEdits.replaceWholeText(it, newText) },
        remap = { oldText, targetText, manual, by, isExit ->
            FragmentProvenance.remapForReplacement(oldText, targetText, manual, by, isExit)
        },
    )

    private fun applyTextNodeMutation(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        allBeats: Boolean,
        knownEdit: TextRangeEdit? = null,
        transformValue: (RichTextValue) -> RichTextValue,
        remap: (oldText: String, newText: String, manual: Map<String, Int>, by: FragmentUnit, isExit: Boolean) -> ManualDelayRemapResult,
    ): Pair<DeckDocument, List<ManualDelayRemapNotice>> {
        val notices = mutableListOf<ManualDelayRemapNotice>()
        var editedOldText: String? = null
        var editedNewText: String? = null
        val updatedText = updateSlide(document, slideId) { slide ->
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
            slide.copy(
                nodes = slide.nodes.map { root ->
                    rewriteNodeTree(root) { node ->
                        if (node.id != nodeId || node.text == null) return@rewriteNodeTree node
                        val resolvedBefore = if (allBeats && knownEdit == null) node else JsonMergePatch.resolveNodeAtBeat(node, beat)
                        val currentValue = resolvedBefore.text?.value ?: return@rewriteNodeTree node
                        val oldText = currentValue.plainText
                        val newValue = transformValue(currentValue)
                        val newText = newValue.plainText
                        editedOldText = oldText
                        editedNewText = newText
                        val patch = JsonMergePatch.nestedPatch(listOf("text", "value"), RichTextValueEdits.encodeJson(newValue))
                        val textPatched = if (allBeats && knownEdit != null) {
                            editTextOnAllBeats(node, oldText, newText, anchorBeats, transformValue)
                        } else if (allBeats) {
                            JsonMergePatch.applyToAllBeats(node, patch, anchorBeats)
                        } else {
                            JsonMergePatch.applyEditAtBeat(node, beat, patch, anchorBeats)
                        }
                        FragmentProvenance.remapTextNodeManualDelays(
                            nodeBefore = node,
                            nodeAfter = textPatched,
                            arrivesWithOwnMorph = FragmentProvenance.arrivesWithOwnMorph(document, slideId, nodeId),
                            editedBeat = if (allBeats) 0 else beat,
                            oldText = oldText,
                            newText = newText,
                            remap = { manual, by, isExit -> remap(oldText, newText, manual, by, isExit) },
                            noticesOut = notices,
                        )
                    }
                },
            )
        }
        val old = editedOldText
        val next = editedNewText
        // Marks keep to the same characters on every step. A range edit says exactly where the
        // text changed; inferring it from the two texts can pick the wrong occurrence of repeated text.
        val slideBefore = document.slides.firstOrNull { it.id == slideId }
        val updated = if (old != null && next != null && slideBefore != null) {
            updateSlide(updatedText, slideId) { MarkEdits.remapMarksForTextEdit(slideBefore, it, nodeId, knownEdit) }
        } else {
            updatedText
        }
        val finalDoc = if (old != null && next != null) {
            FragmentProvenance.remapCrossSlideTransitionManualDelays(
                documentBefore = document,
                documentAfter = updated,
                slideId = slideId,
                nodeId = nodeId,
                oldText = old,
                newText = next,
                remap = { manual, by, isExit -> remap(old, next, manual, by, isExit) },
                noticesOut = notices,
            )
        } else {
            updated
        }
        // The edit can add a change to the text and to its marks, or take an empty one from them.
        return EditedBuildLinks.followAll(document, finalDoc, slideId) to notices
    }

    /**
     * [node] with [newText] on every beat. A beat that showed [oldText] gets [transform] on its own
     * value, and keeps the result as its own only where it differs from what the beat inherits.
     */
    private fun editTextOnAllBeats(
        node: NodeSpec,
        oldText: String,
        newText: String,
        anchorBeats: Set<Int>,
        transform: (RichTextValue) -> RichTextValue,
    ): NodeSpec {
        fun editedAt(beat: Int): RichTextValue? =
            JsonMergePatch.resolveNodeAtBeat(node, beat).text?.value?.takeIf { it.plainText == oldText }?.let(transform)
        fun patch(value: RichTextValue) = JsonMergePatch.nestedPatch(listOf("text", "value"), RichTextValueEdits.encodeJson(value))
        val base = editedAt(0) ?: RichTextValueEdits.replaceWholeText(node.text?.value, newText)
        val own = LinkedHashMap<Int, RichTextValue>()
        var inherited = base
        for (beat in node.builds.filterIsInstance<Build.Change>().mapTo(HashSet()) { it.beat }.filter { it > 0 }.sorted()) {
            val value = editedAt(beat) ?: continue
            if (value != inherited) own[beat] = value
            inherited = value
        }
        // The beats that keep a value of their own keep their change build, in its place.
        val cleared = JsonMergePatch.applyToAllBeats(node, patch(base), anchorBeats + own.keys)
        return own.entries.fold(cleared) { edited, (beat, value) -> JsonMergePatch.applyEditAtBeat(edited, beat, patch(value), anchorBeats) }
    }

    /**
     * Moves the loops of slide [slideId] that start on step [fromBeat] or later [by] steps. A shared
     * loop has one start for every slide that shows it, so it moves only when no other slide does.
     */
    private fun shiftLoopStarts(document: DeckDocument, slideId: String, fromBeat: Int, by: Int): DeckDocument {
        if (document.loopConfigs.values.none { (it.start?.anchorBeat ?: -1) >= fromBeat }) return document
        val (edited, others) = document.slides.partition { it.id == slideId }
        val own = edited.flatMap(::shownSpecimens)
        val elsewhere = others.flatMap(::shownSpecimens).mapTo(HashSet()) { it.second }
        // A key is "slide/element/name", or "specimen/name" when shared. A slide can have the name of a specimen.
        val owners = own.mapTo(HashSet()) { (nodeId, _) -> "$slideId/$nodeId" } + (own.map { it.second } - elsewhere)
        return document.copy(
            loopConfigs = document.loopConfigs.mapValues { (loopId, config) ->
                val start = config.start
                val beat = start?.anchorBeat
                val onThisSlide = loopId.substringBeforeLast('/') in owners
                if (beat != null && beat >= fromBeat && onThisSlide) config.copy(start = start.copy(beat = beat + by)) else config
            },
        )
    }

    /** The element id and the specimen of each specimen on [slide] on any of its steps, also inside containers. */
    private fun shownSpecimens(slide: SlideSpec): Set<Pair<String, String>> =
        (0..slide.beats.lastIndex.coerceAtLeast(0)).flatMapTo(LinkedHashSet()) { beat ->
            SegmentStaggerOrdering.flattenSlideNodes(slide.nodes.map { JsonMergePatch.resolveNodeAtBeat(it, beat) })
                .mapNotNull { (node) -> node.specimen?.let { node.id to it.ref } }
        }

    private fun shiftNodeBeatsOnInsert(node: NodeSpec, atBeat: Int): NodeSpec {
        val shiftedBuilds = node.builds.map { b ->
            if (b.beat >= atBeat) b.withBeat(b.beat + 1) else b
        }
        val shiftedSpecimen = node.specimen?.let { sp ->
            if (sp.tracks.isEmpty()) sp else sp.copy(
                tracks = sp.tracks.mapValues { (_, tr) ->
                    if (tr.beat != null && tr.beat >= atBeat) tr.copy(beat = tr.beat + 1) else tr
                },
            )
        }
        val updated = node.copy(builds = shiftedBuilds, specimen = shiftedSpecimen)
        return updated.withChildren(updated.children.map { shiftNodeBeatsOnInsert(it, atBeat) })
    }

    /** What keeps the waits of a step when builds of later steps join it. Both maps go by element id and build index. */
    internal data class BeatMergePinning(
        val syntheticBuildIds: Map<Pair<String, Int>, String>,
        /** The new `after` of a build, or `null` when it waited for nothing and must not start to. */
        val rewrittenTargetAfters: Map<Pair<String, Int>, String?>,
    ) {
        /** The builds of [node] with their new ids and waits. A copy of an element gives the id of its original as [nodeId]. */
        fun buildsOf(node: NodeSpec, nodeId: String = node.id): List<Build> = node.builds.mapIndexed { index, build ->
            val key = nodeId to index
            val named = syntheticBuildIds[key]?.let { build.withId(it) } ?: build
            if (key in rewrittenTargetAfters) named.withAfter(rewrittenTargetAfters[key]) else named
        }
    }

    /**
     * An `after` with only the name of an element means its last build on the step. When builds of a later
     * step join [targetBeat], after the ones there, that name would mean another build. This gives each such
     * `after` in [nodes] the id of the build that it means now. [joins] tells which builds move to [targetBeat].
     */
    internal fun computeBeatMergePinning(
        nodes: List<NodeSpec>,
        targetBeat: Int,
        joins: (NodeSpec, Build) -> Boolean,
    ): BeatMergePinning {
        val nodesById = LinkedHashMap<String, NodeSpec>()
        fun collect(list: List<NodeSpec>) {
            for (n in list) {
                nodesById[n.id] = n
                collect(n.children)
            }
        }
        collect(nodes)

        val syntheticBuildIds = HashMap<Pair<String, Int>, String>()
        val usedIdsByNode = HashMap<String, MutableSet<String>>()
        val rewrittenTargetAfters = HashMap<Pair<String, Int>, String?>()

        for (node in nodesById.values) {
            for ((bIdx, build) in node.builds.withIndex()) {
                if (build.beat != targetBeat) continue
                val afterRaw = build.after ?: continue
                if ('#' in afterRaw) continue

                val targetNode = nodesById[afterRaw] ?: continue
                if (targetNode.builds.none { joins(targetNode, it) && it !is Build.Playback && it !is Build.Sim }) continue

                // The build that the planner reads the name as: the last one that plays on the beat, of any kind.
                val targetBuildIdx = targetNode.builds.indexOfLast { it.playsOn(targetBeat) }
                if (targetBuildIdx < 0) {
                    val movesIn = targetNode.builds.any { joins(targetNode, it) && it.withBeat(targetBeat).playsOn(targetBeat) }
                    if (movesIn && targetNode.builds.any { it.beat == targetBeat }) rewrittenTargetAfters[node.id to bIdx] = null
                    continue
                }

                val targetBuild = targetNode.builds[targetBuildIdx]
                val targetKey = targetNode.id to targetBuildIdx
                val pinnedId = targetBuild.id
                    ?: syntheticBuildIds[targetKey]
                    ?: run {
                        val used = usedIdsByNode.getOrPut(targetNode.id) {
                            targetNode.builds.mapNotNullTo(HashSet()) { it.id }
                        }
                        generateSequence(1) { it + 1 }
                            .map { "b$it" }
                            .first { used.add(it) }
                            .also { syntheticBuildIds[targetKey] = it }
                    }
                rewrittenTargetAfters[node.id to bIdx] = "${targetNode.id}#$pinnedId"
            }
        }

        return BeatMergePinning(
            syntheticBuildIds = syntheticBuildIds,
            rewrittenTargetAfters = rewrittenTargetAfters,
        )
    }

    private fun shiftNodeBeatsOnDelete(
        node: NodeSpec,
        deletedBeat: Int,
        pinning: BeatMergePinning,
    ): NodeSpec {
        val targetBeat = deletedBeat - 1
        val preparedBuilds = pinning.buildsOf(node)
        // Builds already on targetBeat stay first, then builds moved from deletedBeat keep their order.
        val alreadyOnTarget = preparedBuilds.filter { it.beat == targetBeat }
        val movedFromDeleted = preparedBuilds.filter { it.beat == deletedBeat }.map { it.withBeat(targetBeat) }
        val othersBefore = preparedBuilds.filter { it.beat < targetBeat }
        val othersAfter = preparedBuilds.filter { it.beat > deletedBeat }.map { it.withBeat(it.beat - 1) }

        val mergedBuilds = buildList(preparedBuilds.size) {
            addAll(othersBefore)
            addAll(alreadyOnTarget)
            addAll(movedFromDeleted)
            addAll(othersAfter)
        }
        val shiftedSpecimen = node.specimen?.let { sp ->
            if (sp.tracks.isEmpty()) sp else sp.copy(
                tracks = sp.tracks.mapValues { (_, tr) ->
                    when {
                        tr.beat == null -> tr
                        tr.beat >= deletedBeat -> tr.copy(beat = tr.beat - 1)
                        else -> tr
                    }
                },
            )
        }
        val updated = node.copy(builds = mergedBuilds, specimen = shiftedSpecimen)
        return updated.withChildren(updated.children.map { shiftNodeBeatsOnDelete(it, deletedBeat, pinning) })
    }

    internal fun updateSlide(
        document: DeckDocument,
        slideId: String,
        transform: (SlideSpec) -> SlideSpec,
    ): DeckDocument {
        val idx = document.slides.indexOfFirst { it.id == slideId }
        require(idx >= 0) { "Slide '$slideId' not found." }
        val updated = document.slides.toMutableList()
        updated[idx] = transform(updated[idx])
        return document.copy(slides = updated)
    }

    private fun findNode(nodes: List<NodeSpec>, nodeId: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == nodeId) return n
            findNode(n.children, nodeId)?.let { return it }
        }
        return null
    }

    private fun rewriteNodeTree(node: NodeSpec, transform: (NodeSpec) -> NodeSpec): NodeSpec {
        val rewrittenChildren = node.children.map { rewriteNodeTree(it, transform) }
        return transform(node.withChildren(rewrittenChildren))
    }
}

internal fun NodeSpec.withChildren(newChildren: List<NodeSpec>): NodeSpec = when {
    stack != null -> copy(stack = stack.copy(children = newChildren))
    row != null -> copy(row = row.copy(children = newChildren))
    column != null -> copy(column = column.copy(children = newChildren))
    loupe != null -> copy(loupe = loupe.copy(children = newChildren))
    else -> this
}

internal fun Build.withBeat(newBeat: Int): Build = when (this) {
    is Build.Enter -> copy(beat = newBeat)
    is Build.Exit -> copy(beat = newBeat)
    is Build.Emphasis -> copy(beat = newBeat)
    is Build.Change -> copy(beat = newBeat)
    is Build.Playback -> copy(beat = newBeat)
    is Build.Sim -> copy(beat = newBeat)
}

internal fun Build.withAfter(newAfter: String?): Build = when (this) {
    is Build.Enter -> copy(after = newAfter)
    is Build.Exit -> copy(after = newAfter)
    is Build.Emphasis -> copy(after = newAfter)
    is Build.Change -> copy(after = newAfter)
    is Build.Playback, is Build.Sim -> this
}

internal fun Build.withId(newId: String?): Build = when (this) {
    is Build.Enter -> copy(id = newId)
    is Build.Exit -> copy(id = newId)
    is Build.Emphasis -> copy(id = newId)
    is Build.Change -> copy(id = newId)
    is Build.Playback -> copy(id = newId)
    is Build.Sim -> copy(id = newId)
}
