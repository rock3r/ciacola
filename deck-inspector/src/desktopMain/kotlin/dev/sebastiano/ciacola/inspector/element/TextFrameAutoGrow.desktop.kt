package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.math.ceil
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Grows a text node's frame height to the height its edited text lays out to at the frame's width,
 * so a new line or a wrap never renders outside the frame. Only grows, never shrinks; frames
 * without an explicit width and height (flow children) are left to their layout.
 */
internal fun growFrameToFitText(
    doc: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    allBuilds: Boolean,
    measurer: DocumentTextHeightMeasurer?,
): DeckDocument {
    // The edit can have added the font that the text now uses.
    val fitting = measurer?.forDocument(doc) ?: return doc
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc
    val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return doc
    val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
    // Each build has its own size, so each one grows only when its text does not fit.
    val grown = editBuilds(base, beat.takeUnless { allBuilds }, anchorBeats) { _, now ->
        neededHeight(now, fitting)?.let { needed -> buildJsonObject { put("frame", buildJsonObject { put("h", needed) }) } }
    }
    return if (grown === base) doc else DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) { grown }
}

/** The `text` fields that change how much room the text needs. */
private val TEXT_ROOM_FIELDS = setOf("size", "lineHeight", "tracking", "font", "weight", "italic", "style", "axes")

/** Whether an edit of `text.<field>`, for one of [fields], can make the text need a taller frame. */
private fun changesTextRoom(fields: Collection<String>): Boolean = fields.any { it in TEXT_ROOM_FIELDS }

/**
 * [after], an edit of [fields] of `text` in [before], with the frame of [nodeId] grown to fit its text.
 * An edit that left the node as it was leaves its frame alone too.
 */
internal fun DocumentElementInspectorController.growFrameAfterTextEdit(
    before: DeckDocument,
    after: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    allBuilds: Boolean,
    fields: Collection<String>,
): DeckDocument {
    if (!changesTextRoom(fields)) return after
    fun node(doc: DeckDocument) = doc.slides.firstOrNull { it.id == slideId }?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) }
    if (node(before) == node(after)) return after
    return growFrameToFitText(after, slideId, nodeId, beat, allBuilds, textHeightMeasurer)
}

/** The height [node] must grow to for its text to fit, or `null` when it fits or keeps its frame. */
private fun neededHeight(node: NodeSpec, measurer: DocumentTextHeightMeasurer): Double? {
    val text = node.text ?: return null
    // A text box hugs its text and stores no height; a text area that shrinks to fit keeps its frame.
    if (text.isTextBox || text.shrinksToFit) return null
    val width = node.frame?.w ?: return null
    val height = node.frame?.h ?: return null
    return (ceil(measurer.heightAt(text, width) * 2.0) / 2.0).takeIf { it > height }
}
