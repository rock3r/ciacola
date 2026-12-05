package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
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
    measurer ?: return doc
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc
    val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return doc
    val resolved = JsonMergePatch.resolveNodeAtBeat(base, beat)
    val text = resolved.text ?: return doc
    // A text box hugs its text and stores no height; a text area that shrinks to fit keeps its frame.
    if (text.isTextBox || text.shrinksToFit) return doc
    val width = resolved.frame?.w ?: return doc
    val height = resolved.frame?.h ?: return doc
    val needed = ceil(measurer.heightAt(text, width) * 2.0) / 2.0
    if (needed <= height) return doc
    val patch = buildJsonObject { put("frame", buildJsonObject { put("h", needed) }) }
    val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
    return DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) { node ->
        if (allBuilds) JsonMergePatch.applyToAllBeats(node, patch, anchorBeats) else JsonMergePatch.applyEditAtBeat(node, beat, patch, anchorBeats)
    }
}
