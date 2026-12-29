package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.withType
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/**
 * [document] with the elements of its hub on every return slide, as the stage draws them. The deck
 * stores such a slide without elements. Its build steps stay as the deck stores them.
 */
internal fun withReturnSlideElements(document: DeckDocument): DeckDocument {
    val drawn = ZoomNavigation.resolveReprises(document)
    if (drawn === document) return document
    val slides = drawn.slides.mapIndexed { index, slide ->
        if (slide.reprise == null) slide else slide.copy(beats = document.slides[index].beats)
    }
    return drawn.copy(slides = slides)
}

/** The slide [slideId] with the elements the stage draws on it: a return slide has those of its hub. */
internal fun drawnSlide(document: DeckDocument, slideId: String): SlideSpec? {
    val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
    return if (slide.reprise == null) slide else ZoomNavigation.resolveReprise(slide, document.slides.associateBy { it.id })
}

/** Studio edits for zoom navigation: the `via` node and PowerPoint's "Return to Zoom". */
internal object ZoomNavigationEdits {

    private fun isZoomOut(t: TransitionSpec?) = t?.type == TransitionType.Zoom && t.direction?.trim().equals("out", ignoreCase = true)

    /** The hub a slide zooms from: itself, or the slide it reprises. */
    fun hubIdOf(slide: SlideSpec): String = slide.reprise ?: slide.id

    /**
     * The zoom node picker row: `Zoom card → 3 · Details`. The target slide shows by its name and
     * position among the slides that play, as in the timeline, never by its raw id (#180). A skipped
     * slide has no position.
     */
    fun zoomNodeLabel(doc: DeckDocument, node: NodeSpec): String {
        val target = node.zoom?.target
        val slide = doc.slides.firstOrNull { it.id == target }
        val slideLabel = when {
            slide != null && !slide.skipped ->
                TimelineDisplayNames.slideSegmentLabel(slide, doc.slides.filterNot { it.skipped }.indexOf(slide))
            slide != null -> DeckDisplayNames.slideName(slide) ?: TimelineDisplayNames.humanizeId(slide.id)
            target != null -> TimelineDisplayNames.humanizeId(target)
            else -> null
        }
        val name = TimelineDisplayNames.humanizeId(node.id)
        return if (slideLabel != null) "$name → $slideLabel" else name
    }

    /**
     * Top-level zoom nodes on [slide] (reprises resolved), as they are when the slide leaves: a change
     * build can give one another target. For a zoom out, which arrives at the slide, pass [arriving].
     */
    fun zoomNodes(doc: DeckDocument, slide: SlideSpec, arriving: Boolean = false): List<NodeSpec> {
        val resolved = ZoomNavigation.resolveReprise(slide, doc.slides.associateBy { it.id })
        val nodes = resolved.nodes.filter { it.zoom != null }
        return if (arriving) nodes else nodes.map { ZoomNavigation.whenLeaving(resolved, it) }.filter { it.zoom != null }
    }

    /**
     * [transition], which leaves [fromSlideId], as a [type]. A new zoom without a direction from the old
     * type goes out when the slide leads back to a hub.
     */
    fun withType(doc: DeckDocument, fromSlideId: String, transition: TransitionSpec, type: TransitionType): TransitionSpec {
        val changed = transition.withType(type)
        val needsDirection = type == TransitionType.Zoom && transition.type != type && changed.direction == null
        return if (needsDirection && leadsBackToHub(doc, fromSlideId, changed.via)) changed.copy(direction = "out") else changed
    }

