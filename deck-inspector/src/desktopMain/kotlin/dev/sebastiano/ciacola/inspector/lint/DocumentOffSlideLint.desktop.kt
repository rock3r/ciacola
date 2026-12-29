package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.render.nodeReachPx
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Warns about a chart, table, image or shape that nobody ever sees, because it is completely off the slide.
 *
 * An element can be off the slide on purpose, for example to fly in. So this warns only when the element is
 * outside on every step and on the way between the steps. When that is not certain, there is no warning.
 * There is one finding for each element, or one for the group when all of the group is outside.
 */
internal object DocumentOffSlideLint {

    const val CODE = "OFF_SLIDE"

    /**
     * The findings on [slide], from its own content. [withoutTravellers] takes out those that a transition
     * brings onto the slide. That is a separate step because the result of this one is cached with the
     * slide, and the slides around it can change.
     */
    fun check(
        slide: SlideSpec,
        slideIndex: Int,
        pushed: PushedOutByContainer,
        document: DeckDocument,
        theme: DeckThemeSpec,
    ): List<DocumentLintIssue> {
        // The content of a return slide is stored on its hub, and the hub has the finding.
        if (document.slides.getOrNull(slideIndex) !== slide) return emptyList()
        val look = SlideLook(slide, document, theme, pushed)
        val found = look.candidates().filter(look::isNeverSeen).mapTo(LinkedHashSet()) { look.outermostUnseen(it) }
        return found.map { id ->
            val (step, entry) = look.firstShown.getValue(id)
            val box = entry.drawnBounds()
            DocumentLintIssue(
                id = "off-slide:${slide.id}:$id",
                code = CODE,
                severity = LintSeverity.Warning,
                source = DocumentLintSource.Layout,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = step,
                nodeId = id,
                title = "Node is completely outside stage",
                detail = "'$id' rect [${box.left.roundToInt()},${box.top.roundToInt()}..${box.right.roundToInt()},${box.bottom.roundToInt()}] is outside ${document.stage.width}×${document.stage.height} on every step.",
                stageBounds = box,
            )
        }
    }

    /**
     * These findings without those of this check about an element that another slide brings onto the stage:
     * Magic Move takes it to or from the slide before or after, or a return slide changes it.
     */
    fun withoutTravellers(issues: List<DocumentLintIssue>, document: DeckDocument): List<DocumentLintIssue> {
        if (issues.none { it.code == CODE }) return issues
        val played = ZoomNavigation.resolveReprises(document).slides.filterNot { it.skipped }
        return issues.filterNot { it.code == CODE && isShownByOtherSlide(it, document, played) }
    }

    /** The finding of [issue] as it is in [document] now, or `null` when it is solved. */
    fun now(issue: DocumentLintIssue, document: DeckDocument): DocumentLintIssue? {
        val slideIndex = document.slides.indexOfFirst { it.id == issue.slideId }
        val slide = document.slides.getOrNull(slideIndex) ?: return null
        // The finding does not say in which theme the element was outside.
        val active = DocumentThemeResolver.resolveActiveThemeName(document)
        return (listOf(active) + document.themes.keys).distinct().firstNotNullOfOrNull { themeName ->
            val theme = DocumentThemeResolver.resolveThemeSpec(document, themeName)
            val found = check(slide, slideIndex, PushedOutByContainer(slide, document, theme), document, theme)
            withoutTravellers(found, document).firstOrNull { it.nodeId == issue.nodeId }
        }
    }

    private fun isShownByOtherSlide(issue: DocumentLintIssue, document: DeckDocument, played: List<SlideSpec>): Boolean {
        val stored = document.slides.firstOrNull { it.id == issue.slideId } ?: return false
        val chain = DocumentElementArrangeOps.findAncestorChain(stored.nodes, issue.nodeId ?: return false) ?: return false
        // The containers around the element take it along, and a part of a group can move on its own.
        val ids = (chain + DocumentThemeResolver.flattenNodes(chain.last().children)).mapTo(HashSet()) { it.id }
        if (document.slides.any { !it.skipped && it.reprise == stored.id && it.overrides.keys.any(ids::contains) }) return true
        return played.indices.any { index ->
            val slide = played[index]
            if (slide.id != stored.id && slide.reprise != stored.id) return@any false
            val before = played.getOrNull(index - 1)
            val after = played.getOrNull(index + 1)
            (before != null && travels(before, slide, ids, leaves = false, document)) ||
                (after != null && travels(slide, after, ids, leaves = true, document))
        }
    }

