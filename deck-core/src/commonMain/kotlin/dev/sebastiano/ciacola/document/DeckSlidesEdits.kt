package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/**
 * What [DeckSlidesEdits.deleteSlides] changed besides removing the slides. The lists mean what they mean in
 * [SlideDeleteReport], and name only slides that are still there.
 */
@Immutable
data class SlidesDeleteReport(
    val slideIds: List<String>,
    val materializedReprises: List<String> = emptyList(),
    val retargetedZooms: List<String> = emptyList(),
    val orphanedZooms: List<String> = emptyList(),
    val removedLoopKeys: List<String> = emptyList(),
    val relinkedMagicMoves: List<Pair<String, String?>> = emptyList(),
    val relinkedZoomOuts: List<Pair<String, String?>> = emptyList(),
) {
    /** One plain sentence per kind of change. For one slide they are those of [SlideDeleteReport.describe]. */
    fun describe(slideName: (String) -> String = { "'$it'" }): List<String> {
        val shared = SlideDeleteReport(
            slideId = slideIds.firstOrNull().orEmpty(),
            materializedReprises = materializedReprises,
            retargetedZooms = retargetedZooms,
            orphanedZooms = orphanedZooms,
            removedLoopKeys = removedLoopKeys,
            relinkedMagicMove = relinkedMagicMoves.singleOrNull(),
            relinkedZoomOut = relinkedZoomOuts.singleOrNull(),
        )
        return shared.describe(slideName) + listOfNotNull(
            "${relinkedMagicMoves.size} Magic Moves now lead to another slide".takeIf { relinkedMagicMoves.size > 1 },
            "${relinkedZoomOuts.size} zoom outs now land on another slide".takeIf { relinkedZoomOuts.size > 1 },
        )
    }
}

/**
 * The slide operations of [DeckSlideEdits] on several slides at once. Each function is pure, takes slide ids in
 * any order, and does for one slide what the function for one slide does.
 */
object DeckSlidesEdits {

    /** The slides [slideIds] that [document] has, in deck order. */
    fun inDeckOrder(document: DeckDocument, slideIds: Collection<String>): List<String> {
        val wanted = slideIds.toSet()
        return document.slides.map { it.id }.filter { it in wanted }
    }

    /** Whether all of [slideIds] can be deleted together: another slide must remain, and one must play if one plays now. */
    fun canDeleteSlides(document: DeckDocument, slideIds: Collection<String>): Boolean {
        val (deleted, rest) = split(document, slideIds) ?: return false
        return rest.any { !it.skipped } || (rest.isNotEmpty() && deleted.all { it.skipped })
    }

    /** Removes all of [slideIds] and fixes what pointed at them (see [DeckSlideEdits.deleteSlide]). */
    fun deleteSlides(
        document: DeckDocument,
        slideIds: Collection<String>,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        themeName: String? = null,
    ): Pair<DeckDocument, SlidesDeleteReport> {
        require(canDeleteSlides(document, slideIds)) { "Cannot delete the last slide that plays." }
        val ids = inDeckOrder(document, slideIds)
        val reports = ArrayList<SlideDeleteReport>()
        // From the last to the first, so whatever takes the place of a slide is one that stays.
        val updated = ids.asReversed().fold(document) { deck, id ->
            val (without, report) = DeckSlideEdits.deleteSlide(deck, id, specimens, themeName)
            reports += report
            without
        }
        reports.reverse()

        val gone = ids.toSet()
        val transitions = document.slides.associate { it.id to it.transition }
        // Deleting one more slide can give the slide before it another transition.
        val sameTransition = updated.slides.filter { it.transition == transitions[it.id] }.mapTo(HashSet()) { it.id }
        fun stays(slideId: String) = slideId !in gone
        fun List<String>.onRemainingSlides() = distinct().filter { reference -> gone.none { reference.startsWith("$it/") } }
        return updated to SlidesDeleteReport(
            slideIds = ids,
            materializedReprises = reports.flatMap { it.materializedReprises }.filter(::stays),
            retargetedZooms = reports.flatMap { it.retargetedZooms }.onRemainingSlides(),
            orphanedZooms = reports.flatMap { it.orphanedZooms }.onRemainingSlides(),
            removedLoopKeys = reports.flatMap { it.removedLoopKeys },
            relinkedMagicMoves = reports.mapNotNull { it.relinkedMagicMove }.filter { (from) -> from in sameTransition },
            relinkedZoomOuts = reports.mapNotNull { it.relinkedZoomOut }.filter { (from) -> stays(from) },
        )
    }

