package dev.sebastiano.ciacola.document

/**
 * Which children of a travelling container move with it from one slide to the next, and which leave
 * or arrive. [CrossSlideGeometry.matchCrossSlidePairs] decides once and stores the result in
 * [MatchedPair.childFromIds]; the planner and the renderer read it from there.
 */
object TravellingChildPairing {

    /** The [children] that a container still has when its slide is left, on [lastBeat]. A loupe always counts. */
    fun leaving(children: List<NodeSpec>, lastBeat: Int): List<NodeSpec> =
        children.filter { isThereWhenLeft(it, lastBeat) }

    /** The [children] that a container already has when its slide is entered. A loupe always counts. */
    fun arriving(children: List<NodeSpec>): List<NodeSpec> =
        children.filter(::isThereWhenEntered)

    /** Whether [node] is on its slide when that is left, on [lastBeat]. The builds of a loupe hide only its lens. */
    internal fun isThereWhenLeft(node: NodeSpec, lastBeat: Int): Boolean =
        node.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtBeat(node, lastBeat)

    /** As [isThereWhenLeft], when the slide of [node] is entered, before any `enter` build. */
    internal fun isThereWhenEntered(node: NodeSpec): Boolean =
        node.kind == NodeKind.Loupe || JsonMergePatch.isNodePresentAtStart(node)

    /**
     * Pairs the children of the travelling containers [from] and [to], at any depth, by the same rule as
     * elements directly on a slide: by [fromKeyOf] and [toKeyOf], one time for each source element.
     *
     * A key belongs to the first element of the slide that has it ([firstFromIdByKey]). When that
     * element is not in the same container, the child does not pair.
     *
     * Adds the source ids to [usedFromIds] and returns them by destination id.
     */
    internal fun pair(
        from: NodeSpec,
        to: NodeSpec,
        fromLastBeat: Int,
        fromKeyOf: (NodeSpec) -> String,
        toKeyOf: (NodeSpec) -> String,
        firstFromIdByKey: Map<String, String>,
        usedFromIds: MutableSet<String>,
    ): Map<String, String> {
        val fromIds = LinkedHashMap<String, String>()
        fun visit(fromParent: NodeSpec, toParent: NodeSpec) {
            val fromByKey = LinkedHashMap<String, NodeSpec>()
            for (child in leaving(fromParent.children, fromLastBeat)) fromByKey.getOrPut(fromKeyOf(child)) { child }
            if (fromByKey.isEmpty()) return
            for (toChild in arriving(toParent.children)) {
                val key = toKeyOf(toChild)
                val fromChild = fromByKey[key] ?: continue
                val keyOwner = firstFromIdByKey[key] ?: fromChild.id
                if (fromChild.id != keyOwner || fromChild.id in usedFromIds || !CrossSlideGeometry.canPair(fromChild, toChild)) continue
                usedFromIds += fromChild.id
                fromIds[toChild.id] = fromChild.id
                visit(fromChild, toChild)
            }
        }
        visit(from, to)
        return fromIds
    }
}
