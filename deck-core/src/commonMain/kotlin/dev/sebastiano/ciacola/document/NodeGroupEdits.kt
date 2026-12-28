package dev.sebastiano.ciacola.document

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Puts elements into a group and takes them out again. A group is a `stack` with a position, a size and
 * its children, and nothing else.
 *
 * Both edits keep every element where it is on every step. They return `null` when they cannot promise
 * that, so a caller can ask [canGroup] and [canUngroup] before it offers them.
 */
object NodeGroupEdits {

    /** The effects that draw a connector the same way in a group: they do not use the size of its frame. */
    private val SIZELESS_EFFECTS = setOf("appear", "dissolve", "lineDraw", "draw", "erase")

    /** The effects that do not move an element. */
    private val STILL_EFFECTS = setOf("appear", "dissolve")

    /** The keys of a change that move an element or its outline. */
    private val PLACE_KEYS = setOf("frame", "offset", "rotation", "scale", "origin")

    /** Whether [group] can put [nodeIds] into a new group. */
    fun canGroup(document: DeckDocument, slideId: String, nodeIds: Set<String>, drawnFrames: Map<String, FrameSpec> = emptyMap()): Boolean =
        groupPlan(document, slideId, nodeIds, drawnFrames) != null

    /**
     * Puts [nodeIds] into a new group, at the layer place of the topmost one. The marks on their texts go
     * with them. Returns the document and the id of the group, or `null` when these elements cannot be
     * grouped.
     *
     * [drawnFrames] has the measured size of the elements whose height or width follows their text.
     * The group takes none of [reservedIds] as its id.
     */
    fun group(
        document: DeckDocument,
        slideId: String,
        nodeIds: Set<String>,
        drawnFrames: Map<String, FrameSpec> = emptyMap(),
        reservedIds: Set<String> = emptySet(),
    ): Pair<DeckDocument, String>? {
        val plan = groupPlan(document, slideId, nodeIds, drawnFrames) ?: return null
        val groupId = DeckStructureAuthoringEdits.nextUniqueId("group", DeckStructureAuthoringEdits.allNodeIds(document) + reservedIds)
        val dx = -plan.frame.x!!
        val dy = -plan.frame.y!!
        val grouped = DeckStructureEdits.updateSlide(document, slideId) { slide ->
            slide.copy(
                nodes = slide.nodes.withChildrenOf(plan.parentId) { siblings ->
                    val members = siblings.filter { it.id in plan.memberIds }
                    val stack = ContainerPayload(children = members.map { it.withHeight(plan.heights[it.id]).movedBy(dx, dy) })
                    val group = NodeSpec(id = groupId, frame = plan.frame, stack = stack)
                    siblings.mapNotNull { if (it.id == members.last().id) group else it.takeIf { n -> n.id !in plan.memberIds } }
                },
            )
        }
        return grouped.withOverridesMovedBy(dx, dy, slideId, plan.memberIds) to groupId
    }

    /** Whether [ungroup] can take every one of [groupIds] apart. */
    fun canUngroup(document: DeckDocument, slideId: String, groupIds: Set<String>, drawnFrames: Map<String, FrameSpec> = emptyMap()): Boolean =
        ungroup(document, slideId, groupIds, drawnFrames) != null

    /**
     * Puts the children of each of [groupIds] into the parent of the group, at the layer place of the
     * group, and removes the group. Returns the document and the ids of the children, or `null` when one of
     * the groups cannot be taken apart, for example because a connector ends on it.
     *
     * [drawnFrames] has the measured size of the children. A text area without a height needs it.
     */
    fun ungroup(
        document: DeckDocument,
        slideId: String,
        groupIds: Set<String>,
        drawnFrames: Map<String, FrameSpec> = emptyMap(),
    ): Pair<DeckDocument, List<String>>? {
        if (groupIds.isEmpty() || groupIds.any { ungroupPlan(document, slideId, it, drawnFrames) == null }) return null
        val childIds = ArrayList<String>()
        val ungrouped = groupIds.fold(document) { doc, groupId ->
            val plan = ungroupPlan(doc, slideId, groupId, drawnFrames) ?: return null
            val ids = plan.group.children.map { it.id }
            childIds += ids
            val hoisted = DeckStructureEdits.updateSlide(doc, slideId) { slide ->
                slide.copy(
                    nodes = slide.nodes.withChildrenOf(plan.parentId) { siblings ->
                        siblings.flatMap { node ->
                            if (node.id != groupId) return@flatMap listOf(node)
                            listOf(node.withChildren(emptyList())) + node.children.map { it.withHeight(plan.heights[it.id]).movedBy(plan.dx, plan.dy) }
                        }
                    },
                )
            }
            val moved = hoisted.withOverridesMovedBy(plan.dx, plan.dy, slideId, ids.toSet())
            val withoutGroup = DeckStructureEdits.updateSlide(moved, slideId) { slide ->
                slide.copy(nodes = slide.nodes.withChildrenOf(plan.parentId) { siblings -> siblings.filterNot { it.id == groupId } })
            }
            // Deleting an element also changes what refers to it, such as a loupe or a body of a particle
            // simulation. When something refers to the group, the slide needs it.
            if (DeckStructureAuthoringEdits.deleteNode(moved, slideId, groupId, removeReferences = true) != withoutGroup) return null
            withoutGroup
        }
        return ungrouped to childIds
    }