    /** Whether all of [slideIds] can be skipped together: another slide must still play. */
    fun canSkipSlides(document: DeckDocument, slideIds: Collection<String>): Boolean {
        val (_, rest) = split(document, slideIds) ?: return false
        return rest.any { !it.skipped }
    }

    /** Sets `skipped` on all of [slideIds] (see [DeckSlideEdits.setSkipped]). */
    fun setSkipped(document: DeckDocument, slideIds: Collection<String>, skipped: Boolean): DeckDocument {
        if (skipped) require(canSkipSlides(document, slideIds)) { "Cannot skip the last slide that plays." }
        val ids = slideIds.toSet()
        val updated = document.copy(slides = document.slides.map { if (it.id in ids) it.copy(skipped = skipped) else it })
        return SectionZoomOuts.follow(before = document, after = updated, edited = ids)
    }

    /** Whether [moveSlidesBy] can move [slideIds] in [direction]: a slide that plays must be on that side of all of them. */
    fun canMoveSlidesBy(document: DeckDocument, slideIds: Collection<String>, direction: Int): Boolean {
        val ids = inDeckOrder(document, slideIds)
        val outermost = (if (direction < 0) ids.firstOrNull() else ids.lastOrNull()) ?: return false
        return DeckSlideEdits.canMoveSlideBy(document, outermost, direction)
    }

    /**
     * Moves each of [slideIds] one playing slide earlier (`direction < 0`) or later (`direction > 0`), so slides that
     * are not next to each other keep the slides between them. Returns `null` when [canMoveSlidesBy] says no.
     */
    fun moveSlidesBy(document: DeckDocument, slideIds: Collection<String>, direction: Int): DeckDocument? {
        require(direction != 0) { "direction must not be 0" }
        if (!canMoveSlidesBy(document, slideIds, direction)) return null
        val ids = inDeckOrder(document, slideIds)
        val slides = document.slides.toMutableList()
        // The outermost slide goes first and makes room for the next one.
        for (id in if (direction < 0) ids else ids.asReversed()) {
            val from = slides.indexOfFirst { it.id == id }
            val to = if (direction < 0) {
                slides.take(from).indexOfLast { !it.skipped }
            } else {
                (from + 1..slides.lastIndex).firstOrNull { !slides[it].skipped } ?: -1
            }
            if (to >= 0) slides.add(to, slides.removeAt(from))
        }
        return SectionZoomOuts.follow(before = document, after = document.copy(slides = slides), edited = ids.toSet())
    }

    /**
     * Moves all of [slideIds] together, in deck order, to just before (or, with [after], just after) [anchorSlideId].
     * An anchor that is one of them changes nothing.
     */
    fun moveSlidesNextTo(document: DeckDocument, slideIds: Collection<String>, anchorSlideId: String, after: Boolean): DeckDocument {
        val ids = slideIds.toSet()
        if (anchorSlideId in ids) return document
        val (moved, rest) = split(document, ids) ?: return document
        val anchorIndex = rest.indexOfFirst { it.id == anchorSlideId }
        require(anchorIndex >= 0) { "Slide '$anchorSlideId' not found." }
        val at = if (after) anchorIndex + 1 else anchorIndex
        return SectionZoomOuts.follow(before = document, after = document.copy(slides = rest.take(at) + moved + rest.drop(at)), edited = ids)
    }

    /** The slides [slideIds] and the other ones, or `null` when there are none or [document] lacks one of them. */
    private fun split(document: DeckDocument, slideIds: Collection<String>): Pair<List<SlideSpec>, List<SlideSpec>>? {
        val ids = slideIds.toSet()
        return document.slides.partition { it.id in ids }.takeIf { (chosen) -> ids.isNotEmpty() && chosen.size == ids.size }
    }
}