    /**
     * [transition], which leaves [fromSlideId], with [direction]. A zoom in flies through a node on the
     * slide that leaves, and a zoom out through one on the slide that arrives. So when a zoom turns
     * around, it keeps its `via` only if the other slide has a zoom node with that id. Without `via` it
     * flies through the middle of the stage; with a wrong one it would dissolve.
     */
    fun withDirection(doc: DeckDocument, fromSlideId: String, transition: TransitionSpec, direction: String?): TransitionSpec {
        val changed = transition.copy(direction = direction)
        // Only a zoom can be a zoom out, so every other type returns here.
        if (changed.via == null || isZoomOut(changed) == isZoomOut(transition)) return changed
        val hub = if (isZoomOut(changed)) nextPlaying(doc, fromSlideId) else doc.slides.firstOrNull { it.id == fromSlideId }
        // After the last slide nothing plays, so there is no hub yet to check the node against.
        if (hub == null || zoomNodes(doc, hub).any { it.id == changed.via }) return changed
        return changed.copy(via = null)
    }

    /** The slide that plays after [fromSlideId], without the skipped ones, or `null` after the last. */
    private fun nextPlaying(doc: DeckDocument, fromSlideId: String): SlideSpec? =
        doc.slides.drop(doc.slides.indexOfFirst { it.id == fromSlideId } + 1).firstOrNull { !it.skipped }

    /** Whether the slide that plays after [fromSlideId] is a return, or has the zoom node [via], and is not a target of this slide. */
    private fun leadsBackToHub(doc: DeckDocument, fromSlideId: String, via: String?): Boolean {
        val next = nextPlaying(doc, fromSlideId) ?: return false
        if (zoomNodes(doc, doc.slides.first { it.id == fromSlideId }).any { it.zoom?.target == next.id }) return false
        return next.reprise != null || zoomNodes(doc, next).any { it.id == via }
    }

    /**
     * The zoom node and the index range of the section that [fromSlideId]'s zoom-in enters. A section
     * inside the section of an earlier hub ends where that one does, at the latest.
     */
    private fun section(doc: DeckDocument, fromSlideId: String): Pair<String, IntRange>? {
        val earlier = mutableListOf<IntRange>()
        doc.slides.forEachIndexed { index, slide ->
            val section = sectionAlone(doc, slide)?.let { (via, range) ->
                val ends = earlier.filter { index in it && range.first in it }.map { it.last }
                via to (range.first..minOf(range.last, ends.minOrNull() ?: range.last))
            }
            if (slide.id == fromSlideId) return section
            section?.let { (_, range) -> earlier += range }
        }
        return null
    }

    /**
     * The section that [from] zooms into, without the sections around it: from the via node's target
     * up to the slide before the next return to the hub, the hub itself, or another section of it.
     */
    private fun sectionAlone(doc: DeckDocument, from: SlideSpec): Pair<String, IntRange>? {
        val slides = doc.slides
        val t = from.transition?.takeIf { it.type == TransitionType.Zoom && !isZoomOut(it) } ?: return null
        val hubId = hubIdOf(from)
        val nodes = zoomNodes(doc, from)
        val node = nodes.firstOrNull { it.id == t.via } ?: return null
        val start = slides.indexOfFirst { it.id == node.zoom!!.target }.takeIf { it >= 0 } ?: return null
        val targets = nodes.mapNotNullTo(HashSet()) { it.zoom?.target }
        var end = start
        while (end + 1 < slides.size) {
            val next = slides[end + 1]
            if (next.id == hubId || next.reprise == hubId || next.id in targets) break
            end++
        }
        return node.id to (start..end)
    }

    /**
     * The return slides that can play right after [index]: those with only skipped slides before them, up to and
     * including the first one that is not skipped. A skipped one can play again later.
     */
    private fun followingReturns(slides: List<SlideSpec>, index: Int): List<SlideSpec> {
        val following = slides.drop(index + 1)
        val playing = following.indexOfFirst { !it.skipped }
        return (if (playing < 0) following else following.take(playing + 1)).filter { it.reprise != null }
    }

    private fun hubHasZoomNode(slides: List<SlideSpec>, returnSlide: SlideSpec, via: String?): Boolean =
        slides.any { hub -> hub.id == returnSlide.reprise && hub.nodes.any { it.zoom != null && it.id == via } }

