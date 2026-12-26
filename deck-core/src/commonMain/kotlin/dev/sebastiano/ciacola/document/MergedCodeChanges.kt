package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Makes one code change of the several that an edit put on one step.
 *
 * A code card shows one code on each step, so a step with two new codes is a load error, and the store
 * refuses the edit. Two edits can bring changes of different steps together: [DeckStructureEdits.deleteBeat],
 * which merges a step into the one before, and a paste onto a slide with fewer steps.
 *
 * The last change keeps its place and its timing. The code fields that the earlier ones set move into it,
 * except those it sets itself, so the step and the ones after it look as they did. Everything else that an
 * earlier change sets stays in that change, with its own timing. A change with nothing left goes, as with
 * [DeckStructureEdits.deleteBuild].
 */
internal object MergedCodeChanges {

    /** The fields of `code` that belong to one source. `surface` is the look of the card. */
    private val SOURCE_FIELDS = setOf("value", "language", "highlightLines", "fit")

    /** [document] with at most one new code for each element on step [beat] of [slideId]. */
    fun fold(document: DeckDocument, slideId: String, beat: Int): DeckDocument {
        val slide = document.slides.first { it.id == slideId }
        val nodes = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).map { it.node }.filter { lastOfSeveral(it.builds, beat) != null }
        return nodes.fold(document) { edited, node ->
            val moved = DeckStructureEdits.updateSlide(edited, slideId) { s ->
                s.copy(nodes = s.nodes.map { withFoldedCode(it, node.id, beat) })
            }
            // From the last one back, so the other indices stay right.
            emptied(node.builds, beat).sortedDescending().fold(moved) { doc, index ->
                DeckStructureEdits.deleteBuild(doc, slideId, node.id, index)
            }
        }
    }

    /** Whether [fold] removes build [index] of an element with [builds]. */
    fun removes(builds: List<Build>, beat: Int, index: Int): Boolean = index in emptied(builds, beat)

    /**
     * The index that build [index] of an element with [builds] has after [fold]. For a build that goes, it is
     * the next one that stays and has a place on the step's timeline: that one takes over its waits.
     */
    fun indexAfterFold(builds: List<Build>, beat: Int, index: Int): Int {
        val gone = emptied(builds, beat)
        val kept = if (index !in gone) index else (index + 1..builds.lastIndex).first {
            it !in gone && builds[it] !is Build.Playback && builds[it] !is Build.Sim
        }
        return kept - gone.count { it < kept }
    }

    /** The index of the last new code on [beat], or `null` when there are fewer than two. */
    private fun lastOfSeveral(builds: List<Build>, beat: Int): Int? =
        builds.indices.filter { builds[it].beat == beat && "value" in builds[it].codePatch().orEmpty() }.takeIf { it.size > 1 }?.last()

    /** The changes on [beat] that set nothing but the source, and that a later new code replaces. */
    private fun emptied(builds: List<Build>, beat: Int): Set<Int> {
        val last = lastOfSeveral(builds, beat) ?: return emptySet()
        return (0 until last).filterTo(HashSet()) { index ->
            val build = builds[index]
            build is Build.Change && build.beat == beat && build.path == null && build.movesSource() && build.withoutSource().set.isEmpty()
        }
    }

    private fun withFoldedCode(root: NodeSpec, nodeId: String, beat: Int): NodeSpec {
        val node = root.withChildren(root.children.map { withFoldedCode(it, nodeId, beat) })
        return if (node.id == nodeId) node.copy(builds = folded(node.builds, beat)) else node
    }

    private fun folded(builds: List<Build>, beat: Int): List<Build> {
        val last = lastOfSeveral(builds, beat) ?: return builds
        val source = LinkedHashMap<String, JsonElement>()
        return builds.mapIndexed { index, build ->
            when {
                index > last || build !is Build.Change || build.beat != beat || !build.movesSource() -> build
                index == last -> build.copy(set = JsonObject(build.set + ("code" to JsonObject(source + build.codePatch().orEmpty()))))
                else -> {
                    source += build.codePatch().orEmpty().filterKeys { it in SOURCE_FIELDS }
                    build.withoutSource()
                }
            }
        }
    }

    private fun Build.codePatch(): JsonObject? = (this as? Build.Change)?.set?.get("code") as? JsonObject

    private fun Build.Change.movesSource(): Boolean = codePatch().orEmpty().keys.any { it in SOURCE_FIELDS }

    private fun Build.Change.withoutSource(): Build.Change {
        val code = codePatch().orEmpty().filterKeys { it !in SOURCE_FIELDS }
        return copy(set = JsonObject(if (code.isEmpty()) set - "code" else set + ("code" to JsonObject(code))))
    }
}

/**
 * Whether a copy of this build on its own step can do anything. A copy of a code change cannot: the step
 * shows one code and one set of highlighted lines, and a second new code is a load error.
 */
val Build.canDuplicateOnStep: Boolean
    get() = this !is Build.Change || !SegmentPlanner.isCodeWarpChange(set)
