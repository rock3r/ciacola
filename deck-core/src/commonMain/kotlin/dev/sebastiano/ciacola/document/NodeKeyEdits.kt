package dev.sebastiano.ciacola.document

/** Why a new node id cannot be used; [message] is a short sentence for the inspector. */
enum class NodeIdProblem(val message: String) {
    Blank("An id cannot be empty."),
    ReservedCharacter("An id cannot contain # or /."),
    Duplicate("Another element on this slide already uses this id."),
}

/** Which neighbour of the edited slide a [MatchSuggestion] comes from. */
enum class MatchNeighbour { Previous, Next }

/**
 * A pairing key found on a neighbouring slide: the [key] that node pairs by (its `match`, or its id
 * when it has none). [keyed] tells whether the neighbour already carries it as a `match` key;
 * [magicMove] whether a Magic Move joins the two slides. [slideIndex] is the neighbour's position
 * among the slides that play, as the timeline numbers them.
 */
data class MatchSuggestion(
    val key: String,
    val slideId: String,
    val slideIndex: Int,
    val nodeId: String,
    val keyed: Boolean,
    val neighbour: MatchNeighbour,
    val magicMove: Boolean,
)

/**
 * Element [from] has the id [to] now. [slideIds] are the slides that show it: its own slide and every
 * reprise of that slide.
 */
data class NodeRename(val slideIds: Set<String>, val from: String, val to: String)

/**
 * Edits of a node's Magic Move keys: its `id` (renamed with every reference to it) and its `match`
 * pairing key (see DECK-SCHEMA, "Magic Move pairing"). Every function is pure; the caller wraps
 * it in one undoable store edit.
 *
 * Node ids are unique within a slide, not across the deck: the same id on two neighbouring slides
 * is how unkeyed nodes pair in a Magic Move.
 */
object NodeKeyEdits {

    /** The problem with renaming [oldId] on [slideId] to [newId], or `null` when it is fine. */
    fun nodeIdProblem(document: DeckDocument, slideId: String, oldId: String, newId: String): NodeIdProblem? {
        if (newId.isBlank()) return NodeIdProblem.Blank
        if ('#' in newId || '/' in newId) return NodeIdProblem.ReservedCharacter
        if (newId == oldId) return null
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        return if (newId in allIds(slide.nodes)) NodeIdProblem.Duplicate else null
    }