    /** The return slide that the zoom-out on [index] leads to: one to a hub with the zoom node it goes through. */
    private fun returnZoomedInto(slides: List<SlideSpec>, index: Int): SlideSpec? {
        val via = slides[index].transition?.takeIf(::isZoomOut)?.via
        val returns = followingReturns(slides, index)
        val throughVia = returns.filter { hubHasZoomNode(slides, it, via) }
        // Hubs can use the same id for their zoom nodes. Each return leads on to the next one, so a skipped return
        // without a zoom-out before the last one shows that an outer return was turned on while these were skipped.
        // The zoom-out on this slide then leads to that one, unless this slide is skipped too: turning a return on
        // changes only the last playing slide.
        val candidates = throughVia.ifEmpty { returns }
        val leadsToNext = slides[index].skipped || candidates.dropLast(1).all { isZoomOut(it.transition) }
        return if (leadsToNext) candidates.firstOrNull() else candidates.last()
    }

    /** True when the section [fromSlideId] zooms into is followed by a (playing) return to its hub. */
    fun returnsToHub(doc: DeckDocument, fromSlideId: String): Boolean {
        val (_, range) = section(doc, fromSlideId) ?: return false
        val hubId = hubIdOf(doc.slides.first { it.id == fromSlideId })
        val after = doc.slides.getOrNull(range.last + 1)
        return after?.reprise == hubId && !after.skipped
    }

    /**
     * Turns "Return to hub after this section" on (a hub reprise after the section, which the
     * section's last playing slide zooms out into through the same node) or off (removes both).
     * Skipped slides keep their place in the document but never carry the zoom-out, and a section
     * whose slides are all skipped never plays, so it cannot return. When the return of an outer hub
     * follows directly, the zoom-out into it moves to the new return slide, and back when that goes.
     */
    fun setReturnToHub(doc: DeckDocument, fromSlideId: String, on: Boolean): DeckDocument {
        val (via, range) = section(doc, fromSlideId) ?: return doc
        val from = doc.slides.first { it.id == fromSlideId }
        val hubId = hubIdOf(from)
        val slides = doc.slides.toMutableList()
        val after = slides.getOrNull(range.last + 1)
        val hasReprise = after?.reprise == hubId
        if (on) {
            val lastPlaying = range.lastOrNull { !slides[it].skipped } ?: return doc
            val zoomOut = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = via)
            if (hasReprise && !after!!.skipped && slides[lastPlaying].transition == zoomOut) return doc
            if (hasReprise) {
                // A skipped reprise is turned back on rather than doubled.
                if (after!!.skipped) slides[range.last + 1] = after.copy(skipped = false)
            } else {
                val ids = slides.mapTo(HashSet()) { it.id }
                var id = "$hubId-return"
                var n = 2
                while (id in ids) id = "$hubId-return-${n++}"
                val hubTitle = doc.slides.firstOrNull { it.id == hubId }?.title
                slides.add(range.last + 1, SlideSpec(id = id, title = hubTitle?.let { "$it (return)" }, reprise = hubId))
            }
            // A zoom-out into the return of an outer hub moves to the new return, which now comes before that one. It
            // is on the last playing slide, or on a skipped slide after it. Both then lead to the new return.
            val outerReturns = followingReturns(slides, range.last + 1).mapTo(HashSet()) { it.id }
            val leadingOutward = (lastPlaying..range.last).filter { i ->
                isZoomOut(doc.slides[i].transition) && returnZoomedInto(doc.slides, i)?.id in outerReturns
            }
            leadingOutward.firstOrNull()?.let { slides[range.last + 1] = slides[range.last + 1].copy(transition = doc.slides[it].transition) }
            for (i in leadingOutward) slides[i] = slides[i].copy(transition = zoomOut)
            // A zoom-out that already leads to this return, for example a skipped one, keeps its own timing.
            val leadsHere = lastPlaying !in leadingOutward && slides[lastPlaying].transition.let { isZoomOut(it) && it?.via == via }
            if (!leadsHere) slides[lastPlaying] = slides[lastPlaying].copy(transition = zoomOut)
        } else {
            if (!hasReprise) return doc
            slides.removeAt(range.last + 1)
            val outerReturns = followingReturns(slides, range.last).mapTo(HashSet()) { it.id }
            for (i in range) {
                val zoomOut = slides[i].transition?.takeIf(::isZoomOut) ?: continue
                // The zoom-out into the return of a hub inside the section, or around it, stays. One through this
                // hub's node is in front of an inner return when that was skipped while this return was turned on.
                val target = returnZoomedInto(doc.slides, i)?.takeIf { it.id != after!!.id }
                val throughThisHub = hubHasZoomNode(doc.slides, after!!, zoomOut.via)
                val leadsElsewhere = target != null && (!throughThisHub || hubHasZoomNode(doc.slides, target, zoomOut.via))
                if (!leadsElsewhere) slides[i] = slides[i].copy(transition = null)
            }
            val lastPlaying = range.lastOrNull { !slides[it].skipped }
            val outerZoomOut = after!!.transition?.takeIf { isZoomOut(it) && outerReturns.isNotEmpty() }
            if (lastPlaying != null && outerZoomOut != null) {
                val leadsOutward = isZoomOut(slides[lastPlaying].transition) && returnZoomedInto(doc.slides, lastPlaying)?.id in outerReturns
                if (!leadsOutward) slides[lastPlaying] = slides[lastPlaying].copy(transition = outerZoomOut)
                // A skipped slide at the end of the section leads to the outer return when it plays again.
                val last = slides[range.last]
                if (last.transition == null) slides[range.last] = last.copy(transition = outerZoomOut)
            }
        }
        return doc.copy(slides = slides)
    }
}

