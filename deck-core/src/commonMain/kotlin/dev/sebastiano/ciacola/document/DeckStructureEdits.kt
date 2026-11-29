package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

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
     * every build and specimen track with `beat >= atBeat` shifts by `+1`.
     */
    fun insertBeat(document: DeckDocument, slideId: String, atBeat: Int): DeckDocument =
        updateSlide(document, slideId) { slide ->
            val clamped = atBeat.coerceIn(0, slide.beats.size)
            val newBeats = slide.beats.toMutableList().apply { add(clamped, BeatSpec()) }
            val newNodes = slide.nodes.map { shiftNodeBeatsOnInsert(it, clamped) }
            slide.copy(beats = newBeats, nodes = newNodes)
        }

    /**
     * Deletes beat [beatIndex] (`>= 1`) in slide [slideId]:
     * - Builds on [beatIndex] move to `beatIndex - 1`, preserving order after existing builds on `beatIndex - 1`.
     * - Higher beats (`> beatIndex`) shift down by 1.
     * - Deleted beat's notes are appended to beat `beatIndex - 1`.
     * - Nothing is dropped.
     */
    fun deleteBeat(document: DeckDocument, slideId: String, beatIndex: Int): DeckDocument =
        updateSlide(document, slideId) { slide ->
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
            val newBeats = slide.beats.toMutableList().apply {
                set(beatIndex - 1, prevBeat.copy(notes = mergedNotes))
                removeAt(beatIndex)
            }
            val pinning = computeBeatMergePinning(
                nodes = slide.nodes,
                targetBeat = beatIndex - 1,
                deletedBeat = beatIndex,
            )
            val newNodes = slide.nodes.map { shiftNodeBeatsOnDelete(it, beatIndex, pinning) }
            slide.copy(beats = newBeats, nodes = newNodes)
        }

    /**
     * Deletes build [buildIndex] from node [nodeId] on slide [slideId]:
     * any dependent build on the same beat whose `after` pointed at the deleted build takes over
     * the deleted build's own `after`.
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
        val remainingSameBeat = targetNode.builds.withIndex().filter { (idx, b) ->
            idx != buildIndex && b.beat == deleted.beat
        }
        val precedingSameBeat = targetNode.builds.withIndex().lastOrNull { (idx, b) ->
            idx < buildIndex && b.beat == deleted.beat
        }
        val wasLastOnBeat = targetNode.builds.indexOfLast { it.beat == deleted.beat } == buildIndex
        val deletedExactRef = deleted.id?.let { "$nodeId#$it" }

        fun hasOtherNodeExactDependent(nodes: List<NodeSpec>): Boolean = nodes.any { n ->
            (n.id != nodeId && deletedExactRef != null && n.builds.any { it.beat == deleted.beat && it.after == deletedExactRef }) ||
                hasOtherNodeExactDependent(n.children)
        }

        // If an external dependent must redirect to an anonymous predecessor that is not the last
        // remaining build on the beat, assign a unique id to that predecessor so dependents do not
        // fall through to a later build on the same node.
        val needsSyntheticPredId = deleted.after == null &&
            precedingSameBeat != null &&
            precedingSameBeat.value.id == null &&
            !wasLastOnBeat &&
            hasOtherNodeExactDependent(slide.nodes)
        val assignedPredId: String? = if (needsSyntheticPredId) {
            val usedIds = targetNode.builds.mapNotNull { it.id }.toSet()
            generateSequence(1) { it + 1 }.map { "b$it" }.first { it !in usedIds }
        } else {
            null
        }

        val replacementAfter: String? = when {
            deleted.after != null -> deleted.after
            precedingSameBeat != null -> {
                val predId = precedingSameBeat.value.id ?: assignedPredId
                when {
                    predId != null -> "$nodeId#$predId"
                    wasLastOnBeat -> nodeId
                    else -> null
                }
            }
            else -> null
        }

        val rewiringNodes = slide.nodes.map { node ->
            rewriteNodeTree(node) { n ->
                val baseBuilds = if (n.id == nodeId) {
                    n.builds.mapIndexedNotNull { idx, b ->
                        when {
                            idx == buildIndex -> null
                            assignedPredId != null && precedingSameBeat != null && idx == precedingSameBeat.index ->
                                b.withId(assignedPredId)
                            else -> b
                        }
                    }
                } else {
                    n.builds
                }
                val rewired = baseBuilds.map { b ->
                    if (b.beat != deleted.beat || b.after == null) {
                        b
                    } else {
                        val matchesExact = deletedExactRef != null && b.after == deletedExactRef
                        val matchesNodeLast = wasLastOnBeat && remainingSameBeat.isEmpty() && b.after == nodeId
                        if (matchesExact || matchesNodeLast) {
                            val targetReplacement = if (n.id == nodeId && deleted.after == null) null else replacementAfter
                            b.withAfter(targetReplacement)
                        } else {
                            b
                        }
                    }
                }
                n.copy(builds = rewired)
            }
        }
        slide.copy(nodes = rewiringNodes)
    }

    /**
     * Reports all connectors, loupes, and `after` build references pointing to [nodeId] on [slide].
     */
    fun findNodeReferences(slide: SlideSpec, nodeId: String): NodeReferenceReport {
        val connectors = mutableListOf<String>()
        val loupes = mutableListOf<String>()
        val afterOwners = mutableListOf<String>()

        fun visit(nodes: List<NodeSpec>) {
            for (n in nodes) {
                if (n.id != nodeId) {
                    n.connector?.let { conn ->
                        if (conn.from == nodeId || conn.to == nodeId) connectors += n.id
                    }
                    n.loupe?.let { loupe ->
                        if (loupe.target == nodeId) loupes += n.id
                    }
                    if (n.builds.any { b -> b.after == nodeId || b.after?.startsWith("$nodeId#") == true }) {
                        afterOwners += n.id
                    }
                }
                visit(n.children)
            }
        }
        visit(slide.nodes)
        return NodeReferenceReport(nodeId, connectors, loupes, afterOwners)
    }

    /**
     * Deletes node [nodeId] from slide [slideId]. When [removeReferences] is `true`,
     * removes connectors referencing [nodeId], unwraps/removes referencing loupes, and clears
     * `after` pointers to [nodeId] in the same edit.
     */
    fun deleteNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        removeReferences: Boolean = false,
    ): DeckDocument = updateSlide(document, slideId) { slide ->
        fun filterTree(nodes: List<NodeSpec>): List<NodeSpec> = nodes.mapNotNull { n ->
            if (n.id == nodeId) return@mapNotNull null
            if (removeReferences && n.connector != null && (n.connector.from == nodeId || n.connector.to == nodeId)) {
                return@mapNotNull null
            }
            if (removeReferences && n.loupe != null && n.loupe.target == nodeId) {
                return@mapNotNull null
            }
            val cleanedBuilds = if (removeReferences) {
                n.builds.map { b ->
                    if (b.after == nodeId || b.after?.startsWith("$nodeId#") == true) b.withAfter(null) else b
                }
            } else {
                n.builds
            }
            val cleaned = n.copy(builds = cleanedBuilds)
            cleaned.withChildren(filterTree(cleaned.children))
        }
        slide.copy(nodes = filterTree(slide.nodes))
    }

    /**
     * Applies an inline range edit to a text node at [beat] and remaps its `stagger.manual`
     * entries (including cross-slide `transition.text`) using [FragmentProvenance.remapForRangeEdit].
     */
    fun applyTextRangeEdit(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        edit: TextRangeEdit,
    ): Pair<DeckDocument, List<ManualDelayRemapNotice>> = applyTextNodeMutation(
        document, slideId, nodeId, beat, allBeats = false,
        transformValue = { RichTextValueEdits.applyRangeEdit(it, edit) },
        remap = { oldText, _, manual, by, isExit -> FragmentProvenance.remapForRangeEdit(oldText, edit, manual, by, isExit) },
    )

    /**
     * Applies a whole-text replacement (no edit range) to a text node at [beat] (or across every
     * beat when [allBeats] is `true`, preserving base `RichTextValue.Runs` styling and stripping
     * per-beat `text.value` overrides) and remaps all affected `stagger.manual` entries (including
     * cross-slide `transition.text`) via [FragmentProvenance.remapForWholeReplacement].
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
            FragmentProvenance.remapForWholeReplacement(oldText, targetText, manual, by, isExit)
        },
    )

    private fun applyTextNodeMutation(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        allBeats: Boolean,
        transformValue: (RichTextValue) -> RichTextValue,
        remap: (oldText: String, newText: String, manual: Map<String, Int>, by: MorphBy, isExit: Boolean) -> ManualDelayRemapResult,
    ): Pair<DeckDocument, List<ManualDelayRemapNotice>> {
        val notices = mutableListOf<ManualDelayRemapNotice>()
        var editedOldText: String? = null
        var editedNewText: String? = null
        val updated = updateSlide(document, slideId) { slide ->
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
            slide.copy(
                nodes = slide.nodes.map { root ->
                    rewriteNodeTree(root) { node ->
                        if (node.id != nodeId || node.text == null) return@rewriteNodeTree node
                        val resolvedBefore = if (allBeats) node else JsonMergePatch.resolveNodeAtBeat(node, beat)
                        val currentValue = resolvedBefore.text?.value ?: return@rewriteNodeTree node
                        val oldText = currentValue.plainText
                        val newValue = transformValue(currentValue)
                        val newText = newValue.plainText
                        editedOldText = oldText
                        editedNewText = newText
                        val patch = JsonMergePatch.nestedPatch(listOf("text", "value"), RichTextValueEdits.encodeJson(newValue))
                        val textPatched = if (allBeats) {
                            JsonMergePatch.applyToAllBeats(node, patch, anchorBeats)
                        } else {
                            JsonMergePatch.applyEditAtBeat(node, beat, patch, anchorBeats)
                        }
                        FragmentProvenance.remapTextNodeManualDelays(
                            nodeBefore = node,
                            nodeAfter = textPatched,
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
        return finalDoc to notices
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

    private data class BeatMergePinning(
        val syntheticBuildIds: Map<Pair<String, Int>, String>,
        val rewrittenTargetAfters: Map<Pair<String, Int>, String>,
    )

    private fun computeBeatMergePinning(
        nodes: List<NodeSpec>,
        targetBeat: Int,
        deletedBeat: Int,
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
        val rewrittenTargetAfters = HashMap<Pair<String, Int>, String>()

        for (node in nodesById.values) {
            for ((bIdx, build) in node.builds.withIndex()) {
                if (build.beat != targetBeat) continue
                val afterRaw = build.after ?: continue
                if ('#' in afterRaw) continue

                val targetNode = nodesById[afterRaw] ?: continue
                if (targetNode.builds.none { it.beat == deletedBeat && it !is Build.Playback && it !is Build.Sim }) continue

                val targetBuildIdx = if (targetBeat == 0 && build is Build.Enter) {
                    targetNode.builds.indexOfLast { it.beat == targetBeat && it is Build.Enter }
                        .takeIf { it >= 0 }
                        ?: targetNode.builds.indexOfLast { it.beat == targetBeat && it !is Build.Playback && it !is Build.Sim }
                } else {
                    // Playback builds are not on the beat timeline, so `after` never binds to them.
                    targetNode.builds.indexOfLast { it.beat == targetBeat && it !is Build.Playback && it !is Build.Sim }
                }
                if (targetBuildIdx < 0) continue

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
        val preparedBuilds = node.builds.mapIndexed { idx, b ->
            val withPinnedId = pinning.syntheticBuildIds[node.id to idx]?.let { b.withId(it) } ?: b
            pinning.rewrittenTargetAfters[node.id to idx]?.let { withPinnedId.withAfter(it) } ?: withPinnedId
        }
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

    private fun updateSlide(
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

    private fun NodeSpec.withChildren(newChildren: List<NodeSpec>): NodeSpec = when {
        stack != null -> copy(stack = stack.copy(children = newChildren))
        row != null -> copy(row = row.copy(children = newChildren))
        column != null -> copy(column = column.copy(children = newChildren))
        loupe != null -> copy(loupe = loupe.copy(children = newChildren))
        else -> this
    }

    private fun Build.withBeat(newBeat: Int): Build = when (this) {
        is Build.Enter -> copy(beat = newBeat)
        is Build.Exit -> copy(beat = newBeat)
        is Build.Emphasis -> copy(beat = newBeat)
        is Build.Change -> copy(beat = newBeat)
        is Build.Playback -> copy(beat = newBeat)
        is Build.Sim -> copy(beat = newBeat)
    }

    private fun Build.withAfter(newAfter: String?): Build = when (this) {
        is Build.Enter -> copy(after = newAfter)
        is Build.Exit -> copy(after = newAfter)
        is Build.Emphasis -> copy(after = newAfter)
        is Build.Change -> copy(after = newAfter)
        is Build.Playback, is Build.Sim -> this
    }

    private fun Build.withId(newId: String?): Build = when (this) {
        is Build.Enter -> copy(id = newId)
        is Build.Exit -> copy(id = newId)
        is Build.Emphasis -> copy(id = newId)
        is Build.Change -> copy(id = newId)
        is Build.Playback -> copy(id = newId)
        is Build.Sim -> copy(id = newId)
    }
}