    /** Whether the transition from [from] to [to] moves one of [ids], which are on [from] when it [leaves]. */
    private fun travels(from: SlideSpec, to: SlideSpec, ids: Set<String>, leaves: Boolean, document: DeckDocument): Boolean {
        // Without a transition of its own, a slide uses the one of the theme, and the deck can play in any theme.
        val transitions = from.transition?.let { listOf(it) } ?: document.themes.values.mapNotNull { it.motion?.transition }
        val magicMoves = transitions.filter { it.type == TransitionType.MagicMove }
        if (magicMoves.isEmpty()) return false
        val nodes = DocumentThemeResolver.flattenNodes(if (leaves) from.nodes else to.nodes).filter { it.id in ids }
        if (nodes.any { node -> magicMoves.any { it.movesUnmatched(node, leaves) } }) return true
        return CrossSlideGeometry.matchCrossSlidePairs(from, to, document.stage).pairs.any { pair ->
            if (leaves) {
                pair.fromNodeId in ids || pair.childFromIds.values.any(ids::contains)
            } else {
                pair.nodeId in ids || pair.childFromIds.keys.any(ids::contains)
            }
        }
    }

    /** Whether this transition moves [node] when it finds no partner for it. A fade leaves it where it is. */
    private fun TransitionSpec.movesUnmatched(node: NodeSpec, leaves: Boolean): Boolean {
        val own = if (leaves) node.magicMove?.exit else node.magicMove?.enter
        val effect = own?.effect ?: if (leaves) unmatchedExit else unmatchedEnter
        return effect != null && effect !in STILL_EFFECTS
    }

    /** What one slide shows in one theme, on its steps and between them. */
    private class SlideLook(
        private val slide: SlideSpec,
        private val document: DeckDocument,
        private val theme: DeckThemeSpec,
        private val pushed: PushedOutByContainer,
    ) {
        private val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        private val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        private val steps = 0 until slide.beats.size.coerceAtLeast(1)
        private val palette = slide.palette?.let { document.palettes[it] }
        private val neverSeen = HashMap<String, Boolean>()

        /** The first step that shows each element, and the element there. An element with opacity 0 does not show. */
        val firstShown: Map<String, Pair<Int, LaidOutNode>> = buildMap {
            for (step in steps) for (entry in pushed.laidOut(step)) putIfAbsent(entry.node.id, step to entry)
        }

        /**
         * The slide with every element shown on every step. An element that fades or leaves is still on its
         * way to the place that the step gives it, so that place counts too.
         */
        private val allShown by lazy {
            PushedOutByContainer(slide.copy(nodes = slide.nodes.map { it.alwaysShown() }), document, theme)
        }

        /** The elements that something else on the slide uses, so they can have a reason to be outside. */
        private val used: Set<String> by lazy {
            buildSet<String> {
                for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
                    node.connector?.let { add(it.from); add(it.to) }
                    node.loupe?.let { add(it.target) }
                    node.particles?.fields?.forEach { field -> field.target?.let(::add) }
                    node.particles?.physics?.bodies?.forEach { body ->
                        body.text?.let(::add)
                        body.node?.let(::add)
                    }
                    for (change in node.changes()) {
                        for (key in REFERENCE_KEYS) change.set[key]?.let { addStringsOf(it) }
                    }
                }
            }
        }

        /** The elements of the checked kinds that draw something, and are outside where they first show. */
        fun candidates(): List<String> = firstShown.values.map { it.second }
            .filter { entry -> entry.node.kind in CHECKED_KINDS && entry.drawnBounds().isOutside() }
            .map { it.node.id }
            .filter { id -> steps.any { step -> shownOn(pushed, step, id)?.drawsSomething() == true } }

        /** The outermost group around [id] that is outside with all of its content, or [id] itself. */
        fun outermostUnseen(id: String): String {
            val containers = DocumentElementArrangeOps.findAncestorChain(slide.nodes, id).orEmpty().dropLast(1)
            return containers.firstOrNull { group ->
                isNeverSeen(group.id) && DocumentThemeResolver.flattenNodes(group.children).all { part ->
                    part.kind in GROUPED_KINDS && (part.id !in firstShown || isNeverSeen(part.id))
                } && holdsItsContent(group)
            }?.id ?: id
        }

        /**
         * Whether all that [group] draws is at least partly in its frame. The fix moves that frame onto the
         * slide, so what is beside it would stay off the slide.
         */
        private fun holdsItsContent(group: NodeSpec): Boolean {
            val (step, entry) = firstShown[group.id] ?: return false
            val frame = entry.drawnBounds()
            return DocumentThemeResolver.flattenNodes(group.children).filter { it.children.isEmpty() }.all { part ->
                val shown = shownOn(pushed, step, part.id) ?: return@all true
                shown.drawnBounds().overlaps(frame) && !drawsBesideFrame(shown.node)
            }
        }