internal fun DocumentTimelineController.setTransitionVia(fromSlideId: String, via: String): Boolean =
    applyDocumentMutation("Change zoom node", useActiveGesture = false) { doc ->
        DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr -> tr.copy(via = via) }
    }

internal fun DocumentTimelineController.setReturnToHub(fromSlideId: String, on: Boolean): Boolean =
    applyDocumentMutation(if (on) "Return to hub after section" else "Stop returning to hub", useActiveGesture = false) { doc ->
        ZoomNavigationEdits.setReturnToHub(doc, fromSlideId, on)
    }

/** Zoom transition controls: the hub's zoom node to fly through and, zooming in, the return toggle. */
@Composable
internal fun ZoomTransitionControls(
    controller: DocumentTimelineController,
    fromSlideId: String,
    toSlideId: String,
    transition: TransitionSpec,
) {
    val doc = controller.store.document
    val outward = transition.direction?.trim().equals("out", ignoreCase = true)
    val hub = doc.slides.firstOrNull { it.id == (if (outward) toSlideId else fromSlideId) } ?: return
    val nodes = ZoomNavigationEdits.zoomNodes(doc, hub, arriving = outward)
    InspectorRow("Through", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { Text(transition.via?.let(TimelineDisplayNames::humanizeId) ?: "Choose a zoom node", style = studioLabelStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).studioActivatableControl().testTag("ciacola-transition-zoom-via"),
            content = {
                for (node in nodes) {
                    selectableItem(selected = transition.via == node.id, onClick = { controller.setTransitionVia(fromSlideId, node.id) }) {
                        Text(ZoomNavigationEdits.zoomNodeLabel(doc, node), style = studioLabelStyle())
                    }
                }
            },
        )
    }
    if (nodes.isEmpty()) {
        Text(
            "Add a zoom node to ${if (outward) "the next" else "this"} slide to fly through it.",
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.8f),
        )
    }
    if (!outward && transition.via != null) {
        CheckboxRow(
            text = "Return to hub after this section",
            checked = ZoomNavigationEdits.returnsToHub(doc, fromSlideId),
            onCheckedChange = { on -> controller.setReturnToHub(fromSlideId, on) },
            enabled = LocalInspectorEnabled.current,
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-transition-zoom-return"),
        )
    }
}