    /** [heights] has the text areas that need a height of their own in the group. */
    private class GroupPlan(val parentId: String?, val memberIds: Set<String>, val frame: FrameSpec, val heights: Map<String, Double>)

    /** [heights] has the text areas that need a height of their own outside of the group. */
    private class UngroupPlan(val parentId: String?, val group: NodeSpec, val dx: Double, val dy: Double, val heights: Map<String, Double>)

    private fun groupPlan(document: DeckDocument, slideId: String, nodeIds: Set<String>, drawnFrames: Map<String, FrameSpec>): GroupPlan? {
        if (nodeIds.size < 2) return null
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        val selected = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).filter { it.node.id in nodeIds }
        if (selected.size != nodeIds.size) return null
        val ancestors = selected.first().ancestors
        val parent = ancestors.lastOrNull()
        if (selected.any { it.ancestors.lastOrNull()?.id != parent?.id } || !isFree(parent)) return null

        // To the author a mark is a part of its text. Left behind, it could end up under the group.
        val siblings = parent?.children ?: slide.nodes
        val memberIds = nodeIds + CopiedMarks.of(slide, nodeIds).ids.filter { id -> siblings.any { it.id == id } }
        val members = siblings.filter { it.id in memberIds }
        if (pairInsideContainer(document, slide, ancestors, members)) return null

        val edits = Patches(document, slideId)
        if (members.any { !canChangeParent(document, it, edits, toOrFromSlide = parent == null) }) return null
        val boxes = members.filterNot(::isPlacedByOthers).map { boxOf(it, parent, drawnFrames[it.id], edits) ?: return null }
        if (boxes.isEmpty()) return null
        if (members.any { it.connector != null && !drawsTheSameInGroup(it, members, edits) }) return null

        // The group can end lower than the edge that limits a text area now.
        val bottom = contentHeight(document, parent)
        val heights = heightsToKeep(members, parent, drawnFrames, edits) { it >= bottom } ?: return null

