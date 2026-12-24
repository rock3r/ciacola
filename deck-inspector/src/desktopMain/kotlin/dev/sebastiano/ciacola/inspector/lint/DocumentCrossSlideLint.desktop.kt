package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.ZoomNavigation

/**
 * Finds the objects that cannot travel from one slide of [document] to the next.
 *
 * A return slide stores no nodes: it shows those of its hub (see [ZoomNavigation]). So slides are paired
 * with every return slide filled in, and an issue about a node of a return slide is listed on the hub,
 * where the user can select that node. The hub and its return slides show the same nodes, so an issue next
 * to a return slide is left out when another pair already lists it for the same node.
 */
internal class DocumentCrossSlideLint(private val document: DeckDocument) {

    /** Two slides that are played one after the other, by their positions in the document. */
    data class SlidePair(val from: Int, val to: Int)

    private data class Cause(val code: String, val slide: Int, val nodeId: String)

    private data class Found(val issue: DocumentLintIssue, val cause: Cause)

    private val slides by lazy { ZoomNavigation.resolveReprises(document).slides }

    /** For each slide, the position of the hub it returns to, or null when it is not a return slide. */
    private val hubs: List<Int?> = run {
        val positions = document.slides.withIndex().associate { (index, slide) -> slide.id to index }
        document.slides.map { slide -> slide.reprise?.let(positions::get)?.takeIf { document.slides[it].reprise == null } }
    }

    val pairs: List<SlidePair> =
        document.slides.indices.filter { !document.slides[it].skipped }.zipWithNext(::SlidePair)

    /** The issues of all pairs with a return slide: each one for a node only once, and not when another pair lists it. */
    private val returnIssues: Map<SlidePair, List<DocumentLintIssue>> by lazy {
        val (withReturn, ordinary) = pairs.partition(::hasReturnSlide)
        val shown = withReturn.flatMapTo(HashSet(), ::shownIn)
        val listed = ordinary.filter { it.from in shown || it.to in shown }.flatMap(::find).mapTo(HashSet()) { it.cause }
        withReturn.associateWith { pair -> find(pair).filter { listed.add(it.cause) }.map { it.issue } }
    }

    fun issuesOf(pair: SlidePair): List<DocumentLintIssue> = returnIssues[pair] ?: find(pair).map { it.issue }

    /** The issues that an edit of the slide at [slideIndex] can change, on whichever slide they are listed. */
    fun issuesAround(slideIndex: Int): List<DocumentLintIssue> = pairsAround(slideIndex).flatMap(::issuesOf)

    /** The starts of the addresses of all issues that [issuesAround] checks again. */
    fun prefixesAround(slideIndex: Int): Set<String> =
        pairsAround(slideIndex).mapTo(LinkedHashSet()) { "${document.slides[it.from].id}->${document.slides[it.to].id}/" }

    /**
     * The pairs with the slide itself, and all pairs with a return slide: any edit can change which of
     * those lists an issue. A skipped slide is in no pair: the pair of the slides on its two sides takes
     * its place, and may be new.
     */
    private fun pairsAround(slideIndex: Int): List<SlidePair> =
        pairs.filter { slideIndex in it.from..it.to || hasReturnSlide(it) }

    private fun hasReturnSlide(pair: SlidePair): Boolean = hubs[pair.from] != null || hubs[pair.to] != null

    /** The slides whose nodes [pair] shows: for a return slide that is its hub. */
    private fun shownIn(pair: SlidePair): List<Int> = listOf(pair.from, pair.to).map { hubs[it] ?: it }

    private fun find(pair: SlidePair): List<Found> {
        val match = CrossSlideGeometry.matchCrossSlidePairs(slides[pair.from], slides[pair.to], document.stage)
        return match.lintIssues.zip(match.lintNodes) { documentIssue, nodes ->
            val shownOn = if (nodes.causedByFrom) pair.from else pair.to
            val nodeId = if (nodes.causedByFrom) nodes.fromNodeId else nodes.toNodeId
            val owner = hubs[shownOn] ?: shownOn
            val issue = DocumentDeckLintAssets.mapDocumentIssue(
                issue = documentIssue,
                document = document,
                defaultSlideIndex = pair.from,
                source = DocumentLintSource.CrossSlide,
            )
            // A return slide shows its hub as it is on the last beat.
            val showsLastBeat = nodes.causedByFrom || owner != shownOn
            val listed = if (!hasReturnSlide(pair)) {
                issue
            } else {
                issue.copy(
                    slideIndex = owner,
                    slideId = document.slides[owner].id,
                    beatIndex = if (showsLastBeat) document.slides[owner].beats.lastIndex.coerceAtLeast(0) else 0,
                    nodeId = nodeId,
                )
            }
            Found(listed, Cause(issue.code, owner, nodeId))
        }
    }
}