        /** Whether it is certain that element [id] stays outside, on each step and between the steps. */
        fun isNeverSeen(id: String): Boolean = neverSeen.getOrPut(id) {
            val chain = DocumentElementArrangeOps.findAncestorChain(slide.nodes, id) ?: return@getOrPut false
            if (chain.any { it.id in used || it.canMoveBetweenSteps() }) return@getOrPut false
            if (chain.dropLast(1).any { it.loupe != null } || !hasKnownPlace(chain)) return@getOrPut false
            val boxes = steps.flatMap { step -> listOfNotNull(shownOn(pushed, step, id), shownOn(allShown, step, id)) }
                .map { if (it.hasApproximateFlowLayout) null else drawnBox(chain.last(), it) }
            val known = boxes.filterNotNull()
            known.isNotEmpty() && known.size == boxes.size && wayThrough(known).isOutside()
        }

        private fun shownOn(look: PushedOutByContainer, step: Int, id: String): LaidOutNode? =
            look.laidOut(step).firstOrNull { it.node.id == id }

        /** The box that holds all that [entry] draws, also past its frame, or `null` when that is not known. */
        private fun drawnBox(raw: NodeSpec, entry: LaidOutNode): Rect? {
            val pathReach = raw.pathReachPast(entry.bounds) ?: return null
            val reach = pathReach + nodeReachPx(raw)
            return entry.containers.plusTransformOf(entry.node, entry.bounds).drawnBounds(entry.bounds.inflate(reach))
        }

        /**
         * The area that an element with these [boxes] on the steps can cross. A curve can go past its end
         * before it comes back, so the area has as much room again on each side as the element moves.
         */
        private fun wayThrough(boxes: List<Rect>): Rect {
            val moveX = max(boxes.maxOf { it.left } - boxes.minOf { it.left }, boxes.maxOf { it.right } - boxes.minOf { it.right })
            val moveY = max(boxes.maxOf { it.top } - boxes.minOf { it.top }, boxes.maxOf { it.bottom } - boxes.minOf { it.bottom })
            return Rect(
                left = boxes.minOf { it.left } - moveX,
                top = boxes.minOf { it.top } - moveY,
                right = boxes.maxOf { it.right } + moveX,
                bottom = boxes.maxOf { it.bottom } + moveY,
            )
        }

        private fun Rect.isOutside(): Boolean = right <= 0f || bottom <= 0f || left >= stageW || top >= stageH

        private fun LaidOutNode.drawsSomething(): Boolean {
            // An element, or a container of it, with a scale of 0 has no size.
            if (drawnBounds().let { it.width <= 0f || it.height <= 0f }) return false
            val shape = node.shape
            return when {
                shape != null -> {
                    val fill = shape.fill
                    val stroke = shape.effectiveStroke
                    (fill != null && (fill !is Fill.Solid || isVisible(fill.color))) ||
                        (stroke != null && stroke.width > 0.0 && isVisible(stroke.color))
                }
                node.image != null -> node.image?.src?.isNotBlank() == true
                node.chart != null -> node.chart?.series?.any { it.values.isNotEmpty() } == true
                else -> node.table?.rows?.any { it.isNotEmpty() } == true
            }
        }