    /**
     * Renames node [oldId] on [slideId] to [newId] and updates every place the schema names a node id:
     *
     * - in nodes (base payloads, `Build.Change.set` patches and reprise override values alike): the
     *   node's `id`, `builds[].after`, connector `from`/`to`, loupe `target`, particle field
     *   `target`, physics body `text`/`node`, and the `stagger.manual` keys of builds delivered
     *   `by: child` (keyed by child id);
     * - reprise `overrides` keys, on every reprise of this slide;
     * - `beats[].stagger.manual` keys on this slide and its reprises;
     * - transitions: zoom `via` (zoom in from this slide or a reprise, zoom out into one), `text`
     *   morph keys of the transition arriving at a showing slide, and `stagger.manual` keys;
     * - `loopPeriodsMs` and `loopConfigs` keys (`"<slideId>/<nodeId>/<name>"`).
     *
     * Not references, so unchanged: `match` keys (pairing keys, not ids), `sim` build targets
     * (emitter, field and body ids inside one particles node), and zoom node targets (slide ids).
     *
     * Returns [document] unchanged when the rename is not valid (see [nodeIdProblem]).
     */
    fun renameNode(document: DeckDocument, slideId: String, oldId: String, newId: String): DeckDocument {
        if (oldId == newId || nodeIdProblem(document, slideId, oldId, newId) != null) return document
        val owner = document.slides.firstOrNull { it.id == slideId } ?: return document
        if (oldId !in allIds(owner.nodes)) return document

        val around = ShowingSlides(document, slideId)
        val showing = around.showing
        val leadingInto = around.leadingInto
        val slidesById = document.slides.associateBy { it.id }
        fun shownNodes(slide: SlideSpec?): List<NodeSpec> =
            if (slide == null) emptyList() else flatten(ZoomNavigation.resolveReprise(slide, slidesById).nodes)
        // Whether another element still has the old id on [slide] after the rename: the showing slides
        // lose it (ids are unique on a slide), any other slide keeps what it shows.
        fun stillHasOld(slide: SlideSpec?): Boolean =
            slide != null && slide.id !in showing && shownNodes(slide).any { it.id == oldId }

        val slides = document.slides.map { slide ->
            var s = slide
            if (s.id == slideId) {
                s = s.copy(nodes = s.nodes.map { renameInTree(it, oldId, newId) })
            }
            if (s.id in showing) {
                // Beat stagger keys name nodes on this slide only, where the old id is gone.
                s = s.copy(beats = s.beats.map { b -> b.copy(stagger = b.stagger?.followRename(oldId, newId, oldStillUsed = false)) })
            }
            if (s.reprise == slideId) {
                // Overrides are node patches keyed by id: rename the key and every reference inside each patch.
                s = s.copy(
                    overrides = s.overrides.followIdRename(oldId, newId, oldStillUsed = false)
                        .mapValues { (_, patch) -> NodeRefPatchRename.rename(patch, oldId, newId) },
                )
            }
            val transition = s.transition
            if (transition != null && (s.id in showing || s.id in leadingInto)) {
                // The transition's stagger keys cover both slides: an element that still has the old id on
                // either side (an exiting `old` while the arriving one was renamed) keeps its delay.
                val next = around.next(s.id)
                val staggerOldStillUsed = stillHasOld(slide) || stillHasOld(next)
                var t = transition.copy(stagger = transition.stagger?.followRename(oldId, newId, staggerOldStillUsed))
                if (s.id in showing && t.type == TransitionType.Zoom && !ZoomNavigation.isZoomOut(t) && t.via == oldId) {
                    t = t.copy(via = newId) // A zoom in leaves through the renamed node.
                }
                if (s.id in leadingInto) {
                    // `text` keys and a zoom out's `via` name the arriving node, on the renamed slide.
                    // Per element move overrides are keyed by the destination id too.
                    val destinationOldStillUsed = stillHasOld(next)
                    t = t.copy(
                        text = t.text.followIdRename(oldId, newId, oldStillUsed = destinationOldStillUsed),
                        elements = t.elements.followIdRename(oldId, newId, oldStillUsed = destinationOldStillUsed),
                    )
                    if (ZoomNavigation.isZoomOut(t) && t.via == oldId) t = t.copy(via = newId)
                }
                s = s.copy(transition = t)
            }
            s
        }
        val loopPrefixes = showing.map { "$it/$oldId/" }
        fun renameLoopKey(key: String): String {
            val prefix = loopPrefixes.firstOrNull { key.startsWith(it) } ?: return key
            return prefix.dropLast(oldId.length + 1) + newId + "/" + key.removePrefix(prefix)
        }
        return document.copy(
            slides = slides,
            loopPeriodsMs = document.loopPeriodsMs.mapKeys { (k, _) -> renameLoopKey(k) },
            loopConfigs = document.loopConfigs.mapKeys { (k, _) -> renameLoopKey(k) },
        )
    }

    /**
     * The rename that turns [before] into [after], or `null` when the change is anything else. It also
     * finds the undo of a rename.
     *
     * One id that went and one that came are only a hint. The change counts as a rename when
     * [renameNode] makes exactly the same change, in one direction or the other. So an element that was
     * replaced by another one is not a rename, unless the two differ in nothing but their id.
     */
    fun renameBetween(before: DeckDocument, after: DeckDocument): NodeRename? {
        if (before.slides.size != after.slides.size) return null
        for ((old, new) in before.slides.zip(after.slides)) {
            if (old.id != new.id) return null
            if (old.nodes === new.nodes) continue
            val oldIds = allIds(old.nodes)
            val newIds = allIds(new.nodes)
            val from = (oldIds - newIds).singleOrNull() ?: continue
            val to = (newIds - oldIds).singleOrNull() ?: continue
            val isRename = renameNode(before, old.id, from, to) == after || renameNode(after, old.id, to, from) == before
            return if (isRename) NodeRename(ShowingSlides(before, old.id).showing, from, to) else null
        }
        return null
    }

    /**
     * Whether an element other than [nodeId] on [slideId] (as the slide shows it, so a reprise counts
     * its hub's nodes) already has the `match` key [key]. When two elements on a slide share a key,
     * Magic Move pairs only the earlier one, so the key is taken.
     *
     * This counts every element of the slide, not only those present at a transition endpoint. A slide
     * has two endpoints (it is entered at its start and left at its last beat), and an element hidden
     * at one may pair at the other; the `MATCH_KEY_AMBIGUOUS` lint also counts the whole slide.
     */
    fun isMatchKeyTaken(document: DeckDocument, slideId: String, nodeId: String, key: String): Boolean {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return false
        val shown = ZoomNavigation.resolveReprise(slide, document.slides.associateBy { it.id })
        return flatten(shown.nodes).any { it.id != nodeId && CrossSlideGeometry.hasMatchKey(it, key) }
    }

