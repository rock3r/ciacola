package dev.sebastiano.ciacola.document

/**
 * The marks (highlight, underline, strike or box) that go with copied elements. A mark is an element of
 * its own, and it can lie anywhere on the slide. To the author it is a part of its text, so cut, copy and
 * duplicate all take the marks that [of] finds.
 */
class CopiedMarks private constructor(
    /** The marks on the copied texts that are not among the copied elements already, in paint order. */
    val ids: Set<String>,
    /** Those of [ids] that a cut removes. The others move to a text that stays on a later step, so they stay too. */
    val removedByCut: Set<String>,
) {
    companion object {
        /** No marks. */
        val None: CopiedMarks = CopiedMarks(emptySet(), emptySet())

        /** The marks on [slide] whose text is one of [nodeIds], or is inside one of them. */
        fun of(slide: SlideSpec, nodeIds: Collection<String>): CopiedMarks {
            val targets = nodeIds.toSet()
            val copied = HashSet<String>()
            fun collect(nodes: List<NodeSpec>, inCopied: Boolean) {
                for (node in nodes) {
                    val isCopied = inCopied || node.id in targets
                    if (isCopied) copied += node.id
                    collect(node.children, isCopied)
                }
            }
            collect(slide.nodes, inCopied = false)

            val ids = LinkedHashSet<String>()
            val removedByCut = HashSet<String>()
            fun visit(nodes: List<NodeSpec>) {
                for (node in nodes) {
                    visit(node.children)
                    val mark = node.mark ?: continue
                    if (node.id in copied || mark.anchor !in copied) continue
                    ids += node.id
                    val changeSteps = node.builds.filterIsInstance<Build.Change>().map { it.beat }
                    val laterTexts = changeSteps.mapNotNull { JsonMergePatch.resolveNodeAtBeat(node, it).mark?.anchor }
                    if (laterTexts.all { it in copied }) removedByCut += node.id
                }
            }
            visit(slide.nodes)
            return if (ids.isEmpty()) None else CopiedMarks(ids, removedByCut)
        }
    }
}
