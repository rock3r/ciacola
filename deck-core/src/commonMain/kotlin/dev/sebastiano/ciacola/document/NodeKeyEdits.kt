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
 * [magicMove] whether a Magic Move joins the two slides.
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

        // The slides that show these nodes: this one and every reprise of it.
        val showing = buildSet {
            add(slideId)
            document.slides.filter { it.reprise == slideId }.forEach { add(it.id) }
        }
        val renamed = findNode(owner.nodes, oldId) ?: return document
        val slidesById = document.slides.associateBy { it.id }
        fun shownNodes(slide: SlideSpec?): List<NodeSpec> =
            if (slide == null) emptyList() else flatten(ZoomNavigation.resolveReprise(slide, slidesById).nodes)
        // A transition's `text` keys and its moving pairs' stagger keys name the node on the slide it
        // arrives at (SegmentPlanner looks them up by the destination's id). Its other stagger keys name
        // the nodes leaving. So: which slides lead into a showing slide, and what the next slide shows.
        val leadingInto = HashSet<String>()
        val nextShowsOld = HashSet<String>()
        val active = document.slides.filter { !it.skipped }
        for ((i, slide) in active.withIndex()) {
            val next = active.getOrNull(i + 1) ?: continue
            if (next.id in showing) leadingInto += slide.id
            if (shownNodes(next).any { it.id == oldId }) nextShowsOld += slide.id
        }

        val slides = document.slides.map { slide ->
            var s = slide
            if (s.id == slideId) {
                s = s.copy(nodes = s.nodes.map { renameInTree(it, oldId, newId) })
            }
            if (s.id in showing) {
                s = s.copy(
                    beats = s.beats.map { b -> b.copy(stagger = b.stagger?.renameManualKey(oldId, newId)) },
                    // Into another showing slide (a hub and its reprise), the key names the renamed node
                    // on both sides, so it is renamed either way.
                    transition = s.transition?.renameOwnKeys(
                        oldId,
                        newId,
                        renameStagger = s.id !in nextShowsOld || s.id in leadingInto,
                    ),
                )
            }
            if (s.reprise == slideId) {
                // Overrides are node patches keyed by id: rename the key and every reference inside each patch.
                s = s.copy(
                    overrides = s.overrides.renameKey(oldId, newId).mapValues { (_, patch) -> NodeRefPatchRename.rename(patch, oldId, newId) },
                )
            }
            if (s.id in leadingInto) {
                // A stagger key names the arriving node only when no other node here could own it: this
                // slide has no node of that id, or that node pairs with the renamed one by a match key.
                val sourceOld = shownNodes(slide).firstOrNull { it.id == oldId }
                val staggerMeansIncoming = sourceOld == null || (sourceOld.match != null && CrossSlideGeometry.pairsWith(sourceOld, renamed))
                s = s.copy(transition = s.transition?.renameIncomingKeys(oldId, newId, renameStagger = staggerMeansIncoming))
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
     * has none. These are left out: a key the node already pairs by on that neighbour; any node that
     * Magic Move cannot pair with this one (see [CrossSlideGeometry.canPair]); and a key that another
     * element on this slide already has, or, for an unkeyed neighbour, one taken on its own slide.
     *
     * Only elements present where the transition meets them are offered, because Magic Move pairs
     * nothing else (see [CrossSlideGeometry.endpointNodes]): on the previous slide, those still shown
     * at its last beat; on the next slide, those shown before its `enter` builds. When this element
     * is not present at its own end of a transition, that neighbour offers nothing.
     */
    fun matchSuggestions(document: DeckDocument, slideId: String, nodeId: String): List<MatchSuggestion> {
        val active = document.slides.filter { !it.skipped }
        val index = active.indexOfFirst { it.id == slideId }
        if (index < 0) return emptyList()
        val slide = active[index]
        val node = findNode(slide.nodes, nodeId) ?: return emptyList()
        val slidesById = document.slides.associateBy { it.id }
        val shownHere = ZoomNavigation.resolveReprise(slide, slidesById)
        val takenHere = flatten(shownHere.nodes)
            .filter { it.id != nodeId }
            .mapNotNullTo(HashSet()) { it.match }
        val result = mutableListOf<MatchSuggestion>()
        fun collect(neighbour: SlideSpec?, which: MatchNeighbour, magicMove: Boolean) {
            if (neighbour == null) return
            val shown = ZoomNavigation.resolveReprise(neighbour, slidesById)
            // The previous slide is left at its last beat and this one entered at its start; for the
            // next slide it is the other way round.
            val neighbourIsStart = which == MatchNeighbour.Next
            if (CrossSlideGeometry.endpointNodes(shownHere, isStartEndpoint = !neighbourIsStart).none { it.id == nodeId }) return
            // A reprise shows its hub's nodes, but they are not its own: pairing cannot give them a key
            // there, so a reprise offers only the keys its nodes already have.
            val isReprise = neighbour.reprise != null
            val seen = HashSet<String>()
            val shownNodes = flatten(shown.nodes)
            for (n in CrossSlideGeometry.endpointNodes(shown, isStartEndpoint = neighbourIsStart)) {
                if (isReprise && n.match == null) continue
                // Only elements that Magic Move can pair with this one: same kind and specimen ref.
                if (!CrossSlideGeometry.canPair(node, n)) continue
                val key = n.match ?: n.id
                if (key.isBlank() || !seen.add(key)) continue
                // Already paired: same key, and keyed on both sides or on neither.
                if (CrossSlideGeometry.pairsWith(node, n)) continue
                // A key that another element here already has would pair that element, not this one. An
                // unkeyed neighbour takes the key too, so the key must also be free on its own slide.
                if (key in takenHere) continue
                if (n.match == null && shownNodes.any { it.id != n.id && CrossSlideGeometry.hasMatchKey(it, key) }) continue
                result += MatchSuggestion(
                    key = key,
                    slideId = neighbour.id,
                    slideIndex = document.slides.indexOf(neighbour),
                    nodeId = n.id,
                    keyed = n.match != null,
                    neighbour = which,
                    magicMove = magicMove,
                )
            }
        }
        val previous = active.getOrNull(index - 1)
        collect(previous, MatchNeighbour.Previous, previous?.transition?.type == TransitionType.MagicMove)
        collect(active.getOrNull(index + 1), MatchNeighbour.Next, slide.transition?.type == TransitionType.MagicMove)
        return result.sortedWith(compareBy<MatchSuggestion>({ !it.magicMove }, { it.neighbour }, { it.key }))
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
        is Build.Enter -> if (by == DeliveryBy.Child) copy(stagger = stagger?.renameManualKey(oldId, newId)) else this
        is Build.Exit -> if (by == DeliveryBy.Child) copy(stagger = stagger?.renameManualKey(oldId, newId)) else this
        is Build.Emphasis -> if (by == DeliveryBy.Child) copy(stagger = stagger?.renameManualKey(oldId, newId)) else this
        else -> this
    }

    private fun Stagger.renameManualKey(oldId: String, newId: String): Stagger =
        if (oldId in manual) copy(manual = manual.renameKey(oldId, newId)) else this

    /**
     * Keys of a transition leaving a slide that shows the renamed node: its zoom-in `via`, and its
     * stagger key when [renameStagger] (the next slide has no node of that id, so the key can only
     * mean this node leaving). `text` keys name nodes on the next slide, so they stay.
     */
    private fun TransitionSpec.renameOwnKeys(oldId: String, newId: String, renameStagger: Boolean): TransitionSpec = copy(
        stagger = if (renameStagger) stagger?.renameManualKey(oldId, newId) else stagger,
        via = if (type == TransitionType.Zoom && !ZoomNavigation.isZoomOut(this) && via == oldId) newId else via,
    )

    /**
     * Keys of a transition arriving at a slide that shows the renamed node: `text` morphs and the
     * zoom-out `via` always name the arriving node; the stagger key only when [renameStagger].
     */
    private fun TransitionSpec.renameIncomingKeys(oldId: String, newId: String, renameStagger: Boolean): TransitionSpec = copy(
        text = text.renameKey(oldId, newId),
        stagger = if (renameStagger) stagger?.renameManualKey(oldId, newId) else stagger,
        via = if (ZoomNavigation.isZoomOut(this) && via == oldId) newId else via,
    )

    private fun <V> Map<String, V>.renameKey(oldKey: String, newKey: String): Map<String, V> {
        if (oldKey !in this) return this
        return entries.associate { (k, v) -> (if (k == oldKey) newKey else k) to v }
    }
}