    /**
     * The match key an author means by [text] typed in the Match field: the text without leading and
     * trailing spaces, or `null` (no key) when nothing is left. Only typed text is trimmed; keys are
     * compared exactly as written (see [CrossSlideGeometry.pairingKey]).
     */
    fun typedMatchKey(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Sets (or, for a blank [key], removes) the `match` key of [nodeId] on [slideId] from text the
     * author typed, so [key] is trimmed first (see [typedMatchKey]). Returns [document] unchanged when
     * another element on the slide already has the key (see [isMatchKeyTaken]).
     */
    fun setMatchKey(document: DeckDocument, slideId: String, nodeId: String, key: String?): DeckDocument =
        storeMatchKey(document, slideId, nodeId, typedMatchKey(key))

    /** Stores [key] exactly as given, so it pairs with the element it was copied from. */
    private fun storeMatchKey(document: DeckDocument, slideId: String, nodeId: String, key: String?): DeckDocument {
        if (key != null && isMatchKeyTaken(document, slideId, nodeId, key)) return document
        return updateNode(document, slideId, nodeId) { it.copy(match = key) }
    }

    /**
     * Pairs [nodeId] on [slideId] with the neighbour node of [suggestion] in one step: this node
     * takes the suggestion's key, and an unkeyed neighbour takes it too, because a keyed node never
     * pairs with an unkeyed one. The key is copied exactly as the neighbour has it, spaces included,
     * because Magic Move compares keys exactly.
     */
    fun pairWith(document: DeckDocument, slideId: String, nodeId: String, suggestion: MatchSuggestion): DeckDocument {
        // Neither side may take a key that another element on its slide already has.
        if (isMatchKeyTaken(document, slideId, nodeId, suggestion.key)) return document
        if (suggestion.keyed) return storeMatchKey(document, slideId, nodeId, suggestion.key)
        if (isMatchKeyTaken(document, suggestion.slideId, suggestion.nodeId, suggestion.key)) return document
        // An unkeyed neighbour must take the key too. When it cannot (it is not among the neighbour's
        // own nodes, for example on a reprise), change nothing rather than break an id pair.
        val neighbour = document.slides.firstOrNull { it.id == suggestion.slideId } ?: return document
        if (suggestion.nodeId !in allIds(neighbour.nodes)) return document
        val withKey = storeMatchKey(document, slideId, nodeId, suggestion.key)
        return storeMatchKey(withKey, suggestion.slideId, suggestion.nodeId, suggestion.key)
    }

    /**
     * Pairing keys on the slides before and after [slideId] (skipped slides left out), Magic Move
     * neighbours first, then by key. Each neighbour node gives its `match` key, or its id when it
     * has none.
     *
     * Suggestions copy no pairing rule. Each candidate is applied in memory with [pairWith], and
     * [CrossSlideGeometry.matchCrossSlidePairs] (the matcher Magic Move plays) decides. A candidate
     * is offered only when all of these hold (see [pairsCleanly]):
     * - the edit is allowed (no key taken on either slide, an unkeyed neighbour is its slide's own node);
     * - the matcher did not already pair the two elements, and pairs them after the edit;
     * - no other pair is lost: in the same transition only these two elements may change partners,
     *   and every other transition keeps all of its pairs.
     * So presence at the endpoints, hidden parents, loupes, kinds, specimen sizes and geometry all
     * come from the matcher itself, including any rule added to it later.
     *
     * [themeName] is the active theme, `null` for the deck's default one: its default transition
     * counts for slides without their own.
     */
    fun matchSuggestions(document: DeckDocument, slideId: String, nodeId: String, themeName: String? = null): List<MatchSuggestion> {
        val active = document.slides.filter { !it.skipped }
        val index = active.indexOfFirst { it.id == slideId }
        if (index < 0) return emptyList()
        if (findNode(active[index].nodes, nodeId) == null) return emptyList()
        val slidesById = document.slides.associateBy { it.id }
        val pairsBefore = TransitionPairs(document)
        val result = mutableListOf<MatchSuggestion>()
        fun collect(neighbour: SlideSpec?, which: MatchNeighbour, magicMove: Boolean) {
            if (neighbour == null) return
            val offered = HashSet<String>()
            for (n in flatten(ZoomNavigation.resolveReprise(neighbour, slidesById).nodes)) {
                val key = n.match ?: n.id
                // A blank key is a lint error (MATCH_KEY_BLANK), never something to copy.
                if (key.isBlank() || key in offered) continue
                val suggestion = MatchSuggestion(
                    key = key,
                    slideId = neighbour.id,
                    slideIndex = active.indexOf(neighbour),
                    nodeId = n.id,
                    keyed = n.match != null,
                    neighbour = which,
                    magicMove = magicMove,
                )
                if (pairsCleanly(document, slideId, nodeId, suggestion, pairsBefore)) {
                    offered += key
                    result += suggestion
                }
            }
        }
        val themeTransition = document.themeTransition(themeName)
        fun leavesByMagicMove(slide: SlideSpec) = (slide.transition ?: themeTransition)?.type == TransitionType.MagicMove
        val previous = active.getOrNull(index - 1)
        collect(previous, MatchNeighbour.Previous, previous?.let(::leavesByMagicMove) == true)
        collect(active.getOrNull(index + 1), MatchNeighbour.Next, leavesByMagicMove(active[index]))
        return result.sortedWith(compareBy<MatchSuggestion>({ !it.magicMove }, { it.neighbour }, { it.key }))
    }

    /**
     * Whether picking [suggestion] for [nodeId] on [slideId] makes the matcher pair the two elements
     * without losing any other pair (see [matchSuggestions]).
     */
    private fun pairsCleanly(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        suggestion: MatchSuggestion,
        before: TransitionPairs,
    ): Boolean {
        val edited = pairWith(document, slideId, nodeId, suggestion)
        if (edited === document) return false
        val after = TransitionPairs(edited)
        val (fromSlide, toSlide) = if (suggestion.neighbour == MatchNeighbour.Previous) suggestion.slideId to slideId else slideId to suggestion.slideId
        val (fromNode, toNode) = if (suggestion.neighbour == MatchNeighbour.Previous) suggestion.nodeId to nodeId else nodeId to suggestion.nodeId
        val wanted = fromNode to toNode
        val here = before.pairs(fromSlide, toSlide)
        val hereAfter = after.pairs(fromSlide, toSlide)
        if (wanted in here || wanted !in hereAfter) return false
        // In this transition only the two elements change partners; any other pair must stay.
        if (here.any { (f, t) -> f != fromNode && t != toNode && (f to t) !in hereAfter }) return false
        // Every other transition keeps all of its pairs (a key also changes the slides' other sides).
        return before.transitions.all { (from, to) ->
            (from == fromSlide && to == toSlide) || !after.changed(before, from, to) || after.pairs(from, to).containsAll(before.pairs(from, to))
        }
    }

    /**
     * The pairs Magic Move makes between each two adjacent slides of [document] that are not
     * skipped, as `(from node id, to node id)`, with reprises resolved as they play. This includes the
     * children that move inside a travelling container. Computed lazily.
     */
    private class TransitionPairs(document: DeckDocument) {
        private val resolved = ZoomNavigation.resolveReprises(document)
        private val active = resolved.slides.filter { !it.skipped }
        private val byId = active.associateBy { it.id }
        private val stage = document.stage
        private val cache = HashMap<Pair<String, String>, Set<Pair<String, String>>>()

        /** Adjacent slide ids, in play order. */
        val transitions: List<Pair<String, String>> = active.zipWithNext { a, b -> a.id to b.id }

        fun pairs(from: String, to: String): Set<Pair<String, String>> = cache.getOrPut(from to to) {
            val a = byId[from] ?: return@getOrPut emptySet()
            val b = byId[to] ?: return@getOrPut emptySet()
            CrossSlideGeometry.matchCrossSlidePairs(a, b, stage).pairs.flatMapTo(HashSet()) { pair ->
                pair.childFromIds.map { (toId, fromId) -> fromId to toId } + (pair.fromNodeId to pair.nodeId)
            }
        }

        /** Whether either slide of the transition shows differently here than in [other]. */
        fun changed(other: TransitionPairs, from: String, to: String): Boolean =
            byId[from] != other.byId[from] || byId[to] != other.byId[to]
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    private fun flatten(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + flatten(it.children) }

    private fun allIds(nodes: List<NodeSpec>): Set<String> = flatten(nodes).mapTo(HashSet()) { it.id }

    private fun findNode(nodes: List<NodeSpec>, nodeId: String): NodeSpec? = flatten(nodes).firstOrNull { it.id == nodeId }

    private fun updateNode(document: DeckDocument, slideId: String, nodeId: String, transform: (NodeSpec) -> NodeSpec): DeckDocument {
        fun visit(n: NodeSpec): NodeSpec {
            val self = if (n.id == nodeId) transform(n) else n
            return if (self.children.isEmpty()) self else self.withChildren(self.children.map(::visit))
        }
        if (document.slides.none { it.id == slideId }) return document
        return DeckStructureEdits.updateSlide(document, slideId) { slide -> slide.copy(nodes = slide.nodes.map(::visit)) }
    }

    private fun renameInTree(node: NodeSpec, oldId: String, newId: String): NodeSpec {
        fun ref(value: String?): String? = if (value == oldId) newId else value
        fun after(value: String?): String? = when {
            value == oldId -> newId
            value != null && value.startsWith("$oldId#") -> newId + value.removePrefix(oldId)
            else -> value
        }
        val renamed = node.copy(
            id = if (node.id == oldId) newId else node.id,
            builds = node.builds.map { b ->
                val linked = (if (b.after != null) b.withAfter(after(b.after)) else b).renameChildStaggerKey(oldId, newId)
                // A change patch can set a connector end or a target on a later beat; rename those too.
                if (linked is Build.Change) linked.copy(set = NodeRefPatchRename.rename(linked.set, oldId, newId)) else linked
            },
            connector = node.connector?.let { c -> c.copy(from = ref(c.from)!!, to = ref(c.to)!!) },
            loupe = node.loupe?.let { l -> l.copy(target = ref(l.target)!!) },
            mark = node.mark?.let { m -> m.copy(anchor = ref(m.anchor)!!) },
            particles = node.particles?.let { p ->
                p.copy(
                    fields = p.fields.map { f -> f.copy(target = ref(f.target)) },
                    physics = p.physics?.let { ph ->
                        ph.copy(bodies = ph.bodies.map { b -> b.copy(text = ref(b.text), node = ref(b.node)) })
                    },
                )
            },
        )
        return if (renamed.children.isEmpty()) renamed else renamed.withChildren(renamed.children.map { renameInTree(it, oldId, newId) })
    }

    /**
     * A build delivered `by: child` keys its stagger `manual` delays by child id (SegmentPlanner uses
     * child ids as slot addresses), so those keys follow the rename. Other deliveries key text
     * fragments or chart pieces, which are not node ids.
     */
    private fun Build.renameChildStaggerKey(oldId: String, newId: String): Build = when (this) {
        // Child ids are unique on the slide, so after the rename no child keeps the old id.
        is Build.Enter -> if (by == DeliveryBy.Child) copy(stagger = stagger?.followRename(oldId, newId, oldStillUsed = false)) else this
        is Build.Exit -> if (by == DeliveryBy.Child) copy(stagger = stagger?.followRename(oldId, newId, oldStillUsed = false)) else this
        is Build.Emphasis -> if (by == DeliveryBy.Child) copy(stagger = stagger?.followRename(oldId, newId, oldStillUsed = false)) else this
        else -> this
    }

    private fun Stagger.followRename(oldId: String, newId: String, oldStillUsed: Boolean): Stagger {
        val next = manual.followIdRename(oldId, newId, oldStillUsed)
        return if (next === manual) this else copy(manual = next)
    }
}

/**
 * Follows a rename of [oldId] to [newId] in a map keyed by node id. Every id-keyed map a rename
 * touches goes through here (stagger `manual` delays, transition `text` morphs, reprise `overrides`,
 * and the same maps inside node patches), so the rule lives in one place:
 * - the value is copied to [newId] (an entry [newId] already has is kept);
 * - the [oldId] entry stays when [oldStillUsed]: the map covers more than one slide (a transition's
 *   keys name elements on the slide it leaves and the one it enters), and an element on one of them
 *   still has the old id;
 * - otherwise the [oldId] entry is removed, because nothing uses it any more.
 */
internal fun <V> Map<String, V>.followIdRename(oldId: String, newId: String, oldStillUsed: Boolean): Map<String, V> {
    if (oldId !in this) return this
    val out = LinkedHashMap<String, V>()
    for ((k, v) in this) {
        if (k != oldId) {
            out[k] = v
            continue
        }
        if (oldStillUsed) out[k] = v
        if (newId !in this) out[newId] = v
    }
    return out
}
