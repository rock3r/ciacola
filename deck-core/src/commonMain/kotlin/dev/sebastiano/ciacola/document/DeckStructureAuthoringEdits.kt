package dev.sebastiano.ciacola.document

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull

/**
 * Node, slide, and z-order authoring operations backing [DeckStructureEdits].
 */
internal object DeckStructureAuthoringEdits {

    private val MARK_RANGE_KEYS = setOf("start", "end")

    /** How far, right and down, a new element goes from one that is already at its place. The same as for a paste. */
    private const val INSERT_SHIFT = 24.0

    /** About the height of a new text box, which stores none: it is centered as if it had this one. */
    private const val NEW_TEXT_HEIGHT = 80.0

    /** The longer side of a new image. */
    private const val NEW_IMAGE_SIDE = 480.0

    /** The proportions of a new image when nobody knows those of its picture: 3 to 2. */
    private const val DEFAULT_IMAGE_ASPECT = 1.5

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
     * Everything that goes when [nodeId] is deleted: its subtree, and the elements that cannot stay
     * without it. Those are connectors that end on a removed element, loupes that target one and marks
     * on a removed text. A removed connector or loupe can take others with it, so this repeats until
     * nothing more goes.
     */
    private fun idsRemovedWith(slide: SlideSpec, nodeId: String): Set<String> {
        val removed = hashSetOf(nodeId)
        fun isOrphan(n: NodeSpec): Boolean {
            if (n.connector != null && (n.connector.from in removed || n.connector.to in removed)) return true
            if (n.loupe != null && n.loupe.target in removed) return true
            if (n.mark == null || n.mark.anchor !in removed) return false
            // A change build can move the mark to a text that stays: then the mark stays too.
            return n.builds.none { b -> b is Build.Change && changedMarkAnchor(b)?.let { it !in removed } == true }
        }
        fun visit(nodes: List<NodeSpec>, parentRemoved: Boolean) {
            for (n in nodes) {
                val gone = parentRemoved || n.id in removed || isOrphan(n)
                if (gone) removed += n.id
                visit(n.children, gone)
            }
        }
        do {
            val before = removed.size
            visit(slide.nodes, parentRemoved = false)
        } while (removed.size != before)
        return removed
    }