        private fun isVisible(color: String): Boolean = (DocumentThemeResolver.resolveColor(color, palette, theme)?.alpha ?: 0f) > 0f
    }

    /**
     * Whether the document gives the place of the last node of [chain]. The check only guesses the size of an
     * element without one, and that size can decide where the element is, or where others are.
     */
    private fun hasKnownPlace(chain: List<NodeSpec>): Boolean = chain.withIndex().all { (index, node) ->
        val container = chain.getOrNull(index - 1)
        val isFlow = container?.row != null || container?.column != null
        val hasSize = node.frame?.w != null && node.frame?.h != null
        when {
            isFlow && container?.children.orEmpty().any { it.weight == null && (if (container?.row != null) it.frame?.w else it.frame?.h) == null } -> false
            hasSize -> true
            node.shape != null || node.image != null || node.row != null || node.column != null -> false
            node.scale != null || node.rotation % 360.0 != 0.0 -> false
            node.changes().any { "scale" in it.set || "align" in it.set } -> false
            else -> isFlow || node.frame.explicitPosition != null || (node.align == null && container?.stack?.alignItems == null)
        }
    }

    /** Whether this node can be somewhere between two steps that its place on the steps does not tell. */
    private fun NodeSpec.canMoveBetweenSteps(): Boolean {
        // Copies are drawn beside the element.
        if (repeat != null) return true
        val moves = changes().filter { change -> change.set.keys.any(PLACE_KEYS::contains) }
        // The step shows only the end of two changes that follow each other on it.
        if (moves.groupingBy { it.beat }.eachCount().values.any { it > 1 }) return true
        return builds.any { build ->
            when (build) {
                is Build.Enter -> build.effect !in STILL_EFFECTS || build.channels.isNotEmpty()
                is Build.Exit -> build.effect !in STILL_EFFECTS || build.channels.isNotEmpty()
                is Build.Emphasis -> true
                is Build.Change -> build.path != null || build.set.hasUnknownWay()
                is Build.Playback, is Build.Sim -> false
            }
        }
    }

    /** A turn follows an arc, and new children or a new outline are not the ones that were looked at. */
    private fun JsonObject.hasUnknownWay(): Boolean =
        TURN_KEYS.any { it in this } || CONTAINER_KEYS.any { (this[it] as? JsonObject)?.containsKey("children") == true } ||
            (this["shape"] as? JsonObject)?.containsKey("geometry") == true

    private fun NodeSpec.changes(): List<Build.Change> = builds.filterIsInstance<Build.Change>()

    /** This node and its content without anything that hides it. Its other changes stay. */
    private fun NodeSpec.alwaysShown(): NodeSpec {
        val content = children.map { it.alwaysShown() }
        return copy(
            opacity = 1.0,
            builds = changes().map { it.copy(set = JsonObject(it.set - "opacity")) },
            stack = stack?.copy(children = content),
            row = row?.copy(children = content),
            column = column?.copy(children = content),
            loupe = loupe?.copy(children = content),
        )
    }

    /**
     * Whether the outline of a free shape lies completely beside its own frame. Then a move of the frame onto
     * the slide does not bring the shape onto it.
     */
    fun drawsBesideFrame(node: NodeSpec): Boolean {
        val outline = (node.shape?.geometry as? ShapeGeometry.Path)?.path ?: return false
        val w = node.frame?.w ?: return false
        val h = node.frame?.h ?: return false
        val points = MotionPath.parse(outline)?.segments?.map { it.end }?.ifEmpty { null } ?: return false
        return points.all { it.x <= 0.0 } || points.all { it.x >= w } || points.all { it.y <= 0.0 } || points.all { it.y >= h }
    }

    /**
     * How far the outline of a free shape goes past [box], its frame on a step, or `null` when that is not
     * known. The outline has its own coordinates, which stretch with the frame. Other elements stay in it.
     */
    private fun NodeSpec.pathReachPast(box: Rect): Float? {
        val outline = (shape?.geometry as? ShapeGeometry.Path)?.path ?: return 0f
        val w = frame?.w ?: return null
        val h = frame?.h ?: return null
        val segments = MotionPath.parse(outline)?.segments ?: return null
        var last = MotionPath.Point(0.0, 0.0)
        var past = 0.0
        fun reachTo(point: MotionPath.Point, more: Double = 0.0) {
            past = maxOf(past, maxOf(-point.x, point.x - w) + more, maxOf(-point.y, point.y - h) + more)
        }
        for (segment in segments) {
            when (segment) {
                is MotionPath.Segment.Move, is MotionPath.Segment.Line -> reachTo(segment.end)
                is MotionPath.Segment.Quad -> {
                    reachTo(segment.c)
                    reachTo(segment.end)
                }
                is MotionPath.Segment.Cubic -> {
                    reachTo(segment.c1)
                    reachTo(segment.c2)
                    reachTo(segment.end)
                }
                is MotionPath.Segment.Arc -> {
                    // An arc that is too small for its ends grows until it reaches both.
                    val between = hypot(segment.end.x - last.x, segment.end.y - last.y)
                    reachTo(segment.end, more = 2 * maxOf(abs(segment.rx), abs(segment.ry), between))
                }
            }
            last = segment.end
        }
        val stretch = maxOf(1.0, box.width / w.coerceAtLeast(1.0), box.height / h.coerceAtLeast(1.0))
        return (past * stretch).toFloat()
    }

    private fun MutableSet<String>.addStringsOf(element: JsonElement) {
        when (element) {
            is JsonObject -> element.values.forEach { addStringsOf(it) }
            is JsonArray -> element.forEach { addStringsOf(it) }
            is JsonPrimitive -> element.contentOrNull?.let(::add)
        }
    }

    private val CHECKED_KINDS = setOf(NodeKind.Chart, NodeKind.Table, NodeKind.Image, NodeKind.Shape)

    /** What a group can hold to be reported as a whole. Text and code outside also get their own finding. */
    private val GROUPED_KINDS = CHECKED_KINDS + setOf(NodeKind.Text, NodeKind.Code, NodeKind.Stack, NodeKind.Row, NodeKind.Column)

    /** The effects that draw an element only where it is. */
    private val STILL_EFFECTS = setOf("appear", "dissolve", "wipe", "iris", "lineDraw")

    private val CONTAINER_KEYS = setOf("stack", "row", "column", "loupe")
    private val TURN_KEYS = setOf("rotation", "origin", "repeat")
    private val PLACE_KEYS = setOf("frame", "align", "offset", "scale", "weight") + TURN_KEYS + CONTAINER_KEYS

    /** The payloads that name other elements. */
    private val REFERENCE_KEYS = setOf("connector", "loupe", "particles")
}