        // Layout rounds each position to a whole unit, so only a whole number moves every child exactly.
        val x = floor(boxes.minOf { it.left })
        val y = floor(boxes.minOf { it.top })
        val w = (ceil(boxes.maxOf { it.right }) - x).coerceAtLeast(1.0)
        val h = (ceil(boxes.maxOf { it.bottom }) - y).coerceAtLeast(1.0)
        return GroupPlan(parent?.id, memberIds, FrameSpec(x = x, y = y, w = w, h = h), heights)
    }

    private fun ungroupPlan(document: DeckDocument, slideId: String, groupId: String, drawnFrames: Map<String, FrameSpec>): UngroupPlan? {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        val entry = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).firstOrNull { it.node.id == groupId } ?: return null
        val group = entry.node
        val stack = group.stack ?: return null
        val parent = entry.ancestors.lastOrNull()
        val edits = Patches(document, slideId)
        if (!isFree(parent) || stack.children.isEmpty() || !isPlain(group, stack) || edits.of(group).isNotEmpty() || isZoomedThrough(document, groupId)) return null
        // A connector that ends on the group, also when it does so only on a later step.
        if (SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).any { groupId in it.node.connectorEnds(edits.of(it.node)) }) return null

        val position = group.frame.explicitPosition ?: return null
        val insets = listOfNotNull(stack.padding, stack.surface?.padding)
        val insetX = insets.sumOf { it.left } + (group.offset?.x ?: 0.0)
        val insetY = insets.sumOf { it.top } + (group.offset?.y ?: 0.0)
        if (insetX != round(insetX) || insetY != round(insetY)) return null

        if (pairInsideContainer(document, slide, entry.ancestors, stack.children)) return null

        val fits = stack.children.all { child ->
            canChangeParent(document, child, edits, toOrFromSlide = parent == null) &&
                (isPlacedByOthers(child) || child.frame?.w != null || child.isWidthlessTextBox) &&
                (isPlacedByOthers(child) || child.frame?.h != null || child.text != null) &&
                (child.connector == null || drawsTheSameInGroup(child, stack.children, edits))
        }
        if (!fits) return null
        val dx = position.x.roundToInt() + insetX
        val dy = position.y.roundToInt() + insetY

        val bottom = contentHeight(document, group)
        val newBottom = contentHeight(document, parent)
        val heights = heightsToKeep(stack.children, parent, drawnFrames, edits) { it >= bottom || it + dy > newBottom } ?: return null
        return UngroupPlan(parent?.id, group, dx, dy, heights)
    }

    /** Where the content of [parent] (`null` for the slide) ends, measured from its top, in the whole units of the layout. */
    private fun contentHeight(document: DeckDocument, parent: NodeSpec?): Int {
        if (parent == null) return document.stage.height
        val paddings = listOfNotNull(parent.stack?.padding, parent.stack?.surface?.padding)
        return (parent.frame?.h ?: 0.0).roundToInt() - paddings.sumOf { it.top }.roundToInt() - paddings.sumOf { it.bottom }.roundToInt()
    }

    /**
     * The heights that text areas without one need to look the same in another parent, or `null` when one of them cannot.
     *
     * Such a text area ends at the edge of its parent at the latest. It turns and scales around its middle, and effects
     * use its size. So it gets the height that it has when the old or the new edge limits it: [isLimited] tells that from
     * the place of its lower edge. [parent] is the one that is not the group.
     */
    private fun heightsToKeep(
        nodes: List<NodeSpec>,
        parent: NodeSpec?,
        drawnFrames: Map<String, FrameSpec>,
        edits: Patches,
        isLimited: (Double) -> Boolean,
    ): Map<String, Double>? {
        val heights = HashMap<String, Double>()
        for (node in nodes) {
            if (isPlacedByOthers(node) || node.text == null || node.text.isTextBox || node.frame?.h != null) continue
            val height = drawnFrames[node.id]?.h ?: return null
            // Another text or another parent height on a later step can give it another height.
            if (edits.of(node).isNotEmpty() || !keepsItsHeight(parent, edits)) return null
            val y = node.frame.explicitPosition?.y ?: return null
            // The layout rounds the position first, and then sees how much height is left.
            if (isLimited(y.roundToInt() + height)) {
                // With a height, this text would become smaller to fit in it.
                if (node.text.shrinksToFit) return null
                heights[node.id] = height
            }
        }
        return heights
    }

    /**
     * Whether elements in [parent] (`null` for the slide) have a place of their own. A stack without a size
     * takes the size of its children, and a build can bring in the children of a stack one by one. A group
     * would change both.
     */
    private fun isFree(parent: NodeSpec?): Boolean = parent == null ||
        (parent.stack != null && parent.frame?.w != null && parent.frame.h != null && parent.builds.none { it.deliversChildren })

    /** Whether the lower edge of the content of [parent] (`null` for the slide) is at the same place on every step. */
    private fun keepsItsHeight(parent: NodeSpec?, edits: Patches): Boolean = parent == null || edits.of(parent).none { patch ->
        val frame = patch["frame"]
        "stack" in patch || (frame != null && (frame !is JsonObject || "h" in frame))
    }

    private val Build.deliversChildren: Boolean
        get() = when (this) {
            is Build.Enter -> by == DeliveryBy.Child
            is Build.Exit -> by == DeliveryBy.Child
            is Build.Emphasis -> by == DeliveryBy.Child
            is Build.Change, is Build.Playback, is Build.Sim -> false
        }

    /** Whether [group] only holds its children together: it draws nothing, moves nothing and changes nothing. */
    private fun isPlain(group: NodeSpec, stack: ContainerPayload): Boolean =
        stack.surface?.fill == null && stack.surface?.stroke == null && !stack.clip &&
            group.opacity == 1.0 && group.rotation == 0.0 && (group.scale == null || group.scale == ScaleValue.Identity) &&
            group.builds.isEmpty() && group.repeat == null && group.magicMove == null && group.interactive == null

    /** A connector lies between its ends, and a mark on its text. Neither has a frame. */
    private fun isPlacedByOthers(node: NodeSpec): Boolean = node.frame == null && (node.connector != null || node.mark != null)

    private fun isZoomedThrough(document: DeckDocument, nodeId: String): Boolean = document.slides.any { it.transition?.via == nodeId }

    /** Whether [node] can go to another free parent. [toOrFromSlide] when one of the two is the slide itself. */
    private fun canChangeParent(document: DeckDocument, node: NodeSpec, edits: Patches, toOrFromSlide: Boolean): Boolean {
        // A loupe fills its parent, and its lens is placed on the slide.
        if (node.loupe != null || isZoomedThrough(document, node.id)) return false
        // Only an element directly on a slide plays its own Magic Move motion.
        if (toOrFromSlide && node.magicMove != null) return false
        val patches = edits.of(node)
        if (patches.any { "builds" in it }) return false
        if (isPlacedByOthers(node)) {
            // The frame of a connector is its parent, and it turns and scales around the middle of that.
            return node.connector == null ||
                (node.rotation == 0.0 && (node.scale == null || node.scale == ScaleValue.Identity) && patches.none { "rotation" in it || "scale" in it || "frame" in it })
        }
        // Without a position, now or on a later step, the parent places it by its `align`.
        return node.frame.explicitPosition != null && patches.none { it.clearsFrame() }
    }

    private fun JsonObject.clearsFrame(): Boolean {
        val frame = this["frame"] ?: return false
        return frame !is JsonObject || frame.values.any { it is JsonNull }
    }

    private class Box(val left: Double, val top: Double, val right: Double, val bottom: Double)

    /** The box of [node] in its parent on the first step, or `null` when the size of the parent can change it. */
    private fun boxOf(node: NodeSpec, parent: NodeSpec?, drawn: FrameSpec?, edits: Patches): Box? {
        val position = node.frame.explicitPosition ?: return null
        val width = node.frame?.w ?: if (node.isWidthlessTextBox) drawn?.w ?: 0.0 else return null
        val height = when {
            node.text?.isTextBox == true -> drawn?.h ?: node.frame?.h ?: 0.0
            node.frame?.h != null -> node.frame.h
            // A text area without a height can grow down to the edge of its parent. In a group it keeps the
            // height it has, so its text and that edge must stay the same on every step.
            node.text != null && edits.of(node).isEmpty() && keepsItsHeight(parent, edits) -> drawn?.h ?: return null
            else -> return null
        }
        return Box(position.x, position.y, position.x + width, position.y + height)
    }

    /**
     * Whether [connector] looks the same in a group of [members] and without the group. While it fades, it is drawn into a picture
     * of the size of its parent, so then it must not leave the group: its ends are [members] that stay in their frames meanwhile.
     */
    private fun drawsTheSameInGroup(connector: NodeSpec, members: List<NodeSpec>, edits: Patches): Boolean {
        val effects = connector.builds.mapNotNull {
            when (it) {
                is Build.Enter -> it.effect
                is Build.Exit -> it.effect
                is Build.Emphasis -> it.effect
                is Build.Change, is Build.Playback, is Build.Sim -> null
            }
        }
        if (!SIZELESS_EFFECTS.containsAll(effects)) return false
        val patches = edits.of(connector)
        val isOpaque = connector.opacity == 1.0 && patches.none { "opacity" in it }
        if (effects.isEmpty() && isOpaque) return true
        val fadesOn = connector.builds.map { it.beat }
        return connector.connectorEnds(patches).all { end ->
            members.any { member ->
                member.id == end && member.staysInFrame && edits.of(member).none { patch -> PLACE_KEYS.any { it in patch } } &&
                    member.builds.none { it.moves && (!isOpaque || it.beat in fadesOn) }
            }
        }
    }

    private val Build.moves: Boolean
        get() = when (this) {
            is Build.Enter -> effect !in STILL_EFFECTS
            is Build.Exit -> effect !in STILL_EFFECTS
            is Build.Emphasis -> effect !in STILL_EFFECTS
            is Build.Change -> path != null
            is Build.Playback, is Build.Sim -> false
        }

    private val NodeSpec.staysInFrame: Boolean
        get() = (offset == null || offset == Vec2(0.0, 0.0)) && rotation == 0.0 && (scale == null || scale == ScaleValue.Identity)

    /** The elements that a connector ends on, on any step. */
    private fun NodeSpec.connectorEnds(patches: List<JsonObject>): Set<String> = buildSet {
        connector?.let {
            add(it.from)
            add(it.to)
        }
        for (patch in patches) {
            val changed = patch["connector"] as? JsonObject ?: continue
            for (key in listOf("from", "to")) (changed[key] as? JsonPrimitive)?.takeIf { it.isString }?.let { add(it.content) }
        }
    }

    /**
     * Whether a Magic Move can carry one of [members] inside one of [ancestors]. Such a child pairs only with
     * a child of the same container on the other slide. A new group in between would separate them, and so
     * would the end of a group that both slides have there.
     */
    private fun pairInsideContainer(document: DeckDocument, slide: SlideSpec, ancestors: List<NodeSpec>, members: List<NodeSpec>): Boolean {
        if (ancestors.isEmpty()) return false
        fun keyOf(node: NodeSpec) = node.match?.let { "match:$it" } ?: "id:${node.id}"
        val containerKeys = ancestors.mapTo(HashSet(), ::keyOf)
        val memberKeys = members.mapTo(HashSet(), ::keyOf)
        return document.slides.any { other ->
            if (other.id == slide.id) return@any false
            val keys = SegmentStaggerOrdering.flattenSlideNodes(other.nodes).map { keyOf(it.node) }
            keys.any { it in containerKeys } && keys.any { it in memberKeys }
        }
    }

    /** What changes the values of an element later: its `change` builds, and the overrides on the slides that show it again. */
    private class Patches(document: DeckDocument, slideId: String) {
        private val overrides: List<Map<String, JsonObject>> =
            ShowingSlides(document, slideId).showing.let { showing -> document.slides.filter { it.id in showing }.map { it.overrides } }

        fun of(node: NodeSpec): List<JsonObject> =
            node.builds.filterIsInstance<Build.Change>().map { it.set } + overrides.mapNotNull { it[node.id] }
    }

    private fun List<NodeSpec>.withChildrenOf(parentId: String?, transform: (List<NodeSpec>) -> List<NodeSpec>): List<NodeSpec> {
        if (parentId == null) return transform(this)
        return map { node ->
            when {
                node.id == parentId -> node.withChildren(transform(node.children))
                node.children.isEmpty() -> node
                else -> node.withChildren(node.children.withChildrenOf(parentId, transform))
            }
        }
    }

    private fun DeckDocument.withOverridesMovedBy(dx: Double, dy: Double, slideId: String, nodeIds: Set<String>): DeckDocument {
        val showing = ShowingSlides(this, slideId).showing
        return copy(
            slides = slides.map { slide ->
                if (slide.id !in showing || slide.overrides.keys.none { it in nodeIds }) return@map slide
                slide.copy(overrides = slide.overrides.mapValues { (id, patch) -> if (id in nodeIds) patch.movedBy(dx, dy) else patch })
            },
        )
    }

    private fun NodeSpec.withHeight(height: Double?): NodeSpec = if (height == null) this else copy(frame = frame?.copy(h = height))

    /** This element with every position that its frame has or gets moved. A motion path starts at the element, so it stays. */
    private fun NodeSpec.movedBy(dx: Double, dy: Double): NodeSpec {
        val position = frame.explicitPosition ?: return this
        return copy(
            frame = frame?.copy(x = sum(position.x, dx), y = sum(position.y, dy)),
            builds = builds.map { if (it is Build.Change) it.copy(set = it.set.movedBy(dx, dy)) else it },
        )
    }

    private fun JsonObject.movedBy(dx: Double, dy: Double): JsonObject {
        val frame = this["frame"] as? JsonObject ?: return this
        if ("x" !in frame && "y" !in frame) return this
        val moved = frame.mapValues { (key, value) ->
            val number = (value as? JsonPrimitive)?.takeIf { !it.isString }
            when (key) {
                "x" -> number?.plus(dx) ?: value
                "y" -> number?.plus(dy) ?: value
                else -> value
            }
        }
        return JsonObject(this + ("frame" to JsonObject(moved)))
    }

    /** The sum as a JSON number. A number that is written without a decimal point stays so. */
    private fun JsonPrimitive.plus(delta: Double): JsonPrimitive? {
        val result = sum(doubleOrNull ?: return null, delta)
        return if (content.toLongOrNull() != null && result == round(result)) JsonPrimitive(result.toLong()) else JsonPrimitive(result)
    }

    /** [a] + [b] without the rounding error of the sum: 100.4 - 90 is 10.4, not 10.400000000000006. */
    private fun sum(a: Double, b: Double): Double {
        val exact = a + b
        val short = round(exact * SHORT_DECIMALS) / SHORT_DECIMALS
        return if (abs(exact - short) < 1e-9) short + 0.0 else exact
    }

    private const val SHORT_DECIMALS = 1_000_000.0
}
