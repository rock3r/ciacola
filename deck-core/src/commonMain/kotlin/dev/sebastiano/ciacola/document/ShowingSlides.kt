package dev.sebastiano.ciacola.document

/**
 * The slides that show the elements of slide [slideId], and the transitions that lead into them. A
 * renamed or deleted element can have settings on all of these.
 *
 * A transition's keys can name elements on the slide it leaves and on the slide it enters: its `text`
 * and `elements` keys and its moving pairs' stagger keys name the arriving node (SegmentPlanner looks
 * them up by the destination's id), its exit stagger keys the leaving nodes. A skipped slide leads to
 * the slide it would lead to if it played again, so its transition is still right when the author
 * stops skipping it.
 */
internal class ShowingSlides(document: DeckDocument, slideId: String) {

    /** This slide and every reprise of it. */
    val showing: Set<String> = document.slides.filter { it.id == slideId || it.reprise == slideId }.mapTo(LinkedHashSet()) { it.id }

    /** The slides whose transition enters one of the [showing] slides. */
    val leadingInto: Set<String>

    private val nextOf = HashMap<String, SlideSpec>()

    init {
        val leading = HashSet<String>()
        var playsNext: SlideSpec? = null
        for (slide in document.slides.asReversed()) {
            playsNext?.let {
                nextOf[slide.id] = it
                if (it.id in showing) leading += slide.id
            }
            if (!slide.skipped) playsNext = slide
        }
        leadingInto = leading
    }

    /** The slide that the transition of [slideId] enters, `null` for the last one. */
    fun next(slideId: String): SlideSpec? = nextOf[slideId]

    /** Whether the transition of [slide] is a zoom whose `via` names an element on the slide that this is about. */
    fun zoomsThroughHere(slide: SlideSpec): Boolean {
        val transition = slide.transition?.takeIf { it.type == TransitionType.Zoom } ?: return false
        return slide.id in if (ZoomNavigation.isZoomOut(transition)) leadingInto else showing
    }
}

/**
 * This document without the settings that other places keep for [goneIds], which were just deleted from
 * slide [slideId]. A new element can get the id of a deleted one, and would take these over:
 *
 * - on the slide and its reprises: `beats[].stagger.manual` delays, reprise `overrides`, and the loop
 *   settings in `loopPeriodsMs` and `loopConfigs`;
 * - on the transition that enters them: `text` and `elements`;
 * - on a zoom through one of them: `via`. The zoom then flies through the middle of the slide;
 * - on the transitions on both sides: `stagger.manual` delays. A delay stays while the slide on the
 *   other side still has an element with that id.
 */
internal fun DeckDocument.withoutSettingsOf(slideId: String, goneIds: Set<String>): DeckDocument {
    if (goneIds.isEmpty()) return this
    val around = ShowingSlides(this, slideId)
    val slidesById = slides.associateBy { it.id }
    fun shownIds(slide: SlideSpec?): Set<String> = buildSet {
        fun visit(nodes: List<NodeSpec>): Unit = nodes.forEach {
            add(it.id)
            visit(it.children)
        }
        if (slide != null) visit(ZoomNavigation.resolveReprise(slide, slidesById).nodes)
    }
    val cleaned = slides.map { slide ->
        val shows = slide.id in around.showing
        var s = slide
        if (shows) s = s.copy(beats = s.beats.map { it.withoutManualDelays(goneIds) }, overrides = s.overrides - goneIds)
        val transition = s.transition
        if (transition != null && (shows || s.id in around.leadingInto)) {
            var t = transition
            if (t.stagger?.manual?.keys.orEmpty().any { it in goneIds }) {
                t = t.copy(stagger = t.stagger?.without(goneIds - shownIds(slide) - shownIds(around.next(slide.id))))
            }
            if (t.via in goneIds && around.zoomsThroughHere(slide)) t = t.copy(via = null)
            if (s.id in around.leadingInto) t = t.copy(text = t.text - goneIds, elements = t.elements - goneIds)
            s = s.copy(transition = t)
        }
        s
    }
    val loopPrefixes = around.showing.flatMap { shown -> goneIds.map { "$shown/$it/" } }
    fun isGoneLoop(key: String) = loopPrefixes.any(key::startsWith)
    return copy(
        slides = cleaned,
        loopPeriodsMs = loopPeriodsMs.filterKeys { !isGoneLoop(it) },
        loopConfigs = loopConfigs.filterKeys { !isGoneLoop(it) },
    )
}