    /** The text a change build moves a mark to, or `null` when it leaves the anchor alone. */
    private fun changedMarkAnchor(change: Build.Change): String? =
        ((change.set["mark"] as? JsonObject)?.get("anchor") as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * [builds] without the connector ends and the mark texts they move to an element that [isGone].
     * The connector or mark then keeps what it had before. A left-over id would hide it on that step,
     * or join it to a later element that gets the same id.
     */
    private fun withoutLinksTo(builds: List<Build>, isGone: (String) -> Boolean): List<Build> =
        withoutMarkAnchors(builds.map { if (it is Build.Change) it.withoutConnectorEnds(isGone) else it }, isGone)

    /**
     * [builds] without the moves of a mark to a text that [isGone]. The `start` and `end` set while the
     * mark is on that text count its characters, so they go too. When a later build moves the mark to a
     * text that stays, that build takes over the range it inherited from them.
     */
    private fun withoutMarkAnchors(builds: List<Build>, isGone: (String) -> Boolean): List<Build> {
        val result = builds.toMutableList()
        // The range set while the mark is on a text that is gone; `null` while it is on another text.
        var goneRange: Map<String, JsonElement>? = null
        for (index in builds.indices.sortedBy { builds[it].beat }) {
            val change = builds[index] as? Build.Change ?: continue
            val mark = change.set["mark"] as? JsonObject ?: continue
            val anchor = changedMarkAnchor(change)
            val inherited = goneRange
            val kept: Map<String, JsonElement> = if (if (anchor != null) isGone(anchor) else inherited != null) {
                goneRange = inherited.orEmpty() + mark.filterKeys { it in MARK_RANGE_KEYS }
                mark.filterKeys { it != "anchor" && it !in MARK_RANGE_KEYS }
            } else {
                if (inherited == null) continue
                goneRange = null
                inherited + mark
            }
            result[index] = change.copy(
                set = JsonObject(if (kept.isEmpty()) change.set - "mark" else change.set + ("mark" to JsonObject(kept))),
            )
        }
        return result
    }

    /**
     * [mark], a copy that was made because its text was copied, without its moves to texts that are not among
     * [copyIds]. It would mark such a text a second time, over the mark that it was copied from.
     */
    private fun onCopiedTexts(mark: NodeSpec, copyIds: Collection<String>): NodeSpec =
        mark.copy(builds = withoutMarkAnchors(mark.builds) { it !in copyIds })

    /** The text of mark [markId] in [nodes] on the first step, or `null` when that mark is not there. */
    private fun markAnchorOf(nodes: List<NodeSpec>, markId: String): String? {
        for (node in nodes) {
            if (node.id == markId) return node.mark?.anchor
            markAnchorOf(node.children, markId)?.let { return it }
        }
        return null
    }

    private fun Build.Change.withoutConnectorEnds(isGone: (String) -> Boolean): Build.Change {
        val connector = set["connector"] as? JsonObject ?: return this
        val kept = connector.filterNot { (key, value) ->
            (key == "from" || key == "to") && (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(isGone) == true
        }
        if (kept.size == connector.size) return this
        return copy(set = JsonObject(if (kept.isEmpty()) set - "connector" else set + ("connector" to JsonObject(kept))))
    }

    fun deleteNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        removeReferences: Boolean,
    ): DeckDocument {
        val slide = requireNotNull(document.slides.firstOrNull { it.id == slideId }) { "Slide '$slideId' not found." }
        val removed = if (removeReferences) idsRemovedWith(slide, nodeId) else setOf(nodeId)
        val waits = BuildWaits(document, slideId)
        /** What build [index] of [node], which waits for a removed element, waits for now: see [BuildWaits.remaining]. */
        fun remainingAfter(node: NodeSpec, index: Int): String? =
            waits.target(BuildWaits.Place(node.id, index))?.let { gone -> waits.remaining(node.id, gone) { it.nodeId in removed } }?.after
        fun filterTree(nodes: List<NodeSpec>): List<NodeSpec> = nodes.mapNotNull { n ->
            if (n.id in removed) return@mapNotNull null
            val cleanedBuilds = if (removeReferences) {
                val unlinked = n.builds.mapIndexed { i, b ->
                    if (b.after?.substringBefore('#') in removed) b.withAfter(remainingAfter(n, i)) else b
                }
                withoutLinksTo(unlinked) { it in removed }
            } else {
                n.builds
            }
            val unlinkedNode = n.copy(builds = cleanedBuilds.map { it.withoutChildDelays(removed) })
            val cleaned = if (removeReferences) unlinkedNode.withoutParticleLinksTo { it in removed } else unlinkedNode
            cleaned.withChildren(filterTree(cleaned.children))
        }
        val nodes = filterTree(slide.nodes)
        val goneIds = collectAllNodeIds(slide.nodes) - collectAllNodeIds(nodes)
        val deleted = DeckStructureEdits.updateSlide(document, slideId) { it.copy(nodes = nodes) }.withoutSettingsOf(slideId, goneIds)
        // An element that waits for nothing now must not jump to an old manual start.
        return ManualStarts.withoutRevived(document, deleted, slideId)
    }

    fun duplicateNodes(
        document: DeckDocument,
        slideId: String,
        nodeIds: List<String>,
        offsetX: Double,
        offsetY: Double,
        reservedIds: Set<String> = emptySet(),
        drawnFrames: Map<String, FrameSpec> = emptyMap(),
    ): Pair<DeckDocument, List<String>> {
        if (nodeIds.isEmpty()) return document to emptyList()
        val marks = document.slides.firstOrNull { it.id == slideId }?.let { CopiedMarks.of(it, nodeIds) } ?: CopiedMarks.None
        val targetSet = nodeIds.toSet() + marks.ids
        val createdIds = ArrayList<String>(nodeIds.size)
        var copyIds: Map<String, String> = emptyMap()
        val takenIds = allNodeIds(document) + reservedIds
        val updated = DeckStructureEdits.updateSlide(document, slideId) { slide ->
            val usedIds = collectAllNodeIds(slide.nodes).toMutableSet()
            val combinedIdMap = HashMap<String, String>()
            val copiedRootIds = HashSet<String>()
            val markCopyIds = HashSet<String>()

            // In a container whose layout a later step changes, an aligned element moves with it: its copy stays aligned too.
            fun insertRawDuplicates(nodes: List<NodeSpec>, containerChanges: Boolean? = null): List<NodeSpec> {
                val out = ArrayList<NodeSpec>(nodes.size + nodeIds.size)
                for (n in nodes) {
                    if (n.id in targetSet) {
                        out += n
                        // Without a drawn position a row or a column places it, and its copy too.
                        val hasPosition = n.frame.explicitPosition != null
                        val staysAligned = !hasPosition && containerChanges == true
                        val byOffset = (staysAligned || losesPosition(n)) && (hasPosition || drawnFrames[n.id]?.x != null)
                        val placed = if (staysAligned) n else placedAsDrawn(n, drawnFrames)
                        val shifted = shiftCopy(placed, offsetX, offsetY, byOffset)
                        val (cloned, idMap) = cloneNodeSubtree(shifted, usedIds, takenIds)
                        combinedIdMap.putAll(idMap)
                        copiedRootIds += cloned.id
                        if (n.id in marks.ids) markCopyIds += cloned.id
                        out += cloned
                    } else {
                        out += n.withChildren(insertRawDuplicates(n.children, containerChanges ?: changesSize(n)))
                    }
                }
                return out
            }

            fun sanitizeCopies(nodes: List<NodeSpec>): List<NodeSpec> {
                val out = ArrayList<NodeSpec>(nodes.size)
                for (n in nodes) {
                    if (n.id in copiedRootIds) {
                        val sanitized = sanitizeClonedBuilds(n, combinedIdMap, validExternalIds = usedIds, startsAfterOther = { true })
                        if (sanitized != null) {
                            if (n.id in markCopyIds) {
                                out += onCopiedTexts(sanitized, combinedIdMap.values)
                            } else {
                                createdIds += sanitized.id
                                out += sanitized
                            }
                        }
                    } else {
                        val children = sanitizeCopies(n.children)
                        val copiesHere = combinedIdMap.filterValues { copy -> children.any { it.id == copy } }
                        out += n.copy(builds = n.builds.map { it.withCopiedChildDelays(copiesHere) }).withChildren(children)
                    }
                }
                return out
            }

            val rawWithDuplicates = insertRawDuplicates(slide.nodes)
            if (copiedRootIds.isEmpty()) error("None of nodes $nodeIds found on slide '$slideId'.")
            val nextNodes = sanitizeCopies(rawWithDuplicates)
            val nextIds = collectAllNodeIds(nextNodes)
            copyIds = combinedIdMap.filterValues { it in nextIds }
            slide.copy(
                nodes = nextNodes,
                beats = slide.beats.map { beat -> beat.copy(stagger = beat.stagger?.withCopiedDelays(copyIds)) },
            )
        }
        val withLoops = updated.copy(
            loopPeriodsMs = updated.loopPeriodsMs + updated.loopPeriodsMs.copiedLoops(slideId, slideId) { copyIds[it] },
            loopConfigs = updated.loopConfigs + updated.loopConfigs.copiedLoops(slideId, slideId) { copyIds[it] },
        )
        return withLoops to createdIds
    }

    fun insertNode(
        document: DeckDocument,
        slideId: String,
        kind: InsertElementKind,
        centerX: Double?,
        centerY: Double?,
        imageSrc: String?,
        reservedIds: Set<String>,
        imageAspect: Double?,
    ): Pair<DeckDocument, String> {
        val resolvedImageSrc = if (kind == InsertElementKind.Image) {
            requireNotNull(imageSrc?.trim()?.takeIf { it.isNotEmpty() }) {
                "InsertElementKind.Image requires a non-blank imageSrc."
            }
        } else {
            null
        }
        val (imageWidth, imageHeight) = newImageSize(imageAspect, document.stage)
        var createdId = ""
        val updated = DeckStructureEdits.updateSlide(document, slideId) { slide ->
            val usedIds = allNodeIds(document) + reservedIds
            val prefix = when (kind) {
                InsertElementKind.Text -> "text"
                InsertElementKind.Shape -> "shape"
                InsertElementKind.Image -> "image"
            }
            val id = nextUniqueId(prefix, usedIds)
            createdId = id
            val stageX = centerX ?: (document.stage.width / 2.0)
            val stageY = centerY ?: (document.stage.height / 2.0)
            fun nodeAt(cx: Double, cy: Double) = when (kind) {
                InsertElementKind.Text -> NodeSpec(
                    id = id,
                    frame = FrameSpec(x = snapToHalf(cx - 240.0), y = snapToHalf(cy - 40.0), w = 480.0),
                    text = TextPayload(value = RichTextValue.Plain("New text"), style = "body", layout = TextLayouts.BOX),
                )
                InsertElementKind.Shape -> NodeSpec(
                    id = id,
                    frame = FrameSpec(x = snapToHalf(cx - 140.0), y = snapToHalf(cy - 90.0), w = 280.0, h = 180.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 12.0),
                )
                InsertElementKind.Image -> NodeSpec(
                    id = id,
                    frame = FrameSpec(snapToHalf(cx - imageWidth / 2), snapToHalf(cy - imageHeight / 2), imageWidth, imageHeight),
                    image = ImagePayload(src = resolvedImageSrc!!, fit = "contain"),
                )
            }
            val centered = nodeAt(stageX, stageY)
            // An element inserted at a point stays there.
            val node = if (centerX != null || centerY != null) {
                centered
            } else {
                firstFreePlace(centered, slide.nodes, document.stage) { shift -> nodeAt(stageX + shift, stageY + shift) }
            }
            slide.copy(nodes = slide.nodes + node)
        }
        return updated to createdId
    }

    /**
     * The width and height of a new image with these proportions ([aspect] is the width divided by the height).
     * The longer side is [NEW_IMAGE_SIDE], or less on a small [stage]. An extreme picture keeps a side that can
     * still be grabbed.
     */
    private fun newImageSize(aspect: Double?, stage: StageSize): Pair<Double, Double> {
        val ratio = aspect?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_IMAGE_ASPECT
        val maxWidth = minOf(NEW_IMAGE_SIDE, stage.width.toDouble())
        val maxHeight = minOf(NEW_IMAGE_SIDE, stage.height.toDouble())
        val width = minOf(maxWidth, maxHeight * ratio).coerceAtLeast(INSERT_SHIFT)
        val height = minOf(maxHeight, maxWidth / ratio).coerceAtLeast(INSERT_SHIFT)
        return snapToHalf(width) to snapToHalf(height)
    }

    /**
     * [centered], or its first shifted copy that has no element of [nodes] at exactly its position, so that
     * elements inserted in a row do not cover each other. It is [centered] again when the next place is off the stage.
     */
    private fun firstFreePlace(centered: NodeSpec, nodes: List<NodeSpec>, stage: StageSize, shifted: (Double) -> NodeSpec): NodeSpec {
        val taken = nodes.mapTo(HashSet()) { it.frame.explicitPosition }
        return generateSequence(0) { it + 1 }
            .map { shifted(it * INSERT_SHIFT) }
            .takeWhile { it.isOnStage(stage) }
            .firstOrNull { it.frame.explicitPosition !in taken }
            ?: centered
    }

    private fun NodeSpec.isOnStage(stage: StageSize): Boolean {
        val frame = frame ?: return false
        val right = (frame.x ?: 0.0) + (frame.w ?: 0.0)
        val bottom = (frame.y ?: 0.0) + (frame.h ?: NEW_TEXT_HEIGHT)
        return right <= stage.width && bottom <= stage.height
    }

    fun insertNode(
        document: DeckDocument,
        slideId: String,
        node: NodeSpec,
        index: Int?,
    ): DeckDocument = DeckStructureEdits.updateSlide(document, slideId) { slide ->
        val usedIds = collectAllNodeIds(slide.nodes)
        require(node.id !in usedIds) { "Node id '${node.id}' already exists on slide '$slideId'." }
        val next = slide.nodes.toMutableList().apply {
            val pos = index?.coerceIn(0, size) ?: size
            add(pos, node)
        }
        slide.copy(nodes = next)
    }

    /**
     * How far paste number [paste] of [nodes] goes, from [firstPaste], the number of the first one. Each paste
     * goes one step right and down. Without room for that on one side, the copies go left or up there. The
     * copies start again from the first place when the next one would show less than [INSERT_SHIFT] of an
     * element. An element that is beside the slide already does not count.
     */
    fun pasteShift(
        document: DeckDocument,
        slideId: String,
        nodes: List<NodeSpec>,
        drawnFrames: Map<String, FrameSpec>,
        targetBeat: Int,
        paste: Int,
        firstPaste: Int,
    ): Vec2 {
        val maxBeat = document.slides.first { it.id == slideId }.beats.lastIndex.coerceAtLeast(0)
        val stage = document.stage
        val shown = shownFrames(nodes.map { placedAsDrawn(it, drawnFrames) }, drawnFrames, stage, maxBeat, targetBeat).map { frame ->
            val x = frame.x ?: 0.0
            val y = frame.y ?: 0.0
            x..x + (frame.w ?: 0.0) to y..y + (frame.h ?: 0.0)
        }.filter { (x, y) -> x.start < stage.width && x.endInclusive >= 0.0 && y.start < stage.height && y.endInclusive >= 0.0 }
        if (shown.isEmpty()) return Vec2(paste * INSERT_SHIFT, paste * INSERT_SHIFT)
        val across = pasteRun(shown.map { it.first }, stage.width.toDouble())
        val down = pasteRun(shown.map { it.second }, stage.height.toDouble())
        val lastPaste = listOf(across, down).filter { it.hasRoom }.minOfOrNull { it.steps } ?: 1
        val step = if (paste <= lastPaste) paste else firstPaste + (paste - firstPaste) % (lastPaste - firstPaste + 1)
        return Vec2(across.shift(step), down.shift(step))
    }

    /** The way that copies go along one side of the slide: [direction] is 1, -1, or 0 to stay. */
    private class PasteRun(private val direction: Int, val steps: Int, val hasRoom: Boolean) {
        fun shift(step: Int): Double = direction * minOf(step, steps) * INSERT_SHIFT
    }

    /**
     * Forward if every one of [spans] keeps [INSERT_SHIFT] on the slide after a step, otherwise back. Without
     * room for either, one step the way that still shows a part of each, or none.
     */
    private fun pasteRun(spans: List<ClosedFloatingPointRange<Double>>, slideSize: Double): PasteRun {
        val roomForward = spans.minOf { slideSize - it.start }
        val roomBack = spans.minOf { it.endInclusive }
        fun steps(room: Double) = (room / INSERT_SHIFT).toInt() - 1
        return when {
            steps(roomForward) >= 1 -> PasteRun(1, steps(roomForward), hasRoom = true)
            steps(roomBack) >= 1 -> PasteRun(-1, steps(roomBack), hasRoom = true)
            roomForward > INSERT_SHIFT -> PasteRun(1, 1, hasRoom = false)
            roomBack > INSERT_SHIFT -> PasteRun(-1, 1, hasRoom = false)
            else -> PasteRun(0, 0, hasRoom = false)
        }
    }

    /** Where [nodes] are on [targetBeat]: an element can move on a later step, and the author sees this one. */
    private fun shownFrames(
        nodes: List<NodeSpec>,
        drawnFrames: Map<String, FrameSpec>,
        stage: StageSize,
        maxBeat: Int,
        targetBeat: Int,
    ): List<FrameSpec> = nodes.mapNotNull { node ->
        val shown = JsonMergePatch.resolveNodeAtBeat(clampBuildsToBeatRange(node, maxBeat), targetBeat)
        pastedFrame(shown, drawnFrames[node.id], stage)
    }

    fun insertCopiedNodes(
        document: DeckDocument,
        slideId: String,
        nodes: List<NodeSpec>,
        offsetX: Double,
        offsetY: Double,
        targetStagePoint: Pair<Double, Double>?,
        sourceSlideId: String,
        reservedIds: Set<String>,
        keepReservedIds: Boolean,
        targetBeat: Int,
        drawnFrames: Map<String, FrameSpec>,
        settings: CopiedNodeSettings,
        markIds: Set<String>,
    ): Pair<DeckDocument, List<String>> {
        if (nodes.isEmpty()) return document to emptyList()
        val createdIds = ArrayList<String>(nodes.size)
        var copyIds: Map<String, String> = emptyMap()
        var lastStep = 0
        val takenIds = allNodeIds(document) + reservedIds
        val updated = DeckStructureEdits.updateSlide(document, slideId) { slide ->
            val usedIds = collectAllNodeIds(slide.nodes).toMutableSet()
            val usedMatches = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).mapNotNullTo(HashSet()) { it.node.match }
            val identity = when {
                keepReservedIds -> CopyIdentity.Back
                sourceSlideId != slideId -> CopyIdentity.OnOtherSlide(reservedIds, usedMatches)
                else -> CopyIdentity.New
            }
            val maxBeat = slide.beats.lastIndex.coerceAtLeast(0)
            val placedNodes = nodes.map { placedAsDrawn(it, drawnFrames) }
            val (dx, dy) = if (targetStagePoint != null) {
                val framed = shownFrames(placedNodes, drawnFrames, document.stage, maxBeat, targetBeat)
                if (framed.isNotEmpty()) {
                    val minX = framed.minOf { it.x ?: 0.0 }
                    val minY = framed.minOf { it.y ?: 0.0 }
                    val maxX = framed.maxOf { (it.x ?: 0.0) + (it.w ?: 240.0) }
                    val maxY = framed.maxOf { (it.y ?: 0.0) + (it.h ?: 64.0) }
                    val groupCx = (minX + maxX) / 2.0
                    val groupCy = (minY + maxY) / 2.0
                    (targetStagePoint.first - groupCx) to (targetStagePoint.second - groupCy)
                } else {
                    offsetX to offsetY
                }
            } else {
                offsetX to offsetY
            }
            val combinedIdMap = HashMap<String, String>()
            // A paste that moves nothing, onto another slide, leaves an aligned element aligned.
            val clonedRaw = (if (dx == 0.0 && dy == 0.0) nodes else placedNodes).map { original ->
                val hasPosition = original.frame.explicitPosition != null
                val byOffset = if (hasPosition) losesPosition(original) else original.id in drawnFrames
                val (cloned, map) = cloneNodeSubtree(shiftCopy(original, dx, dy, byOffset), usedIds, takenIds, identity)
                combinedIdMap.putAll(map)
                cloned
            }
            // A mark that a cut left on the slide draws on its text again when the text gets its own id back.
            val marksStillThere = nodes.filter { node ->
                val anchor = node.mark?.anchor ?: return@filter false
                node.id in markIds && combinedIdMap[anchor] == anchor && markAnchorOf(slide.nodes, node.id) == anchor
            }.mapTo(HashSet()) { it.id }
            combinedIdMap.keys.removeAll(marksStillThere)
            // Builds of later steps join the last one here. What waits for an element there still waits for the same build.
            val pinning = DeckStructureEdits.computeBeatMergePinning(nodes.filter { it.id !in marksStillThere }, maxBeat) { node, build ->
                build.beat > maxBeat && clampedBuild(node, build, maxBeat) != null
            }
            val originalIds = combinedIdMap.entries.associate { (original, copy) -> copy to original }
            fun pinned(copy: NodeSpec): NodeSpec =
                copy.copy(builds = pinning.buildsOf(copy, originalIds[copy.id] ?: copy.id)).withChildren(copy.children.map(::pinned))
            // The slide can have changed since the copy: the animation that a build waited for can be gone or on another step.
            val onSlide = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).associate { it.node.id to it.node }
            fun waitsOnSlide(build: Build): Boolean {
                val after = build.after ?: return false
                val target = onSlide[after.substringBefore('#')] ?: return false
                return target.builds.withIndex().any { (index, other) ->
                    ('#' !in after || other.id == after.substringAfter('#')) && SegmentPlanner.isPlannedOn(target, index, build.beat, maxBeat)
                }
            }
            val pasted = clonedRaw.mapIndexedNotNull { index, cloned ->
                if (nodes[index].id in marksStillThere) return@mapIndexedNotNull null
                val clampedBuilds = clampBuildsToBeatRange(pinned(cloned), maxBeat)
                val sanitized = sanitizeClonedBuilds(
                    clampedBuilds,
                    combinedIdMap,
                    validExternalIds = usedIds,
                    startsAfterOther = { sourceSlideId == slideId && waitsOnSlide(it) },
                )
                if (sanitized != null && nodes[index].id in markIds) {
                    onCopiedTexts(sanitized, combinedIdMap.values)
                } else {
                    if (sanitized != null) createdIds += sanitized.id
                    sanitized
                }
            }
            val pastedIds = collectAllNodeIds(pasted)
            copyIds = combinedIdMap.filterValues { it in pastedIds }
            lastStep = maxBeat
            val starts = settings.startsByStep(nodes, pasted, copyIds, maxBeat)
            slide.copy(
                nodes = slide.nodes + pasted,
                beats = slide.beats.mapIndexed { step, beat -> beat.withManualDelays(starts[step].orEmpty()) },
            )
        }
        // Code changes of later steps can now share the last one.
        val folded = MergedCodeChanges.fold(updated, slideId, lastStep)
        val withLoops = settings.addLoopsTo(folded, slideId, copyIds, lastStep)
        if (!keepReservedIds) return withLoops to createdIds
        return settings.putBackOn(withLoops, copyIds.filter { (old, new) -> old == new }.keys) to createdIds
    }

    fun insertSlide(
        document: DeckDocument,
        afterSlideId: String?,
        title: String?,
        reservedIds: Set<String>,
    ): Pair<DeckDocument, String> {
        val usedSlideIds = document.slides.mapTo(HashSet(reservedIds)) { it.id }
        val newSlideId = nextUniqueId("slide", usedSlideIds)
        val newSlide = SlideSpec(
            id = newSlideId,
            title = title,
            beats = listOf(BeatSpec()),
            nodes = emptyList(),
        )
        val insertIdx = if (afterSlideId != null) {
            val found = document.slides.indexOfFirst { it.id == afterSlideId }
            if (found >= 0) found + 1 else document.slides.size
        } else {
            document.slides.size
        }
        val nextSlides = document.slides.toMutableList().apply { add(insertIdx, newSlide) }
        return SectionZoomOuts.follow(before = document, after = document.copy(slides = nextSlides)) to newSlideId
    }

    fun stepNodes(
        document: DeckDocument,
        slideId: String,
        nodeIds: Set<String>,
        forward: Boolean,
        isShown: (NodeSpec) -> Boolean,
    ): DeckDocument {
        if (nodeIds.isEmpty()) return document
        return DeckStructureEdits.updateSlide(document, slideId) { slide ->
            fun reorder(nodes: List<NodeSpec>): List<NodeSpec> {
                val list = nodes.map { it.withChildren(reorder(it.children)) }.toMutableList()
                // From the end it moves to, so a group of selected nodes moves on together.
                for (i in if (forward) list.indices.reversed() else list.indices) {
                    stepTarget(list, i, nodeIds, forward, isShown)?.let { list.add(it, list.removeAt(i)) }
                }
                return list
            }
            slide.copy(nodes = reorder(slide.nodes))
        }
    }

    fun canStepNodes(nodes: List<NodeSpec>, nodeIds: Set<String>, forward: Boolean, isShown: (NodeSpec) -> Boolean): Boolean =
        nodes.indices.any { stepTarget(nodes, it, nodeIds, forward, isShown) != null } ||
            nodes.any { canStepNodes(it.children, nodeIds, forward, isShown) }

    /**
     * The index of the sibling that the node at [index] moves past, or `null` when it stays: it isn't in
     * [nodeIds], or no sibling is left on that side before the next selected one. A shown node passes over
     * the hidden siblings on its way. A hidden node moves past any sibling, because nothing on the stage
     * tells which one it should pass.
     */
    private fun stepTarget(
        siblings: List<NodeSpec>,
        index: Int,
        nodeIds: Set<String>,
        forward: Boolean,
        isShown: (NodeSpec) -> Boolean,
    ): Int? {
        val node = siblings[index]
        if (node.id !in nodeIds) return null
        val shown = isShown(node)
        val ahead = if (forward) index + 1..siblings.lastIndex else index - 1 downTo 0
        val next = ahead.firstOrNull { siblings[it].id in nodeIds || !shown || isShown(siblings[it]) } ?: return null
        return next.takeIf { siblings[it].id !in nodeIds }
    }

    /** Moves every node in [nodeIds] to the end of its parent node list (on top), keeping their order. */
    fun bringNodesToFront(document: DeckDocument, slideId: String, nodeIds: Set<String>): DeckDocument =
        partitionNodes(document, slideId, nodeIds, selectedFirst = false)

    /** Moves every node in [nodeIds] to the start of its parent node list (at the back), keeping their order. */
    fun sendNodesToBack(document: DeckDocument, slideId: String, nodeIds: Set<String>): DeckDocument =
        partitionNodes(document, slideId, nodeIds, selectedFirst = true)

    private fun partitionNodes(
        document: DeckDocument,
        slideId: String,
        nodeIds: Set<String>,
        selectedFirst: Boolean,
    ): DeckDocument {
        if (nodeIds.isEmpty()) return document
        return DeckStructureEdits.updateSlide(document, slideId) { slide ->
            fun reorder(nodes: List<NodeSpec>): List<NodeSpec> {
                val (selected, others) = nodes.map { it.withChildren(reorder(it.children)) }.partition { it.id in nodeIds }
                return if (selectedFirst) selected + others else others + selected
            }
            slide.copy(nodes = reorder(slide.nodes))
        }
    }

    private fun collectAllNodeIds(nodes: List<NodeSpec>): Set<String> {
        val ids = HashSet<String>()
        fun visit(list: List<NodeSpec>) {
            for (n in list) {
                ids += n.id
                if (n.children.isNotEmpty()) visit(n.children)
            }
        }
        visit(nodes)
        return ids
    }

    internal fun nextUniqueId(basePrefix: String, usedIds: Set<String>): String =
        generateSequence(1) { it + 1 }
            .map { "$basePrefix-$it" }
            .first { it !in usedIds }

    /** The ids of all elements in [document]. A new element that takes none of them pairs with nothing in Magic Move. */
    internal fun allNodeIds(document: DeckDocument): Set<String> = document.slides.flatMapTo(HashSet()) { collectAllNodeIds(it.nodes) }

    /** Which copies keep the id and the `match` key of their original, and so pair with the same elements in Magic Move. */
    private sealed interface CopyIdentity {
        /** A copy next to its original is a new element. */
        data object New : CopyIdentity

        /** Cut elements that go back on their slide are the same elements. */
        data object Back : CopyIdentity

        /**
         * A copy on another slide pairs with its original. It takes none of [reservedIds], and none of
         * [usedMatches], the keys that the slide has already.
         */
        class OnOtherSlide(val reservedIds: Set<String>, val usedMatches: Set<String>) : CopyIdentity
    }

    /** The first free copy id for [sourceId], added to [usedIds]. It is none of [takenIds]. */
    private fun nextCopyNodeId(sourceId: String, usedIds: MutableSet<String>, takenIds: Set<String>): String {
        val stripped = sourceId.replace(Regex("-copy(?:-\\d+)?$"), "")
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) "$stripped-copy" else "$stripped-copy-$it" }
            .first { it !in takenIds && usedIds.add(it) }
    }

    private fun cloneNodeSubtree(
        node: NodeSpec,
        usedIds: MutableSet<String>,
        takenIds: Set<String>,
        identity: CopyIdentity = CopyIdentity.New,
    ): Pair<NodeSpec, Map<String, String>> {
        val idMap = HashMap<String, String>()
        fun clone(n: NodeSpec): NodeSpec {
            val keepsId = when (identity) {
                CopyIdentity.New -> false
                CopyIdentity.Back -> true
                is CopyIdentity.OnOtherSlide -> n.id !in identity.reservedIds
            }
            val newId = if (keepsId && usedIds.add(n.id)) n.id else nextCopyNodeId(n.id, usedIds, takenIds)
            idMap[n.id] = newId
            val keepsMatch = when (identity) {
                CopyIdentity.New -> false
                CopyIdentity.Back -> newId == n.id
                is CopyIdentity.OnOtherSlide -> n.match !in identity.usedMatches
            }
            return n.copy(id = newId, match = n.match.takeIf { keepsMatch }).withChildren(n.children.map(::clone))
        }
        return clone(node) to idMap
    }

    /**
     * [node] with the box it is drawn in, when its parent places it by its `align`. Without a size of its
     * own, an element at a position gets less room than an aligned one, so its text could wrap differently.
     */
    private fun placedAsDrawn(node: NodeSpec, drawnFrames: Map<String, FrameSpec>): NodeSpec {
        val drawn = drawnFrames[node.id]
        if (drawn?.x == null || drawn.y == null || node.frame.explicitPosition != null || losesPosition(node)) return node
        val frame = node.frame ?: FrameSpec()
        // A text box follows its text.
        val keepsWidth = !node.isWidthlessTextBox
        val keepsHeight = keepsWidth && node.text?.isTextBox != true
        return node.copy(
            frame = frame.copy(
                x = drawn.x,
                y = drawn.y,
                w = frame.w ?: drawn.w.takeIf { keepsWidth },
                h = frame.h ?: drawn.h.takeIf { keepsHeight },
            ),
        )
    }

    /**
     * Whether a position does not place [node] on every step: a later step changes the `align` that places it
     * or the size that is aligned, or takes its position away. A position alone would then stop a move, or
     * would not last. An aligned row or column can also be cut at a position, see [hugsAlignedContent].
     */
    private fun losesPosition(node: NodeSpec): Boolean {
        val isAligned = node.frame.explicitPosition == null
        if (hugsAlignedContent(node)) return true
        if (isAligned && changesSize(node, withContent = !fillsRoom(node))) return true
        return node.builds.any { build ->
            val set = (build as? Build.Change)?.set ?: return@any false
            val frame = set["frame"]
            val removesPosition = frame is JsonNull || (frame as? JsonObject)?.let { it["x"] is JsonNull || it["y"] is JsonNull } == true
            removesPosition || (isAligned && "align" in set)
        }
    }

    /**
     * Whether [node] is an aligned row or column that is as high as its content. At a position it could only
     * be as high as the room below that position, so its content could be cut.
     */
    private fun hugsAlignedContent(node: NodeSpec): Boolean =
        node.frame.explicitPosition == null && node.frame?.h == null && node.children.isNotEmpty() && !fillsRoom(node)

    /** A stack and a loupe fill the room they get, whatever is in them. */
    private fun fillsRoom(node: NodeSpec): Boolean = node.stack != null || node.loupe != null

    /**
     * Where a pasted node is drawn on the slide, as [shown] on one step. Its `align` counts on the [stage],
     * because a paste always goes on the slide itself. [drawn] has its measured size.
     */
    private fun pastedFrame(shown: NodeSpec, drawn: FrameSpec?, stage: StageSize): FrameSpec? {
        val width = shown.frame?.w ?: drawn?.w
        val height = shown.layoutFrameHeight ?: drawn?.h ?: shown.frame?.h
        val position = shown.frame.explicitPosition
        if (position == null && drawn == null) return shown.frame?.copy(w = width, h = height)
        val place = position ?: parseBoxAlignment(shown.align)
            .align(IntSize.Zero, IntSize((stage.width - (width ?: 0.0)).roundToInt(), (stage.height - (height ?: 0.0)).roundToInt()), LayoutDirection.Ltr)
            .let { Vec2(it.x.toDouble(), it.y.toDouble()) }
        return FrameSpec(x = place.x + (shown.offset?.x ?: 0.0), y = place.y + (shown.offset?.y ?: 0.0), w = width, h = height)
    }

    /**
     * [node], which is copied, moved by ([dx], [dy]) on every step. [byOffset] moves it with its `offset`, which
     * works whatever places it. Otherwise its position moves. The lenses in it move as far, because the anchor
     * of a lens is a point on the slide.
     */
    private fun shiftCopy(node: NodeSpec, dx: Double, dy: Double, byOffset: Boolean): NodeSpec {
        if (dx == 0.0 && dy == 0.0) return node
        if (byOffset) return shiftLoupeAnchors(shiftOffset(node, dx, dy), dx, dy)
        // Without a position a row or a column places the copy, so it does not move by this distance.
        val byX = if (node.frame?.x != null) dx else 0.0
        val byY = if (node.frame?.y != null) dy else 0.0
        return shiftLoupeAnchors(offsetNodeFrame(node, dx, dy), byX, byY)
    }

    /** [point], the `x` and `y` that a build sets, moved by ([dx], [dy]). */
    private fun shifted(point: JsonObject, dx: Double, dy: Double): JsonObject = JsonObject(
        point.mapValues { (key, value) ->
            val by = when (key) {
                "x" -> dx
                "y" -> dy
                else -> null
            }
            val number = (value as? JsonPrimitive)?.doubleOrNull
            if (by != null && number != null) JsonPrimitive(snapToHalf(number + by)) else value
        },
    )

    /** Moves the anchor of each glass loupe in [node], on every step that sets one. */
    private fun shiftLoupeAnchors(node: NodeSpec, dx: Double, dy: Double): NodeSpec {
        if (dx == 0.0 && dy == 0.0) return node
        val loupe = node.loupe ?: return node.withChildren(node.children.map { shiftLoupeAnchors(it, dx, dy) })
        val builds = node.builds.map { build ->
            val patch = (build as? Build.Change)?.set?.get("loupe") as? JsonObject
            val anchor = patch?.get("anchor") as? JsonObject ?: return@map build
            build.copy(set = JsonObject(build.set + ("loupe" to JsonObject(patch + ("anchor" to shifted(anchor, dx, dy))))))
        }
        val anchor = loupe.anchor?.let { Vec2(snapToHalf(it.x + dx), snapToHalf(it.y + dy)) }
        return node.copy(loupe = loupe.copy(anchor = anchor), builds = builds)
            .withChildren(node.children.map { shiftLoupeAnchors(it, dx, dy) })
    }

    private fun shiftOffset(node: NodeSpec, dx: Double, dy: Double): NodeSpec =
        node.copy(
            offset = Vec2(snapToHalf((node.offset?.x ?: 0.0) + dx), snapToHalf((node.offset?.y ?: 0.0) + dy)),
            builds = node.builds.map { build ->
                val offset = (build as? Build.Change)?.set?.get("offset") ?: return@map build
                val moved = when (offset) {
                    is JsonObject -> shifted(offset, dx, dy)
                    // A step that takes the offset away would put the copy where the original is.
                    is JsonNull -> JsonObject(mapOf("x" to JsonPrimitive(snapToHalf(dx)), "y" to JsonPrimitive(snapToHalf(dy))))
                    else -> return@map build
                }
                build.copy(set = JsonObject(build.set + ("offset" to moved)))
            },
        )

    /** Whether a later step can give [node] another size, by its frame or, [withContent], by what is in it. */
    private fun changesSize(node: NodeSpec, withContent: Boolean = true): Boolean =
        node.builds.any { it is Build.Change && ("frame" in it.set || (withContent && changesContentSize(node, it))) } ||
            (withContent && node.children.any { changesSize(it) })

    /** Whether [change] sets more of the content of [node] than what leaves its size alone, such as a text colour. */
    private fun changesContentSize(node: NodeSpec, change: Build.Change): Boolean {
        val patch = change.set[node.kind?.payloadKey ?: return false] ?: return false
        return (patch as? JsonObject)?.keys?.all { it in SIZE_NEUTRAL_KEYS } != true
    }

    private val SIZE_NEUTRAL_KEYS = setOf("color", "verticalAlign", "morph")

    internal fun offsetNodeFrame(node: NodeSpec, dx: Double, dy: Double): NodeSpec {
        if (dx == 0.0 && dy == 0.0) return node
        val nextFrame = node.frame?.let { f ->
            f.copy(
                x = f.x?.let { snapToHalf(it + dx) },
                y = f.y?.let { snapToHalf(it + dy) },
            )
        }
        val nextBuilds = node.builds.map { b ->
            val change = b as? Build.Change ?: return@map b
            val rawFrame = change.set["frame"] as? JsonObject ?: return@map b
            val hasX = (rawFrame["x"] as? JsonPrimitive)?.doubleOrNull != null
            val hasY = (rawFrame["y"] as? JsonPrimitive)?.doubleOrNull != null
            if (!hasX && !hasY) return@map b
            val shiftedFrame = buildJsonObject {
                for ((k, v) in rawFrame) {
                    val num = (v as? JsonPrimitive)?.doubleOrNull
                    when {
                        k == "x" && num != null -> put("x", JsonPrimitive(snapToHalf(num + dx)))
                        k == "y" && num != null -> put("y", JsonPrimitive(snapToHalf(num + dy)))
                        else -> put(k, v)
                    }
                }
            }
            change.copy(
                set = buildJsonObject {
                    for ((k, v) in change.set) {
                        put(k, if (k == "frame") shiftedFrame else v)
                    }
                },
            )
        }
        return node.copy(frame = nextFrame, builds = nextBuilds)
    }

    /**
     * Fits a pasted [node] to a slide whose last build step is [maxBeat]. Builds on a step the slide
     * has stay as they are. Later ones move to the last step, but on a slide with one step only
     * build-ins, clip playback and simulation builds move: the others would change how it starts.
     * A late build-out also goes when the element builds in on the last step: it would never show.
     */
    private fun clampBuildsToBeatRange(node: NodeSpec, maxBeat: Int): NodeSpec {
        val clampedBuilds = keptBuilds(node, maxBeat).mapNotNull { clampedBuild(node, it.value, maxBeat) }
        // A track on a step the slide does not have is a load error, which would refuse the whole paste.
        val specimen = node.specimen?.let { s ->
            s.copy(tracks = s.tracks.mapValues { (_, track) -> track.copy(beat = track.beat?.coerceIn(0, maxBeat)) })
        }
        return node.copy(builds = clampedBuilds, specimen = specimen).withChildren(
            node.children.map { clampBuildsToBeatRange(it, maxBeat) },
        )
    }

    /**
     * The builds of [node] that [clampBuildsToBeatRange] keeps, each with its index in [node], in their new
     * order. A deck file can list a later step first. Builds that meet on the last step play in list order,
     * so they are put in the order of their steps first.
     */
    internal fun keptBuilds(node: NodeSpec, maxBeat: Int): List<IndexedValue<Build>> {
        val builds = node.builds.withIndex().toList()
        val ordered = if (node.builds.any { it.beat > maxBeat }) builds.sortedBy { it.value.beat } else builds
        return ordered.filter { clampedBuild(node, it.value, maxBeat) != null }
    }

    /** [build] of [node] as [clampBuildsToBeatRange] keeps it, or `null` when it goes. */
    private fun clampedBuild(node: NodeSpec, build: Build, maxBeat: Int): Build? {
        val clampedBeat = build.beat.coerceIn(0, maxBeat)
        return when {
            clampedBeat == build.beat -> build
            clampedBeat == 0 && build !is Build.Enter && build !is Build.Playback && build !is Build.Sim -> null
            build is Build.Exit && node.builds.any { it is Build.Enter && it.beat >= maxBeat } -> null
            else -> build.withBeat(clampedBeat).withAfter(null)
        }
    }

    /**
     * Points the references of a copied [node] at the copies in [idMap]. A build for which [startsAfterOther]
     * is true may also start after an element that was not copied. On another slide none may: an element
     * there with the same id is a different one.
     */
    private fun sanitizeClonedBuilds(
        node: NodeSpec,
        idMap: Map<String, String>,
        validExternalIds: Set<String>,
        startsAfterOther: (Build) -> Boolean,
    ): NodeSpec? {
        fun remapAfter(build: Build): String? {
            val after = build.after ?: return null
            val hash = after.indexOf('#')
            val targetNode = if (hash >= 0) after.substring(0, hash) else after
            val buildSuffix = if (hash >= 0) after.substring(hash) else ""
            val mapped = idMap[targetNode]
            if (mapped != null) return "$mapped$buildSuffix"
            return if (targetNode in validExternalIds && startsAfterOther(build)) after else null
        }

        val cleanedChildren = node.children.mapNotNull { sanitizeClonedBuilds(it, idMap, validExternalIds, startsAfterOther) }
        val remappedBuilds = node.builds.map { b ->
            val linked = b.withAfter(remapAfter(b)).remapChildStaggerIds(idMap)
            // A change build can set a connector end, a mark's text or a particle target on a later step.
            if (linked is Build.Change) linked.copy(set = DeckSlideEdits.remapIdReferences(linked.set, node = { idMap[it] })) else linked
        }
        // An end or a text that was not copied, and is not on this slide, would hide the copy on that step.
        val cleanedBuilds = withoutLinksTo(remappedBuilds) { it !in validExternalIds }
        val cleanedLoupe = node.loupe?.let { l ->
            val resolvedTarget = idMap[l.target] ?: l.target
            val childIds = collectAllNodeIds(cleanedChildren)
            if (resolvedTarget !in validExternalIds || resolvedTarget !in childIds) return null
            l.copy(target = resolvedTarget)
        }
        val cleanedConn = node.connector?.let { c ->
            val resolvedFrom = idMap[c.from] ?: c.from
            val resolvedTo = idMap[c.to] ?: c.to
            if (resolvedFrom !in validExternalIds || resolvedTo !in validExternalIds) return null
            c.copy(from = resolvedFrom, to = resolvedTo)
        }
        val cleanedMark = node.mark?.let { m ->
            val resolvedAnchor = idMap[m.anchor] ?: m.anchor
            if (resolvedAnchor !in validExternalIds) return null
            m.copy(anchor = resolvedAnchor)
        }
        return node.copy(
            builds = cleanedBuilds,
            loupe = cleanedLoupe,
            connector = cleanedConn,
            mark = cleanedMark,
            particles = node.particles?.remapNodeIds(idMap),
        ).withoutParticleLinksTo { it !in validExternalIds }.withChildren(cleanedChildren)
    }

    private fun snapToHalf(value: Double): Double = kotlin.math.round(value * 2.0) / 2.0
}
