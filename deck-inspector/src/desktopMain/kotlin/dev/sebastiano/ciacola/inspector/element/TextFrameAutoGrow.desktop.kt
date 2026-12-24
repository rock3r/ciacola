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
    measurer ?: return doc
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc
    val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return doc
    val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
    // Each build has its own size, so each one grows only when its text does not fit. In order: a
    // height written on one build reaches the later builds, which are checked next.
    val beats = if (allBuilds) buildBeats(base) else listOf(beat)
    val grown = beats.fold(base) { node, at ->
        val needed = neededHeight(JsonMergePatch.resolveNodeAtBeat(node, at), measurer) ?: return@fold node
        val patch = buildJsonObject { put("frame", buildJsonObject { put("h", needed) }) }
        JsonMergePatch.applyEditAtBeat(node, at, patch, anchorBeats)
    }
    return if (grown === base) doc else DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) { grown }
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
