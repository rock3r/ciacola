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
import dev.sebastiano.ciacola.ui.InspectorRow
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

    /** Top-level zoom nodes on [slide] (reprises resolved). */
    fun zoomNodes(doc: DeckDocument, slide: SlideSpec): List<NodeSpec> {
        val resolved = ZoomNavigation.resolveReprise(slide, doc.slides.associateBy { it.id })
        return resolved.nodes.filter { it.zoom != null }
    }

    /**
     * Index range of the section that [fromSlideId]'s zoom-in enters: from the via node's target
     * up to the slide before the next return to the hub, the hub itself, or another section of it.
     */
    private fun section(doc: DeckDocument, fromSlideId: String): Pair<String, IntRange>? {
        val slides = doc.slides
        val from = slides.firstOrNull { it.id == fromSlideId } ?: return null
        val t = from.transition?.takeIf { it.type == TransitionType.Zoom && !isZoomOut(it) } ?: return null
        val hubId = hubIdOf(from)
        val node = zoomNodes(doc, from).firstOrNull { it.id == t.via } ?: return null
        val start = slides.indexOfFirst { it.id == node.zoom!!.target }.takeIf { it >= 0 } ?: return null
        val targets = zoomNodes(doc, from).mapNotNullTo(HashSet()) { it.zoom?.target }
        var end = start
        while (end + 1 < slides.size) {
            val next = slides[end + 1]
            if (next.id == hubId || next.reprise == hubId || next.id in targets) break
            end++
        }
        return node.id to (start..end)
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
     * whose slides are all skipped never plays, so it cannot return.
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
            slides[lastPlaying] = slides[lastPlaying].copy(transition = zoomOut)
        } else {
            if (!hasReprise) return doc
            slides.removeAt(range.last + 1)
            for (i in range) {
                if (isZoomOut(slides[i].transition)) slides[i] = slides[i].copy(transition = null)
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
    val nodes = ZoomNavigationEdits.zoomNodes(doc, hub)
    InspectorRow("Through", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { Text(transition.via?.let(TimelineDisplayNames::humanizeId) ?: "Choose a zoom node", style = studioLabelStyle()) },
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
            onCheckedChange = { on -> if (!controller.store.isReadOnly) controller.setReturnToHub(fromSlideId, on) },
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-transition-zoom-return"),
        )
    }
}
